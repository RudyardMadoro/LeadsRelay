package com.leadsrelay.iam;

import static com.leadsrelay.iam.BillingStore.*;
import com.fasterxml.jackson.databind.JsonNode;
import jakarta.validation.constraints.*;
import java.math.BigDecimal;
import java.util.*;
import org.springframework.stereotype.Service;

@Service
class PublicPricing {
    record Choice(@NotBlank @Pattern(regexp="[A-Z][A-Z0-9_]{1,39}") String code, @Positive int version,
                  @NotBlank @Pattern(regexp="[A-Z]{3}") String currency,
                  @NotBlank @Pattern(regexp="MONTHLY|ANNUAL") String cycle) {}
    record Price(BigDecimal monthly, BigDecimal annual, BigDecimal saving) {}
    record Offer(String code,int version,String name,String description,int rank,boolean featured,
                 boolean quoteOnly,Map<String,Price> prices,Map<String,Integer> limits,List<String> features) {}
    record Catalogue(List<String> currencies,List<Offer> plans,int trialDays,String trialName) {}
    private static final String PUBLIC="code<>'LEGACY' and terms->'visible'='true'::jsonb";
    private final BillingStore b;
    PublicPricing(BillingStore b) {this.b=b;}

    Catalogue catalogue() {
        var cfg=b.settings();
        var currencies=new LinkedHashSet<String>();
        cfg.path("currencies").forEach(c->currencies.add(c.asText()));
        var plans=new ArrayList<Offer>();
        var flags=new HashSet<>(b.db.queryForList("select key from feature_catalogue where kind='FLAG'",String.class));
        String trial=null;
        for(var row:b.rows("select code,version,terms from current_offer where "+PUBLIC+" order by (terms->>'rank')::int,code")) {
            var t=row.get("terms");
            var prices=new LinkedHashMap<String,Price>();
            for(String c:currencies) {
                var p=t.path("prices").path(c);
                BigDecimal m=amount(p.get("MONTHLY")),a=amount(p.get("ANNUAL"));
                if(m!=null || a!=null) prices.put(c,new Price(m,a,m==null||a==null?null:
                    m.multiply(BigDecimal.valueOf(12)).subtract(a).max(BigDecimal.ZERO)));
            }
            boolean quote=t.path("prices").isEmpty();
            if(!quote && prices.isEmpty()) continue;
            var limits=new LinkedHashMap<String,Integer>();
            for(String k:List.of("USERS","LEADS","CHANNELS","PIPELINES","RULES")) limits.put(k,t.path("limits").path(k).asInt());
            var features=new ArrayList<String>();
            t.path("features").forEach(f->{if(flags.contains(f.asText())) features.add(f.asText());});
            String code=row.get("code").asText(),name=t.path("name").asText();
            if(code.equals(cfg.path("trial").asText()) && t.path("trialDays").asInt()>0) trial=name;
            plans.add(new Offer(code,row.get("version").asInt(),name,t.path("marketing").asText(t.path("description").asText()),
                t.path("rank").asInt(),t.path("featured").asBoolean(),quote,prices,limits,features));
        }
        return new Catalogue(List.copyOf(currencies),plans,trial==null?0:cfg.path("trialDays").asInt(),trial);
    }
    private BigDecimal amount(JsonNode n) {return n!=null && n.isNumber()?money(n.decimalValue()):null;}
    boolean visible(String code) {
        return b.db.queryForObject("select exists(select from current_offer where code=? and "+PUBLIC+")",Boolean.class,code);
    }
    UUID resolve(Choice choice) {
        if(choice==null) return null;
        return b.db.queryForList("""
            select id from current_offer cross join billing_settings where code=? and version=?
              and jsonb_exists(config->'currencies',?) and jsonb_typeof(terms->'prices'->?->?)='number'
              and
            """+PUBLIC,UUID.class,choice.code,choice.version,choice.currency,choice.currency,choice.cycle)
            .stream().findFirst().orElseThrow(()->conflict("This price or interval is unavailable. Review current pricing or continue without a selection."));
    }

    // Never freeze a quote or change the subscriber's actual trial, currency or access.
    static JsonNode intent(BillingStore b, UUID wid) {
        return b.rows("""
            select v.code,v.terms->>'name' as name,r.intended_currency currency,r.intended_cycle cycle,
              case when r.created_at < now()-interval '30 days' then 'EXPIRED'
                when o.id is null or o.code='LEGACY' or o.terms->>'visible'<>'true'
                  or not jsonb_exists(config->'currencies',r.intended_currency)
                  or o.terms->'prices'->r.intended_currency->r.intended_cycle is null then 'UNAVAILABLE'
                when o.id<>v.id then 'CHANGED' else 'CURRENT' end as state
            from registration r join plan_version v on v.id=r.intended_version
            left join current_offer o on o.code=v.code cross join billing_settings
            where r.workspace_id=? and not exists(select from subscription_history h where h.workspace_id=r.workspace_id
              and h.action in ('TRIAL_CONVERTED','UPGRADED','ACTIVATED') and h.previous is not null)
            """,wid).stream().findFirst().orElse(null);
    }
}
