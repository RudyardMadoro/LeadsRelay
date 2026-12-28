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
    "app.instagram-redirect-uri=https://relay.example.test/api/integrations/instagram/callback",
    "app.meta-api-version=v27.0","app.bootstrap-secret=test-bootstrap","app.webhook-worker-enabled=false",
    "app.credential-encryption-key=synthetic-test-key","app.allowed-origin=https://relay.example.test"
})
class InstagramAccountIntegrationTests {
    @Container static final PostgreSQLContainer<?> DB=new PostgreSQLContainer<>("postgres:17.7-alpine");
    private static final ObjectMapper JSON=new ObjectMapper();
    private static final HttpServer SERVER=server();
    private static final Map<String,List<String>> subscriptions=new ConcurrentHashMap<>();
    private static final AtomicInteger exchanges=new AtomicInteger();
    private static volatile String page, second, account, secondAccount, fault;
    private static final Set<String> REQUIRED = Set.of("pages_show_list","pages_read_engagement",
        "pages_manage_metadata","instagram_basic","instagram_manage_messages");

    private static HttpServer server() {
        try {
            var server=HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);
            server.createContext("/v27.0/",InstagramAccountIntegrationTests::handle);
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
    @Autowired InstagramAccountService accounts;
    @Autowired MessengerPageService messenger;
    @Autowired MockMvc mvc;
    @Autowired JdbcTemplate db;
    private String session;
    private UUID wid;

    @BeforeEach void setup() {
        String suffix=UUID.randomUUID().toString().substring(0,8);
        String email="instagram-"+suffix+"@example.test", password="synthetic example password";
        wid=(UUID)iam.bootstrap("test-bootstrap","Test "+suffix,"msg-"+suffix,email,"Test Admin",password).get("workspaceId");
        session=iam.login(email,password).value();
        page="page-"+suffix;
        second="second-"+suffix;
        account="account-"+suffix;
        secondAccount="business-"+suffix;
        subscriptions.clear();
        fault="";
        exchanges.set(0);
    }

    @Test void oauthRequiresSingleUseWorkspaceSessionStateAndKeepsTokensServerSide() throws Exception {
        var cookie = new Cookie(IamService.COOKIE,session);
        String base = "/api/workspaces/"+wid+"/integrations/instagram";
        var response = mvc.perform(post(base+"/authorize").cookie(cookie)).andExpect(status().isOk())
            .andReturn().getResponse().getContentAsString();
        String url = JSON.readTree(response).path("url").asText();
        assertThat(url).startsWith("https://www.facebook.com/v27.0/dialog/oauth?")
            .contains("instagram_manage_messages","instagram_basic","pages_manage_metadata","pages_show_list",
                "pages_read_engagement","instagram_manage_comments","pages_messaging")
            .doesNotContain("instagram_business_","ads_management","synthetic-secret");
        String state = state(url);
        assertThat(accounts.callback("wrong-session",state,"test-code",null)).isEqualTo("invalid");
        assertThat(accounts.callback(session,"invalid","test-code",null)).isEqualTo("invalid");
        assertThat(messenger.callback(session,state,"test-code",null)).isEqualTo("invalid");
        assertThat(exchanges).hasValue(0);
        mvc.perform(get("/api/integrations/instagram/callback").cookie(cookie).param("state",state).param("code","test-code"))
            .andExpect(status().isSeeOther()).andExpect(header().string("Referrer-Policy","no-referrer"))
            .andExpect(redirectedUrl("https://relay.example.test/integrations/instagram?authorization=success"));
        assertThat(accounts.callback(session,state,"test-code",null)).isEqualTo("invalid");
        assertThat(exchanges).hasValue(2);
        assertThat(db.queryForObject("select grant_ciphertext from instagram_authorization where workspace_id=?",String.class,wid))
            .startsWith("v1:").doesNotContain("synthetic-user");
        var available = mvc.perform(get(base+"/available").cookie(cookie)).andExpect(status().isOk())
            .andReturn().getResponse().getContentAsString();
        assertThat(available).contains(account,secondAccount,"studio","Studio","Linked Page")
            .doesNotContain("synthetic","access_token","profile_picture_url","unlinked","ineligible","personal");
        for (String id:List.of("ineligible","personal","not-granted")) {
            assertThatThrownBy(()->accounts.connect(session,wid,List.of(id),"SANDBOX")).isInstanceOf(ApiException.class);
        }
        assertThat(subscriptions).isEmpty();
        db.update("update instagram_authorization set expires_at=now()-interval '1 minute' where workspace_id=?",wid);
        assertThatThrownBy(()->accounts.available(session,wid)).isInstanceOf(ApiException.class);
        accounts.removeExpiredGrants();
        assertThat(db.queryForObject("select count(*) from instagram_authorization where workspace_id=?",Integer.class,wid)).isZero();
    }

    @Test void connectsAccountsPreservingExistingPageFieldsThenDisconnectsAndReauthorisesInPlace() throws Exception {
        subscriptions.put(page,List.of("messages","leadgen"));
        authorize(wid);
        assertThatThrownBy(()->accounts.connect(session,wid,List.of(account),"PRODUCTION")).isInstanceOf(ApiException.class);
        var result = accounts.connect(session,wid,List.of(account,secondAccount,account),"SANDBOX");
        assertThat(result).hasSize(2).allSatisfy(a->{
            assertThat(a.verificationState()).isEqualTo("VERIFIED");
            assertThat(a.webhookSubscribed()).isTrue();
            assertThat(a.webhookFields()).contains("messages","messaging_seen","message_edit");
            assertThat(a.permissions()).containsAll(REQUIRED).contains("instagram_manage_comments","pages_messaging");
            assertThat(a.testReady()).isTrue();
            assertThat(a.productionReady()).isFalse();
            assertThat(accounts.credential(wid,a.id())).isEqualTo("synthetic-page-"+a.pageId());
        });
        assertThat(subscriptions.get(page)).containsExactly("messages","leadgen");
        assertThat(subscriptions.get(second)).containsExactly("name");
        assertThatThrownBy(()->accounts.connect(session,wid,List.of(account),"SANDBOX")).isInstanceOf(ApiException.class);
        var first = result.stream().filter(a->account.equals(a.accountId())).findFirst().orElseThrow();
        assertThat(first.pageId()).isEqualTo(page);
        assertThat(first.name()).isEqualTo("Studio");
        assertThat(first.username()).isEqualTo("studio");
        assertThat(first.accountType()).isNull();
        assertThat(accounts.verify(session,wid,first.id()).testReady()).isTrue();
        var list = mvc.perform(get("/api/workspaces/"+wid+"/integrations/instagram/accounts")
            .cookie(new Cookie(IamService.COOKIE,session))).andExpect(status().isOk())
            .andReturn().getResponse().getContentAsString();
        assertThat(list).contains(account,secondAccount,page,second,"mediaFailureCount","unsupportedCount","verifiedAt")
            .doesNotContain("synthetic","access_token","v1:","profile_picture_url");
        assertThat(accounts.disconnect(session,wid,first.id()).enabled()).isFalse();
        assertThat(db.queryForObject("select secret_ciphertext from integration_connection where id=?",String.class,first.id())).isEmpty();
        assertThatThrownBy(()->accounts.credential(wid,first.id())).isInstanceOf(FacebookPageGraph.Failure.class);
        assertThat(subscriptions.get(page)).containsExactly("messages","leadgen");
        authorize(wid);
        assertThat(accounts.connect(session,wid,List.of(account),"SANDBOX").getFirst().id()).isEqualTo(first.id());
        assertThat(accounts.accounts(session,wid)).hasSize(2);
        assertThat(db.queryForObject("""
            select exists(select 1 from audit_event where workspace_id=? and (changed_fields::text like '%synthetic-%'
                or reason like '%synthetic-%'))
            """,Boolean.class,wid)).isFalse();
    }

    @Test void wrongGrantAppCallbackPageOrProfessionalIdentityCannotBeUsed() {
        fault="scope";
        assertThat(accounts.callback(session,state(accounts.authorize(session,wid)),"test-code",null)).isEqualTo("permission");
        fault="";
        authorize(wid);
        for (String problem : List.of("granular","other-app","callback","missing-messages","page","link")) {
            fault=problem;
            assertThatThrownBy(()->accounts.connect(session,wid,List.of(account),"SANDBOX")).isInstanceOf(ApiException.class);
            assertThat(accounts.accounts(session,wid)).isEmpty();
            assertThat(subscriptions).isEmpty();
        }
        fault="text-only";
        var connected = accounts.connect(session,wid,List.of(account),"SANDBOX").getFirst();
        assertThat(connected.permissions()).containsExactlyInAnyOrderElementsOf(REQUIRED);
        assertThat(connected.testReady()).isTrue();
        assertThat(accounts.credential(wid,connected.id())).isNotBlank();
    }

    @Test void revokedExpiredAndMissingPermissionsBlockSendsWithoutLeakingProviderDetails() {
        authorize(wid);
        UUID id = accounts.connect(session,wid,List.of(account),"SANDBOX").getFirst().id();
        accounts.recordFailure(wid,id,"RATE_LIMIT");
        assertThat(accounts.accounts(session,wid).getFirst().testReady()).isTrue();
        fault="scope";
        assertThat(accounts.verify(session,wid,id).verificationState()).isEqualTo("PERMISSION_MISSING");
        assertThatThrownBy(()->accounts.credential(wid,id)).isInstanceOf(FacebookPageGraph.Failure.class);
        fault="expired";
        assertThat(accounts.verify(session,wid,id).verificationState()).isEqualTo("REAUTHORIZATION_REQUIRED");
        fault="revoked";
        assertThat(accounts.verify(session,wid,id).latestError()).doesNotContain("synthetic-secret");
        fault="dashboard";
        var dashboard = accounts.verify(session,wid,id);
        assertThat(dashboard.webhookSubscribed()).isTrue();
        assertThat(dashboard.webhookFields()).isEmpty();
        subscriptions.clear();
        assertThat(accounts.verify(session,wid,id).webhookSubscribed()).isFalse();
        authorize(wid);
        assertThat(accounts.connect(session,wid,List.of(account),"SANDBOX").getFirst().id()).isEqualTo(id);
        db.update("update integration_connection set token_expires_at=now()-interval '1 minute' where id=?",id);
        assertThat(accounts.accounts(session,wid).getFirst().testReady()).isFalse();
        assertThatThrownBy(()->accounts.credential(wid,id)).isInstanceOf(FacebookPageGraph.Failure.class);
    }

    @Test void workspaceRolePageAndAccountIsolationSurviveDisconnectOrRelinking() {
        authorize(wid);
        UUID id = accounts.connect(session,wid,List.of(account),"SANDBOX").getFirst().id();
        String suffix=UUID.randomUUID().toString().substring(0,8);
        UUID other=(UUID)iam.bootstrap("test-bootstrap","Other","other-"+suffix,iam.identity(session).email(),
            "Test Admin","synthetic example password").get("workspaceId");
        assertThat(accounts.accounts(session,other)).isEmpty();
        for (Runnable operation : List.<Runnable>of(()->accounts.disconnect(session,other,id),
                ()->accounts.verify(session,other,id),()->accounts.picture(session,other,id))) {
            assertThatThrownBy(operation::run).isInstanceOf(ApiException.class);
        }
        assertThatThrownBy(()->accounts.credential(other,id)).isInstanceOf(FacebookPageGraph.Failure.class);
        accounts.disconnect(session,wid,id);
        authorize(other);
        assertThatThrownBy(()->accounts.connect(session,other,List.of(account),"SANDBOX")).isInstanceOf(ApiException.class);
        page="relinked-"+suffix;
        assertThatThrownBy(()->accounts.connect(session,other,List.of(account),"SANDBOX")).isInstanceOf(ApiException.class);
        assertThat(subscriptions).doesNotContainKey(page);
        String pending=state(accounts.authorize(session,wid));
        db.update("update workspace_membership set status='SUSPENDED' where workspace_id=?",wid);
        assertThat(accounts.callback(session,pending,"test-code",null)).isEqualTo("invalid");
        assertThatThrownBy(()->accounts.accounts(session,wid)).isInstanceOf(ApiException.class);
        db.update("update workspace_membership set role='SALES_REPRESENTATIVE' where workspace_id=?",other);
        assertThatThrownBy(()->accounts.authorize(session,other)).isInstanceOf(ApiException.class);
        assertThatThrownBy(()->accounts.available(session,other)).isInstanceOf(ApiException.class);
    }

    @Test void optionalMediaScopesAreOmittedWhenDisabled() {
        var client=new InstagramAccountClient(JSON,"http://127.0.0.1","v27.0","app","secret",
            "https://relay.example.test/api/integrations/instagram/callback","","verify",false);
        assertThat(client.authorizationUrl("state")).contains("instagram_manage_messages")
            .doesNotContain("instagram_manage_comments","pages_messaging");
    }

    private String state(String url) { return UriComponentsBuilder.fromUriString(url).build().getQueryParams().getFirst("state"); }
    private void authorize(UUID wid) {
        String state=state(accounts.authorize(session,wid));
        assertThat(accounts.callback(session,state,"test-code",null)).isEqualTo("success");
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
        } else if (path.equals("debug_token") && bearer.equals("Bearer test-app|synthetic-secret")) {
            if ("revoked".equals(fault)) {
                status=401;
                body=Map.of("error",Map.of("message","synthetic-secret","code",190));
            } else {
                var scopes=new TreeSet<>(REQUIRED);
                if (!"text-only".equals(fault)) scopes.addAll(Set.of("pages_messaging","instagram_manage_comments"));
                if ("scope".equals(fault)) scopes.remove("instagram_manage_messages");
                String target="granular".equals(fault)?"unrelated":query.endsWith(second)?secondAccount:account;
                body=Map.of("data",Map.of("is_valid",true,"app_id","other-app".equals(fault)?"other":"test-app",
                    "scopes",scopes,"expires_at","expired".equals(fault)?1:0,"granular_scopes",
                    List.of(Map.of("scope","instagram_manage_messages","target_ids",List.of(target)))));
            }
        } else if (path.equals("me/accounts") && bearer.equals("Bearer synthetic-user")
                && query.contains("instagram_business_account")) {
            body=Map.of("data",List.of(linked(page,account,true),linked(second,secondAccount,true),
                linked("missing-tasks","ineligible",false),linked("unprofessional","personal",true),
                Map.of("id","unlinked","name","Unlinked","tasks",List.of("MESSAGING","MANAGE"),"access_token","unused")));
        } else if (path.equals("me") && bearer.startsWith("Bearer synthetic-page-") && query.contains("instagram_business_account")) {
            String pageId=bearer.substring("Bearer synthetic-page-".length());
            body=Map.of("id","page".equals(fault)?"wrong":pageId,"name","Linked Page",
                "instagram_business_account",Map.of("id","link".equals(fault)?"wrong":pageId.equals(page)?account:secondAccount));
        } else if (path.equals("test-app/subscriptions") && bearer.equals("Bearer test-app|synthetic-secret")) {
            var fields=new ArrayList<Object>(List.of("messaging_seen","message_edit"));
            if (!"missing-messages".equals(fault)) fields.add(Map.of("name","messages"));
            body=Map.of("data","dashboard".equals(fault)?List.of(Map.of("object","page")):
                List.of(Map.of("object","instagram","active",true,"fields",fields,"callback_url",
                    "https://relay.example.test/api/webhooks/meta/"+("callback".equals(fault)?"facebook":"instagram"))));
        } else if (path.endsWith("/subscribed_apps") && bearer.equals("Bearer synthetic-page-"+path.split("/")[0])) {
            String id=path.split("/")[0];
            if (exchange.getRequestMethod().equals("POST")) {
                String form=URLDecoder.decode(new String(exchange.getRequestBody().readAllBytes(),StandardCharsets.UTF_8),
                    StandardCharsets.UTF_8);
                subscriptions.put(id,Arrays.asList(form.split("=",2)[1].split(",")));
                body=Map.of("success",true);
            } else body=Map.of("data",subscriptions.containsKey(id)
                ? List.of(Map.of("id","test-app","subscribed_fields",subscriptions.get(id))) : List.of());
        } else {status=404;body=Map.of();}
        byte[] data=JSON.writeValueAsBytes(body);
        exchange.sendResponseHeaders(status,data.length);
        try(var out=exchange.getResponseBody()) { out.write(data); }
    }

    private static Object linked(String pageId,String id,boolean allowed) {
        var instagram=new HashMap<String,Object>();
        instagram.put("id",id);
        instagram.put("username","studio");
        instagram.put("name","Studio");
        instagram.put("profile_picture_url","https://untrusted.example.test/synthetic-profile-url");
        if ("personal".equals(id)) instagram.put("account_type","PERSONAL");
        return Map.of("id",pageId,"name","Linked Page","tasks",allowed?List.of("MESSAGING","MANAGE"):List.of("MANAGE"),
            "instagram_business_account",instagram,"access_token","synthetic-page-"+pageId);
    }
}
