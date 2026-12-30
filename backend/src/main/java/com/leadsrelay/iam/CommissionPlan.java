package com.leadsrelay.iam;

import java.math.*;
import java.time.*;
import java.util.*;
import static com.leadsrelay.iam.LeadFields.bad;

record CommissionPlan(UUID id,int version,String name,String description,boolean active,LocalDate starts,LocalDate ends,
                      String currency,String model,String attribution,String period,boolean approval,String reopening,
                      Set<UUID> reps,Set<UUID> teams,Set<UUID> services,Set<UUID> pipelines,
                      BigDecimal rate,List<ServiceRate> prices,List<Tier> tiers) {
    record ServiceRate(UUID service,boolean percentage,BigDecimal rate) {}
    record Tier(int first,BigDecimal rate) {}
    record Price(BigDecimal rate,boolean percentage,int ordinal) {}
    record Share(UUID member,BigDecimal percent) {}
    record Closing(BigDecimal deal,String currency,UUID closer,List<Share> shares,String reason,String reference,String notes) {
        Closing {
            if(shares!=null&&shares.stream().anyMatch(Objects::isNull))throw bad("Missing beneficiary.");
            shares=shares==null?List.of():List.copyOf(shares);
            if(reference!=null&&reference.length()>250||notes!=null&&notes.length()>10000||reason!=null&&reason.length()>2000)
                throw bad("Shorten the sales reference or notes.");
            currency=LeadService.blank(currency);
            reason=LeadService.blank(reason);
        }
        static Closing empty(){return new Closing(null,null,null,null,null,null,null);}
        boolean manual(){return closer!=null||!shares.isEmpty();}
    }
    CommissionPlan {
        reps=reps==null?Set.of():Set.copyOf(reps);
        services=services==null?Set.of():Set.copyOf(services);
        teams=teams==null?Set.of():Set.copyOf(teams);
        pipelines=pipelines==null?Set.of():Set.copyOf(pipelines);
        tiers=tiers==null?List.of():List.copyOf(tiers);
        prices=prices==null?List.of():List.copyOf(prices);
    }
    static int scale(String code){
        try {
            int digits=Currency.getInstance(Objects.toString(code,"")).getDefaultFractionDigits();
            if(digits>=0&&digits<=4)return digits;
        }catch(IllegalArgumentException ignored){}
        throw bad("Choose a supported ISO currency.");
    }
    static BigDecimal money(BigDecimal value,String currency){
        if(value==null || value.precision()-value.scale()>18 || value.scale()>100 || value.stripTrailingZeros().scale()>scale(currency))
            throw bad("Check the amount and currency precision.");
        return value.setScale(scale(currency),RoundingMode.UNNECESSARY);
    }
    private void validateRate(BigDecimal value,boolean percent){
        if(value==null||value.signum()<0||value.scale()>6||value.compareTo(new BigDecimal("10000000000000000"))>=0||
                percent&&value.compareTo(BigDecimal.valueOf(100))>0)throw bad("Enter a valid non-negative rate. Percentages cannot exceed 100.");
        if(!percent)money(value,currency);
    }
    void validate() {
        if(LeadService.blank(name)==null||name.length()>160||starts==null||ends!=null&&ends.isBefore(starts)||
            !List.of("OWNER","ORIGINAL","CLOSER","SHARED").contains(Objects.toString(attribution))||
            !List.of("MONTH","QUARTER","YEAR","WEEK").contains(Objects.toString(period))||
            !List.of("REVERSE","KEEP").contains(Objects.toString(reopening)))throw bad("Check plan name, dates, attribution, period and reopening policy.");
        scale(currency);
        switch(Objects.toString(model)){
            case "FIXED","PERCENT" -> validateRate(rate,model.equals("PERCENT"));
            case "SERVICE" -> {
                Set<UUID> seen=new HashSet<>();
                if(prices.isEmpty())throw bad("Add a price for each service.");
                for(var price:prices){
                    if(price.service()==null||!seen.add(price.service()))throw bad("Choose each service once.");
                    validateRate(price.rate(),price.percentage());
                }
                if(!services.isEmpty()&&!services.equals(seen))throw bad("Service eligibility must match the price list.");
            }
            case "TIERED" -> {
                if(tiers.isEmpty()||tiers.getFirst().first()!=1)throw bad("The first tier must start at 1.");
                int last=0;
                for(var t:tiers){
                    if(t.first()<=last)throw bad("Tier starts must increase.");
                    last=t.first();validateRate(t.rate(),false);
                }
            }
            default -> throw bad("Select a commission model.");
        }
    }
    LocalDate startOfPeriod(LocalDate date){
        return switch(period){
            case "WEEK" -> date.with(DayOfWeek.MONDAY);
            case "YEAR" -> date.withDayOfYear(1);
            case "QUARTER" -> date.withDayOfMonth(1).minusMonths((date.getMonthValue()-1)%3);
            default -> date.withDayOfMonth(1);
        };
    }
    Price price(UUID service,int ordinal){
        if(model.equals("SERVICE")){
            var price=prices.stream().filter(p->p.service.equals(service)).findFirst().orElseThrow(()->bad("Missing service price."));
            return new Price(price.rate,price.percentage,0);
        }
        if(model.equals("TIERED")){
            var tier=tiers.stream().filter(t->t.first<=ordinal).reduce((a,b)->b).orElseThrow();
            return new Price(tier.rate,false,ordinal);
        }
        return new Price(rate,model.equals("PERCENT"),0);
    }
    BigDecimal total(Price price,Closing closing) {
        if(!price.percentage)return money(price.rate,currency);
        if(closing.deal==null||!currency.equals(closing.currency))throw bad("This plan requires a final deal value in "+currency+".");
        return closing.deal.multiply(price.rate).movePointLeft(2).setScale(scale(currency),RoundingMode.HALF_UP);
    }
    // Round cumulative entitlements in stable membership order. The last boundary is exactly the total.
    static Map<UUID,BigDecimal> split(List<Share> shares,BigDecimal total) {
        var result=new TreeMap<UUID,BigDecimal>();
        BigDecimal allocated=BigDecimal.ZERO,percent=BigDecimal.ZERO;
        if(shares.size()>100)throw bad("Too many beneficiaries.");
        for(Share share:shares) {
            if(share.member==null||share.percent==null||share.percent.signum()<=0||share.percent.scale()>6||
               result.put(share.member,share.percent)!=null)throw bad("Choose unique beneficiaries with positive percentages.");
        }
        for(var entry:result.entrySet()){
            percent=percent.add(entry.getValue());
            BigDecimal boundary=total.multiply(percent).movePointLeft(2).setScale(total.scale(),RoundingMode.HALF_UP);
            entry.setValue(boundary.subtract(allocated));allocated=boundary;
        }
        if(percent.compareTo(BigDecimal.valueOf(100))!=0)throw bad("Allocations must total exactly 100%.");
        return result;
    }
}
