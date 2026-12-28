package com.leadsrelay.iam;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.charset.StandardCharsets;
import java.time.*;
import java.time.temporal.ChronoUnit;
import java.util.*;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.*;

@Testcontainers
@SpringBootTest(properties={
    "app.bootstrap-secret=test-bootstrap", "app.meta-app-id=123", "app.meta-app-secret=test-meta-secret",
    "app.credential-encryption-key=test-credential-key", "app.meta-app-environment=primary",
    "app.webhook-worker-enabled=false", "app.outbound-dispatch-enabled=true"
})
class MessengerOutboundIntegrationTests {
    @Container static final PostgreSQLContainer<?> DB=new PostgreSQLContainer<>("postgres:17.7-alpine");
    @DynamicPropertySource static void props(DynamicPropertyRegistry r) {
        r.add("spring.datasource.url",DB::getJdbcUrl);
        r.add("spring.datasource.username",DB::getUsername);
        r.add("spring.datasource.password",DB::getPassword);
    }

    @Autowired IamService iam;
    @Autowired IntegrationService inbox;
    @Autowired MessengerOutboundService messenger;
    @Autowired FacebookWebhookService webhook;
    @Autowired InstagramWebhookService instagramWebhook;
    @Autowired CredentialCipher cipher;
    @Autowired LeadService leads;
    @Autowired ObjectMapper json;
    @Autowired JdbcTemplate db;
    @MockitoBean MessengerSendClient client;
    @MockitoBean Clock clock;

    private static final String PSID="450001234567899";
    private static final String PASSWORD="fixture messenger passphrase";
    private final Instant now=Instant.now().truncatedTo(ChronoUnit.SECONDS);
    private final Instant customerAt=now.minusSeconds(3600);
    private record Page(UUID wid,UUID connection,String page,String session) {}
    private Page page;
    private UUID conversation;

    @BeforeEach void setup() throws Exception {
        when(clock.instant()).thenReturn(now);
        when(clock.getZone()).thenReturn(ZoneOffset.UTC);
        page=page();
        conversation=customer(page,"mid.inbound","Hello",customerAt);
        when(client.send(anyString(),anyString(),anyString(),any(),anyString(),anyString(),nullable(String.class)))
            .thenReturn(new MetaGraphClient.SendResult("mid.answer"));
    }

    @Test void at04AndMeta03SamePsidAndMessageIdOnTwoPagesReplyThroughTheirOwnWorkspace() throws Exception {
        Page other=page();
        UUID otherThread=customer(other,"mid.inbound","Other enquiry",customerAt);
        assertThat(otherThread).isNotEqualTo(conversation);
        assertThat(inbox.replyEligibility(page.session,page.wid,conversation,false))
            .containsEntry("freeFormAllowed",true).containsEntry("templateAllowed",false);
        assertThatThrownBy(()->queue(page,otherThread,"not-yours")).isInstanceOf(ApiException.class);
        var first=queue(page,conversation,"first");
        var second=queue(other,otherThread,"first");
        assertThat(queue(page,conversation,"first")).containsEntry("id",first.get("id"));
        assertThatThrownBy(()->inbox.queueReply(page.session,page.wid,conversation,
            new WhatsAppOutboundService.Reply("first","FREE_FORM","Changed",null,null,Map.of())))
            .isInstanceOf(ApiException.class).hasMessageContaining("already used");
        assertThat(inbox.processOneOutbound((UUID)first.get("id"))).isTrue();
        assertThat(inbox.processOneOutbound((UUID)first.get("id"))).isFalse();
        assertThat(inbox.processOneOutbound((UUID)second.get("id"))).isTrue();
        for(Page p:List.of(page,other)) {
            verify(client).send(eq(p.page),eq("fixture-"+p.page),eq(PSID),any(),eq("Hello 👋"),eq("TEXT"),isNull());
            assertThat(db.queryForMap("""
                select s.state::text as state,m.delivery_state,s.provider_message_id,s.sending_asset_id
                from outbound_send s join conversation_message m on m.outbound_send_id=s.id where s.workspace_id=?
                """,p.wid)).containsEntry("state","ACCEPTED").containsEntry("delivery_state","ACCEPTED")
                    .containsEntry("provider_message_id","mid.answer").containsEntry("sending_asset_id",p.page);
        }
        event(page,PSID,now.plusSeconds(3),"read",Map.of("watermark",now.plusSeconds(2).toEpochMilli()));
        assertThat(state(first)).isEqualTo("READ");
        assertThat(state(second)).isEqualTo("ACCEPTED");
        verifyNoMoreInteractions(client);
    }

