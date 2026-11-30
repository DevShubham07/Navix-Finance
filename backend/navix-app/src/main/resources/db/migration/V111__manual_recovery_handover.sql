-- V111 — The Collection → Recovery handover becomes a deliberate act of the Collection Head.
--
-- V108 decided the stage LIVE from days past due: every loan reaching DPD 8 dropped into the
-- external recovery agency's queue automatically. From now on a case is in Recovery only when the
-- Collection Head (or ADMIN) SENDS it there; DPD 8+ (more than 7 days past due) is only the
-- eligibility floor for sending. The collections team keeps working a handed-over case alongside
-- the agency. The Collection Head (or ADMIN) can recall a case back to Collections.
--
--   sent_to_recovery_at — when the case was handed to Recovery; null = Collection stage.
--   sent_to_recovery_by — the staff id who sent it.
--
-- collection_stage_event is the append-only trail of every send / recall (who, when, why).
--
-- Backfill: cases the agency already holds (a recovery officer is set) stay in Recovery, so work in
-- progress does not vanish from the agency's desk. Cases in the agency's "Unallocated" queue under
-- the old automatic rule return to Collections; the Collection Head decides which to send.

alter table collection_case add column sent_to_recovery_at timestamp(6) with time zone null;
alter table collection_case add column sent_to_recovery_by bigint null;

create index if not exists idx_collection_case_sent_to_recovery
    on collection_case (sent_to_recovery_at) where sent_to_recovery_at is not null;

create table collection_stage_event (
    id           bigserial primary key,
    case_id      uuid not null,
    loan_id      bigint not null,
    action       varchar(32) not null check (action in ('SENT_TO_RECOVERY', 'RECALLED')),
    dpd          integer not null,
    actor_id     bigint null,
    actor_role   varchar(32) null,
    note         varchar(500) null,
    created_at   timestamp(6) with time zone not null default now()
);

create index if not exists idx_collection_stage_event_case on collection_stage_event (case_id, created_at);

update collection_case
   set sent_to_recovery_at = coalesce(recovery_assigned_at, now())
 where recovery_officer_id is not null;

insert into collection_stage_event (case_id, loan_id, action, dpd, actor_id, actor_role, note, created_at)
select c.id, c.loan_id, 'SENT_TO_RECOVERY',
       coalesce(greatest(0, cast((now() at time zone 'Asia/Kolkata') as date) - l.due_date), 0),
       null, 'SYSTEM',
       'Already held by a recovery officer when the handover became manual (V111)',
       c.sent_to_recovery_at
  from collection_case c
  left join loan l on l.id = c.loan_id
 where c.sent_to_recovery_at is not null;
