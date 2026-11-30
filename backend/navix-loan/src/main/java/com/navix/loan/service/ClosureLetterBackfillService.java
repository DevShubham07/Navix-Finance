package com.navix.loan.service;

import com.navix.common.loan.LoanDirectory;
import com.navix.loan.domain.LoanStatus;
import com.navix.loan.entity.Loan;
import com.navix.loan.entity.LoanApplication;
import com.navix.loan.repository.ApplicationDocumentRepository;
import com.navix.loan.repository.LoanApplicationRepository;
import com.navix.loan.repository.LoanRepository;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;

/**
 * One-off ADMIN backfill: files the NOC — or, for a settled loan, the Settlement Closure Letter <b>and</b>
 * the Settlement Letter — in the documents of every closed loan that is missing them (loans closed
 * before letters were kept, V106). Those borrowers got the certificate on their closing e-mail, but it
 * was rendered on the fly and never stored.
 *
 * <p><b>Sends nothing</b>: it renders and files ({@link LoanDirectory#closureCertificate} →
 * {@link LoanLetterArchive}), never e-mails. Skips a loan whose application already holds a closure
 * letter, and one whose payments are not reconciled ({@link NocService#holdReason}) — the same rule as
 * the download, so no certificate states "no dues" while money is unresolved. Runs in batches behind a
 * loan-id cursor so each request stays well inside the load balancer's timeout; held loans are skipped
 * by the cursor, not retried in a loop.
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class ClosureLetterBackfillService {

    public static final int MAX_BATCH = 500;

    private static final List<String> CLOSURE_TYPES =
            List.of(LoanLetterArchive.NOC, LoanLetterArchive.SETTLEMENT_CLOSURE_LETTER);

    private final LoanRepository loanRepository;
    private final LoanApplicationRepository applicationRepository;
    private final ApplicationDocumentRepository documentRepository;
    private final NocService nocService;
    private final LoanDirectory loanDirectory;
    private final RepaymentService repaymentService;
    private final SettlementLetterService settlementLetterService;

    private static final List<String> SETTLEMENT_LETTER_TYPE = List.of(LoanLetterArchive.SETTLEMENT_LETTER);

    /** How many closed loans there are, and how many already hold a filed closure letter. */
    public record Status(long closedLoans, long withLetter, long withoutLetter) {
    }

    /**
     * One batch's outcome. {@code nextAfterLoanId} is the cursor for the next call; null when this was
     * the last batch.
     */
    public record Batch(int examined, int filed, int alreadyFiled, int noApplication, int held,
                        Map<String, Integer> heldByReason, int failed, Long nextAfterLoanId) {
    }

    public Status status() {
        long closed = loanRepository.countByStatus(LoanStatus.CLOSED);
        long with = loanRepository.countWithApplicationDocument(LoanStatus.CLOSED, CLOSURE_TYPES);
        return new Status(closed, with, Math.max(0, closed - with));
    }

    public Batch run(long afterLoanId, int limit) {
        int size = Math.max(1, Math.min(limit, MAX_BATCH));
        List<Loan> loans = loanRepository.findByStatusAndIdGreaterThanOrderByIdAsc(
                LoanStatus.CLOSED, afterLoanId, PageRequest.of(0, size));
        int filed = 0;
        int already = 0;
        int noApp = 0;
        int failed = 0;
        Map<String, Integer> held = new TreeMap<>();
        for (Loan loan : loans) {
            try {
                Long appId = applicationRepository.findByLoanId(loan.getId()).map(LoanApplication::getId).orElse(null);
                if (appId == null) {
                    noApp++;
                    continue;
                }
                boolean settled = repaymentService.approvedSettlementAmount(loan.getId()).isPresent();
                boolean needClosure = !documentRepository.existsByApplicationIdAndDocTypeIn(appId, CLOSURE_TYPES);
                boolean needSettlementLetter = settled
                        && !documentRepository.existsByApplicationIdAndDocTypeIn(appId, SETTLEMENT_LETTER_TYPE);
                if (!needClosure && !needSettlementLetter) {
                    already++;
                    continue;
                }
                Optional<NocService.HoldReason> hold = nocService.holdReason(loan);
                if (hold.isPresent()) {
                    held.merge(hold.get().name(), 1, Integer::sum);
                    continue;
                }
                if (needClosure) {
                    loanDirectory.closureCertificate(loan.getId()); // renders and files it
                }
                if (needSettlementLetter) {
                    settlementLetterService.render(loan); // renders and files it
                }
                if ((!needClosure || documentRepository.existsByApplicationIdAndDocTypeIn(appId, CLOSURE_TYPES))
                        && (!needSettlementLetter
                            || documentRepository.existsByApplicationIdAndDocTypeIn(appId, SETTLEMENT_LETTER_TYPE))) {
                    filed++;
                } else {
                    failed++;
                }
            } catch (RuntimeException e) {
                failed++;
                log.warn("Closure-letter backfill failed loanId={}: {}", loan.getId(), e.toString());
            }
        }
        int heldTotal = held.values().stream().mapToInt(Integer::intValue).sum();
        Long next = loans.size() < size ? null : loans.get(loans.size() - 1).getId();
        log.info("Closure-letter backfill batch after {}: {} examined, {} filed, {} already, {} held, {} failed",
                afterLoanId, loans.size(), filed, already, heldTotal, failed);
        return new Batch(loans.size(), filed, already, noApp, heldTotal, held, failed, next);
    }
}