    @Test void at04WindowExpiresBeforeDispatchAndOnlyCustomerInteractionRestoresIt() throws Exception {
        var first=queue(page,conversation,"expiring");
        when(clock.instant()).thenReturn(customerAt.plus(Duration.ofHours(24)));
        assertThat(inbox.processOneOutbound((UUID)first.get("id"))).isFalse();
        assertThat(state(first)).isEqualTo("BLOCKED");
        event(page,PSID,now,"message",Map.of("mid","mid.external","text","Sent from Page","is_echo",true));
        event(page,PSID,now,"optin",Map.of("ref","unrelated"));
        event(page,PSID,now,"delivery",Map.of("watermark",now.toEpochMilli()));
        event(page,PSID,now,"read",Map.of("watermark",now.toEpochMilli()));
        assertThat(inbox.replyEligibility(page.session,page.wid,conversation,false))
            .containsEntry("windowOpen",false).containsEntry("latestCustomerMessageAt",customerAt);
        assertThatThrownBy(()->queue(page,conversation,"outside")).hasMessageContaining("expired");
        assertThatThrownBy(()->inbox.queueReply(page.session,page.wid,conversation,
            new WhatsAppOutboundService.Reply("template","TEMPLATE",null,"template","en",Map.of())))
            .hasMessageContaining("text or an attachment");
        assertThat(customer(page,"mid.reopen","I have another question",now)).isEqualTo(conversation);
        assertThat(inbox.replyEligibility(page.session,page.wid,conversation,false)).containsEntry("freeFormAllowed",true);
        verifyNoInteractions(client);
    }

    @Test void restrictionIsRecheckedForCustomerOptOutAndRevokedCredentials() throws Exception {
        var queued=queue(page,conversation,"withdrawn");
        customer(page,"mid.stop","STOP!",now.minusSeconds(5));
        assertThat(inbox.processOneOutbound((UUID)queued.get("id"))).isFalse();
        assertThat(state(queued)).isEqualTo("BLOCKED");
        customer(page,"mid.follow","Hello",now.minusSeconds(2));
        assertThatThrownBy(()->queue(page,conversation,"after-stop")).hasMessageContaining("opted out");
        inbox.recordMessagingPreference(page.session,page.wid,conversation,"OPT_IN","MESSENGER_ALL","Permission confirmed");
        var second=queue(page,conversation,"credential");
        db.update("update integration_connection set token_expires_at=current_timestamp-interval '1 day' where id=?",page.connection);
        assertThat(inbox.processOneOutbound((UUID)second.get("id"))).isFalse();
        assertThatThrownBy(()->queue(page,conversation,"expired-token")).hasMessageContaining("authorisation");
        verifyNoInteractions(client);
    }

    @Test void handoverRevokesEarlierOwnerAndPreservesAuthorAndRestrictions() {
        var a=rep();
        var b=rep();
        UUID lead=db.queryForObject("select lead_id from conversation where id=?",UUID.class,conversation);
        leads.assignOwner(page.session,page.wid,lead,a.membership,0);
        var old=inbox.queueReply(a.token,page.wid,conversation,
            new WhatsAppOutboundService.Reply("before-transfer","FREE_FORM","Thank you",null,null,Map.of()));
        long version=((Number)leads.detail(page.session,page.wid,lead).get("version")).longValue();
        leads.transfer(page.session,page.wid,lead,b.membership,"Share the history",false,version,List.of());
        assertThat(inbox.processOneOutbound((UUID)old.get("id"))).isFalse();
        assertThat(state(old)).isEqualTo("BLOCKED");
        assertThatThrownBy(()->inbox.thread(a.token,page.wid,conversation,0,20)).isInstanceOf(ApiException.class);
        assertThat(inbox.thread(b.token,page.wid,conversation,0,20).get("messages").toString())
            .contains("Hello","Thank you","BLOCKED");
        assertThat(inbox.replyEligibility(b.token,page.wid,conversation,false)).containsEntry("freeFormAllowed",true);
        verifyNoInteractions(client);
    }

