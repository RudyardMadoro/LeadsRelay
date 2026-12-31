package com.leadsrelay.iam;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.*;
import java.util.*;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

@Service
public class IntegrationService {
 private static final Logger log=LoggerFactory.getLogger(IntegrationService.class);
 private final JdbcTemplate db; private final IamService iam; private final ObjectMapper json; private final TransactionTemplate tx; private final WhatsAppService whatsApp; private final OutboundService outbound; private final LeadAccessPolicy accessPolicy;
 private final String fixtureSecret; private final int maxAttempts; private final FacebookWebhookService facebook;
 private final InstagramWebhookService instagram; private final MessengerWebhookService messenger; private final InboxMedia media;
 IntegrationService(InstagramWebhookService instagram,MessengerWebhookService messenger, InboxMedia media, JdbcTemplate db,IamService iam,ObjectMapper json,TransactionTemplate tx,WhatsAppService whatsApp,OutboundService outbound,LeadAccessPolicy accessPolicy,FacebookWebhookService facebook,
   @Value("${app.fixture-webhook-secret:local-fixture-webhook-only}") String fixtureSecret,
   @Value("${app.webhook-max-attempts:5}") int maxAttempts){this.db=db;this.iam=iam;this.json=json;this.tx=tx;this.whatsApp=whatsApp;this.outbound=outbound;this.accessPolicy=accessPolicy;this.facebook=facebook;this.instagram=instagram;this.messenger=messenger;this.media=media;this.fixtureSecret=fixtureSecret;this.maxAttempts=maxAttempts;}

 public String verifyWhatsAppCallback(String mode,String challenge,String token){return whatsApp.verifyCallback(mode,challenge,token);}
 public Map<String,Object> receiveWhatsApp(String signature,byte[] raw){return whatsApp.receive(signature,raw);}

 public Map<String,Object> receiveFixture(String appEnvironment,String signature,byte[] raw){
  if(!validSignature(raw,signature))throw new ApiException(HttpStatus.UNAUTHORIZED,"INVALID_SIGNATURE","Invalid webhook signature");
  Map<String,Object> envelope;
  try{envelope=json.readValue(raw,new TypeReference<>(){});}catch(Exception e){throw bad("Malformed webhook payload");}
  Object value=envelope.get("items"); if(!(value instanceof List<?> items))throw bad("Webhook items must be an array");
  try{return Objects.requireNonNull(tx.execute(s->{
   UUID receipt=UUID.randomUUID(); db.update("insert into webhook_receipt(id,provider,app_environment,payload,payload_sha256) values(?,'FIXTURE',?,?::jsonb,?)",receipt,appEnvironment,utf8(raw),sha256(raw));
   int accepted=0,deduplicated=0;
   for(Object rawItem:items){
    Map<String,Object> item=rawItem instanceof Map<?,?> m?cast(m):Map.of("malformed",true);
     String asset=text(item.get("assetId")),event=text(item.get("eventId")); String key=appEnvironment+":"+Objects.requireNonNullElse(asset,"<missing>")+":"+(event!=null?event:sha256(bytes(item)));
    UUID connection=null,wid=null; String failure=null,state="PENDING";
    var routes=asset==null?List.<UUID[]>of():db.query("select id,workspace_id from integration_connection where provider='FIXTURE' and app_environment=? and external_asset_id=? and enabled",(r,n)->new UUID[]{r.getObject(1,UUID.class),r.getObject(2,UUID.class)},appEnvironment,asset);
    if(routes.size()!=1){state="QUARANTINED";failure=routes.isEmpty()?"No enabled asset mapping":"Ambiguous asset mapping";}else{connection=routes.getFirst()[0];wid=routes.getFirst()[1];}
    int inserted=db.update("insert into webhook_item(id,receipt_id,connection_id,workspace_id,provider,external_asset_id,deduplication_key,item_payload,state,failure_reason,provider_occurred_at) values(?,?,?,?, 'FIXTURE',?,?,?::jsonb,?::integration_state,?,? ) on conflict(provider,deduplication_key) do nothing",UUID.randomUUID(),receipt,connection,wid,asset,key,string(item),state,failure,occurredValue(item.get("occurredAt")));if(inserted==1)accepted++;else deduplicated++;
   }
   db.update("update integration_connection set last_receipt_at=current_timestamp where id in(select distinct connection_id from webhook_item where receipt_id=? and connection_id is not null)",receipt);
   log.info("webhook.received provider=FIXTURE receipt={} accepted={} deduplicated={}",receipt,accepted,deduplicated);
   return Map.<String,Object>of("receiptId",receipt,"accepted",accepted,"deduplicated",deduplicated);
  }));}catch(ApiException e){throw e;}catch(Exception e){log.error("webhook.persistence_failed provider=FIXTURE type={}",e.getClass().getSimpleName());throw new ApiException(HttpStatus.SERVICE_UNAVAILABLE,"DURABLE_STORAGE_FAILED","Webhook could not be stored; retry delivery");}
 }

 // Paused channels keep the signed, deduplicated item pending. Delivery, consent,
 // deletion and read events still reconcile messages sent before the pause.
 private static final String CHANNEL_ACTIVE="""
    and not billing_expired and (billing_blocked_at is null or exists(select from webhook_receipt r where r.id=webhook_item.receipt_id and r.expires_at>now()))
    and exists(select from workspace where id=webhook_item.workspace_id and lifecycle='ACTIVE')
    and (provider='FIXTURE' or
        (provider='WHATSAPP_CLOUD' and item_payload->>'kind'='STATUS') or
        (provider in ('INSTAGRAM','FACEBOOK_MESSENGER') and item_payload->>'type' not in ('MESSAGE','POSTBACK','REFERRAL')) or
        exists(select from workspace w where w.id=webhook_item.workspace_id and
            (case when webhook_item.provider='WHATSAPP_CLOUD' then 'WHATSAPP' else webhook_item.provider end)=any(w.enabled_channels)))
    """;

