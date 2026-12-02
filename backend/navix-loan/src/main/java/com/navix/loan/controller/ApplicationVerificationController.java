package com.navix.loan.controller;

import com.navix.common.exception.BusinessException;
import com.navix.common.security.ActorContext;
import com.navix.common.verification.OtpVerifierPort;
import com.navix.common.web.ApiResponse;
import com.navix.loan.dto.VerificationDtos.AddressVerifyRequest;
import com.navix.loan.dto.VerificationDtos.AgreementRequest;
import com.navix.loan.dto.VerificationDtos.BureauConsentRequest;
import com.navix.loan.dto.VerificationDtos.BureauChallengeAnswerRequest;
import com.navix.loan.dto.VerificationDtos.BureauPullRequest;
import com.navix.loan.dto.VerificationDtos.DigilockerInitRequest;
import com.navix.loan.dto.VerificationDtos.EmailOtpVerifyRequest;
import com.navix.loan.dto.VerificationDtos.EmailVerifyRequest;
import com.navix.loan.dto.VerificationDtos.PanVerifyRequest;
import com.navix.loan.dto.VerificationDtos.PennyDropVerifyRequest;
import com.navix.loan.dto.VerificationDtos.PresignUploadRequest;
import com.navix.loan.dto.VerificationDtos.SalaryVerifyRequest;
import com.navix.loan.dto.VerificationDtos.SelfieVerifyRequest;
import com.navix.loan.dto.VerificationDtos.UploadedDocumentsRequest;
import com.navix.loan.service.AccountAggregatorService;
import com.navix.loan.service.AccountAggregatorService.AaLink;
import com.navix.loan.service.AccountAggregatorService.AaView;
import com.navix.loan.service.ApplicationFlowService;
import com.navix.loan.service.ApplicationVerificationService;
import com.navix.loan.service.ApplicationVerificationService.PresignedUpload;
import com.navix.loan.service.ApplicationVerificationService.StepResult;
import com.navix.loan.service.PennyDropGuard;
import jakarta.validation.Valid;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * Borrower onboarding verification API (the 9 real steps + agreement). Every endpoint
 * is borrower-only and ownership-checked: a BORROWER may act only on their own
 * application (ADMIN may act on any, for support). Results are the verification
 * service's borrower-safe {@link StepResult}s.
 */
@RestController
@RequestMapping("/api/applications/{id}/verify")
@RequiredArgsConstructor
public class ApplicationVerificationController {

    private final ApplicationVerificationService verification;
    private final ApplicationFlowService flow;
    private final PennyDropGuard pennyDropGuard;
    private final AccountAggregatorService accountAggregator;

    @PostMapping("/pan")
    public ApiResponse<StepResult> pan(@PathVariable Long id, @Valid @RequestBody PanVerifyRequest req) {
        authorize(id);
        // Only the PAN on the caller's own profile is checked (the body value is ignored): otherwise
        // this is a billable PAN-to-identity lookup for anyone's PAN.
        return ApiResponse.ok(forReader(verification.verifyPan(id, verification.ownPan(id))));
    }

    @PostMapping("/email")
    public ApiResponse<StepResult> email(@PathVariable Long id, @Valid @RequestBody EmailVerifyRequest req) {
        authorize(id);
        return ApiResponse.ok(forReader(verification.verifyEmail(id, req.officialEmail())));
    }

    /** Sends the personal-email OTP — additive to (and separate from) the official-email check above. */
    @PostMapping("/email/otp")
    public ApiResponse<OtpVerifierPort.OtpRequestResult> requestPersonalEmailOtp(@PathVariable Long id) {
        authorize(id);
        return ApiResponse.ok(verification.requestPersonalEmailOtp(id));
    }

    /** OTP-verified ownership of the borrower's personal email. */
    @PostMapping("/email/otp/confirm")
    public ApiResponse<StepResult> confirmPersonalEmailOtp(
            @PathVariable Long id, @Valid @RequestBody EmailOtpVerifyRequest req) {
        authorize(id);
        return ApiResponse.ok(verification.verifyPersonalEmailOtp(id, req.otp()));
    }

