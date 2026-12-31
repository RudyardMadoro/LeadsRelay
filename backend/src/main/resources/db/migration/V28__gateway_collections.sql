-- A merchant deployment never changes financial environments in place.
create table merchant_environment (
 singleton boolean primary key default true check(singleton),
 environment text unique not null check(environment in ('TEST','LIVE'))
);
create trigger retain_environment before update or delete on merchant_environment for each row execute function prevent_audit_mutation();

alter table subscription add column anchor_day integer check(anchor_day between 1 and 31),
 add column anchor_zone text, add column suspend_at timestamptz;
create index upcoming_period on subscription(period_end) where not cancel_at_end;
alter table invoice add column collect_automatically boolean not null default false;
create index due_invoice on invoice(due,workspace_id) where collect_automatically and status in ('OPEN','OVERDUE','PARTIALLY_PAID');

create table payment_method (
 id uuid primary key default gen_random_uuid(), workspace_id uuid not null references subscription,
 provider text not null, environment text not null references merchant_environment(environment),
 customer text not null, email text not null, signature text not null, encrypted_code text,
 brand text not null, last_four text not null check(last_four ~ '^[0-9]{4}$'),
 expiry date not null, is_default boolean not null default false,
 consent_at timestamptz not null, terms_version text not null, removed_at timestamptz,
 unique(workspace_id,provider,environment,id),
 check((removed_at is null)=(encrypted_code is not null)),check(not is_default or removed_at is null)
);
create unique index active_card on payment_method(workspace_id,provider,environment,signature) where removed_at is null;
create unique index default_card on payment_method(workspace_id,provider,environment) where is_default;
create table payment_consent (
 workspace_id uuid primary key references subscription, provider text not null, environment text not null references merchant_environment(environment),
 enabled boolean not null, revision bigint not null, changed_at timestamptz not null, actor uuid references app_user, terms_version text not null
);

alter table billing_payment alter column invoice_id drop not null,
 add foreign key(workspace_id) references subscription,
 add column environment text references merchant_environment(environment),
 add column purpose text not null default 'INVOICE' check(purpose in ('INVOICE','SETUP')),
 add column gateway_id text, add column fee numeric(18,2), add column verified_at timestamptz,
 add unique(workspace_id,id),add unique(workspace_id,provider,environment,id),
 add check((invoice_id is null)=(purpose='SETUP') and (purpose='INVOICE' or environment is not null)),
 add check((environment is null)=(provider in ('MANUAL','SANDBOX')));
create unique index gateway_reference on billing_payment(provider,environment,reference) where environment is not null;
create unique index provider_transaction on billing_payment(provider,environment,gateway_id);
create unique index invoice_claim on billing_payment(invoice_id) where status='PENDING' and environment is not null;
create unique index setup_claim on billing_payment(workspace_id) where status='PENDING' and purpose='SETUP';
create index gateway_report on billing_payment(environment,currency,submitted);
create trigger retain_payment before delete on billing_payment for each row execute function prevent_audit_mutation();
-- A later reversal or refund is a separate event. Freeze the verified allocation.
create function guard_gateway_payment() returns trigger language plpgsql as $$
begin
 if old.environment is distinct from new.environment or
    (old.environment is not null and
     (row(old.workspace_id,old.invoice_id,old.provider,old.reference,old.amount,old.currency,old.submitted,old.submitted_by,old.purpose)
     is distinct from row(new.workspace_id,new.invoice_id,new.provider,new.reference,new.amount,new.currency,new.submitted,new.submitted_by,new.purpose)
     or old.status<>'PENDING' and (to_jsonb(old)-'refunded')<>(to_jsonb(new)-'refunded')
     or new.refunded<old.refunded or new.refunded>0 and new.status<>'APPROVED'
     or new.status='APPROVED' and (new.gateway_id is null or new.verified_at is null))) then
    raise exception 'Invalid payment transition';
 end if;
 return new;
end $$;
create trigger immutable_gateway_payment before update on billing_payment for each row execute function guard_gateway_payment();

