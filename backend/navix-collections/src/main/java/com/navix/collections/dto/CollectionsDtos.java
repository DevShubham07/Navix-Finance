package com.navix.collections.dto;

import com.navix.common.collections.CollectionStage;

import com.navix.common.storage.DocumentStoragePort;
import com.navix.collections.domain.DpdBucket;
import com.navix.collections.entity.InteractionLog;
import com.navix.common.loan.LoanSummary;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;

import java.time.Instant;
import java.time.LocalDate;
import java.util.UUID;

/**
 * Request/response DTOs for the collections module. All monetary fields are
 * <b>integer paise</b>. Case/settlement views are enriched with real loan,
 * borrower, and staff detail by the services (they need cross-module
 * collaborators), so — unlike before — they have no entity {@code of(...)} factory.
 */
public final class CollectionsDtos {

    private CollectionsDtos() {
        // container for nested DTO records
    }

    /** Open a collection case for a real (collectible) loan. */
    public record OpenCaseRequest(@NotNull Long loanId) {
    }

    /** Send loans to Recovery (Collection Head / ADMIN). {@code note} is optional context for the agency. */
    public record SendToRecoveryRequest(@NotNull java.util.List<Long> loanIds, String note) {
    }

    /** Take a case back from Recovery. {@code note} (the reason) is required. */
    public record RecallFromRecoveryRequest(String note) {
    }

    /** Assign a collections officer (a real ACTIVE staff id) to a case. */
    public record AssignOfficerRequest(@NotNull Long officerId) {
    }

    /**
     * Log a borrower interaction. When {@code outcome} is {@code PAID} a non-blank
     * {@code proofRef} is required (enforced in the service).
     */
    public record LogInteractionRequest(
            @NotBlank String type,
            @NotBlank String outcome,
            LocalDate promiseToPayDate,
            String proofRef) {
    }

    /** Officer proposes a partial settlement (amount in paise). */
    public record ProposeSettlementRequest(@Positive long settlementAmountPaise) {
    }

    /** Collection Head / ADMIN closes a part-paid loan at what was already paid; {@code note} is the reason. */
    public record SettleAtPaidRequest(@NotBlank String note) {
    }

    /**
     * What settle-at-paid would do on a case, for the confirmation dialog: the verified amount paid
     * (which becomes the settlement figure), the balance owed today (which is waived), and — when the
     * action is not available — why ({@code blockCode} + {@code blockMessage}). All money in paise.
     */
    public record SettleAtPaidPreview(
            java.util.UUID caseId,
            Long loanId,
            long paidPaise,
            long outstandingPaise,
            long grossDuePaise,
            boolean eligible,
            String blockCode,
            String blockMessage,
            /** PROPOSED settlements the close will reject — shown as a warning, never a block. */
            java.util.List<SettlementView> pendingProposals) {
    }

    /**
     * A row in the collections worklist: the case plus enough real loan/borrower
     * detail to render the list. DPD and bucket are computed live from the loan's
     * due date. Loan-derived fields are null if the loan can't be resolved.
     */
    public record CaseView(
            UUID id,
            Long loanId,
            Long assignedOfficerId,
            String assignedOfficerName,
            Instant createdAt,
            int dpd,
            DpdBucket bucket,
            String loanStatus,
            String borrowerName,
            Long outstandingPaise,
            LocalDate dueDate,
            CollectionStage stage) {
    }

    /**
     * A row in the collections pre-due watchlist: a live loan whose repayment date has not arrived.
     *
     * <p>Deliberately NOT a {@link CaseView}. There is no case behind one of these and so no case
     * id, and handing back a {@code CaseView} with a null {@code id} would let a caseless loan pass
     * for a case everywhere the worklist is consumed -- including the assign control on
     * /staff/applications, which matches cases to rows by {@code loanId}.
     *
     * <p>{@code daysToDue} is always positive (the query only returns loans still ahead of their
     * due date) and, like the DPD bucket, is computed on read and never stored.
     */
    public record UpcomingLoanView(
            Long loanId,
            Long customerId,
            String borrowerName,
            Long outstandingPaise,
            LocalDate dueDate,
            int daysToDue,
            String loanStatus) {
    }

