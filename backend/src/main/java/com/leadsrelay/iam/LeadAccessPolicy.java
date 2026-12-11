package com.leadsrelay.iam;

import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * The record-scope portion of lead authorization. Callers must still require the
 * appropriate effective permission before using this policy.
 */
@Component
class LeadAccessPolicy {
    private final JdbcTemplate db;

    LeadAccessPolicy(JdbcTemplate db) {
        this.db = db;
    }

    boolean canAccessLead(IamService.Access access, UUID leadId) {
        return db.queryForObject(
            "select count(*) from lead l where l.workspace_id=? and l.id=? and " + leadPredicate(access, "l"),
            Integer.class,
            access.workspaceId(),
            leadId
        ) > 0;
    }

    boolean canAccessContact(IamService.Access access, UUID contactId) {
        return db.queryForObject(
            "select count(*) from contact c where c.workspace_id=? and c.id=? and " + contactPredicate(access, "c"),
            Integer.class,
            access.workspaceId(),
            contactId
        ) > 0;
    }

    String leadPredicate(IamService.Access access, String leadAlias) {
        if (access.role().equals("WORKSPACE_ADMIN")) {
            return "true";
        }
        String assignment = "exists(select 1 from lead_assignment scope_assignment "
            + "where scope_assignment.workspace_id=" + leadAlias + ".workspace_id "
            + "and scope_assignment.lead_id=" + leadAlias + ".id "
            + "and scope_assignment.membership_id='" + access.membershipId() + "'::uuid "
            + "and scope_assignment.ended_at is null)";
        if (!access.permissions().contains("MANAGE_SALES")) {
            return assignment;
        }
        String managedTeam = "exists(select 1 from manager_team scope_manager "
            + "join team scope_team on scope_team.workspace_id=scope_manager.workspace_id "
            + "and scope_team.id=scope_manager.team_id and scope_team.archived_at is null "
            + "where scope_manager.workspace_id=" + leadAlias + ".workspace_id "
            + "and scope_manager.team_id=" + leadAlias + ".queue_team_id "
            + "and scope_manager.manager_membership_id='" + access.membershipId() + "'::uuid)";
        return "(" + assignment + " or " + managedTeam + ")";
    }

    String contactPredicate(IamService.Access access, String contactAlias) {
        if (access.role().equals("WORKSPACE_ADMIN")) {
            return "true";
        }
        return "exists(select 1 from lead scoped_contact_lead where "
            + "scoped_contact_lead.workspace_id=" + contactAlias + ".workspace_id "
            + "and scoped_contact_lead.contact_id=" + contactAlias + ".id and "
            + leadPredicate(access, "scoped_contact_lead") + ")";
    }

    String conversationPredicate(IamService.Access access, String conversationAlias) {
        if (access.role().equals("WORKSPACE_ADMIN")) {
            return "true";
        }
        return "exists(select 1 from lead scoped_conversation_lead where "
            + "scoped_conversation_lead.workspace_id=" + conversationAlias + ".workspace_id "
            + "and scoped_conversation_lead.id=" + conversationAlias + ".lead_id and ("
            + leadPredicate(access, "scoped_conversation_lead")
            + " or (scoped_conversation_lead.unassigned_since is not null and "
            + queuePredicate(access, "scoped_conversation_lead") + ")))";
    }

    String queuePredicate(IamService.Access access, String leadAlias) {
        if (access.role().equals("WORKSPACE_ADMIN")) {
            return "true";
        }
        if (access.permissions().contains("MANAGE_SALES")) {
            return "exists(select 1 from manager_team scope_manager "
                + "join team scope_team on scope_team.workspace_id=scope_manager.workspace_id "
                + "and scope_team.id=scope_manager.team_id and scope_team.archived_at is null "
                + "where scope_manager.workspace_id=" + leadAlias + ".workspace_id "
                + "and scope_manager.team_id=" + leadAlias + ".queue_team_id "
                + "and scope_manager.manager_membership_id='" + access.membershipId() + "'::uuid)";
        }
        return "(" + leadAlias + ".queue_team_id is null or exists(select 1 from team_member scope_member "
            + "join team scope_team on scope_team.workspace_id=scope_member.workspace_id "
            + "and scope_team.id=scope_member.team_id and scope_team.archived_at is null "
            + "where scope_member.workspace_id=" + leadAlias + ".workspace_id "
            + "and scope_member.team_id=" + leadAlias + ".queue_team_id "
            + "and scope_member.membership_id='" + access.membershipId() + "'::uuid))";
    }
}
