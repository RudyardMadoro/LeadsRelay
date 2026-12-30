package com.leadsrelay.iam;

import java.util.*;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import static com.leadsrelay.iam.LeadFields.*;
import static com.leadsrelay.iam.PipelineService.Stage;

@Service
class PipelineConfiguration {
    record Pipeline(UUID id, long version, String name, boolean archived, String reopenPolicy, List<String> lostReasons,
                    List<Stage> stages, Map<UUID,UUID> mappings) {
        Pipeline {
            name=Objects.toString(name,"").strip();
            reopenPolicy=Objects.toString(reopenPolicy,"INHERIT");
            stages=stages==null ? List.of() : stages;
            lostReasons=lostReasons==null ? List.of() : lostReasons;
            mappings=mappings==null ? Map.of() : mappings;
        }
    }
    record ServiceOption(UUID id,String name,boolean active,UUID defaultPipelineId) {}
    record Schema(UUID defaultPipelineId,List<Field> fields,List<Pipeline> pipelines,List<ServiceOption> services) {}

    private final JdbcTemplate db;
    private final IamService iam;
    private final ConfigHistory history;
    private final LeadFields fields;

    PipelineConfiguration(JdbcTemplate db,IamService iam,ConfigHistory history,LeadFields fields) {
        this.db=db;
        this.iam=iam;
        this.history=history;
        this.fields=fields;
    }

    Schema schema(String token,UUID wid) {
        var access=iam.require(token,wid,null);
        if(Collections.disjoint(access.permissions(),Set.of("VIEW_SETTINGS","VIEW_SALES_DATA","MANAGE_FIELDS","MANAGE_PIPELINES")))
            throw new ApiException(HttpStatus.FORBIDDEN,"FORBIDDEN","Sales or settings access is required.");
        return new Schema(db.queryForObject("select default_pipeline_id from workspace where id=?",UUID.class,wid),
            fields.all(wid),pipelines(wid),db.query("""
                select id,name,active,default_pipeline_id from workspace_service where workspace_id=? order by active desc,lower(name),id
                """,(r,n)->new ServiceOption(r.getObject(1,UUID.class),r.getString(2),r.getBoolean(3),r.getObject(4,UUID.class)),wid));
    }

    List<Pipeline> pipelines(UUID wid) {
        Map<UUID,List<Stage>> stages=new HashMap<>();
        db.query("select * from pipeline_stage where workspace_id=? order by pipeline_id,display_order",
            r->{ stages.computeIfAbsent(r.getObject("pipeline_id",UUID.class),k->new ArrayList<>()).add(PipelineService.stage(r)); },wid);
        return db.query("select * from sales_pipeline where workspace_id=? order by archived,lower(name),id",
            (r,n)->new Pipeline(r.getObject("id",UUID.class),r.getLong("version"),r.getString("name"),r.getBoolean("archived"),
                r.getString("reopen_policy"),List.of((String[])r.getArray("lost_reasons").getArray()),
                stages.get(r.getObject("id",UUID.class)),Map.of()),wid);
    }

    @Transactional
    public void save(String token,UUID wid,Pipeline p) {
        save(iam.require(token,wid,"MANAGE_PIPELINES"),wid,p);
    }

