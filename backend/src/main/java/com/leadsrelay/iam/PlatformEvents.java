package com.leadsrelay.iam;

import io.micrometer.core.instrument.MeterRegistry;
import java.util.*;
import org.springframework.web.context.request.RequestAttributes;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.*;

@Service
class PlatformEvents {
    private final JdbcTemplate db;
    private final MeterRegistry metrics;
    private final IamService iam;
    PlatformEvents(JdbcTemplate db,MeterRegistry metrics,IamService iam) {
        this.db=db; this.metrics=metrics; this.iam=iam;
    }
    private UUID correlation() {
        var request=RequestContextHolder.getRequestAttributes();
        if(request==null) return UUID.randomUUID();
        String key=PlatformEvents.class.getName();
        UUID value=(UUID)request.getAttribute(key,RequestAttributes.SCOPE_REQUEST);
        if(value==null) {
            value=UUID.randomUUID();
            request.setAttribute(key,value,RequestAttributes.SCOPE_REQUEST);
        }
        return value;
    }

    void record(UUID actor,UUID wid,UUID target,String action,String before,String after,String reason) {
        db.update("""
            insert into platform_event(actor,workspace_id,target,action,previous_value,new_value,reason,correlation)
            values(?,?,?,?,?,?,?,?)
            """,actor,wid,target,action,before,after,reason,correlation());
    }
    void failure(String kind) { metrics.counter("leadsrelay.failures","operation",kind).increment(); }

    @Transactional(propagation=Propagation.REQUIRES_NEW)
    public void limit(String key,int maximum) {
        int n=db.queryForObject("""
            insert into request_bucket(bucket,hits) values(?,1)
            on conflict(bucket) do update set
              hits=case when request_bucket.started<now()-interval '15 minutes' then 1 else request_bucket.hits+1 end,
              started=case when request_bucket.started<now()-interval '15 minutes' then now() else request_bucket.started end
            returning hits
            """,Integer.class,iam.hash(key));
        if(n>maximum) throw new ApiException(HttpStatus.TOO_MANY_REQUESTS,"RATE_LIMIT","Too many attempts. Try again in 15 minutes.");
    }
}
