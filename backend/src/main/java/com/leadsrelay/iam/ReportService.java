package com.leadsrelay.iam;

import java.io.*;
import java.math.*;
import java.nio.charset.StandardCharsets;
import java.sql.*;
import java.time.*;
import java.util.*;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.jdbc.core.*;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.*;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.util.MultiValueMap;
import static com.leadsrelay.iam.LeadFields.bad;

@Service
class ReportService {
    final IamService iam;
    final JdbcTemplate db;
    final NamedParameterJdbcTemplate sql;
    final LeadAccessPolicy access;
    final TransactionTemplate tx;
    ReportService(IamService iam,JdbcTemplate db,LeadAccessPolicy access,TransactionTemplate tx) {
        this.iam=iam;this.db=db;this.sql=new NamedParameterJdbcTemplate(db);this.access=access;this.tx=tx;
    }
    private ReportScope scope(String token,UUID wid,String name,MultiValueMap<String,String> query,boolean export){
        boolean commissions=Set.of("commissions","commission-groups").contains(name);
        var scope=new ReportScope(iam.require(token,wid,null),db,access,query,export,commissions,commissions||iam.enabled(wid,"COMMISSION_REPORTING"));
        if(export) iam.feature(wid,"CSV_EXPORT");
        iam.feature(wid,commissions?"COMMISSION_REPORTING":
            Set.of("overview","leads","channels","pipeline","volume","conversions","outcomes","tasks","services").contains(name)
            ?"BASIC_REPORTING":"ADVANCED_REPORTING");
        return scope;
    }
    private static int number(String value,int fallback,int max) {
        if(value.isEmpty())return fallback;
        try {int n=Integer.parseInt(value); if(n>=0&&n<=max)return n;}catch(NumberFormatException ignored){}
        throw bad("Invalid page or size.");
    }
    private List<String> columns(ReportScope s,ReportSql.Query q) {
        return sql.query(q.rows()+" limit 0",s.args,(ResultSetExtractor<List<String>>)r->{
            List<String> names=new ArrayList<>();
            for(int i=1;i<=r.getMetaData().getColumnCount();i++)names.add(r.getMetaData().getColumnLabel(i));
            return names;
        });
    }
    private String ordered(ReportScope s,ReportSql.Query q,List<String> cols){
        String sort=s.get("sort");
        if(!sort.isEmpty()&&!cols.contains(sort)){
            if(s.export&&Set.of("won_value","average_value","value_in_currency","earned_in_currency","paid","estimated","outstanding_approved","deal","currency","reference","approved").contains(sort))sort="";
            else throw bad("Invalid sort column.");
        }
        String order=sort.isEmpty()?q.order():sort+("desc".equals(s.get("dir"))?" desc":" asc");
        return "select * from ("+q.rows()+") data order by "+order+" nulls last, data";
    }
    @Transactional(readOnly=true,isolation=Isolation.REPEATABLE_READ)
    public Map<String,Object> report(String token,UUID wid,String name,MultiValueMap<String,String> query) {
        var s=scope(token,wid,name,query,false);
        var q=new ReportSql(s).build(name);
        int page=number(s.get("page"),0,100000000),size=Math.max(1,number(s.get("size"),25,100));
        Map<String,Object> result=new LinkedHashMap<>();
        result.put("basis",q.basis());result.put("period",s.dates);result.put("updated",Instant.now());
        result.put("scope",s.own?"Personal":s.team?"Managed teams":"Workspace");
        result.put("records",s.details);result.put("financials",s.money);result.put("commissions",s.includeCommission());
        result.put("leaderboard",s.leaderboard);result.put("settings",s.settings);
        result.put("exportable",iam.enabled(wid,"CSV_EXPORT")&&s.has("EXPORT_DATA")&&(!s.ledger||s.has("COMMISSION_EXPORT")&&s.has("EXPORT_FINANCIALS")));
        var summary=sql.queryForMap(q.summary(),s.args);
        result.put("summary",summary);
        if(name.equals("overview")||"true".equals(s.get("compare"))){
            var prior=new HashMap<>(s.args);
            prior.put("start",s.args.get("prior"));prior.put("end",s.args.get("start"));
            var previous=sql.queryForMap(q.summary(),prior);
            result.put("previous",previous);
            Map<String,BigDecimal> change=new HashMap<>();
            summary.forEach((key,value)->{
                if(value instanceof Number && previous.get(key) instanceof Number old && old.doubleValue()>0) {
                    BigDecimal before=new BigDecimal(old.toString());
                    change.put(key,new BigDecimal(value.toString()).subtract(before).movePointRight(2).divide(before,1,RoundingMode.HALF_UP));
                }
            });
            result.put("change",change);
        }
        if(name.equals("overview"))return result;
        List<String> cols=columns(s,q);
        String sorted=ordered(s,q,cols);
        var rows=sql.queryForList(sorted+" limit "+size+" offset "+((long)page*size),s.args);
        result.put("columns",cols);result.put("rows",rows);
        result.put("total",page==0&&rows.size()<size?(long)rows.size():sql.queryForObject("select count(*) from ("+q.rows()+") grouped",s.args,Long.class));
        return result;
    }

