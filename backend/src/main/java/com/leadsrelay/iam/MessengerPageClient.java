package com.leadsrelay.iam;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.net.URI;
import java.util.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/** Facebook Login code exchange, Page discovery and Messenger readiness probes. */
@Component
class MessengerPageClient extends FacebookLoginClient {
    static final Set<String> REQUIRED = Set.of("pages_messaging", "pages_show_list", "pages_manage_metadata");
    static final Set<String> FIELDS = Set.of("messages", "messaging_postbacks", "messaging_referrals",
        "message_deliveries", "message_reads", "message_echoes");

    MessengerPageClient(ObjectMapper json, @Value("${app.meta-base-url}") String base,
            @Value("${app.meta-api-version}") String version, @Value("${app.meta-app-id:}") String appId,
            @Value("${app.meta-app-secret:}") String appSecret, @Value("${app.messenger-redirect-uri:}") String redirect,
            @Value("${app.messenger-login-config-id:}") String configId,
            @Value("${app.meta-webhook-verify-token:}") String verifyToken) {
        super(json, base, version, appId, appSecret, redirect, configId, verifyToken,
            Capability.MESSENGER, REQUIRED, Set.of());
    }

    record Available(String pageId, String name, String pictureUrl) {}
    record Account(Available page, String token) {
        @Override public String toString() { return "Account[redacted]"; }
    }
    record Verification(String name, String pictureSource, TokenInfo tokenInfo, Set<String> fields) {}

    Map<String,Account> accounts(String userToken) {
        var result = new LinkedHashMap<String,Account>();
        for (JsonNode page : pages("me/accounts?fields=id,name,tasks,access_token&limit=100", userToken)) {
            if (!eligiblePage(page)) continue;
            String id = asset(value(page, "id", 255, true));
            result.put(id, new Account(new Available(id, value(page, "name", 200, true), null), token(page)));
        }
        return result;
    }

    Verification verify(String pageId, String pageToken, boolean subscribe) {
        var info = checkToken(pageToken, REQUIRED, pageId);
        // Page pictures can require pages_read_engagement. Do not broaden the Messenger
        // grant to fetch an optional avatar. A shared Page grant can already include it.
        boolean picture = info.permissions().contains("pages_read_engagement");
        var me = get(picture ? "me?fields=id,name,picture" : "me?fields=id,name", pageToken);
        if (!pageId.equals(me.path("id").asText()))
            throw new Failure("CREDENTIAL", "The credential must identify the selected Facebook Page.", false, 0);
        String name = value(me, "name", 200, true);
        var fields = appFields();
        checkSubscriptions(pageId, pageToken, fields, subscribe);
        return new Verification(name, me.path("picture").path("data").path("url").asText(null), info, fields);
    }

    // Meta only delivers a field if it is active for both the app and the Page.
    private Set<String> appFields() {
        String callback = URI.create(redirect).resolve("/api/webhooks/meta/facebook").toString();
        for (var subscription : get(asset(appId) + "/subscriptions", appId + "|" + appSecret).path("data")) {
            if (!"page".equals(subscription.path("object").asText()) || !subscription.path("active").asBoolean()
                    || !callback.equals(subscription.path("callback_url").asText())) continue;
            var enabled = new TreeSet<String>();
            for (var field : subscription.path("fields"))
                enabled.add(field.isTextual() ? field.asText() : field.path("name").asText());
            if (enabled.containsAll(FIELDS)) {
                var fields = new TreeSet<>(FIELDS);
                for (var optional : List.of("messaging_optins", "messaging_optouts"))
                    if (enabled.contains(optional)) fields.add(optional);
                return fields;
            }
        }
        throw new Failure("SUBSCRIPTION", "Check the app's active Page callback URL and Messenger webhook fields.", false, 0);
    }
}
