package com.leadsrelay.iam;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/** Reads Page-owned assets. Only fixed Graph paths and opaque cursors leave this adapter. */
@Component
class FacebookLeadAdsClient extends FacebookPageGraph {
    static final Set<String> REQUIRED = Set.of("leads_retrieval", "pages_manage_metadata",
            "pages_show_list", "pages_manage_ads", "pages_read_engagement");
    record Verification(String name, Set<String> permissions, boolean subscribed, boolean leadAccessVerified) {
        Verification(String name, Set<String> permissions, boolean subscribed) { this(name, permissions, subscribed, true); }
    }
    record Question(String key, String label, String type, boolean required, List<String> options) {}
    record Form(String id, String name, String status, List<Question> questions) {}

    FacebookLeadAdsClient(ObjectMapper json, @Value("${app.meta-base-url}") String base,
            @Value("${app.meta-api-version}") String version, @Value("${app.meta-app-id:}") String appId,
            @Value("${app.meta-app-secret:}") String appSecret) {
        super(json, base, version, appId, appSecret);
    }

    Verification verify(String pageId, String token, boolean subscribe) {
        var scopes = checkToken(token, REQUIRED).permissions();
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
        checkSubscriptions(pageId, token, Set.of("leadgen"), subscribe);
        return new Verification(value(me, "name", 200, true), Set.copyOf(scopes), true, leadAccess);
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
}
