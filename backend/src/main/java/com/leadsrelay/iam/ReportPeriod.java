package com.leadsrelay.iam;

import java.time.*;
import java.time.temporal.*;
import java.util.Map;
import static com.leadsrelay.iam.LeadFields.bad;

/** Calendar boundaries are converted separately because some local days have 23 or 25 hours. */
record ReportPeriod(LocalDate start, LocalDate end, ZoneId zone) {
    static ReportPeriod of(Map<String,String> q, ZoneId zone, LocalDate today) {
        String period=q.getOrDefault("period","month");
        LocalDate month=today.withDayOfMonth(1);
        LocalDate start=switch(period) {
            case "today","yesterday" -> today;
            case "week","lastWeek" -> today.with(DayOfWeek.MONDAY);
            case "month","lastMonth" -> month;
            case "quarter","lastQuarter" -> month.minusMonths((today.getMonthValue()-1)%3);
            case "year","lastYear" -> today.withDayOfYear(1);
            case "custom" -> date(q.get("from"));
            default -> throw bad("Choose a reporting period.");
        };
        Period step=switch(period) {
            case "today","yesterday" -> Period.ofDays(1);
            case "week","lastWeek" -> Period.ofDays(7);
            case "month","lastMonth" -> Period.ofMonths(1);
            case "quarter","lastQuarter" -> Period.ofMonths(3);
            case "year","lastYear" -> Period.ofYears(1);
            default -> Period.ZERO;
        };
        if(period.startsWith("last")||period.equals("yesterday")) start=start.minus(step);
        LocalDate end=period.equals("custom")?date(q.get("to")).plusDays(1):start.plus(step);
        if(!end.isAfter(start)) throw bad("End date must be on or after start date.");
        return new ReportPeriod(start,end,zone);
    }
    static LocalDate date(String value) {
        try { return LocalDate.parse(value==null?"":value); }
        catch(DateTimeException ex) { throw bad("Enter dates in YYYY-MM-DD format."); }
    }
    OffsetDateTime at(LocalDate date) {return date.atStartOfDay(zone).toOffsetDateTime();}
    ReportPeriod previous() {
        LocalDate prior=start.minusDays(ChronoUnit.DAYS.between(start,end));
        if(start.getDayOfMonth()==1 && end.getDayOfMonth()==1)
            prior=start.minusMonths(ChronoUnit.MONTHS.between(start,end));
        return new ReportPeriod(prior,start,zone);
    }
}
