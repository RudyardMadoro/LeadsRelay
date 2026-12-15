package com.leadsrelay.iam;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.*;
import java.util.regex.Pattern;

/** Predefined, side-effect-free conversions shared by the editor and ingestion. */
final class FormFieldMapping {
    enum FieldType {
        SHORT_TEXT, LONG_TEXT, NUMBER, DECIMAL, CURRENCY, DATE, BOOLEAN,
        SINGLE_SELECT, MULTI_SELECT, EMAIL, PHONE, SERVICE
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    record Question(String key, String label, String type, boolean required, List<String> options) {}
    record Destination(String key, String label, FieldType type, List<String> options) {
        Destination(String key, String label, FieldType type) { this(key, label, type, List.of()); }
    }
    record Rule(String source, String destination, boolean required, String transform,
                String defaultValue, Map<String,String> choices) {}
    record Configuration(List<Rule> rules, UUID defaultServiceId, String phoneCountryCode,
                         String phoneTrunkPrefix, Integer basedOnVersion) {
        Configuration atRevision(int revision) {
            return new Configuration(rules, defaultServiceId, phoneCountryCode, phoneTrunkPrefix, revision);
        }
    }
    record ServiceOption(UUID id, String name) {}
    record Context(List<Question> questions, Map<String,Destination> destinations, List<ServiceOption> services) {}
    record Evaluation(Map<String,Object> values, List<String> errors, String reviewCategory) {}

    private static final Pattern EMAIL = Pattern.compile("^[^\\s@]+@[^\\s@]+\\.[^\\s@]+$");
    private static final Map<String,String> SUGGESTIONS = Map.ofEntries(
        Map.entry("full_name","contact.fullName"), Map.entry("first_name","contact.firstName"),
        Map.entry("last_name","contact.lastName"), Map.entry("email","contact.email"),
        Map.entry("work_email","contact.email"), Map.entry("phone_number","contact.phone"),
        Map.entry("company_name","contact.company"), Map.entry("job_title","contact.jobTitle"),
        Map.entry("city","contact.city"), Map.entry("state","contact.state"),
        Map.entry("province","contact.state"), Map.entry("country","contact.country"),
        Map.entry("zip_code","contact.postalCode"), Map.entry("postal_code","contact.postalCode"),
        Map.entry("service_required","lead.service"), Map.entry("customer_message","lead.enquiry"),
        Map.entry("estimated_budget","lead.budget"));

    static List<Destination> standardDestinations() {
        return List.of(text("contact.fullName","Contact full name"), text("contact.firstName","First name"),
            text("contact.lastName","Last name"), new Destination("contact.email","Contact email",FieldType.EMAIL),
            new Destination("contact.phone","Contact phone",FieldType.PHONE), text("contact.company","Company"),
            text("contact.jobTitle","Job title"), text("contact.city","City"), text("contact.state","Province or state"),
            text("contact.country","Country"), text("contact.postalCode","Postal code"), text("lead.title","Lead title"),
            new Destination("lead.enquiry","Enquiry",FieldType.LONG_TEXT), new Destination("lead.budget","Budget",FieldType.CURRENCY),
            new Destination("lead.service","Service",FieldType.SERVICE));
    }
    private static Destination text(String key, String label) { return new Destination(key,label,FieldType.SHORT_TEXT); }

    static Configuration suggest(List<Question> questions, int revision) {
        List<Rule> rules = new ArrayList<>();
        Set<String> used = new HashSet<>();
        for (Question question : questions) {
            String dest = SUGGESTIONS.getOrDefault(question.key().toLowerCase(Locale.ROOT), "");
            if (dest.isEmpty() && question.type() != null)
                dest = SUGGESTIONS.getOrDefault(question.type().toLowerCase(Locale.ROOT), "");
            if (!used.add(dest)) dest = "";
            rules.add(new Rule(question.key(), dest, question.required(), "AUTO", null, Map.of()));
        }
        return new Configuration(rules,null,null,null,revision);
    }

    static boolean safeText(String value, int max) {
        return value != null && value.length() <= max && value.chars().noneMatch(c -> c < 32 && c != 9 && c != 10 && c != 13);
    }
    private static boolean present(String value) { return value != null && !value.isBlank(); }

