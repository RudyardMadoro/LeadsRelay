package com.leadsrelay.iam;

import com.fasterxml.jackson.core.type.TypeReference;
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
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/** Reads Page-owned assets. Only fixed Graph paths and opaque cursors leave this adapter. */
@Component
class FacebookLeadAdsClient {
    static final Set<String> REQUIRED = Set.of("leads_retrieval", "pages_manage_metadata",
            "pages_show_list", "pages_manage_ads", "pages_read_engagement");
    record Verification(String name, Set<String> permissions, boolean subscribed, boolean leadAccessVerified) {
        Verification(String name, Set<String> permissions, boolean subscribed) { this(name, permissions, subscribed, true); }
    }
    record Question(String key, String label, String type, boolean required, List<String> options) {}
    record Form(String id, String name, String status, List<Question> questions) {}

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
    private final ObjectMapper json;
    private final String base;
    private final String appId;
    private final String appSecret;
    private final String version;
    private final boolean remoteEndpoint;

    FacebookLeadAdsClient(ObjectMapper json, @Value("${app.meta-base-url}") String base,
            @Value("${app.meta-api-version}") String version, @Value("${app.meta-app-id:}") String appId,
            @Value("${app.meta-app-secret:}") String appSecret) {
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

    Verification verify(String pageId, String token, boolean subscribe) {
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
        if (!scopes.containsAll(REQUIRED)) {
            Set<String> missing = new TreeSet<>(REQUIRED);
            missing.removeAll(scopes);
            throw new Failure("PERMISSION", "Grant the missing Page permissions: " + String.join(", ", missing), false, 0);
        }
        JsonNode me = get("me?fields=id,name", token);
        if (!pageId.equals(me.path("id").asText()))
            throw new Failure("CREDENTIAL", "The credential must identify the selected Facebook Page.", false, 0);
        JsonNode forms = get(asset(pageId) + "/leadgen_forms?fields=id&limit=1", token).path("data");
        if (!forms.isArray()) throw invalid("Cannot verify access to this Page's Instant Forms.");
        boolean leadAccess = !forms.isEmpty();
        if (leadAccess) {
            String form = asset(value(forms.get(0),"id",255,true));
            // Exercise the authorized lead-reading edge. Never retain customer data from the health probe.
            try {
                if (!get(form + "/leads?fields=id&limit=1",token).path("data").isArray())
                    throw invalid("Cannot verify leads access for this Page's Instant Form.");
            } catch (Failure e) {
                if (!e.category.equals("PERMISSION")) throw e;
                throw new Failure("LEAD_ACCESS","Grant the app access in the Page's Leads Access Manager.",false,0,e.providerReference);
            }
        }
        // Preserve other webhook fields configured for this app when adding leadgen.
        Set<String> fields = subscriptions(pageId, token);
        if (subscribe && !fields.contains("leadgen")) {
            fields.add("leadgen");
            request(asset(pageId) + "/subscribed_apps", token,
                    "subscribed_fields=" + encode(String.join(",", fields)));
            fields = subscriptions(pageId, token);
        }
        if (!fields.contains("leadgen"))
            throw new Failure("SUBSCRIPTION", "Subscribe this app to leadgen for the selected Page and reconnect.", false, 0);
        return new Verification(value(me, "name", 200, true), Set.copyOf(scopes), true, leadAccess);
    }

    private boolean expired(JsonNode expiration) {
        long epoch = expiration.asLong(0);
        return epoch > 0 && epoch <= Instant.now().getEpochSecond();
    }

    private Set<String> subscriptions(String pageId, String token) {
        Set<String> fields = new TreeSet<>();
        for (JsonNode app : pages(asset(pageId) + "/subscribed_apps?fields=id,subscribed_fields&limit=100", token)) {
            if (appId.equals(app.path("id").asText())) {
                if (!app.path("subscribed_fields").isArray()) throw invalid("Cannot verify the app's Page webhook fields.");
                app.path("subscribed_fields").forEach(n -> fields.add(n.asText()));
            }
        }
        return fields;
    }

    List<Form> forms(String pageId, String token) {
        var forms = new ArrayList<Form>();
        for (JsonNode form : pages(asset(pageId) + "/leadgen_forms?fields=id,name,status,questions&limit=100", token)) {
            JsonNode questions = form.get("questions");
            if (questions == null || !questions.isArray() || questions.size() > 256) throw invalid("Invalid form question list.");
            var normalized = new ArrayList<Question>();
            var keys = new HashSet<String>();
            for (JsonNode question : questions) {
                String type = value(question, "type", 80, true);
                String key = value(question, "key", 255, false);
                if (key == null) {
                    if ("CUSTOM".equals(type)) throw invalid("A custom form question has no stable key.");
                    key = "PHONE".equals(type) ? "phone_number" : type.toLowerCase(Locale.ROOT);
                }
                if (!keys.add(key)) throw invalid("Form contains duplicate question keys.");
                var options = new ArrayList<String>();
                for (JsonNode option : question.path("options")) {
                    String choice = option.isTextual() ? option.asText() : value(option, "key", 500, false);
                    if (choice == null) choice = value(option, "value", 500, true);
                    if (choice.length() > 500 || options.size() >= 500) throw invalid("Invalid form options.");
                    options.add(choice);
                }
                String label = value(question, "label", 1000, false);
                normalized.add(new Question(key, Objects.requireNonNullElse(label, key), type,
                        question.path("is_required").asBoolean(question.path("required").asBoolean(false)), options));
            }
            forms.add(new Form(value(form,"id",255,true), value(form,"name",500,true),
                    Objects.requireNonNullElse(value(form,"status",64,false), "UNKNOWN"), normalized));
        }
        return forms;
    }

    Map<String,Object> retrieve(String leadId, String token) {
        String core = asset(leadId) + "?fields=id,form_id,created_time,field_data";
        String withConsent = core + ",custom_disclaimer_responses";
        JsonNode lead;
        try {
            lead = get(withConsent + ",campaign_id,campaign_name,adset_id,adset_name,ad_id,ad_name,platform,is_organic", token);
        } catch (Failure e) {
            if (!e.category.equals("PERMISSION") && !e.category.equals("PROVIDER_REQUEST")) throw e;
            // Ad-account permissions and optional ad fields vary independently of lead access.
            try { lead = get(withConsent, token); }
            catch (Failure unsupportedConsent) {
                if (!unsupportedConsent.category.equals("PERMISSION") && !unsupportedConsent.category.equals("PROVIDER_REQUEST")) throw unsupportedConsent;
                lead = get(core, token);
            }
        }
        if (!leadId.equals(value(lead, "id", 255, true))) throw invalid("Provider returned a different submission ID.");
        if (!lead.path("field_data").isArray()) throw invalid("The submission has no accessible answer array.");
        return json.convertValue(lead, new TypeReference<>() {});
    }

    private List<JsonNode> pages(String path, String token) {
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

    private static String asset(String id) {
        if (id == null || !id.matches("[A-Za-z0-9_-]{1,255}")) throw invalid("Invalid provider asset identifier.");
        return id;
    }
    private static String encode(String s) { return URLEncoder.encode(s, StandardCharsets.UTF_8); }
    private JsonNode get(String path, String token) { return request(path, token, null); }

    private JsonNode request(String path, String token, String body) {
        HttpURLConnection connection = null;
        try {
            connection = (HttpURLConnection) URI.create(base + path).toURL().openConnection();
            connection.setInstanceFollowRedirects(false);
            connection.setConnectTimeout(5000);
            connection.setReadTimeout(15000);
            connection.setRequestProperty("Authorization", "Bearer " + token);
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
    private static boolean isThrottle(int status,int code) {
        return status==429 || Set.of(4,17,32,613,80001,80004,80005).contains(code);
    }
    private static Failure delayed(String category,String message,long seconds,String reference) {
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
    private static long unsignedSeconds(String digits) {
        try { return Long.parseLong(digits); }
        catch (NumberFormatException overflow) { return Long.MAX_VALUE; }
    }
    private static long retryAfter(String raw) {
        if (raw == null) return 0;
        String value=raw.strip();
        if (value.matches("[0-9]+")) return unsignedSeconds(value);
        try {
            Instant deadline=ZonedDateTime.parse(value,DateTimeFormatter.RFC_1123_DATE_TIME).toInstant();
            return Math.max(0,deadline.getEpochSecond()-Instant.now().getEpochSecond());
        } catch (DateTimeException malformed) { return 0; }
    }
    private static String value(JsonNode obj, String key, int max, boolean required) {
        JsonNode node = obj.path(key);
        if (!required && (node.isNull() || node.isMissingNode())) return null;
        if ((!node.isTextual() && !node.isIntegralNumber()) || node.asText().isBlank()
                || node.asText().length() > max || node.asText().indexOf(0) >= 0)
            throw invalid("Invalid field in the provider response: " + key);
        return node.asText();
    }
    private static Failure invalid(String message) { return new Failure("INVALID_RESPONSE", message, false, 0); }
}
