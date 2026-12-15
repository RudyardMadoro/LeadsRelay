package com.leadsrelay.iam;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.util.*;
import org.junit.jupiter.api.Test;
import static com.leadsrelay.iam.FormFieldMapping.*;
import static org.assertj.core.api.Assertions.assertThat;

class FormFieldMappingTests {
    private final UUID serviceId = UUID.randomUUID();
    private final List<ServiceOption> services = List.of(new ServiceOption(serviceId,"Consultation"));
    private final List<Question> questions = new ArrayList<>();
    private final List<Rule> rules = new ArrayList<>();
    private final Map<String,Destination> destinations = new LinkedHashMap<>();
    private final Map<String,List<String>> answers = new LinkedHashMap<>();

    FormFieldMappingTests() {
        standardDestinations().forEach(d -> destinations.put(d.key(),d));
        map("email","contact.email","EMAIL",true," A.User@EXAMPLE.test ");
    }
    private void map(String source,String destination,String transform,boolean required,String... values) {
        questions.add(new Question(source,source,"CUSTOM",required,List.of()));
        rules.add(new Rule(source,destination,required,transform,null,Map.of()));
        answers.put(source,List.of(values));
    }
    private void custom(String key,FieldType type,String... options) {
        destinations.put(key,new Destination(key,key,type,List.of(options)));
    }
    private Context context() { return new Context(questions,destinations,services); }
    private Configuration cfg() { return new Configuration(rules,serviceId,"+27","0",0); }
    private Evaluation run() { return evaluate(cfg(),context(),answers,null); }

    @Test void normalizesContactMethodsCombinesNamesAndResolvesService() {
        map("given","contact.firstName","AUTO",false," Jane ");
        map("family","contact.lastName","TRIM",false," Example");
        map("phone","contact.phone","PHONE",false,"(082) 555 0101");
        map("choice","lead.service","CHOICE",true,"External consultation");
        rules.set(4,new Rule("choice","lead.service",true,"CHOICE",null,Map.of("External consultation","Consultation")));
        Evaluation result = run();
        assertThat(result.errors()).isEmpty();
        assertThat(result.values()).containsEntry("contact.email","a.user@example.test")
            .containsEntry("contact.phone","+27825550101").containsEntry("contact.fullName","Jane Example")
            .containsEntry("lead.service",serviceId.toString());
    }

    @Test void decimalDateNumberCurrencyAndMultiSelectRemainTyped() {
        custom("custom.quantity",FieldType.NUMBER);
        custom("custom.ratio",FieldType.DECIMAL);
        custom("custom.start",FieldType.DATE);
        custom("custom.accept",FieldType.BOOLEAN);
        custom("custom.options",FieldType.MULTI_SELECT,"Red","Blue");
        map("quantity","custom.quantity","NUMBER",true,"123");
        map("ratio","custom.ratio","DECIMAL",false,"0.125");
        map("start","custom.start","DATE",false,"2028-02-29");
        map("accept","custom.accept","BOOLEAN",false,"no");
        map("colours","custom.options","CHOICE",true,"rouge","bleu");
        rules.set(5,new Rule("colours","custom.options",true,"CHOICE",null,Map.of("rouge","Red","bleu","Blue")));
        map("budget","lead.budget","DECIMAL",false,"12.3450");
        assertThat(run().values()).containsEntry("custom.quantity",new BigInteger("123"))
            .containsEntry("custom.ratio",new BigDecimal("0.125")).containsEntry("custom.start","2028-02-29")
            .containsEntry("custom.accept",false).containsEntry("custom.options",List.of("Red","Blue"))
            .containsEntry("lead.budget",new BigDecimal("12.3450"));
        assertThat(run().errors()).isEmpty();
    }

    @Test void invalidValuesAndMultiValuedScalarsEnterReviewWithoutEchoingPersonalData() {
        custom("custom.date",FieldType.DATE);
        map("phone","contact.phone","PHONE",false,"secret invalid phone");
        map("date","custom.date","DATE",false,"2027-02-29");
        map("amount","lead.budget","DECIMAL",false,"1.99999");
        map("multiple","lead.title","TRIM",false,"one","two");
        var result = run();
        assertThat(result.reviewCategory()).isEqualTo("INVALID_ANSWER");
        assertThat(result.errors()).hasSize(4).noneMatch(e -> e.contains("secret") || e.contains("2027"));
        assertThat(result.values()).doesNotContainKeys("contact.phone","custom.date","lead.budget","lead.title");
    }

