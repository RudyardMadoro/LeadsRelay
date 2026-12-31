package com.leadsrelay.iam;

import java.util.UUID;

/**
 * Optional commercial restriction after IAM and lifecycle checks. Implementations
 * may deny a capability but cannot grant membership, permissions or activation.
 * A null permission denotes a membership-only operation.
 */
interface WorkspaceEntitlements {
    void require(UUID workspaceId,String...keys);
    java.util.Map<String,Object> summary(UUID workspaceId);
    void check(UUID workspaceId, UUID userId, String permission);
}
