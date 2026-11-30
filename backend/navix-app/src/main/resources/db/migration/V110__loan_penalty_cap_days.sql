-- Per-loan late-penalty cap. Until now the 2%/day late penalty stopped after a fixed 30 days
-- (LoanMath.LATE_PENALTY_CAP_DAYS) applied on every read, so moving it would have rewritten the
-- balance of every overdue and closed loan at once. Storing it on the row freezes each loan's terms,
-- exactly as V90/V91 did for grace_days.
--
-- From this release the cap is 90 days for loans going forward (the sanction letter now states
-- "capped at 90 days"). Every existing row starts at 30; only open loans whose penalty has NOT started
-- yet are moved to 90 — for them the extra days lie in the future, so no figure already shown, paid or
-- reported moves. Loans already past due + grace (overdue, in collections) and every closed loan keep
-- 30. OVERDUE is never stored (computed on read), so "closed_on IS NULL AND due_date + grace_days >=
-- today (IST)" is the exact safety condition.
--
-- Tasks still running the previous image during the ECS rollout never write the column, so a loan
-- they disburse takes the new default (90). The UPDATE is idempotent. Undo for one loan:
--   UPDATE loan SET penalty_cap_days = 30 WHERE id = <id>;
ALTER TABLE loan ADD COLUMN penalty_cap_days INT NOT NULL DEFAULT 30;

ALTER TABLE loan ALTER COLUMN penalty_cap_days SET DEFAULT 90;

UPDATE loan
   SET penalty_cap_days = 90
 WHERE closed_on IS NULL
   AND due_date IS NOT NULL
   AND due_date + grace_days >= (now() AT TIME ZONE 'Asia/Kolkata')::date;