    /**
     * A row on the collections worklist — <b>one per live loan</b>, not per case.
     *
     * <p>The worklist is loan-driven on purpose. It used to list {@code collection_case} rows, and
     * nothing created those automatically, so a borrower ten days past due whom nobody had clicked
     * "Open case" on appeared in no DPD bucket at all. The case is now an internal bookkeeping row
     * created behind the first real action (assign, log an interaction, propose a settlement); the
     * worklist shows the debt whether or not one exists yet, which is why every case field here is
     * nullable.
     *
     * <p>{@code loan} carries the full borrower + money snapshot so the register can render name,
     * masked PAN, employer, salary, principal and outstanding without a second call.
     */
    public record WorklistRow(
            Long loanId,
            int dpd,
            DpdBucket bucket,
            boolean preDue,
            UUID caseId,
            Long assignedOfficerId,
            String assignedOfficerName,
            Instant caseOpenedAt,
            String creditDecidedByName,
            String disbursedByName,
            LoanSummary loan,
            com.navix.common.loan.TrustSignals trust,
            CollectionStage stage,
            String collectionOfficerName,
            /** The recovery officer once the case is in Recovery (null = the Recovery Head's "Unallocated"). */
            String recoveryOfficerName,
            /** When the Collection Head sent the case to Recovery; null = Collection stage. */
            Instant sentToRecoveryAt,
            /** The customer's newest mandate: ACTIVE / PENDING_AUTHORIZATION / ... / CANCELLED; null = none, or hidden from the agency. */
            String mandateStatus,
            /** The loan's newest NACH debit status; null = none, or hidden from the agency. */
            String lastDebitStatus,
            Instant lastDebitAt,
            /** An OPEN / IN_PROGRESS complaint exists for this loan (or the customer, when not tied to a loan). */
            boolean openComplaint) {
    }

    /**
     * Full case detail: the case, live DPD/bucket, the resolved officer name, and
     * the complete {@link LoanSummary} (loan figures + borrower). {@code loan} is
     * null only if the linked loan no longer resolves.
     */
    public record CaseDetailView(
            UUID id,
            Long loanId,
            Long assignedOfficerId,
            String assignedOfficerName,
            Instant createdAt,
            int dpd,
            DpdBucket bucket,
            LoanSummary loan,
            CollectionStage stage,
            Long collectionOfficerId,
            String collectionOfficerName,
            Long recoveryOfficerId,
            String recoveryOfficerName,
            /** When the Collection Head sent the case to Recovery; null = Collection stage. */
            Instant sentToRecoveryAt,
            String sentToRecoveryByName) {
    }

    /** One action on a case (the append-only collection_stage_event trail): send/recall, assignment, payment, ... */
    public record StageEventView(
            String action,
            int dpd,
            Long actorId,
            String actorName,
            String actorRole,
            String note,
            Instant at,
            Long fromOfficerId,
            String fromOfficerName,
            Long toOfficerId,
            String toOfficerName) {
    }

    /** Outcome of a bulk "Send to Recovery": the loans sent, and each loan skipped with why. */
    public record RecoveryHandoverResult(
            java.util.List<Long> sent,
            java.util.List<Skipped> skipped) {

        public record Skipped(Long loanId, String code, String message) {
        }
    }

    public record InteractionView(
            UUID id,
            UUID collectionCaseId,
            String type,
            String outcome,
            LocalDate promiseToPayDate,
            String proofRef,
            String proofUrl,
            Instant loggedAt) {

        public static InteractionView of(InteractionLog l, DocumentStoragePort storage) {
            return new InteractionView(l.getId(), l.getCollectionCaseId(), l.getType(),
                    l.getOutcome(), l.getPromiseToPayDate(), l.getProofRef(),
                    presignProof(storage, l.getProofRef()), l.getLoggedAt());
        }
    }

    /**
     * A presigned GET for a proof that is an uploaded screenshot, else null (a UTR or a note is
     * shown as text). Only a repayment-proof upload is presigned — the same rule as
     * {@code RepaymentService.isProofKey}, so a typed key can never fetch some other document.
     */
    public static String presignProof(DocumentStoragePort storage, String ref) {
        return ref != null && ref.startsWith("loan/repayment-proof/") && !ref.contains("..")
                ? storage.presignDownload(ref) : null;
    }

