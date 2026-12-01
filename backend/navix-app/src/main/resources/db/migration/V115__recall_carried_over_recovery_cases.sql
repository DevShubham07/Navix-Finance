-- V115 — Recall to Collections the cases V111 carried over into Recovery automatically.
--
-- V111 made the Collection → Recovery handover a deliberate act of the Collection Head, but kept in
-- Recovery every case the external agency already held under the old automatic DPD rule (a recovery
-- officer was set), marking them sent by 'SYSTEM'. The business wants the agency to hold ONLY cases a
-- person actually sent, so those carry-overs come back to Collections; the Collection Head re-sends
-- the ones that should go.
--
-- Exactly what CollectionsService.recallFromRecovery does, per case:
--   sent_to_recovery_at / sent_to_recovery_by / recovery_officer_id / recovery_assigned_at -> null,
--   plus a RECALLED row on collection_stage_event (who held it in from_officer_id).
--
-- Scope, deliberately narrow:
--   * live loans only (ACTIVE / OVERDUE / IN_COLLECTIONS) — a closed loan keeps its history, so the
--     recovery dashboard's "recovered" / "closed from recovery" figures do not change;
--   * only cases whose NEWEST send is the V111 'SYSTEM' carry-over — a case a person sent (or
--     re-sent after a recall) since V111 stays in Recovery.

create temporary table v115_recall on commit drop as
select c.id                as case_id,
       c.loan_id,
       c.recovery_officer_id,
       coalesce(greatest(0, cast((now() at time zone 'Asia/Kolkata') as date) - l.due_date), 0) as dpd
  from collection_case c
  join loan l on l.id = c.loan_id
 where c.sent_to_recovery_at is not null
   and l.status in ('ACTIVE', 'OVERDUE', 'IN_COLLECTIONS')
   and (select e.actor_role
          from collection_stage_event e
         where e.case_id = c.id and e.action = 'SENT_TO_RECOVERY'
         order by e.created_at desc, e.id desc
         limit 1) = 'SYSTEM';

insert into collection_stage_event (case_id, loan_id, action, dpd, actor_id, actor_role, note, from_officer_id)
select case_id, loan_id, 'RECALLED', dpd, null, 'SYSTEM',
       'Carried over by V111 without a Collection Head send; returned to Collections (V115)',
       recovery_officer_id
  from v115_recall;

update collection_case c
   set sent_to_recovery_at  = null,
       sent_to_recovery_by  = null,
       recovery_officer_id  = null,
       recovery_assigned_at = null
  from v115_recall r
 where c.id = r.case_id;
