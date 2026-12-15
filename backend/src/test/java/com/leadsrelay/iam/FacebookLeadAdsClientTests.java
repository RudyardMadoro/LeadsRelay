package com.leadsrelay.iam;

import static org.assertj.core.api.Assertions.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.junit.jupiter.api.*;

class FacebookLeadAdsClientTests {
    private final ObjectMapper json = new ObjectMapper();
    private HttpServer server;
    private FacebookLeadAdsClient client;
    private record Call(String path, String query, String method, String bearer, String body) {}
    private record Reply(int status, Object body,Map<String,String> headers) {
        Reply(int status,Object body) { this(status,body,Map.of("Retry-After","42")); }
    }

    @BeforeEach void setup() throws Exception {
        server=HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);
        client=new FacebookLeadAdsClient(json,"http://127.0.0.1:"+server.getAddress().getPort(),"v27.0","app-1","server-secret");
    }
    @AfterEach void close() { server.stop(0); }

    private void respond(java.util.function.Function<Call,Reply> response) {
        server.createContext("/v27.0/",exchange->{
            Reply reply=response.apply(new Call(exchange.getRequestURI().getPath().substring(7),
                    exchange.getRequestURI().getQuery(),exchange.getRequestMethod(),exchange.getRequestHeaders().getFirst("Authorization"),
                    new String(exchange.getRequestBody().readAllBytes(),StandardCharsets.UTF_8)));
            byte[] body=json.writeValueAsBytes(reply.body());
            reply.headers().forEach(exchange.getResponseHeaders()::set);
            exchange.sendResponseHeaders(reply.status(),body.length);
            try(var output=exchange.getResponseBody()) { output.write(body); }
            exchange.close();
        });
        server.start();
    }
    private Reply ok(Object value) { return new Reply(200,value); }

    @Test void verifiesAppPageLeadAccessAndActualSubscribedFields() {
        var calls=new ArrayList<Call>();
        var writes=new AtomicInteger();
        respond(call->{
            calls.add(call);
            return switch(call.path()) {
                case "debug_token" -> ok(Map.of("data",Map.of("is_valid",true,"app_id","app-1","scopes",FacebookLeadAdsClient.REQUIRED)));
                case "me" -> ok(Map.of("id","page-1","name","Test provider"));
                case "page-1/leadgen_forms" -> ok(Map.of("data",List.of(Map.of("id","form-1"))));
                case "form-1/leads" -> ok(Map.of("data",List.of()));
                case "page-1/subscribed_apps" -> {
                    if (call.method().equals("POST")) { writes.incrementAndGet(); yield ok(Map.of("success",true)); }
                    yield ok(Map.of("data",List.of(Map.of("id","app-1","subscribed_fields",
                            writes.get()==0 ? List.of("feed") : List.of("leadgen","feed")))));
                }
                default -> new Reply(404,Map.of());
            };
        });
        var result=client.verify("page-1","page-token",true);
        assertThat(result.name()).isEqualTo("Test provider");
        assertThat(result.leadAccessVerified()).isTrue();
        assertThat(calls.getFirst().bearer()).isEqualTo("Bearer app-1|server-secret");
        assertThat(calls.stream().skip(1)).allMatch(c->"Bearer page-token".equals(c.bearer()));
        assertThat(calls.stream().filter(c->c.method().equals("POST")).findFirst().orElseThrow().body()).contains("feed%2Cleadgen");
        assertThat(client.verify("page-1","page-token",false).subscribed()).isTrue();
        assertThat(writes).hasValue(1);
        assertThatThrownBy(()->client.verify("different-page","page-token",true))
            .isInstanceOf(FacebookLeadAdsClient.Failure.class).hasMessageContaining("must identify");
    }

    @Test void discoveryUsesVerifiedEndpointAndOpaqueCursors() {
        var calls=new ArrayList<Call>();
        respond(call->{
            calls.add(call);
            if (call.query().contains("after=")) return ok(Map.of("data",List.of(Map.of("id","form-2","name","Second","status","ARCHIVED","questions",List.of()))));
            return ok(Map.of("data",List.of(Map.of("id","form-1","name","First","questions",
                    List.of(Map.of("key","services","type","CUSTOM","label","Services","options",List.of(Map.of("key","q-a","value","Choice A")))))),
                    "paging",Map.of("next","https://untrusted.invalid/request","cursors",Map.of("after","cursor+123"))));
        });
        var forms=client.forms("page-1","test-token");
        assertThat(forms).extracting(FacebookLeadAdsClient.Form::id).containsExactly("form-1","form-2");
        assertThat(forms.getFirst().questions().getFirst().options()).containsExactly("q-a");
        assertThat(calls).hasSize(2).allMatch(c->c.path().equals("page-1/leadgen_forms"));
        assertThat(calls.getLast().query()).contains("after=cursor+123");
    }

    @Test void optionalProviderFieldsCannotPreventReadingTheCoreLead() {
        var calls=new AtomicInteger();
        respond(call->{
            calls.incrementAndGet();
            if (call.query().contains("campaign_id")) return new Reply(403,Map.of("error",Map.of("code",200)));
            if (call.query().contains("custom_disclaimer_responses")) return new Reply(400,Map.of("error",Map.of("code",100)));
            return ok(Map.of("id","lead-1","form_id","form-1","field_data",List.of(Map.of("name","colors","values",List.of("blue","red")))));
        });
        assertThat(client.retrieve("lead-1","test-token")).containsEntry("form_id","form-1");
        assertThat(calls).hasValue(3);
    }

    @Test void handlesRateLimitAndClassifiesCredentialsWithoutProviderErrorText() {
        respond(call->new Reply(400,Map.of("error",Map.of("code",80005,"message","sensitive provider text"))));
        assertThatExceptionOfType(FacebookLeadAdsClient.Failure.class).isThrownBy(()->client.retrieve("lead-1","test-token"))
            .satisfies(e->{assertThat(e.category).isEqualTo("RATE_LIMIT");assertThat(e.retry).isTrue();
                assertThat(e.retryAfterSeconds).isEqualTo(42);assertThat(e.getMessage()).doesNotContain("sensitive");});
        assertThat(FacebookLeadAdsClient.classify(400,json.valueToTree(Map.of("code",190)),0).retry).isFalse();
        assertThat(FacebookLeadAdsClient.classify(400,json.valueToTree(Map.of("code",10)),0).authorization()).isTrue();
        assertThat(FacebookLeadAdsClient.classify(500,json.createObjectNode(),0).retry).isTrue();
    }

    @Test void honorsLongerProviderDelayAndSendsImpracticalWaitsToReview() {
        var error=Map.of("error",Map.of("code",80005));
        respond(call->{
            String retryAfter=switch(call.path()) {
                case "usage-wins" -> "180000";
                case "header-wins" -> "259200";
                default -> "999999999999999999999999";
            };
            return new Reply(400,error,Map.of("Retry-After",retryAfter,
                "X-Business-Use-Case-Usage","{\"owner\":[{\"type\":\"leadgen\",\"estimated_time_to_regain_access\":3200}]}"));
        });
        assertThatExceptionOfType(FacebookLeadAdsClient.Failure.class).isThrownBy(()->client.retrieve("usage-wins","token"))
                .satisfies(e->{assertThat(e.retry).isTrue();assertThat(e.retryAfterSeconds).isEqualTo(192000);});
        assertThatExceptionOfType(FacebookLeadAdsClient.Failure.class).isThrownBy(()->client.retrieve("header-wins","token"))
                .satisfies(e->{assertThat(e.retry).isTrue();assertThat(e.retryAfterSeconds).isEqualTo(259200);});
        assertThatExceptionOfType(FacebookLeadAdsClient.Failure.class).isThrownBy(()->client.retrieve("manual-review","token"))
                .satisfies(e->{assertThat(e.retry).isFalse();assertThat(e.category).isEqualTo("PROVIDER_DELAY_REVIEW");});
    }

    @Test void callbackValidatesExactSignedBytesAndParsesOpaqueIdentifiers() throws Exception {
        var auth=new MetaWebhookAuth("fixture","verify-token");
        assertThat(auth.verify("subscribe","challenge","verify-token")).isEqualTo("challenge");
        assertThatThrownBy(()->auth.verify("subscribe","challenge","wrong")).isInstanceOf(ApiException.class);
        byte[] raw="""
          {"id":"page-1","time":1710000000,"changes":[{"field":"leadgen","value":{"leadgen_id":991234567890123456789,"form_id":"form-1","adgroup_id":"ad-group"}}]}
          """.getBytes(StandardCharsets.UTF_8);
        var hmac=Mac.getInstance("HmacSHA256");
        hmac.init(new SecretKeySpec("fixture".getBytes(StandardCharsets.UTF_8),"HmacSHA256"));
        String signature="sha256="+HexFormat.of().formatHex(hmac.doFinal(raw));
        auth.authenticate(signature,raw);
        assertThatThrownBy(()->auth.authenticate(signature,Arrays.copyOf(raw,raw.length-1))).isInstanceOf(ApiException.class);
        assertThatThrownBy(()->auth.authenticate("sha256="+"x".repeat(64),raw)).isInstanceOf(ApiException.class);
        var entry=json.readTree(raw);
        var notice=FacebookWebhookService.notice(entry,entry.path("changes").get(0).path("value"));
        assertThat(notice.lead()).isEqualTo("991234567890123456789");
        assertThat(notice.fields()).containsEntry("adgroup_id","ad-group").doesNotContainKey("adset_id");
        assertThat(notice.occurred().toEpochSecond()).isEqualTo(1710000000);
    }
}
