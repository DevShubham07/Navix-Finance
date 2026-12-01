package com.navix.collections.repository;

import com.navix.collections.entity.CollectionStageEvent;
import java.util.List;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;

public interface CollectionStageEventRepository extends JpaRepository<CollectionStageEvent, Long> {

    List<CollectionStageEvent> findByCaseIdOrderByCreatedAtDesc(UUID caseId);

    /** Whether {@code action} was already recorded on the case at or after {@code since} (the pay-link daily cap). */
    boolean existsByCaseIdAndActionAndCreatedAtGreaterThanEqual(UUID caseId, String action, java.time.Instant since);

    /**
     * Serialises a per-key daily cap (pay link per case, borrower complaints per customer) until the
     * transaction commits, so two simultaneous requests can't both pass a check-then-insert. The two-int
     * form is a separate key space from the single-bigint locks MandateRepository / MandateDebitRepository take.
     */
    @org.springframework.data.jpa.repository.Query(value = "select pg_advisory_xact_lock(?1, hashtext(?2))", nativeQuery = true)
    void lockDailyCap(int keySpace, String key);
}