    /** Drafts may be incomplete. This check still bounds all data stored in a draft. */
    static boolean bounded(Configuration config) {
        if (config == null || config.rules() == null || config.rules().size() > 256
            || (config.phoneCountryCode() != null && !safeText(config.phoneCountryCode(), 6))
            || (config.phoneTrunkPrefix() != null && !safeText(config.phoneTrunkPrefix(), 4))) return false;
        int choiceEntries = 0;
        for (Rule rule : config.rules()) {
            if (rule == null || !safeText(rule.source(),255) || !present(rule.source())
                || (rule.destination() != null && !safeText(rule.destination(),100))
                || (rule.transform() != null && !safeText(rule.transform(),20))
                || (rule.defaultValue() != null && !safeText(rule.defaultValue(),10000))) return false;
            if (rule.choices() != null) {
                choiceEntries += rule.choices().size();
                if (choiceEntries > 2048 || rule.choices().entrySet().stream().anyMatch(e ->
                    !present(e.getKey()) || !safeText(e.getKey(),255) || !present(e.getValue()) || !safeText(e.getValue(),255))) return false;
            }
        }
        return true;
    }

    static List<String> validate(Configuration config, Context context) {
        if (!bounded(config)) return List.of("Supply a valid configuration with at most 256 questions and bounded field values.");
        List<String> errors = new ArrayList<>();
        if (present(config.phoneCountryCode()) && !config.phoneCountryCode().matches("\\+[1-9][0-9]{0,2}"))
            errors.add("Use an international calling code such as +27.");
        if (present(config.phoneTrunkPrefix()) && (!present(config.phoneCountryCode()) || !config.phoneTrunkPrefix().matches("[0-9]{1,4}")))
            errors.add("A national trunk prefix requires a calling code and 1 to 4 digits.");
        Set<String> assigned = new HashSet<>(), seen = new HashSet<>(), mapped = new HashSet<>();
        Map<String,Question> questions = new HashMap<>();
        context.questions().forEach(q -> questions.put(q.key(),q));
        for (Rule rule : config.rules()) {
            Question q = questions.get(rule.source());
            if (q == null) { errors.add("Refresh the form. A mapped question is unavailable."); continue; }
            if (!seen.add(q.key())) { errors.add(q.key() + " appears twice."); continue; }
            if (!present(rule.destination()) || "IGNORE".equals(rule.destination())) {
                if (rule.required() && !q.required()) errors.add(q.key() + " is required and needs a destination.");
                continue;
            }
            Destination dest = context.destinations().get(rule.destination());
            if (dest == null) { errors.add(q.key() + " needs an available destination."); continue; }
            mapped.add(q.key());
            if (!assigned.add(dest.key())) errors.add(dest.label() + " is mapped more than once.");
            if (!compatible(rule.transform(), dest.type())) errors.add(q.key() + " has an incompatible transformation.");
            if (!sourceCompatible(q.type(),dest.type()))
                errors.add(q.key() + (dest.type() != FieldType.MULTI_SELECT && multiValued(q.type())
                    ? " needs a multi-select destination." : " has a question type incompatible with this destination."));
            if (rule.choices() != null && !rule.choices().isEmpty()) {
                if (!select(dest.type()) && dest.type() != FieldType.SERVICE) errors.add(q.key() + " does not accept choice translations.");
                else for (String value : rule.choices().values()) {
                    if (dest.type() == FieldType.SERVICE ? service(value,context.services()) == null : !dest.options().contains(value)) {
                        errors.add(q.key() + " has a translation to an unavailable option."); break;
                    }
                }
            }
            if (present(rule.defaultValue())) {
                if (dest.key().equals("contact.email") || dest.key().equals("contact.phone"))
                    errors.add(q.key() + " must use a submitted contact method. Remove the default.");
                else {
                    try { convert(rule, dest, List.of(rule.defaultValue()), config, context.services()); }
                    catch (IllegalArgumentException e) { errors.add(q.key() + " has an invalid default. " + e.getMessage()); }
                }
            }
        }
        for (Question q : context.questions()) {
            if (q.required() && !mapped.contains(q.key())) errors.add(q.key() + " is mandatory and needs a destination.");
        }
        if (!assigned.contains("contact.email") && !assigned.contains("contact.phone")) errors.add("Map a contact email or phone number.");
        if (config.defaultServiceId() == null && !assigned.contains("lead.service")) errors.add("Select a default service or map a service question.");
        if (config.defaultServiceId() != null && service(config.defaultServiceId().toString(),context.services()) == null)
            errors.add("Choose an active workspace service.");
        return errors;
    }

