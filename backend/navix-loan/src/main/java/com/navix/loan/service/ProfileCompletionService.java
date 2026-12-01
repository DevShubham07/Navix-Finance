package com.navix.loan.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.navix.common.exception.BusinessException;
import com.navix.common.exception.ResourceNotFoundException;
import com.navix.common.security.ActorContext;
import com.navix.common.security.CurrentActor;
import com.navix.common.util.Aadhaar;
import com.navix.common.util.Masking;
import com.navix.loan.domain.ApplicationStatus;
import com.navix.loan.entity.ApplicationEvent;
import com.navix.loan.entity.ApplicationVerification;
import com.navix.loan.entity.CustomerProfile;
import com.navix.loan.entity.LoanApplication;
import com.navix.loan.repository.ApplicationEventRepository;
import com.navix.loan.repository.ApplicationVerificationRepository;
import com.navix.loan.repository.CustomerProfileRepository;
import com.navix.loan.repository.LoanApplicationRepository;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Pattern;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Aadhaar number + structured communication address for customers who predate them (V75 / V114).
 *
 * <p>Applies only to a customer who has had a loan and whose newest file is no longer inside the
 * intake / offer journey — those journeys collect both themselves, and writing here mid-journey would
 * sidestep their fraud rules. The borrower methods take the customer from the JWT only; the staff ones
 * take an id and the controller has already applied the Customer-360 visibility scope.
 *
 * <p>An Aadhaar that disagrees with the masked copy a provider returned (DigiLocker / PAN) or collides
 * with another customer is recorded for staff (REVIEW row / AADHAAR_DUPLICATE) and never rejects: the
 * file may be live or closed. The borrower response is identical in every case, so the endpoint is no
 * oracle for numbers we hold.
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class ProfileCompletionService {

    /** Statuses whose Aadhaar/address the intake or offer journey still owns. */
    private static final Set<ApplicationStatus> JOURNEY_OWNED = EnumSet.of(
            ApplicationStatus.DRAFT, ApplicationStatus.KYC_PENDING, ApplicationStatus.KYC_APPROVED,
            ApplicationStatus.PRE_APPROVED, ApplicationStatus.REVIEW_PENDING, ApplicationStatus.CREDIT_EXEC_PENDING,
            ApplicationStatus.CREDIT_EXEC_APPROVED, ApplicationStatus.CREDIT_HEAD_PENDING,
            ApplicationStatus.CREDIT_HEAD_APPROVED, ApplicationStatus.SANCTIONED,
            ApplicationStatus.DISBURSEMENT_PENDING, ApplicationStatus.ACCOUNTANT_PENDING,
            ApplicationStatus.DISBURSEMENT_FAILED);
    private static final Set<String> STAFF_ROLES = Set.of("ADMIN", "COLLECTION_HEAD", "COLLECTION_EXECUTIVE");
    private static final Pattern PIN = Pattern.compile("^[1-9]\\d{5}$");
    private static final int MAX_FIELD = 120;

    private final LoanApplicationRepository applicationRepo;
    private final CustomerProfileRepository profileRepo;
    private final ApplicationVerificationRepository verificationRepo;
    private final ApplicationEventRepository eventRepo;
    private final CustomerReviewService review;
    private final ProfileChangeLogger changeLogger;
    private final ProfileCompletionAttempts attempts;
    private final ObjectMapper objectMapper;

    /** What the Aadhaar-card DigiLocker record offers to prefill (never the number). */
    public record Prefill(String addressLine, String landmark, String city, String district, String state,
                          String pincode) {
    }

    public record Status(boolean aadhaarMissing, boolean addressMissing, Prefill prefill) {
        public boolean missing() {
            return aadhaarMissing || addressMissing;
        }
    }

    /** Staff-side outcome; the borrower endpoint discards it. */
    public record AadhaarOutcome(boolean duplicate, boolean mismatch) {
    }

    public record CommAddress(String houseNo, String building, String street, String landmark, String city,
                              String district, String state, String pincode) {
    }

    // ------------------------------------------------------------------ status

    /** The calling borrower's own status (customer from the JWT). */
    @Transactional(readOnly = true)
    public Status status() {
        return status(borrowerId());
    }

    @Transactional(readOnly = true)
    public Status status(Long customerId) {
        List<LoanApplication> apps = applicationRepo.findByCustomerId(customerId);
        LoanApplication target = target(apps);
        if (target == null || apps.stream().noneMatch(a -> a.getLoanId() != null)
                || JOURNEY_OWNED.contains(target.getStatus())) {
            return new Status(false, false, null);
        }
        boolean aadhaarMissing = !hasAadhaar(apps);
        CustomerProfile latest = profileRepo.findByApplicationId(target.getId()).orElse(null);
        boolean addressMissing = latest == null || blank(latest.getCommHouseNo());
        return new Status(aadhaarMissing, addressMissing, addressMissing ? prefill(apps) : null);
    }

    // ------------------------------------------------------------------ borrower writes

    @Transactional
    public void completeAadhaar(String aadhaar) {
        Long customerId = borrowerId();
        CurrentActor actor = ActorContext.get();
        attempts.acquire(customerId, actor.id(), actor.role(), actor.actingRole());
        writeAadhaar(customerId, aadhaar);
    }

    @Transactional
    public void saveCommAddress(CommAddress dto) {
        writeCommAddress(borrowerId(), dto);
    }

    // ------------------------------------------------------------------ staff writes

    @Transactional
    public AadhaarOutcome completeAadhaarByStaff(Long customerId, String aadhaar) {
        requireStaffEditor();
        return writeAadhaar(customerId, aadhaar);
    }

    @Transactional
    public void saveCommAddressByStaff(Long customerId, CommAddress dto) {
        requireStaffEditor();
        writeCommAddress(customerId, dto);
    }

    // ------------------------------------------------------------------ internals

    private AadhaarOutcome writeAadhaar(Long customerId, String raw) {
        String digits = Aadhaar.normalize(raw);
        if (digits == null || !Aadhaar.isValid(digits)) {
            throw new BusinessException("INVALID_AADHAAR",
                    "Enter a valid 12-digit Aadhaar number — please check it against your card.");
        }
        List<LoanApplication> apps = applicationRepo.findByCustomerId(customerId);
        LoanApplication target = target(apps);
        if (target == null) {
            throw new ResourceNotFoundException("Customer", String.valueOf(customerId));
        }
        if (hasAadhaar(apps)) {
            throw new BusinessException("AADHAAR_LOCKED",
                    "Your Aadhaar number is already on file and can no longer be changed.");
        }
        if (JOURNEY_OWNED.contains(target.getStatus()) || apps.stream().noneMatch(a -> a.getLoanId() != null)) {
            // Only a customer who has had a loan, on a finished file: intake / the offer journey own the
            // number (and their fraud rules) everywhere else.
            throw new BusinessException("NOT_APPLICABLE", "This can't be changed right now");
        }
        CustomerProfile profile = profileRepo.findByApplicationId(target.getId()).orElseThrow();
        profile.setAadhaar(digits);
        profileRepo.save(profile);
        String masked = Masking.maskAadhaar(digits);
        changeLogger.logIfChanged(customerId, target.getId(), "aadhaar", null, masked);

        List<Long> others = profileRepo.findOtherCustomerIdsByAadhaar(digits, customerId);
        review.flagAadhaarDuplicate(target.getId(), others);
        boolean mismatch = providerMasks(apps).stream()
                .anyMatch(m -> Aadhaar.matchesMasked(digits, m) == Aadhaar.MaskMatch.MISMATCH);
        if (mismatch) {
            recordMismatch(target.getId(), masked);
        }
        audit(target, "AADHAAR_CAPTURED", "duplicate=" + !others.isEmpty() + " mismatch=" + mismatch);
        log.info("aadhaar captured customer={} application={} duplicate={} mismatch={}",
                customerId, target.getId(), !others.isEmpty(), mismatch);
        return new AadhaarOutcome(!others.isEmpty(), mismatch);
    }

    private void writeCommAddress(Long customerId, CommAddress dto) {
        if (dto == null) {
            throw new BusinessException("INVALID_ADDRESS", "House / flat number is required");
        }
        String house = clean(dto.houseNo(), true, "House / flat number");
        String pin = dto.pincode() == null ? null : dto.pincode().trim();
        if (pin == null || !PIN.matcher(pin).matches()) {
            throw new BusinessException("INVALID_PINCODE", "Enter a valid 6-digit PIN code");
        }
        String building = clean(dto.building(), false, "Building");
        String street = clean(dto.street(), false, "Street");
        String landmark = clean(dto.landmark(), false, "Landmark");
        String city = clean(dto.city(), false, "City");
        String district = clean(dto.district(), false, "District");
        String state = clean(dto.state(), false, "State");

        List<LoanApplication> apps = applicationRepo.findByCustomerId(customerId);
        LoanApplication target = target(apps);
        if (target == null) {
            throw new ResourceNotFoundException("Customer", String.valueOf(customerId));
        }
        requireAddressEditable(target, apps);
        CustomerProfile p = profileRepo.findByApplicationId(target.getId()).orElseThrow();
        String before = p.commAddressLine();
        p.setCommHouseNo(house);
        p.setCommBuilding(building);
        p.setCommStreet(street);
        p.setCommLandmark(landmark);
        p.setCommCity(city);
        p.setCommDistrict(district);
        p.setCommState(state);
        p.setCommPincode(pin);
        profileRepo.save(p);
        changeLogger.logIfChanged(customerId, target.getId(), "commAddress", before, p.commAddressLine());
        audit(target, "COMM_ADDRESS_UPDATED", "communication address " + (before == null ? "added" : "changed"));
    }

    /**
     * The communication address prints on the KFS, so it can't move under a signed agreement:
     * <ul>
     *   <li>offer journey ({@code SANCTIONED}) — editable only until the sanction letter is signed (the
     *       {@code /loan/address} step, which comes before signing);</li>
     *   <li>any other journey-owned status (intake, credit, disbursement pending) — not editable here;</li>
     *   <li>a finished file — only for a customer who has had a loan (the profile-completion card).</li>
     * </ul>
     */
    private void requireAddressEditable(LoanApplication target, List<LoanApplication> apps) {
        ApplicationStatus st = target.getStatus();
        if (st == ApplicationStatus.SANCTIONED) {
            boolean signed = verificationRepo.findByApplicationIdAndCheckType(target.getId(),
                    ApplicationVerificationService.ESIGN)
                    .map(v -> "PASS".equals(v.getStatus())).orElse(false);
            if (!signed) {
                return;
            }
        } else if (!JOURNEY_OWNED.contains(st) && apps.stream().anyMatch(a -> a.getLoanId() != null)) {
            return;
        }
        throw new BusinessException("NOT_APPLICABLE", "The address can't be changed at this stage");
    }

    /**
     * The row both writes go to and the reborrow gate reads: the newest application whose profile carries a
     * name, else the newest with any profile. Same rule as {@code ApplicationFlowService.latestProfileForCustomer},
     * so what the borrower saves here is exactly what a reborrow copies forward (a nameless profile is an
     * abandoned re-application shell).
     */
    private LoanApplication target(List<LoanApplication> apps) {
        List<LoanApplication> withProfile = apps.stream()
                .sorted(Comparator.comparing(LoanApplication::getId).reversed())
                .filter(a -> profileRepo.findByApplicationId(a.getId()).isPresent())
                .toList();
        return withProfile.stream()
                .filter(a -> profileRepo.findByApplicationId(a.getId())
                        .map(p -> !blank(p.getFullName())).orElse(false))
                .findFirst()
                .or(() -> withProfile.stream().findFirst())
                .orElse(null);
    }

    private boolean hasAadhaar(List<LoanApplication> apps) {
        if (apps.isEmpty()) {
            return false;
        }
        return profileRepo.findByApplicationIdIn(apps.stream().map(LoanApplication::getId).toList()).stream()
                .anyMatch(p -> !blank(p.getAadhaar()));
    }

    /** Masked Aadhaar copies the providers returned on any of the customer's files. */
    private List<String> providerMasks(List<LoanApplication> apps) {
        List<String> out = new ArrayList<>();
        for (LoanApplication a : apps) {
            for (String type : List.of(ApplicationVerificationService.AADHAAR, "PAN",
                    ApplicationVerificationService.PAN_AADHAAR_LINK)) {
                verificationRepo.findByApplicationIdAndCheckType(a.getId(), type)
                        .map(ApplicationVerification::getDerived)
                        .map(json -> read(json, "maskedAadhaar"))
                        .filter(v -> !blank(v))
                        .ifPresent(out::add);
            }
        }
        return out;
    }

    private Prefill prefill(List<LoanApplication> apps) {
        return apps.stream().sorted(Comparator.comparing(LoanApplication::getId).reversed())
                .map(a -> verificationRepo.findByApplicationIdAndCheckType(a.getId(),
                        ApplicationVerificationService.AADHAAR))
                .flatMap(Optional::stream)
                .map(ApplicationVerification::getDerived)
                .filter(json -> !blank(json))
                .map(json -> new Prefill(read(json, "addressLine"), read(json, "landmark"), read(json, "city"),
                        read(json, "district"), read(json, "state"), read(json, "pincode")))
                .findFirst().orElse(null);
    }

    private String read(String json, String key) {
        if (blank(json)) {
            return null;
        }
        try {
            String v = objectMapper.readTree(json).path(key).asText(null);
            return blank(v) ? null : v;
        } catch (Exception unreadable) {
            return null;
        }
    }

    private void recordMismatch(Long appId, String masked) {
        ApplicationVerification row = verificationRepo
                .findByApplicationIdAndCheckType(appId, ApplicationVerificationService.AADHAAR_NUMBER)
                .orElseGet(ApplicationVerification::new);
        row.setApplicationId(appId);
        row.setCheckType(ApplicationVerificationService.AADHAAR_NUMBER);
        row.setStatus(ApplicationVerificationService.REVIEW);
        row.setProvider("SYSTEM");
        row.setClientRefNum("navix-" + appId + "-AADHAAR_NUMBER");
        row.setDerived("{\"aadhaar\":\"" + masked + "\",\"aadhaarMismatch\":true,\"comparedWith\":\"provider record\"}");
        row.setRawResponse(row.getDerived());
        row.setMessage("Aadhaar added later does not match the provider's masked Aadhaar (entered " + masked
                + ") — confirm before relying on it");
        verificationRepo.save(row);
    }

    private void audit(LoanApplication app, String action, String notes) {
        CurrentActor actor = ActorContext.get();
        ApplicationEvent e = new ApplicationEvent();
        e.setApplicationId(app.getId());
        e.setFromStatus(app.getStatus());
        e.setToStatus(app.getStatus()); // same status: a data change, never a transition
        e.setActorId(actor.id());
        e.setActorRole(actor.role());
        e.setActingRole(actor.actingRole());
        e.setAction(action);
        e.setNotes(notes);
        e.setAt(Instant.now());
        eventRepo.save(e);
    }

    private static Long borrowerId() {
        CurrentActor actor = ActorContext.get();
        if (actor == null || !"BORROWER".equals(actor.role())) {
            throw new BusinessException("FORBIDDEN_ROLE", "This action requires role BORROWER");
        }
        try {
            return Long.valueOf(actor.id());
        } catch (NumberFormatException e) {
            throw new BusinessException("FORBIDDEN_ROLE", "This action requires role BORROWER");
        }
    }

    /** ADMIN / COLLECTION_HEAD / COLLECTION_EXECUTIVE only (DSA, recovery agency, borrower refused). */
    public static void requireStaffEditor() {
        CurrentActor actor = ActorContext.get();
        if (actor == null || !STAFF_ROLES.contains(actor.role())) {
            throw new BusinessException("FORBIDDEN_ROLE",
                    "This action requires role ADMIN, COLLECTION_HEAD or COLLECTION_EXECUTIVE");
        }
    }

    private static String clean(String v, boolean required, String label) {
        String t = v == null ? null : v.replaceAll("\\p{Cntrl}", " ").trim();
        if (t == null || t.isEmpty()) {
            if (required) {
                throw new BusinessException("INVALID_ADDRESS", label + " is required");
            }
            return null;
        }
        if (t.length() > MAX_FIELD) {
            throw new BusinessException("INVALID_ADDRESS", label + " is too long (max " + MAX_FIELD + " characters)");
        }
        return t;
    }

    private static boolean blank(String s) {
        return s == null || s.isBlank();
    }
}
