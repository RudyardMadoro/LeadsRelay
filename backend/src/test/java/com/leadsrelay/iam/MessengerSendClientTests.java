package com.leadsrelay.iam;

import static org.assertj.core.api.Assertions.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.util.*;
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class MessengerSendClientTests {
    private final ObjectMapper json=new ObjectMapper();
    private final List<Request> requests=new CopyOnWriteArrayList<>();
    private HttpServer server;
    private MessengerSendClient client;
    private volatile int status=200;
    private volatile String response="{\"recipient_id\":\"200\",\"message_id\":\"mid.reply\"}";

    private record Request(String method,String path,String authorization,String contentType,String body) {}

    @BeforeEach void setup() throws Exception {
        server=HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);
        server.createContext("/",exchange->{
            try(exchange) {
                var headers=exchange.getRequestHeaders();
                requests.add(new Request(exchange.getRequestMethod(),exchange.getRequestURI().toString(),
                    headers.getFirst("Authorization"),headers.getFirst("Content-Type"),
                    new String(exchange.getRequestBody().readAllBytes(),StandardCharsets.UTF_8)));
                byte[] bytes=response.getBytes(StandardCharsets.UTF_8);
                exchange.getResponseHeaders().add("Retry-After","120");
                exchange.sendResponseHeaders(status,bytes.length);
                exchange.getResponseBody().write(bytes);
            }
        });
        server.start();
        client=new MessengerSendClient(json,Clock.systemUTC(),"http://127.0.0.1:"+server.getAddress().getPort(),"v27.0");
    }

    @AfterEach void stop() { server.stop(0); }

    @Test void instagramUsesTheLinkedPageAndScopedRecipientWithOptionalReplyReference() throws Exception {
        assertThat(client.sendInstagram("100","fixture-token","200","Hi 👋",null,"mid.source").providerMessageId())
            .isEqualTo("mid.reply");
        var request=requests.getFirst();
        assertThat(request.path).isEqualTo("/v27.0/100/messages");
        assertThat(request.authorization).isEqualTo("Bearer fixture-token");
        assertThat(json.readTree(request.body)).isEqualTo(json.readTree("""
            {"recipient":{"id":"200"},"message":{"text":"Hi 👋"},"reply_to":{"mid":"mid.source"}}
            """));
        response="{\"attachment_id\":\"201\"}";
        String id=client.uploadInstagram("100","fixture-token",new OutboundStore.Attachment(
            "FILE","test.pdf","application/pdf","%PDF-synthetic".getBytes(StandardCharsets.UTF_8)));
        var upload=requests.getLast();
        assertThat(upload.path).isEqualTo("/v27.0/100/message_attachments");
        assertThat(upload.authorization).isEqualTo("Bearer fixture-token");
        assertThat(upload.contentType).startsWith("multipart/form-data; boundary=");
        assertThat(upload.body).contains("name=\"platform\"\r\n\r\ninstagram","name=\"message\"","name=\"filedata\"",
            "Content-Type: application/pdf","%PDF-synthetic","\"type\":\"file\"");
        response="{\"recipient_id\":\"200\",\"message_id\":\"mid.file\"}";
        client.sendInstagram("100","fixture-token","200","test.pdf",id,null);
        assertThat(json.readTree(requests.getLast().body)).isEqualTo(json.readTree("""
            {"recipient":{"id":"200"},"message":{"attachment":{"type":"MEDIA_SHARE","payload":{"attachment_id":"201"}}}}
            """));
    }

    @Test void instagramRevalidatesExternalPageLinkAndLookupOutagesAreSafeToRetry() {
        response="{\"id\":\"100\",\"instagram_business_account\":{\"id\":\"300\"}}";
        client.verifyInstagramLink("100","fixture-token","300");
        var check=requests.getFirst();
        assertThat(check.method).isEqualTo("GET");
        assertThat(check.path).isEqualTo("/v27.0/100?fields=id,instagram_business_account");
        assertThat(check.authorization).isEqualTo("Bearer fixture-token");
        var relink=catchThrowableOfType(MessengerSendClient.Failure.class,
            ()->client.verifyInstagramLink("100","fixture-token","400"));
        assertThat(relink.category).isEqualTo("CONFIGURATION");
        assertThat(relink.outcome).isEqualTo(MetaGraphClient.SendOutcome.CONFIRMED_FAILURE);
        status=503;
        var unavailable=catchThrowableOfType(MessengerSendClient.Failure.class,
            ()->client.verifyInstagramLink("100","fixture-token","300"));
        assertThat(unavailable.outcome).isEqualTo(MetaGraphClient.SendOutcome.CONFIRMED_RETRYABLE);
        assertThat(requests).extracting(Request::method).containsOnly("GET");
    }

    @Test void instagramRejectsOversizedAndMalformedUtf8() {
        InstagramOutboundService.validateText("a".repeat(999));
        InstagramOutboundService.validateText("👋".repeat(250));
        for(String text:List.of("a".repeat(1000),"👋".repeat(251),"\uD800","  ","\0"))
            assertThatThrownBy(()->InstagramOutboundService.validateText(text)).isInstanceOf(ApiException.class);
    }

    @Test void instagramTimeoutAndMissingAcceptanceEvidenceAreUncertainWithoutResend() {
        for(int code:List.of(200,408,502)) {
            status=code;
            response="{\"error_detail\":\"sensitive\"}";
            var failure=catchThrowableOfType(MessengerSendClient.Failure.class,
                ()->client.sendInstagram("100","fixture-token","200","private text",null,null));
            assertThat(failure.outcome).isEqualTo(MetaGraphClient.SendOutcome.UNCERTAIN);
            assertThat(failure).hasMessageNotContaining("sensitive").hasMessageNotContaining("fixture-token")
                .hasMessageNotContaining("private text");
        }
        assertThat(requests).hasSize(3);
    }

    @Test void sendsOnlyStandardRepliesWithPageTokenAndCorrelation() throws Exception {
        UUID correlation=UUID.randomUUID();
        var result=client.send("100","fixture-page-token","200",correlation,"Hi 👋","TEXT",null);
        assertThat(result.providerMessageId()).isEqualTo("mid.reply");
        var request=requests.getFirst();
        assertThat(request.method).isEqualTo("POST");
        assertThat(request.path).isEqualTo("/v27.0/100/messages");
        assertThat(request.authorization).isEqualTo("Bearer fixture-page-token");
        assertThat(request.contentType).isEqualTo("application/json");
        assertThat(json.readTree(request.body)).isEqualTo(json.readTree("""
            {"messaging_type":"RESPONSE","recipient":{"id":"200"},
             "message":{"metadata":"%s","text":"Hi 👋"}}
            """.formatted(correlation)));
    }

    @Test void uploadsMediaBeforeReplyWithoutPublishingAPrivateAttachmentUrl() throws Exception {
        response="{\"attachment_id\":\"201\"}";
        String attachment=client.upload("100","fixture-page-token",new OutboundStore.Attachment(
            "FILE","report.pdf","application/pdf","%PDF-synthetic".getBytes(StandardCharsets.UTF_8)));
        var upload=requests.getFirst();
        assertThat(upload.path).isEqualTo("/v27.0/100/message_attachments");
        assertThat(upload.authorization).isEqualTo("Bearer fixture-page-token");
        assertThat(upload.contentType).startsWith("multipart/form-data; boundary=");
        assertThat(upload.body).contains("name=\"message\"","name=\"filedata\"","filename=\"report.pdf\"",
            "Content-Type: application/pdf","%PDF-synthetic","\"is_reusable\":true");
        response="{\"recipient_id\":\"200\",\"message_id\":\"mid.file\"}";
        client.send("100","fixture-page-token","200",UUID.randomUUID(),"report.pdf","FILE",attachment);
        var sent=json.readTree(requests.getLast().body);
        assertThat(sent.at("/message/attachment/type").asText()).isEqualTo("file");
        assertThat(sent.at("/message/attachment/payload/attachment_id").asText()).isEqualTo("201");
        assertThat(sent.path("message").has("text")).isFalse();
        assertThat(requests.getLast().body).doesNotContain("report.pdf","fixture-page-token","url");
    }

    @ParameterizedTest
    @CsvSource({
        "408, 408, UNCERTAIN",
        "503, 503, UNCERTAIN",
        "429, 613, CONFIRMED_RETRYABLE",
        "400, 190, CONFIRMED_FAILURE",
        "403, 10, CONFIRMED_FAILURE",
        "400, 551, CONFIRMED_FAILURE"
    })
    void classifiesFailureWithoutLeakingProviderBody(int status,int code,MetaGraphClient.SendOutcome expected) {
        this.status=status;
        response="{\"error\":{\"code\":"+code+",\"message\":\"sensitive provider body\"}}";
        var failure=catchThrowableOfType(MessengerSendClient.Failure.class,
            ()->client.send("100","fixture-page-token","200",UUID.randomUUID(),"private reply","TEXT",null));
        assertThat(failure).hasMessageNotContaining("sensitive").hasMessageNotContaining("private reply")
            .hasMessageNotContaining("fixture-page-token");
        assertThat(failure.outcome).isEqualTo(expected);
        if(status==429) assertThat(failure.retryAfter).isEqualTo(120);
        assertThat(requests).hasSize(1);
    }

    @Test void unconfirmedResponseDoesNotTriggerAnotherMessage() {
        response="{\"recipient_id\":\"999\",\"message_id\":\"wrong\"}";
        var failure=catchThrowableOfType(MessengerSendClient.Failure.class,
            ()->client.send("100","fixture-page-token","200",UUID.randomUUID(),"Hello","TEXT",null));
        assertThat(failure.outcome).isEqualTo(MetaGraphClient.SendOutcome.UNCERTAIN);
        assertThat(requests).hasSize(1);
    }
}