    @Test void mediaValidationPrivateStorageAndSecondPolicyCheckAfterUpload() throws Exception {
        var fake=new MockMultipartFile("file","fake.jpg","image/jpeg","html".getBytes(StandardCharsets.UTF_8));
        assertThatThrownBy(()->messenger.queueAttachment(page.session,page.wid,conversation,"fake",fake))
            .isInstanceOf(ApiException.class);
        var png=new MockMultipartFile("file","image.png","image/png",Base64.getDecoder().decode(
            "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mNk+A8AAQUBAScY42YAAAAASUVORK5CYII="));
        when(client.upload(eq(page.page),eq("fixture-"+page.page),any())).thenReturn("fixture-upload");
        var queued=messenger.queueAttachment(page.session,page.wid,conversation,"file",png);
        assertThat(messenger.queueAttachment(page.session,page.wid,conversation,"file",png)).containsEntry("id",queued.get("id"));
        assertThat(inbox.processOneOutbound((UUID)queued.get("id"))).isTrue();
        verify(client).send(eq(page.page),eq("fixture-"+page.page),eq(PSID),any(),eq("image.png"),eq("IMAGE"),eq("fixture-upload"));
        UUID attachment=db.queryForObject("select id from private_attachment where workspace_id=?",UUID.class,page.wid);
        var other=page();
        assertThatThrownBy(()->inbox.attachment(other.session,other.wid,attachment)).isInstanceOf(ApiException.class);
        assertThat(inbox.attachment(page.session,page.wid,attachment).getBody()).isEqualTo(png.getBytes());
        var late=messenger.queueAttachment(page.session,page.wid,conversation,"late",png);
        when(client.upload(anyString(),anyString(),any())).thenAnswer(i->{
            when(clock.instant()).thenReturn(customerAt.plus(Duration.ofHours(24)));
            return "late-upload";
        });
        assertThat(inbox.processOneOutbound((UUID)late.get("id"))).isFalse();
        assertThat(state(late)).isEqualTo("BLOCKED");
        verify(client,never()).send(anyString(),anyString(),anyString(),any(),anyString(),anyString(),eq("late-upload"));
    }

    @Test void uncertainSendIsNeverRetriedAndEchoReconcilesEarlyDeliveryAndRead() throws Exception {
        when(client.send(anyString(),anyString(),anyString(),any(),anyString(),anyString(),isNull()))
            .thenThrow(new MessengerSendClient.Failure(MetaGraphClient.SendOutcome.UNCERTAIN,"UNCONFIRMED","Check the Page.",0,null));
        var request=queue(page,conversation,"timeout");
        UUID send=(UUID)request.get("id");
        assertThat(inbox.processOneOutbound(send)).isFalse();
        assertThat(inbox.processOneOutbound(send)).isFalse();
        assertThat(state(request)).isEqualTo("UNCERTAIN");
        event(page,PSID,now.plusSeconds(10),"delivery",Map.of("mids",List.of("mid.answer")));
        event(page,PSID,now.plusSeconds(15),"read",Map.of("watermark",now.plusSeconds(11).toEpochMilli()));
        assertThat(state(request)).isEqualTo("UNCERTAIN");
        var echo=Map.of("is_echo",true,"mid","mid.answer","app_id","123","metadata",request.get("correlationId"));
        event(page,PSID,now.plusSeconds(2),"message",echo);
        event(page,PSID,now.plusSeconds(2),"message",echo);
        event(page,PSID,now.plusSeconds(6),"delivery",Map.of("mids",List.of("mid.answer")));
        assertThat(state(request)).isEqualTo("READ");
        assertThat(db.queryForObject("select count(*) from conversation_message where conversation_id=?",Integer.class,conversation))
            .isEqualTo(2);
        assertThat(db.queryForObject("select review_required from outbound_send where id=?",Boolean.class,send)).isFalse();
        verify(client,times(1)).send(anyString(),anyString(),anyString(),any(),anyString(),anyString(),isNull());
    }

    @Test void uncorrelatedEchoBeforeHttpResponseIsCollapsedOnlyByPageThreadAndMid() {
        var request=queue(page,conversation,"fast-echo");
        when(client.send(anyString(),anyString(),anyString(),any(),anyString(),anyString(),isNull())).thenAnswer(i->{
            event(page,PSID,now,"message",Map.of("mid","mid.fast","is_echo",true,"text","Hello 👋"));
            return new MetaGraphClient.SendResult("mid.fast");
        });
        assertThat(inbox.processOneOutbound((UUID)request.get("id"))).isTrue();
        assertThat(state(request)).isEqualTo("SENT");
        assertThat(db.queryForObject("select count(*) from conversation_message where conversation_id=? and direction='OUTBOUND'",
            Integer.class,conversation)).isOne();
    }

