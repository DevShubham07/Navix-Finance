package com.navix.common.collections;

import java.util.Collection;
import java.util.Map;
import java.util.Set;

/**
 * Port for reading a loan's assigned collections officer from modules that must not depend on
 * {@code navix-collections} internals (notably {@code navix-loan}'s staff loan register).
 * Implemented by the collections module ({@code CollectionCaseDirectoryAdapter}); the bootable app
 * wires the bean by component scan — the mirror of {@link SettlementDirectory}, which covers the
 * same "loan → collection_case" seam for the approved-settlement figure instead of the assignee.
 *
 * <p>Deliberately <b>batched</b>, not per-loan: the one caller of this port ({@code
 * LoanRegisterService}) renders a whole register page — potentially every loan the platform has
 * ever disbursed — in one read, and a per-loan lookup would reintroduce the N+1 that service was
 * built to avoid.
 */
public interface CollectionCaseDirectory {

    /**
     * The assigned collections officer's staff id for each of {@code loanIds} that has an open
     * collection case with an assignee. Loans with no case, or a case with no assignee yet, are
     * simply absent from the returned map — callers should treat a missing key the same as "no
     * officer" rather than distinguishing "no case" from "unassigned case".
     *
     * @param loanIds the real (bigint) loan ids to resolve; an empty collection yields an empty map
     * @return loan id → assigned officer's staff id, only for loans that have one
     */
    Map<Long, Long> assignedOfficerByLoanId(Collection<Long> loanIds);

    /**
     * The real (bigint) loan ids whose collection case is currently assigned to {@code
     * officerStaffId}. The inverse direction of {@link #assignedOfficerByLoanId}, and it has to be
     * its own method rather than a filter over that one: the caller starts from a staffer, not from
     * a known set of loans, so answering it through the batched map would mean loading every loan on
     * the platform first.
     *
     * <p>This is what makes a Collection Executive's own worklist visible to them. {@code
     * CustomerService.scope()} otherwise derives a scoped staffer's book from the *credit*
     * assignment ({@code loan_application.assigned_executive_id}) and from lifecycle decisions,
     * neither of which a collections officer ever acquires — so without this they can see none of
     * the borrowers they are chasing.
     *
     * @param officerStaffId the collections officer's staff id; {@code null} yields an empty set
     * @return loan ids assigned to that officer, empty when they hold no cases
     */
    Set<Long> loanIdsAssignedTo(Long officerStaffId);

    /**
     * The loan ids whose case {@code recoveryOfficerStaffId} holds as RECOVERY officer on a case that
     * is in Recovery ({@link CollectionStage}). The recovery twin of {@link #loanIdsAssignedTo}.
     */
    default Set<Long> loanIdsInRecoveryAssignedTo(Long recoveryOfficerStaffId) {
        return Set.of();
    }

    /**
     * The recovery agency's book: LIVE loans (ACTIVE / OVERDUE / IN_COLLECTIONS) whose case the
     * Collection Head has sent to Recovery ({@link CollectionStage}). {@code recoveryOfficerStaffId} null = the whole book (the
     * Recovery Head); else only loans whose case that officer holds. Closed loans are never in it.
     */
    default Set<Long> recoveryBookLoanIds(Long recoveryOfficerStaffId) {
        return Set.of();
    }

    /** The customers behind {@link #recoveryBookLoanIds}. */
    default Set<Long> recoveryBookCustomerIds(Long recoveryOfficerStaffId) {
        return Set.of();
    }

    /**
     * Whether the loan has a collections payment (a field payment or a settlement instalment) still
     * awaiting the Collection Head or the Accountant. Such money is unreconciled, so it holds the
     * loan's NOC. Defaults to false so test doubles need not implement it.
     */
    /** Whether the loan's case has been SENT to Recovery by the Collection Head (V111). */
    default boolean inRecovery(Long loanId) {
        return false;
    }

    default boolean hasPendingPayment(Long loanId) {
        return false;
    }
}
