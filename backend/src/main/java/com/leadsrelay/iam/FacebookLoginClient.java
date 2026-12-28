package com.leadsrelay.iam;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.net.URI;
import java.util.*;

/** Shared OAuth code exchange and Page task checks. Each capability has its own grant and redirect. */
abstract class FacebookLoginClient extends FacebookPageGraph {
    enum Capability { MESSENGER, INSTAGRAM }

    final String redirect;
    final Capability capability;
    private final String configId;
    private final boolean webhookConfigured;
    private final Set<String> required;
    private final Set<String> requested;

    FacebookLoginClient(ObjectMapper json, String base, String version, String appId, String appSecret,
            String redirect, String configId, String verifyToken, Capability capability,
            Set<String> required, Set<String> optional) {
        super(json, base, version, appId, appSecret);
        this.redirect = redirect;
        this.configId = configId;
        this.webhookConfigured = !verifyToken.isBlank();
        this.capability = capability;
        this.required = required;
        this.requested = new TreeSet<>(required);
        this.requested.addAll(optional);
    }

    boolean configured() {
        try {
            URI uri = URI.create(redirect);
            return !appId.isBlank() && !appSecret.isBlank() && webhookConfigured &&
                uri.getHost() != null && "https".equalsIgnoreCase(uri.getScheme()) &&
                uri.getRawQuery() == null && uri.getRawFragment() == null && uri.getRawUserInfo() == null &&
                ("/api/integrations/" + capability.name().toLowerCase(Locale.ROOT) + "/callback").equals(uri.getPath());
        } catch (IllegalArgumentException malformed) { return false; }
    }

    String authorizationUrl(String state) {
        String consent = configId.isBlank() ? "scope=" + encode(String.join(",", requested))
            : "config_id=" + encode(configId);
        return "https://www.facebook.com/" + version + "/dialog/oauth?client_id=" + encode(appId)
            + "&redirect_uri=" + encode(redirect) + "&response_type=code&state=" + encode(state) + "&" + consent;
    }

    String exchange(String code) {
        String endpoint = "oauth/access_token?client_id=" + encode(appId) + "&client_secret=" + encode(appSecret);
        String shortToken = token(get(endpoint + "&redirect_uri=" + encode(redirect) + "&code=" + encode(code), null));
        String longToken = token(get(endpoint + "&grant_type=fb_exchange_token&fb_exchange_token=" + encode(shortToken), null));
        checkToken(longToken, required);
        return longToken;
    }

    static boolean eligiblePage(JsonNode page) {
        var tasks = new HashSet<String>();
        page.path("tasks").forEach(task -> tasks.add(task.asText().replaceFirst("^PROFILE_PLUS_", "")));
        boolean messaging = tasks.contains("MESSAGING") || tasks.contains("FULL_CONTROL");
        boolean manage = !Collections.disjoint(tasks, Set.of("MANAGE", "CREATE_CONTENT", "MODERATE", "FULL_CONTROL"));
        return messaging && manage && page.hasNonNull("access_token");
    }

    static String token(JsonNode response) {
        String token = value(response, "access_token", 8192, true);
        if (token.chars().anyMatch(c -> c < 33 || c > 126)) throw invalid("Invalid Facebook credential.");
        return token;
    }
}