    @Test void externalPageEchoAndReceiptsNeverCreateLeadsAndCannotUpdateOtherCustomers() throws Exception {
        var sent=queue(page,conversation,"scoped");
        assertThat(inbox.processOneOutbound((UUID)sent.get("id"))).isTrue();
        event(page,"300",now.plusSeconds(4),"delivery",Map.of("mids",List.of("mid.answer")));
        event(page,"300",now.plusSeconds(7),"read",Map.of("watermark",now.plusSeconds(5).toEpochMilli()));
        event(page,"300",now.plusSeconds(2),"message",Map.of("is_echo",true,"mid","mid.page","text","Business Suite"));
        assertThat(state(sent)).isEqualTo("ACCEPTED");
        assertThat(db.queryForObject("select count(*) from lead where workspace_id=?",Integer.class,page.wid)).isOne();
        assertThat(db.queryForMap("""
            select m.body,m.external_reply,m.delivery_state,c.latest_customer_at from conversation_message m
            join conversation c on c.id=m.conversation_id where m.connection_id=? and m.provider_message_id='mid.page'
            """,page.connection)).containsEntry("body","Business Suite").containsEntry("external_reply",true)
                .containsEntry("delivery_state","READ").containsEntry("latest_customer_at",null);
        event(page,PSID,now.plusSeconds(5),"delivery",Map.of("mids",List.of("mid.answer")));
        assertThat(state(sent)).isEqualTo("DELIVERED");
        event(page,PSID,now.plusSeconds(8),"read",Map.of("watermark",now.plusSeconds(6).toEpochMilli()));
        event(page,PSID,now.plusSeconds(1),"message",Map.of("mid","mid.answer","is_echo",true));
        assertThat(state(sent)).isEqualTo("READ");
    }

    @Test void rateLimitedReplyHonoursRetryAfterAndRechecksPolicyOnRetry() {
        var queued=queue(page,conversation,"throttled");
        when(client.send(anyString(),anyString(),anyString(),any(),anyString(),anyString(),isNull()))
            .thenThrow(new MessengerSendClient.Failure(MetaGraphClient.SendOutcome.CONFIRMED_RETRYABLE,
                "613","Messenger rate limit.",90,"RATE_LIMIT"));
        UUID id=(UUID)queued.get("id");
        assertThat(inbox.processOneOutbound(id)).isFalse();
        assertThat(state(queued)).isEqualTo("RETRY_SCHEDULED");
        assertThat(db.queryForObject("select next_attempt_at>=current_timestamp+interval '80 seconds' from outbound_send where id=?",
            Boolean.class,id)).isTrue();
        db.update("update outbound_send set next_attempt_at=current_timestamp where id=?",id);
        inbox.recordMessagingPreference(page.session,page.wid,conversation,"OPT_OUT","MESSENGER_ALL","Requested by customer");
        assertThat(inbox.processOneOutbound(id)).isFalse();
        assertThat(state(queued)).isEqualTo("BLOCKED");
        verify(client,times(1)).send(anyString(),anyString(),anyString(),any(),anyString(),anyString(),isNull());
    }

