package com.leadsrelay.iam;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.OffsetDateTime;
import java.util.*;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import static com.leadsrelay.iam.FormFieldMapping.*;

@Service
class FacebookMappingService {
    record Mapped(UUID versionId, Map<String,Object> values, List<String> errors, String reviewCategory) {}
    record Revision(UUID id, int version, boolean active, boolean activated, OffsetDateTime createdAt, String createdBy) {}
    record CustomField(UUID id, String label, FieldType type, List<String> options) {}
    record CustomInput(String label, FieldType type, List<String> options) {}
    record Validation(boolean valid, List<String> errors) {}
    record Editor(Configuration configuration, Configuration suggestions, List<Destination> destinations,
                  List<Question> questions, List<ServiceOption> services, List<Revision> history, UUID activeVersionId) {}
    private record Form(UUID id, String questionsJson, List<Question> questions, boolean enabled, UUID activeId) {}
    private record Snapshot(UUID id, Configuration config, boolean currentQuestions) {}
    private static final TypeReference<List<Question>> QUESTIONS = new TypeReference<>() {};
    private static final TypeReference<List<String>> STRINGS = new TypeReference<>() {};
    private final JdbcTemplate db;
    private final ObjectMapper json;
    private final IamService iam;
    private final LeadFields leadFields;

    FacebookMappingService(JdbcTemplate db, ObjectMapper json, IamService iam, LeadFields leadFields) {
        this.leadFields=leadFields;
        this.db = db;
        this.json = json;
        this.iam = iam;
    }

    @Transactional
    public Editor editor(String token, UUID wid, UUID id) {
        admin(token,wid);
        return editor(wid,form(wid,id,false));
    }

    private Editor editor(UUID wid, Form form) {
        var history = revisions(wid,form,0,25);
        int revision = history.isEmpty() ? 0 : history.getFirst().version();
        var suggestions = suggest(form.questions(),revision);
        var config = history.isEmpty() ? suggestions : storedConfiguration(wid,form.id(),history.getFirst().id()).atRevision(revision);
        var context = context(wid,form);
        return new Editor(config,suggestions,List.copyOf(context.destinations().values()),form.questions(),
            context.services(),history,form.activeId());
    }

    public List<Revision> history(String token, UUID wid, UUID id, int page, int size) {
        admin(token,wid);
        return revisions(wid,form(wid,id,false),page,size);
    }
    private List<Revision> revisions(UUID wid, Form form, int page, int size) {
        int limit = Math.clamp(size,1,100);
        return db.query("""
            select v.id,v.revision,v.activated,v.created_at,u.display_name
            from facebook_form_mapping_version v join app_user u on u.id=v.created_by
            where v.workspace_id=? and v.form_id=? order by v.revision desc limit ? offset ?
            """, (rs,n) -> new Revision(rs.getObject(1,UUID.class),rs.getInt(2),
                rs.getObject(1,UUID.class).equals(form.activeId()),rs.getBoolean(3),rs.getObject(4,OffsetDateTime.class),rs.getString(5)),
            wid,form.id(),limit,(long)Math.max(0,page)*limit);
    }
    public Configuration revision(String token, UUID wid, UUID formId, UUID versionId) {
        admin(token,wid);
        return storedConfiguration(wid,formId,versionId);
    }
    private Configuration storedConfiguration(UUID wid, UUID formId, UUID versionId) {
        return db.query("select configuration::text from facebook_form_mapping_version where workspace_id=? and form_id=? and id=?",
            (rs,n) -> config(rs.getString(1)),wid,formId,versionId).stream().findFirst().orElseThrow(FacebookMappingService::hidden);
    }

    public Validation validate(String token, UUID wid, UUID id, Configuration config) {
        admin(token,wid);
        var errors = FormFieldMapping.validate(config,context(wid,form(wid,id,false)));
        return new Validation(errors.isEmpty(),errors);
    }
    public Evaluation preview(String token, UUID wid, UUID id, Configuration config, Map<String,List<String>> answers) {
        admin(token,wid);
        if (answers == null || answers.size() > 256) throw invalid("Supply sample answers keyed by question identifier.");
        return evaluate(config,context(wid,form(wid,id,false)),answers,null);
    }

