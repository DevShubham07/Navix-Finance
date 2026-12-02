-- V116: a revoked or cancelled mandate gets its own status, REVOKED.
--
-- Until now MandateService folded "revoked" / "cancelled" onto AUTHORIZATION_FAILED, so a borrower who
-- authorised and later revoked the mandate at their bank (digio_state 'revoked', reason "On Customer request")
-- read as a failed sign-up on every staff screen and in the eNACH analysis of 2026-12-02. Staff cancellations
-- were already told apart by cancelled_at, and still are: REVOKED + cancelled_at = we cancelled it;
-- REVOKED without it = the customer or their bank did.
--
-- mandate.status is varchar(24) with no CHECK constraint (V82), so only historical rows need moving. Only
-- AUTHORIZATION_FAILED rows that are provably revoked/cancelled move; genuine sign-up failures stay put.
update mandate
   set status = 'REVOKED'
 where status = 'AUTHORIZATION_FAILED'
   and (cancelled_at is not null
        or lower(coalesce(digio_state, '')) in ('revoked', 'cancelled', 'cancel_requested')
        or lower(coalesce(digio_bank_state, '')) = 'revoked');
