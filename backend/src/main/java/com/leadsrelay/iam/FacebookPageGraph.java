package com.leadsrelay.iam;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.net.HttpURLConnection;
import java.net.URI;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.*;
import java.time.format.DateTimeFormatter;
import java.util.*;

/** Shared Page token, subscription, pagination and bounded HTTPS transport for Meta Page capabilities. */
abstract class FacebookPageGraph {
    static class Failure extends RuntimeException {
        final String category;
        final boolean retry;
        final long retryAfterSeconds;
        final String providerReference;
        Failure(String category, String message, boolean retry, long retryAfterSeconds) {
            this(category,message,retry,retryAfterSeconds,null);
        }
        Failure(String category, String message, boolean retry, long retryAfterSeconds, String providerReference) {
            super(message);
            this.category = category;
            this.retry = retry;
            this.retryAfterSeconds = retryAfterSeconds;
            this.providerReference = providerReference;
        }
        boolean authorization() {
            return category.equals("CREDENTIAL") || category.equals("PERMISSION") || category.equals("LEAD_ACCESS");
        }
    }

    private static final int MAX_RESPONSE = 2 * 1024 * 1024;
    private static final long MAX_AUTOMATIC_DELAY = Duration.ofDays(30).toSeconds();
    final ObjectMapper json;
    private final String base;
    final String appId;
    final String appSecret;
    final String version;
    private final boolean remoteEndpoint;

    FacebookPageGraph(ObjectMapper json, String base, String version, String appId, String appSecret) {
        this.json = json;
        URI endpoint=URI.create(base);
        remoteEndpoint=!Set.of("127.0.0.1","localhost","[::1]").contains(Objects.toString(endpoint.getHost(),""));
        boolean localHttp="http".equalsIgnoreCase(endpoint.getScheme()) && !remoteEndpoint;
        if ((!localHttp && !"https".equalsIgnoreCase(endpoint.getScheme())) || endpoint.getHost()==null
                || endpoint.getRawUserInfo()!=null || endpoint.getRawQuery()!=null || endpoint.getRawFragment()!=null)
            throw new IllegalArgumentException("Use an HTTPS Graph endpoint or a loopback HTTP test server.");
        this.base = base.replaceAll("/+$", "") + "/" + version + "/";
        this.version = version;
        this.appId = appId;
        this.appSecret = appSecret;
    }

    String version() { return version; }
    boolean remoteEndpoint() { return remoteEndpoint; }

    record TokenInfo(Set<String> permissions, OffsetDateTime expiresAt) {}

    TokenInfo checkToken(String token, Set<String> required) {
        return checkToken(token, required, null);
    }

    TokenInfo checkToken(String token, Set<String> required, String pageId) {
        return checkToken(token, required, pageId, null);
    }

    TokenInfo checkToken(String token, Set<String> required, String pageId, String instagramId) {
        if (appId.isBlank() || appSecret.isBlank()) {
            throw new Failure("CONFIGURATION", "Configure the Meta app ID and app secret on the server.", false, 0);
        }
        JsonNode debug = get("debug_token?input_token=" + encode(token), appId + "|" + appSecret).path("data");
        if (!debug.path("is_valid").asBoolean() || !appId.equals(debug.path("app_id").asText())
                || expired(debug.path("expires_at")) || expired(debug.path("data_access_expires_at"))) {
            throw new Failure("CREDENTIAL", "Reconnect this Page with a valid token issued to this Meta app.", false, 0);
        }
        Set<String> scopes = new TreeSet<>();
        debug.path("scopes").forEach(n -> scopes.add(n.asText()));
        if (pageId != null) {
            for (var grant : debug.path("granular_scopes")) {
                var targets = grant.path("target_ids");
                String scope = grant.path("scope").asText();
                // Page grants always target the Page. Instagram grants may target its linked account.
                boolean instagram = instagramId != null && scope.startsWith("instagram_");
                if (targets.isArray() && targets.valueStream().noneMatch(id ->
                        pageId.equals(id.asText()) || (instagram && instagramId.equals(id.asText()))))
                    scopes.remove(scope);
            }
        }
        if (!scopes.containsAll(required)) {
            Set<String> missing = new TreeSet<>(required);
            missing.removeAll(scopes);
            throw new Failure("PERMISSION", "Grant the missing Page permissions: " + String.join(", ", missing), false, 0);
        }
        long expiry = java.util.stream.LongStream.of(debug.path("expires_at").asLong(), debug.path("data_access_expires_at").asLong())
            .filter(t -> t > 0).min().orElse(0);
        try {
            return new TokenInfo(Set.copyOf(scopes), expiry == 0 ? null : Instant.ofEpochSecond(expiry).atOffset(ZoneOffset.UTC));
        } catch (DateTimeException invalidDate) { throw invalid("Invalid token expiry."); }
    }