    /** Sends the official/work-email OTP — inbox control, separate from the employer check above. */
    @PostMapping("/official-email/otp")
    public ApiResponse<OtpVerifierPort.OtpRequestResult> requestOfficialEmailOtp(@PathVariable Long id) {
        authorize(id);
        return ApiResponse.ok(verification.requestOfficialEmailOtp(id));
    }

    /** OTP-verified ownership of the borrower's official/work email. */
    @PostMapping("/official-email/otp/confirm")
    public ApiResponse<StepResult> confirmOfficialEmailOtp(
            @PathVariable Long id, @Valid @RequestBody EmailOtpVerifyRequest req) {
        authorize(id);
        return ApiResponse.ok(verification.verifyOfficialEmailOtp(id, req.otp()));
    }

    @PostMapping("/address")
    public ApiResponse<StepResult> address(@PathVariable Long id, @RequestBody AddressVerifyRequest req) {
        authorize(id);
        // Geo tagging is mandatory: the typed-address fallback is retired, so no coordinates, no step.
        if (req.latitude() == null || req.longitude() == null) {
            throw new BusinessException("LOCATION_REQUIRED",
                    "Allow location access on this device to verify your current address.");
        }
        return ApiResponse.ok(verification.verifyAddress(id, req.latitude(), req.longitude()));
    }

    /** Offer journey: the Aadhaar number of a borrower whose file has none (a reborrow). */
    @PostMapping("/aadhaar-number")
    public ApiResponse<StepResult> aadhaarNumber(@PathVariable Long id, @RequestBody AadhaarNumberRequest req) {
        authorize(id);
        return ApiResponse.ok(forReader(verification.confirmOfferAadhaar(id, req.aadhaar())));
    }

    public record AadhaarNumberRequest(String aadhaar) {
    }

    @PostMapping("/digilocker/init")
    public ApiResponse<StepResult> digilockerInit(@PathVariable Long id,
                                                  @Valid @RequestBody DigilockerInitRequest req) {
        authorize(id);
        return ApiResponse.ok(verification.digilockerInit(id, req.redirectUrl()));
    }

    @GetMapping("/digilocker/status")
    public ApiResponse<StepResult> digilockerStatus(@PathVariable Long id) {
        authorize(id);
        return ApiResponse.ok(verification.digilockerStatus(id));
    }

    @PostMapping("/digilocker/complete")
    public ApiResponse<StepResult> digilockerComplete(@PathVariable Long id) {
        authorize(id);
        return ApiResponse.ok(verification.digilockerComplete(id));
    }

    @PostMapping("/bureau")
    public ApiResponse<StepResult> bureau(@PathVariable Long id,
                                          @RequestBody(required = false) BureauPullRequest req) {
        authorize(id);
        return ApiResponse.ok(forReader(verification.pullBureau(id, req == null ? null : req.otp())));
    }

    /**
     * Answer the pending bureau KBA question. Guarded exactly like every other borrower verify call
     * (owns-the-application or ADMIN). The heavy lifting - and the billing guards - live in the
     * service; see {@code ApplicationVerificationService.answerBureauChallenge}.
     */
    @PostMapping("/bureau/challenge/answer")
    public ApiResponse<StepResult> bureauChallengeAnswer(
            @PathVariable Long id, @Valid @RequestBody BureauChallengeAnswerRequest req) {
        authorize(id);
        return ApiResponse.ok(forReader(verification.answerBureauChallenge(id, req.answer())));
    }

    /**
     * Mint a fresh bureau KBA question. THE ONLY borrower-reachable billable call in this flow - it
     * must stay bound to an explicit user action, never a page load or a poll.
     */
    @PostMapping("/bureau/challenge/refresh")
    public ApiResponse<StepResult> bureauChallengeRefresh(@PathVariable Long id) {
        authorize(id);
        return ApiResponse.ok(forReader(verification.refreshBureauChallenge(id)));
    }

    /** The borrower cannot answer - flag it for the credit team and let them continue. */
    @PostMapping("/bureau/challenge/skip")
    public ApiResponse<StepResult> bureauChallengeSkip(@PathVariable Long id) {
        authorize(id);
        return ApiResponse.ok(forReader(verification.skipBureauChallenge(id)));
    }

