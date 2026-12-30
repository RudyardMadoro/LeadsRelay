package com.leadsrelay.iam;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.HexFormat;
import java.util.Map;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Explicit, repeatable local demo data. This is deliberately not a Flyway
 * migration so production and test databases remain free of sample records.
 */
@Component
@ConditionalOnProperty(name = "app.demo-seed-enabled", havingValue = "true")
class DemoDataSeeder implements ApplicationRunner {
    static final String WORKSPACE_SLUG = "leadsrelay-demo";
    static final String ADMIN_EMAIL = "admin@demo.local";
    static final String MANAGER_EMAIL = "manager@demo.local";
    static final String REP_A_EMAIL = "rep.a@demo.local";
    static final String REP_B_EMAIL = "rep.b@demo.local";

    private static final Logger log = LoggerFactory.getLogger(DemoDataSeeder.class);
    private final JdbcTemplate db;
    private final PasswordEncoder passwords;
    private final CredentialCipher credentials;
    private final ObjectMapper json;
    private final TransactionTemplate transactions;
    private final String password;
    private final boolean outboundDispatchEnabled;

    DemoDataSeeder(
        JdbcTemplate db,
        PasswordEncoder passwords,
        CredentialCipher credentials,
        ObjectMapper json,
        TransactionTemplate transactions,
        @Value("${app.demo-seed-password:LeadsRelayDemo!2026}") String password,
        @Value("${app.outbound-dispatch-enabled:false}") boolean outboundDispatchEnabled
    ) {
        this.db = db;
        this.passwords = passwords;
        this.credentials = credentials;
        this.json = json;
        this.transactions = transactions;
        this.password = password;
        this.outboundDispatchEnabled = outboundDispatchEnabled;
    }

    @Override
    public void run(ApplicationArguments arguments) {
        if (password == null || password.length() < 12 || password.length() > 200) {
            throw new IllegalStateException("DEMO_SEED_PASSWORD must contain 12 to 200 characters");
        }
        if (outboundDispatchEnabled) {
            throw new IllegalStateException("Demo data cannot be seeded while OUTBOUND_DISPATCH_ENABLED is true");
        }
        transactions.executeWithoutResult(status -> seed());
        log.info(
            "demo.seed.ready workspace={} users=[{},{},{},{}] outboundDispatch=false",
            WORKSPACE_SLUG,
            ADMIN_EMAIL,
            MANAGER_EMAIL,
            REP_A_EMAIL,
            REP_B_EMAIL
        );
    }

