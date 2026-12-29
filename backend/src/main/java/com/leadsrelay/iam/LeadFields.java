package com.leadsrelay.iam;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.math.BigDecimal;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.*;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import static com.leadsrelay.iam.FormFieldMapping.*;

/** V12 definitions, form destinations and manual lead fields share a stable ID. */
@Service
class LeadFields {
    record Field(UUID id, long version, String key, String label, String description, FieldType type,
                 List<String> options, Object defaultValue, boolean required, int displayOrder, boolean archived,
                 List<UUID> serviceIds, List<UUID> stageIds, BigDecimal min, BigDecimal max, Integer maxLength) {
        Field {
            label = label == null ? "" : label.strip();
            description = Objects.toString(description,"").strip();
            options = options == null ? List.of() : options;
            serviceIds = serviceIds == null ? List.of() : serviceIds;
            stageIds = stageIds == null ? List.of() : stageIds;
        }
        boolean appliesTo(UUID serviceId) {
            return !archived && (serviceIds.isEmpty() || serviceIds.contains(serviceId));
        }
        boolean requiredAt(UUID stageId, Collection<UUID> requirements) {
            return requirements.contains(id) || (required && (stageIds.isEmpty() || stageIds.contains(stageId)));
        }
    }

    private final JdbcTemplate db;
    private final ObjectMapper json;
    private final IamService iam;
    private final ConfigHistory history;

    LeadFields(JdbcTemplate db, ObjectMapper json, IamService iam, ConfigHistory history) {
        this.db=db;
        this.json=json;
        this.iam=iam;
        this.history=history;
    }

    List<Field> all(UUID wid) {
        return db.query("select * from workspace_custom_field where workspace_id=? order by display_order,lower(label),id",
            (r,n)->field(r),wid);
    }
    Field field(ResultSet r) throws SQLException {
        try {
            return new Field(r.getObject("id",UUID.class),r.getLong("version"),r.getString("field_key"),
                r.getString("label"),r.getString("description"),FieldType.valueOf(r.getString("field_type")),
                List.of(json.readValue(r.getString("options"),String[].class)),decode(r.getString("default_value")),
                r.getBoolean("required"),r.getInt("display_order"),r.getBoolean("archived"),
                List.of((UUID[])r.getArray("service_ids").getArray()),List.of((UUID[])r.getArray("stage_ids").getArray()),
                r.getBigDecimal("min_value"),r.getBigDecimal("max_value"),r.getObject("max_length",Integer.class));
        } catch(JsonProcessingException ex) { throw new IllegalStateException("Invalid stored options",ex); }
    }

    @Transactional
    public Field save(String token, UUID wid, Field f) {
        var actor=iam.require(token,wid,"MANAGE_FIELDS");
        // Serialize activation with rule and pipeline changes that can introduce new dependencies.
        db.queryForObject("select id from workspace where id=? for update",UUID.class,wid);
        Field previous=f.id()==null ? null : db.query("""
            select * from workspace_custom_field where workspace_id=? and id=? for update
            """,(r,n)->field(r),wid,f.id()).stream().findFirst().orElseThrow(()->bad("Select a workspace field."));
        if(previous!=null && previous.version()!=f.version()) throw conflict("Field changed. Reload and try again.");
        validateDefinition(wid,f,previous);
        UUID id=previous==null ? UUID.randomUUID() : f.id();
        try {
            if(previous==null) db.update("""
                insert into workspace_custom_field(id,workspace_id,field_key,label,field_type)
                values(?,?,?,?,?)
                """,id,wid,f.key(),f.label(),f.type().name());
            db.update("""
                update workspace_custom_field set label=?,description=?,field_type=?,options=?::jsonb,
                default_value=?::jsonb,required=?,display_order=?,archived=?,service_ids=?,stage_ids=?,
                min_value=?,max_value=?,max_length=?,version=? where workspace_id=? and id=?
                """,f.label(),f.description(),f.type().name(),encode(f.options()),empty(f.defaultValue())?null:encode(f.defaultValue()),
                f.required(),f.displayOrder(),f.archived(),f.serviceIds().toArray(UUID[]::new),f.stageIds().toArray(UUID[]::new),
                f.min(),f.max(),f.maxLength(),previous==null ? 1 : previous.version()+1,wid,id);
        } catch(DuplicateKeyException ex) { throw conflict("This field key or active label is already in use."); }
        Field saved=db.queryForObject("select * from workspace_custom_field where workspace_id=? and id=?",(r,n)->field(r),wid,id);
        history.record(wid,actor.user().id(),"CUSTOM_FIELD",id,saved.version(),previous,saved);
        return saved;
    }