    void save(IamService.Access actor,UUID wid,Pipeline p) {
        db.queryForObject("select id from workspace where id=? for update",UUID.class,wid);
        Pipeline before=null;
        if(p.id()!=null) {
            db.query("select id from sales_pipeline where workspace_id=? and id=? for update",r->{},wid,p.id());
            before=pipelines(wid).stream().filter(x->x.id().equals(p.id())).findFirst()
                .orElseThrow(()->bad("Choose a workspace pipeline."));
            if(before.version()!=p.version()) throw conflict("This pipeline was changed. Reload it before saving.");
        }
        Map<UUID,Field> definitions=new HashMap<>();
        for(Field f:fields.all(wid)) definitions.put(f.id(),f);
        validate(wid,p,before,definitions);
        UUID id=before==null ? UUID.randomUUID() : p.id();
        try {
            if(before==null) db.update("""
                insert into sales_pipeline(id,workspace_id,name,archived,reopen_policy,lost_reasons)
                values(?,?,?,?,?,?)
                """,id,wid,p.name(),p.archived(),p.reopenPolicy(),p.lostReasons().toArray(String[]::new));
            else db.update("""
                update sales_pipeline set name=?,archived=?,reopen_policy=?,lost_reasons=?,version=version+1
                where workspace_id=? and id=?
                """,p.name(),p.archived(),p.reopenPolicy(),p.lostReasons().toArray(String[]::new),wid,id);
            storeStages(wid,id,p,before);
        } catch(DuplicateKeyException ex) { throw conflict("Another pipeline or stage already uses this name or identifier."); }
        if(before!=null) remap(wid,actor,before,p,definitions);
        Pipeline saved=pipelines(wid).stream().filter(x->x.id().equals(id)).findFirst().orElseThrow();
        history.record(wid,actor.user().id(),"PIPELINE",id,saved.version(),before,saved);
    }

    private void storeStages(UUID wid,UUID id,Pipeline p,Pipeline before) {
        // Duplication may send source IDs. Allocate new IDs and rewrite all transition edges together.
        Map<UUID,UUID> ids=new HashMap<>();
        for(Stage s:p.stages()) ids.put(s.id(),before==null ? UUID.randomUUID() : s.id());
        var rows=new ArrayList<Object[]>();
        for(Stage s:p.stages()) {
            UUID[] transitions=s.allowedTransitions().stream().map(ids::get).toArray(UUID[]::new);
            rows.add(new Object[]{ids.get(s.id()),wid,id,s.name(),s.colour(),s.category(),rows.size(),s.archived(),
                s.qualificationRequired(),s.requiredFieldIds().toArray(UUID[]::new),transitions});
        }
        if(before!=null) db.update("""
            update pipeline_stage set archived=true where workspace_id=? and pipeline_id=? and id=any(?)
            """,wid,id,p.stages().stream().filter(Stage::archived).map(Stage::id).toArray(UUID[]::new));
        int[] updates=db.batchUpdate("""
            insert into pipeline_stage(id,workspace_id,pipeline_id,name,colour,category,display_order,archived,
              qualification_required,required_field_ids,allowed_transitions) values(?,?,?,?,?,?::lead_status,?,?,?,?,?)
            on conflict(id) do update set name=excluded.name,colour=excluded.colour,display_order=excluded.display_order,
              archived=excluded.archived,qualification_required=excluded.qualification_required,
              required_field_ids=excluded.required_field_ids,allowed_transitions=excluded.allowed_transitions
            where pipeline_stage.workspace_id=excluded.workspace_id and pipeline_stage.pipeline_id=excluded.pipeline_id
            """,rows);
        if(Arrays.stream(updates).anyMatch(i->i==0)) throw bad("A stage does not belong to this pipeline.");
    }

