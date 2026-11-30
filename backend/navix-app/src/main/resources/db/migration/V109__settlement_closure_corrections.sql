-- V109 — correct the audit trail of loans that a settlement closed before 26 Oct 2026.
--
-- Until 67d8f675 (26 Oct 2026) every closure wrote action REPAID with the note "Loan fully repaid",
-- including a loan closed by an approved full & final settlement. On production that left three
-- settled loans (57, 121, 150) reading as fully repaid in the Customer 360 timeline. From this
-- release a settlement closure is logged with its own action, SETTLED (ApplicationFlowService
-- #closeForLoanBySettlement).
--
-- application_event is append-only, so the old rows are not edited. Each affected application gets
-- one CLOSURE_CORRECTED row (CLOSED → CLOSED, actor SYSTEM, as V48 did) that states the settlement.
-- The action is deliberately neither REPAID nor SETTLED: it is a note about a past closure, not a
-- second closure.
--
-- Selected, not hard-coded: a closed application whose closing REPAID note is the generic one, whose
-- loan has an APPROVED settlement, and whose verified payments do not exceed that settlement, i.e.
-- the settlement really was the operative close. That matches 57, 121 and 150 on production and
-- nothing on a fresh database. Re-running inserts nothing (NOT EXISTS guard).
insert into application_event (application_id, from_status, to_status, actor_id, actor_role, action, notes, at)
select a.id, 'CLOSED', 'CLOSED', 'SYSTEM', 'SYSTEM', 'CLOSURE_CORRECTED',
       'Correction: this loan was closed by an approved settlement of ₹'
           || to_char(s.settlement_amount / 100.0, 'FM999,999,999,990.00')
           || ' (full & final), not by full repayment. The earlier "Loan fully repaid" entry predates '
           || 'settlement-aware closure logging.',
       now()
from loan_application a
join loan l on l.id = a.loan_id
join lateral (
    select st.settlement_amount
    from collection_case c
    join settlement st on st.collection_case_id = c.id and st.status = 'APPROVED'
    where c.loan_id = l.id
    order by st.approved_at desc nulls last
    limit 1
) s on true
where a.status = 'CLOSED'
  and exists (select 1 from application_event e
              where e.application_id = a.id and e.action = 'REPAID' and e.to_status = 'CLOSED'
                and e.notes = 'Loan fully repaid')
  and (select coalesce(sum(p.amount), 0) from payment p
       where p.loan_id = l.id and p.status = 'VERIFIED') <= s.settlement_amount
  and not exists (select 1 from application_event e
                  where e.application_id = a.id and e.action = 'CLOSURE_CORRECTED');