    @Test void instagramIsolatesSameCustomerAndMidAcrossAccountsAndScopesQuotedReplies() throws Exception {
        Page ig=instagram(page), other=instagram(page()), sibling=instagram(page);
        UUID thread=dm(ig), otherThread=dm(other), siblingThread=dm(sibling);
        assertThat(thread).isNotIn(conversation,otherThread,siblingThread);
        assertThatThrownBy(()->queue(page,otherThread,"forbidden")).isInstanceOf(ApiException.class);
        assertThatThrownBy(()->quoted(ig,thread,source(siblingThread),"wrong")).isInstanceOf(ApiException.class);
        assertThatThrownBy(()->quoted(ig,thread,source(conversation),"wrong")).isInstanceOf(ApiException.class);
        assertThatThrownBy(()->quoted(ig,thread,source(otherThread),"wrong")).isInstanceOf(ApiException.class);
        var request=quoted(ig,thread,source(thread),"quote");
        assertThat(quoted(ig,thread,source(thread),"quote")).containsEntry("id",request.get("id"));
        assertThatThrownBy(()->queue(ig,thread,"quote")).hasMessageContaining("already used");
        UUID send=(UUID)request.get("id");
        assertThat(inbox.processOneOutbound(send)).isTrue();
        assertThat(inbox.processOneOutbound(send)).isFalse();
        verify(client).verifyInstagramLink("1"+ig.page,"fixture-"+ig.page,ig.page);
        verify(client).sendInstagram("1"+ig.page,"fixture-"+ig.page,PSID,"Hello 👋",null,"mid.inbound");
        assertThat(state(request)).isEqualTo("ACCEPTED");
        assertThat(db.queryForMap("""
            select s.sending_asset_id,s.linked_page_id,m.reply_to_provider_message_id
            from outbound_send s join conversation_message m on m.outbound_send_id=s.id where s.id=?
            """,send)).containsEntry("sending_asset_id",ig.page).containsEntry("linked_page_id","1"+ig.page)
                .containsEntry("reply_to_provider_message_id","mid.inbound");
        igEvent(ig,"300",now,"read",Map.of("mid","mid.answer"));
        igEvent(other,PSID,now,"read",Map.of("mid","mid.answer"));
        assertThat(state(request)).isEqualTo("ACCEPTED");
        igEvent(ig,PSID,now,"message",Map.of("is_echo",true,"mid","mid.answer","text","Hello 👋"));
        assertThat(state(request)).isEqualTo("SENT");
        igEvent(ig,PSID,now.plusSeconds(2),"read",Map.of("mid","mid.answer"));
        assertThat(state(request)).isEqualTo("READ");
        assertThat(db.queryForObject("select count(*) from conversation_message where conversation_id=?",Integer.class,thread)).isEqualTo(2);
        verifyNoMoreInteractions(client);
    }

    @Test void instagramCannotStartColdOrExtendTheWindowWithAnEchoOrRead() throws Exception {
        Page ig=instagram(page);
        igEvent(ig,PSID,customerAt.minusSeconds(5),"message",Map.of("mid","mid.native","is_echo",true,"text","Native"));
        UUID thread=db.queryForObject("select id from conversation where connection_id=?",UUID.class,ig.connection);
        assertThat(inbox.replyEligibility(ig.session,ig.wid,thread,false))
            .containsEntry("freeFormAllowed",false).containsEntry("windowOpen",false).containsEntry("templateAllowed",false);
        assertThatThrownBy(()->queue(ig,thread,"cold")).isInstanceOf(ApiException.class);
        assertThat(dm(ig)).isEqualTo(thread);
        assertThatThrownBy(()->inbox.queueReply(ig.session,ig.wid,thread,
            new WhatsAppOutboundService.Reply("template","TEMPLATE",null,"template","en",Map.of())))
            .isInstanceOf(ApiException.class);
        igEvent(ig,PSID,now,"message",Map.of("mid","mid.native2","is_echo",true,"text","Native"));
        igEvent(ig,PSID,now,"read",Map.of("mid","mid.native2"));
        var expiry=customerAt.plus(Duration.ofHours(24));
        when(clock.instant()).thenReturn(expiry.minusMillis(1));
        var pending=queue(ig,thread,"boundary");
        when(clock.instant()).thenReturn(expiry);
        assertThat(inbox.processOneOutbound((UUID)pending.get("id"))).isFalse();
        assertThat(state(pending)).isEqualTo("BLOCKED");
        assertThatThrownBy(()->queue(ig,thread,"expired")).hasMessageContaining("expired");
        igEvent(ig,PSID,now,"message",Map.of("mid","mid.new","text","Another question"));
        assertThat(inbox.replyEligibility(ig.session,ig.wid,thread,false)).containsEntry("freeFormAllowed",true);
        verifyNoInteractions(client);
    }