    private void seed() {
        OffsetDateTime now = OffsetDateTime.now(ZoneOffset.UTC);
        UUID workspace = workspace();
        UUID adminUser = user(ADMIN_EMAIL, "Demo Administrator");
        UUID managerUser = user(MANAGER_EMAIL, "Mandla Manager");
        UUID repAUser = user(REP_A_EMAIL, "Ayesha Adams");
        UUID repBUser = user(REP_B_EMAIL, "Bongani Botha");

        UUID admin = membership(workspace, adminUser, "WORKSPACE_ADMIN", "VIEW_SALES_DATA", "MANAGE_SALES", "VIEW_REPORTS");
        UUID manager = membership(workspace, managerUser, "SALES_MANAGER");
        UUID repA = membership(workspace, repAUser, "SALES_REPRESENTATIVE");
        UUID repB = membership(workspace, repBUser, "SALES_REPRESENTATIVE");

        UUID salesTeam = team(workspace, "Johannesburg Sales");
        relation("manager_team", "manager_membership_id", workspace, salesTeam, manager);
        relation("team_member", "membership_id", workspace, salesTeam, repA);
        relation("team_member", "membership_id", workspace, salesTeam, repB);

        UUID solar = service(workspace, "Solar Installation");
        UUID fibre = service(workspace, "Business Fibre");

        UUID contactSolar = contact(workspace, adminUser, "Naledi Mokoena", "Mokoena Residence", "naledi@example.test", "+27820000101");
        UUID contactFibre = contact(workspace, adminUser, "Thabo Ndlovu", "Ndlovu Creative Studio", "thabo@example.test", "+27820000102");
        UUID contactBattery = contact(workspace, adminUser, "Priya Naidoo", null, "priya@example.test", "+27820000103");
        UUID contactCommercial = contact(workspace, adminUser, "Lerato Khumalo", "Khumalo Foods", "lerato@example.test", "+27820000104");
        UUID contactWon = contact(workspace, adminUser, "Sipho Dlamini", null, "sipho@example.test", "+27820000105");
        UUID contactLost = contact(workspace, adminUser, "Zanele Jacobs", "Jacobs Office Park", "zanele@example.test", "+27820000106");

        UUID solarLead = lead(workspace, adminUser, contactSolar, solar, salesTeam, "Home solar consultation",
            "Customer asked for a roof assessment and financing options.", "CONTACTED", "META", "FACEBOOK_AD",
            "Summer Solar 2026", "Customer owns the property and shared a recent electricity bill.", null, 2, now);
        UUID fibreLead = lead(workspace, adminUser, contactFibre, fibre, salesTeam, "Fibre quote for creative studio",
            "Needs a resilient connection for twelve staff members.", "PROPOSAL_SENT", "META", "WHATSAPP",
            "Studio Connectivity", "Business address is serviceable and budget is approved.", null, 5, now);
        UUID batteryLead = lead(workspace, adminUser, contactBattery, solar, salesTeam, "Battery backup assessment",
            "Manual enquiry awaiting assignment.", "NEW", "MANUAL", null, null, null,
            null, 1, now);
        UUID commercialLead = lead(workspace, adminUser, contactCommercial, solar, salesTeam, "Commercial solar expansion",
            "Second site expansion with a target completion next quarter.", "QUALIFIED", "MANUAL", "REFERRAL",
            "Partner referrals", "Decision maker confirmed scope, timing and budget.", null, 8, now);
        UUID wonLead = lead(workspace, adminUser, contactWon, solar, salesTeam, "Residential solar installation",
            "Completed demo opportunity.", "WON", "MANUAL", "REFERRAL", "Customer referrals",
            "Site and budget qualified.", null, 18, now);
        UUID lostLead = lead(workspace, adminUser, contactLost, fibre, salesTeam, "Office fibre replacement",
            "Closed demo opportunity.", "LOST", "MANUAL", "WEBSITE", "Organic",
            "Technical requirements captured.", "Customer renewed with the incumbent provider", 25, now);

        assignment(workspace, solarLead, repA, "PRIMARY", adminUser, "Demo assignment");
        assignment(workspace, fibreLead, repB, "PRIMARY", adminUser, "Demo assignment");
        assignment(workspace, commercialLead, repA, "PRIMARY", adminUser, "Demo assignment");
        assignment(workspace, commercialLead, repB, "COLLABORATOR", adminUser, "Demo collaboration");
        assignment(workspace, wonLead, repA, "PRIMARY", adminUser, "Historical demo assignment");
        assignment(workspace, lostLead, repB, "PRIMARY", adminUser, "Historical demo assignment");

        note(workspace, solarLead, repAUser, "Ayesha Adams", "Customer prefers calls after 16:00.", now.minusHours(18));
        note(workspace, commercialLead, repBUser, "Bongani Botha", "Engineering drawings are attached to the internal quotation request.", now.minusDays(2));
        task(workspace, solarLead, repA, repAUser, "Call customer after roof review", "CALL", "URGENT", now.minusHours(3));
        task(workspace, fibreLead, repB, repBUser, "Follow up on fibre proposal", "FOLLOW_UP", "HIGH", now.plusDays(2));

        UUID connection = connection(workspace, now);
        template(workspace, connection, now);
        conversation(workspace, connection, contactSolar, solarLead, repA, repAUser, "27820000101",
            "demo-thread-solar", now.minusHours(2), "Could you confirm whether the solar assessment includes battery sizing?",
            "Yes, the assessment includes current usage and recommended battery capacity.", false);
        conversation(workspace, connection, contactFibre, fibreLead, repB, repBUser, "27820000102",
            "demo-thread-fibre", now.minusDays(3), "Please send the formal proposal when it is ready.",
            "Hello Thabo, your fibre proposal is ready for review.", true);

        reporting(workspace,adminUser,repA,repB,solar,fibre,now);
        conversation(workspace,connection,contactBattery,batteryLead,repB,repBUser,"27820000103",
            "demo-thread-awaiting",now.minusHours(4),"Could we arrange a consultation?",null,false);
        audit(workspace, adminUser, now);
    }