 public int processDue(){
  db.update("update webhook_item set state='RETRY_SCHEDULED',next_attempt_at=current_timestamp,failure_reason='Recovered interrupted processing' where state='PROCESSING' and processing_started_at<current_timestamp-interval '5 minutes'");
  var ids=db.query("select id from webhook_item where state in('PENDING','RETRY_SCHEDULED') and next_attempt_at<=current_timestamp "+CHANNEL_ACTIVE+" order by created_at,id limit 50",(r,n)->r.getObject(1,UUID.class));
  int completed=0; for(UUID id:ids)if(processOne(id))completed++; return completed;
 }

 private enum Work { COMPLETE, NEXT_PHASE, INCOMPLETE }
 private record Item(UUID workspace, UUID connection, String payload, int attempt, String provider) {}

 boolean processOne(UUID id) {
  for (int phase=0; phase<2; phase++) {
   try {
    Work result=tx.execute(s->processClaim(id));
    if(result!=Work.NEXT_PHASE) return result==Work.COMPLETE;
   } catch(Exception e) {
    var restriction=EntitlementService.restriction(e);
    if(restriction==null) log.error("webhook.processing_failed item={} type={}",id,e.getClass().getSimpleName());
    // The failed transaction rolled back. A different worker may already have completed its claim.
    tx.executeWithoutResult(s->{
     Item item=claim(id);
     if(item==null)return;
     if(restriction!=null) {
      db.update("""
          update webhook_item set state='QUARANTINED',processing_started_at=null,failure_reason=?,
          billing_blocked_at=coalesce(billing_blocked_at,now()) where id=?
          """,restriction.code()+": "+restriction.getMessage(),id);
      db.update("""
          insert into notification(workspace_id,kind,billing_key,message)
          values(?,'BILLING','blocked:'||(now() at time zone 'UTC')::date,'Inbound events are waiting for subscription review.')
          on conflict do nothing
          """,item.workspace());
      return;
     }
     if(FacebookWebhookService.PROVIDER.equals(item.provider())) {
      facebook.rolledBackAttempt(item.workspace(),id);
      facebookFailure(id,item,new FacebookLeadAdsClient.Failure("PROCESSING",redact(e),true,0));
     } else fail(id,item.attempt(),redact(e),true);
    });
    return false;
   }
  }
  return false;
 }

 private Item claim(UUID id) {
  return db.query("""
    select workspace_id,connection_id,item_payload::text,attempt_count,provider from webhook_item
    where id=? and state in('PENDING','RETRY_SCHEDULED') and next_attempt_at<=current_timestamp
    """+CHANNEL_ACTIVE+" for update skip locked",(r,n)->new Item(r.getObject(1,UUID.class),r.getObject(2,UUID.class),r.getString(3),r.getInt(4)+1,r.getString(5)),id)
    .stream().findFirst().orElse(null);
 }

 private Work processClaim(UUID id) {
  Item claim=claim(id);
  if(claim==null) return Work.INCOMPLETE;
  db.update("update webhook_item set state='PROCESSING',processing_started_at=current_timestamp,attempt_count=? where id=?",claim.attempt(),id);
  Map<String,Object> item;
  try { item=json.readValue(claim.payload(),new TypeReference<>(){}); }
  catch(Exception e) { fail(id,claim.attempt(),"Malformed item",false); return Work.INCOMPLETE; }
  switch(claim.provider()) {
   case "FIXTURE" -> {
    if(Boolean.TRUE.equals(item.get("transientFailure"))) { fail(id,claim.attempt(),"Fixture transient failure",true); return Work.INCOMPLETE; }
    if(text(item.get("messageId"))==null || text(item.get("participantId"))==null) {
     fail(id,claim.attempt(),"Missing message or participant identity",false); return Work.INCOMPLETE;
    }
    iam.feature(claim.workspace(),"SHARED_INBOX","LEAD_MANAGEMENT");
    ingest(claim.workspace(),claim.connection(),item);
   }
   case "WHATSAPP_CLOUD" -> whatsApp.process(claim.workspace(),claim.connection(),item);
   case InstagramWebhookService.PROVIDER -> {
    if (!instagram.process(claim.workspace(),claim.connection(),id,item)) {
     fail(id,claim.attempt(),"Instagram account unavailable. Verify the connection and replay.",false);
     return Work.INCOMPLETE;
    }
    db.update("update webhook_replay_audit set outcome='COMPLETED' where webhook_item_id=? and outcome='SCHEDULED'",id);
   }
   case MessengerWebhookService.PROVIDER -> {
    if (!messenger.process(claim.workspace(),claim.connection(),id,item)) {
     fail(id,claim.attempt(),"Messenger Page unavailable. Verify the connection and replay.",false);
     return Work.INCOMPLETE;
    }
   }
   case FacebookWebhookService.PROVIDER -> {
    iam.feature(claim.workspace(),"FACEBOOK_LEAD_ADS","LEAD_MANAGEMENT");
    try {
     if(!facebook.process(claim.workspace(),claim.connection(),id,item))return Work.NEXT_PHASE;
    } catch(FacebookLeadAdsClient.Failure failure) {
     facebookFailure(id,claim,failure);
     return Work.INCOMPLETE;
    }
   }
   default -> { fail(id,claim.attempt(),"Unsupported integration provider",false); return Work.INCOMPLETE; }
  }
  db.update("update webhook_item set state='COMPLETED',completed_at=current_timestamp,processing_started_at=null,failure_reason=null,billing_blocked_at=null where id=?",id);
  if (!FacebookWebhookService.PROVIDER.equals(claim.provider()) || Boolean.TRUE.equals(db.queryForObject(
          "select exists(select 1 from facebook_lead_submission where id=? and status='COMPLETED')",Boolean.class,id)))
   db.update("update integration_connection set last_success_at=current_timestamp,latest_error=case when provider in ('FACEBOOK_MESSENGER','INSTAGRAM') then latest_error when test_ready or provider<>'FACEBOOK_LEAD_ADS' then null else latest_error end where id=?",claim.connection());
  log.info("webhook.processed provider={} item={} attempt={}",claim.provider(),id,claim.attempt());
  return Work.COMPLETE;
 }

