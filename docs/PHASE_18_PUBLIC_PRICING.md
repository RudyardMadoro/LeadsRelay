# Phase 18 · Public plans and registration

## Publish an offer

1. Open **Platform administration → Subscriptions & billing**. Review currencies, trial plan and trial days in the existing commercial settings. The first configured currency is the website default.
2. Use the existing versioned plan editor. Review the name, public description, marketing copy, rank, visibility, featured flag, limits, entitlements and each monthly and annual price. Only mark the intended recommendation as featured. Review flag names for public suitability before enabling them.
3. Publish the version through the normal approval process. Check `GET /api/public/pricing` and both intervals in `/pricing`. A change takes effect when the current offer changes and the catalogue is requested again. Draft and future versions must stay hidden.
4. For ZAR, explicitly configure ZAR and publish prices for the intended periods. Verify provider eligibility separately under the [Phase 17 setup](PHASE_17_PAYSTACK_SETUP.md). Listing a currency does not enable checkout.

[PublicPricing](../backend/src/main/java/com/leadsrelay/iam/PublicPricing.java) projects visible non-Legacy rows from `current_offer`. Only configured currencies, numeric prices, public display fields, selected limits, feature flags and applicable trial information reach the client. No negotiated contracts, overrides, provider configuration or workspace IDs are returned. There is no exchange-rate conversion. Numeric zero is valid. A missing interval stays unavailable. A plan without prices requests a quotation. An otherwise priced plan with no enabled prices is omitted.

Prices are decimal major currency units. Savings are the positive difference between twelve monthly charges and the published annual total in that currency. The UI hides zero or unknown savings. For available capabilities, negative limit sentinels render as custom on quotation plans and unlimited on self-service plans. Without the corresponding feature entitlement the table shows default-only pipelines or unavailable routing, regardless of the stored limit. Missing data and failed requests have separate recovery states. Responses use `Cache-Control: no-store`.

## Registration and billing

The public link carries only `code`, numeric `version`, `currency` and `cycle` (MONTHLY or ANNUAL). A quote routes to the contact form with a public plan code. Registration sends an optional `choice` object. The server resolves a current visible offer and a configured numeric price before accepting the preference. An invalid or superseded choice requires reviewing pricing or continuing without it. Client amounts, identifiers for private contracts and entitlement claims have no effect.

The registration holds a reference to the immutable plan version and the chosen currency and period. This survives email verification on a fresh browser. Onboarding and Billing can display the preference. A current preference can preselect the interval and currency. Billing still requires explicit review and confirmation. A changed offer shows CHANGED, a removed offer or price shows UNAVAILABLE, and preferences expire after 30 days. A completed paid selection supersedes the preference.

Trial eligibility, trial expiry, Free and Legacy behaviour, proration, taxes, invoices, account permissions and feature limits remain under Phase 16. Existing Phase 17 hosted checkout, verification and callbacks stay in authenticated Billing. Neither marketing nor registration starts a charge, stores payment credentials or grants a paid plan. Use the [testing guide](PHASE_18_TESTING_GUIDE.md) to rehearse with local fixtures.
