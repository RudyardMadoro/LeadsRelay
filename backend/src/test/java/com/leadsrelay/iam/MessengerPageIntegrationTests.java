package com.leadsrelay.iam;

import static org.assertj.core.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.*;
import jakarta.servlet.http.Cookie;
import java.io.IOException;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.web.util.UriComponentsBuilder;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.*;

@Testcontainers
@AutoConfigureMockMvc
@SpringBootTest(properties={
    "app.meta-app-id=test-app","app.meta-app-secret=synthetic-secret","app.meta-webhook-verify-token=synthetic-verify",
    "app.messenger-redirect-uri=https://relay.example.test/api/integrations/messenger/callback",
    "app.meta-api-version=v27.0","app.bootstrap-secret=test-bootstrap","app.webhook-worker-enabled=false",
    "app.credential-encryption-key=synthetic-test-key","app.allowed-origin=https://relay.example.test"
})
class MessengerPageIntegrationTests {
    @Container static final PostgreSQLContainer<?> DB=new PostgreSQLContainer<>("postgres:17.7-alpine");
    private static final ObjectMapper JSON=new ObjectMapper();
    private static final HttpServer SERVER=server();
    private static final Map<String,List<String>> subscriptions=new ConcurrentHashMap<>();
    private static final AtomicInteger exchanges=new AtomicInteger();
    private static volatile String page, second, fault;