 private void facebookFailure(UUID id, Item claim, FacebookLeadAdsClient.Failure failure) {
  boolean retry=failure.retry && claim.attempt()<maxAttempts;
  fail(id,claim.attempt(),failure.getMessage(),retry);
  if (retry) {
   long bound=Math.min(300,1L<<Math.min(claim.attempt()+1,12));
   long jittered=java.util.concurrent.ThreadLocalRandom.current().nextLong(Math.max(1,bound/2),bound+1);
   db.update("update webhook_item set next_attempt_at=clock_timestamp()+(? * interval '1 second') where id=?",
           Math.max(jittered,failure.retryAfterSeconds),id);
  }
  facebook.failed(claim.workspace(),claim.connection(),id,failure,retry);
 }

 private boolean fail(UUID id,int attempt,String reason,boolean retry){boolean again=retry&&attempt<maxAttempts;long seconds=Math.min(300,1L<<Math.min(attempt,8));db.update("update webhook_item set state=?::integration_state,attempt_count=greatest(attempt_count,?),next_attempt_at=current_timestamp+(? * interval '1 second'),processing_started_at=null,failure_reason=? where id=?",again?"RETRY_SCHEDULED":"QUARANTINED",attempt,seconds,reason,id);db.update("update integration_connection set latest_error=? where id=(select connection_id from webhook_item where id=?)",reason,id);log.warn("webhook.failed item={} retry={} attempt={} reason={}",id,again,attempt,reason);return false;}

 private void ingest(UUID wid,UUID connection,Map<String,Object> item){
  String participant=text(item.get("participantId")),thread=Objects.requireNonNullElse(text(item.get("threadId")),participant),message=text(item.get("messageId"));
  String channel=Objects.requireNonNullElse(text(item.get("channel")),"FIXTURE"),content=Objects.requireNonNullElse(text(item.get("contentType")),"TEXT"),body=text(item.get("body"));Instant occurred=Objects.requireNonNullElse(instant(item.get("occurredAt")),Instant.now());
  UUID contact=db.query("select contact_id from contact_channel_identity where connection_id=? and external_participant_id=?",(r,n)->r.getObject(1,UUID.class),connection,participant).stream().findFirst().orElse(null);
  if(contact==null){contact=UUID.randomUUID();String name=Objects.requireNonNullElse(text(item.get("customerName")),participant);db.update("insert into contact(id,workspace_id,display_name,phone,normalized_phone,created_by) select ?,?,?,?, ?,m.user_id from workspace_membership m where m.workspace_id=? and m.status='ACTIVE' order by case m.role when 'WORKSPACE_ADMIN' then 0 else 1 end limit 1",contact,wid,name,participant,LeadService.phone(participant),wid);db.update("insert into contact_channel_identity(workspace_id,connection_id,contact_id,external_participant_id) values(?,?,?,?)",wid,connection,contact,participant);}
  UUID conversation=db.query("select id from conversation where connection_id=? and external_thread_id=?",(r,n)->r.getObject(1,UUID.class),connection,thread).stream().findFirst().orElse(null);
  UUID lead=null;String linkState="UNLINKED",reason="No matching opportunity";
  if(conversation==null){var leads=db.query("select id from lead where workspace_id=? and contact_id=? and status not in('WON','LOST') order by created_at,id",(r,n)->r.getObject(1,UUID.class),wid,contact);if(leads.size()==1){lead=leads.getFirst();linkState="LINKED";reason=null;}else if(leads.size()>1){linkState="AMBIGUOUS";reason="Multiple open opportunities match this contact";}else{lead=createInboundLead(wid,contact,item);linkState="LINKED";reason=null;}conversation=UUID.randomUUID();db.update("insert into conversation(id,workspace_id,connection_id,channel,external_thread_id,external_participant_id,contact_id,lead_id,link_state,link_reason,marketing_channel,campaign) values(?,?,?,?,?,?,?,?,?,?,?,?)",conversation,wid,connection,channel,thread,participant,contact,lead,linkState,reason,text(item.get("marketingChannel")),text(item.get("campaign")));}
  int inserted=db.update("insert into conversation_message(workspace_id,conversation_id,connection_id,provider,provider_message_id,direction,content_type,body,unavailable_attachment,provider_occurred_at,received_at) values(?,?,?,'FIXTURE',?,'INBOUND',?,?,?, ?,current_timestamp) on conflict(connection_id,provider_message_id) do nothing",wid,conversation,connection,message,content,body,!Set.of("TEXT","IMAGE","DOCUMENT","AUDIO","VIDEO").contains(content),OffsetDateTime.ofInstant(occurred,ZoneOffset.UTC));
   if(inserted==0)return;db.update("update conversation set latest_customer_at=greatest(coalesce(latest_customer_at,?::timestamptz),?::timestamptz),updated_at=current_timestamp where id=?",OffsetDateTime.ofInstant(occurred,ZoneOffset.UTC),OffsetDateTime.ofInstant(occurred,ZoneOffset.UTC),conversation);
  lead=db.queryForObject("select lead_id from conversation where id=?",UUID.class,conversation);if(lead!=null){db.update("update conversation_message set lead_id=? where connection_id=? and provider_message_id=?",lead,connection,message);db.update("insert into lead_activity(workspace_id,lead_id,event_type,actor_label,details,occurred_at) values(?,?,'CUSTOMER_MESSAGE_RECEIVED','Customer',jsonb_build_object('conversationId',?,'messageId',?),?)",wid,lead,conversation,message,OffsetDateTime.ofInstant(occurred,ZoneOffset.UTC));}
 }

