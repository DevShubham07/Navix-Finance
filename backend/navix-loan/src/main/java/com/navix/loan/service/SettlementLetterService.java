package com.navix.loan.service;

import com.navix.common.collections.ApprovedSettlement;
import com.navix.common.exception.BusinessException;
import com.navix.loan.domain.LoanStatus;
import com.navix.loan.entity.CustomerProfile;
import com.navix.loan.entity.Loan;
import com.navix.loan.entity.LoanApplication;
import com.navix.loan.pdf.SettlementLetterPdfRenderer;
import com.navix.loan.repository.LoanApplicationRepository;
import java.time.LocalDate;
import java.time.ZoneId;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Builds the Settlement Letter for a loan's operative approved settlement (the most recently
 * approved one). The figures come from the one outstanding formula
 * ({@link RepaymentService#outstandingBreakdownAsOf}), so the letter agrees with the repay page and
 * collections: total dues are principal + interest + late penalty accrued as of the approval day.
 * Each render is also filed in the application's documents ({@link LoanLetterArchive}).
 */
@Service
@RequiredArgsConstructor
public class SettlementLetterService {

    private static final ZoneId IST = ZoneId.of("Asia/Kolkata");

    private final RepaymentService repaymentService;
    private final LoanApplicationRepository applicationRepository;
    private final CustomerReviewService reviewService;
    private final SettlementLetterPdfRenderer renderer;
    private final LoanLetterArchive letterArchive;

    /**
     * @throws BusinessException {@code NO_APPROVED_SETTLEMENT} when the loan has no approved settlement;
     *                           {@code SETTLEMENT_NEEDS_REVIEW} when more was paid than the settlement amount
     */
    @Transactional(readOnly = true)
    public byte[] render(Loan loan) {
        ApprovedSettlement settlement = repaymentService.approvedSettlement(loan.getId())
                .orElseThrow(() -> new BusinessException("NO_APPROVED_SETTLEMENT",
                        "There is no approved settlement on this loan"));
        LocalDate approvedOn = settlement.approvedAt() != null
                ? settlement.approvedAt().atZone(IST).toLocalDate() : LocalDate.now(IST);
        var atApproval = repaymentService.outstandingBreakdownAsOf(loan, approvedOn);
        long totalDues = loan.getPrincipal() + atApproval.interestPaise() + atApproval.penaltyPaise();
        long paid = repaymentService.outstandingBreakdownAsOf(loan, null).verifiedPaise();
        if (paid > settlement.amountPaise()) {
            // The letter would state a settlement the payments contradict (NocService.SETTLEMENT_NEEDS_REVIEW).
            throw new BusinessException("SETTLEMENT_NEEDS_REVIEW", "The settlement amount on this loan is under review");
        }
        Long applicationId = applicationRepository.findByLoanId(loan.getId())
                .map(LoanApplication::getId).orElse(null);
        String name = reviewService.latestProfile(loan.getCustomerId())
                .map(CustomerProfile::getFullName).orElse(null);
        byte[] pdf = renderer.render(new SettlementLetterPdfRenderer.Terms(loan.getId(), applicationId, name,
                loan.getPrincipal(), loan.getDisbursedOn(), loan.getDueDate(), approvedOn, totalDues,
                settlement.amountPaise(), paid,
                loan.getStatus() == LoanStatus.CLOSED ? loan.getClosedOn() : null,
                repaymentService.verifiedPaymentLines(loan.getId())));
        // Every generation is filed in the documents (the latest copy replaces the previous one).
        letterArchive.archive(applicationId, LoanLetterArchive.SETTLEMENT_LETTER,
                SettlementLetterPdfRenderer.fileName(loan.getId()), pdf);
        return pdf;
    }
}