    @Transactional(readOnly=true)
    public List<Map<String,Object>> options(String token,UUID wid,String field,String search) {
        var s=scope(token,wid,"leads",new org.springframework.util.LinkedMultiValueMap<>(),false);
        if(search.length()>200)throw bad("Search text too long.");
        String from=" from report_lead l ";
        String key=switch(field) {
            case "team" -> "l.queue_team_id";case "owner" -> "l.owner_id";case "service" -> "l.service_id";
            case "stage","target" -> "l.stage_id";case "pipeline" -> "l.pipeline_id";
            case "campaignId" -> "l.campaign_id";case "adSet" -> "l.ad_set";
            case "rep","collaborator" -> "a.membership_id";
            case "source","channel","campaign","marketing","ad","form","status","outcome","method" -> "l."+field;
            default -> throw bad("Unknown filter.");};
        String label=switch(field){
            case "owner","team","service","pipeline","stage" -> "l."+field;
            case "target" -> "l.stage";case "rep","collaborator" -> "m.name";default -> key;};
        if(key.startsWith("a."))from+=" join lead_assignment a on a.workspace_id=l.workspace_id and a.lead_id=l.id join report_member m on m.workspace_id=a.workspace_id and m.id=a.membership_id ";
        s.args.put("search","%"+search.strip()+"%");
        String where=s.filters()+(s.own?" and l.owner_id=:me":"")+(s.own&&key.startsWith("a.")?" and a.membership_id=:me":"");
        if(field.equals("collaborator"))where+=" and a.assignment_role='COLLABORATOR' and a.ended_at is null";
        if(field.equals("method")) {
            key="coalesce(l.method,'Unknown')";label=key;
        }
        if(field.equals("target")||field.equals("stage")) {
            key="ps.id";label="concat(sp.name,' / ',ps.name)";
            from+=" join pipeline_stage ps on ps.workspace_id=l.workspace_id and ps.pipeline_id=l.pipeline_id join sales_pipeline sp on sp.workspace_id=ps.workspace_id and sp.id=ps.pipeline_id ";
        }
        return sql.queryForList("select distinct "+key+"::text as value,"+label+" as label"+from+" where "+where+
            " and "+key+" is not null and "+label+"::text ilike :search order by label,value limit 50",s.args);
    }

    static String csv(Object value){
        if(value==null)return "";
        String v=value instanceof Timestamp stamp?stamp.toInstant().toString():value.toString();
        String stripped=v.replaceFirst("^[\\p{Z}\\p{C}\\s]+","");
        if(!(value instanceof Number)&&(!stripped.isEmpty()&&"=+-@＝＋－＠".indexOf(stripped.charAt(0))>=0||v.matches("(?s)^[\\t\\r\\n].*")))v="'"+v;
        return "\""+v.replace("\"","\"\"")+"\"";
    }
    void export(String token,UUID wid,String name,MultiValueMap<String,String> query,HttpServletResponse response) throws IOException {
        var s=scope(token,wid,name,query,true);
        var q=new ReportSql(s).build(name);
        var cols=columns(s,q);
        String sorted=ordered(s,q,cols);
        var filters=new TreeMap<String,Object>();
        query.forEach((k,v)->{if(k.matches("[a-zA-Z]{1,30}"))filters.put(k,v.size());});
        filters.put("start",s.dates.start().toString());filters.put("endExclusive",s.dates.end().toString());
        filters.put("effectiveScope",s.own?"OWN":s.team?"TEAM":"WORKSPACE");
        // Store the applied values for allow-listed non-customer dimensions only.
        for(String key:List.of("team","rep","owner","collaborator","service","stage","pipeline","target","plan","state",
                "metric","interval","basis","bucket","status","outcome","method","channel","source","group","currency","kind","band")){
            if(!s.get(key).isBlank()) filters.put(key,query.get(key).stream().map(value->
                value.matches("[A-Z_]{1,40}|[a-f0-9-]{36}|[0-9-]{1,10}|[a-z_]{1,25}")?value:"[redacted]").toList());
        }
        UUID audit=db.queryForObject("insert into report_export(workspace_id,actor_id,report,filters) values(?,?,?,?::jsonb) returning id",
            UUID.class,wid,s.actor.user().id(),name,encode(filters));
        long[] count={0};boolean complete=false;
        try {
            response.setContentType("text/csv;charset=UTF-8");
            response.setHeader("Cache-Control","no-store");
            response.setHeader("Content-Disposition","attachment; filename=\""+name+"-"+s.dates.start()+"-to-"+s.dates.end().minusDays(1)+".csv\"");
            Writer writer=new BufferedWriter(new OutputStreamWriter(response.getOutputStream(),StandardCharsets.UTF_8));
            writer.write("\ufeff"+String.join(",",cols.stream().map(c->csv(c.replace('_',' '))).toList())+"\r\n");
            tx.executeWithoutResult(status->sql.execute(sorted,s.args,(PreparedStatementCallback<Void>)ps->{
                ps.setFetchSize(500);
                try(ResultSet rows=ps.executeQuery()){
                    while(rows.next()){
                        for(int i=1;i<=cols.size();i++){
                            if(i>1)writer.write(",");
                            writer.write(csv(rows.getObject(i)));
                        }
                        writer.write("\r\n");count[0]++;
                    }
                } catch(IOException ex){throw new UncheckedIOException(ex);}
                return null;
            }));
            writer.flush();complete=true;
        } finally {
            db.update("update report_export set completed_at=clock_timestamp(),records=?,status=? where id=?",count[0],complete?"COMPLETED":"FAILED",audit);
        }
    }
    private String encode(Object data){
        try{return new com.fasterxml.jackson.databind.ObjectMapper().writeValueAsString(data);}
        catch(IOException ex){throw new IllegalStateException(ex);}
    }
}