    private void reporting(UUID wid,UUID admin,UUID a,UUID b,UUID service,UUID second,OffsetDateTime now) {
        UUID team=team(wid,"Regional sales");
        relation("team_member","membership_id",wid,team,b);
        for(int i=0;i<3;i++){
            UUID contact=contact(wid,admin,"Example buyer "+i,null,"example-"+i+"@demo.local","+2782000020"+i);
            int days=6+i*40;
            UUID lead=lead(wid,admin,contact,i==2?second:service,team,"Regional opportunity "+(i+1),"Demo sale","WON","MANUAL",
                "REFERRAL","Regional launch","Confirmed scope",null,days,now);
            UUID sale=stable("regional-sale-"+i),plan=stable("regional-plan-"+(i==2?2:1)),entry=stable("regional-commission-"+i);
            if(db.queryForObject("select exists(select 1 from sale_event where id=?)",Boolean.class,sale))continue;
            OffsetDateTime started=now.minusDays(days),handed=started.plusHours(1);
            db.update("""
                insert into lead_assignment(workspace_id,lead_id,membership_id,assignment_role,started_at,ended_at,assigned_by,reason)
                values(?,?,?,'PRIMARY',?,?,?,'Intake'),(?,?,?,'PRIMARY',?,null,?,'Region change')
                """,wid,lead,a,started,handed,admin,wid,lead,b,handed,admin);
            db.update("update lead_assignment set entry_stage='New' where workspace_id=? and lead_id=?",wid,lead);
            db.update("update lead set unassigned_since=null,unassigned_reason=null where id=?",lead);
            activity(wid,lead,admin,"Demo Administrator","OWNER_TRANSFERRED",handed,
                Map.of("previousOwnerMembershipId",a,"newOwnerMembershipId",b,"reason","Region change"));
            if(i==0){
                activity(wid,lead,admin,"Demo Administrator","LEAD_LOST",started.plusMinutes(15),Map.of("reason","Postponed"));
                activity(wid,lead,admin,"Demo Administrator","LEAD_REOPENED",started.plusMinutes(30),Map.of("reason","Buyer returned"));
                db.update("""
                    insert into follow_up_task(workspace_id,lead_id,title,task_type,due_at,assignee_membership_id,status,created_by,created_at,completed_by,completed_at)
                    values(?,?,'Confirm estimate','FOLLOW_UP',?,?,'COMPLETED',?,?,?,?)
                    """,wid,lead,started.plusDays(1),b,admin,handed,admin,handed.plusHours(2));
            }
            var rule=new CommissionPlan(plan,1,i==2?"Regional percentage":"Regional flat","Synthetic example",false,
                now.toLocalDate().minusYears(1),null,"USD",i==2?"PERCENT":"FIXED","OWNER","MONTH",true,"REVERSE",
                null,null,java.util.Set.of(i==2?second:service),null,java.math.BigDecimal.valueOf(i==2?5:25),null,null);
            db.update("""
                insert into commission_plan(workspace_id,id,version,name,active,starts,rules,created_by)
                values(?,?,1,?,false,?,?::jsonb,?) on conflict do nothing
                """,wid,plan,rule.name(),rule.starts(),json(rule),admin);
            db.update("""
                insert into sale_event(id,workspace_id,lead_id,lead_version,outcome,occurred_at,owner_id,original_id,actor_id,team_id,
                   service_id,pipeline_id,collaborators,deal,currency,decision,allocations)
                select ?,workspace_id,id,version,'WON',closed_at,?,?,closed_by,queue_team_id,service_id,pipeline_id,'{}',500,'USD','OWNER',?::jsonb
                from lead where id=?
                """,sale,b,a,json(java.util.List.of(Map.of("member",b,"percent",100))),lead);
            String state=java.util.List.of("PENDING","APPROVED","PAID").get(i);
            db.update("""
                insert into commission_entry(id,workspace_id,sale_id,plan_id,plan_version,rep_id,earned_at,period_start,currency,rate,allocation,amount,
                  calculation,status,operation_id,approved_by,approved_at,payment_ref,paid_on)
                select ?,workspace_id,id,?,1,?,occurred_at,date_trunc('month',occurred_at)::date,'USD',?,100,25,?,?,id,?,
                    case when ? then occurred_at end,?,case when ? then occurred_at::date end from sale_event where id=?
                """,entry,plan,b,rule.rate(),i==2?"5% of USD 500":"USD 25 per win",state,i==0?null:admin,i>0,i==2?"DEMO-PAID":null,i==2,sale);
            for(String action:java.util.List.of("EARNED","APPROVED","PAID").subList(0,i+1))
                db.update("insert into commission_history(workspace_id,entry_id,actor_id,action,recorded_at) select workspace_id,id,?,?,earned_at from commission_entry where id=?",admin,action,entry);
        }
    }