    @Test void instagramRequiresMediaGrantsAndRechecksIdentityAfterUpload() throws Exception {
        Page ig=instagram(page);
        UUID thread=dm(ig),target=source(thread);
        var file=new MockMultipartFile("file","photo.png","image/png",Base64.getDecoder().decode(
            "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mNk+A8AAQUBAScY42YAAAAASUVORK5CYII="));
        var bad=new MockMultipartFile("file","fake.png","image/png","html".getBytes(StandardCharsets.UTF_8));
        assertThatThrownBy(()->messenger.queueAttachment(ig.session,ig.wid,thread,"bad",bad)).isInstanceOf(ApiException.class);
        when(client.uploadInstagram(eq("1"+ig.page),eq("fixture-"+ig.page),any())).thenReturn("attachment");
        var queued=messenger.queueAttachment(ig.session,ig.wid,thread,"image",file,target);
        assertThat(inbox.processOneOutbound((UUID)queued.get("id"))).isTrue();
        verify(client).sendInstagram("1"+ig.page,"fixture-"+ig.page,PSID,"photo.png","attachment","mid.inbound");
        var waiting=messenger.queueAttachment(ig.session,ig.wid,thread,"second",file);
        when(client.uploadInstagram(anyString(),anyString(),any())).thenAnswer(i->{
            db.update("update integration_connection set required_permissions=? where id=?",
                InstagramAccountClient.REQUIRED.toArray(String[]::new),ig.connection);
            return "second";
        });
        assertThat(inbox.processOneOutbound((UUID)waiting.get("id"))).isFalse();
        assertThat(state(waiting)).isEqualTo("BLOCKED");
        assertThat(inbox.replyEligibility(ig.session,ig.wid,thread,false)).containsEntry("attachmentAllowed",false)
            .containsEntry("freeFormAllowed",true);
        assertThatThrownBy(()->messenger.queueAttachment(ig.session,ig.wid,thread,"revoked",file)).isInstanceOf(ApiException.class);
        verify(client,never()).sendInstagram(any(),any(),any(),any(),eq("second"),any());
    }

    @Test void instagramReadAndEchoCanPrecedeAcceptanceAndUnsendRemovesTheContent() throws Exception {
        Page ig=instagram(page);
        UUID thread=dm(ig);
        var sent=queue(ig,thread,"race");
        when(client.sendInstagram(any(),any(),any(),any(),any(),any())).thenAnswer(i->{
            igEvent(ig,PSID,now.plusSeconds(1),"read",Map.of("mid","mid.fast"));
            igEvent(ig,PSID,now,"message",Map.of("is_echo",true,"mid","mid.fast","text","Hello 👋"));
            return new MetaGraphClient.SendResult("mid.fast");
        });
        assertThat(inbox.processOneOutbound((UUID)sent.get("id"))).isTrue();
        assertThat(state(sent)).isEqualTo("READ");
        assertThat(db.queryForObject("select count(*) from conversation_message where conversation_id=?",Integer.class,thread)).isEqualTo(2);
        var quoted=quoted(ig,thread,source(thread),"deleted-target");
        igEvent(ig,PSID,now,"message",Map.of("mid","mid.inbound","is_deleted",true));
        assertThat(inbox.processOneOutbound((UUID)quoted.get("id"))).isFalse();
        assertThat(state(quoted)).isEqualTo("BLOCKED");
        igEvent(ig,PSID,now.plusSeconds(2),"message",Map.of("is_echo",true,"mid","mid.fast","is_deleted",true));
        assertThat(queue(ig,thread,"race").toString()).doesNotContain("Hello");
    }

    @Test void instagramUncertainSendIsNeverResentAndRateLimitRechecksWithdrawal() throws Exception {
        Page ig=instagram(page);
        UUID thread=dm(ig);
        when(client.sendInstagram(any(),any(),any(),any(),any(),any()))
            .thenThrow(new MessengerSendClient.Failure(MetaGraphClient.SendOutcome.UNCERTAIN,"UNCONFIRMED","Check history.",0,null))
            .thenThrow(new MessengerSendClient.Failure(MetaGraphClient.SendOutcome.CONFIRMED_RETRYABLE,"613","Rate limited.",90,"RATE_LIMIT"));
        var request=queue(ig,thread,"timeout");
        assertThat(inbox.processOneOutbound((UUID)request.get("id"))).isFalse();
        assertThat(inbox.processOneOutbound((UUID)request.get("id"))).isFalse();
        assertThat(queue(ig,thread,"timeout")).containsEntry("state","UNCERTAIN").containsEntry("reviewRequired",true);
        var retry=queue(ig,thread,"limited");
        UUID id=(UUID)retry.get("id");
        assertThat(inbox.processOneOutbound(id)).isFalse();
        assertThat(state(retry)).isEqualTo("RETRY_SCHEDULED");
        assertThat(db.queryForObject("select next_attempt_at>=current_timestamp+interval '80 seconds' from outbound_send where id=?",
            Boolean.class,id)).isTrue();
        igEvent(ig,PSID,now.minusSeconds(1),"message",Map.of("mid","mid.stop","text","STOP"));
        db.update("update outbound_send set next_attempt_at=current_timestamp where id=?",id);
        assertThat(inbox.processOneOutbound(id)).isFalse();
        assertThat(state(retry)).isEqualTo("BLOCKED");
        assertThatThrownBy(()->queue(ig,thread,"after-stop")).hasMessageContaining("opted out");
        inbox.recordMessagingPreference(ig.session,ig.wid,thread,"OPT_IN","INSTAGRAM_ALL","Permission confirmed");
        assertThat(inbox.replyEligibility(ig.session,ig.wid,thread,false)).containsEntry("freeFormAllowed",true);
        verify(client,times(2)).sendInstagram(any(),any(),any(),any(),any(),any());
    }

