package com.leadsrelay.iam;

import static com.leadsrelay.iam.RoutingRules.*;
import static org.springframework.http.HttpStatus.*;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.*;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
class RoutingCatalog {
    private final JdbcTemplate db;
    private final ObjectMapper json;
    private final IamService iam;
    private final ConfigHistory history;
    private final LeadFields leadFields;

    RoutingCatalog(JdbcTemplate db,ObjectMapper json,IamService iam,ConfigHistory history,LeadFields leadFields) {
        this.db=db;
        this.json=json;
        this.iam=iam;
        this.history=history;
        this.leadFields=leadFields;
    }

    List<Rule> rules(String token,UUID wid) {
        authorizeRead(token,wid);
        return load(wid,false);
    }

    private void authorizeRead(String token,UUID wid) {
        var actor=iam.require(token,wid,null);
        if (Collections.disjoint(actor.permissions(),Set.of("MANAGE_ROUTING","PREVIEW_ROUTING")))
            throw new ApiException(FORBIDDEN,"FORBIDDEN","Routing access is required.");
    }

    List<Rule> load(UUID wid,boolean enabledOnly) {
        return db.query("select definition from routing_rule where workspace_id=? and "
            +(enabledOnly?"enabled":"not archived")+" order by priority",(r,n)->decode(r.getString(1),Rule.class),wid);
    }

    List<Rule> versions(String token,UUID wid,UUID id) {
        iam.require(token,wid,"MANAGE_ROUTING");
        List<Rule> result=db.query("""
            select definition from routing_rule_version where workspace_id=? and rule_id=? order by version desc
            """,(r,n)->decode(r.getString(1),Rule.class),wid,id);
        if (result.isEmpty()) throw hidden();
        return result;
    }

    Collection<Field> fields(String token,UUID wid) {
        authorizeRead(token,wid);
        return catalog(wid).values();
    }

    private void asset(Map<String,Field> fields,String field,String name,List<Option> options) {
        if (!options.isEmpty()) fields.put(field,new Field(field,name,Type.SELECT,options));
    }

    Map<String,Field> catalog(UUID wid) {
        Map<String,Field> f=new LinkedHashMap<>();
        f.put("source",new Field("source","Intake source",Type.SELECT,
            List.of(new Option("MANUAL","Manual entry"),new Option("META","Meta"))));
        f.put("channel",new Field("channel","Communication channel",Type.SELECT,List.of(
            new Option("WHATSAPP","WhatsApp"),new Option("FACEBOOK_LEAD_ADS","Facebook Lead Ads"),
            new Option("FACEBOOK_MESSENGER","Facebook Messenger"),new Option("INSTAGRAM","Instagram"))));
        asset(f,"service","Service",db.query("select id,name from workspace_service where workspace_id=? and active order by name",
            (r,n)->new Option(r.getString(1),r.getString(2)),wid));
        asset(f,"pipeline","Sales pipeline",db.query("select id,name from sales_pipeline where workspace_id=? and not archived order by name",
            (r,n)->new Option(r.getString(1),r.getString(2)),wid));
        for (String key:List.of("region","country","city","campaignId","campaignName")) {
            String label=switch (key) {
                case "campaignId" -> "Campaign ID";
                case "campaignName" -> "Campaign name";
                default -> Character.toUpperCase(key.charAt(0))+key.substring(1);
            };
            f.put(key,new Field(key,label,Type.TEXT,List.of()));
        }
        var assets=new HashMap<String,Map<String,Option>>();
        db.query("""
            select provider,external_asset_id,display_name from integration_connection
            where workspace_id=? and enabled and verification_state='VERIFIED' order by display_name
            """,r->{
            String kind=switch (r.getString(1)) {
                case "FACEBOOK_LEAD_ADS","FACEBOOK_MESSENGER" -> "page";
                case "WHATSAPP_CLOUD" -> "whatsapp";
                case "INSTAGRAM" -> "instagram";
                default -> null;
            };
            if (kind!=null) assets.computeIfAbsent(kind,x->new LinkedHashMap<>())
                .put(r.getString(2),new Option(r.getString(2),r.getString(3)));
        },wid);
        assets.forEach((key,options)->asset(f,key,switch (key) {
            case "page" -> "Facebook Page";
            case "whatsapp" -> "WhatsApp business number";
            default -> "Instagram account";
        },List.copyOf(options.values())));
        asset(f,"form","Facebook lead form",db.query("""
            select distinct f.external_form_id,f.name from facebook_instant_form f
            join integration_connection c on c.workspace_id=f.workspace_id and c.id=f.connection_id
            where f.workspace_id=? and f.available and c.enabled and c.verification_state='VERIFIED' order by f.name
            """,(r,n)->new Option(r.getString(1),r.getString(2)),wid));
        for (var definition:leadFields.all(wid)) {
            if (definition.archived()) continue;
            String key="custom:"+definition.id();
            var options=definition.options().stream().map(s->new Option(s,s)).toList();
            Type type=Type.custom(definition.type().name());
            f.put(key,new Field(key,definition.label(),type,type.operators(),options,definition));
        }
        return f;
    }

