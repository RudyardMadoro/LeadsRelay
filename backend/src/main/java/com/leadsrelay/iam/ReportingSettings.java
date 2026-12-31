package com.leadsrelay.iam;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.time.LocalDate;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import static com.leadsrelay.iam.LeadFields.*;

@Service
class ReportingSettings {
    record Settings(long version,int sla,int stale,List<Integer> bands,int minimum,boolean leaderboard,boolean enabled,boolean own) {}
    private final IamService iam;
    private final JdbcTemplate db;
    private final ObjectMapper json;
    ReportingSettings(IamService iam,JdbcTemplate db,ObjectMapper json){this.iam=iam;this.db=db;this.json=json;}
    Settings settings(UUID wid){
        return db.queryForObject("""
            select report_version,sla_minutes,stale_hours,age_hours,min_sample,show_leaderboard,commissions_enabled,show_own_commission
            from workspace where id=?
            """,(r,n)->new Settings(r.getLong(1),r.getInt(2),r.getInt(3),List.of((Integer[])r.getArray(4).getArray()),
            r.getInt(5),r.getBoolean(6),r.getBoolean(7),r.getBoolean(8)),wid);
    }
    Map<String,Object> get(String token,UUID wid){
        var a=iam.require(token,wid,null);
        if(!a.permissions().contains("COMMISSION_CONFIGURE")&&!a.permissions().contains("MANAGE_REPORTS"))throw ReportScope.denied();
        var result=new LinkedHashMap<String,Object>();
        result.put("settings",settings(wid));
        if(a.permissions().contains("COMMISSION_CONFIGURE") && iam.enabled(wid,"COMMISSION_REPORTING")){
            result.put("currency",db.queryForObject("select currency from workspace where id=?",String.class,wid));
            result.put("plans",plans(wid,null));
            result.put("reps",members(wid));
            for(String table:List.of("team","workspace_service","sales_pipeline"))
                result.put(table,db.queryForList("select id,name from "+table+" where workspace_id=? order by name,id",wid));
        }
        return result;
    }
    List<Map<String,Object>> members(UUID wid){
        return db.queryForList("""
            select m.id,u.display_name as name from workspace_membership m join app_user u on u.id=m.user_id
            where m.workspace_id=? and m.status='ACTIVE' and exists(select 1 from workspace_service s
                where s.workspace_id=m.workspace_id and sales_eligible(m.workspace_id,s.id,m.id)) order by u.display_name,m.id
            """,wid);
    }
    @Transactional
    public Settings save(String token,UUID wid,Settings in){
        var actor=iam.require(token,wid,null);
        Settings old=settings(wid);
        if(!actor.permissions().contains("MANAGE_REPORTS")&&(!actor.permissions().contains("COMMISSION_CONFIGURE")||
            old.sla!=in.sla||old.stale!=in.stale||old.minimum!=in.minimum||old.leaderboard!=in.leaderboard||!old.bands.equals(in.bands)))throw ReportScope.denied();
        if((old.enabled!=in.enabled||old.own!=in.own)&&!actor.permissions().contains("COMMISSION_CONFIGURE"))throw ReportScope.denied();
        if(in.enabled && (!old.enabled || old.own!=in.own)) iam.feature(wid,"COMMISSION_REPORTING");
        if(in.sla<1||in.stale<1||in.minimum<1||in.bands==null||in.bands.isEmpty()||in.bands.size()>12||
           !in.bands.equals(in.bands.stream().filter(x->x!=null&&x>0).sorted().distinct().toList()))throw bad("Use positive targets and increasing hour boundaries.");
        if(db.update("""
            update workspace set sla_minutes=?,stale_hours=?,age_hours=?,min_sample=?,show_leaderboard=?,commissions_enabled=?,
            show_own_commission=?,report_version=report_version+1 where id=? and report_version=?
            """,in.sla,in.stale,in.bands.toArray(Integer[]::new),in.minimum,in.leaderboard,in.enabled,in.own,wid,in.version)==0)
            throw conflict("Settings changed. Refresh and retry.");
        iam.audit(wid,actor.user().id(),"REPORT_SETTINGS","workspace",wid,in,null);
        return settings(wid);
    }
    String encode(Object object){
        try{return json.writeValueAsString(object);}catch(IOException ex){throw new IllegalStateException(ex);}
    }
    List<CommissionPlan> plans(UUID wid,LocalDate day) {
        String latest="""
            select rules from (select distinct on(id) * from commission_plan where workspace_id=? %s order by id,version desc) v
            """;
        return db.query(latest.formatted(day==null?"":"and starts<=?")+(day==null?" order by name":" where active and (ends is null or ends>=?)"),
            (r,n)->{try{return json.readValue(r.getString(1),CommissionPlan.class);}catch(IOException ex){throw new IllegalStateException(ex);}},
            day==null?new Object[]{wid}:new Object[]{wid,day,day});
    }
    private void validateIds(UUID wid,String table,Set<UUID> ids){
        if(!ids.isEmpty()&&db.queryForObject("select count(*) from "+table+" where workspace_id=? and id=any(?)",Integer.class,wid,ids.toArray(UUID[]::new))!=ids.size())
            throw bad("Select valid workspace entries.");
    }
    @Transactional
    public UUID publish(String token,UUID wid,CommissionPlan p){
        var a=iam.require(token,wid,"COMMISSION_CONFIGURE");
        p.validate();
        validateIds(wid,"team",p.teams());
        validateIds(wid,"sales_pipeline",p.pipelines());
        var services=new HashSet<>(p.services());
        p.prices().forEach(price->services.add(price.service()));
        validateIds(wid,"workspace_service",services);
        if(!p.reps().isEmpty()&&!members(wid).stream().map(m->m.get("id")).toList().containsAll(p.reps()))throw bad("Select active representatives.");
        UUID id=p.id()==null?UUID.randomUUID():p.id();
        db.queryForObject("select id from workspace where id=? for update",UUID.class,wid);
        int last=db.queryForObject("select coalesce(max(version),0) from commission_plan where workspace_id=? and id=?",Integer.class,wid,id);
        if(last!=p.version()||p.id()!=null&&last==0)throw conflict("Plan changed or unavailable. Refresh first.");
        db.update("""
            insert into commission_plan(workspace_id,id,version,name,active,starts,ends,rules,created_by)
            values(?,?,?,?,?,?,?,?::jsonb || jsonb_build_object('id',?::uuid,'version',?::int),?)
            """,wid,id,last+1,p.name(),p.active(),p.starts(),p.ends(),encode(p),id,last+1,a.user().id());
        iam.audit(wid,a.user().id(),"COMMISSION_PLAN_VERSION","commission_plan",id,Map.of("version",last+1,"active",p.active()),null);
        return id;
    }
}
