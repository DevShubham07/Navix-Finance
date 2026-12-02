package com.navix.loan.repository;

import com.navix.loan.entity.Mandate;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.stereotype.Repository;

/** Persistence for eMandate attempts (V82). */
@Repository
public interface MandateRepository extends JpaRepository<Mandate, Long> {

    /** The newest ACTIVE mandate with a UMRN; a newer revoked row cannot hide it. */
    Optional<Mandate> findFirstByCustomerIdAndStatusAndUmrnIsNotNullOrderByIdDesc(Long customerId, Mandate.Status status);

    /** The latest attempt, whatever its outcome — its attemptNo seeds the next one. */
    Optional<Mandate> findFirstByCustomerIdOrderByAttemptNoDesc(Long customerId);

    /** The latest attempt made on one application (the override gate must not look at other advances). */
    Optional<Mandate> findFirstByLoanApplicationIdOrderByAttemptNoDesc(Long loanApplicationId);

    /** Every attempt this customer has ever made, newest first — the staff history. */
    java.util.List<Mandate> findByCustomerIdOrderByAttemptNoDesc(Long customerId);

    /** Every attempt on one application, newest first — what init re-checks before filing another. */
    java.util.List<Mandate> findByLoanApplicationIdOrderByAttemptNoDesc(Long loanApplicationId);

    /** Attempts filed against ONE application — the cap that stops a borrower-driven create loop. */
    long countByLoanApplicationId(Long loanApplicationId);

    Optional<Mandate> findByCustomerRefNumber(String customerRefNumber);

    /**
     * Rows whose stored state may be stale, least-recently-refreshed first: a pending attempt whose authorisation
     * link has run out (Digio expires it, but nothing re-read it until a borrower or staffer came back), and an
     * ACTIVE one the destination bank has not approved yet (a Kotak mandate sat at {@code ack_received} for a
     * month and every debit on it was refused). Never a cancelled row.
     */
    @Query("select m from Mandate m where m.cancelledAt is null and ((m.status = ?1 and m.createdAt < ?2)"
            + " or (m.status = ?3 and (m.digioBankState is null or m.digioBankState <> 'register_success')))"
            + " order by coalesce(m.updatedAt, m.createdAt), m.id")
    java.util.List<Mandate> findStaleForRefresh(Mandate.Status pending, java.time.Instant pendingCreatedBefore,
                                                Mandate.Status active, org.springframework.data.domain.Pageable page);

    Optional<Mandate> findByDigioMandateId(String digioMandateId);

    /**
     * Serialises mandate registration for one customer until this transaction commits. Held for the whole
     * transaction, so a concurrent {@code init} waits rather than filing a second real NPCI mandate under
     * the same CRN. Works on a customer with no attempt yet — a row lock would not.
     */
    @Query(value = "select pg_advisory_xact_lock(?1)", nativeQuery = true)
    void lockCustomer(long customerId);
}