    private void validate(UUID wid,Rule rule,Map<String,Field> fields) {
        if (rule.name()==null || rule.name().isBlank() || rule.name().length()>160 || rule.name().indexOf(0)>=0
                || (rule.description()!=null && (rule.description().length()>2000 || rule.description().indexOf(0)>=0))
                || rule.mode()==null || rule.strategy()==null || rule.conditions()==null || rule.conditions().size()>50)
            throw invalid("Provide a rule name, matching mode, assignment strategy and up to 50 conditions.");
        for (var condition:rule.conditions()) {
            if (condition==null) throw invalid("Check the rule conditions.");
            condition.validate(fields);
        }
        List<UUID> pool=rule.pool()==null?List.of():rule.pool();
        boolean team=rule.teamId()!=null,direct=rule.membershipId()!=null;
        boolean valid=switch (rule.strategy()) {
            case DIRECT -> direct && !team && pool.isEmpty();
            case TEAM_QUEUE -> team && !direct && pool.isEmpty();
            case ROUND_ROBIN -> !direct && team==pool.isEmpty();
            case UNASSIGNED -> !team && !direct && pool.isEmpty();
        };
        if (!valid || pool.size()>500 || new HashSet<>(pool).size()!=pool.size())
            throw invalid("Choose one compatible assignment target. Round-robin requires a team or a distinct member pool.");
        for (UUID teamId:new UUID[]{rule.teamId(),rule.fallbackTeamId()}) {
            if (teamId!=null && !db.queryForObject("""
                select exists(select 1 from team where workspace_id=? and id=? and archived_at is null)
                """,Boolean.class,wid,teamId)) throw invalid("Choose a current workspace team.");
        }
        var members=direct?List.of(rule.membershipId()):pool;
        if (!members.isEmpty() && db.queryForObject("""
            select count(*) from workspace_membership where workspace_id=? and id=any(?)
              and role in ('SALES_MANAGER','SALES_REPRESENTATIVE') and status='ACTIVE'
            """,Integer.class,wid,members.toArray(UUID[]::new))!=members.size())
            throw invalid("Choose active workspace sales members.");
    }

    /** The workspace lock serializes rank changes, including two concurrent additions to an empty list. */
    private IamService.Access editor(String token,UUID wid) {
        var a=iam.require(token,wid,"MANAGE_ROUTING");
        iam.feature(wid,"AUTOMATIC_ROUTING");
        db.queryForObject("select id from workspace where id=? for no key update",UUID.class,wid);
        return a;
    }

    private Rule existing(List<Rule> rules,Rule draft) {
        if (draft.id()==null) return null;
        Rule old=rules.stream().filter(r->r.id().equals(draft.id())).findFirst().orElseThrow(RoutingCatalog::hidden);
        if (draft.version()!=old.version()) throw stale();
        return old;
    }

    @Transactional
    public Rule save(String token,UUID wid,Rule draft) {
        return save(editor(token,wid),wid,draft);
    }

    Rule save(IamService.Access actor,UUID wid,Rule draft) {
        List<Rule> rules=load(wid,false);
        Rule old=existing(rules,draft);
        if (old==null && draft.archived()) throw invalid("Save a rule before archiving it.");
        if (draft.archived()) draft=old.deactivate(true);
        // Always allow deactivation after a target is suspended or disconnected. Never store new invalid references.
        else if (old!=null && old.enabled() && !draft.enabled() && Objects.equals(old.conditions(),draft.conditions())
                && old.strategy()==draft.strategy() && Objects.equals(old.teamId(),draft.teamId())
                && Objects.equals(old.membershipId(),draft.membershipId()) && Objects.equals(old.pool(),draft.pool())
                && Objects.equals(old.fallbackTeamId(),draft.fallbackTeamId()) && Objects.equals(old.name(),draft.name())
                && Objects.equals(old.description(),draft.description()) && old.mode()==draft.mode()) draft=old.deactivate(false);
        else validate(wid,draft,catalog(wid));
        rules.remove(old);
        int position=draft.priority();
        if (!draft.archived() && (position<1 || position>rules.size()+1)) throw stale();
        Rule revised=draft.revision(old,position,actor.user().name());
        write(actor,old,revised);
        if (!revised.archived()) rules.add(position-1,revised);
        rank(actor,rules);
        return revised;
    }