    /**
     * A settlement with proposer/approver/rejecter resolved to real staff names (the bigint
     * ids are kept too) plus its maker-checker {@code status}. Built by {@code SettlementService}.
     *
     * <p>The trailing fields describe the borrower and loan behind the case, so the approver sees
     * who is being settled and against what balance without opening the case. They are null (and
     * {@code dpd} zero) when the loan cannot be resolved.
     */
    public record SettlementView(
            UUID id,
            UUID collectionCaseId,
            Long settlementAmountPaise,
            Long proposedBy,
            String proposedByName,
            Long approvedBy,
            String approvedByName,
            Long rejectedBy,
            String rejectedByName,
            String status,
            Instant createdAt,
            Instant approvedAt,
            Instant rejectedAt,
            Long loanId,
            Long customerId,
            String borrowerName,
            String mobile,
            String loanStatus,
            Long principalPaise,
            Long outstandingPaise,
            LocalDate dueDate,
            int dpd,
            DpdBucket bucket,
            // Customer-tab details.
            String pan,
            String email,
            String employer,
            String employmentStatus,
            Long monthlySalaryPaise,
            String salaryBank,
            String accountNumber,
            String ifsc,
            Long bureauScore,
            String assignedOfficerName,
            // Loan + itemised dues (see LoanDues): the cost make-up behind outstandingPaise.
            LocalDate disbursedOn,
            Long netDisbursedPaise,
            Long interestPaise,
            Integer interestDays,
            Long penaltyPaise,
            Integer penaltyDays,
            Long paidPaise,
            Long grossDuePaise,
            // Collection, or Recovery once the Collection Head sent the case there (ADMIN decides its money).
            CollectionStage stage) {
    }

    /** Live DPD helper result: days-past-due plus the derived bucket. */
    public record DpdView(LocalDate dueDate, LocalDate asOf, int dpd, DpdBucket bucket) {
    }

    // ---- collections payments (V47) ---------------------------------------------------

    /**
     * A collections officer records what the borrower paid. {@code kind} is one of
     * {@code PART_PAYMENT} / {@code FULL_PAYMENT} / {@code SETTLEMENT}; a settlement must have an
     * open settlement on the case, named by {@code settlementId} when there is more than one.
     *
     * <p>{@code proofRef} is deliberately free text — collections proof is flexible (a screenshot
     * key, a UTR, or the officer's own note), an existing product rule.
     */
    public record RaiseCollectionPaymentRequest(
            @NotBlank String kind,
            @Positive long amountPaise,
            LocalDate paidOn,
            String txnRef,
            String proofRef,
            UUID settlementId) {
    }

    /** The Accountant's decision on a collections payment; {@code remarks} required on a reject. */
    public record ValidateCollectionPaymentRequest(@NotNull Boolean accept, String remarks) {
    }

    /** The Collection Head's reject of a PENDING_HEAD payment; remarks are checked in the service. */
    public record HeadRejectCollectionPaymentRequest(String remarks) {
    }

    /**
     * A collections payment with its approval chain resolved to real staff names. {@code status} is
     * the source of truth ({@code PENDING_HEAD} → {@code PENDING_ACCOUNTANT} → {@code VALIDATED} /
     * {@code REJECTED}); {@code ledgerPaymentId} is the loan-ledger payment the validation minted,
     * and is null for anything that has not been validated.
     */
    public record CollectionPaymentView(
            UUID id,
            UUID collectionCaseId,
            Long loanId,
            String kind,
            Long amountPaise,
            LocalDate paidOn,
            String txnRef,
            String proofRef,
            String proofUrl,
            UUID settlementId,
            String status,
            Long raisedBy,
            String raisedByName,
            Instant raisedAt,
            Long validatedBy,
            String validatedByName,
            Instant validatedAt,
            String remarks,
            Long ledgerPaymentId,
            String borrowerName,
            // Collection (the Collection Head releases) or Recovery (ADMIN releases).
            CollectionStage stage) {
    }
}
