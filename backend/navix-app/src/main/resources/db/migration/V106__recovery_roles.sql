-- V106 — Recovery Head / Recovery Executive, and the Collection → Recovery handoff.
--
-- An overdue loan is worked in two stages, decided LIVE from days past due (never stored, like
-- the DPD bucket itself — see CollectionStage):
--   * Collection — upcoming and DPD 1..7  → COLLECTION_HEAD / COLLECTION_EXECUTIVE
--   * Recovery   — DPD 8 and beyond (more than 7 days past due) → RECOVERY_HEAD / RECOVERY_EXECUTIVE
--
-- One collection_case still covers the loan end to end. assigned_officer_id stays the collection
-- officer (their history and attribution are untouched); recovery_officer_id is who owns the case
-- once it is in recovery. A recovery-stage case with no recovery officer is the Recovery Head's
-- "Unallocated" queue. Data first, then the CHECK constraints (V55/V61's pattern).

alter table staff_user   drop constraint if exists staff_user_role_check;
alter table staff_invite drop constraint if exists staff_invite_role_check;

alter table staff_user add constraint staff_user_role_check check (role in (
    'CREDIT_EXECUTIVE','CREDIT_HEAD','DISBURSEMENT_HEAD','ACCOUNTANT',
    'COLLECTION_HEAD','COLLECTION_EXECUTIVE','RECOVERY_HEAD','RECOVERY_EXECUTIVE',
    'TELECALLER','DSA','ADMIN'));

alter table staff_invite add constraint staff_invite_role_check check (role in (
    'CREDIT_EXECUTIVE','CREDIT_HEAD','DISBURSEMENT_HEAD','ACCOUNTANT',
    'COLLECTION_HEAD','COLLECTION_EXECUTIVE','RECOVERY_HEAD','RECOVERY_EXECUTIVE',
    'TELECALLER','DSA','ADMIN'));

alter table collection_case add column recovery_officer_id bigint null;
alter table collection_case add column recovery_assigned_at timestamp(6) with time zone null;

create index if not exists idx_collection_case_recovery_officer on collection_case (recovery_officer_id);
