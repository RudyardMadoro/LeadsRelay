package com.leadsrelay.iam;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.net.URI;
import java.util.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/** Instagram API with Facebook Login. The IG professional account is the routed asset.
 * Only its linked Page's access token is retained after account selection. */
@Component
class InstagramAccountClient extends FacebookLoginClient {
    static final Set<String> REQUIRED = Set.of("instagram_basic", "instagram_manage_messages",
        "pages_show_list", "pages_manage_metadata", "pages_read_engagement");
    static final Set<String> MEDIA_PERMISSIONS = Set.of("instagram_manage_comments", "pages_messaging");
    private static final Set<String> FIELDS = Set.of("messages", "messaging_seen", "messaging_postbacks",
        "message_reactions", "messaging_referral", "messaging_referrals", "message_edit");

    InstagramAccountClient(ObjectMapper json, @Value("${app.meta-base-url}") String base,
            @Value("${app.meta-api-version}") String version, @Value("${app.meta-app-id:}") String appId,
            @Value("${app.meta-app-secret:}") String appSecret, @Value("${app.instagram-redirect-uri:}") String redirect,
            @Value("${app.instagram-login-config-id:}") String configId,
            @Value("${app.meta-webhook-verify-token:}") String verifyToken,
            @Value("${app.instagram-attachments-enabled:true}") boolean media) {
        super(json, base, version, appId, appSecret, redirect, configId, verifyToken,
            Capability.INSTAGRAM, REQUIRED, media ? MEDIA_PERMISSIONS : Set.of());
    }

    record Available(String accountId, String username, String name, String accountType,
                     String pageId, String pageName, String pictureUrl) {}
    record Candidate(Available account, String token, String pictureSource) {
        @Override public String toString() { return "Candidate[redacted]"; }
    }
    record Verification(String pageName, TokenInfo tokenInfo, Set<String> fields) {}

    Map<String,Candidate> discover(String userToken) {
        var result = new LinkedHashMap<String,Candidate>();
        // The linked IG User edge is specific to professional accounts. The Facebook Login IG
        // User API does not promise an account_type field, so never infer Business over Creator.
        String fields = "id,name,tasks,access_token,instagram_business_account{id,username,name,profile_picture_url}";
        for (JsonNode page : pages("me/accounts?fields=" + encode(fields) + "&limit=100", userToken)) {
            JsonNode ig = page.path("instagram_business_account");
            if (!eligiblePage(page) || !ig.hasNonNull("id")) continue;
            String type = value(ig, "account_type", 50, false);
            if (type != null && !Set.of("BUSINESS","MEDIA_CREATOR","CREATOR").contains(type)) continue;
            String id = asset(value(ig, "id", 255, true));
            String username = value(ig, "username", 100, false);
            String name = ig.path("name").asText("").isBlank() ? null : value(ig, "name", 200, true);
            if (name == null) name = username == null ? "Instagram " + id : "@" + username;
            var account = new Available(id, username, name, type, asset(value(page, "id", 255, true)),
                value(page, "name", 255, true), null);
            if (result.putIfAbsent(id, new Candidate(account, token(page), ig.path("profile_picture_url").asText(null))) != null)
                throw invalid("Ambiguous Instagram account linkage.");
        }
        return result;
    }

    Verification verify(String accountId, String pageId, String pageToken, boolean subscribe) {
        var info = checkToken(pageToken, REQUIRED, pageId, accountId);
        var page = get("me?fields=id,name,instagram_business_account", pageToken);
        if (!pageId.equals(page.path("id").asText()) ||
                !accountId.equals(page.path("instagram_business_account").path("id").asText()))
            throw new Failure("CREDENTIAL", "Check the linked Instagram account and Page.", false, 0);
        String pageName = value(page, "name", 255, true);
        var fields = appFields();
        // Meta requires a Page installation with any Page field. Never POST Instagram
        // fields to the Page edge or replace existing Lead Ads / Messenger subscriptions.
        if (subscriptions(pageId, pageToken).isEmpty()) {
            if (!subscribe) throw subscriptionFailure();
            checkSubscriptions(pageId, pageToken, Set.of("name"), true);
        }
        return new Verification(pageName, info, fields);
    }

    private Set<String> appFields() {
        String callback = URI.create(redirect).resolve("/api/webhooks/meta/instagram").toString();
        var subscriptions = get(asset(appId) + "/subscriptions", appId + "|" + appSecret).path("data");
        if (!subscriptions.isArray()) throw subscriptionFailure();
        for (JsonNode subscription : subscriptions) {
            if (!"instagram".equals(subscription.path("object").asText())) continue;
            if (!subscription.path("active").asBoolean() || !callback.equals(subscription.path("callback_url").asText()))
                throw subscriptionFailure();
            var fields = new TreeSet<String>();
            for (var field : subscription.path("fields")) {
                String name = field.isTextual() ? field.asText() : field.path("name").asText();
                if (FIELDS.contains(name)) fields.add(name);
            }
            if (!fields.contains("messages")) throw subscriptionFailure();
            return fields;
        }
        // Instagram is dashboard-managed. Some apps expose only the Page object on this edge.
        // Report no verified Instagram fields and require a dashboard check in the admin UI.
        return Set.of();
    }

    private Failure subscriptionFailure() {
        return new Failure("SUBSCRIPTION", "Check the Instagram app callback and linked Page subscription.", false, 0);
    }
}
