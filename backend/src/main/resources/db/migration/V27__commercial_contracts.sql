-- One billing owner per registered business. Existing and operator-bootstrap tenants retain access.
create table billing_plan (
 code text primary key check(code ~ '^[A-Z][A-Z0-9_]{1,39}$'),
 status text not null check(status in ('ACTIVE','INACTIVE','ARCHIVED')),
 draft jsonb, revision bigint not null default 1
);
create table plan_version (
 id uuid primary key default gen_random_uuid(), code text not null references billing_plan,
 version int not null check(version>0), unique(code,version),
 terms jsonb not null check(jsonb_typeof(terms->'features')='array' and jsonb_typeof(terms->'limits')='object'
   and jsonb_typeof(terms->'prices')='object'),
 starts timestamptz not null default now(), ends timestamptz check(ends>starts),
 published timestamptz not null default now(), actor uuid references app_user
);
create trigger immutable_terms before update or delete on plan_version for each row execute function prevent_audit_mutation();
create view current_offer as
 select distinct on (code) v.* from plan_version v join billing_plan p using(code)
 where status='ACTIVE' and starts<=statement_timestamp() and (ends is null or ends>statement_timestamp()) order by code,version desc;

create table feature_catalogue (key text primary key, kind text not null check(kind in ('FLAG','LIMIT')));
insert into feature_catalogue select unnest(array['LEAD_MANAGEMENT','MANUAL_LEAD_CAPTURE','CONTACT_MANAGEMENT',
 'SHARED_INBOX','WHATSAPP_INTEGRATION','FACEBOOK_LEAD_ADS','FACEBOOK_MESSENGER','INSTAGRAM_MESSAGING',
 'MULTI_REP_ASSIGNMENT','LEAD_HANDOVER','CUSTOM_PIPELINES','CUSTOM_FIELDS','AUTOMATIC_ROUTING','NOTES_AND_TASKS',
 'REMINDERS','BASIC_REPORTING','ADVANCED_REPORTING','COMMISSION_REPORTING','CSV_EXPORT','AUDIT_LOG_ACCESS',
 'PRIORITY_SUPPORT','DEDICATED_SUPPORT']),'FLAG';
insert into feature_catalogue select unnest(array['USERS','LEADS','CHANNELS','PIPELINES','RULES']),'LIMIT';

insert into billing_plan(code,status) select unnest(array['FREE','STARTER','PROFESSIONAL','ENTERPRISE','LEGACY']),'ACTIVE';
with seed(code,name,description,rank,price,seats,leads,channels) as (values
 ('FREE','Free','Capture leads and manage a shared inbox.',1,0,2,100,1),
 ('STARTER','Starter','Coordinate a growing sales team.',2,19,5,1000,2),
 ('PROFESSIONAL','Professional','Automate routing and measure commissions.',3,49,15,5000,5),
 ('ENTERPRISE','Enterprise','Custom limits and dedicated support.',4,null,-1,-1,-1),
 ('LEGACY','Legacy','Grandfathered workspace',0,0,-1,-1,-1))
insert into plan_version(code,version,terms)
select code,1,jsonb_build_object('name',name,'description',description,'marketing',description,
 'rank',rank,'visible',rank<>0,'featured',rank=3,'trialDays',case when rank=3 then 14 else 0 end,
 'prices',case when price is null then '{}'::jsonb else jsonb_build_object('USD',jsonb_build_object(
 'MONTHLY',price,'ANNUAL',price*12)) end,
 'limits',jsonb_build_object('USERS',seats,'LEADS',leads,'CHANNELS',channels,'PIPELINES',-1,'RULES',-1),
 'features',(select jsonb_agg(key order by key) from feature_catalogue where kind='FLAG' and
 (rank=0 or rank>=case when key='DEDICATED_SUPPORT' then 4
 when key in ('AUTOMATIC_ROUTING','ADVANCED_REPORTING','COMMISSION_REPORTING','PRIORITY_SUPPORT') then 3
 when key in ('MULTI_REP_ASSIGNMENT','CUSTOM_PIPELINES','CUSTOM_FIELDS','CSV_EXPORT') then 2 else 1 end)))