 private UUID createInboundLead(UUID wid,UUID contact,Map<String,Object> item){UUID service=db.query("select id from workspace_service where workspace_id=? and active order by created_at,id limit 1",(r,n)->r.getObject(1,UUID.class),wid).stream().findFirst().orElse(null);if(service==null){service=UUID.randomUUID();db.update("insert into workspace_service(id,workspace_id,name) values(?,?,'Inbound enquiries')",service,wid);}UUID actor=db.queryForObject("select user_id from workspace_membership where workspace_id=? and status='ACTIVE' order by case role when 'WORKSPACE_ADMIN' then 0 else 1 end limit 1",UUID.class,wid);UUID lead=UUID.randomUUID();db.update("insert into lead(id,workspace_id,contact_id,service_id,title,enquiry_summary,intake_source,marketing_channel,campaign,created_by,unassigned_reason) values(?,?,?,?,?,?,'META',?,?,?,'Inbound conversation awaiting assignment')",lead,wid,contact,service,Objects.requireNonNullElse(text(item.get("subject")),"Inbound conversation"),text(item.get("body")),text(item.get("marketingChannel")),text(item.get("campaign")),actor);db.update("insert into lead_activity(workspace_id,lead_id,event_type,actor_user_id,actor_label,details) values(?,?,'LEAD_CREATED',?,'Integration',jsonb_build_object('stage','NEW','intakeSource','META'))",wid,lead,actor);return lead;}

 public Map<String,Object> inbox(String token,UUID wid,String view,int page,int size) {
    return inbox(token,wid,view,page,size,null);
 }
 public Map<String,Object> inbox(String token,UUID wid,String view,int page,int size,UUID leadId) {
    return inbox(token,wid,view,page,size,leadId,null,null,null);
 }
 public Map<String,Object> unread(String token,UUID wid){
    var viewer=iam.require(token,wid,"VIEW_SALES_DATA");
    long count=db.queryForObject("""
        select count(*) from conversation c join conversation_message m on m.workspace_id=c.workspace_id and m.conversation_id=c.id
        left join conversation_read_state r on r.workspace_id=c.workspace_id and r.conversation_id=c.id and r.membership_id=?
        where c.workspace_id=? and m.direction='INBOUND' and m.received_at>coalesce(r.last_read_received_at,'-infinity'::timestamptz)
            and (%s)
        """.formatted(visibility(viewer,"c")),Long.class,viewer.membershipId(),wid);
    return Map.of("unreadCount",count);
 }
 public Map<String,Object> inbox(String token,UUID wid,String view,int page,int size,UUID leadId,String channel,UUID connectionId,String search) {
    return inbox(token,wid,view,page,size,leadId,channel,connectionId,search,null);
 }
 public Map<String,Object> inbox(String token,UUID wid,String view,int page,int size,UUID leadId,String channel,UUID connectionId,String search,UUID contactId) {
    var a=iam.require(token,wid,"VIEW_SALES_DATA");
    int n=Math.clamp(size,1,100),p=Math.max(page,0);
    String filter=switch(view.toUpperCase(Locale.ROOT)){
        case "UNASSIGNED" -> "c.lead_id is not null and not exists(select 1 from lead_assignment x where x.workspace_id=c.workspace_id and x.lead_id=c.lead_id and x.ended_at is null)";
        case "MINE" -> "exists(select 1 from lead_assignment x where x.workspace_id=c.workspace_id and x.lead_id=c.lead_id and x.membership_id='"+a.membershipId()+"'::uuid and x.ended_at is null)";
        default -> "true";
    };
    String where=" where c.workspace_id=? and (?::uuid is null or c.lead_id=?) and ("+visibility(a,"c")+") and ("+filter+")";
    String q=LeadService.blank(search);
    if (q!=null && q.length()>200) throw bad("Search is limited to 200 characters.");
    where+="""
         and (?::uuid is null or c.contact_id=?) and (?::text is null or c.channel=?) and (?::uuid is null or c.connection_id=?)
         and (?::text is null or strpos(lower(concat_ws(' ',co.display_name,l.title,ic.display_name,co.phone,co.email,ic.instagram_username,i.username,concat('@',i.username))),lower(?))>0
            or exists(select 1 from conversation_message match where match.workspace_id=c.workspace_id
                and match.conversation_id=c.id and strpos(lower(match.body),lower(?))>0))
        """;
    long total=db.queryForObject("""
        select count(*) from conversation c join contact co on co.id=c.contact_id and co.workspace_id=c.workspace_id
        join integration_connection ic on ic.id=c.connection_id and ic.workspace_id=c.workspace_id
        left join contact_channel_identity i on i.workspace_id=c.workspace_id and i.connection_id=c.connection_id
            and i.external_participant_id=c.external_participant_id and i.contact_id=c.contact_id
        left join lead l on l.id=c.lead_id and l.workspace_id=c.workspace_id
        """+where,Long.class,wid,leadId,leadId,contactId,contactId,channel,channel,connectionId,connectionId,q,q,q);
    var items=db.query("""
        select c.id,co.display_name,c.channel,c.link_state,c.link_reason,c.latest_customer_at,l.id,l.title,l.status::text,
            u.display_name,(select count(*) from conversation_message incoming where incoming.workspace_id=c.workspace_id
                and incoming.conversation_id=c.id and incoming.direction='INBOUND'
                and incoming.received_at>coalesce(read.last_read_received_at,'-infinity'::timestamptz)) unread,
            case when ic.provider='INSTAGRAM' then coalesce('@'||ic.instagram_username,ic.display_name)
                 when ic.provider='FACEBOOK_MESSENGER' then ic.display_name else ic.business_display_number end,ic.external_asset_id,last.provider_occurred_at,last.preview,
            case when c.link_state not in ('LINKED','CONTACT_ONLY') then 'Needs review'
                when last.delivery_state in ('QUEUED','FAILED','UNCERTAIN','BLOCKED') then initcap(last.delivery_state)
                when last.direction='OUTBOUND' then 'Awaiting reply' else 'Open' end,c.connection_id,
            i.profile_picture is not null,i.username,i.first_interaction_at,c.first_touch,i.last_interaction_at
        from conversation c join contact co on co.id=c.contact_id and co.workspace_id=c.workspace_id
        join integration_connection ic on ic.id=c.connection_id and ic.workspace_id=c.workspace_id
        left join contact_channel_identity i on i.workspace_id=c.workspace_id and i.connection_id=c.connection_id
            and i.external_participant_id=c.external_participant_id and i.contact_id=c.contact_id
        left join lead l on l.id=c.lead_id and l.workspace_id=c.workspace_id
        left join lead_assignment a on a.workspace_id=c.workspace_id and a.lead_id=c.lead_id and a.assignment_role='PRIMARY' and a.ended_at is null
        left join workspace_membership m on m.id=a.membership_id and m.workspace_id=a.workspace_id
        left join app_user u on u.id=m.user_id
        left join conversation_read_state read on read.workspace_id=c.workspace_id and read.conversation_id=c.id and read.membership_id=?
        left join lateral (
            select msg.provider_occurred_at,left(coalesce(nullif(msg.body,''),msg.content_type),180) preview,msg.direction,msg.delivery_state
            from conversation_message msg where msg.workspace_id=c.workspace_id and msg.conversation_id=c.id
            order by msg.provider_occurred_at desc,msg.id desc limit 1
        ) last on true
        """+where+" order by last.provider_occurred_at desc nulls last,c.id desc limit ? offset ?",
        (r,x)->map("id",r.getObject(1),"customer",r.getString(2),"channel",r.getString(3),"linkState",r.getString(4),
            "linkReason",r.getString(5),"latestCustomerAt",r.getObject(6),"leadId",r.getObject(7),"leadTitle",r.getString(8),
            "stage",r.getString(9),"owner",r.getString(10),"unread",r.getLong(11)>0,"unreadCount",r.getLong(11),
            "receivingNumber",Objects.requireNonNullElse(r.getString(12),r.getString(13)),"latestActivityAt",r.getObject(14),
            "preview",r.getString(15),"status",r.getString(16),"connectionId",r.getObject(17),
            "avatarUrl",r.getBoolean(18)?avatarUrl(wid,r.getObject(1,UUID.class)):null,
            "username",r.getString(19),"firstCustomerAt",r.getObject(20),"firstTouch",jsonMap(r.getString(21)),
            "lastInteractionAt",r.getObject(22)),
            a.membershipId(),wid,leadId,leadId,contactId,contactId,channel,channel,connectionId,connectionId,q,q,q,n,(long)p*n);
    var pages=db.query("""
        select id,display_name from integration_connection where workspace_id=? and provider='FACEBOOK_MESSENGER'
        order by display_name,id
        """,(r,i)->Map.of("id",r.getObject(1),"name",r.getString(2)),wid);
    var accounts=db.query("""
        select id,coalesce('@'||instagram_username,display_name) from integration_connection
        where workspace_id=? and provider='INSTAGRAM' order by display_name,id
        """,(r,i)->Map.of("id",r.getObject(1),"name",r.getString(2)),wid);
    return Map.of("items",items,"page",p,"size",n,"total",total,"messengerPages",pages,"instagramAccounts",accounts);
 }
 private String avatarUrl(UUID wid,UUID id){return "/api/workspaces/"+wid+"/inbox/"+id+"/avatar";}