    @Test void instagramRemotePageRelinkIsDiagnosedBeforeAnyMessageIsPosted() throws Exception {
        Page ig=instagram(page);
        UUID thread=dm(ig);
        var queued=queue(ig,thread,"remote-change");
        doThrow(new MessengerSendClient.Failure(MetaGraphClient.SendOutcome.CONFIRMED_FAILURE,"ACCOUNT_LINK",
            "Reconnect Instagram.",0,"CONFIGURATION")).when(client).verifyInstagramLink(any(),any(),any());
        assertThat(inbox.processOneOutbound((UUID)queued.get("id"))).isFalse();
        assertThat(state(queued)).isEqualTo("FAILED");
        assertThat(inbox.replyEligibility(ig.session,ig.wid,thread,false)).containsEntry("freeFormAllowed",false);
        verify(client,never()).sendInstagram(any(),any(),any(),any(),any(),any());
    }

    @Test void instagramQueuedReplyCannotFollowAPageChangeOrASuspendedMember() throws Exception {
        Page ig=instagram(page);
        UUID thread=dm(ig);
        var pending=queue(ig,thread,"page-change");
        db.update("update integration_connection set linked_page_id=? where id=?","2"+ig.page,ig.connection);
        assertThat(inbox.processOneOutbound((UUID)pending.get("id"))).isFalse();
        assertThat(state(pending)).isEqualTo("BLOCKED");
        var rep=rep();
        UUID lead=db.queryForObject("select lead_id from conversation where id=?",UUID.class,thread);
        leads.assignOwner(page.session,page.wid,lead,rep.membership,0);
        var author=inbox.queueReply(rep.token,ig.wid,thread,
            new WhatsAppOutboundService.Reply("membership","FREE_FORM","Hello",null,null,Map.of()));
        iam.membershipState(page.session,ig.wid,rep.membership,true,"Access revoked before dispatch");
        assertThat(inbox.processOneOutbound((UUID)author.get("id"))).isFalse();
        assertThat(state(author)).isEqualTo("BLOCKED");
        assertThatThrownBy(()->inbox.replyEligibility(rep.token,ig.wid,thread,false)).isInstanceOf(ApiException.class);
        db.update("update integration_connection set token_expires_at=current_timestamp-interval '1 day' where id=?",ig.connection);
        assertThatThrownBy(()->queue(ig,thread,"credential")).hasMessageContaining("Reconnect");
        verifyNoInteractions(client);
    }

    private Page instagram(Page workspace) {
        UUID connection=UUID.randomUUID();
        String asset=Long.toUnsignedString(connection.getLeastSignificantBits());
        var grants=new HashSet<>(InstagramAccountClient.REQUIRED);
        grants.addAll(InstagramAccountClient.MEDIA_PERMISSIONS);
        db.update("""
            insert into integration_connection(id,workspace_id,provider,app_environment,environment,external_asset_id,
                display_name,verification_state,webhook_subscribed,test_ready,verified_at,enabled,secret_ciphertext,
                meta_app_id,required_permissions,linked_page_id)
            values(?,?,'INSTAGRAM','primary','SANDBOX',?,'Test Instagram','VERIFIED',true,true,current_timestamp,true,?,
                '123',?,?)
            """,connection,workspace.wid,asset,cipher.encrypt("fixture-"+asset),grants.toArray(String[]::new),"1"+asset);
        when(client.sendInstagram(any(),any(),any(),any(),any(),any())).thenReturn(new MetaGraphClient.SendResult("mid.answer"));
        return new Page(workspace.wid,connection,asset,workspace.session);
    }

    private UUID dm(Page ig) throws Exception {
        igEvent(ig,PSID,customerAt,"message",Map.of("mid","mid.inbound","text","Hello"));
        return db.queryForObject("select id from conversation where connection_id=?",UUID.class,ig.connection);
    }

    private UUID source(UUID thread) {
        return db.queryForObject("select id from conversation_message where conversation_id=? and provider_message_id='mid.inbound'",
            UUID.class,thread);
    }

