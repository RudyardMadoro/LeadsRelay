# Email and registration configuration

## Local test

From the repository root, run `docker compose up -d postgres mailpit`. Mailpit binds SMTP to loopback port 1025 and its inbox to [localhost:8025](http://localhost:8025). Use fictional recipients only. There is no need to contact real mail servers. Start Angular on 4200. Before starting Spring, set the following in the Spring process after loading any .env file.

```powershell
$env:ALLOWED_ORIGIN = 'http://localhost:4200'
$env:SMTP_HOST = 'localhost'
$env:SMTP_PORT = '1025'
$env:TERMS_URL = 'http://localhost:4200/local-evaluation.html#terms'
$env:PRIVACY_URL = 'http://localhost:4200/local-evaluation.html#privacy'
$env:TERMS_VERSION = 'local-evaluation-only'
$env:PRIVACY_VERSION = 'local-evaluation-only'
```

The linked evaluation notices are for disposable test data only. Never use these URLs or versions for actual registrations. Supply approved documents and stable versions in production. Registration requires all four settings and the platform enable switch.

## Production checklist

* Configure HTTPS ALLOWED_ORIGIN, SESSION_COOKIE_SECURE=true, MAIL_FROM, SMTP_HOST, SMTP_PORT, SMTP_USERNAME, SMTP_PASSWORD, SMTP_AUTH=true and SMTP_TLS=true for authenticated STARTTLS. SMTP_HEALTH_ENABLED optionally includes mail in health checks. Configure the support address in Platform settings. Remove the legacy bootstrap secret after use.
* Keep provider secrets in deployment secret storage. Disable debug logging of mail bodies, request bodies, cookies and URL fragments. Use a trusted edge rate limiter. The application counts requests by network peer and normalized email in 15-minute windows. A proxy may cause several visitors to share an IP bucket.
* DRAFT_HOURS defaults to 168. Hourly cleanup removes only unprovisioned drafts past expiry and their outbox rows. Verification defaults to 60 minutes. Resend waits at least one minute, invalidates the prior digest and queues a fresh delivery. Invitation expiry defaults to INVITATION_HOURS or 72 hours until platform policy overrides it.
* The notification worker polls every three seconds and takes up to ten jobs per poll. A transaction queues references. The worker creates a fresh random link only at delivery and stores its digest. Verification and invitation URLs use fragments. Emails have HTML and plain-text versions. Welcome, pending approval, approval, suspension, reactivation and deactivation messages go to the recorded owner.
* Inspect unfinished notification jobs with attempts >= 8. Fix SMTP first. A fresh resend or replacement is preferable for expiring links. Delivery retries use exponential backoff starting at 30 seconds. SMTP cannot guarantee exactly-once delivery across a crash after acceptance. Only the newest digest is valid. Do not expose this table through a public endpoint.
* Micrometer emits leadsrelay.failures tagged by operation for registration, verification, provisioning and email failures. Match platform events to workspace, actor and target. Avoid entering customer content, passwords or tokens as administrative reasons.