 public Map<String,Object> thread(String token,UUID wid,UUID id,int page,int size) {
    var viewer=iam.require(token,wid,"VIEW_SALES_DATA");
    int n=Math.clamp(size,1,100),p=Math.max(page,0);
    var c=db.query("""
        select c.id,c.channel,c.link_state,c.link_reason,c.lead_id,co.display_name,c.marketing_channel,c.campaign,c.first_touch,
            case when ic.provider='INSTAGRAM' then coalesce('@'||ic.instagram_username,ic.display_name)
                 when ic.provider='FACEBOOK_MESSENGER' then ic.display_name else ic.business_display_number end,
            ic.external_asset_id,c.external_participant_id,l.title,owner.display_name,c.connection_id,i.profile_picture is not null,
            i.username,i.first_interaction_at,c.latest_customer_at,l.status::text,i.last_interaction_at
        from conversation c left join lead l on l.workspace_id=c.workspace_id and l.id=c.lead_id
        left join lead_assignment la on la.workspace_id=c.workspace_id and la.lead_id=c.lead_id
            and la.assignment_role='PRIMARY' and la.ended_at is null
        left join workspace_membership wm on wm.workspace_id=c.workspace_id and wm.id=la.membership_id
        left join app_user owner on owner.id=wm.user_id
        join contact co on co.id=c.contact_id and co.workspace_id=c.workspace_id
        join integration_connection ic on ic.id=c.connection_id and ic.workspace_id=c.workspace_id
        left join contact_channel_identity i on i.workspace_id=c.workspace_id and i.connection_id=c.connection_id
            and i.external_participant_id=c.external_participant_id and i.contact_id=c.contact_id
        where c.workspace_id=? and c.id=? and (%s)
        """.formatted(visibility(viewer,"c")),(r,x)->map("id",r.getObject(1),"channel",r.getString(2),
            "linkState",r.getString(3),"linkReason",r.getString(4),"leadId",r.getObject(5),"customer",r.getString(6),
            "marketingChannel",r.getString(7),"campaign",r.getString(8),"firstTouch",jsonMap(r.getString(9)),
            "receivingNumber",Objects.requireNonNullElse(r.getString(10),r.getString(11)),"sender",r.getString(12),
            "leadTitle",r.getString(13),"owner",r.getString(14),"connectionId",r.getObject(15),
            "avatarUrl",r.getBoolean(16)?avatarUrl(wid,id):null,"username",r.getString(17),"firstCustomerAt",r.getObject(18),
            "latestCustomerAt",r.getObject(19),"stage",r.getString(20),"lastInteractionAt",r.getObject(21)),wid,id).stream().findFirst().orElseThrow(this::hidden);
    long total=db.queryForObject("select count(*) from conversation_message where workspace_id=? and conversation_id=?",Long.class,wid,id);
    var messages=db.query("""
        select m.id,m.direction::text,m.content_type,m.body,m.unavailable_attachment,m.provider_occurred_at,m.received_at,
            m.delivery_state,m.lead_id,m.reply_to_provider_message_id,m.referral,m.media_state,u.display_name,
            m.outbound_send_id,s.correlation_id,s.failure_code,s.failure_reason,s.review_required,s.template_name,s.template_language,
            m.external_reply,m.content_state,m.reaction,m.edited_at,m.reference_id,
            case when m.provider='INSTAGRAM' and m.provider_message_id not like 'pending:%' then m.provider_message_id end
        from conversation_message m
        left join workspace_membership rm on rm.id=m.rep_membership_id and rm.workspace_id=m.workspace_id
        left join app_user u on u.id=rm.user_id
        left join outbound_send s on s.id=m.outbound_send_id and s.workspace_id=m.workspace_id
        where m.workspace_id=? and m.conversation_id=? order by m.provider_occurred_at desc,m.id desc limit ? offset ?
        """,(r,x)->map("id",r.getObject(1),"direction",r.getString(2),"contentType",r.getString(3),
            "body",Objects.requireNonNullElse(r.getString(4),""),"attachmentUnavailable",r.getBoolean(5),"occurredAt",r.getObject(6),
            "receivedAt",r.getObject(7),"deliveryState",Objects.requireNonNullElse(r.getString(8),""),"leadId",r.getObject(9),
            "replyToProviderMessageId",r.getString(10),"referral",jsonMap(r.getString(11)),"mediaState",r.getString(12),
            "sentBy",r.getString(13),"outboundSendId",r.getObject(14),"correlationId",r.getObject(15),"failureCode",r.getString(16),
            "failureReason",r.getString(17),"reviewRequired",r.getBoolean(18),"templateName",r.getString(19),
            "templateLanguage",r.getString(20),"external",r.getBoolean(21),"contentState",r.getString(22),
            "reaction",r.getString(23),"editedAt",r.getObject(24),"referenceId",r.getString(25),
            "providerMessageId",r.getString(26)),wid,id,n,(long)p*n);
    if (!messages.isEmpty()) {
        var attachments=new HashMap<UUID,List<Map<String,Object>>>();
        db.query("""
            select message_id,id,original_filename,content_type,state,media_kind,provider_attachment_id,size_bytes,expires_at from private_attachment
            where workspace_id=? and conversation_id=? and message_id=any(?) order by created_at,media_id
            """,r->{attachments.computeIfAbsent(r.getObject(1,UUID.class),key->new ArrayList<>()).add(
                map("attachmentId",r.getObject(2),"filename",r.getString(3),"mediaType",r.getString(4),"mediaState",r.getString(5),
                    "mediaKind",r.getString(6),"referenceId",r.getString(7),"sizeBytes",r.getObject(8),"expiresAt",r.getObject(9)));
            },wid,id,messages.stream().map(m->(UUID)m.get("id")).toArray(UUID[]::new));
        for (var m:messages) {
            var parts=attachments.get(m.get("id"));
            if (parts!=null) {
                m.putAll(parts.getFirst());
                m.put("attachments",parts);
            }
        }
    }
    c.put("messages",messages);
    c.put("page",p);
    c.put("size",n);
    c.put("total",total);
    return c;
 }
 public void read(String token,UUID wid,UUID id){var a=iam.require(token,wid,"VIEW_SALES_DATA");requireConversation(a,id);db.update("insert into conversation_read_state(workspace_id,conversation_id,membership_id,last_read_received_at) select c.workspace_id,c.id,?,coalesce((select max(m.received_at) from conversation_message m where m.workspace_id=c.workspace_id and m.conversation_id=c.id and m.direction='INBOUND'),'-infinity'::timestamptz) from conversation c where c.workspace_id=? and c.id=? on conflict(conversation_id,membership_id) do update set last_read_received_at=greatest(conversation_read_state.last_read_received_at,excluded.last_read_received_at),updated_at=current_timestamp",a.membershipId(),wid,id);}
 @Transactional public void link(String token,UUID wid,UUID conversation,UUID lead,String reason) {
    link(token,wid,conversation,lead,reason,null,false);
 }
 @Transactional public void link(String token,UUID wid,UUID conversation,UUID lead,String reason,UUID expectedLead,boolean expectUnlinked) {
    var a=iam.require(token,wid,"MANAGE_SALES");
    if("REPORTING_VIEWER".equals(a.role())||!accessPolicy.canAccessLead(a,lead))throw hidden();
    var links=db.queryForList("""
        select c.lead_id,c.channel,c.contact_id,l.contact_id as target_contact,l.status::text as target_status,
            c.external_participant_id,c.connection_id
        from conversation c join lead l on l.workspace_id=c.workspace_id and l.id=?
        where c.workspace_id=? and c.id=? and (%s) for update of c
        """.formatted(visibility(a,"c")),lead,wid,conversation);
    if(links.isEmpty())throw hidden();
    var current=links.getFirst();
    boolean directThread=Set.of("FACEBOOK_MESSENGER","INSTAGRAM").contains(current.get("channel"));
    boolean changeContact=!current.get("target_contact").equals(current.get("contact_id"));
    if (changeContact && !directThread)
        throw bad("A conversation can only be linked to an opportunity for the same contact");
    if (directThread && Set.of("WON","LOST").contains(current.get("target_status")))
        throw bad("Select an open opportunity.");
    if (changeContact && (!"WORKSPACE_ADMIN".equals(a.role()) || !a.permissions().contains("VIEW_SALES_DATA")
          || (expectedLead==null && !expectUnlinked))) throw hidden();
    UUID old=(UUID)current.get("lead_id");
    if(Objects.equals(old,lead))return;
    if((expectedLead!=null&&!expectedLead.equals(old))||(expectUnlinked&&old!=null))
        throw new ApiException(HttpStatus.CONFLICT,"STALE_LINK","The linked opportunity changed. Refresh before linking.");
    if(Boolean.TRUE.equals(db.queryForObject("""
        select exists(select 1 from inbound_review_item where workspace_id=? and conversation_id=? and state='PENDING')
        """,Boolean.class,wid,conversation)))
        throw new ApiException(HttpStatus.CONFLICT,"REVIEW_PENDING","Resolve this conversation in the review queue first.");
    if (changeContact) {
        int changed=db.update("""
            update contact_channel_identity set contact_id=?,confirmation_source='MANAGER_CONFIRMED',
                confirmed_by=?,confirmed_at=current_timestamp
            where workspace_id=? and connection_id=? and external_participant_id=? and contact_id=?
            """,current.get("target_contact"),a.user().id(),wid,current.get("connection_id"),
            current.get("external_participant_id"),current.get("contact_id"));
        if (changed!=1) throw hidden();
        iam.audit(wid,a.user().id(),"INSTAGRAM".equals(current.get("channel"))?"INSTAGRAM_IDENTITY_LINKED":"MESSENGER_IDENTITY_LINKED","conversation",conversation,
            map("previousContactId",current.get("contact_id"),"contactId",current.get("target_contact")),reason);
    }
    db.update("""
        update conversation set lead_id=?,contact_id=?,link_state='LINKED',link_reason=null,updated_at=current_timestamp
        where workspace_id=? and id=?
        """,lead,current.get("target_contact"),wid,conversation);
    db.update("update conversation_message set lead_id=? where workspace_id=? and conversation_id=? and (?=false or lead_id is null)",
        lead,wid,conversation,directThread);
    db.update("""
        insert into lead_activity(workspace_id,lead_id,event_type,actor_user_id,actor_label,details)
        values(?,?,'CONVERSATION_LINKED',?,?,jsonb_strip_nulls(jsonb_build_object(
            'conversationId',?::uuid,'previousLeadId',?::uuid,'reason',?::text,'channel',?::text)))
        """,wid,lead,a.user().id(),a.user().name(),conversation,old,reason,current.get("channel"));
    iam.audit(wid,a.user().id(),"CONVERSATION_LINKED","conversation",conversation,map("previousLeadId",old,"leadId",lead),reason);
 }
 public List<Map<String,Object>> health(String token,UUID wid){iam.require(token,wid,"MANAGE_SALES");return db.query("select c.id,c.provider,c.display_name,c.external_asset_id,c.environment::text,c.verification_state,c.enabled,c.last_receipt_at,c.last_success_at,c.latest_error,count(*) filter(where i.state='RETRY_SCHEDULED'),count(*) filter(where i.state='QUARANTINED'),c.waba_id,c.business_display_number,c.api_version,c.required_permissions,c.webhook_subscribed,c.test_ready,c.production_ready,c.verified_at,c.last_inbound_at from integration_connection c left join webhook_item i on i.connection_id=c.id where c.workspace_id=? group by c.id order by c.environment,c.display_name",(r,n)->map("id",r.getObject(1),"channel",r.getString(2),"name",r.getString(3),"assetId",r.getString(4),"environment",r.getString(5),"verificationState",r.getString(6),"enabled",r.getBoolean(7),"lastReceiptAt",r.getObject(8),"lastSuccessAt",r.getObject(9),"latestError",r.getString(10),"retryCount",r.getLong(11),"quarantineCount",r.getLong(12),"wabaId",r.getString(13),"businessDisplayNumber",r.getString(14),"apiVersion",r.getString(15),"permissions",Arrays.asList((String[])r.getArray(16).getArray()),"webhookSubscribed",r.getBoolean(17),"testReady",r.getBoolean(18),"productionReady",r.getBoolean(19),"verifiedAt",r.getObject(20),"lastInboundAt",r.getObject(21)),wid);}
 public List<Map<String,Object>> failures(String token,UUID wid){iam.require(token,wid,"MANAGE_SALES");return db.query("select id,external_asset_id,state::text,attempt_count,next_attempt_at,failure_reason,created_at,connection_id,provider,provider<>'INSTAGRAM' or item_payload->>'event' is not null from webhook_item where workspace_id=? and state in('RETRY_SCHEDULED','QUARANTINED') order by created_at desc",(r,n)->map("id",r.getObject(1),"assetId",r.getString(2),"state",r.getString(3),"attemptCount",r.getInt(4),"nextAttemptAt",r.getObject(5),"failureReason",r.getString(6),"createdAt",r.getObject(7),"connectionId",r.getObject(8),"provider",r.getString(9),"replayable",r.getBoolean(10)),wid);}
 @Transactional public void replay(String token,UUID wid,UUID id,String reason){var a=iam.require(token,wid,"MANAGE_SALES");int n=db.update("update webhook_item i set state='PENDING',attempt_count=case when i.provider in ('FACEBOOK_MESSENGER','INSTAGRAM') then 0 else attempt_count end,next_attempt_at=current_timestamp,failure_reason=null where i.id=? and i.workspace_id=? and i.provider<>'FACEBOOK_LEAD_ADS' and (i.provider<>'INSTAGRAM' or (i.item_payload->>'event' is not null and ?)) and not i.billing_expired and i.billing_blocked_at is null and i.state='QUARANTINED' and exists(select 1 from integration_connection c where c.id=i.connection_id and c.workspace_id=i.workspace_id and c.enabled and (i.provider<>'INSTAGRAM' or (c.provider=i.provider and c.external_asset_id=i.external_asset_id and c.webhook_subscribed and c.verified_at is not null)))",id,wid,"WORKSPACE_ADMIN".equals(a.role()));if(n==0)throw hidden();db.update("insert into webhook_replay_audit(webhook_item_id,workspace_id,actor_user_id,reason,outcome) values(?,?,?,?, 'SCHEDULED')",id,wid,a.user().id(),reason);iam.audit(wid,a.user().id(),"WEBHOOK_REPLAY_REQUESTED","webhook_item",id,Map.of("outcome","SCHEDULED"),reason);}
 @Transactional public Map<String,Object> createFixtureConnection(String token,UUID wid,String appEnvironment,String asset,String name){var a=iam.require(token,wid,"MANAGE_SALES");UUID id=UUID.randomUUID();db.update("insert into integration_connection(id,workspace_id,provider,app_environment,environment,external_asset_id,display_name,secret_ciphertext) values(?,?,'FIXTURE',?,'FIXTURE',?,?,?)",id,wid,appEnvironment,asset,name,"configured-by-server");iam.audit(wid,a.user().id(),"INTEGRATION_CONNECTED","integration_connection",id,Map.of("provider","FIXTURE","assetId",asset),null);return Map.of("id",id,"assetId",asset);}
 public int processDueMedia(){return media.processDue();}
 public ResponseEntity<byte[]> attachment(String token,UUID wid,UUID id){return media.attachment(token,wid,id);}
 public ResponseEntity<byte[]> avatar(String token,UUID wid,UUID id){return media.avatar(token,wid,id);}
 public List<Map<String,Object>> reviews(String token,UUID wid){return whatsApp.reviews(token,wid);}
 public Map<String,Object> resolveReview(String token,UUID wid,UUID id,String action,UUID leadId,UUID contactId,UUID serviceId,String title,String reason,long version){return whatsApp.resolve(token,wid,id,action,leadId,contactId,serviceId,title,reason,version);}
 public Map<String,Object> connectWhatsApp(String token,UUID wid,String waba,String phone,String environment,String accessToken,boolean productionApproved){return whatsApp.connect(token,wid,waba,phone,environment,accessToken,productionApproved);}
 public Map<String,Object> reconnectWhatsApp(String token,UUID wid,UUID id,String accessToken,boolean productionApproved){return whatsApp.reconnect(token,wid,id,accessToken,productionApproved);}
 public Map<String,Object> replyEligibility(String token,UUID wid,UUID conversation,boolean refreshTemplates){return outbound.eligibility(token,wid,conversation,refreshTemplates);}
 public Map<String,Object> queueReply(String token,UUID wid,UUID conversation,WhatsAppOutboundService.Reply reply){return outbound.queue(token,wid,conversation,reply);}
 public Map<String,Object> recordMessagingPreference(String token,UUID wid,UUID conversation,String preference,String scope,String reason,String source,Instant evidenceAt){
    return outbound.recordPreference(token,wid,conversation,preference,scope,reason,source,evidenceAt);
 }
 public Map<String,Object> recordMessagingPreference(String token,UUID wid,UUID conversation,String preference,String scope,String reason){return outbound.recordPreference(token,wid,conversation,preference,scope,reason);}
 public int processDueOutbound(){return outbound.processDue();}
 boolean processOneOutbound(UUID id){return outbound.processOne(id);}

