package com.leadsrelay.iam;

import java.util.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mail.javamail.*;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.util.HtmlUtils;

@Component
class NotificationWorker {
    private final JdbcTemplate db;
    private final TransactionTemplate tx;
    private final IamService iam;
    private final JavaMailSender sender;
    private final PlatformEvents events;
    private final RegistrationCodes codes;
    @Value("${app.mail-from}") String from;
    @Value("${app.allowed-origin}") String base;
    @Value("${app.mail-worker:true}") boolean enabled;
    NotificationWorker(JdbcTemplate db,TransactionTemplate tx,IamService iam,JavaMailSender sender,PlatformEvents events,RegistrationCodes codes) {
        this.db=db; this.tx=tx; this.iam=iam; this.sender=sender; this.events=events;
        this.codes=codes;
    }

    @Scheduled(fixedDelay=3000)
    void poll() {
        if(!enabled) return;
        for(int i=0;i<10;i++) if(!Boolean.TRUE.equals(tx.execute(status->deliver()))) break;
    }

    @Scheduled(fixedDelay=3600000,initialDelay=60000)
    void cleanup() {
        if(!enabled) return;
        db.update("delete from registration where workspace_id is null and expires_at<now()");
        db.update("delete from request_bucket where started<now()-interval '1 day'");
    }

    // Outbox contains references only. Generate and hash a fresh secret at dispatch time.
    boolean deliver() {
        var jobs=db.queryForList("""
            select n.* from notification n where n.finished_at is null and n.due_at<=now() and n.attempts<8
              and (n.kind<>'INVITE' or not exists(select from workspace w where w.id=n.workspace_id and w.lifecycle='PENDING_APPROVAL'))
            order by (n.kind='BILLING'),n.created_at limit 1 for update skip locked
            """);
        if(jobs.isEmpty()) return false;
        var job=jobs.getFirst();
        Object id=job.get("id");
        Message message=prepare(job);
        if(message!=null) {
            try { send(message); }
            catch(Exception e) {
                events.failure("email");
                db.update("update notification set attempts=attempts+1,due_at=now()+interval '30 seconds'*power(2,attempts) where id=?",id);
                return true;
            }
        }
        db.update("update notification set finished_at=now() where id=?",id);
        return true;
    }