    @Test void requiresMandatoryMappingAndAnswerButAppliesConfiguredDefault() {
        questions.add(new Question("enquiry","Your question","CUSTOM",true,List.of()));
        assertThat(validate(cfg(),context())).anyMatch(e -> e.contains("enquiry") && e.contains("mandatory"));
        rules.add(new Rule("enquiry","lead.enquiry",true,"TRIM",null,Map.of()));
        assertThat(run().errors()).contains("enquiry needs an answer.");
        rules.set(1,new Rule("enquiry","lead.enquiry",true,"TRIM"," Request information ",Map.of()));
        assertThat(run().values()).containsEntry("lead.enquiry","Request information");
        assertThat(run().errors()).isEmpty();
    }

    @Test void rejectsConflictsIncompatibleDestinationsStaleFieldsAndArbitraryTransforms() {
        map("email2","contact.email","AUTO",false,"other@example.test");
        map("budget","lead.budget","FUNCTION",false);
        map("deleted","custom.missing","AUTO",false);
        questions.add(new Question("multi","Options","MULTI_SELECT",false,List.of()));
        rules.add(new Rule("multi","lead.title",false,"TRIM",null,Map.of()));
        var errors = validate(cfg(),context());
        assertThat(errors).anyMatch(e -> e.contains("more than once")).anyMatch(e -> e.contains("incompatible"))
            .anyMatch(e -> e.contains("available destination")).anyMatch(e -> e.contains("multi-select"));
    }

    @Test void callingCodeAndTrunkPrefixAreExplicit() {
        map("tel","contact.phone","AUTO",false,"06 12345678");
        var italy = new Configuration(rules,serviceId,"+39",null,null);
        assertThat(evaluate(italy,context(),answers,null).values()).containsEntry("contact.phone","+390612345678");
        var internationalOnly = new Configuration(rules,serviceId,null,null,null);
        assertThat(evaluate(internationalOnly,context(),answers,null).errors()).anyMatch(e -> e.contains("calling code"));
        answers.put("tel",List.of("0039 06 12345678"));
        assertThat(evaluate(internationalOnly,context(),answers,null).values()).containsEntry("contact.phone","+390612345678");
    }

    @Test void rejectsUnavailableServicesAndChoicesAndSupportsExplicitServiceResolution() {
        custom("custom.choice",FieldType.SINGLE_SELECT,"Small","Large");
        map("size","custom.choice","CHOICE",false,"Medium");
        map("service","lead.service","CHOICE",false,"Unknown");
        assertThat(run().errors()).hasSize(2);
        answers.put("size",List.of("Large"));
        var resolved = evaluate(cfg(),context(),answers,serviceId);
        assertThat(resolved.errors()).isEmpty();
        assertThat(resolved.values()).containsEntry("lead.service",serviceId.toString());
        assertThat(evaluate(cfg(),context(),answers,UUID.randomUUID()).errors()).contains("Select an active service.");
    }

    @Test void suggestionsUseProviderKeysAndTypesWithUniqueDestinations() {
        List<Question> items = List.of(new Question("email","Translated label","CUSTOM",true,List.of()),
            new Question("arbitrary","Email","PHONE_NUMBER",false,List.of()),
            new Question("other","Phone","CUSTOM",false,List.of()));
        assertThat(suggest(items,3).rules()).extracting(Rule::destination).containsExactly("contact.email","contact.phone","");
    }

    @Test void fixedContactDefaultsCannotCreateOrMatchAnIdentity() {
        map("phone","contact.phone","PHONE",false);
        rules.set(0,new Rule("email","contact.email",false,"EMAIL","fallback@example.test",Map.of()));
        rules.set(1,new Rule("phone","contact.phone",false,"PHONE","+12025550124",Map.of()));
        answers.clear();
        assertThat(validate(cfg(),context())).contains(
            "email must use a submitted contact method. Remove the default.",
            "phone must use a submitted contact method. Remove the default.");
        assertThat(run().reviewCategory()).isEqualTo("MAPPING_REQUIRED");
        assertThat(run().values()).isEmpty();
    }
}