    private Map<String,Object> quoted(Page p,UUID thread,UUID message,String key) {
        return inbox.queueReply(p.session,p.wid,thread,
            new WhatsAppOutboundService.Reply(key,"FREE_FORM","Hello 👋",null,null,Map.of(),null,message));
    }

    private Page page() {
        String suffix=UUID.randomUUID().toString().substring(0,8),email=suffix+"@test.local";
        var created=iam.bootstrap("test-bootstrap","Messenger "+suffix,"messenger-"+suffix,email,"Admin",PASSWORD);
        UUID wid=(UUID)created.get("workspaceId");
        String session=iam.login(email,PASSWORD).value(),asset=Long.toUnsignedString(UUID.randomUUID().getLeastSignificantBits());
        db.update("update workspace_membership set delegated_permissions=array['VIEW_SALES_DATA','MANAGE_SALES'] where workspace_id=?",wid);
        UUID id=UUID.randomUUID();
        db.update("""
            insert into integration_connection(id,workspace_id,provider,app_environment,environment,external_asset_id,
                display_name,verification_state,webhook_subscribed,test_ready,verified_at,enabled,secret_ciphertext,
                meta_app_id,required_permissions,webhook_fields)
            values(?,?,'FACEBOOK_MESSENGER','primary','SANDBOX',?,'Demo Page','VERIFIED',true,true,current_timestamp,true,?,
                '123',?,?)
            """,id,wid,asset,cipher.encrypt("fixture-"+asset),MessengerPageClient.REQUIRED.toArray(String[]::new),
            MessengerPageClient.FIELDS.toArray(String[]::new));
        return new Page(wid,id,asset,session);
    }

    private record Member(String token,UUID membership) {}
    private Member rep() {
        String suffix=UUID.randomUUID().toString().substring(0,8),email="rep-"+suffix+"@test.local";
        iam.bootstrap("test-bootstrap","Other "+suffix,"other-"+suffix,email,"Rep",PASSWORD);
        String token=iam.login(email,PASSWORD).value();
        var invitation=iam.invite(page.session,page.wid,email,"SALES_REPRESENTATIVE",Set.of(),List.of());
        return new Member(token,(UUID)iam.accept(token,(String)invitation.get("token")).get("membershipId"));
    }

    private UUID customer(Page p,String mid,String text,Instant at) throws Exception {
        event(p,PSID,at,"message",Map.of("mid",mid,"text",text));
        return db.queryForObject("select id from conversation where connection_id=? and external_participant_id=?",UUID.class,p.connection,PSID);
    }

    private void event(Page p,String participant,Instant at,String type,Map<String,?> data) throws Exception {
        event(p,participant,at,type,data,false);
    }

    private void igEvent(Page p,String participant,Instant at,String type,Map<String,?> data) throws Exception {
        event(p,participant,at,type,data,true);
    }

    private void event(Page p,String participant,Instant at,String type,Map<String,?> data,boolean instagram) throws Exception {
        boolean echo=Boolean.TRUE.equals(data.get("is_echo"));
        var event=Map.of("sender",Map.of("id",echo?p.page:participant),"recipient",Map.of("id",echo?participant:p.page),
            "timestamp",at.toEpochMilli(),type,data);
        byte[] body=json.writeValueAsBytes(Map.of("object",instagram?"instagram":"page",
            "entry",List.of(Map.of("id",p.page,"messaging",List.of(event)))));
        var mac=Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec("test-meta-secret".getBytes(StandardCharsets.UTF_8),"HmacSHA256"));
        String signature="sha256="+HexFormat.of().formatHex(mac.doFinal(body));
        var receipt=instagram?instagramWebhook.receive(signature,body):webhook.receive(signature,body);
        if(receipt.accepted()==1) {
            UUID item=db.queryForObject("select id from webhook_item where receipt_id=?",UUID.class,receipt.receiptId());
            assertThat(inbox.processOne(item)).isTrue();
        } else assertThat(receipt.deduplicated()).isOne();
    }

    private Map<String,Object> queue(Page p,UUID thread,String requestId) {
        return inbox.queueReply(p.session,p.wid,thread,
            new WhatsAppOutboundService.Reply(requestId,"FREE_FORM","Hello 👋",null,null,Map.of()));
    }

    private String state(Map<String,Object> queued) {
        return db.queryForObject("select state::text from outbound_send where id=?",String.class,queued.get("id"));
    }
}
