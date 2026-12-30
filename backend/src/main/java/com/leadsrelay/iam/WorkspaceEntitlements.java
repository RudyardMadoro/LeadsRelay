package com.leadsrelay.iam;

import java.util.UUID;

/**
 * Optional commercial restriction after IAM and lifecycle checks. Implementations
 * may deny a capability but cannot grant membership, permissions or activation.
 * A null permission denotes a membership-only operation. No plan is enforced yet.
 */
@FunctionalInterface
interface WorkspaceEntitlements {
    void check(UUID workspaceId, UUID userId, String permission);
}
