package com.leadsrelay.iam;

import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import java.util.*;
import org.springframework.stereotype.Service;

@Service
class MarketingAttribution {
    static final String PATH="/(?:(?:product|about|faq|contact|book-demo|pricing|privacy|terms|cookies|register)|(?:features|integrations|solutions)(?:/[a-z-]{1,40})?)?";
    private static final String TAG="[\\p{L}\\p{N} _+.-]{0,80}";
    record Touch(@NotNull @Pattern(regexp=PATH) String landing, @Size(max=120) @Pattern(regexp="[a-zA-Z0-9.-]*") String referrer,
                 @Pattern(regexp=TAG) String source,@Pattern(regexp=TAG) String medium,@Pattern(regexp=TAG) String campaign,
                 @Pattern(regexp=TAG) String content,@Pattern(regexp=TAG) String term) {}
    record Attribution(@NotNull @Valid Touch first,@NotNull @Valid Touch last,@AssertTrue boolean analytics) {}
    record Visit(@NotNull UUID id,@NotNull UUID visitor,@NotBlank @Pattern(regexp=PATH) String page,
                 @Pattern(regexp="[A-Z][A-Z0-9_]{1,39}") String plan,@Valid @NotNull Attribution attribution) {}
    private final BillingStore b;
    MarketingAttribution(BillingStore b){this.b=b;}
    String accepted(Attribution data) {
        if(data==null || !b.db.queryForObject("select analytics from marketing_settings",Boolean.class)) return null;
        return b.json.valueToTree(data).toString();
    }
    void record(Visit input) {
        String attribution=accepted(input.attribution);
        if(attribution==null) return;
        b.db.update("""
            insert into marketing_visit(id,visitor,event,page,plan_code,attribution) values(?,?,?,?,?,?::jsonb)
            on conflict(id) do nothing
            """,input.id,input.visitor,input.plan!=null?"PLAN_SELECTED":input.page.equals("/pricing")?"PRICING_VIEWED":"PAGE_VIEW",
            input.page,input.plan,attribution);
    }
}
