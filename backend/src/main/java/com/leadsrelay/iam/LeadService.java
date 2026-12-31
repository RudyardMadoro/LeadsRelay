package com.leadsrelay.iam;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.*;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class LeadService {
    private final PipelineService pipelineService;
    private final RoutingService routing;
    private final ServiceCatalogue catalogue;
    private final JdbcTemplate db; private final IamService iam; private final ObjectMapper json; private final WorkService work; private final LeadAccessPolicy accessPolicy; private final MessagingConsentService consent;
    LeadService(PipelineService pipelineService,RoutingService routing,ServiceCatalogue catalogue,JdbcTemplate db,IamService iam,ObjectMapper json,WorkService work,LeadAccessPolicy accessPolicy,MessagingConsentService consent){this.pipelineService=pipelineService;this.routing=routing;this.catalogue=catalogue;this.consent=consent;this.db=db;this.iam=iam;this.json=json;this.work=work;this.accessPolicy=accessPolicy;}

    public List<Map<String,Object>> services(String token,UUID wid,boolean includeInactive){iam.require(token,wid,"VIEW_SALES_DATA");return db.query("select id,name,active from workspace_service where workspace_id=? and (? or active) order by active desc,lower(name),id",(rs,n)->Map.of("id",rs.getObject(1,UUID.class),"name",rs.getString(2),"active",rs.getBoolean(3)),wid,includeInactive);}
    @Transactional public Map<String,Object> createService(String token,UUID wid,String name){
        return catalogue.create(iam.require(token,wid,"MANAGE_SALES"),name);
    }
    @Transactional public void deactivateService(String token,UUID wid,UUID id){
        catalogue.deactivate(iam.require(token,wid,"MANAGE_SALES"),id);
    }

    public List<Map<String,Object>> findContacts(String token,UUID wid,String query){var a=iam.require(token,wid,"VIEW_SALES_DATA");String q=Objects.toString(query,"").trim();if(q.isEmpty())return List.of();String email=email(q),phone=phone(q),like="%"+q.toLowerCase(Locale.ROOT)+"%";return db.query("select c.id,c.display_name,c.company_name,c.email,c.phone,c.instagram_username from contact c where c.workspace_id=? and "+accessPolicy.contactPredicate(a,"c")+" and (lower(c.display_name) like ? or lower(coalesce(c.company_name,'')) like ? or c.normalized_email=? or c.normalized_phone=? or lower(c.instagram_username)=? or exists(select 1 from contact_channel_identity i where i.workspace_id=c.workspace_id and i.contact_id=c.id and lower(i.username)=?)) order by lower(c.display_name),c.id limit 20",(r,n)->{var m=contact(r,n);m.put("instagramUsername",r.getString(6));return m;},wid,like,like,email,phone,q.replaceFirst("^@","").toLowerCase(Locale.ROOT),q.replaceFirst("^@","").toLowerCase(Locale.ROOT));}
    public List<Map<String,Object>> duplicates(String token,UUID wid,String rawEmail,String rawPhone){var a=iam.require(token,wid,"VIEW_SALES_DATA");String e=email(rawEmail),p=phone(rawPhone);if(e==null&&p==null)return List.of();return db.query("select c.id,c.display_name,c.company_name,c.email,c.phone,(c.normalized_email is not null and c.normalized_email=?) email_match,(c.normalized_phone is not null and c.normalized_phone=?) phone_match from contact c where c.workspace_id=? and "+accessPolicy.contactPredicate(a,"c")+" and ((? and c.normalized_email=?) or (? and c.normalized_phone=?)) order by lower(c.display_name),c.id",(rs,n)->{var m=contact(rs,n);List<String> reasons=new ArrayList<>();if(rs.getBoolean(6))reasons.add("EMAIL");if(rs.getBoolean(7))reasons.add("PHONE");m.put("matchReasons",reasons);return m;},e,p,wid,e!=null,e,p!=null,p);}
    public List<Map<String,Object>> related(String token,UUID wid,UUID contact,UUID service){var a=iam.require(token,wid,"VIEW_SALES_DATA");if(!accessPolicy.canAccessContact(a,contact))throw hidden();return db.query("select l.id,l.title,s.name,l.created_at from lead l join workspace_service s on s.workspace_id=l.workspace_id and s.id=l.service_id where l.workspace_id=? and l.contact_id=? and "+accessPolicy.leadPredicate(a,"l")+" and (cast(? as uuid) is null or l.service_id=?) order by l.created_at desc,l.id desc limit 20",(rs,n)->Map.of("id",rs.getObject(1,UUID.class),"title",rs.getString(2),"serviceName",rs.getString(3),"createdAt",rs.getObject(4)),wid,contact,service,service);}

    @Transactional public Map<String,Object> create(String token,UUID wid,Create in,String requestKey){
        return create(token,wid,in,requestKey,null);
    }

    @Transactional public Map<String,Object> create(String token,UUID wid,Create in,String requestKey,MessagingConsentService.Evidence evidence){var a=iam.require(token,wid,"VIEW_SALES_DATA");if(requestKey!=null&&!requestKey.isBlank()){db.query("select pg_advisory_xact_lock(hashtextextended(?,0))",r->{},wid+"-"+requestKey);
            var old=db.query("select lead_id from lead_request where workspace_id=? and request_key=?",(rs,n)->rs.getObject(1,UUID.class),wid,requestKey);if(!old.isEmpty())return creationResult(token,a,old.getFirst());}iam.feature(wid,"LEAD_MANAGEMENT","MANUAL_LEAD_CAPTURE");
        if(in.customValues()!=null&&!in.customValues().isEmpty()) iam.feature(wid,"CUSTOM_FIELDS");
        UUID contactId=in.contactId();boolean newContact=contactId==null;if(newContact){if(in.contact()==null)throw bad("A new contact is required");contactId=insertContact(wid,in.contact(),a.user().id());}else if(!accessPolicy.canAccessContact(a,contactId))throw hidden();
        UUID leadId=insertOpportunity(wid,contactId,in,"MANUAL",a.user().id());
        pipelineService.manual(wid,leadId,in.pipelineId(),in.customValues());
        if(requestKey!=null&&!requestKey.isBlank())db.update("insert into lead_request(workspace_id,request_key,lead_id) values(?,?,?)",wid,requestKey,leadId);if(newContact)iam.audit(wid,a.user().id(),"CONTACT_CREATED","contact",contactId,Map.of(),null);iam.audit(wid,a.user().id(),"LEAD_CREATED","lead",leadId,Map.of("contactId",contactId,"serviceId",in.serviceId(),"intakeSource","MANUAL"),null);activity(wid,leadId,"LEAD_CREATED",a,Map.of("stage",LeadWorkflow.NEW,"intakeSource","MANUAL"));
        var owner=in.ownerMembershipId();
        if (owner!=null) {
            if(!a.permissions().contains("MANAGE_SALES") && !owner.equals(a.membershipId()))
                throw new ApiException(HttpStatus.FORBIDDEN,"FORBIDDEN","Only a manager may select another owner.");
            if(!owner.equals(a.membershipId()) && !"WORKSPACE_ADMIN".equals(a.role()) && !Boolean.TRUE.equals(db.queryForObject("""
                select exists(select from manager_team mt join team_member tm using(workspace_id,team_id)
                    join team t on t.workspace_id=tm.workspace_id and t.id=tm.team_id
                    where mt.workspace_id=? and mt.manager_membership_id=? and tm.membership_id=? and t.archived_at is null)
                """,Boolean.class,wid,a.membershipId(),owner))) throw hidden();
            ensureEligible(wid,leadId,owner);
        } else if(Boolean.TRUE.equals(db.queryForObject("""
            select not automatic_routing and sales_eligible(id,?,?) from workspace where id=?
            """,Boolean.class,in.serviceId(),a.membershipId(),wid))) owner=a.membershipId();
        if(owner!=null) {
            String reason=in.ownerMembershipId()==null?"Manual intake creator":"Explicit manual assignment";
            db.update("update lead set unassigned_since=null,unassigned_reason=null where workspace_id=? and id=?",wid,leadId);
            promoteOrInsert(wid,leadId,owner,a,reason);
            assignmentEvents(wid,leadId,a,"OWNER_ASSIGNED",Map.of("newOwnerMembershipId",owner,"reason",reason),reason);
            if(!owner.equals(a.membershipId())) work.notifyOwner(wid,leadId,owner);
        }
        if(evidence!=null)consent.save(a,contactId,leadId,evidence);
        routing.intake(wid,leadId,requestKey);
        return creationResult(token,a,leadId);
    }

    private Map<String,Object> creationResult(String token,IamService.Access a,UUID id) {
        if(accessPolicy.canAccessLead(a,id)) return detail(token,a.workspaceId(),id);
        if(!db.queryForObject("select exists(select from lead where workspace_id=? and id=? and created_by=?)",
                Boolean.class,a.workspaceId(),id,a.user().id())) throw hidden();
        return Map.of("id",id,"restricted",true);
    }

    private static final String LEAD_PROJECTION="""
        select l.id,l.title,l.enquiry_summary,l.status::text,l.intake_source::text,l.marketing_channel,l.campaign,
            l.created_at,l.updated_at,c.id,c.display_name,c.company_name,c.email,c.phone,s.id,s.name,s.active,
            l.qualification_summary,l.outcome,l.loss_reason,l.closed_at,l.version,l.intake_channel,l.estimated_budget,
            c.instagram_username,l.pipeline_id,l.stage_id,st.name,l.field_review_required
        from lead l join contact c on c.workspace_id=l.workspace_id and c.id=l.contact_id
        join workspace_service s on s.workspace_id=l.workspace_id and s.id=l.service_id
        join pipeline_stage st on st.workspace_id=l.workspace_id and st.id=l.stage_id
        """;

    public Map<String,Object> detail(String token,UUID wid,UUID id) {
        var a=iam.require(token,wid,"VIEW_SALES_DATA");
        requireLeadAccess(a,id);
        var result=db.query(LEAD_PROJECTION+" where l.workspace_id=? and l.id=?",(rs,n)->{
            var item=lead(rs);
            item.put("estimatedBudget",rs.getBigDecimal(24));
            if(rs.getString(25)!=null) {
                var contact=new LinkedHashMap<String,Object>();
                ((Map<?,?>)item.get("contact")).forEach((k,v)->contact.put(k.toString(),v));
                contact.put("instagramUsername",rs.getString(25));
                item.put("contact",contact);
            }
            return item;
        },wid,id).stream().findFirst().orElseThrow(this::hidden);
        decorateAssignments(wid,List.of(result));
        result.put("customFields",leadFields(wid,id));
        pipelineService.detail(wid,id,result);
        if("WON".equals(result.get("status")) && a.permissions().contains("VIEW_FINANCIALS")){
            db.queryForList("""
                select e.deal::text as deal,e.currency,e.reference,e.notes,owner.name as credited,
                    original.name as original,closer.name as closer,actor.display_name as recorded_by
                from sale_event e join lead l on l.workspace_id=e.workspace_id and l.id=e.lead_id and l.closed_at=e.occurred_at
                left join report_member owner on owner.workspace_id=e.workspace_id and owner.id=e.owner_id
                left join report_member original on original.workspace_id=e.workspace_id and original.id=e.original_id
                left join report_member closer on closer.workspace_id=e.workspace_id and closer.id=e.closer_id
                left join app_user actor on actor.id=e.actor_id
                where e.workspace_id=? and e.lead_id=? and e.outcome='WON' order by e.lead_version desc limit 1
                """,wid,id).stream().findFirst().ifPresent(sale->result.put("sale",sale));
        }
        return result;
    }

    @Transactional
    public Map<String,Object> editFields(String token,UUID wid,UUID id,long version,Map<UUID,Object> values) {
        var actor=iam.require(token,wid,"VIEW_SALES_DATA");
        requireLeadAccess(actor,id);
        pipelineService.edit(wid,id,version,values);
        activity(wid,id,"LEAD_FIELDS_UPDATED",actor,Map.of("fieldCount",values.size()));
        return detail(token,wid,id);
    }

    List<Map<String,Object>> leadFields(UUID wid,UUID id) {
        return db.query("""
            select d.id,d.label,d.field_type,v.value::text from lead_custom_field_value v
            join workspace_custom_field d on d.workspace_id=v.workspace_id and d.id=v.field_id
            where v.workspace_id=? and v.lead_id=? order by d.display_order,lower(d.label),d.id
            """,(rs,n)->{
                try {
                    Object value=json.readerFor(Object.class).with(com.fasterxml.jackson.databind.DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS).readValue(rs.getString(4));
                    return Map.of("id",rs.getObject(1),"label",rs.getString(2),"type",rs.getString(3),"value",value);
                } catch (JsonProcessingException e) { throw new IllegalStateException("Invalid stored custom field",e); }
            },wid,id);
    }
    public Map<String,Object> list(String token,UUID wid,String search,UUID service,String source,String campaign,String status,int page,int size) {
        return scopedList(token,wid,search,service,source,campaign,status,page,size,false);
    }
    public Map<String,Object> pipeline(String token,UUID wid,String search,UUID service,String source,String campaign) {
        return scopedPipeline(token,wid,search,service,source,campaign);
    }

    record LeadFilter(UUID pipelineId,UUID stageId,UUID customFieldId,String customValue) {
        static final LeadFilter NONE=new LeadFilter(null,null,null,null);
        String predicate() {
            return """
                and (?::uuid is null or l.pipeline_id=?)
                and (?::uuid is null or l.stage_id=?)
                and (?::uuid is null or exists(select 1 from lead_custom_field_value cf
                  where cf.workspace_id=l.workspace_id and cf.lead_id=l.id and cf.field_id=?
                  and lower(cf.value #>> '{}') like ?))
                """;
        }
        Object[] args() {
            return new Object[]{pipelineId,pipelineId,stageId,stageId,customFieldId,customFieldId,
                "%"+Objects.toString(customValue,"").strip().toLowerCase(Locale.ROOT)+"%"};
        }
    }

    public Map<String,Object> scopedList(String token,UUID wid,String search,UUID service,String source,String campaign,String status,int page,int size,boolean assignedToMe){
        return scopedList(token,wid,search,service,source,campaign,status,page,size,assignedToMe,null,null,null,null);
    }
    public Map<String,Object> scopedList(String token,UUID wid,String search,UUID service,String source,String campaign,String status,
            int page,int size,boolean assignedToMe,String pageId,String formId,java.time.LocalDate from,java.time.LocalDate to){
        return scopedList(token,wid,search,service,source,campaign,status,page,size,assignedToMe,pageId,formId,from,to,LeadFilter.NONE);
    }
    public Map<String,Object> scopedList(String token,UUID wid,String search,UUID service,String source,String campaign,String status,
            int page,int size,boolean assignedToMe,String pageId,String formId,java.time.LocalDate from,java.time.LocalDate to,LeadFilter filter){
        var a=iam.require(token,wid,"VIEW_SALES_DATA");int safeSize=Math.min(Math.max(size,1),100),safePage=Math.max(page,0);String q=blank(search),like=q==null?null:"%"+q.toLowerCase(Locale.ROOT)+"%",camp=blank(campaign);Object[] args=filterArgs(wid,q,like,email(q),phone(q),service,source,camp,status);String scope=accessPolicy.leadPredicate(a,"l");if(assignedToMe)scope+=" and exists(select 1 from lead_assignment mine where mine.workspace_id=l.workspace_id and mine.lead_id=l.id and mine.membership_id='"+a.membershipId()+"'::uuid and mine.ended_at is null)";String scopedWhere=where()+" and ("+scope+")";
        if (blank(pageId)!=null || blank(formId)!=null || from!=null || to!=null) {
            scopedWhere+=" and exists(select 1 from facebook_lead_submission s where s.workspace_id=l.workspace_id and s.lead_id=l.id";
            if (blank(pageId)!=null) {scopedWhere+=" and s.page_id=?";args=append(args,pageId);}
            if (blank(formId)!=null) {scopedWhere+=" and s.external_form_id=?";args=append(args,formId);}
            var zone=java.time.ZoneId.of(db.queryForObject("select timezone from workspace where id=?",String.class,wid));
            if (from!=null) {scopedWhere+=" and coalesce(s.submitted_at,s.received_at)>=?";args=append(args,from.atStartOfDay(zone).toOffsetDateTime());}
            if (to!=null) {scopedWhere+=" and coalesce(s.submitted_at,s.received_at)<?";args=append(args,to.plusDays(1).atStartOfDay(zone).toOffsetDateTime());}
            scopedWhere+=")";
        }
        scopedWhere+=" "+filter.predicate();
        args=append(args,filter.args());
        Long total=db.queryForObject("select count(*) from lead l join contact c on c.workspace_id=l.workspace_id and c.id=l.contact_id"
            +scopedWhere,Long.class,args);
        var items=db.query(LEAD_PROJECTION+scopedWhere+" order by l.created_at desc,l.id desc limit ? offset ?",
            (rs,n)->lead(rs),append(args,safeSize,safePage*safeSize));
        decorateAssignments(wid,items);
        return Map.of("items",items,"page",safePage,"size",safeSize,"total",total==null?0:total);
    }

    public Map<String,Object> scopedPipeline(String token,UUID wid,String search,UUID service,String source,String campaign) {
        return scopedPipeline(token,wid,search,service,source,campaign,LeadFilter.NONE);
    }
    @Transactional(readOnly=true,isolation=org.springframework.transaction.annotation.Isolation.REPEATABLE_READ)
    public Map<String,Object> scopedPipeline(String token,UUID wid,String search,UUID service,String source,String campaign,LeadFilter filter) {
        var a=iam.require(token,wid,"VIEW_SALES_DATA");
        String q=blank(search),like=q==null?null:"%"+q.toLowerCase(Locale.ROOT)+"%";
        Object[] args=append(filterArgs(wid,q,like,email(q),phone(q),service,source,blank(campaign),null),filter.args());
        var items=db.query(LEAD_PROJECTION+where()+" and ("+accessPolicy.leadPredicate(a,"l")+") "+filter.predicate()
            +" order by l.updated_at desc,l.id desc",(r,n)->lead(r),args);
        decorateAssignments(wid,items);
        Map<UUID,List<Map<String,Object>>> grouped=new HashMap<>();
        for(var item:items) grouped.computeIfAbsent((UUID)item.get("stageId"),k->new ArrayList<>()).add(item);
        var stages=new ArrayList<Map<String,Object>>();
        db.query("""
            select s.id,s.category,s.name,s.colour,p.id,p.archived or s.archived
            from pipeline_stage s join sales_pipeline p on p.workspace_id=s.workspace_id and p.id=s.pipeline_id
            where s.workspace_id=? and (?::uuid is null or p.id=?)
            order by p.archived,lower(p.name),p.id,s.display_order
            """,r->{
                UUID id=r.getObject(1,UUID.class);
                var cards=grouped.getOrDefault(id,List.of());
                if(!r.getBoolean(6) || !cards.isEmpty()) stages.add(Map.of("id",r.getString(2),"stageId",id,
                    "name",r.getString(3),"colour",r.getString(4),"pipelineId",r.getObject(5),"count",cards.size(),"items",cards));
            },wid,filter.pipelineId(),filter.pipelineId());
        return Map.of("stages",stages);
    }

    @Transactional public Map<String,Object> moveAuthorized(String token,UUID wid,UUID id,String target,String qualification,long version){requireLeadAccess(iam.require(token,wid,"VIEW_SALES_DATA"),id);return move(token,wid,id,target,qualification,version);}
    @Transactional public Map<String,Object> closeSale(String token,UUID wid,UUID id,String qualification,long version,CommissionPlan.Closing sale){
        var actor=iam.require(token,wid,"VIEW_SALES_DATA");
        requireLeadAccess(actor,id);
        pipelineService.transition(actor,id,version,"LEAD_WON","WON",qualification,null,sale);
        return detail(token,wid,id);
    }
    @Transactional public Map<String,Object> winAuthorized(String token,UUID wid,UUID id,String qualification,long version){requireLeadAccess(iam.require(token,wid,"VIEW_SALES_DATA"),id);return win(token,wid,id,qualification,version);}
    @Transactional public Map<String,Object> loseAuthorized(String token,UUID wid,UUID id,String reason,long version){requireLeadAccess(iam.require(token,wid,"VIEW_SALES_DATA"),id);return lose(token,wid,id,reason,version);}
    @Transactional public Map<String,Object> reopenAuthorized(String token,UUID wid,UUID id,String reason,long version){requireLeadAccess(iam.require(token,wid,"VIEW_SALES_DATA"),id);return reopen(token,wid,id,reason,version);}

    public Map<String,Object> timeline(String token,UUID wid,UUID leadId,int page,int size){var a=iam.require(token,wid,"VIEW_SALES_DATA");requireLeadAccess(a,leadId);int n=Math.min(Math.max(size,1),100),p=Math.max(page,0);String events=a.permissions().contains("VIEW_ROUTING_HISTORY")?"":" and event_type<>'ROUTING_DECISION'";
        Long total=db.queryForObject("select count(*) from lead_activity where workspace_id=? and lead_id=?"+events,Long.class,wid,leadId);var items=db.query("select a.id,a.event_type::text,a.occurred_at,a.actor_user_id,a.actor_label,a.details from lead_activity a where a.workspace_id=? and a.lead_id=?"+events+" order by a.occurred_at desc,a.id desc limit ? offset ?",(rs,row)->Map.<String,Object>of("id",rs.getObject(1),"eventType",rs.getString(2),"occurredAt",rs.getObject(3),"actorUserId",Objects.toString(rs.getObject(4),""),"actorLabel",rs.getString(5),"details",jsonMap(rs.getString(6))),wid,leadId,n,p*n);return Map.of("items",items,"page",p,"size",n,"total",total==null?0:total);}

    public List<Map<String,Object>> eligibleManaged(String token,UUID wid,UUID leadId,String search,UUID serviceId) {
        var actor=iam.require(token,wid,"MANAGE_SALES");
        if (!actor.permissions().contains("VIEW_SALES_DATA")) throw hidden();
        UUID team=null;
        if(leadId!=null) {
            requireManageScope(actor,leadId);
            var row=db.queryForMap("select queue_team_id,service_id from lead where workspace_id=? and id=?",wid,leadId);
            team=(UUID)row.get("queue_team_id");
            serviceId=(UUID)row.get("service_id");
        }
        String q="%"+Objects.toString(search,"").trim().toLowerCase(Locale.ROOT)+"%";
        return db.query("""
            select m.id,u.id,u.display_name,u.email,m.role::text
            from workspace_membership m join app_user u on u.id=m.user_id
            where m.workspace_id=? and m.status='ACTIVE' and u.suspended_at is null and m.role in ('SALES_REPRESENTATIVE','SALES_MANAGER')
            and (lower(u.display_name) like ? or lower(u.email) like ?)
            and (?::uuid is null or sales_eligible(m.workspace_id,?,m.id))
            and (?::uuid is null or exists(select from team_member tm where tm.workspace_id=m.workspace_id
                and tm.team_id=? and tm.membership_id=m.id))
            and (? or m.id=? or exists(select from manager_team mt join team_member tm using(workspace_id,team_id)
                 join team t on t.workspace_id=mt.workspace_id and t.id=mt.team_id where mt.workspace_id=m.workspace_id
                 and mt.manager_membership_id=? and tm.membership_id=m.id and t.archived_at is null))
            order by lower(u.display_name),m.id limit 50
            """,(r,n)->Map.of("membershipId",r.getObject(1),"userId",r.getObject(2),"displayName",r.getString(3),
                "email",r.getString(4),"role",r.getString(5)),wid,q,q,serviceId,serviceId,team,team,
                leadId!=null || "WORKSPACE_ADMIN".equals(actor.role()),actor.membershipId(),actor.membershipId());
    }

    public Map<String,Object> unassigned(String token,UUID wid,String search,UUID service,int page,int size) {
        return unassigned(token,wid,search,service,page,size,null,null,null,0,false);
    }

    public Map<String,Object> unassigned(String token,UUID wid,String search,UUID service,int page,int size,
            UUID team,String channel,String reason,int waitingMinutes,boolean workspaceQueue) {
        var a=iam.require(token,wid,"VIEW_SALES_DATA");
        int n=Math.clamp(size,1,100), p=Math.max(page,0);
        String base="""
            from lead l join contact c on c.workspace_id=l.workspace_id and c.id=l.contact_id
            join workspace w on w.id=l.workspace_id
            join workspace_service s on s.workspace_id=l.workspace_id and s.id=l.service_id
            left join team t on t.workspace_id=l.workspace_id and t.id=l.queue_team_id
            left join lateral (select d.outcome,d.occurred_at,d.reason from routing_decision d
                where d.workspace_id=l.workspace_id and d.lead_id=l.id order by d.occurred_at desc limit 1) d on true
            where l.workspace_id=? and l.unassigned_since is not null and
            """+queueVisibility(a);
        var teams=db.queryForList("select distinct t.id,t.name "+base+" and t.id is not null order by t.name",wid);
        var args=new ArrayList<Object>();
        args.add(wid);
        if(blank(search)!=null) {
            base+=" and (l.title ilike ? or c.display_name ilike ?)";
            args.add("%"+search.trim()+"%");args.add(args.getLast());
        }
        if(service!=null) {base+=" and l.service_id=?";args.add(service);}
        if(workspaceQueue) base+=" and l.queue_team_id is null";
        else if(team!=null) {base+=" and l.queue_team_id=?";args.add(team);}
        if(blank(channel)!=null) {base+=" and (l.intake_channel=? or l.intake_source::text=?)";args.add(channel);args.add(channel);}
        if(blank(reason)!=null) {base+=" and (l.unassigned_reason ilike ? or d.reason ilike ?)";args.add("%"+reason+"%");args.add(args.getLast());}
        if(waitingMinutes>0) {base+=" and l.unassigned_since<=current_timestamp-? * interval '1 minute'";args.add(waitingMinutes);}
        long total=db.queryForObject("select count(*) "+base,Long.class,args.toArray());
        var items=db.queryForList("""
            select l.id,l.title,s.name "serviceName",l.status::text stage,coalesce(t.name,'Workspace queue') "queueName",
                l.queue_team_id "teamId",l.unassigned_reason reason,l.unassigned_since "unassignedSince",
                l.self_claim_enabled and w.manual_claiming and sales_eligible(l.workspace_id,l.service_id,?) "selfClaimEnabled",
                l.version,l.intake_channel "intakeChannel",l.intake_source::text "intakeSource",l.created_at "createdAt",
                coalesce(d.outcome,'QUEUED') "routingStatus",d.occurred_at "lastAttemptAt",d.reason "routingReason"
            """+base+" order by l.unassigned_since,l.id limit ? offset ?",
            append(append(new Object[]{a.membershipId()},args.toArray()),n,(long)p*n));
        return Map.of("items",items,"page",p,"size",n,"total",total,"teams",teams);
    }

    @Transactional public Map<String,Object> claim(String token,UUID wid,UUID id,long version){var a=iam.require(token,wid,"VIEW_SALES_DATA");var q=db.query("select queue_team_id,self_claim_enabled and w.manual_claiming from lead l join workspace w on w.id=l.workspace_id where l.workspace_id=? and l.id=? and unassigned_since is not null for update of l",(rs,n)->new Object[]{rs.getObject(1,UUID.class),rs.getBoolean(2)},wid,id);if(q.isEmpty())throw conflict("This lead has already been claimed or assigned. Refresh the queue.");Object[] row=q.getFirst();if(!(boolean)row[1]||!serviceEligible(wid,id,a.membershipId())||!eligibleMember(wid,a.membershipId(),(UUID)row[0]))throw new ApiException(HttpStatus.FORBIDDEN,"FORBIDDEN","This queue does not allow you to claim this lead");int changed=db.update("update lead set unassigned_since=null,unassigned_reason=null,updated_at=current_timestamp,version=version+1 where workspace_id=? and id=? and version=? and unassigned_since is not null",wid,id,version);stale(changed);db.update("insert into lead_assignment(workspace_id,lead_id,membership_id,assignment_role,assigned_by,reason) values(?,?,?,'PRIMARY',?,'Self-claimed from queue')",wid,id,a.membershipId(),a.user().id());assignmentEvents(wid,id,a,"LEAD_CLAIMED",Map.of("newOwnerMembershipId",a.membershipId()),"Self-claimed from queue");return detail(token,wid,id);}

    @Transactional public Map<String,Object> assignOwner(String token,UUID wid,UUID id,UUID target,long version){var a=manager(token,wid,id);ensureEligible(wid,id,target);if(primary(wid,id)!=null)throw conflict("The lead already has a primary owner. Use transfer instead.");int changed=db.update("update lead set unassigned_since=null,unassigned_reason=null,updated_at=current_timestamp,version=version+1 where workspace_id=? and id=? and version=?",wid,id,version);stale(changed);promoteOrInsert(wid,id,target,a,"Assigned by manager");assignmentEvents(wid,id,a,"OWNER_ASSIGNED",Map.of("newOwnerMembershipId",target),null);return detail(token,wid,id);}
    @Transactional public Map<String,Object> addCollaborator(String token,UUID wid,UUID id,UUID target,long version){var a=manager(token,wid,id);iam.feature(wid,"MULTI_REP_ASSIGNMENT");ensureEligible(wid,id,target);if(Objects.equals(primary(wid,id),target))throw conflict("The primary owner cannot also be a collaborator");int changed=bump(wid,id,version);stale(changed);try{db.update("insert into lead_assignment(workspace_id,lead_id,membership_id,assignment_role,assigned_by) values(?,?,?,'COLLABORATOR',?)",wid,id,target,a.user().id());}catch(DataIntegrityViolationException e){throw conflict("That person already has an active assignment");}assignmentEvents(wid,id,a,"COLLABORATOR_ADDED",Map.of("membershipId",target),null);return detail(token,wid,id);}
    @Transactional public Map<String,Object> removeCollaborator(String token,UUID wid,UUID id,UUID target,long version){var a=manager(token,wid,id);int changed=bump(wid,id,version);stale(changed);if(db.update("update lead_assignment set ended_at=current_timestamp,ended_by=? where workspace_id=? and lead_id=? and membership_id=? and assignment_role='COLLABORATOR' and ended_at is null",a.user().id(),wid,id,target)==0)throw hidden();assignmentEvents(wid,id,a,"COLLABORATOR_REMOVED",Map.of("membershipId",target),null);return detail(token,wid,id);}
    @Transactional public Map<String,Object> transfer(String token,UUID wid,UUID id,UUID target,String reason,boolean retain,long version){return transfer(token,wid,id,target,reason,retain,version,List.of());}
    @Transactional public Map<String,Object> transfer(String token,UUID wid,UUID id,UUID target,String reason,boolean retain,long version,List<WorkService.TransferChange> taskChanges){String why=blank(reason);if(why==null)throw bad("A transfer reason is required");var a=manager(token,wid,id);ensureEligible(wid,id,target);UUID previous=primary(wid,id);if(previous==null)throw conflict("The lead has no primary owner. Assign it instead.");if(previous.equals(target))throw conflict("Choose a different primary owner");iam.feature(wid,"LEAD_HANDOVER");if(retain)iam.feature(wid,"MULTI_REP_ASSIGNMENT");work.validateTransfer(wid,id,target,previous,retain,taskChanges);int changed=bump(wid,id,version);stale(changed);db.update("update lead_assignment set ended_at=current_timestamp,ended_by=?,reason=? where workspace_id=? and lead_id=? and membership_id=? and ended_at is null",a.user().id(),why,wid,id,target);endPrimary(wid,id,previous,a,why);promoteOrInsert(wid,id,target,a,why);if(retain)db.update("insert into lead_assignment(workspace_id,lead_id,membership_id,assignment_role,assigned_by,reason) values(?,?,?,'COLLABORATOR',?,?)",wid,id,previous,a.user().id(),why);work.applyTransfer(wid,id,target,previous,retain,taskChanges,a);assignmentEvents(wid,id,a,"OWNER_TRANSFERRED",Map.of("previousOwnerMembershipId",previous,"newOwnerMembershipId",target,"retainedPreviousOwner",retain,"reason",why),why);return detail(token,wid,id);}

    @Transactional public Map<String,Object> move(String token,UUID wid,UUID id,String target,String qualification,long version) {
        return transition(token,wid,id,version,"STAGE_CHANGED",target,qualification,null);
    }
    @Transactional public Map<String,Object> win(String token,UUID wid,UUID id,String qualification,long version) {
        return transition(token,wid,id,version,"LEAD_WON","WON",qualification,null);
    }
    @Transactional public Map<String,Object> lose(String token,UUID wid,UUID id,String reason,long version) {
        return transition(token,wid,id,version,"LEAD_LOST","LOST",null,reason);
    }
    @Transactional public Map<String,Object> reopen(String token,UUID wid,UUID id,String reason,long version) {
        return transition(token,wid,id,version,"LEAD_REOPENED",null,null,reason);
    }
    @Transactional public Map<String,Object> lose(String token,UUID wid,UUID id,String reason,long version,String qualification) {
        return transition(token,wid,id,version,"LEAD_LOST","LOST",qualification,reason);
    }
    @Transactional public Map<String,Object> reopen(String token,UUID wid,UUID id,String reason,long version,String qualification) {
        return transition(token,wid,id,version,"LEAD_REOPENED",null,qualification,reason);
    }
    private Map<String,Object> transition(String token,UUID wid,UUID id,long version,String command,String target,
                                          String qualification,String reason) {
        var actor=iam.require(token,wid,"VIEW_SALES_DATA");
        requireLeadAccess(actor,id);
        pipelineService.transition(actor,id,version,command,target,qualification,reason,null);
        return detail(token,wid,id);
    }

    private IamService.Access manager(String token,UUID wid,UUID leadId){var a=iam.require(token,wid,"MANAGE_SALES");requireManageScope(a,leadId);return a;}
    private void requireManageScope(IamService.Access a,UUID leadId){if(!accessPolicy.canAccessLead(a,leadId))throw hidden();}
    private void requireLeadAccess(IamService.Access a,UUID leadId){if(!accessPolicy.canAccessLead(a,leadId))throw hidden();}
    private String queueVisibility(IamService.Access a){return accessPolicy.queuePredicate(a,"l");}
    private boolean eligibleMember(UUID wid,UUID member,UUID team){return db.queryForObject("select count(*) from workspace_membership m where m.workspace_id=? and m.id=? and m.status='ACTIVE' and m.role in ('SALES_REPRESENTATIVE','SALES_MANAGER') and (cast(? as uuid) is null or exists(select 1 from team_member tm where tm.workspace_id=m.workspace_id and tm.team_id=? and tm.membership_id=m.id))",Integer.class,wid,member,team,team)>0;}
    private void ensureEligible(UUID wid,UUID lead,UUID member){UUID team=db.queryForObject("select queue_team_id from lead where workspace_id=? and id=?",UUID.class,wid,lead);if(!eligibleMember(wid,member,team) || !serviceEligible(wid,lead,member))throw bad("The assignee must be an active, eligible workspace sales member");}
    private UUID primary(UUID wid,UUID lead){return db.query("select membership_id from lead_assignment where workspace_id=? and lead_id=? and assignment_role='PRIMARY' and ended_at is null",(rs,n)->rs.getObject(1,UUID.class),wid,lead).stream().findFirst().orElse(null);}
    private int bump(UUID wid,UUID lead,long version){return db.update("update lead set updated_at=current_timestamp,version=version+1 where workspace_id=? and id=? and version=?",wid,lead,version);}
    private void promoteOrInsert(UUID wid,UUID lead,UUID member,IamService.Access actor,String reason) {
        UUID by=actor==null?null:actor.user().id();
        db.update("update lead_assignment set ended_at=current_timestamp,ended_by=? where workspace_id=? and lead_id=? and membership_id=? and ended_at is null and assignment_role='COLLABORATOR'",by,wid,lead,member);
        db.update("insert into lead_assignment(workspace_id,lead_id,membership_id,assignment_role,assigned_by,reason) values(?,?,?,'PRIMARY',?,?)",wid,lead,member,by,reason);
    }

    private boolean serviceEligible(UUID wid,UUID lead,UUID member){
        return Boolean.TRUE.equals(db.queryForObject("select sales_eligible(workspace_id,service_id,?) from lead where workspace_id=? and id=?",
            Boolean.class,member,wid,lead));
    }

    // Called under the routing transaction's lead lock, after target validation and queue update.
    void applyRouting(UUID wid,UUID lead,UUID target,UUID previous,String reason,IamService.Access actor) {
        if(previous!=null) {
            if(actor==null) throw conflict("An existing owner requires a confirmed handover.");
            endPrimary(wid,lead,previous,actor,reason);
        }
        if(target!=null) {
            promoteOrInsert(wid,lead,target,actor,reason);
            db.update("update lead_assignment set entry_method='AUTOMATIC' where workspace_id=? and lead_id=? and membership_id=? and ended_at is null",wid,lead,target);
            work.notifyOwner(wid,lead,target);
        }
        if(previous!=null) work.applyTransfer(wid,lead,target,previous,false,List.of(),actor);
        var details=new LinkedHashMap<String,Object>();
        if(previous!=null) details.put("previousOwnerMembershipId",previous);
        if(target!=null) details.put("newOwnerMembershipId",target);
        String event=previous==null?"OWNER_ASSIGNED":target==null?"OWNER_UNASSIGNED":"OWNER_TRANSFERRED";
        if(actor!=null) assignmentEvents(wid,lead,actor,event,details,reason);
        else iam.audit(wid,null,event,"lead_assignment",lead,details,reason);
    }

    private void endPrimary(UUID wid,UUID lead,UUID previous,IamService.Access actor,String reason) {
        stale(db.update("""
            update lead_assignment set ended_at=clock_timestamp(),ended_by=?,reason=? where workspace_id=? and lead_id=?
                and membership_id=? and assignment_role='PRIMARY' and ended_at is null
            """,actor.user().id(),reason,wid,lead,previous));
    }

    private void assignmentEvents(UUID wid,UUID lead,IamService.Access actor,String type,Map<String,Object> details,String reason){
        if ("OWNER_TRANSFERRED".equals(type) && Boolean.TRUE.equals(db.queryForObject(
                "select exists(select 1 from conversation where workspace_id=? and lead_id=? and channel='INSTAGRAM')",
                Boolean.class,wid,lead))) {
            details=new LinkedHashMap<>(details);
            details.put("channel","INSTAGRAM");
        }
        activity(wid,lead,type,actor,details);
        iam.audit(wid,actor.user().id(),type,"lead_assignment",lead,details,reason);
    }
    private void decorateAssignments(UUID wid,List<Map<String,Object>> items) {
        if(items.isEmpty()) return;
        UUID[] ids=items.stream().map(x->(UUID)x.get("id")).toArray(UUID[]::new);
        Map<UUID,List<Map<String,Object>>> byLead=new HashMap<>();
        db.query("""
            select la.lead_id,la.membership_id,la.assignment_role::text,u.display_name from lead_assignment la
            join workspace_membership m on m.id=la.membership_id and m.workspace_id=la.workspace_id
            join app_user u on u.id=m.user_id where la.workspace_id=? and la.lead_id=any(?) and la.ended_at is null
            order by lower(u.display_name),m.id
            """,rs->{ byLead.computeIfAbsent(rs.getObject(1,UUID.class),k->new ArrayList<>())
                .add(Map.of("membershipId",rs.getObject(2),"role",rs.getString(3),"displayName",rs.getString(4))); },wid,ids);
        for(var lead:items) {
            var rows=byLead.getOrDefault(lead.get("id"),List.of());
            lead.put("primaryOwner",rows.stream().filter(x->x.get("role").equals("PRIMARY")).findFirst().orElse(null));
            lead.put("collaborators",rows.stream().filter(x->x.get("role").equals("COLLABORATOR")).toList());
        }
    }

    UUID insertContact(UUID wid, ContactInput contact, UUID actor) {
        String normalizedEmail = email(contact.email()), normalizedPhone = phone(contact.phone());
        String handle = blank(contact.instagramUsername());
        if (handle != null) {
            handle = handle.replaceFirst("^@", "");
            if (!handle.matches("[A-Za-z0-9_.]{1,30}")) throw bad("Enter a valid Instagram username.");
        }
        if (normalizedEmail == null && normalizedPhone == null && handle == null)
            throw bad("Provide an email, phone number or Instagram username");
        UUID id = UUID.randomUUID();
        db.update("""
            insert into contact(id,workspace_id,display_name,company_name,email,normalized_email,phone,normalized_phone,created_by,instagram_username,city,state_region,country)
            values(?,?,?,?,?,?,?,?,?,?,?,?,?)
            """, id,wid,clean(contact.displayName()),blank(contact.companyName()),blank(contact.email()),normalizedEmail,
            blank(contact.phone()),normalizedPhone,actor,handle,blank(contact.city()),blank(contact.region()),blank(contact.country()));
        return id;
    }

    UUID insertOpportunity(UUID wid, UUID contact, Create input, String source, UUID actor) {
        UUID id = UUID.randomUUID();
        int inserted = db.update("""
            insert into lead(id,workspace_id,contact_id,service_id,title,enquiry_summary,intake_source,marketing_channel,campaign,created_by)
            select ?,workspace_id,?,id,?,?,?::lead_intake_source,?,?,? from workspace_service where workspace_id=? and id=? and active
            """, id,contact,clean(input.title()),blank(input.summary()),source,blank(input.marketingChannel()),blank(input.campaign()),
            actor,wid,input.serviceId());
        if (inserted == 0) throw hidden();
        return id;
    }

    public record ContactInput(String displayName,String companyName,String email,String phone,String instagramUsername,
                               String city,String region,String country){
        public ContactInput(String displayName,String companyName,String email,String phone,String instagramUsername) {
            this(displayName,companyName,email,phone,instagramUsername,null,null,null);
        }
        public ContactInput(String displayName,String companyName,String email,String phone) {
            this(displayName,companyName,email,phone,null);
        }
    }
    public record Create(UUID contactId,ContactInput contact,UUID serviceId,String title,String summary,
                         String marketingChannel,String campaign,UUID ownerMembershipId,UUID pipelineId,Map<UUID,Object> customValues) {
        public Create(UUID contactId,ContactInput contact,UUID serviceId,String title,String summary,String marketingChannel,String campaign) {
            this(contactId,contact,serviceId,title,summary,marketingChannel,campaign,null,null,null);
        }
        public Create(UUID contactId,ContactInput contact,UUID serviceId,String title,String summary,String marketingChannel,String campaign,UUID owner) {
            this(contactId,contact,serviceId,title,summary,marketingChannel,campaign,owner,null,null);
        }
    }
    private LinkedHashMap<String,Object> contact(java.sql.ResultSet rs,int n)throws java.sql.SQLException{var m=new LinkedHashMap<String,Object>();m.put("id",rs.getObject(1,UUID.class));m.put("displayName",rs.getString(2));m.put("companyName",rs.getString(3));m.put("email",rs.getString(4));m.put("phone",rs.getString(5));return m;}
    private Map<String,Object> lead(java.sql.ResultSet rs)throws java.sql.SQLException{var m=new LinkedHashMap<String,Object>();m.put("id",rs.getObject(1));m.put("title",rs.getString(2));m.put("summary",rs.getString(3));m.put("status",rs.getString(4));m.put("intakeSource",rs.getString(5));m.put("marketingChannel",rs.getString(6));m.put("campaign",rs.getString(7));m.put("createdAt",rs.getObject(8));m.put("updatedAt",rs.getObject(9));m.put("contact",Map.of("id",rs.getObject(10),"displayName",rs.getString(11),"companyName",Objects.toString(rs.getString(12),""),"email",Objects.toString(rs.getString(13),""),"phone",Objects.toString(rs.getString(14),"")));m.put("service",Map.of("id",rs.getObject(15),"name",rs.getString(16),"active",rs.getBoolean(17)));m.put("qualificationSummary",Objects.toString(rs.getString(18),""));m.put("outcome",Objects.toString(rs.getString(19),""));m.put("lossReason",Objects.toString(rs.getString(20),""));m.put("closedAt",rs.getObject(21));m.put("version",rs.getLong(22));m.put("intakeChannel",rs.getString(23));
        m.put("pipelineId",rs.getObject(26));m.put("stageId",rs.getObject(27));m.put("stageName",rs.getString(28));
        m.put("reviewRequired",rs.getBoolean(29));return m;}
    private String where(){return " where l.workspace_id=? and (cast(? as text) is null or lower(l.title) like ? or lower(c.display_name) like ? or c.normalized_email=? or c.normalized_phone=? or exists(select 1 from lead_custom_field_value cv where cv.workspace_id=l.workspace_id and cv.lead_id=l.id and lower(cv.value #>> '{}') like ?)) and (cast(? as uuid) is null or l.service_id=?) and (cast(? as text) is null or l.intake_source::text=? or l.intake_channel=?) and (cast(? as text) is null or lower(coalesce(l.campaign,''))=lower(?) or exists(select 1 from facebook_lead_submission sf where sf.workspace_id=l.workspace_id and sf.lead_id=l.id and (lower(sf.attribution->>'campaignName')=lower(?) or sf.attribution->>'campaignId'=?))) and (cast(? as text) is null or l.status::text=?)";}
    private Object[] filterArgs(UUID wid,String q,String like,String normalizedEmail,String normalizedPhone,UUID service,String source,String camp,String status){return new Object[]{wid,q,like,like,normalizedEmail,normalizedPhone,like,service,service,blank(source),blank(source),blank(source),camp,camp,camp,camp,blank(status),blank(status)};}
    private void stale(int changed){if(changed==0)throw new ApiException(HttpStatus.CONFLICT,"STALE_VERSION","This lead changed since you opened it. Reload the latest state before trying again.");}
    private void activity(UUID wid,UUID id,String type,IamService.Access actor,Object details){try{db.update("insert into lead_activity(workspace_id,lead_id,event_type,actor_user_id,actor_label,details) values(?,?,?::lead_activity_type,?,?,?::jsonb)",wid,id,type,actor.user().id(),actor.user().name(),json.writeValueAsString(details));}catch(JsonProcessingException e){throw new IllegalStateException(e);}}
    @SuppressWarnings("unchecked") private Map<String,Object> jsonMap(String value){try{return json.readValue(value,Map.class);}catch(JsonProcessingException e){throw new IllegalStateException(e);}}
    private Object[] append(Object[] a,Object...b){Object[] out=Arrays.copyOf(a,a.length+b.length);System.arraycopy(b,0,out,a.length,b.length);return out;}
    static String email(String v){v=blank(v);return v==null?null:v.toLowerCase(Locale.ROOT);}
    static String phone(String v){v=blank(v);if(v==null)return null;boolean plus=v.startsWith("+");String digits=v.replaceAll("\\D","");return digits.isEmpty()?null:(plus?"+":"")+digits;}
    static String blank(String v){return v==null||v.trim().isEmpty()?null:v.trim();} static String clean(String v){v=blank(v);if(v==null)throw bad("Required value is missing");return v;}
    private static ApiException bad(String m){return new ApiException(HttpStatus.BAD_REQUEST,"VALIDATION_FAILED",m);}private static ApiException conflict(String m){return new ApiException(HttpStatus.CONFLICT,"CONFLICT",m);}private ApiException hidden(){return new ApiException(HttpStatus.NOT_FOUND,"NOT_FOUND","Resource not found");}
}