    private UUID workspace() {
        UUID id = stable("workspace");
        db.update("insert into workspace(id,name,slug,timezone) values(?,?,?,'Africa/Johannesburg') "
            + "on conflict(slug) do update set name=excluded.name,timezone=excluded.timezone",
            id, "LeadsRelay Demo", WORKSPACE_SLUG);
        return db.queryForObject("select id from workspace where slug=?", UUID.class, WORKSPACE_SLUG);
    }

    private UUID user(String email, String name) {
        UUID id = stable("user:" + email);
        db.update("insert into app_user(id,email,display_name,password_hash,email_verified_at) values(?,?,?,?,current_timestamp) "
            + "on conflict(email) do update set display_name=excluded.display_name,password_hash=excluded.password_hash,"
            + "email_verified_at=coalesce(app_user.email_verified_at,current_timestamp)",
            id, email, name, passwords.encode(password));
        return db.queryForObject("select id from app_user where email=?", UUID.class, email);
    }

    private UUID membership(UUID workspace, UUID user, String role, String... permissions) {
        UUID id = stable("membership:" + workspace + ":" + user);
        db.update("insert into workspace_membership(id,workspace_id,user_id,role,status,delegated_permissions) "
            + "values(?,?,?,?::workspace_role,'ACTIVE',?) on conflict(workspace_id,user_id) do update set "
            + "role=excluded.role,status='ACTIVE',delegated_permissions=excluded.delegated_permissions,"
            + "suspended_at=null,suspended_by=null,updated_at=current_timestamp",
            id, workspace, user, role, permissions);
        return db.queryForObject("select id from workspace_membership where workspace_id=? and user_id=?", UUID.class, workspace, user);
    }

    private UUID team(UUID workspace, String name) {
        UUID id = stable("team:" + name);
        db.update("insert into team(id,workspace_id,name) select ?,?,? where not exists "
            + "(select 1 from team where workspace_id=? and lower(name)=lower(?) and archived_at is null) on conflict(id) do nothing",
            id, workspace, name, workspace, name);
        return db.queryForObject("select id from team where workspace_id=? and lower(name)=lower(?) and archived_at is null", UUID.class, workspace, name);
    }

    private void relation(String table, String memberColumn, UUID workspace, UUID team, UUID membership) {
        db.update("insert into " + table + "(workspace_id,team_id," + memberColumn + ") values(?,?,?) on conflict do nothing",
            workspace, team, membership);
    }

    private UUID service(UUID workspace, String name) {
        UUID id = stable("service:" + name);
        db.update("insert into workspace_service(id,workspace_id,name) select ?,?,? where not exists "
            + "(select 1 from workspace_service where workspace_id=? and lower(name)=lower(?) and active) on conflict(id) do nothing",
            id, workspace, name, workspace, name);
        return db.queryForObject("select id from workspace_service where workspace_id=? and lower(name)=lower(?) and active", UUID.class, workspace, name);
    }

    private UUID contact(UUID workspace, UUID creator, String name, String company, String email, String phone) {
        UUID id = stable("contact:" + email);
        db.update("insert into contact(id,workspace_id,display_name,company_name,email,normalized_email,phone,normalized_phone,created_by) "
            + "values(?,?,?,?,?,?,?,?,?) on conflict(id) do nothing",
            id, workspace, name, company, email, email, phone, phone, creator);
        return id;
    }