    private void validateDefinition(UUID wid, Field f, Field before) {
        if(f.key()==null || !f.key().matches("[a-zA-Z][a-zA-Z0-9_-]{0,79}") || before!=null && !f.key().equals(before.key()))
            throw bad("Use a stable field key beginning with a letter. A saved key cannot change.");
        if(!safeText(f.label(),160) || f.label().isBlank() || !safeText(f.description(),1000) || f.displayOrder()<0
                || f.type()==null || f.type()==FieldType.SERVICE) throw bad("Check the field label, description, type and order.");
        if(select(f.type())==f.options().isEmpty() || f.options().size()>255
                || f.options().stream().anyMatch(x->!safeText(x,255) || x.isBlank() || !x.equals(x.strip()))
                || new HashSet<>(f.options()).size()!=f.options().size())
            throw bad("Provide up to 255 unique, nonblank options for select fields only.");
        if(f.maxLength()!=null && (f.maxLength()<1 || f.maxLength()>10000 ||
                !Set.of(FieldType.SHORT_TEXT,FieldType.LONG_TEXT,FieldType.EMAIL,FieldType.PHONE).contains(f.type())))
            throw bad("Choose a text length between 1 and 10,000.");
        if((f.min()!=null || f.max()!=null) && (!Set.of(FieldType.NUMBER,FieldType.DECIMAL,FieldType.CURRENCY).contains(f.type())
                || f.min()!=null && f.max()!=null && f.min().compareTo(f.max())>0))
            throw bad("Supply an ordered range for numeric fields only.");
        if(!valid(f,f.defaultValue())) throw bad("Check the default value for "+f.label()+".");
        if(!f.serviceIds().isEmpty() && db.queryForObject("""
                select count(*) from workspace_service where workspace_id=? and id=any(?)
                """,Integer.class,wid,f.serviceIds().toArray(UUID[]::new))!=f.serviceIds().size())
            throw bad("Choose services in this workspace.");
        if(!f.stageIds().isEmpty() && db.queryForObject("""
                select count(*) from pipeline_stage where workspace_id=? and id=any(?)
                """,Integer.class,wid,f.stageIds().toArray(UUID[]::new))!=f.stageIds().size())
            throw bad("Choose stages in this workspace.");
        if(before==null) return;
        boolean typeChanged=f.type()!=before.type();
        if(typeChanged && db.queryForObject("""
            select exists(select 1 from lead_custom_field_value where workspace_id=? and field_id=?)
            """,Boolean.class,wid,f.id())) throw conflict("Values exist for this field. Create a new field for another type.");
        String[] removed=before.options().stream().filter(option->!f.options().contains(option)).toArray(String[]::new);
        if(removed.length>0 && db.queryForObject("""
            select exists(select 1 from routing_rule r,jsonb_array_elements(r.definition->'conditions') c,
                jsonb_array_elements_text(c->'values') option
                where r.workspace_id=? and r.enabled and c->>'field'='custom:'||?::text and option=any(?))
                or exists(select 1 from facebook_instant_form f join facebook_form_mapping_version v
                  on v.workspace_id=f.workspace_id and v.id=f.active_mapping_id,
                  jsonb_array_elements(v.configuration->'rules') x
                  where f.workspace_id=? and f.enabled and x->>'destination'='custom.'||?::text
                    and (x->>'defaultValue'=any(?) or exists(select 1 from jsonb_each_text(
                        case when jsonb_typeof(x->'choices')='object' then x->'choices' else '{}'::jsonb end)
                        where value=any(?))))
            """,Boolean.class,wid,f.id(),removed,wid,f.id(),removed,removed))
            throw conflict("Remove references to this option in routing rules or Facebook mappings first.");
        if(typeChanged || f.archived() && !before.archived()) {
            if(db.queryForObject("""
                select exists(select 1 from pipeline_stage s join sales_pipeline p on s.workspace_id=p.workspace_id and s.pipeline_id=p.id
                    where s.workspace_id=? and not s.archived and not p.archived and ?=any(s.required_field_ids))
                    or exists(select 1 from routing_rule r, jsonb_array_elements(r.definition->'conditions') c
                    where r.workspace_id=? and r.enabled and c->>'field'='custom:'||?::text)
                    or exists(select 1 from facebook_instant_form f join facebook_form_mapping_version v
                        on v.workspace_id=f.workspace_id and v.id=f.active_mapping_id,
                        jsonb_array_elements(v.configuration->'rules') x
                        where f.workspace_id=? and f.enabled and x->>'destination'='custom.'||?::text)
                """,Boolean.class,wid,f.id(),wid,f.id(),wid,f.id()))
                throw conflict("Resolve active pipeline, routing or form mapping dependencies first.");
        }
    }

    static boolean empty(Object value) {
        return value==null || value instanceof String s && s.isBlank() || value instanceof List<?> values && values.isEmpty();
    }