    static Evaluation evaluate(Configuration config, Context context, Map<String,List<String>> answers, UUID serviceOverride) {
        List<String> errors = new ArrayList<>(validate(config,context));
        Map<String,Object> result = new LinkedHashMap<>();
        if (!errors.isEmpty()) return new Evaluation(result, errors, "MAPPING_REQUIRED");
        Set<String> mandatory = new HashSet<>();
        context.questions().stream().filter(Question::required).forEach(q -> mandatory.add(q.key()));
        String category = "INVALID_ANSWER";
        for (Rule rule : config.rules()) {
            Destination dest = context.destinations().get(rule.destination());
            if (dest == null || (dest.type() == FieldType.SERVICE && serviceOverride != null)) continue;
            List<String> values = answers.get(rule.source());
            if (values == null) values = List.of();
            if (values.size() > 256 || values.stream().anyMatch(v -> !safeText(v,10000))) {
                errors.add(rule.source() + " has unsupported answer data."); continue;
            }
            values = values.stream().filter(FormFieldMapping::present).toList();
            if (values.isEmpty() && present(rule.defaultValue())) values = List.of(rule.defaultValue());
            if (values.isEmpty()) {
                if (rule.required() || mandatory.contains(rule.source())) errors.add(rule.source() + " needs an answer.");
                continue;
            }
            try { result.put(dest.key(),convert(rule,dest,values,config,context.services())); }
            catch (IllegalArgumentException e) {
                errors.add(rule.source() + ". " + e.getMessage());
                if (dest.type() == FieldType.SERVICE) category = "SERVICE_REQUIRED";
            }
        }
        UUID selected = serviceOverride != null ? serviceOverride : config.defaultServiceId();
        if (selected != null && (serviceOverride != null || !result.containsKey("lead.service"))) {
            String resolved = service(selected.toString(),context.services());
            if (resolved != null) result.put("lead.service", resolved);
        }
        if (!result.containsKey("lead.service")) { errors.add("Select an active service."); category = "SERVICE_REQUIRED"; }
        if (!result.containsKey("contact.email") && !result.containsKey("contact.phone")) errors.add("Provide a usable contact email or phone number.");
        if (!result.containsKey("contact.fullName")) {
            String name = (Objects.toString(result.get("contact.firstName"),"") + " " + Objects.toString(result.get("contact.lastName"),"")).trim();
            if (name.length() > 200) errors.add("Combined contact name exceeds 200 characters.");
            else if (!name.isEmpty()) result.put("contact.fullName",name);
        }
        return new Evaluation(result, errors, errors.isEmpty() ? null : category);
    }

    private static boolean compatible(String transform, FieldType type) {
        if (!present(transform) || "AUTO".equals(transform)) return true;
        return switch (type) {
            case SHORT_TEXT, LONG_TEXT -> transform.equals("TRIM");
            case SINGLE_SELECT, MULTI_SELECT, SERVICE -> transform.equals("CHOICE");
            case CURRENCY -> transform.equals("DECIMAL");
            default -> transform.equals(type.name());
        };
    }
    private static boolean multiValued(String source) {
        return Set.of("MULTI_SELECT","MULTIPLE_SELECT","MULTISELECT").contains(Objects.toString(source,"").toUpperCase(Locale.ROOT));
    }
    private static boolean sourceCompatible(String source, FieldType type) {
        if (multiValued(source)) return type == FieldType.MULTI_SELECT;
        if (type == FieldType.SHORT_TEXT || type == FieldType.LONG_TEXT) return true;
        return switch (Objects.toString(source,"").toUpperCase(Locale.ROOT)) {
            case "EMAIL","WORK_EMAIL" -> type == FieldType.EMAIL;
            case "PHONE_NUMBER","WORK_PHONE_NUMBER","PHONE" -> type == FieldType.PHONE;
            case "DATE","DATE_OF_BIRTH" -> type == FieldType.DATE;
            case "BOOLEAN" -> type == FieldType.BOOLEAN;
            case "NUMBER","DECIMAL","CURRENCY" -> type == FieldType.NUMBER || type == FieldType.DECIMAL || type == FieldType.CURRENCY;
            default -> true;
        };
    }
    static boolean select(FieldType type) { return type == FieldType.SINGLE_SELECT || type == FieldType.MULTI_SELECT; }
    private static String service(String value, List<ServiceOption> services) {
        return services.stream().filter(s -> s.id().toString().equals(value) || s.name().equalsIgnoreCase(value))
            .map(s -> s.id().toString()).findFirst().orElse(null);
    }