    private UUID lead(UUID workspace, UUID creator, UUID contact, UUID service, UUID team, String title, String summary,
                      String status, String source, String channel, String campaign, String qualification,
                      String lossReason, int ageDays, OffsetDateTime now) {
        UUID id = stable("lead:" + title);
        boolean closed = status.equals("WON") || status.equals("LOST");
        OffsetDateTime created = now.minusDays(ageDays);
        OffsetDateTime closedAt = closed ? created.plusDays(Math.max(1, ageDays / 3)) : null;
        String outcome = closed ? status : null;
        String lastOpen = closed ? (status.equals("WON") ? "PROPOSAL_SENT" : "QUALIFIED") : null;
        boolean unassigned = title.equals("Battery backup assessment");
        String firstTouch = source.equals("META")
            ? json(Map.of("channel", "WHATSAPP", "marketing_channel", channel, "campaign", campaign))
            : json(Map.of("intake_source", source));
        db.update("insert into lead(id,workspace_id,contact_id,service_id,title,enquiry_summary,status,intake_source,"
                + "marketing_channel,campaign,created_by,created_at,updated_at,qualification_summary,outcome,loss_reason,"
                + "closed_at,closed_by,last_open_status,version,queue_team_id,unassigned_reason,unassigned_since,"
                + "self_claim_enabled,intake_channel,intake_asset_id,first_touch) values(?,?,?,?,?,?,?::lead_status,"
                + "?::lead_intake_source,?,?,?,?,?,?,?,?,?, ?,?::lead_status,0,?,?,?,true,?,?,?::jsonb) on conflict(id) do nothing",
            id, workspace, contact, service, title, summary, status, source, channel, campaign, creator, created, created,
            qualification, outcome, lossReason, closedAt, closed ? creator : null, lastOpen, team,
            unassigned ? "New demo lead awaiting assignment" : null, unassigned ? created : null,
            source.equals("META") ? "WHATSAPP" : null, source.equals("META") ? "demo-phone-number-id" : null, firstTouch);
        activity(workspace, id, creator, "Demo Administrator", "LEAD_CREATED", created, Map.of("source", source, "seeded", true));
        if (!status.equals("NEW")) {
            String event = closed ? (status.equals("WON") ? "LEAD_WON" : "LEAD_LOST") : "STAGE_CHANGED";
            var stages=db.queryForMap("""
                select l.stage_id,s.id as first_id from lead l join pipeline_stage s on s.workspace_id=l.workspace_id
                and s.pipeline_id=l.pipeline_id and s.category='NEW' and not s.archived where l.id=?
                """,id);
            activity(workspace,id,creator,"Demo Administrator",event,closed?closedAt:created.plusHours(2),
                Map.of("seeded",true,"newStage",status,"newStageId",stages.get("stage_id"),"previousStageId",stages.get("first_id")));
        }
        return id;
    }

    private void assignment(UUID workspace, UUID lead, UUID membership, String role, UUID actor, String reason) {
        UUID id = stable("assignment:" + lead + ":" + membership + ":" + role);
        db.update("insert into lead_assignment(id,workspace_id,lead_id,membership_id,assignment_role,assigned_by,reason) "
            + "values(?,?,?,?,?::lead_assignment_role,?,?) on conflict(id) do nothing",
            id, workspace, lead, membership, role, actor, reason);
        db.update("update lead set unassigned_since=null,unassigned_reason=null where id=?", lead);
    }

    private void activity(UUID workspace, UUID lead, UUID actor, String label, String type, OffsetDateTime occurred, Object details) {
        UUID id = stable("activity:" + lead + ":" + type);
        db.update("insert into lead_activity(id,workspace_id,lead_id,event_type,occurred_at,actor_user_id,actor_label,details) "
            + "values(?,?,?,?::lead_activity_type,?,?,?,?::jsonb) on conflict(id) do nothing",
            id, workspace, lead, type, occurred, actor, label, json(details));
    }

    private void note(UUID workspace, UUID lead, UUID author, String label, String body, OffsetDateTime created) {
        UUID id = stable("note:" + lead);
        db.update("insert into internal_note(id,workspace_id,lead_id,author_user_id,author_label,body,created_at) "
            + "values(?,?,?,?,?,?,?) on conflict(id) do nothing", id, workspace, lead, author, label, body, created);
    }

    private void task(UUID workspace, UUID lead, UUID assignee, UUID creator, String title, String type, String priority, OffsetDateTime due) {
        UUID id = stable("task:" + lead + ":" + title);
        db.update("insert into follow_up_task(id,workspace_id,lead_id,title,task_type,priority,due_at,assignee_membership_id,created_by) "
            + "values(?,?,?,?,?,?::follow_up_priority,?,?,?) on conflict(id) do nothing",
            id, workspace, lead, title, type, priority, due, assignee, creator);
        db.update("insert into task_assignment_history(id,workspace_id,task_id,new_assignee_membership_id,actor_user_id) "
            + "values(?,?,?,?,?) on conflict(id) do nothing", stable("task-history:" + id), workspace, id, assignee, creator);
        db.update("insert into in_app_reminder(workspace_id,task_id,recipient_membership_id,trigger,assignment_version,schedule_version) "
            + "select workspace_id,id,assignee_membership_id,'ASSIGNED',assignment_version,schedule_version from follow_up_task "
            + "where id=? on conflict do nothing", id);
    }