from seed;
create table billing_settings (
 singleton boolean primary key default true check(singleton), revision bigint not null default 1,
 config jsonb not null
);
insert into billing_settings(config) values ('{"free":"FREE","trial":"PROFESSIONAL","trialDays":14,"fallback":true,
 "graceDays":7,"annualDiscount":0,"currencies":["USD"],"prefix":"LR","issuer":"LeadsRelay","tax":0,
 "instructions":"Contact the billing team for payment instructions.","methods":["Bank transfer","Cash","Mobile money","Other"],
 "thresholds":[80,90,100],"reminders":[7,3,1],"contact":""}');

create table subscription (
 workspace_id uuid primary key references workspace, plan_id uuid not null references plan_version,
 status text not null check(status in ('ACTIVE','TRIALING','PAST_DUE','GRACE_PERIOD','SUSPENDED','CANCELLED','EXPIRED')),
 cycle text not null check(cycle in ('MONTHLY','ANNUAL')), currency text not null check(currency ~ '^[A-Z]{3}$'),
 price numeric(18,2) not null check(price>=0), started timestamptz not null default now(),
 period_start timestamptz not null, period_end timestamptz not null check(period_end>period_start),
 trial_start timestamptz, trial_end timestamptz check(trial_end>trial_start), grace_end timestamptz,
 cancel_at_end boolean not null default false, cancelled_at timestamptz,
 next_plan uuid references plan_version, next_cycle text, next_price numeric(18,2) check(next_price>=0),
 held boolean not null default false, revision bigint not null default 1, updated timestamptz not null default now(),
 check(next_cycle is null or next_cycle in ('ANNUAL','MONTHLY')),
 check((trial_start is null)=(trial_end is null)), check(status not in ('PAST_DUE','GRACE_PERIOD') or grace_end is not null),
 check(not cancel_at_end or next_plan is null), check(status<>'TRIALING' or trial_end is not null),
 check((next_plan is null)=(next_price is null)), check((next_plan is null)=(next_cycle is null))
);
create table subscription_history (
 id bigint generated always as identity primary key, workspace_id uuid not null references subscription,
 actor uuid references app_user, occurred_at timestamptz not null default now(), action text not null, reason text not null,
 previous jsonb, contract jsonb not null
);
create index subscription_timeline on subscription_history(workspace_id,occurred_at desc,id desc);
create trigger immutable_contract_log before update or delete on subscription_history for each row execute function prevent_audit_mutation();
create table entitlement_override (
 id bigint generated always as identity primary key, workspace_id uuid not null references subscription,
 key text not null references feature_catalogue, value integer not null check(value>=-1),
 starts timestamptz not null, ends timestamptz check(ends>starts), reason text not null, actor uuid not null references app_user
);
create index current_overrides on entitlement_override(workspace_id,key,starts desc,id desc);
create table usage_counter (
 workspace_id uuid references subscription, month date, used bigint not null check(used>=0),
 primary key(workspace_id,month)
);
alter table notification add column billing_key text, add column message text, add unique(workspace_id,billing_key);
alter table webhook_item add column billing_blocked_at timestamptz, add column billing_expired boolean not null default false;
create index blocked_intake on webhook_item(workspace_id,billing_blocked_at) where billing_blocked_at is not null;
create table billing_profile(workspace_id uuid primary key references subscription, details jsonb not null);
create sequence invoice_number;
create table invoice (
 id uuid primary key default gen_random_uuid(), workspace_id uuid not null references subscription,
 unique(workspace_id,id), unique(workspace_id,id,currency), number text unique not null, kind text not null check(kind in ('CHANGE','RENEWAL')),
 plan_id uuid not null references plan_version, cycle text not null check(cycle in ('MONTHLY','ANNUAL')),
 currency text not null check(currency ~ '^[A-Z]{3}$'), issued timestamptz not null, due timestamptz not null,
 period_start timestamptz not null, period_end timestamptz not null check(period_end>period_start),
 profile jsonb not null, issuer text not null, description text not null,
 subtotal numeric(18,2) not null check(subtotal>0), discount numeric(18,2) not null check(discount between 0 and subtotal),
 tax numeric(18,2) not null check(tax>=0), total numeric(18,2) not null check(total=subtotal-discount+tax),
 credit numeric(18,2) not null default 0 check(credit>=0), paid numeric(18,2) not null default 0 check(paid>=0),
 balance numeric(18,2) generated always as (total-credit-paid) stored,
 status text not null default 'OPEN' check(status in ('DRAFT','OPEN','PARTIALLY_PAID','PAID','OVERDUE','VOID','UNCOLLECTIBLE')),
 check(paid+credit<=total), check(status<>'PAID' or paid+credit=total), check(status<>'VOID' or paid=0)
);
create unique index one_open_contract on invoice(workspace_id) where status in ('OPEN','PARTIALLY_PAID','OVERDUE');
create index invoice_history on invoice(workspace_id,issued desc);
create function protect_invoice() returns trigger language plpgsql as $$
begin
 if (to_jsonb(old)-array['credit','paid','balance','status'])<>(to_jsonb(new)-array['credit','paid','balance','status']) then
  raise exception 'Issued invoice is immutable';
 end if;
 return new;