    static boolean valid(Field f,Object value) {
        if(empty(value)) return true;
        if(value instanceof String s && (!safeText(s,10000) || f.maxLength()!=null && s.length()>f.maxLength())) return false;
        return switch(f.type()) {
            case SHORT_TEXT -> value instanceof String s && !s.contains("\n") && !s.contains("\r") && s.length()<=Objects.requireNonNullElse(f.maxLength(),200);
            case LONG_TEXT -> value instanceof String;
            case EMAIL -> value instanceof String s && s.length()<=320 && s.matches("[^\\s@]+@[^\\s@]+\\.[^\\s@]+");
            case PHONE -> value instanceof String s && s.length()<=100 && s.matches("\\+?[\\d\\s().-]+") && LeadService.phone(s)!=null;
            case BOOLEAN -> value instanceof Boolean;
            case SINGLE_SELECT -> value instanceof String s && f.options().contains(s);
            case MULTI_SELECT -> value instanceof List<?> values && values.size()<=f.options().size()
                && values.size()==new HashSet<>(values).size() && values.stream().allMatch(x->x instanceof String && f.options().contains(x));
            case NUMBER,DECIMAL,CURRENCY -> {
                if(!(value instanceof Number numeric) || !Double.isFinite(numeric.doubleValue())) yield false;
                BigDecimal n=new BigDecimal(numeric.toString()).stripTrailingZeros();
                yield n.precision()-n.scale()<=(f.type()==FieldType.CURRENCY?15:18)
                    && n.scale()<=(f.type()==FieldType.CURRENCY?4:8)
                    && (f.min()==null || f.min().compareTo(n)<=0) && (f.max()==null || f.max().compareTo(n)>=0);
            }
            case DATE -> {
                if(!(value instanceof String s) || !s.matches("\\d{4}-\\d{2}-\\d{2}")) yield false;
                try { LocalDate.parse(s); yield true; } catch(DateTimeParseException ex) { yield false; }
            }
            case SERVICE -> false;
        };
    }

    /** Required fields are checked at the destination, but users may fill later-stage fields early. */
    List<String> issues(UUID wid, UUID lead, UUID service, PipelineService.Stage stage,
                        Map<UUID,Object> edits, boolean defaults) {
        var fields=db.query("""
            select * from workspace_custom_field where workspace_id=? and not archived
                and (cardinality(service_ids)=0 or ?=any(service_ids)) order by display_order,lower(label),id
            """+(edits!=null || defaults?" for share":""),(r,n)->field(r),wid,service);
        if(edits!=null && !fields.stream().map(Field::id).toList().containsAll(edits.keySet()))
            throw bad("Choose available fields for this service.");
        if(fields.isEmpty()) return List.of();
        Map<UUID,Object> current=new HashMap<>();
        db.query("select field_id,value from lead_custom_field_value where workspace_id=? and lead_id=?",
            r->{ current.put(r.getObject(1,UUID.class),decode(r.getString(2))); },wid,lead);
        var issues=new ArrayList<String>();
        var changed=new ArrayList<Object[]>();
        var removed=new ArrayList<UUID>();
        for(Field f: fields) {
            boolean supplied=edits!=null && edits.containsKey(f.id());
            Object value=supplied ? edits.get(f.id()) : current.get(f.id());
            boolean applyDefault=defaults && !supplied && empty(value) && !empty(f.defaultValue());
            if(applyDefault) value=f.defaultValue();
            if(!valid(f,value) || f.requiredAt(stage.id(),stage.requiredFieldIds()) && empty(value))
                issues.add(f.label());
            if(supplied || applyDefault) {
                if(empty(value)) removed.add(f.id());
                else changed.add(new Object[]{wid,lead,f.id(),encode(value)});
            }
        }
        if(!issues.isEmpty() && edits!=null) throw incomplete(issues);
        if(!removed.isEmpty()) db.update("""
            delete from lead_custom_field_value where workspace_id=? and lead_id=? and field_id=any(?)
            """,wid,lead,removed.toArray(UUID[]::new));
        if(!changed.isEmpty()) db.batchUpdate("""
            insert into lead_custom_field_value(workspace_id,lead_id,field_id,value) values(?,?,?,?::jsonb)
            on conflict(workspace_id,lead_id,field_id) do update set value=excluded.value
            """,changed);
        return issues;
    }

    Object decode(String value) {
        if(value==null) return null;
        try { return json.readerFor(Object.class).with(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS).readValue(value); }
        catch(JsonProcessingException ex) { throw new IllegalStateException("Invalid stored value",ex); }
    }
    private String encode(Object value) {
        try { return json.writeValueAsString(value); }
        catch(JsonProcessingException ex) { throw new IllegalStateException("Invalid custom field value",ex); }
    }
    static ApiException incomplete(List<String> fields) {
        return bad("Complete or correct these fields: "+String.join(", ",fields)+".");
    }
    static ApiException bad(String m) { return new ApiException(HttpStatus.BAD_REQUEST,"VALIDATION_FAILED",m); }
    static ApiException conflict(String m) { return new ApiException(HttpStatus.CONFLICT,"CONFLICT",m); }
}
