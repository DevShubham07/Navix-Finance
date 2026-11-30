-- Automatic NOC (No Objection Certificate) e-mail, sent from the SECOND day after a loan closes.
--
-- Until now the No Dues certificate rode on the LOAN_CLOSED e-mail, the instant the closing payment
-- was verified, so it could certify "no dues" before a late PayU signal, an in-flight NACH debit or a
-- second proof still waiting for the Accountant had settled. The certificate now goes out separately:
-- RepaymentService stamps noc_due_on = max(closed_on, the day it closed) + 2 when the loan closes, and
-- the daily NocDispatchScheduler (11:00 IST) sends it once every reconciliation check passes
-- (NocService.holdReason), retrying each day until it does.
--
--   noc_due_on      the first day the NOC may be sent; NULL = never auto-sent (every loan closed before
--                   this migration: those borrowers already received the certificate on the closing
--                   e-mail, so they are deliberately NOT backfilled — no burst of e-mails on deploy)
--   noc_sent_at     when the NOC e-mail was dispatched; NULL until then
--   noc_hold_reason why the last pass held it back (e.g. PAYMENT_PENDING_VERIFICATION); NULL when clear
alter table loan add column noc_due_on date;
alter table loan add column noc_sent_at timestamp(6) with time zone;
alter table loan add column noc_hold_reason varchar(40);

create index idx_loan_noc_pending on loan (noc_due_on) where noc_sent_at is null and noc_due_on is not null;