    private static HttpServer server() {
        try {
            var server=HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);
            server.createContext("/v27.0/",MessengerPageIntegrationTests::handle);
            server.start();
            return server;
        } catch (IOException e) { throw new IllegalStateException(e); }
    }

    @DynamicPropertySource static void database(DynamicPropertyRegistry r) {
        r.add("spring.datasource.url",DB::getJdbcUrl);
        r.add("spring.datasource.username",DB::getUsername);
        r.add("spring.datasource.password",DB::getPassword);
        r.add("app.meta-base-url",()->"http://127.0.0.1:"+SERVER.getAddress().getPort());
    }
    @AfterAll static void stop() { SERVER.stop(0); }

    @Autowired IamService iam;
    @Autowired MessengerPageService pages;
    @Autowired FacebookPageService forms;
    @Autowired MockMvc mvc;
    @Autowired JdbcTemplate db;
    private String session;
    private UUID wid;

    @BeforeEach void setup() {
        String suffix=UUID.randomUUID().toString().substring(0,8);
        String email="messenger-"+suffix+"@example.test", password="synthetic example password";
        wid=(UUID)iam.bootstrap("test-bootstrap","Test "+suffix,"msg-"+suffix,email,"Test Admin",password).get("workspaceId");
        session=iam.login(email,password).value();
        page="page-"+suffix;
        second="second-"+suffix;
        subscriptions.clear();
        fault="";
        exchanges.set(0);
    }

    @Test void oauthIsSessionBoundSingleUseAndRedirectDoesNotReturnProviderSecrets() throws Exception {
        var cookie=mvc.perform(post("/api/auth/login").contentType("application/json").content(JSON.writeValueAsString(
            Map.of("email",iam.identity(session).email(),"password","synthetic example password"))))
            .andExpect(status().isOk()).andReturn().getResponse().getCookie(IamService.COOKIE);
        assertThat(cookie).isNotNull();
        assertThat(cookie.getPath()).isEqualTo("/");
        assertThat(cookie.getAttribute("SameSite")).isEqualToIgnoringCase("Lax");
        assertThat(cookie.isHttpOnly()).isTrue();
        session=cookie.getValue();
        var base="/api/workspaces/"+wid+"/integrations/messenger";
        var response=mvc.perform(post(base+"/authorize").cookie(cookie)).andExpect(status().isOk())
            .andReturn().getResponse().getContentAsString();
        String url=JSON.readTree(response).path("url").asText();
        assertThat(url).startsWith("https://www.facebook.com/v27.0/dialog/oauth?")
            .contains("pages_messaging","pages_show_list","pages_manage_metadata").doesNotContain("leads_retrieval","synthetic-secret");
        String state=state(url);
        assertThat(pages.callback("other-session",state,"test-code",null)).isEqualTo("invalid");
        assertThat(pages.callback(session,"forged-state","test-code",null)).isEqualTo("invalid");
        assertThat(exchanges).hasValue(0);
        mvc.perform(get("/api/integrations/messenger/callback").cookie(cookie).param("state",state).param("code","test-code"))
            .andExpect(status().isSeeOther()).andExpect(header().string("Referrer-Policy","no-referrer"))
            .andExpect(redirectedUrl("https://relay.example.test/integrations/messenger?authorization=success"));
        assertThat(pages.callback(session,state,"test-code",null)).isEqualTo("invalid");
        assertThat(exchanges).hasValue(2);
        assertThat(db.queryForObject("select grant_ciphertext from messenger_authorization where workspace_id=?",String.class,wid))
            .startsWith("v1:").doesNotContain("synthetic-user");
        var result=mvc.perform(get(base+"/available").cookie(cookie))
            .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        assertThat(result).contains(page,second).doesNotContain("synthetic","access_token","not-authorised");
        assertThatThrownBy(()->pages.connect(session,wid,List.of("not-authorised"),"SANDBOX"))
            .isInstanceOf(ApiException.class);
        assertThat(subscriptions).isEmpty();
        db.update("update messenger_authorization set expires_at=now()-interval '1 minute' where workspace_id=?",wid);
        assertThatThrownBy(()->pages.available(session,wid)).isInstanceOf(ApiException.class);
        pages.removeExpiredGrants();
        assertThat(db.queryForObject("select count(*) from messenger_authorization where workspace_id=?",Integer.class,wid)).isZero();
    }

    @Test void connectsMultiplePagesAndReauthorisesWithoutChangingLeadAdsOrCredentials() throws Exception {
        var leadAds=forms.connect(session,wid,page,"synthetic-form-"+page,"SANDBOX");
        assertThat(subscriptions.get(page)).containsExactly("leadgen");
        authorize();
        assertThatThrownBy(()->pages.connect(session,wid,List.of(page),"PRODUCTION")).isInstanceOf(ApiException.class);
        var results=pages.connect(session,wid,List.of(page,second,page),"SANDBOX");
        assertThat(results).hasSize(2).allSatisfy(p->{
            assertThat(p.testReady()).isTrue();
            assertThat(p.productionReady()).isFalse();
            assertThat(p.webhookSubscribed()).isTrue();
            assertThat(p.verificationState()).isEqualTo("VERIFIED");
            assertThat(p.webhookFields()).containsAll(MessengerPageClient.FIELDS).contains("messaging_optins");
            assertThat(pages.credential(wid,p.id())).isEqualTo("synthetic-page-"+p.pageId());
        });
        assertThatThrownBy(()->pages.connect(session,wid,List.of(page),"SANDBOX")).isInstanceOf(ApiException.class);
        assertThat(subscriptions.get(page)).contains("leadgen","messages","message_echoes");
        var id=results.stream().filter(p->p.pageId().equals(page)).findFirst().orElseThrow().id();
        assertThat(pages.verify(session,wid,id).testReady()).isTrue();
        assertThat(pages.disconnect(session,wid,id).enabled()).isFalse();
        assertThatThrownBy(()->pages.credential(wid,id)).isInstanceOf(FacebookPageGraph.Failure.class);
        assertThat(db.queryForObject("select secret_ciphertext from integration_connection where id=?",String.class,id)).isEmpty();
        assertThat(forms.credential(wid,leadAds.id())).isEqualTo("synthetic-form-"+page);
        assertThat(forms.verify(session,wid,leadAds.id(),null,false).testReady()).isTrue();
        authorize();
        assertThat(pages.connect(session,wid,List.of(page),"SANDBOX").getFirst().id()).isEqualTo(id);
        assertThat(pages.pages(session,wid)).hasSize(2);
        String api=mvc.perform(get("/api/workspaces/"+wid+"/integrations/messenger/pages")
            .cookie(new Cookie(IamService.COOKIE,session))).andExpect(status().isOk())
            .andReturn().getResponse().getContentAsString();
        assertThat(api).contains(page,second,"duplicateCount","verifiedAt","processedCount").doesNotContain("synthetic","v1:");
        assertThat(db.queryForObject("""
            select exists(select 1 from audit_event where workspace_id=? and (changed_fields::text like '%synthetic-%'
                or reason like '%synthetic-%'))
            """,Boolean.class,wid)).isFalse();
    }

    @Test void failuresBlockReadinessAndReconnectionRequiresFreshPageAuthority() {
        fault="scope";
        assertThat(pages.callback(session,state(pages.authorize(session,wid)),"test-code",null)).isEqualTo("permission");
        fault="";
        authorize();
        for (String problem:List.of("granular","callback","identity")) {
            fault=problem;
            assertThatThrownBy(()->pages.connect(session,wid,List.of(page),"SANDBOX")).isInstanceOf(ApiException.class);
            assertThat(pages.pages(session,wid)).isEmpty();
            assertThat(subscriptions).isEmpty();
        }
        fault="";
        UUID id=pages.connect(session,wid,List.of(page),"SANDBOX").getFirst().id();
        fault="scope";
        assertThat(pages.verify(session,wid,id).verificationState()).isEqualTo("PERMISSION_MISSING");
        assertThatThrownBy(()->pages.credential(wid,id)).isInstanceOf(FacebookPageGraph.Failure.class);
        fault="expired";
        assertThat(pages.verify(session,wid,id).verificationState()).isEqualTo("REAUTHORIZATION_REQUIRED");
        fault="revoked";
        assertThat(pages.verify(session,wid,id).latestError()).doesNotContain("synthetic-secret");
        fault="";
        subscriptions.clear();
        assertThat(pages.verify(session,wid,id).webhookSubscribed()).isFalse();
        authorize();
        assertThat(pages.connect(session,wid,List.of(page),"SANDBOX").getFirst().testReady()).isTrue();
        db.update("update integration_connection set token_expires_at=now()-interval '1 minute' where id=?",id);
        assertThat(pages.pages(session,wid).getFirst().testReady()).isFalse();
        assertThatThrownBy(()->pages.credential(wid,id)).isInstanceOf(FacebookPageGraph.Failure.class);
    }

    @Test void leadAdsAddedOrRefreshedAfterMessengerPreservesEveryMessengerField() {
        authorize();
        UUID id=pages.connect(session,wid,List.of(page),"SANDBOX").getFirst().id();
        assertThat(subscriptions.get(page)).containsAll(MessengerPageClient.FIELDS).doesNotContain("leadgen");
        var leads=forms.connect(session,wid,page,"synthetic-form-"+page,"SANDBOX");
        assertThat(subscriptions.get(page)).contains("leadgen").containsAll(MessengerPageClient.FIELDS);
        // Force Lead Ads reauthorisation to repair only its missing field.
        subscriptions.put(page,MessengerPageClient.FIELDS.stream().toList());
        forms.verify(session,wid,leads.id(),"synthetic-form-"+page,true);
        assertThat(subscriptions.get(page)).contains("leadgen").containsAll(MessengerPageClient.FIELDS);
        forms.disable(session,wid,leads.id());
        subscriptions.put(page,new ArrayList<>(List.of("leadgen")));
        authorize();
        assertThat(pages.connect(session,wid,List.of(page),"SANDBOX").getFirst().id()).isEqualTo(id);
        assertThat(subscriptions.get(page)).contains("leadgen","messaging_optins").containsAll(MessengerPageClient.FIELDS);
        assertThat(pages.verify(session,wid,id).testReady()).isTrue();
    }

    @Test void deniesOtherWorkspacesEvenForAnAdminOfBothAndRejectsSuspendedMembership() {
        authorize();
        UUID id=pages.connect(session,wid,List.of(page),"SANDBOX").getFirst().id();
        String suffix=UUID.randomUUID().toString().substring(0,8);
        UUID other=(UUID)iam.bootstrap("test-bootstrap","Other","other-"+suffix,iam.identity(session).email(),
            "Test Admin","synthetic example password").get("workspaceId");
        assertThat(pages.pages(session,other)).isEmpty();
        assertThatThrownBy(()->pages.disconnect(session,other,id)).isInstanceOf(ApiException.class);
        assertThatThrownBy(()->pages.credential(other,id)).isInstanceOf(FacebookPageGraph.Failure.class);
        String state=state(pages.authorize(session,other));
        assertThat(pages.callback(session,state,"test-code",null)).isEqualTo("success");
        assertThatThrownBy(()->pages.connect(session,other,List.of(page),"SANDBOX")).isInstanceOf(ApiException.class);
        assertThatThrownBy(()->forms.connect(session,other,page,"synthetic-form-"+page,"SANDBOX")).isInstanceOf(ApiException.class);
        String pending=state(pages.authorize(session,wid));
        db.update("update workspace_membership set status='SUSPENDED' where workspace_id=?",wid);
        assertThat(pages.callback(session,pending,"test-code",null)).isEqualTo("invalid");
        assertThatThrownBy(()->pages.pages(session,wid)).isInstanceOf(ApiException.class);
    }

    private String state(String url) { return UriComponentsBuilder.fromUriString(url).build().getQueryParams().getFirst("state"); }
    private void authorize() {
        String state=state(pages.authorize(session,wid));
        assertThat(pages.callback(session,state,"test-code",null)).isEqualTo("success");
    }

    private static void handle(HttpExchange exchange) throws IOException {
        String path=exchange.getRequestURI().getPath().substring(7);
        String query=exchange.getRequestURI().getQuery();
        String bearer=Objects.toString(exchange.getRequestHeaders().getFirst("Authorization"),"");
        int status=200;
        Object body;
        if (path.equals("oauth/access_token")) {
            exchanges.incrementAndGet();
            body=Map.of("access_token",query.contains("fb_exchange_token")?"synthetic-user":"synthetic-short");
        } else if (path.equals("debug_token")) {
            var scopes=query.contains("synthetic-form-")?FacebookLeadAdsClient.REQUIRED:
                "scope".equals(fault)?Set.of("pages_show_list"):MessengerPageClient.REQUIRED;
            if ("revoked".equals(fault)) {
                status=401;
                body=Map.of("error",Map.of("message","synthetic-secret","code",190));
            } else {
                body=Map.of("data",Map.of("is_valid",true,"app_id","test-app","scopes",scopes,
                    "expires_at","expired".equals(fault)?1:0,"granular_scopes",
                    "granular".equals(fault)?List.of(Map.of("scope","pages_messaging","target_ids",List.of("other"))):List.of()));
            }
        } else if (path.equals("me/accounts") && bearer.equals("Bearer synthetic-user")) {
            body=Map.of("data",List.of(account(page,true),account(second,true),account("not-authorised",false)));
        } else if (path.equals("me")) {
            body=Map.of("id","identity".equals(fault)?"other":bearer.replaceFirst("^Bearer synthetic-(page|form)-",""),"name","Example Page");
        } else if (path.equals("test-app/subscriptions")) {
            var fields=new TreeSet<>(MessengerPageClient.FIELDS);
            fields.add("messaging_optins");
            body=Map.of("data",List.of(Map.of("object","page","active",!"callback".equals(fault),
                "callback_url","https://relay.example.test/api/webhooks/meta/facebook","fields",fields)));
        } else if (path.endsWith("/subscribed_apps")) {
            String id=path.split("/")[0];
            if (exchange.getRequestMethod().equals("POST")) {
                String form=URLDecoder.decode(new String(exchange.getRequestBody().readAllBytes(),StandardCharsets.UTF_8),
                    StandardCharsets.UTF_8);
                subscriptions.put(id,Arrays.asList(form.split("=",2)[1].split(",")));
                body=Map.of("success",true);
            } else body=Map.of("data",List.of(Map.of("id","test-app","subscribed_fields",subscriptions.getOrDefault(id,List.of()))));
        } else if (path.endsWith("/leadgen_forms")) body=Map.of("data",List.of(Map.of("id","form")));
        else if (path.equals("form/leads")) body=Map.of("data",List.of());
        else {status=404;body=Map.of();}
        byte[] data=JSON.writeValueAsBytes(body);
        exchange.sendResponseHeaders(status,data.length);
        try(var out=exchange.getResponseBody()) { out.write(data); }
    }

    private static Object account(String page,boolean allowed) {
        return Map.of("id",page,"name","Example Page","tasks",allowed?List.of("MESSAGING","MANAGE"):List.of("MANAGE"),
            "access_token","synthetic-page-"+page);
    }
}