    @Transactional
    public Editor save(String token, UUID wid, UUID id, Configuration config, boolean activate) {
        var actor = admin(token,wid);
        if (activate) db.queryForObject("select id from workspace where id=? for key share",UUID.class,wid);
        var form = form(wid,id,true);
        if (!bounded(config)) throw invalid("Supply a bounded form mapping configuration.");
        int previous = db.queryForObject("select coalesce(max(revision),0) from facebook_form_mapping_version where workspace_id=? and form_id=?",
            Integer.class,wid,id);
        if (config.basedOnVersion() != null && config.basedOnVersion() != previous)
            throw conflict("Another administrator saved this mapping. Reload the editor before saving.");
        if (activate) {
            var errors = FormFieldMapping.validate(config,context(wid,form));
            if (!errors.isEmpty()) throw invalid(String.join(" ",errors));
        }
        UUID version = UUID.randomUUID();
        db.update("""
            insert into facebook_form_mapping_version(id,workspace_id,form_id,revision,configuration,question_snapshot,activated,created_by)
            values(?,?,?,?,?::jsonb,?::jsonb,?,?)
            """, version,wid,id,previous+1,encode(config.atRevision(previous+1)),form.questionsJson(),activate,actor.user().id());
        if (activate) db.update("update facebook_instant_form set active_mapping_id=? where workspace_id=? and id=?",version,wid,id);
        String event = activate ? "FORM_MAPPING_ACTIVATED" : previous == 0 ? "FORM_MAPPING_CREATED" : "FORM_MAPPING_UPDATED";
        iam.audit(wid,actor.user().id(),event,"facebook_form",id,Map.of("revision",previous+1,"mappingId",version),null);
        return editor(wid,form(wid,id,false));
    }

    /** Invocation from the submission transaction. Form ownership is always checked again here. */
    public Mapped apply(UUID wid, UUID formId, Map<String,List<String>> answers) {
        return apply(wid,formId,answers,null);
    }
    public Mapped apply(UUID wid, UUID formId, Map<String,List<String>> answers, UUID serviceOverride) {
        Form form = form(wid,formId,false);
        if (!form.enabled()) return failed(form.activeId(),"FORM_DISABLED","Enable the form and replay this submission.");
        if (form.activeId() == null) return failed(null,"MAPPING_REQUIRED","Activate a mapping for this form.");
        // Compare against this same form snapshot even if an administrator refreshes questions concurrently.
        Snapshot snapshot = db.queryForObject("""
            select id,configuration::text,question_snapshot=?::jsonb from facebook_form_mapping_version
            where workspace_id=? and form_id=? and id=?
            """, (rs,n) -> new Snapshot(rs.getObject(1,UUID.class),config(rs.getString(2)),rs.getBoolean(3)),
            form.questionsJson(),wid,formId,form.activeId());
        if (!snapshot.currentQuestions()) return failed(snapshot.id(),"MAPPING_CHANGED","Review the refreshed questions and activate a new mapping.");
        var cfg = snapshot.config();
        if (serviceOverride != null)
            cfg = new Configuration(cfg.rules(),serviceOverride,cfg.phoneCountryCode(),cfg.phoneTrunkPrefix(),cfg.basedOnVersion());
        Evaluation result = evaluate(cfg,context(wid,form),answers,serviceOverride);
        return new Mapped(snapshot.id(),result.values(),result.errors(),result.reviewCategory());
    }
    private static Mapped failed(UUID version, String category, String message) {
        return new Mapped(version,Map.of(),List.of(message),category);
    }

    void writeContactFields(UUID wid, UUID contactId, Mapped mapped) {
        var values = mapped.values();
        db.update("""
            update contact set first_name=?,last_name=?,job_title=?,city=?,state_region=?,country=?,postal_code=?
            where workspace_id=? and id=?
            """, values.get("contact.firstName"),values.get("contact.lastName"),values.get("contact.jobTitle"),
            values.get("contact.city"),values.get("contact.state"),values.get("contact.country"),values.get("contact.postalCode"),wid,contactId);
    }
    void writeLeadFields(UUID wid, UUID leadId, Mapped mapped) {
        Object budget = mapped.values().get("lead.budget");
        if (budget != null) db.update("update lead set estimated_budget=? where workspace_id=? and id=?",budget,wid,leadId);
        for (var field : mapped.values().entrySet()) {
            if (field.getKey().startsWith("custom.")) {
                UUID fieldId = UUID.fromString(field.getKey().substring("custom.".length()));
                db.update("insert into lead_custom_field_value(workspace_id,lead_id,field_id,value) values(?,?,?,?::jsonb)",
                    wid,leadId,fieldId,encode(field.getValue()));
            }
        }
    }

