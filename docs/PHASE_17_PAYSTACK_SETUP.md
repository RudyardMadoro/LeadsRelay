# Paystack configuration for South Africa

## Test account and prices

1. In the [Paystack dashboard](https://dashboard.paystack.com/) select the intended South African business and test mode. Confirm ZAR, card acceptance and reusable authorizations are available to this merchant. Obtain the mode-specific API secret and webhook signing secret privately. Check the [API currency table](https://paystack.com/docs/api/) and [recurring charge requirements](https://paystack.com/docs/payments/recurring-charges/).
2. Prepare a separate database with the [local guide](../LOCAL_DEVELOPMENT.md). Use the [platform administrator guide](PLATFORM_ADMIN_GUIDE.md) for an MFA-protected test operator. Create a fictional registered business and launch it. Keep the billing simulator disabled.
3. In Platform → Subscriptions & billing → Plans, edit the current default free plan. Add currency ZAR and set monthly and annual prices to zero. Retain all existing currency prices. Publish immediately with a review reason. Add ZAR to Settings → Currencies. Publish the merchant-approved monthly and annual ZAR offers for public paid plans. Set tax, invoice issuer, reminder intervals, contact and renewal policy. Phase 16 locks existing paid subscribers to their contract currency. Use a trial or free workspace to select the new offers.
4. In the backend process set the variables below. Reload Spring. Confirm TEST in Billing. Keep secrets out of Angular, Compose, process arguments, logs and repository files. Defaults and optional settings are in [the environment example](../.env.example).

| Setting | TEST value or requirement |
| --- | --- |
| SPRING_PROFILES_ACTIVE | local for interactive use. The test profile also allows a loopback HTTP fixture |
| PAYMENTS_ENABLED, PAYSTACK_ENABLED | true, true |
| PAYMENTS_DEFAULT_PROVIDER, PAYMENTS_MODE, PAYMENTS_LIVE_ENABLED | PAYSTACK, TEST, false |
| APP_BILLING_SANDBOX, APP_BILLING_DEMO | false, false |
| PAYSTACK_BASE_URL | https://api.paystack.co. Only the automated test profile also permits an HTTP 127.0.0.1 port |
| PAYSTACK_SECRET_KEY | test API key beginning with sk_test_ |
| PAYSTACK_PUBLIC_KEY | optional matching pk_test_ key. Hosted redirection needs no client key |
| ALLOWED_ORIGIN, PAYSTACK_CALLBACK_URL | http://localhost:4200 and http://localhost:4200/billing locally. Use matching HTTPS origin and /billing on a hosted test site |
| PAYSTACK_WEBHOOK_PATH | /api/webhooks/paystack by default |
| PAYSTACK_WEBHOOK_SECRET | the complete mode-specific whsec_ signing secret where enabled |
| PAYMENT_ENCRYPTION_KEY, PAYMENT_KEY_ID | private high-entropy random key of at least 32 characters and stable ID |
| PAYMENT_COLLECTIONS_ENABLED | false until the test operator has reviewed enrollment, then true only for isolated test renewals |

## If PaymentGatewayRegistry fails during startup

Read the last `Caused by` entry. An invalid payment configuration lists the settings to correct together. For a local Paystack run, load the repository's private `.env` in the IntelliJ backend run configuration, set `SPRING_PROFILES_ACTIVE=local`, and turn off both `APP_BILLING_SANDBOX` and `APP_BILLING_DEMO`. Restart the process to reload the file.

Use a dedicated TEST database. The first gateway initialization records the payment mode in `merchant_environment`. If the database already holds encrypted payment methods, restore the original key and key ID from secure storage. Generate a new random key only for a fresh setup and keep a secure backup.

## Dashboard and callback

Configure the exact browser callback in Paystack. It must match the SPA origin and /billing. Host the SPA with history fallback. Expose only the webhook path on a developer-controlled HTTPS endpoint for local event delivery. Point the test dashboard webhook URL to that public origin plus PAYSTACK_WEBHOOK_PATH. Proxy untouched bytes and signature headers to the backend. Leave admin endpoints and Mailpit private. Use a synchronized clock. A callback can be lost or repeated without determining the outcome.

Use the [official test payment details](https://paystack.com/docs/payments/test-payments/) on the hosted page only. Open a ZAR invoice, confirm the amount and terms, complete the payment, inspect the receipt and check the administrator's Mailpit inbox. Repeat without a browser return and check the signed inbox, reconciliation and masked method. Confirm the merchant's test authorization actually reports reusable. An authorization without reusable metadata cannot be collected automatically.

## Contract choices

The adapter uses [initialize, verify, charge authorization and transaction listing](https://paystack.com/docs/api/transaction/). ZAR is sent as integer cents. A card-only hosted setup makes a disclosed R1.00 charge. It appears separately in transactions and is excluded from subscription revenue. The original administrator can request a return through billing support. A platform operator confirms the setup refund. Do not describe it as a zero-value check or a guaranteed automatic refund. Prefer saving a card during invoice payment to avoid an additional charge. Only the original authorization email is reused. No Paystack plan or subscription is created.

See [webhooks](https://paystack.com/docs/payments/webhooks/), [verification](https://paystack.com/docs/payments/verify-payments/) and [refunds](https://paystack.com/docs/api/refund/). Set PAYSTACK_CONNECT_TIMEOUT_MS and PAYSTACK_READ_TIMEOUT_MS as needed, initially 5000 and 15000. The client rejects redirects, validates checkout URLs, uses a fresh correlation identifier and retries transient read errors at most once. Financial POSTs are sent once. Go through the [release gates](PHASE_17_GO_LIVE_CHECKLIST.md) before a separate live deployment.