    @PostMapping("/salary")
    public ApiResponse<StepResult> salary(@PathVariable Long id, @Valid @RequestBody SalaryVerifyRequest req) {
        authorize(id);
        return ApiResponse.ok(verification.verifySalary(id, req.monthlySalaryPaise(), req.slipObjectKeys(), req.salaryCreditDay(),
                req.filePassword()));
    }

    /**
     * EPFO/UAN employment verification. Takes no body — every input (PAN, mobile, name, DOB, declared
     * employer) is already on the stored profile from the PAN and intake steps.
     */
    @PostMapping("/employment")
    public ApiResponse<StepResult> employment(@PathVariable Long id) {
        authorize(id);
        return ApiResponse.ok(verification.verifyEmployment(id));
    }

    @PostMapping("/penny-drop")
    public ApiResponse<StepResult> pennyDrop(@PathVariable Long id, @Valid @RequestBody PennyDropVerifyRequest req) {
        authorize(id);
        // Same 3-strikes / 12-hour lock the offer journey's account check runs under: each call is a
        // billable provider penny drop that names the account holder.
        Long customerId = flow.customerIdOf(id);
        if (pennyDropGuard.lockedUntil(customerId).isPresent()) {
            throw new BusinessException("PENNY_DROP_LOCKED", "Too many failed attempts. Please try again after "
                    + PennyDropGuard.LOCK.toHours() + " hours.");
        }
        StepResult result = verification.verifyPennyDrop(id, req.accountNumber(), req.ifsc());
        pennyDropGuard.record(customerId, id, req.accountNumber(), req.ifsc(),
                ApplicationVerificationService.PASS.equals(result.status()),
                ApplicationVerificationService.PASS.equals(result.status()) ? null : result.message());
        return ApiResponse.ok(forReader(result));
    }

    @PostMapping("/selfie")
    public ApiResponse<StepResult> selfie(@PathVariable Long id, @Valid @RequestBody SelfieVerifyRequest req) {
        authorize(id);
        return ApiResponse.ok(verification.verifySelfie(id, req.selfieObjectKey()));
    }

    /** Primary selfie path: start the Signzy liveness video journey (returns derived.videoUrl / .fallback). */
    @PostMapping("/selfie/liveness/init")
    public ApiResponse<StepResult> selfieLivenessInit(@PathVariable Long id) {
        authorize(id);
        return ApiResponse.ok(verification.selfieLivenessInit(id));
    }

    /** Poll the liveness journey result (PENDING until the borrower finishes; then PASS/REVIEW). */
    @GetMapping("/selfie/liveness/status")
    public ApiResponse<StepResult> selfieLivenessStatus(@PathVariable Long id) {
        authorize(id);
        return ApiResponse.ok(verification.selfieLivenessResult(id));
    }

    @PostMapping("/agreement")
    public ApiResponse<StepResult> agreement(@PathVariable Long id, @RequestBody AgreementRequest req) {
        authorize(id);
        return ApiResponse.ok(verification.recordAgreement(id, req.versions()));
    }

    /** Sends the bureau-consent OTP — a purpose-dedicated code, isolated from the login OTP. */
    @PostMapping("/bureau-consent/otp")
    public ApiResponse<OtpVerifierPort.OtpRequestResult> requestBureauConsentOtp(@PathVariable Long id) {
        authorize(id);
        return ApiResponse.ok(verification.requestBureauConsentOtp(id));
    }

    /** OTP-verified credit-bureau consent — runs before the PAN fetch in the borrower wizard. */
    @PostMapping("/bureau-consent")
    public ApiResponse<StepResult> bureauConsent(@PathVariable Long id,
                                                 @Valid @RequestBody BureauConsentRequest req) {
        authorize(id);
        return ApiResponse.ok(verification.recordBureauConsent(id, req.otp(), req.consentText()));
    }

    /**
     * The manual Aadhaar-upload alternative to DigiLocker: the borrower has already uploaded
     * {@code AADHAAR_FRONT} + {@code AADHAAR_BACK} via {@code /documents}, and this records the
     * card as awaiting the Disbursement Head's review instead of a DigiLocker pull.
     */
    @PostMapping("/aadhaar-manual")
    public ApiResponse<StepResult> aadhaarManual(@PathVariable Long id) {
        authorize(id);
        return ApiResponse.ok(verification.recordAadhaarProofPending(id));
    }

