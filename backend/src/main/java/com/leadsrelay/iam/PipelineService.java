package com.leadsrelay.iam;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.*;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import static com.leadsrelay.iam.LeadFields.*;

/** The same commands serve the board, lead list and detail page. */
@Service
class PipelineService {
    record Stage(UUID id, String name, String colour, String category, boolean qualificationRequired,
                 List<UUID> requiredFieldIds, List<UUID> allowedTransitions, boolean archived) {
        Stage {
            name=Objects.toString(name,"").strip();
            requiredFieldIds=requiredFieldIds==null ? List.of() : requiredFieldIds;
            allowedTransitions=allowedTransitions==null ? List.of() : allowedTransitions;
        }
        boolean terminal() { return LeadWorkflow.terminal(category); }
    }
    private record Position(UUID service, UUID pipeline, Stage stage, UUID lastOpenStage, String qualification,
                            List<String> lostReasons, String policy, boolean archived, long version) {}

    private final JdbcTemplate db;
    private final LeadFields fields;
    private final ObjectMapper json;

    private final CommissionEngine commissions;

    PipelineService(JdbcTemplate db, LeadFields fields, ObjectMapper json, CommissionEngine commissions) {
        this.commissions=commissions;
        this.db=db;
        this.fields=fields;
        this.json=json;
    }

    static Stage stage(ResultSet r) throws SQLException {
        return new Stage(r.getObject("id",UUID.class),r.getString("name"),r.getString("colour"),r.getString("category"),
            r.getBoolean("qualification_required"),List.of((UUID[])r.getArray("required_field_ids").getArray()),
            List.of((UUID[])r.getArray("allowed_transitions").getArray()),r.getBoolean("archived"));
    }

    private Position position(UUID wid, UUID lead, boolean lock) {
        return db.query("""
            select l.service_id,l.pipeline_id,l.last_open_stage_id,l.qualification_summary,p.lost_reasons,
                coalesce(nullif(p.reopen_policy,'INHERIT'),w.reopen_policy),p.archived as pipeline_archived,l.version,s.*
            from lead l join workspace w on w.id=l.workspace_id
            join sales_pipeline p on p.workspace_id=l.workspace_id and p.id=l.pipeline_id
            join pipeline_stage s on s.workspace_id=l.workspace_id and s.id=l.stage_id
            where l.workspace_id=? and l.id=?
            """+(lock?" for share of p for update of l":""),
            (r,n)->new Position(r.getObject(1,UUID.class),r.getObject(2,UUID.class),stage(r),r.getObject(3,UUID.class),
                r.getString(4),List.of((String[])r.getArray(5).getArray()),r.getString(6),r.getBoolean(7),r.getLong(8)),
            wid,lead).stream().findFirst().orElseThrow(()->new ApiException(HttpStatus.NOT_FOUND,"NOT_FOUND","Lead unavailable."));
    }

    void manual(UUID wid, UUID lead, UUID pipeline, Map<UUID,Object> edits) {
        if(pipeline!=null) {
            var entry=db.query("""
                select s.id from pipeline_stage s join sales_pipeline p on p.workspace_id=s.workspace_id and p.id=s.pipeline_id
                where s.workspace_id=? and s.pipeline_id=? and not p.archived and not s.archived and s.category='NEW' for share of p
                """,(r,n)->r.getObject(1,UUID.class),wid,pipeline).stream().findFirst()
                .orElseThrow(()->bad("Choose an active sales pipeline."));
            db.update("update lead set pipeline_id=?,stage_id=? where workspace_id=? and id=?",pipeline,entry,wid,lead);
        }
        var leadState=position(wid,lead,false);
        fields.issues(wid,lead,leadState.service(),leadState.stage(),edits==null ? Map.of() : edits,true);
    }

    /** Called only after the integration has written all mapped answers. */
    @Transactional
    public void finishInbound(UUID wid,UUID lead) {
        var state=position(wid,lead,false);
        if(!fields.issues(wid,lead,state.service(),state.stage(),null,true).isEmpty()) {
            db.update("update lead set field_review_required=true where workspace_id=? and id=?",wid,lead);
        }
    }

    void detail(UUID wid,UUID lead,Map<String,Object> result) {
        var state=position(wid,lead,false);
        var missing=fields.issues(wid,lead,state.service(),state.stage(),null,false);
        result.put("missingFields",missing);
        result.put("reviewRequired",!missing.isEmpty());
    }

    void edit(UUID wid,UUID lead,long version,Map<UUID,Object> values) {
        var state=position(wid,lead,true);
        checkVersion(state,version);
        fields.issues(wid,lead,state.service(),state.stage(),values,false);
        db.update("""
            update lead set field_review_required=false,version=version+1,updated_at=current_timestamp
            where workspace_id=? and id=?
            """,wid,lead);
    }