    private boolean expired(JsonNode expiration) {
        long epoch = expiration.asLong(0);
        return epoch > 0 && epoch <= Instant.now().getEpochSecond();
    }

    // Updating subscribed_fields can replace other capabilities on this same app and Page.
    // Callers serialize these read/modify/verify operations under the shared Facebook Page lock.
    Set<String> checkSubscriptions(String pageId, String token, Set<String> required, boolean subscribe) {
        Set<String> fields = subscriptions(pageId, token);
        if (subscribe && !fields.containsAll(required)) {
            fields.addAll(required);
            request(asset(pageId) + "/subscribed_apps", token,
                    "subscribed_fields=" + encode(String.join(",", fields)));
            fields = subscriptions(pageId, token);
        }
        if (!fields.containsAll(required))
            throw new Failure("SUBSCRIPTION", "Check the Page webhook fields and reconnect this app.", false, 0);
        return fields;
    }

    Set<String> subscriptions(String pageId, String token) {
        Set<String> fields = new TreeSet<>();
        for (JsonNode app : pages(asset(pageId) + "/subscribed_apps?fields=id,subscribed_fields&limit=100", token)) {
            if (appId.equals(app.path("id").asText())) {
                if (!app.path("subscribed_fields").isArray()) throw invalid("Cannot verify the app's Page webhook fields.");
                app.path("subscribed_fields").forEach(n -> fields.add(n.asText()));
            }
        }
        return fields;
    }

    List<JsonNode> pages(String path, String token) {
        var result = new ArrayList<JsonNode>();
        Set<String> cursors = new HashSet<>();
        String next = path;
        for (int page = 0; page < 100; page++) {
            JsonNode response = get(next, token);
            if (!response.path("data").isArray()) throw invalid("Provider returned an incomplete list.");
            response.path("data").forEach(result::add);
            if (result.size() > 10000) throw invalid("Provider list exceeds the supported limit.");
            JsonNode paging = response.path("paging");
            if (!paging.hasNonNull("next")) return result;
            String cursor = value(paging.path("cursors"), "after", 4096, true);
            if (!cursors.add(cursor)) throw invalid("Provider returned a repeated pagination cursor.");
            next = path + "&after=" + encode(cursor);
        }
        throw invalid("Provider list exceeds the supported pagination limit.");
    }

    static String asset(String id) {
        if (id == null || !id.matches("[A-Za-z0-9_-]{1,255}")) throw invalid("Invalid provider asset identifier.");
        return id;
    }
    static String encode(String s) { return URLEncoder.encode(s, StandardCharsets.UTF_8); }
    JsonNode get(String path, String token) { return request(path, token, null); }

    JsonNode request(String path, String token, String body) {
        HttpURLConnection connection = null;
        try {
            connection = (HttpURLConnection) URI.create(base + path).toURL().openConnection();
            connection.setInstanceFollowRedirects(false);
            connection.setConnectTimeout(5000);
            connection.setReadTimeout(15000);
            if (token != null) connection.setRequestProperty("Authorization", "Bearer " + token);
            if (body != null) {
                connection.setRequestMethod("POST");
                connection.setRequestProperty("Content-Type", "application/x-www-form-urlencoded");
                connection.setDoOutput(true);
                try (var output = connection.getOutputStream()) { output.write(body.getBytes(StandardCharsets.UTF_8)); }
            }
            int status = connection.getResponseCode();
            boolean ok = status >= 200 && status < 300;
            JsonNode result = json.createObjectNode();
            try (var input = ok ? connection.getInputStream() : connection.getErrorStream()) {
                if (input != null) {
                    byte[] data = input.readNBytes(MAX_RESPONSE + 1);
                    if (data.length > MAX_RESPONSE) throw invalid("Provider response exceeded the size limit.");
                    try { result = json.readTree(data); }
                    catch (IOException malformed) { if (ok) throw invalid("Provider returned unreadable data."); }
                }
            }
            if (result == null) result = json.createObjectNode();
            if (!ok || result.has("error")) {
                JsonNode error=result.path("error");
                long wait=retryAfter(connection.getHeaderField("Retry-After"));
                if (isThrottle(status,error.path("code").asInt())) {
                    wait=Math.max(wait,usageDelay(connection.getHeaderField("X-Business-Use-Case-Usage")));
                }
                throw classify(status,error,wait);
            }
            return result;
        } catch (IOException e) {
            throw new Failure("TEMPORARY", "Facebook is temporarily unavailable. Retry the submission.", true, 0);
        } finally {
            if (connection != null) connection.disconnect();
        }
    }