    @Transactional
    public List<Rule> reorder(String token,UUID wid,List<Version> changes) {
        var actor=editor(token,wid);
        Map<UUID,Rule> current=new HashMap<>();
        load(wid,false).forEach(r->current.put(r.id(),r));
        if (changes.size()!=current.size()) throw stale();
        List<Rule> next=new ArrayList<>();
        for (Version change:changes) {
            if (change==null) throw stale();
            Rule old=current.remove(change.id());
            if (old==null || old.version()!=change.version()) throw stale();
            next.add(old);
        }
        rank(actor,next);
        return next;
    }

    private void rank(IamService.Access actor,List<Rule> rules) {
        for (int i=0;i<rules.size();i++) {
            Rule r=rules.get(i);
            if (i+1!=r.priority()) {
                Rule next=r.revision(r,i+1,actor.user().name());
                write(actor,r,next);
                rules.set(i,next);
            }
        }
    }

    private void write(IamService.Access actor,Rule old,Rule next) {
        UUID wid=actor.workspaceId(),uid=actor.user().id();
        String definition=encode(next);
        if (old==null) db.update("""
            insert into routing_rule(workspace_id,id,version,priority,enabled,archived,definition,created_by,updated_by)
            values(?,?,1,?,?,false,?::jsonb,?,?)
            """,wid,next.id(),next.priority(),next.enabled(),definition,uid,uid);
        else if (db.update("""
            update routing_rule set version=?,priority=?,enabled=?,archived=?,definition=?::jsonb,updated_by=?,updated_at=clock_timestamp()
            where workspace_id=? and id=? and version=?
            """,next.version(),next.archived()?null:next.priority(),next.enabled(),next.archived(),definition,uid,wid,next.id(),old.version())!=1)
            throw stale();
        db.update("""
            insert into routing_rule_version(workspace_id,rule_id,version,definition,actor_id) values(?,?,?,?::jsonb,?)
            """,wid,next.id(),next.version(),definition,uid);
        history.record(wid,uid,"routing_rule",next.id(),next.version(),old,next);
    }

    List<Rule> previewRules(UUID wid,Rule draft,Map<String,Field> fields) {
        if (draft==null) return load(wid,true);
        List<Rule> result=load(wid,false);
        Rule old=existing(result,draft);
        validate(wid,draft,fields);
        result.remove(old);
        if (draft.priority()<1 || draft.priority()>result.size()+1) throw stale();
        result.add(draft.priority()-1,new Rule(draft.id(),draft.version()+1,draft.name(),draft.description(),draft.priority(),
            true,false,draft.mode(),draft.conditions(),draft.strategy(),draft.teamId(),draft.membershipId(),draft.pool(),
            draft.fallbackTeamId(),null,null,null,null));
        return result;
    }

