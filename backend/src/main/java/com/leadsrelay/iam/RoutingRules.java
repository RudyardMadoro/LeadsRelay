package com.leadsrelay.iam;

import static org.springframework.http.HttpStatus.BAD_REQUEST;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.*;
import java.util.function.Function;

/** Closed routing language. Both the simulator and intake stop at the first matching rule. */
final class RoutingRules {
    private RoutingRules() {}

    enum Strategy { DIRECT, TEAM_QUEUE, ROUND_ROBIN, UNASSIGNED }
    enum Mode { ALL, ANY }
    enum Operator { EQUALS, NOT_EQUALS, CONTAINS, STARTS_WITH, IN, NOT_IN, GT, LT, BETWEEN, EMPTY, NOT_EMPTY }
    enum Type {
        TEXT, SELECT, MULTI_SELECT, DATE, NUMBER, BOOLEAN;
        Set<Operator> operators() {
            var ops = EnumSet.of(Operator.EQUALS, Operator.NOT_EQUALS, Operator.EMPTY, Operator.NOT_EMPTY);
            if (this != BOOLEAN) ops.addAll(List.of(Operator.IN,Operator.NOT_IN));
            if (this == TEXT) ops.addAll(List.of(Operator.CONTAINS,Operator.STARTS_WITH));
            if (this == MULTI_SELECT) ops.add(Operator.CONTAINS);
            if (this == NUMBER || this == DATE) ops.addAll(List.of(Operator.GT,Operator.LT,Operator.BETWEEN));
            return ops;
        }
        static Type custom(String type) {
            return switch (type) {
                case "NUMBER","DECIMAL","CURRENCY" -> NUMBER;
                case "DATE" -> DATE;
                case "SINGLE_SELECT" -> SELECT;
                case "MULTI_SELECT" -> MULTI_SELECT;
                case "BOOLEAN" -> BOOLEAN;
                default -> TEXT;
            };
        }
        int compare(String a,String b) {
            return switch (this) {
                case NUMBER -> new BigDecimal(a).compareTo(new BigDecimal(b));
                case DATE -> LocalDate.parse(a).compareTo(LocalDate.parse(b));
                case BOOLEAN -> {
                    if (!("true".equals(a) || "false".equals(a))) throw new IllegalArgumentException();
                    yield a.compareTo(b);
                }
                case SELECT, MULTI_SELECT -> a.compareTo(b);
                case TEXT -> a.compareToIgnoreCase(b);
            };
        }
    }