end $$;
create trigger immutable_invoice before update on invoice for each row execute function protect_invoice();
create table billing_payment (
 id uuid primary key default gen_random_uuid(), workspace_id uuid not null, invoice_id uuid not null,
 foreign key(workspace_id,invoice_id,currency) references invoice(workspace_id,id,currency),
 provider text not null, method text not null, reference text not null, unique(workspace_id,provider,reference),
 amount numeric(18,2) not null check(amount>0), currency text not null, payment_date date not null,
 status text not null check(status in ('PENDING','APPROVED','FAILED','REJECTED','CANCELLED')),
 submitted timestamptz not null, submitted_by uuid references app_user, settled timestamptz, reviewed_by uuid references app_user,
 reason text, evidence bytea check(octet_length(evidence)<=4194304), mime text,
 refunded numeric(18,2) not null default 0 check(refunded between 0 and amount),
 check(status<>'APPROVED' or (settled is not null and (provider<>'MANUAL' or reviewed_by is not null))),
 check((evidence is null)=(mime is null)), check(mime in ('application/pdf','image/png','image/jpeg')),
 unique(invoice_id,id)
);
create index payments_by_invoice on billing_payment(workspace_id,invoice_id);
create table payment_event (
 provider text, event_key text, payment_id uuid not null references billing_payment, outcome text not null,
 occurred_at timestamptz not null, primary key(provider,event_key)
);
create table billing_adjustment (
 id uuid primary key, invoice_id uuid not null references invoice, payment_id uuid references billing_payment,
 kind text not null check(kind in ('CREDIT','REFUND','REVERSAL','VOID','UNCOLLECTIBLE')),
 amount numeric(18,2) not null check(amount>=0), reason text not null, actor uuid not null references app_user,
 occurred_at timestamptz not null, foreign key(invoice_id,payment_id) references billing_payment(invoice_id,id),
 check((payment_id is not null)=(kind in ('REFUND','REVERSAL')))
);
create trigger immutable_adjustment before update or delete on billing_adjustment for each row execute function prevent_audit_mutation();
create trigger immutable_payment_event before update or delete on payment_event for each row execute function prevent_audit_mutation();
create trigger retain_invoice before delete on invoice for each row execute function prevent_audit_mutation();

create function legacy_subscription(wid uuid) returns void language sql as $$
 insert into subscription(workspace_id,plan_id,status,cycle,currency,price,period_start,period_end)
 select wid,id,'ACTIVE','MONTHLY','USD',0,now(),now()+interval '1 month' from plan_version where code='LEGACY' and version=1;
 insert into subscription_history(workspace_id,action,reason,contract)
 select wid,'GRANDFATHERED','Pre-commercial or operator-provisioned workspace',to_jsonb(s)
 from subscription s where workspace_id=wid;
$$;
do $$ begin perform legacy_subscription(id) from workspace; end $$;
insert into usage_counter select workspace_id,date_trunc('month',now() at time zone 'UTC')::date,count(*) from lead
 where created_at>=date_trunc('month',now(),'UTC') group by workspace_id;
create function bootstrap_subscription() returns trigger language plpgsql as $$
begin
 if new.lifecycle<>'ONBOARDING' then perform legacy_subscription(new.id); end if;
 return new;
end $$;
create trigger billing_bootstrap after insert on workspace for each row execute function bootstrap_subscription();

