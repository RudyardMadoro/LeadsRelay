# Subscription lifecycle

Instants use UTC. Periods include the start and exclude the end. Paid terms use the saved IANA zone and day of month. A short month clamps the day, then a later month restores it. Metering uses a separate UTC calendar month. For gateway-enabled grace deadlines, scheduled conversion, consent and recovery see [Phase 17 collections](PHASE_17_RECURRING_COLLECTIONS.md).

## State changes

| Current | Trigger | Result |
| --- | --- | --- |
| No account | Verified registration | One TRIALING subscription, or ACTIVE default free when trials are disabled |
| TRIALING | Choose a zero-price plan | ACTIVE immediately |
| TRIALING | Confirm a paid invoice | ACTIVE on the purchased version, with TRIAL_CONVERTED history |
| TRIALING | Reach trial end | EXPIRED history followed by ACTIVE default free, or remain EXPIRED if fallback is disabled |
| ACTIVE | Request an immediate paid change | Current price and features continue until settlement |
| ACTIVE | Schedule a downgrade or cancellation | Current contract remains active with next terms or cancellation flag |
| Scheduled | Reverse before processing | Clear the scheduled change |
| Scheduled | Boundary | Apply zero-price offer, issue the paid renewal, or record CANCELLED followed by free fallback |
| ACTIVE paid | Unpaid renewal | Generate one renewal invoice and record PAST_DUE |
| PAST_DUE | Next pass before grace end | GRACE_PERIOD with access |
| PAST_DUE or GRACE_PERIOD | Grace ends | SUSPENDED, retain CRM records, accept inbound deliveries and allow billing recovery |
| Unpaid or SUSPENDED | Verified settlement | ACTIVE, preserving any independent operator hold and Phase 15 lifecycle |

The default trial lasts 14 days on Professional. The subscription is created in the same transaction as the verified workspace. Its primary key prevents duplicate trials. The original trial dates and history survive conversion. Retries of onboarding and launch do not grant another trial. The EXTEND command is limited to a trial and requires a reason and 1–365 additional days.

The scheduler records boundary changes. The entitlement check also considers the trial or grace deadline before an overdue job runs. The remaining default grace period is measured from the renewal boundary, initially seven days. Late processing does not restart grace. Administrators may still authenticate, retrieve their invoices and submit payment when billing blocks work. Platform suspension or deactivation of the workspace is a separate lifecycle gate. A billing hold is a separate operator flag. Only an explicit operator RESTORE clears it.

## Change and settlement rules

- Select a published version and a priced interval in a supported currency. Public self-service ignores negotiated price input. Operators may set a custom contract price. Use the same currency for a paid contract. There is no FX credit conversion.
- Rank is the commercial order. Lower-ranked offers, zero-price moves from paid service and annual-to-monthly changes take effect at period end. Other changes, including monthly-to-annual, can begin a new full term after confirmation. Operators may defer migration. An upgrade scheduled from an unpaid trial must still settle before paid access.
- Preview compares current and proposed effective entitlements including current overrides. It lists lost flags, excess counts, price, credit, tax and expected dates. A later override expiry, usage change or pricing change can alter the outcome. Confirming checks the contract revision and recalculates.
- Unused credit equals the current contracted amount multiplied by remaining milliseconds divided by the actual period length in milliseconds, capped at the new price. It is rounded HALF_UP to cents. An upgrade halfway through a USD 19 contract to USD 49 has USD 9.50 credit and USD 39.50 due before tax. Tax is the configured percentage of the net line, rounded separately. A free trial has no paid-service credit.
- One subscription invoice can be collectible at a time. Repeating the same selection returns the open invoice. A failed, rejected or pending payment cannot switch the contract. An unpaid change without a pending submission can be withdrawn. When the previous paid term ends, an unpaid change is voided before renewal. Partial funds require review and completion. A delayed change starts service at confirmation, while the invoice retains its originally quoted dates. A late renewal preserves the original boundary unless the entire invoiced term has passed, when recovery starts a new term.
- The first unpaid renewal creates one invoice. There is no automatic card charge. Payment reminders go through the existing queue. Free service rolls its term without issuing recurring zero-value invoices.
- Subscription cancellation is scheduled. A user can withdraw it before execution. Cancellation does not delete information or release a role assignment. The subscription row moves to the default free version after the cancellation event. Existing invoices, audit trails and any excess resources remain.

## Downgrade remediation

A preview showing an overage is advisory. Administrators can proceed and reduce resources later. Additional capacity-consuming writes fail at the database boundary. Reduce active membership, revoke invitations, disconnect surplus assets or retire rules while eligible. A quota override can allow an orderly transition. No automatic resource selection, lead deletion, configuration purge or assignment termination occurs because a plan changed. Re-enable automatic routing or collaboration by purchasing an eligible tier or obtaining a time-limited operator override.
