package com.leadsrelay.iam;
import java.time.Instant;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
@Component class ReminderJob{
 private final JdbcTemplate db; private final WorkService work;
 ReminderJob(JdbcTemplate db,WorkService work){this.db=db;this.work=work;}
 @Scheduled(fixedDelayString="${app.reminder-delay-ms:60000}") void run(){for(var wid:db.query("select id from workspace where lifecycle='ACTIVE'",(r,n)->r.getObject(1,java.util.UUID.class)))work.process(wid,Instant.now());}
}
