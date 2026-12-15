package com.leadsrelay.iam;

import java.time.*;
import java.util.*;

/** The raw response stays private. Only validated scalars and bounded arrays enter the sales projection. */
final class FacebookAnswers {
    record Issue(String source,String message) {}
    record Parsed(Map<String,List<String>> answers, List<Issue> errors) {}

    static Parsed parse(Object fieldData) {
        Map<String,List<String>> answers = new LinkedHashMap<>();
        List<Issue> errors = new ArrayList<>();
        if (!(fieldData instanceof List<?> fields) || fields.size() > 256) {
            return new Parsed(answers,List.of(new Issue(null,"The provider question list has no usable question identifier.")));
        }
        for (Object field : fields) {
            if (!(field instanceof Map<?,?> row) || !(row.get("name") instanceof String key)
                || !valid(key,255) || key.isBlank() || answers.containsKey(key)
                || !(row.get("values") instanceof List<?> values) || values.size() > 100) {
                String keyHint=field instanceof Map<?,?> m ? str(m.get("name"),255) : null;
                errors.add(new Issue(keyHint,keyHint==null ? "A provider answer has no usable question identifier." :
                    "Question "+keyHint+" has a repeated identifier or an invalid answer list."));
                continue;
            }
            List<String> strings = new ArrayList<>();
            for (Object value : values) {
                if (!(value instanceof String answer) || !valid(answer,10000)) {
                    errors.add(new Issue(key,"Unsupported value for " + key));
                    break;
                }
                strings.add(answer);
            }
            answers.put(key,List.copyOf(strings));
        }
        return new Parsed(answers,errors);
    }

    static boolean valid(String s,int max) {
        return s != null && s.length() <= max && s.indexOf(0) < 0;
    }

    record Disclaimer(String key,boolean checked) {}
    static List<Disclaimer> disclaimers(Object input) {
        if (!(input instanceof List<?> list) || list.size()>250) return List.of();
        var statements=new ArrayList<Disclaimer>();
        for (Object item:list) {
            if (item instanceof Map<?,?> row && row.get("is_checked") instanceof Boolean checked
                    && row.get("checkbox_key") instanceof String key && valid(key,255) && !key.isBlank())
                statements.add(new Disclaimer(key,checked));
        }
        return statements;
    }

    static String str(Object value,int limit) {
        if (!(value instanceof String || value instanceof Number)) return null;
        String str = value.toString();
        return valid(str,limit) && !str.isBlank() ? str : null;
    }

    static Map<String,Object> attribution(Map<String,Object> data) {
        Map<String,Object> result = new LinkedHashMap<>();
        Map<String,String> names = Map.ofEntries(Map.entry("ad_id","adId"),Map.entry("ad_name","adName"),
            Map.entry("adgroup_id","adGroupId"),Map.entry("adset_id","adSetId"),Map.entry("adset_name","adSetName"),
            Map.entry("campaign_id","campaignId"),Map.entry("campaign_name","campaignName"),Map.entry("platform","platform"),
            Map.entry("placement","placement"),Map.entry("form_id","formId"),Map.entry("page_id","pageId"),
            Map.entry("leadgen_id","externalLeadId"));
        names.forEach((key,label)->{
            String value = str(data.get(key),key.endsWith("_id") ? 255 : 500);
            if (value != null) result.put(label,value);
        });
        if (data.get("is_organic") instanceof Boolean organic) result.put("isOrganic",organic);
        result.put("intakeChannel","FACEBOOK_LEAD_ADS");
        result.put("sourceType","INSTANT_FORM");
        return result;
    }

    static OffsetDateTime timestamp(Object raw) {
        String s = str(raw,64);
        if (s == null) return null;
        try {
            if (s.matches("[0-9]{1,11}")) return Instant.ofEpochSecond(Long.parseLong(s)).atOffset(ZoneOffset.UTC);
            return OffsetDateTime.parse(s.replaceFirst("([+-][0-9]{2})([0-9]{2})$","$1:$2"));
        } catch (DateTimeException | NumberFormatException ignored) { return null; }
    }
    private FacebookAnswers() {}
}