    private UUID connection(UUID workspace, OffsetDateTime now) {
        UUID id = stable("connection:whatsapp");
        db.update("insert into integration_connection(id,workspace_id,provider,app_environment,environment,external_asset_id,"
                + "display_name,enabled,verification_state,secret_ciphertext,waba_id,business_display_number,api_version,"
                + "required_permissions,webhook_subscribed,test_ready,production_ready,verified_at,last_receipt_at,last_success_at,last_inbound_at) "
                + "values(?,?,'WHATSAPP_CLOUD','demo-local','SANDBOX','demo-phone-number-id','Demo WhatsApp (simulated)',"
                + "true,'VERIFIED',?,'demo-waba-id','+27 87 000 0000','v27.0',array['whatsapp_business_messaging','whatsapp_business_management'],"
                + "true,true,false,?,?,?,?) on conflict(id) do update set secret_ciphertext=excluded.secret_ciphertext,"
                + "display_name=excluded.display_name,enabled=true,verification_state='VERIFIED',webhook_subscribed=true,test_ready=true,"
                + "production_ready=false,last_inbound_at=excluded.last_inbound_at",
            id, workspace, credentials.encrypt("demo-token-not-valid"), now.minusDays(10), now.minusHours(2), now.minusHours(2), now.minusHours(2));
        return id;
    }

    private void template(UUID workspace, UUID connection, OffsetDateTime now) {
        UUID id = stable("template:consultation_follow_up");
        String components = json(java.util.List.of(Map.of(
            "type", "BODY",
            "text", "Hello {{1}}, your consultation is booked for {{2}}."
        )));
        db.update("insert into whatsapp_template_cache(id,workspace_id,connection_id,provider_template_id,name,language,"
                + "category,status,parameter_format,components,supported,synced_at) values(?,?,?,'demo-template-id',"
                + "'consultation_follow_up','en_US','UTILITY','APPROVED','POSITIONAL',?::jsonb,true,?) "
                + "on conflict(connection_id,name,language) do update set status='APPROVED',components=excluded.components,"
                + "supported=true,unsupported_reason=null,synced_at=excluded.synced_at",
            id, workspace, connection, components, now);
    }