create table payment_attempt (
 payment_id uuid primary key, workspace_id uuid not null, provider text not null, environment text not null,
 foreign key(workspace_id,provider,environment,payment_id) references billing_payment(workspace_id,provider,environment,id),
 request_key uuid not null, unique(workspace_id,request_key),
 method_id uuid, foreign key(workspace_id,provider,environment,method_id) references payment_method(workspace_id,provider,environment,id),
 email text not null, consent_revision bigint not null, terms_version text not null,
 kind text not null check(kind in ('CHECKOUT','RENEWAL','RETRY','SETUP')),
 number int not null check(number>0), scheduled_at timestamptz not null, attempted_at timestamptz not null,
 state text not null check(state in ('PROCESSING','INITIALIZED','PENDING','UNKNOWN','APPROVED','FAILED','CANCELLED')),
 checkout_url text, failure text, next_retry timestamptz, verify_after timestamptz, last_checked timestamptz
);
create index verify_pending on payment_attempt(verify_after) where verify_after is not null;
create index retry_pending on payment_attempt(next_retry) where next_retry is not null;
create trigger retain_attempt before delete on payment_attempt for each row execute function prevent_audit_mutation();
create function guard_payment_attempt() returns trigger language plpgsql as $$
begin
 if old.state in ('APPROVED','FAILED','CANCELLED') and new.state<>old.state
    or new.state='PROCESSING' and old.state<>'PROCESSING'
    or new.state='INITIALIZED' and old.state not in ('PROCESSING','INITIALIZED')
    or new.next_retry is not null and new.state<>'FAILED' then
   raise exception 'Invalid collection attempt transition';
 end if;
 return new;
end $$;
create trigger valid_attempt before update on payment_attempt for each row execute function guard_payment_attempt();
create table payment_receipt (
 payment_id uuid primary key references billing_payment, issued timestamptz not null, snapshot jsonb not null
);
create trigger immutable_receipt before update or delete on payment_receipt for each row execute function prevent_audit_mutation();

create table payment_webhook (
 id uuid primary key default gen_random_uuid(), provider text not null, environment text not null references merchant_environment(environment),
 event_key text not null, event_type text not null, reference text, resource text, received timestamptz not null,
 status text not null default 'PENDING' check(status in ('PENDING','PROCESSING','PROCESSED','FAILED')),
 attempts int not null default 0, available timestamptz not null, processed timestamptz, failure text, claim uuid,
 unique(provider,environment,event_key)
);
create index webhook_dispatch on payment_webhook(available) where status in ('PENDING','PROCESSING');

create table payment_refund (
 id uuid primary key, payment_id uuid not null, workspace_id uuid not null, provider text not null, environment text not null,
 foreign key(workspace_id,provider,environment,payment_id) references billing_payment(workspace_id,provider,environment,id),
 remote_id text, unique(provider,environment,remote_id), amount numeric(18,2) not null check(amount>0),
 reason text not null, actor uuid not null references app_user, requested timestamptz not null, completed timestamptz,
 status text not null check(status in ('REQUESTED','PROCESSING','SUCCESSFUL','FAILED','CANCELLED')), check_after timestamptz
);
create index refund_check on payment_refund(check_after);
create index refund_balance on payment_refund(payment_id);
create trigger retain_refund before delete on payment_refund for each row execute function prevent_audit_mutation();

create table payment_comparison (
 id uuid primary key default gen_random_uuid(), provider text not null, environment text not null references merchant_environment(environment),
 reference text not null, finding text not null, observed timestamptz not null,
 resolution text, resolved_by uuid references app_user, resolved_at timestamptz,
 check((resolved_at is null)=(resolution is null))
);
create unique index comparison_open on payment_comparison(provider,environment,reference,finding) where resolved_at is null;
create index review_queue on payment_comparison(environment,observed);
create trigger retain_comparison before delete on payment_comparison for each row execute function prevent_audit_mutation();
create trigger retain_resolution before update on payment_comparison for each row when(old.resolved_at is not null)
 execute function prevent_audit_mutation();
create table payment_scan (
 provider text, environment text references merchant_environment(environment), primary key(provider,environment),
 since timestamptz not null, until_at timestamptz, page int not null default 1, available timestamptz not null, claim uuid
);
