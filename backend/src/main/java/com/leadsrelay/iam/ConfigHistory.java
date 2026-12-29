package com.leadsrelay.iam;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/** Configuration revisions share the append-only administrative audit trail. */
@Component
class ConfigHistory {
    private final IamService iam;
    private final JdbcTemplate db;
    private final ObjectMapper json;

    ConfigHistory(IamService iam, JdbcTemplate db, ObjectMapper json) {
        this.iam=iam;
        this.db=db;
        this.json=json;
    }

    void record(UUID wid, UUID actor, String type, UUID id, long version, Object before, Object after) {
        var fields=new LinkedHashMap<String,Object>();
        fields.put("version",version);
        fields.put("before",before);
        fields.put("after",after);
        iam.audit(wid,actor,"CONFIGURATION_CHANGED",type,id,fields,null);
    }

    List<Map<String,Object>> history(String token, UUID wid, int offset) {
        iam.require(token,wid,"VIEW_AUDIT");
        return db.query("""
            select e.entity_type,e.entity_id,e.occurred_at,u.display_name,e.changed_fields::text
            from audit_event e left join app_user u on u.id=e.actor_user_id
            where e.workspace_id=? and e.action='CONFIGURATION_CHANGED'
            order by e.occurred_at desc,e.id desc limit 100 offset ?
            """,(r,n)->{
                try {
                    var fields=json.readTree(r.getString(5));
                    return Map.<String,Object>of("type",r.getString(1),"id",r.getObject(2),"occurredAt",r.getObject(3),
                        "actor",Objects.toString(r.getString(4),"System"),"version",fields.path("version"),
                        "before",fields.path("before"),"after",fields.path("after"));
                } catch(JsonProcessingException ex) { throw new IllegalStateException(ex); }
            },wid,Math.max(offset,0));
    }
}