    private void conversation(UUID workspace, UUID connection, UUID contact, UUID lead, UUID repMembership, UUID repUser,
                              String participant, String threadKey, OffsetDateTime inboundAt, String inboundBody,
                              String outboundBody, boolean templateMessage) {
        UUID conversation = stable("conversation:" + threadKey);
        UUID inbound = stable("message:" + threadKey + ":inbound");
        UUID outbound = stable("message:" + threadKey + ":outbound");
        UUID send = stable("send:" + threadKey);
        UUID correlation = stable("correlation:" + threadKey);
        OffsetDateTime outboundAt = inboundAt.plusMinutes(30);

        db.update("insert into contact_channel_identity(id,workspace_id,connection_id,contact_id,external_participant_id) "
            + "values(?,?,?,?,?) on conflict(connection_id,external_participant_id) do nothing",
            stable("identity:" + participant), workspace, connection, contact, participant);
        db.update("insert into conversation(id,workspace_id,connection_id,channel,external_thread_id,external_participant_id,"
                + "contact_id,lead_id,link_state,marketing_channel,campaign,latest_customer_at,first_touch,first_touch_at,created_at,updated_at) "
                + "values(?,?,?,'WHATSAPP',?,?,?,?,'LINKED','FACEBOOK_AD','Demo campaign',?,?::jsonb,?,?,?) on conflict(id) do update set "
                + "latest_customer_at=excluded.latest_customer_at,updated_at=excluded.updated_at",
            conversation, workspace, connection, threadKey, participant, contact, lead, inboundAt,
            json(Map.of("channel", "WHATSAPP", "source_type", "ad", "headline", "Demo campaign")),
            inboundAt, inboundAt, outboundAt);
        db.update("insert into conversation_message(id,workspace_id,conversation_id,connection_id,provider,provider_message_id,"
                + "direction,content_type,body,provider_occurred_at,received_at,lead_id,sender_external_id,provider_content) "
                + "values(?,?,?,?,'WHATSAPP_CLOUD',?,'INBOUND','TEXT',?,?,?,?,?,?::jsonb) on conflict(id) do update set "
                + "body=excluded.body,provider_occurred_at=excluded.provider_occurred_at,received_at=excluded.received_at",
            inbound, workspace, conversation, connection, "demo-in-" + threadKey, inboundBody, inboundAt, inboundAt, lead,
            participant, json(Map.of("seeded", true)));

        if(outboundBody==null)return;
        String kind = templateMessage ? "TEMPLATE" : "FREE_FORM";
        String templateName = templateMessage ? "consultation_follow_up" : null;
        String templateLanguage = templateMessage ? "en_US" : null;
        String parameters = templateMessage ? json(Map.of("body.1", "Thabo", "body.2", "tomorrow at 10:00")) : "{}";
        db.update("insert into outbound_send(id,workspace_id,conversation_id,connection_id,lead_id,contact_id,rep_membership_id,"
                + "client_request_id,request_fingerprint,correlation_id,kind,body,template_name,template_language,template_category,"
                + "template_parameters,rendered_preview,state,attempt_count,provider_message_id,provider_accepted_at,provider_status_at) "
                + "values(?,?,?,?,?,?,?,? ,?,?,?::outbound_message_kind,?,?,?,?,?::jsonb,?,'DELIVERED',1,?,?,?) on conflict(id) do update set "
                + "rendered_preview=excluded.rendered_preview,state='DELIVERED',provider_accepted_at=excluded.provider_accepted_at,"
                + "provider_status_at=excluded.provider_status_at,updated_at=current_timestamp",
            send, workspace, conversation, connection, lead, contact, repMembership, "demo-" + threadKey,
            sha256(threadKey + outboundBody), correlation, kind, templateMessage ? null : outboundBody, templateName,
            templateLanguage, templateMessage ? "UTILITY" : null, parameters, outboundBody,
            "demo-out-" + threadKey, outboundAt, outboundAt.plusMinutes(1));
        db.update("insert into conversation_message(id,workspace_id,conversation_id,connection_id,provider,provider_message_id,"
                + "direction,content_type,body,provider_occurred_at,received_at,rep_membership_id,delivery_state,lead_id,"
                + "provider_content,outbound_send_id) values(?,?,?,?,'WHATSAPP_CLOUD',?,'OUTBOUND',?,?,?,?,?,'DELIVERED',?,?::jsonb,?) "
                + "on conflict(id) do update set body=excluded.body,provider_occurred_at=excluded.provider_occurred_at,"
                + "received_at=excluded.received_at,delivery_state='DELIVERED'",
            outbound, workspace, conversation, connection, "demo-out-" + threadKey,
            templateMessage ? "TEMPLATE" : "TEXT", outboundBody, outboundAt, outboundAt, repMembership, lead,
            json(Map.of("seeded", true, "kind", kind)), send);
        db.update("insert into contact_messaging_preference_event(id,workspace_id,contact_id,connection_id,conversation_id,"
                + "preference,scope,source,evidence_at,actor_user_id,reason) values(?,?,?,?,?,'OPT_IN','WHATSAPP_ALL',"
                + "'STAFF_RECORDED',?,?,?) on conflict(id) do update set evidence_at=excluded.evidence_at,"
                + "actor_user_id=excluded.actor_user_id,reason=excluded.reason",
            stable("preference:" + contact), workspace, contact, connection, conversation, inboundAt, repUser,
            "Demo consent evidence for local testing only");
    }

    private void audit(UUID workspace, UUID actor, OffsetDateTime now) {
        db.update("insert into audit_event(id,workspace_id,actor_user_id,occurred_at,action,entity_type,entity_id,changed_fields,reason) "
            + "values(?,?,?,?, 'DEMO_DATA_SEEDED','workspace',?,?::jsonb,'Explicit local-only seed') on conflict(id) do nothing",
            stable("audit:seed"), workspace, actor, now, workspace,
            json(Map.of("workspaceSlug", WORKSPACE_SLUG, "simulatedWhatsApp", true)));
    }

    private UUID stable(String key) {
        return UUID.nameUUIDFromBytes(("leadsrelay-demo:" + key).getBytes(StandardCharsets.UTF_8));
    }

    private String sha256(String value) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private String json(Object value) {
        try {
            return json.writeValueAsString(value);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }
}
