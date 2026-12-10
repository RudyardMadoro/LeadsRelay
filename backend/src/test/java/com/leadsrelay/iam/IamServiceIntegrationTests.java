package com.leadsrelay.iam;

import static org.assertj.core.api.Assertions.*;

import java.util.*;
import java.util.concurrent.*;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

@Testcontainers
@SpringBootTest
class IamServiceIntegrationTests {
    @Container static final PostgreSQLContainer<?> POSTGRES=new PostgreSQLContainer<>("postgres:17.7-alpine");
    @DynamicPropertySource static void properties(DynamicPropertyRegistry r){r.add("spring.datasource.url",POSTGRES::getJdbcUrl);r.add("spring.datasource.username",POSTGRES::getUsername);r.add("spring.datasource.password",POSTGRES::getPassword);r.add("app.bootstrap-secret",()->"test-bootstrap");}
    @Autowired IamService iam;
    @Autowired JdbcTemplate db;

    @Test void isolatesWorkspacesAndRechecksSuspensionWithExistingSession(){
        String password="correct horse battery staple";
        var a=iam.bootstrap("test-bootstrap","Alpha","alpha","admin@example.test","Admin",password);
        var b=iam.bootstrap("test-bootstrap","Beta","beta","admin@example.test","Admin",password);
        var c=iam.bootstrap("test-bootstrap","Gamma","gamma","rep@example.test","Rep",password);
        UUID alpha=(UUID)a.get("workspaceId"), beta=(UUID)b.get("workspaceId"), gamma=(UUID)c.get("workspaceId");
        String admin=iam.login("admin@example.test",password).value(); String rep=iam.login("rep@example.test",password).value();
        assertThat(((List<?>)iam.me(admin).get("memberships"))).hasSize(2);
        iam.switchWorkspace(admin,beta); assertThat(iam.me(admin).get("activeWorkspaceId")).isEqualTo(beta);
        iam.createTeam(admin,alpha,"North");
        assertThatThrownBy(()->iam.teams(rep,alpha)).isInstanceOf(ApiException.class).extracting("status").isEqualTo(org.springframework.http.HttpStatus.NOT_FOUND);

        var invitation=iam.invite(admin,alpha,"rep@example.test","SALES_REPRESENTATIVE",Set.of(),List.of());
        var accepted=iam.accept(rep,(String)invitation.get("token")); UUID membership=(UUID)accepted.get("membershipId");
        assertThatThrownBy(()->iam.accept(rep,(String)invitation.get("token"))).isInstanceOf(ApiException.class);
        iam.membershipState(admin,alpha,membership,true,"Leave");
        assertThatThrownBy(()->iam.switchWorkspace(rep,alpha)).isInstanceOf(ApiException.class).extracting("status").isEqualTo(org.springframework.http.HttpStatus.NOT_FOUND);
        iam.switchWorkspace(rep,gamma);
        iam.membershipState(admin,alpha,membership,false,"Returned"); iam.switchWorkspace(rep,alpha);
        assertThat(iam.audit(admin,alpha,100,0)).extracting(e->e.get("action")).contains("INVITATION_ISSUED","MEMBERSHIP_ACTIVATED","MEMBERSHIP_SUSPENDED","MEMBERSHIP_REACTIVATED","TEAM_CREATED");
        assertThatThrownBy(()->iam.membershipState(admin,alpha,(UUID)a.get("membershipId"),true,"unsafe")).isInstanceOf(ApiException.class).hasMessageContaining("administrator");
        iam.logout(rep); assertThatThrownBy(()->iam.me(rep)).isInstanceOf(ApiException.class);
    }

    @Test void enforcesInvitationEdgeCasesAndConcurrentSingleUse() throws Exception {
        String password="correct horse battery staple";
        var a=iam.bootstrap("test-bootstrap","Invite Alpha","invite-alpha","owner@example.test","Owner",password);
        var b=iam.bootstrap("test-bootstrap","Invite Beta","invite-beta","joiner@example.test","Joiner",password);
        var c=iam.bootstrap("test-bootstrap","Invite Gamma","invite-gamma","other@example.test","Other",password);
        UUID alpha=(UUID)a.get("workspaceId"); String owner=iam.login("owner@example.test",password).value(); String joiner=iam.login("joiner@example.test",password).value(); String other=iam.login("other@example.test",password).value();

        var mismatch=iam.invite(owner,alpha,"joiner@example.test","SALES_REPRESENTATIVE",Set.of(),List.of());
        assertThatThrownBy(()->iam.accept(other,(String)mismatch.get("token"))).isInstanceOf(ApiException.class).extracting("status").isEqualTo(org.springframework.http.HttpStatus.FORBIDDEN);
        iam.revokeInvite(owner,alpha,(UUID)mismatch.get("id"),"Wrong team");
        assertThatThrownBy(()->iam.accept(joiner,(String)mismatch.get("token"))).isInstanceOf(ApiException.class).hasMessageContaining("expired, revoked, used or invalid");

        var expired=iam.invite(owner,alpha,"joiner@example.test","SALES_REPRESENTATIVE",Set.of(),List.of());
        db.update("update invitation set expires_at=current_timestamp-interval '1 second' where id=?",expired.get("id"));
        assertThatThrownBy(()->iam.accept(joiner,(String)expired.get("token"))).isInstanceOf(ApiException.class).hasMessageContaining("expired");

        var original=iam.invite(owner,alpha,"joiner@example.test","SALES_REPRESENTATIVE",Set.of(),List.of());
        var replacement=iam.resend(owner,alpha,(UUID)original.get("id"));
        assertThatThrownBy(()->iam.accept(joiner,(String)original.get("token"))).isInstanceOf(ApiException.class);

        try(var executor=Executors.newFixedThreadPool(2)) {
            var start=new CountDownLatch(1); List<Future<Boolean>> attempts=new ArrayList<>();
            for(int n=0;n<2;n++) attempts.add(executor.submit(()->{start.await();try{iam.accept(joiner,(String)replacement.get("token"));return true;}catch(RuntimeException ignored){return false;}}));
            start.countDown(); int successes=0; for(var attempt:attempts)if(attempt.get(15,TimeUnit.SECONDS))successes++;
            assertThat(successes).isEqualTo(1);
        }

        UUID joinerMembership=(UUID)iam.members(owner,alpha).stream().filter(m->m.get("email").equals("joiner@example.test")).findFirst().orElseThrow().get("membershipId");
        iam.changeRole(owner,alpha,joinerMembership,"SALES_MANAGER",Set.of("MANAGE_INVITATIONS"),"Delegated inviter test");
        assertThatThrownBy(()->iam.invite(joiner,alpha,"other@example.test","WORKSPACE_ADMIN",Set.of(),List.of())).isInstanceOf(ApiException.class).extracting("status").isEqualTo(org.springframework.http.HttpStatus.FORBIDDEN);
        assertThat(b).isNotEmpty(); assertThat(c).isNotEmpty();
    }
}
