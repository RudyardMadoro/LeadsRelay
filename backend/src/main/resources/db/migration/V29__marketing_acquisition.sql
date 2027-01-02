-- No changes to existing contracts. Intent records a published offer, never a charge.
alter table registration
  add column intended_version uuid references plan_version,
  add column intended_currency varchar(3),
  add column intended_cycle text check(intended_cycle in ('MONTHLY','ANNUAL')),
  add column attribution jsonb,
  add constraint registration_choice check(num_nonnulls(intended_version,intended_currency,intended_cycle) in (0,3));
create index registration_acquisition on registration(created_at,workspace_id);

create table marketing_settings (
  singleton boolean primary key default true check(singleton),
  revision bigint not null default 1,
  sales varchar(254), phone varchar(16), whatsapp varchar(16), social varchar(300),
  analytics boolean not null default false, marketing boolean not null default false,
  retention_days int not null default 180 check(retention_days between 7 and 730),
  workspace_id uuid references workspace,
  contact_service uuid, demo_service uuid,
  follow_up_hours int not null default 0 check(follow_up_hours between 0 and 720),
  foreign key(workspace_id,contact_service) references workspace_service(workspace_id,id),
  foreign key(workspace_id,demo_service) references workspace_service(workspace_id,id),
  check(num_nonnulls(workspace_id,contact_service,demo_service) in (0,3))
);
insert into marketing_settings default values;

alter type lead_intake_source add value if not exists 'WEBSITE';
create table marketing_enquiry (
  id uuid primary key default gen_random_uuid(), request_key uuid unique not null,
  kind text not null check(kind in ('CONTACT','DEMO')), submitted timestamptz not null default now(),
  source varchar(40) not null, plan_code text references billing_plan,
  details jsonb not null, attribution jsonb,
  privacy_version varchar(100) not null, marketing_consent boolean not null,
  status text not null default 'PENDING' check(status in ('PENDING','FAILED','PROCESSED')),
  attempts int not null default 0, due_at timestamptz not null default now(), issue text,
  workspace_id uuid, lead_id uuid, processed_at timestamptz, task_due timestamptz,
  task_id uuid, foreign key(workspace_id,task_id) references follow_up_task(workspace_id,id),
  foreign key(workspace_id,lead_id) references lead(workspace_id,id),
  check((status='PROCESSED' and num_nonnulls(workspace_id,lead_id,processed_at)=3)
     or (status<>'PROCESSED' and num_nonnulls(workspace_id,lead_id,processed_at)=0))
);
create index marketing_inbox on marketing_enquiry(submitted desc,id);
create index marketing_retries on marketing_enquiry(due_at) where status<>'PROCESSED';
alter table notification add column enquiry_id uuid unique references marketing_enquiry on delete cascade;

-- System work has no human creator. Manual records still require an actor.
alter table follow_up_task add column website_generated boolean not null default false,
  alter column created_by drop not null, add check(website_generated = (created_by is null));
alter table task_assignment_history add column website_generated boolean not null default false,
  alter column actor_user_id drop not null, add check(website_generated = (actor_user_id is null));
create index website_followups on marketing_enquiry(task_due) where task_id is null and task_due is not null;

-- Only optional navigation signals enter this table. Business milestones use existing rows.
create table marketing_visit (
  id uuid primary key, visitor uuid not null, occurred_at timestamptz not null default now(),
  event text not null check(event in ('PAGE_VIEW','PRICING_VIEWED','PLAN_SELECTED')),
  page varchar(64) not null, plan_code text references billing_plan, attribution jsonb not null
);
create index marketing_visits_by_time on marketing_visit(occurred_at,visitor);