    /** Closed conversation intake never guesses which opportunity a customer meant. */
    @Transactional
    public String inboundMessage(UUID wid,UUID lead) {
        if(lead==null) return "REVIEW";
        var state=position(wid,lead,true);
        if(!state.stage().terminal()) return "REOPEN";
        if(state.archived()) return "REVIEW";
        if(!"REOPEN".equals(state.policy())) return state.policy();
        Stage target=restore(wid,state);
        if(target.qualificationRequired() && LeadService.blank(state.qualification())==null
                || !fields.issues(wid,lead,state.service(),target,null,false).isEmpty()) return "REVIEW";
        apply(wid,lead,state,target,state.qualification(),"Customer sent a new message",null,"LEAD_REOPENED");
        commissions.transition(wid,lead,null,null,"Customer sent a new message",null);
        return "REOPEN";
    }

    private Stage restore(UUID wid,Position state) {
        return resolve(wid,state.pipeline(),state.lastOpenStage()==null ? "NEW" : state.lastOpenStage().toString());
    }

    private Stage resolve(UUID wid,UUID pipeline,String requested) {
        String key=Objects.toString(requested,"");
        var candidates=db.query("""
            select * from pipeline_stage where workspace_id=? and pipeline_id=? and not archived
                and (id::text=? or category::text=?)
            """,(r,n)->stage(r),wid,pipeline,key,key.toUpperCase(Locale.ROOT));
        if(candidates.size()!=1) throw bad("Choose an active stage in this pipeline.");
        return candidates.getFirst();
    }

    void transition(IamService.Access actor,UUID lead,long version,String command,String requested,
                    String qualification,String reason,CommissionPlan.Closing sale) {
        UUID wid=actor.workspaceId();
        var state=position(wid,lead,true);
        checkVersion(state,version);
        if(state.archived()) throw conflict("Reactivate this pipeline before reopening its leads.");
        boolean reopen=command.equals("LEAD_REOPENED");
        if(reopen!=state.stage().terminal()) throw conflict("The lead's current outcome does not allow this action.");
        Stage target=reopen ? restore(wid,state) : resolve(wid,state.pipeline(),requested);
        if(!reopen && !state.stage().allowedTransitions().contains(target.id()))
            throw bad("A lead cannot move from "+state.stage().name()+" to "+target.name()+".");
        if(command.equals("STAGE_CHANGED") && target.terminal()) throw bad("Use the outcome action to close this lead.");
        String why=LeadService.blank(reason);
        if((reopen || target.category().equals("LOST")) && why==null) throw bad("A reason is required.");
        if(target.category().equals("LOST") && !state.lostReasons().isEmpty() && !state.lostReasons().contains(why))
            throw bad("Choose a loss reason configured for this pipeline.");
        String summary=LeadService.blank(qualification)==null ? state.qualification() : qualification.strip();
        if(target.qualificationRequired() && LeadService.blank(summary)==null)
            throw bad("Add a qualification summary before moving to "+target.name()+".");
        List<String> missing=fields.issues(wid,lead,state.service(),target,null,false);
        if(!missing.isEmpty()) throw incomplete(missing);
        apply(wid,lead,state,target,summary,why,actor,command);
        if(reopen||target.terminal())commissions.transition(wid,lead,actor,reopen?null:target.category(),why,sale);
    }

    private void apply(UUID wid,UUID lead,Position from,Stage target,String summary,String reason,
                       IamService.Access actor,String command) {
        boolean terminal=target.terminal();
        UUID user=actor==null ? null : actor.user().id();
        db.update("""
            update lead set status=?::lead_status,stage_id=?,qualification_summary=?,outcome=?,loss_reason=?,
                closed_at=case when ? then current_timestamp else null end,closed_by=?,last_open_status=?::lead_status,
                last_open_stage_id=?,field_review_required=false,updated_at=current_timestamp,version=version+1
            where workspace_id=? and id=?
            """,target.category(),target.id(),summary,terminal?target.category():null,"LOST".equals(target.category())?reason:null,
            terminal,terminal?user:null,terminal?from.stage().category():null,terminal?from.stage().id():null,wid,lead);
        Map<String,Object> details=new LinkedHashMap<>();
        details.put("pipelineId",from.pipeline());
        details.put("previousStage",from.stage().category());
        details.put("previousStageId",from.stage().id());
        details.put("previousStageName",from.stage().name());
        details.put("newStage",target.category());
        details.put("newStageId",target.id());
        details.put("newStageName",target.name());
        if(terminal) details.put("outcome",target.category());
        if(from.stage().terminal()) details.put("previousOutcome",from.stage().category());
        if(reason!=null) details.put("reason",reason);
        try {
            db.update("""
                insert into lead_activity(workspace_id,lead_id,event_type,actor_user_id,actor_label,details)
                values(?,?,?::lead_activity_type,?,?,?::jsonb)
                """,wid,lead,command,user,actor==null ? "Reopening policy" : actor.user().name(),json.writeValueAsString(details));
        } catch(JsonProcessingException ex) { throw new IllegalStateException(ex); }
    }
    private void checkVersion(Position state,long version) {
        if(state.version()!=version) throw new ApiException(HttpStatus.CONFLICT,"STALE_VERSION","This lead changed. Reload and try again.");
    }
}