    static Failure classify(int status, JsonNode error, long wait) {
        int code = error.path("code").asInt();
        int subcode = error.path("error_subcode").asInt();
        String reference = code>0 ? "code "+code+(subcode>0?"/"+subcode:"") : "HTTP "+status;
        String trace = error.path("fbtrace_id").asText("");
        if (trace.matches("[a-zA-Z0-9_-]{1,80}")) reference += ", trace "+trace;
        if (isThrottle(status,code))
            return delayed("RATE_LIMIT", "Facebook requested fewer requests. A retry can be scheduled.", wait, reference);
        if (code == 190 || status == 401)
            return new Failure("CREDENTIAL", "Reconnect the Page with a valid access token.", false, 0, reference);
        if (code == 10 || code == 200 || status == 403)
            return new Failure("PERMISSION", "Check app permissions and Page leads access, then reconnect.", false, 0, reference);
        if (status == 404 || (code == 100 && subcode == 33))
            return new Failure("PROVIDER_UNAVAILABLE", "Check whether the submission still exists and is accessible to this Page.", false, 0, reference);
        if (status >= 500 || status == 408 || error.path("is_transient").asBoolean())
            return delayed("TEMPORARY", "Facebook is temporarily unavailable. Retry the submission.", wait, reference);
        return new Failure("PROVIDER_REQUEST", "Check that the requested Facebook resource exists and is accessible.", false, 0, reference);
    }
    static boolean isThrottle(int status,int code) {
        return status==429 || Set.of(4,17,32,613,80001,80004,80005).contains(code);
    }
    static Failure delayed(String category,String message,long seconds,String reference) {
        if (seconds>MAX_AUTOMATIC_DELAY)
            return new Failure("PROVIDER_DELAY_REVIEW","Facebook requested a delay exceeding 30 days. Check the provider's limit before a manual retry.",false,seconds,reference);
        return new Failure(category,message,true,seconds,reference);
    }
    private long usageDelay(String header) {
        if (header==null) return 0;
        long seconds=0;
        try {
            JsonNode businesses=json.readTree(header);
            if (businesses==null || !businesses.isObject()) return 0;
            for(JsonNode uses:businesses) {
                if (!uses.isArray()) continue;
                for(JsonNode usage:uses) {
                    String minutes=usage.path("estimated_time_to_regain_access").asText("");
                    if (!minutes.matches("[0-9]+")) continue;
                    long delay=unsignedSeconds(minutes);
                    if (delay>Long.MAX_VALUE/60) return Long.MAX_VALUE;
                    seconds=Math.max(seconds,delay*60);
                }
            }
        } catch (com.fasterxml.jackson.core.JsonProcessingException malformed) {
            // Retry-After and the worker's normal backoff still apply.
        }
        return seconds;
    }
    static long unsignedSeconds(String digits) {
        try { return Long.parseLong(digits); }
        catch (NumberFormatException overflow) { return Long.MAX_VALUE; }
    }
    static long retryAfter(String raw) {
        if (raw == null) return 0;
        String value=raw.strip();
        if (value.matches("[0-9]+")) return unsignedSeconds(value);
        try {
            Instant deadline=ZonedDateTime.parse(value,DateTimeFormatter.RFC_1123_DATE_TIME).toInstant();
            return Math.max(0,deadline.getEpochSecond()-Instant.now().getEpochSecond());
        } catch (DateTimeException malformed) { return 0; }
    }
    static String value(JsonNode obj, String key, int max, boolean required) {
        JsonNode node = obj.path(key);
        if (!required && (node.isNull() || node.isMissingNode())) return null;
        if ((!node.isTextual() && !node.isIntegralNumber()) || node.asText().isBlank()
                || node.asText().length() > max || node.asText().indexOf(0) >= 0)
            throw invalid("Invalid field in the provider response: " + key);
        return node.asText();
    }
    static Failure invalid(String message) { return new Failure("INVALID_RESPONSE", message, false, 0); }
}
