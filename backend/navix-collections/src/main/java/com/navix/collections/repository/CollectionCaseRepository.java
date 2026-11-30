package com.navix.collections.repository;

import com.navix.collections.entity.CollectionCase;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/** Persistence for {@link CollectionCase}. */
@Repository
public interface CollectionCaseRepository extends JpaRepository<CollectionCase, UUID> {

    /** One open case per real loan (bigint loan id). */
    Optional<CollectionCase> findByLoanId(Long loanId);

    /**
     * Every case whose {@code loan_id} is in {@code loanIds}, in one query — backs {@code
     * CollectionCaseDirectoryAdapter} so the staff loan register can resolve a whole page of loans'
     * assigned officers without a per-loan round trip. Callers MUST short-circuit on an empty
     * collection; {@code in ()} is not valid SQL.
     */
    List<CollectionCase> findByLoanIdIn(Collection<Long> loanIds);

    /**
     * The most recently opened case for a real loan (bigint loan id). {@code openCase} is
     * idempotent per loan under normal operation (it looks up {@link #findByLoanId} before
     * inserting), so duplicates should not occur — but there is no DB-level unique constraint
     * on {@code loan_id}, so a concurrent double-open is not structurally impossible. Ordering
     * by {@code createdAt} desc means a lookup by loan id always resolves deterministically to
     * the newest case rather than throwing on a non-unique result.
     */
    Optional<CollectionCase> findFirstByLoanIdOrderByCreatedAtDesc(Long loanId);

    /** Cases on an officer's worklist (bigint staff id). */
    List<CollectionCase> findByAssignedOfficerId(Long assignedOfficerId);

    /**
     * {@code [loan id, days past due today (IST)]} for each of {@code loanIds} — what the stage of each
     * case is read off ({@code CollectionStage}). Callers MUST short-circuit on an empty collection.
     */
    @org.springframework.data.jpa.repository.Query(nativeQuery = true, value =
            "select l.id, greatest(0, cast((now() at time zone 'Asia/Kolkata') as date) - l.due_date)"
            + " from loan l where l.id in (:loanIds) and l.due_date is not null")
    List<Object[]> dpdByLoanId(@org.springframework.data.repository.query.Param("loanIds") Collection<Long> loanIds);

    /** The recovery book's live loans (sent to Recovery), whole book. See {@code CollectionCaseDirectory#recoveryBookLoanIds}. */
    @org.springframework.data.jpa.repository.Query(nativeQuery = true, value = RECOVERY_BOOK
            + " select l.id from book l")
    List<Long> recoveryBookLoanIds();

    /** The recovery book's live loans held by one recovery officer. */
    @org.springframework.data.jpa.repository.Query(nativeQuery = true, value = RECOVERY_BOOK
            + " select l.id from book l join collection_case c on c.loan_id = l.id"
            + " where c.recovery_officer_id = :officer and c.sent_to_recovery_at is not null")
    List<Long> recoveryBookLoanIdsFor(@org.springframework.data.repository.query.Param("officer") Long officer);

    /** Customers behind the whole recovery book. */
    @org.springframework.data.jpa.repository.Query(nativeQuery = true, value = RECOVERY_BOOK
            + " select distinct l.customer_id from book l")
    List<Long> recoveryBookCustomerIds();

    /** Customers behind one recovery officer's part of the book. */
    @org.springframework.data.jpa.repository.Query(nativeQuery = true, value = RECOVERY_BOOK
            + " select distinct l.customer_id from book l join collection_case c on c.loan_id = l.id"
            + " where c.recovery_officer_id = :officer and c.sent_to_recovery_at is not null")
    List<Long> recoveryBookCustomerIdsFor(@org.springframework.data.repository.query.Param("officer") Long officer);

    /** Live loans whose case the Collection Head has SENT to Recovery (V111). */
    String RECOVERY_BOOK = "with book as (select l.id, l.customer_id from loan l"
            + " where l.status in ('ACTIVE', 'OVERDUE', 'IN_COLLECTIONS')"
            + " and exists (select 1 from collection_case rc where rc.loan_id = l.id"
            + " and rc.sent_to_recovery_at is not null))";

    /** Cases on a recovery executive's worklist (bigint staff id). */
    List<CollectionCase> findByRecoveryOfficerId(Long recoveryOfficerId);

    /** Cases on any of {@code officerIds}' worklists. Callers MUST short-circuit on an empty collection. */
    List<CollectionCase> findByAssignedOfficerIdIn(Collection<Long> officerIds);

    /** Cases held as RECOVERY officer by any of {@code officerIds}. Callers MUST short-circuit on an empty collection. */
    List<CollectionCase> findByRecoveryOfficerIdIn(Collection<Long> officerIds);
}