    public List<CustomField> fields(String token, UUID wid) {
        admin(token,wid);
        return fields(wid);
    }
    @Transactional
    public CustomField createField(String token, UUID wid, CustomInput input) {
        var actor = admin(token,wid);
        if (input == null || input.type() == null || input.type() == FieldType.SERVICE || !safeText(input.label(),160) || input.label().isBlank())
            throw invalid("Choose a field type and a label up to 160 characters.");
        List<String> options = input.options() == null ? List.of() : input.options();
        if (select(input.type()) == options.isEmpty() || options.size() > 255
            || options.stream().anyMatch(v -> !safeText(v,255) || v.isBlank()))
            throw invalid("Provide up to 255 nonblank options only for select fields.");
        options = options.stream().map(String::trim).toList();
        if (options.size() != new HashSet<>(options).size()) throw invalid("Options must be distinct.");
        var field=leadFields.save(token,wid,new LeadFields.Field(null,0,"field_"+UUID.randomUUID().toString().replace("-",""),
            input.label(),"",input.type(),options,null,false,0,false,List.of(),List.of(),null,null,null));
        UUID id=field.id();
        iam.audit(wid,actor.user().id(),"CUSTOM_FIELD_CREATED","workspace_custom_field",id,Map.of("type",input.type()),null);
        return new CustomField(id,input.label().trim(),input.type(),options);
    }
    private List<CustomField> fields(UUID wid) {
        return db.query("select id,label,field_type,options::text from workspace_custom_field where workspace_id=? and not archived order by lower(label),id",
            (rs,n)->new CustomField(rs.getObject(1,UUID.class),rs.getString(2),FieldType.valueOf(rs.getString(3)),read(rs.getString(4),STRINGS)),wid);
    }
    private Context context(UUID wid, Form form) {
        Map<String,Destination> destinations = new LinkedHashMap<>();
        for (Destination dest : standardDestinations()) destinations.put(dest.key(),dest);
        for (CustomField field : fields(wid)) {
            String key = "custom." + field.id();
            destinations.put(key,new Destination(key,field.label(),field.type(),field.options()));
        }
        var services = db.query("select id,name from workspace_service where workspace_id=? and active order by lower(name),id",
            (rs,n)->new ServiceOption(rs.getObject(1,UUID.class),rs.getString(2)),wid);
        return new Context(form.questions(),destinations,services);
    }
    private Form form(UUID wid, UUID id, boolean lock) {
        return db.query("""
            select id,questions::text,enabled,active_mapping_id from facebook_instant_form
            where workspace_id=? and id=?
            """ + (lock ? " for update" : ""), (rs,n)->form(rs),wid,id).stream().findFirst().orElseThrow(FacebookMappingService::hidden);
    }
    private Form form(ResultSet rs) throws SQLException {
        String questions = rs.getString(2);
        return new Form(rs.getObject(1,UUID.class),questions,read(questions,QUESTIONS),rs.getBoolean(3),rs.getObject(4,UUID.class));
    }
    private Configuration config(String value) { return read(value,new TypeReference<Configuration>() {}); }
    private <T> T read(String value, TypeReference<T> type) {
        try { return json.readValue(value,type); }
        catch (JsonProcessingException e) { throw new IllegalStateException("Invalid stored form configuration."); }
    }
    private String encode(Object value) {
        try { return json.writeValueAsString(value); }
        catch (JsonProcessingException e) { throw new IllegalStateException("Could not encode form data."); }
    }
    private IamService.Access admin(String token, UUID wid) {
        var access = iam.require(token,wid,null);
        if (!"WORKSPACE_ADMIN".equals(access.role())) throw new ApiException(HttpStatus.FORBIDDEN,"FORBIDDEN","Workspace administrator access is required.");
        return access;
    }
    private static ApiException invalid(String message) { return new ApiException(HttpStatus.BAD_REQUEST,"VALIDATION_FAILED",message); }
    private static ApiException hidden() { return new ApiException(HttpStatus.NOT_FOUND,"NOT_FOUND","Form or revision not found."); }
    private static ApiException conflict(String message) { return new ApiException(HttpStatus.CONFLICT,"CONFLICT",message); }
}
