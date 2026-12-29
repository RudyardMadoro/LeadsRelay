package com.leadsrelay.iam;

import static com.leadsrelay.iam.WorkspaceSettings.*;

import jakarta.validation.constraints.*;
import java.util.*;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
class ServiceCatalogue {
    private final JdbcTemplate db;
    private final WorkspaceSettings settings;
    private final ConfigHistory history;
    private final IamService iam;

    ServiceCatalogue(JdbcTemplate db,WorkspaceSettings settings,ConfigHistory history,IamService iam) {
        this.db=db;
        this.settings=settings;
        this.history=history;
        this.iam=iam;
    }

    record Item(UUID id,@NotBlank @Size(max=200) String name,@Size(max=2000) String description,
                @NotNull Boolean active, UUID defaultPipelineId, @NotNull Set<@NotNull UUID> teamIds,
                @NotNull Set<@NotNull UUID> memberIds, @NotNull Long version) {}

    List<Map<String,Object>> list(String token, UUID wid) {
        iam.require(token,wid,"MANAGE_CONFIGURATION");
        return query(wid,null);
    }

    private List<Map<String,Object>> query(UUID wid, UUID id) {
        return db.query("""
            select s.id,s.name,s.description,s.active,s.default_pipeline_id,s.version,
              array(select team_id from service_team where workspace_id=s.workspace_id and service_id=s.id),
              array(select membership_id from service_member where workspace_id=s.workspace_id and service_id=s.id),
              (select count(*) from lead where workspace_id=s.workspace_id and service_id=s.id),
              (select count(*) from routing_rule r where r.workspace_id=s.workspace_id and r.enabled and
                exists(select from jsonb_array_elements(r.definition->'conditions') c
                    where c->>'field'='service' and c->'values' @> to_jsonb(s.id::text))),
              (select count(*) from facebook_instant_form f join facebook_form_mapping_version v
                 on v.workspace_id=f.workspace_id and v.id=f.active_mapping_id where f.workspace_id=s.workspace_id
                 and v.configuration::text like '%' || s.id::text || '%'),
              (select count(*) from workspace_custom_field d where d.workspace_id=s.workspace_id and not d.archived and s.id=any(d.service_ids))
            from workspace_service s where s.workspace_id=? and (?::uuid is null or s.id=?) order by s.active desc,lower(s.name),s.id
            """,(r,n)->{
                Map<String,Object> row=new LinkedHashMap<>();
                row.put("id",r.getObject(1));row.put("name",r.getString(2));row.put("description",r.getString(3));
                row.put("active",r.getBoolean(4));row.put("defaultPipelineId",r.getObject(5));row.put("version",r.getLong(6));
                row.put("teamIds",r.getArray(7).getArray());row.put("memberIds",r.getArray(8).getArray());
                row.put("leads",r.getLong(9));row.put("rules",r.getLong(10));row.put("forms",r.getLong(11));row.put("fields",r.getLong(12));
                return row;
            },wid,id,id);
    }

    Map<String,Object> create(IamService.Access actor,String name) {
        return persist(actor,new Item(null,name,null,true,null,Set.of(),Set.of(),0L));
    }

    void deactivate(IamService.Access actor, UUID id) {
        UUID wid=actor.workspaceId();
        settings.lock(wid);
        var row=query(wid,id).stream().filter(m->Boolean.TRUE.equals(m.get("active"))).findFirst().orElseThrow(WorkspaceSettings::hidden);
        dependencies(row);
        check(db.update("update workspace_service set active=false,version=version+1,updated_at=current_timestamp where workspace_id=? and id=?",wid,id));
        var after=query(wid,id).getFirst();
        history.record(wid,actor.user().id(),"service",id,(Long)after.get("version"),row,after);
        iam.audit(wid,actor.user().id(),"SERVICE_DEACTIVATED","service",id,Map.of("active",false),null);
    }

    private void dependencies(Map<String,Object> row) {
        if((Long)row.get("rules")>0 || (Long)row.get("forms")>0)
            throw bad("Update enabled routing rules and active Facebook form mappings before deactivating this service.");
    }

    @Transactional
    public List<Map<String,Object>> save(String token,UUID wid,Item item) {
        persist(iam.require(token,wid,"MANAGE_CONFIGURATION"),item);
        return query(wid,null);
    }

    private Map<String,Object> persist(IamService.Access actor, Item item) {
        UUID wid=actor.workspaceId();
        settings.lock(wid);
        settings.validateRoster(wid,item.teamIds(),item.memberIds());
        settings.requirePipeline(wid,item.defaultPipelineId());
        var id=item.id()==null ? UUID.randomUUID() : item.id();
        var before=item.id()==null ? null : query(wid,id).stream().findFirst().orElseThrow(WorkspaceSettings::hidden);
        if(before!=null && !item.active()) dependencies(before);
        try {
            if(before==null) {
                db.update("""
                    insert into workspace_service(workspace_id,id,name,description,active,default_pipeline_id,version)
                    values(?,?,?,?,?,?,1)
                    """,wid,id,item.name().trim(),item.description(),item.active(),item.defaultPipelineId());
                iam.audit(wid,actor.user().id(),"SERVICE_CREATED","service",id,Map.of("name",item.name().trim()),null);
            } else {
                check(db.update("""
                    update workspace_service set name=?,description=?,active=?,default_pipeline_id=?,
                        version=version+1,updated_at=current_timestamp where workspace_id=? and id=? and version=?
                    """,item.name().trim(),item.description(),item.active(),item.defaultPipelineId(),wid,id,item.version()));
            }
        } catch(DataIntegrityViolationException e) {
            throw new ApiException(HttpStatus.CONFLICT,"CONFLICT","An active service with that name already exists.");
        }
        db.update("delete from service_team where workspace_id=? and service_id=?",wid,id);
        db.update("delete from service_member where workspace_id=? and service_id=?",wid,id);
        db.update("insert into service_team select ?,?,unnest(?::uuid[])",wid,id,item.teamIds().toArray(UUID[]::new));
        db.update("insert into service_member select ?,?,unnest(?::uuid[])",wid,id,item.memberIds().toArray(UUID[]::new));
        var after=query(wid,id).getFirst();
        history.record(wid,actor.user().id(),"service",id,(Long)after.get("version"),before,after);
        return after;
    }
}