    @GetMapping("/summary")
    public ApiResponse<List<StepResult>> summary(@PathVariable Long id) {
        authorize(id);
        return ApiResponse.ok(verification.summary(id));
    }

    /** App-scoped presigned PUT target for a browser upload (salary slip / selfie). */
    @PostMapping("/presign-upload")
    public ApiResponse<PresignedUpload> presignUpload(@PathVariable Long id,
                                                      @Valid @RequestBody PresignUploadRequest req) {
        authorize(id);
        return ApiResponse.ok(verification.presignUpload(id, req.docType(), req.fileName(), req.contentType()));
    }

    /** Persist already-uploaded S3 keys as documents under an allow-listed docType (e.g. the 6-month
     *  bank-statement upload on the bank-details page). Generic counterpart to {@code /salary}'s
     *  hardcoded SALARY_SLIP persistence — no verification step is recorded. */
    @PostMapping("/documents")
    public ApiResponse<Void> uploadedDocuments(@PathVariable Long id,
                                               @Valid @RequestBody UploadedDocumentsRequest req) {
        authorize(id);
        verification.saveUploadedDocuments(id, req.docType(), req.objectKeys(), req.filePassword());
        return ApiResponse.ok(null);
    }

    // ---- Account Aggregator (flag bre-aa-enabled, default off) ----

    /** Plain read, no provider call. Borrower sees counters only; staff roles also get summary + pulls. */
    @GetMapping("/aa")
    public ApiResponse<AaView> aa(@PathVariable Long id) {
        authorizeAa(id);
        return ApiResponse.ok(accountAggregator.view(id));
    }

    /** Throttled provider poll; advances the consent and any open pull. */
    @GetMapping("/aa/status")
    public ApiResponse<AaView> aaStatus(@PathVariable Long id) {
        authorizeAa(id);
        return ApiResponse.ok(accountAggregator.status(id));
    }

    @PostMapping("/aa/init")
    public ApiResponse<AaLink> aaInit(@PathVariable Long id, @Valid @RequestBody AaInitRequest req) {
        authorize(id);
        return ApiResponse.ok(accountAggregator.init(id, req.returnUrl()));
    }

    @PostMapping("/aa/statement-fallback")
    public ApiResponse<AaView> aaStatementFallback(@PathVariable Long id) {
        authorize(id);
        return ApiResponse.ok(accountAggregator.statementFallback(id));
    }

    /** Staff only (role-checked in the service): on-demand periodic CT003 pull. */
    @PostMapping("/aa/pull")
    public ApiResponse<AaView> aaPull(@PathVariable Long id,
            @RequestParam(name = "template", required = false) String template) {
        flow.get(id); // 404 for an unknown application
        return ApiResponse.ok(accountAggregator.pull(id, template));
    }

    /** Staff only (role-checked in the service): the stored report for the main txn or a recorded pull. */
    @GetMapping("/aa/report/{txnId}")
    public ApiResponse<com.fasterxml.jackson.databind.JsonNode> aaReport(@PathVariable Long id, @PathVariable String txnId) {
        return ApiResponse.ok(accountAggregator.report(id, txnId));
    }

    /** The borrower who owns the file, or a role allowed to see/pull AA data. DSA and the rest are refused. */
    private void authorizeAa(Long id) {
        if (!AccountAggregatorService.STAFF_ROLES.contains(ActorContext.get().role())) {
            authorize(id);
        }
    }

    public record AaInitRequest(@jakarta.validation.constraints.NotBlank String returnUrl) {
    }

    /** A borrower reads a provider result without the staff-only fields (identity record, score, holder name). */
    private static StepResult forReader(StepResult step) {
        return ApplicationVerificationService.withoutStaffOnlyFields(step);
    }

    /** Borrower-only + ownership: a BORROWER may act only on their own application; ADMIN on any. */
    private void authorize(Long id) {
        String role = ActorContext.get().role();
        if (!"BORROWER".equals(role) && !"ADMIN".equals(role)) {
            throw new BusinessException("FORBIDDEN_ROLE", "Borrower action required");
        }
        if ("BORROWER".equals(role)
                && !String.valueOf(flow.get(id).getCustomerId()).equals(ActorContext.get().id())) {
            throw new BusinessException("FORBIDDEN_OWNER", "Not your application");
        }
    }
}
