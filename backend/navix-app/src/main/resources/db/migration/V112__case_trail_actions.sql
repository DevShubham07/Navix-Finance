-- V112 — collection_stage_event becomes the full case audit trail.
--
-- V111 created the table for send-to-Recovery / recall only. Compliance (and the Collection Head) also
-- need to see every other action on a case — who assigned it to whom, each interaction, payment,
-- settlement and NACH debit action — in one append-only trail, so the CHECK is widened rather than a
-- second table added. The table name stays (names are load-bearing). from_officer_id / to_officer_id
-- carry an assignment's previous and new officer (assignOfficer used to overwrite the slot with no
-- trace); they are null for every other action. Existing rows are untouched.

alter table collection_stage_event drop constraint if exists collection_stage_event_action_check;

alter table collection_stage_event add constraint collection_stage_event_action_check check (action in (
    'SENT_TO_RECOVERY', 'RECALLED',
    'ASSIGNED', 'INTERACTION_LOGGED',
    'PAYMENT_RAISED', 'PAYMENT_APPROVED', 'PAYMENT_REJECTED',
    'SETTLEMENT_PROPOSED', 'SETTLEMENT_APPROVED', 'SETTLEMENT_REJECTED',
    'DEBIT_PRESENTED', 'DEBIT_CANCELLED',
    'PAY_LINK_SENT', 'COMPLAINT_RAISED', 'COMPLAINT_UPDATED'));

alter table collection_stage_event add column from_officer_id bigint null;
alter table collection_stage_event add column to_officer_id bigint null;