    record Message(String email,String name,String business,String subject,String body,String link,String action,String code) {}
    private Message prepare(Map<String,Object> job) {
        String kind=(String)job.get("kind");
        String token=iam.randomToken();
        if(kind.equals("WEBSITE")) {
            return db.query("select details->>'email',kind from marketing_enquiry where id=?",
                (r,n)->new Message(r.getString(1),"there","LeadsRelay","We received your request",
                    r.getString(2).equals("DEMO")?"Your demo request has been received. The appointment is not confirmed yet.":
                    "Thank you for contacting sales. We received your enquiry.","/privacy","Privacy policy",null),
                job.get("enquiry_id")).stream().findFirst().orElse(null);
        }
        if(kind.equals("VERIFY")) {
            String hash=iam.hash(token);
            var rows=db.queryForList("""
                update registration set token_hash=?,valid_until=least(expires_at,now()+interval '1 minute'*
                  (select verify_minutes from platform_policy))
                where id=? and workspace_id is null and password_hash is not null and expires_at>now()
                returning email,full_name,profile->>'name' business,
                  to_char(valid_until at time zone 'UTC','DD Mon YYYY HH24:MI') as deadline
                """,hash,job.get("registration_id"));
            if(rows.isEmpty()) return null;
            var r=rows.getFirst();
            return new Message((String)r.get("email"),(String)r.get("full_name"),(String)r.get("business"),
                "Verify your email","Confirm your registration by "+r.get("deadline")+" UTC. If you did not start this registration, ignore this email.",
                "/verify#"+token,"Verify email",codes.enabled()?codes.issue(hash):null);
        }
        if(kind.equals("INVITE")) {
            var rows=db.queryForList("""
                update invitation i set token_hash=? from workspace w where i.id=? and w.id=i.workspace_id
                  and w.lifecycle in ('ACTIVE','ONBOARDING') and i.revoked_at is null and i.accepted_at is null and i.expires_at>now()
                returning i.email,i.full_name,i.role::text,w.name,i.expires_at
                """,iam.hash(token),job.get("invitation_id"));
            if(rows.isEmpty()) return null;
            var r=rows.getFirst();
            return new Message((String)r.get("email"),(String)r.get("full_name"),(String)r.get("name"),
                "Join your team","You are invited as "+r.get("role").toString().replace('_',' ')+". Accept by "+r.get("expires_at")+".",
                "/join#"+token,"Review invitation",null);
        }
        if(kind.equals("BILLING")) {
            var admins=db.queryForList("""
                select w.name,u.email,u.display_name from workspace w
                join workspace_membership m on m.workspace_id=w.id and m.role='WORKSPACE_ADMIN' and m.status='ACTIVE'
                join app_user u on u.id=m.user_id and u.suspended_at is null
                where w.id=? order by (u.id=w.owner_id) desc nulls last,m.created_at,m.id limit 1
                """,job.get("workspace_id"));
            if(admins.isEmpty()) return null;
            var admin=admins.getFirst();
            return new Message((String)admin.get("email"),(String)admin.get("display_name"),
                (String)admin.get("name"),"Billing and subscription update",(String)job.get("message"),"/billing","Review billing",null);
        }
        var rows=db.queryForList("""
            select w.name,u.email,u.display_name from workspace w join app_user u on u.id=w.owner_id where w.id=?
            """,job.get("workspace_id"));
        if(rows.isEmpty()) return null;
        var r=rows.getFirst();
        String title=switch(kind) {
            case "WELCOME" -> "Welcome to LeadsRelay";
            case "PENDING_APPROVAL" -> "Your business is awaiting approval";
            case "APPROVED" -> "Your business has been approved";
            case "SUSPENDED" -> "Your business has been suspended";
            case "DEACTIVATED" -> "Your business has been deactivated";
            case "ACTIVE" -> "Your business has been reactivated";
            default -> throw new IllegalStateException("Unknown notification");
        };
        return new Message((String)r.get("email"),(String)r.get("display_name"),(String)r.get("name"),
            title,"Sign in to check your workspace status. Contact support if you need help.","/login","Sign in",null);
    }
    private void send(Message m) throws Exception {
        var mail=sender.createMimeMessage();
        var h=new MimeMessageHelper(mail,true,"UTF-8");
        h.setFrom(from); h.setTo(m.email); h.setSubject("LeadsRelay | "+m.subject);
        String support=db.queryForObject("select support from platform_policy",String.class);
        String url=base+m.link;
        String intro="Hello "+Objects.toString(m.name,"there")+",\n\n"+m.business+"\n"+m.body;
        String instructions="Enter this code in step 3 on the device where you started registration, or use the link below. Never share your code.";
        String text=m.code==null?"":"\n\nVerification code: "+m.code+"\n"+instructions+"\n";
        String html=m.code==null?"":"<p>Verification code<br><strong style='font-size:28px;letter-spacing:4px'>"+
            m.code+"</strong></p><p>"+instructions+"</p>";
        h.setText(m.subject+"\n"+intro+text+"\n"+url+"\nSupport: "+support,
            "<section style='font:16px Arial;color:#173754'><strong>LeadsRelay</strong><h2>"+m.subject+"</h2><p>"+
            HtmlUtils.htmlEscape(intro).replace("\n","<br>")+"</p>"+html+"<a style='background:#1565df;color:white;padding:12px;display:inline-block' href='"+
            HtmlUtils.htmlEscape(url)+"'>"+m.action+"</a><p>Support: "+HtmlUtils.htmlEscape(support)+"</p></section>");
        sender.send(mail);
    }
}