    record Option(String id,String name) {}
    record Field(String field,String label,Type type,Set<Operator> operators,List<Option> options,
                 @com.fasterxml.jackson.annotation.JsonIgnore LeadFields.Field definition) {
        Field(String key,String label,Type type,List<Option> options) {
            this(key,label,type,type.operators(),options,null);
        }
        void validate(List<String> values) {
            for (String value:values) {
                if (value==null || value.isBlank() || value.length()>1000 || value.indexOf(0)>=0)
                    throw invalid("Supply a valid value for "+label+".");
                if ((type==Type.SELECT || type==Type.MULTI_SELECT) && options.stream().noneMatch(o->o.id.equals(value)))
                    throw invalid("Choose an available option for "+label+".");
                try { type.compare(value,value); }
                catch (IllegalArgumentException | DateTimeParseException e) { throw invalid("Invalid value for "+label+"."); }
            }
        }
    }
    record Condition(String field,Operator operator,List<String> values) {
        void validate(Map<String,Field> fields) {
            Field f=fields.get(field);
            if (f==null || operator==null || !f.operators.contains(operator) || values==null)
                throw invalid("Choose a supported field and operator.");
            boolean valid=switch (operator) {
                case EMPTY, NOT_EMPTY -> values.isEmpty();
                case IN, NOT_IN -> !values.isEmpty() && values.size()<=100;
                case BETWEEN -> values.size()==2;
                default -> values.size()==1;
            };
            if (!valid) throw invalid("Check the number of values for "+f.label+".");
            f.validate(values);
            if (operator==Operator.BETWEEN && f.type.compare(values.getFirst(),values.getLast())>0)
                throw invalid("Enter the lower bound first.");
        }
        boolean matches(Value value) {
            if (value!=null && !value.valid) return false;
            if (value==null || value.items.isEmpty()) return operator==Operator.EMPTY;
            Type type=value.type;
            try {
                // Invalid values fail closed, including negative and non-empty predicates.
                for (String item:value.items) type.compare(item,item);
                return switch (operator) {
                    case EMPTY -> false;
                    case NOT_EMPTY -> true;
                    case EQUALS, IN, NOT_EQUALS, NOT_IN -> {
                        boolean any=value.items.stream().anyMatch(item->values.stream().anyMatch(v->type.compare(item,v)==0));
                        yield (operator==Operator.NOT_IN || operator==Operator.NOT_EQUALS) ? !any : any;
                    }
                    case CONTAINS -> type==Type.MULTI_SELECT ? value.items.contains(values.getFirst())
                        : value.items.getFirst().toLowerCase(Locale.ROOT).contains(values.getFirst().toLowerCase(Locale.ROOT));
                    case STARTS_WITH -> value.items.getFirst().toLowerCase(Locale.ROOT).startsWith(values.getFirst().toLowerCase(Locale.ROOT));
                    case GT -> type.compare(value.items.getFirst(),values.getFirst())>0;
                    case LT -> type.compare(value.items.getFirst(),values.getFirst())<0;
                    case BETWEEN -> type.compare(value.items.getFirst(),values.getFirst())>=0
                        && type.compare(value.items.getFirst(),values.getLast())<=0;
                };
            } catch (IllegalArgumentException | DateTimeParseException e) { return false; }
        }
    }
    record Value(Type type,List<String> items,boolean valid) {
        Value(Type type,List<String> items) { this(type,items,true); }
    }
    record Rule(UUID id,long version,String name,String description,int priority,boolean enabled,boolean archived,
                Mode mode,List<Condition> conditions,Strategy strategy,UUID teamId,UUID membershipId,List<UUID> pool,
                UUID fallbackTeamId,Instant updatedAt,Instant createdAt,String createdBy,String updatedBy) {
        Rule revision(Rule old,int position,String actor) {
            Instant now=Instant.now();
            return new Rule(old==null?UUID.randomUUID():old.id,old==null?1:old.version+1,name.strip(),description,
                position,enabled && !archived,archived,mode,conditions,strategy,teamId,membershipId,
                pool==null?List.of():pool,fallbackTeamId,now,old==null?now:old.createdAt,old==null?actor:old.createdBy,actor);
        }
        Rule deactivate(boolean archive) {
            return new Rule(id,version,name,description,priority,false,archive,mode,conditions,strategy,teamId,membershipId,
                pool,fallbackTeamId,updatedAt,createdAt,createdBy,updatedBy);
        }
        String poolKey() { return teamId==null?"rule:"+id:"team:"+teamId; }
    }
    record Version(UUID id,long version) {}
    record Check(String field,boolean matched) {}
    record Evaluation(String name,boolean matched,List<Check> conditions) {}
    record Match(Rule rule,List<Evaluation> evaluated) {}
    static Match first(List<Rule> rules,Function<String,Value> input) {
        List<Evaluation> evaluated=new ArrayList<>();
        for (Rule rule:rules) {
            if (!rule.enabled || rule.archived) continue;
            var checks=rule.conditions.stream().map(c->new Check(c.field,c.matches(input.apply(c.field)))).toList();
            boolean matched=checks.isEmpty() || (rule.mode==Mode.ALL ? checks.stream().allMatch(Check::matched)
                : checks.stream().anyMatch(Check::matched));
            evaluated.add(new Evaluation(rule.name,matched,checks));
            if (matched) return new Match(rule,evaluated);
        }
        return new Match(null,evaluated);
    }
    static ApiException invalid(String message) { return new ApiException(BAD_REQUEST,"VALIDATION_FAILED",message); }
}