    private void validate(UUID wid,Pipeline p,Pipeline before,Map<UUID,Field> definitions) {
        if(!FormFieldMapping.safeText(p.name(),160) || p.name().isBlank() || p.stages().isEmpty() || p.stages().size()>100
            || !Set.of("INHERIT","REVIEW","REOPEN","KEEP_CLOSED").contains(p.reopenPolicy()))
            throw bad("Check the pipeline name, reopening policy and stages.");
        if(p.lostReasons().size()>255 || p.lostReasons().stream().anyMatch(x->
                !FormFieldMapping.safeText(x,255) || x.isBlank() || !x.equals(x.strip()))
                || new HashSet<>(p.lostReasons()).size()!=p.lostReasons().size()) throw bad("Supply unique, nonblank lost reasons.");
        Set<UUID> activeFields=new HashSet<>();
        for(Field f:definitions.values()) if(!f.archived()) activeFields.add(f.id());
        Set<String> names=new TreeSet<>(String.CASE_INSENSITIVE_ORDER);
        Map<UUID,Stage> all=new HashMap<>(),active=new HashMap<>();
        for(Stage s:p.stages()) {
            if(s==null || s.id()==null || all.put(s.id(),s)!=null || s.name().isBlank() || !FormFieldMapping.safeText(s.name(),160)
                    || s.colour()==null || !s.colour().matches("#[a-fA-F0-9]{6}") || s.category()==null
                    || !LeadWorkflow.ALL.contains(s.category())) throw bad("Check each stage's name, colour, identifier and category.");
            if(!s.archived()) {
                if(!names.add(s.name())) throw bad("Give each active stage a distinct name.");
                active.put(s.id(),s);
            }
        }
        for(String category:List.of("NEW","WON","LOST"))
            if(active.values().stream().filter(s->s.category().equals(category)).count()!=1)
                throw bad("Keep exactly one active New, Won and Lost stage.");
        for(Stage s:all.values()) {
            if((!s.archived() && !p.archived() && !activeFields.containsAll(s.requiredFieldIds()))
                || !all.keySet().containsAll(s.allowedTransitions()) || s.allowedTransitions().contains(s.id())
                || s.terminal() && !s.allowedTransitions().isEmpty()
                || !s.archived() && !active.keySet().containsAll(s.allowedTransitions()))
                throw bad("Check required fields and transitions for "+s.name()+". Closed stages use the reopening policy.");
        }
        if(all.values().stream().anyMatch(s->!definitions.keySet().containsAll(s.requiredFieldIds())))
            throw bad("Choose required fields from this workspace.");
        Stage entry=active.values().stream().filter(s->s.category().equals("NEW")).findFirst().orElseThrow();
        if(entry.qualificationRequired()) throw bad("Qualification can be required after initial intake.");
        Set<UUID> reachable=new HashSet<>(Set.of(entry.id()));
        Set<UUID> canClose=new HashSet<>();
        for(Stage s:active.values()) if(s.terminal()) canClose.add(s.id());
        boolean progress;
        do {
            progress=false;
            for(Stage s:active.values()) {
                if(reachable.contains(s.id())) progress|=reachable.addAll(s.allowedTransitions());
                if(!Collections.disjoint(canClose,s.allowedTransitions())) progress|=canClose.add(s.id());
            }
        } while(progress);
        if(!reachable.containsAll(active.keySet()) || !canClose.containsAll(active.keySet()))
            throw bad("Every active stage needs a path from New and a path to an outcome.");
        if(before==null) {
            if(!p.mappings().isEmpty()) throw bad("A new pipeline cannot retire existing stages.");
            return;
        }
        Set<UUID> retiring=new HashSet<>();
        for(Stage prior:before.stages()) {
            Stage next=all.get(prior.id());
            if(next==null || !prior.category().equals(next.category()))
                throw bad("Archive old stages instead of deleting them or changing their reporting category.");
            if(!prior.archived() && next.archived()) retiring.add(prior.id());
        }
        if(!retiring.containsAll(p.mappings().keySet()) || !active.keySet().containsAll(p.mappings().values())
                || p.mappings().values().stream().anyMatch(v->active.get(v).terminal()))
            throw bad("Map retired stages to active open stages of the same pipeline.");
        if(p.archived() && !before.archived() && db.queryForObject("""
            select exists(select 1 from workspace where id=? and default_pipeline_id=?)
              or exists(select 1 from workspace_service where workspace_id=? and default_pipeline_id=?)
              or exists(select 1 from lead where workspace_id=? and pipeline_id=? and outcome is null)
              or exists(select 1 from routing_rule r,jsonb_array_elements(r.definition->'conditions') c
                  where r.workspace_id=? and r.enabled and c->>'field'='pipeline' and (c->'values') @> to_jsonb(?::text))
            """,Boolean.class,wid,p.id(),wid,p.id(),wid,p.id(),wid,p.id()))
            throw conflict("Change defaults, resolve active routing rules and close open leads before archiving this pipeline.");
    }