 private String visibility(IamService.Access a,String c){return accessPolicy.conversationPredicate(a,c);}
 private void requireConversation(IamService.Access a,UUID id){if(db.queryForObject("select count(*) from conversation c where c.workspace_id=? and c.id=? and "+visibility(a,"c"),Integer.class,a.workspaceId(),id)==0)throw hidden();}
 private boolean validSignature(byte[] raw,String supplied){if(supplied==null||!supplied.startsWith("sha256="))return false;try{Mac mac=Mac.getInstance("HmacSHA256");mac.init(new SecretKeySpec(fixtureSecret.getBytes(StandardCharsets.UTF_8),"HmacSHA256"));return MessageDigest.isEqual(hex(mac.doFinal(raw)).getBytes(StandardCharsets.US_ASCII),supplied.substring(7).getBytes(StandardCharsets.US_ASCII));}catch(Exception e){throw new IllegalStateException(e);}}
 private OffsetDateTime occurredValue(Object v){Instant i=instant(v);return i==null?null:OffsetDateTime.ofInstant(i,ZoneOffset.UTC);}private String redact(Exception e){return e instanceof DataIntegrityViolationException?"Database constraint prevented processing":"Transient processing failure";}
 private String string(Object o){try{return json.writeValueAsString(o);}catch(Exception e){throw new IllegalStateException(e);}}private Map<String,Object> jsonMap(String value){if(value==null)return Map.of();try{return json.readValue(value,new TypeReference<>(){});}catch(Exception e){return Map.of();}} private byte[] bytes(Object o){return string(o).getBytes(StandardCharsets.UTF_8);}private String utf8(byte[] v){return new String(v,StandardCharsets.UTF_8);}private String sha256(byte[] b){try{return hex(MessageDigest.getInstance("SHA-256").digest(b));}catch(Exception e){throw new IllegalStateException(e);}}private String hex(byte[] b){return HexFormat.of().formatHex(b);}private Instant instant(Object v){try{return v==null?null:Instant.parse(v.toString());}catch(Exception e){return null;}}private String text(Object v){return v==null||v.toString().isBlank()?null:v.toString().trim();}@SuppressWarnings("unchecked")private Map<String,Object> cast(Map<?,?> m){return (Map<String,Object>)m;}private Map<String,Object> map(Object...v){var m=new LinkedHashMap<String,Object>();for(int i=0;i<v.length;i+=2)if(v[i+1]!=null)m.put((String)v[i],v[i+1]);return m;}private ApiException hidden(){return new ApiException(HttpStatus.NOT_FOUND,"NOT_FOUND","Resource not found");}private ApiException bad(String m){return new ApiException(HttpStatus.BAD_REQUEST,"VALIDATION_FAILED",m);}
}