-- The same resolver powers UI previews and transactional enforcement. -1 means unlimited.
create function billing_terms(wid uuid, at_time timestamptz, target uuid default null)
 returns jsonb language sql stable as $$
 select (select jsonb_object_agg(f.key,coalesce(o.value,case when f.kind='FLAG'
   then (v.terms->'features' ? f.key)::int else (v.terms->'limits'->>f.key)::int end))
 from feature_catalogue f left join lateral (
   select value from entitlement_override e where e.workspace_id=wid and e.key=f.key
    and starts<=at_time and (ends is null or ends>at_time) order by starts desc,id desc limit 1
 ) o on true)
 from subscription s join plan_version current_plan on current_plan.id=s.plan_id
 left join plan_version scheduled on scheduled.id=s.next_plan
 join plan_version v on v.id=coalesce(target,
   -- Keep quota triggers aligned with advance() between the boundary and the next worker pass.
   case when s.period_end<=at_time and (s.cancel_at_end or s.status='TRIALING' and (s.next_plan is null or s.next_price>0))
     then (select o.id from current_offer o,billing_settings c where o.code=c.config->>'free')
   when s.period_end<=at_time and (s.next_price=0 or (s.price>0 and
      (scheduled.terms->>'rank')::int <= (current_plan.terms->>'rank')::int)) then s.next_plan end,
   s.plan_id) where s.workspace_id=wid
$$;

create function billing_usage(wid uuid, at_time timestamptz) returns jsonb language sql stable as $$
 select jsonb_build_object(
 'USERS',(select count(*) from workspace_membership where workspace_id=wid and status='ACTIVE')+
 (select count(*) from invitation where workspace_id=wid and revoked_at is null and accepted_at is null and expires_at>at_time),
 'LEADS',coalesce((select used from usage_counter where workspace_id=wid and month=date_trunc('month',at_time at time zone 'UTC')::date),0),
 'CHANNELS',(select count(distinct (provider,external_asset_id)) from integration_connection where workspace_id=wid and enabled),
 'PIPELINES',(select count(*) from sales_pipeline where workspace_id=wid and not archived),
 'RULES',(select count(*) from routing_rule where workspace_id=wid and enabled and not archived))
$$;

create function enforce_capacity() returns trigger language plpgsql as $$
declare
 wid uuid:=new.workspace_id;
 metric text:=tg_argv[0];
 stamp timestamptz:=coalesce(nullif(current_setting('app.billing_now',true),'')::timestamptz,statement_timestamp());
 cap int;
 consumed bigint;
begin
 -- Lock the contract before reading current committed usage. Serializable writers can abort and retry.
 perform 1 from subscription where workspace_id=wid for update;
 if not found then
  if tg_table_name='sales_pipeline' and exists(select from workspace where id=wid and lifecycle='ONBOARDING') then return new; end if;
  raise exception 'Subscription missing';
 end if;
 cap:=(billing_terms(wid,stamp)->>metric)::int;
 if metric='LEADS' then
  insert into usage_counter values(wid,date_trunc('month',stamp at time zone 'UTC')::date,1)
  on conflict(workspace_id,month) do update set used=usage_counter.used+1 returning used into consumed;
 elsif cap>=0 then
  consumed:=(billing_usage(wid,stamp)->>metric)::bigint;
 end if;
 if cap>=0 and consumed>cap then
  raise exception 'BILLING_LIMIT:%:%:%',metric,consumed-1,cap using errcode='P1601';
 end if;
 return new;
end $$;
create trigger meter_leads after insert on lead for each row execute function enforce_capacity('LEADS');
create trigger reserve_seat after insert on invitation for each row when(new.accepted_at is null and new.revoked_at is null)
 execute function enforce_capacity('USERS');
create trigger capacity_insert after insert on workspace_membership for each row when(new.status='ACTIVE') execute function enforce_capacity('USERS');
create trigger capacity_update after update on workspace_membership for each row when((new.status='ACTIVE') and not (old.status='ACTIVE')) execute function enforce_capacity('USERS');
create trigger capacity_insert after insert on sales_pipeline for each row when(not new.archived) execute function enforce_capacity('PIPELINES');
create trigger capacity_update after update on sales_pipeline for each row when((not new.archived) and not (not old.archived)) execute function enforce_capacity('PIPELINES');
create trigger capacity_insert after insert on routing_rule for each row when(new.enabled and not new.archived) execute function enforce_capacity('RULES');
create trigger capacity_update after update on routing_rule for each row when((new.enabled and not new.archived) and not (old.enabled and not old.archived)) execute function enforce_capacity('RULES');
create trigger capacity_insert after insert on integration_connection for each row when(new.enabled) execute function enforce_capacity('CHANNELS');
create trigger capacity_update after update on integration_connection for each row when((new.enabled) and not (old.enabled)) execute function enforce_capacity('CHANNELS');