    private void remap(UUID wid,IamService.Access actor,Pipeline before,Pipeline after,Map<UUID,Field> definitions) {
        Map<UUID,Stage> active=new HashMap<>();
        for(Stage stage:after.stages()) if(!stage.archived()) active.put(stage.id(),stage);
        for(Stage old:before.stages()) {
            if(old.archived() || active.containsKey(old.id())) continue;
            Stage target=active.get(after.mappings().get(old.id()));
            if(target==null) {
                if(db.queryForObject("""
                    select exists(select 1 from lead where workspace_id=? and pipeline_id=? and stage_id=? and outcome is null)
                    """,Boolean.class,wid,before.id(),old.id()))
                    throw conflict("Choose a replacement for open leads at "+old.name()+".");
                target=active.values().stream().filter(s->s.category().equals("NEW")).findFirst().orElseThrow();
            }
            // Preserve closed outcomes and their snapshots. Only the future reopen destination changes.
            db.update("""
                update lead set last_open_stage_id=?,last_open_status=?::lead_status
                where workspace_id=? and pipeline_id=? and last_open_stage_id=?
                """,target.id(),target.category(),wid,before.id(),old.id());
            if(old.terminal()) continue;
            if(target.qualificationRequired() && db.queryForObject("""
                select exists(select 1 from lead where workspace_id=? and stage_id=? and nullif(btrim(qualification_summary),'') is null)
                """,Boolean.class,wid,old.id()))
                throw conflict("The replacement stage requires qualification. Complete those leads first.");
            checkDestination(wid,old,target,definitions);
            db.update("""
                with moved as (
                    update lead set stage_id=?,status=?::lead_status,version=version+1,updated_at=current_timestamp
                    where workspace_id=? and pipeline_id=? and stage_id=? and outcome is null returning id
                ) insert into lead_activity(workspace_id,lead_id,event_type,actor_user_id,actor_label,details)
                select ?,id,'STAGE_CHANGED',?,?,jsonb_build_object('pipelineId',?::uuid,
                    'previousStage',?::text,'previousStageName',?::text,'previousStageId',?::uuid,
                    'newStage',?::text,'newStageName',?::text,'newStageId',?::uuid,'reason','Stage retired') from moved
                """,target.id(),target.category(),wid,before.id(),old.id(),wid,actor.user().id(),actor.user().name(),before.id(),
                old.category(),old.name(),old.id(),target.category(),target.name(),target.id());
        }
    }

    private void checkDestination(UUID wid,Stage old,Stage target,Map<UUID,Field> definitions) {
        if(definitions.isEmpty()) return;
        db.query("""
            select f.id,v.value from lead l join workspace_custom_field f on f.workspace_id=l.workspace_id
                and not f.archived and (cardinality(f.service_ids)=0 or l.service_id=any(f.service_ids))
            left join lead_custom_field_value v on v.workspace_id=l.workspace_id and v.lead_id=l.id and v.field_id=f.id
            where l.workspace_id=? and l.stage_id=? and (v.value is not null or f.id=any(?)
                or f.required and (cardinality(f.stage_ids)=0 or ?=any(f.stage_ids)))
            """,r->{
                Field f=definitions.get(r.getObject(1,UUID.class));
                Object value=fields.decode(r.getString(2));
                if(!valid(f,value) || f.requiredAt(target.id(),target.requiredFieldIds()) && empty(value))
                    throw conflict("Complete or correct "+f.label()+" before mapping to this stage.");
            },wid,old.id(),target.requiredFieldIds().toArray(UUID[]::new),target.id());
    }
}
