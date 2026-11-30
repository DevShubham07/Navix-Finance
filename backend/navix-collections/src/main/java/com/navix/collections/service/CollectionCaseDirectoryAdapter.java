package com.navix.collections.service;

import com.navix.collections.entity.CollectionCase;
import com.navix.collections.repository.CollectionCaseRepository;
import com.navix.common.collections.CollectionCaseDirectory;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * Collections-module implementation of the {@link CollectionCaseDirectory} port: resolves a batch
 * of real loan ids to their assigned collections officer in one query. Mirrors {@link
 * SettlementDirectoryAdapter} (the same "loan → collection_case" seam, for the approved-settlement
 * figure instead) — wired by component scan, consumed by the loan module's staff loan register so
 * the "Officer" column can be filled without navix-loan depending on navix-collections.
 */
@Component
@RequiredArgsConstructor
public class CollectionCaseDirectoryAdapter implements CollectionCaseDirectory {

    private final CollectionCaseRepository caseRepository;
    private final com.navix.collections.repository.CollectionPaymentRepository paymentRepository;

    @Override
    @Transactional(readOnly = true)
    public Map<Long, Long> assignedOfficerByLoanId(Collection<Long> loanIds) {
        if (loanIds == null || loanIds.isEmpty()) {
            return Map.of();
        }
        List<CollectionCase> cases = caseRepository.findByLoanIdIn(loanIds);

        // A loan is not guaranteed to have exactly one case (see CollectionCaseRepository's
        // findFirstByLoanIdOrderByCreatedAtDesc javadoc) — group by loan id and keep the most
        // recently opened one, same tie-break as that method, then drop any without an assignee
        // yet rather than surfacing a null officer id in the map.
        Map<Long, CollectionCase> latestByLoanId = new HashMap<>();
        for (CollectionCase c : cases) {
            latestByLoanId.merge(c.getLoanId(), c,
                    (existing, candidate) -> candidate.getCreatedAt() != null
                            && (existing.getCreatedAt() == null
                                    || candidate.getCreatedAt().isAfter(existing.getCreatedAt()))
                            ? candidate
                            : existing);
        }

        // The officer is the one who owns the case in its loan's LIVE stage: the collection officer up
        // to DPD 7, the recovery officer from DPD 8 (CollectionStage). Before the handoff that is the
        // same answer this always gave.
        Map<Long, Integer> dpd = new HashMap<>();
        if (!latestByLoanId.isEmpty()) {
            for (Object[] row : caseRepository.dpdByLoanId(latestByLoanId.keySet())) {
                dpd.put(((Number) row[0]).longValue(), ((Number) row[1]).intValue());
            }
        }
        Map<Long, Long> result = new HashMap<>();
        for (CollectionCase c : latestByLoanId.values()) {
            Long owner = c.ownerFor(com.navix.common.collections.CollectionStage.of(dpd.getOrDefault(c.getLoanId(), 0)));
            if (owner != null) {
                result.put(c.getLoanId(), owner);
            }
        }
        return result;
    }

    @Override
    @Transactional(readOnly = true)
    public Set<Long> loanIdsAssignedTo(Long officerStaffId) {
        if (officerStaffId == null) {
            return Set.of();
        }
        // No "latest case wins" tie-break here, unlike above: that one has to pick ONE officer per
        // loan, whereas this only asks whether this officer holds a case on the loan at all. If a
        // duplicate case exists and either is theirs, the loan is theirs to work.
        return caseRepository.findByAssignedOfficerId(officerStaffId).stream()
                .map(CollectionCase::getLoanId)
                .filter(Objects::nonNull)
                .collect(Collectors.toSet());
    }

    @Override
    @Transactional(readOnly = true)
    public Set<Long> recoveryBookLoanIds(Long recoveryOfficerStaffId) {
        return Set.copyOf(recoveryOfficerStaffId == null ? caseRepository.recoveryBookLoanIds()
                : caseRepository.recoveryBookLoanIdsFor(recoveryOfficerStaffId));
    }

    @Override
    @Transactional(readOnly = true)
    public Set<Long> recoveryBookCustomerIds(Long recoveryOfficerStaffId) {
        return Set.copyOf(recoveryOfficerStaffId == null ? caseRepository.recoveryBookCustomerIds()
                : caseRepository.recoveryBookCustomerIdsFor(recoveryOfficerStaffId));
    }

    @Override
    @Transactional(readOnly = true)
    public Set<Long> loanIdsInRecoveryAssignedTo(Long recoveryOfficerStaffId) {
        if (recoveryOfficerStaffId == null) {
            return Set.of();
        }
        return caseRepository.findByRecoveryOfficerId(recoveryOfficerStaffId).stream()
                .map(CollectionCase::getLoanId)
                .filter(Objects::nonNull)
                .collect(Collectors.toSet());
    }

    @Override
    @Transactional(readOnly = true)
    public boolean hasPendingPayment(Long loanId) {
        if (loanId == null) {
            return false;
        }
        return paymentRepository.findByLoanIdOrderByRaisedAtDesc(loanId).stream()
                .anyMatch(p -> p.getStatus() != null && p.getStatus().isPending());
    }
}