    private static Object convert(Rule rule, Destination dest, List<String> values, Configuration config, List<ServiceOption> services) {
        Map<String,String> choices = rule.choices() == null ? Map.of() : rule.choices();
        List<String> normalized = values.stream().map(String::trim).map(v -> choices.getOrDefault(v,v)).toList();
        if (dest.type() == FieldType.MULTI_SELECT) {
            if (!dest.options().containsAll(normalized)) throw invalid("Choose available options.");
            return normalized;
        }
        if (normalized.size() != 1) throw invalid("Multiple answers need a multi-select destination.");
        String value = normalized.getFirst();
        return switch (dest.type()) {
            case SHORT_TEXT, LONG_TEXT -> {
                int max = switch(dest.key()) {
                    case "contact.postalCode" -> 40;
                    case "lead.title" -> 300;
                    default -> dest.type() == FieldType.LONG_TEXT ? 10000 : 200;
                };
                if (!safeText(value,max)) throw invalid("Text exceeds the destination limit.");
                yield value;
            }
            case EMAIL -> {
                if (value.length() > 320 || !EMAIL.matcher(value).matches()) throw invalid("Provide a valid email address.");
                yield LeadService.email(value);
            }
            case PHONE -> phone(value,config);
            case NUMBER -> {
                if (!value.matches("[+-]?\\d{1,18}")) throw invalid("Provide a whole number of at most 18 digits.");
                yield new BigInteger(value);
            }
            case DECIMAL, CURRENCY -> {
                if (!value.matches("[+-]?\\d{1,18}(\\.\\d{1,8})?")) throw invalid("Provide a decimal number without grouping separators.");
                BigDecimal number = new BigDecimal(value);
                if (dest.type() == FieldType.CURRENCY && (number.scale() > 4 || number.precision()-number.scale() > 15))
                    throw invalid("Use at most 15 integer digits and four decimal places for currency.");
                yield number;
            }
            case BOOLEAN -> switch (value.toLowerCase(Locale.ROOT)) {
                case "true", "yes", "1" -> true;
                case "false", "no", "0" -> false;
                default -> throw invalid("Use yes, no, true, false, 1, or 0.");
            };
            case DATE -> {
                if (!value.matches("\\d{4}-\\d{2}-\\d{2}")) throw invalid("Use a date in YYYY-MM-DD format.");
                try { yield LocalDate.parse(value).toString(); }
                catch (DateTimeParseException e) { throw invalid("Use a valid calendar date."); }
            }
            case SINGLE_SELECT -> {
                if (!dest.options().contains(value)) throw invalid("Choose an available option.");
                yield value;
            }
            case SERVICE -> {
                String id = service(value,services);
                if (id == null) throw invalid("Choose an active workspace service.");
                yield id;
            }
            case MULTI_SELECT -> throw new IllegalStateException();
        };
    }

    private static String phone(String raw, Configuration config) {
        if (raw.length() > 100 || !raw.matches("\\+?[\\d\\s().-]+")) throw invalid("Provide an international phone number.");
        String number = LeadService.phone(raw);
        if (number == null) throw invalid("Provide a phone number.");
        if (number.startsWith("00")) number = "+" + number.substring(2);
        else if (!number.startsWith("+")) {
            if (!present(config.phoneCountryCode())) throw invalid("Provide an international number or configure its calling code.");
            if (present(config.phoneTrunkPrefix()) && number.startsWith(config.phoneTrunkPrefix()))
                number = number.substring(config.phoneTrunkPrefix().length());
            number = config.phoneCountryCode() + number;
        }
        if (!number.matches("\\+[1-9]\\d{6,14}")) throw invalid("Provide a valid international phone number.");
        return number;
    }
    private static IllegalArgumentException invalid(String message) { return new IllegalArgumentException(message); }
    private FormFieldMapping() {}
}
