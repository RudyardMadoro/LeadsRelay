package com.leadsrelay.iam;

import static com.leadsrelay.iam.BillingStore.*;
import java.math.BigDecimal;
import java.util.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.*;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Profile;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

@Component
@Profile("local & !production & !prod")
@ConditionalOnProperty(name="app.billing-demo",havingValue="true")
class BillingDemo implements ApplicationRunner {
    private final BillingStore b;
    private final SubscriptionService subscriptions;
    private final PaymentService payments;
    private final PasswordEncoder encoder;
    @Value("${BILLING_DEMO_PASSWORD:}") String password;
    @Value("${app.outbound-dispatch-enabled:false}") boolean dispatch;
    BillingDemo(BillingStore store,SubscriptionService subscriptions,PaymentService payments,PasswordEncoder encoder) {
        b=store; this.subscriptions=subscriptions; this.payments=payments; this.encoder=encoder;
    }

    @Override @Transactional public void run(ApplicationArguments args) throws Exception {
        if(dispatch || password.length()<16 || !payments.sandbox()) throw new IllegalStateException("Use local sandbox and an explicit billing demo password.");
        if(b.db.update("insert into application_metadata(metadata_key,metadata_value) values('phase16_demo','local') on conflict do nothing")==0) return;
        String hash=encoder.encode(password);
        UUID owner=user("owner",hash);
        for(String scenario:List.of("free","starter","professional","enterprise","trial","expiring","overdue","grace","suspended","near-limit","over-limit","manual")) {
            UUID wid=UUID.randomUUID();
            b.db.update("""
                insert into workspace(id,name,slug,lifecycle,onboarding_step,registered_at,launched_at,activated_at)
                values(?,?,?,'ACTIVE',8,now(),now(),now())
                """,wid,"Billing demo · "+scenario,"billing-"+scenario);
            member(wid,owner,"WORKSPACE_ADMIN");
            b.db.update("update workspace set owner_id=? where id=?",owner,wid);
            b.db.update("insert into workspace_service(workspace_id,name) values(?,'Enquiries')",wid);
            var initial=b.contract(wid,true);
            if(scenario.equals("over-limit")) for(int i=1;i<=5;i++) member(wid,user("rep"+i,hash),"SALES_REPRESENTATIVE");
            boolean trial=Set.of("trial","expiring").contains(scenario);
            String code=switch(scenario) {
                case "free","near-limit","manual" -> "FREE";
                case "enterprise" -> "ENTERPRISE";
                case "trial","expiring","professional" -> "PROFESSIONAL";
                default -> "STARTER";
            };
            var plan=b.offer(code);
            var price=trial?BigDecimal.ZERO:plan.at("/terms/prices/USD/MONTHLY").decimalValue();
            b.db.update("update subscription set plan_id=?,price=? where workspace_id=?",id(plan,"id"),price,wid);
            if(trial) {
                var end=b.now().plusDays(scenario.equals("trial")?14:1);
                b.db.update("update subscription set status='TRIALING',trial_start=now(),trial_end=?,period_end=? where workspace_id=?",end,end,wid);
            }
            b.history(wid,owner,initial,trial?"TRIAL_STARTED":"DEMO","Development fixture");
            if(scenario.equals("near-limit")) b.db.update("insert into usage_counter values(?,date_trunc('month',now() at time zone 'UTC')::date,94)",wid);
            if(Set.of("overdue","grace","suspended").contains(scenario)) {
                var due=b.now().minusDays(scenario.equals("suspended")?10:1);
                b.db.update("update subscription set period_start=?,period_end=? where workspace_id=?",due.minusMonths(1),due,wid);
                subscriptions.advance(wid);
                if(scenario.equals("grace")) subscriptions.advance(wid);
            }
            if(scenario.equals("manual")) {
                var select=new SubscriptionService.Selection(id(b.offer("STARTER"),"id"),"MONTHLY","USD",null,b.contract(wid,false).get("revision").asLong());
                subscriptions.change(wid,owner,select,"Local demo",false,false);
                var i=subscriptions.open(wid);
                payments.submit(wid,owner,new PaymentService.Submission(id(i,"id"),"demo-transfer","Bank transfer",
                    i.get("balance").decimalValue(),"USD",b.now().toLocalDate()),null,false);
            }
        }
    }
    private UUID user(String alias,String hash) {
        return b.db.queryForObject("insert into app_user(email,display_name,password_hash,email_verified_at) values(?,?,?,now()) returning id",
            UUID.class,"billing-"+alias+"@example.test","Billing "+alias,hash);
    }
    private void member(UUID wid,UUID uid,String role) {
        b.db.update("""
            insert into workspace_membership(workspace_id,user_id,role,delegated_permissions)
            values(?,?,?::workspace_role,array['VIEW_SALES_DATA','MANAGE_SALES'])
            """,wid,uid,role);
    }
}