    Map<String,Value> sample(UUID wid,Map<String,Field> fields,Map<String,JsonNode> input) {
        if (input==null) throw invalid("Provide sample lead values.");
        var result=new HashMap<String,Value>();
        input.forEach((key,node)->{
            Field f=fields.get(key);
            if (f==null) throw invalid("Choose a supported sample field.");
            if (node==null || node.isNull()) return;
            if (!node.isValueNode() && !(f.type()==Type.MULTI_SELECT && node.isArray() && node.size()<=255))
                throw invalid("Choose a valid value for "+f.label()+".");
            var items=items(node);
            f.validate(items);
            if (!items.isEmpty()) result.put(key,new Value(f.type(),items));
        });
        UUID service=result.containsKey("service")?UUID.fromString(result.get("service").items().getFirst()):null;
        if (!result.containsKey("pipeline")) {
            String pipeline=db.queryForObject("""
                select coalesce(s.default_pipeline_id,w.default_pipeline_id) from workspace w
                left join workspace_service s on s.workspace_id=w.id and s.id=? where w.id=?
                """,String.class,service,wid);
            if (pipeline!=null) result.put("pipeline",new Value(Type.SELECT,List.of(pipeline)));
        }
        for (var field:fields.values()) {
            var definition=field.definition();
            if (definition==null) continue;
            if (service!=null && !definition.appliesTo(service)) {
                result.remove(field.field());
                continue;
            }
            var sample=result.get(field.field());
            if (sample==null) {
                if (!LeadFields.empty(definition.defaultValue()) && (service!=null || definition.serviceIds().isEmpty()))
                    result.put(field.field(),new Value(field.type(),items(json.valueToTree(definition.defaultValue()))));
                continue;
            }
            Object typed=switch (field.type()) {
                case MULTI_SELECT -> sample.items();
                case BOOLEAN -> Boolean.valueOf(sample.items().getFirst());
                case NUMBER -> new java.math.BigDecimal(sample.items().getFirst());
                default -> sample.items().getFirst();
            };
            if (!LeadFields.valid(definition,typed)) throw invalid("Invalid sample value for "+field.label()+".");
        }
        return result;
    }

    private List<String> items(JsonNode node) {
        List<String> result=new ArrayList<>();
        for (JsonNode item:node.isArray()?node:List.of(node))
            if (item.isValueNode() && !item.isNull() && !item.asText().isBlank()) result.add(item.asText().strip());
        return result;
    }

    Map<String,Value> values(UUID wid,UUID lead) {
        var result=new HashMap<String,Value>();
        db.query("""
            select l.intake_channel as channel,l.intake_source as source,l.pipeline_id as pipeline,l.service_id as service,
              c.state_region as region,c.city,c.country,
              coalesce(l.first_touch->>'campaignId',l.first_touch->>'campaign_id') as "campaignId",
              coalesce(l.first_touch->>'campaignName',l.first_touch->>'campaign',l.campaign) as "campaignName",
              case when l.intake_channel in ('FACEBOOK_LEAD_ADS','FACEBOOK_MESSENGER') then l.intake_asset_id end as page,
              case when l.intake_channel='INSTAGRAM' then l.intake_asset_id end as instagram,
              case when l.intake_channel='WHATSAPP' then l.intake_asset_id end as whatsapp,
              (select external_form_id from facebook_lead_submission f where f.workspace_id=l.workspace_id and f.lead_id=l.id
                 order by f.received_at,f.id limit 1) as form
            from lead l join contact c on c.workspace_id=l.workspace_id and c.id=l.contact_id
            where l.workspace_id=? and l.id=?
            """,r->{
                var meta=r.getMetaData();
                for (int i=1;i<=meta.getColumnCount();i++) {
                    String value=r.getString(i),key=meta.getColumnLabel(i);
                    Type type=switch (key) {
                        case "city","region","country","campaignId","campaignName" -> Type.TEXT;
                        default -> Type.SELECT;
                    };
                    if (value!=null && !value.isBlank()) result.put(key,new Value(type,List.of(value.strip())));
                }
            },wid,lead);
        UUID service=UUID.fromString(result.get("service").items().getFirst());
        db.query("""
            select d.*,v.value from workspace_custom_field d
            join lead_custom_field_value v on v.workspace_id=d.workspace_id and v.field_id=d.id
            where v.workspace_id=? and v.lead_id=? and not d.archived
            """,r->{
                var field=leadFields.field(r);
                if (!field.appliesTo(service)) return;
                var value=leadFields.decode(r.getString("value"));
                if (!LeadFields.empty(value)) result.put("custom:"+field.id(),
                    new Value(Type.custom(field.type().name()),items(json.valueToTree(value)),LeadFields.valid(field,value)));
            },wid,lead);
        return result;
    }

    String encode(Object value) {
        try { return json.writeValueAsString(value); }
        catch (JsonProcessingException e) { throw new IllegalStateException(e); }
    }
    private <T> T decode(String value,Class<T> type) {
        try { return json.readValue(value,type); }
        catch (JsonProcessingException e) { throw new IllegalStateException(e); }
    }
    static ApiException hidden() { return new ApiException(NOT_FOUND,"NOT_FOUND","Resource not found."); }
    static ApiException stale() { return new ApiException(CONFLICT,"STALE_VERSION","Routing changed. Reload the latest rules and retry."); }
}
