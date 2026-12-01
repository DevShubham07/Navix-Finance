package com.navix.loan.controller;

import com.navix.common.web.ApiResponse;
import com.navix.loan.service.CustomerService;
import com.navix.loan.service.ProfileCompletionService;
import com.navix.loan.service.ProfileCompletionService.AadhaarOutcome;
import com.navix.loan.service.ProfileCompletionService.CommAddress;
import com.navix.loan.service.ProfileCompletionService.Status;
import java.util.Map;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

/**
 * Aadhaar number + structured communication address for old cases (V114).
 *
 * <p>Borrower routes take the customer from the JWT only — there is no id in the path or body — and the
 * Aadhaar reply is the same whatever was found (no oracle). Staff routes (ADMIN, COLLECTION_HEAD,
 * COLLECTION_EXECUTIVE) first pass {@link CustomerService#assertVisible} (DSA refused, an executive only
 * inside their own book); the recovery agency never gets here — {@code RecoveryAgencyFirewall} refuses
 * every write under {@code /api/customers} and {@code /api/applications} but remarks and call logs.
 */
@RestController
@RequiredArgsConstructor
public class ProfileCompletionController {

    private final ProfileCompletionService profileCompletion;
    private final CustomerService customerService;

    public record AadhaarRequest(String aadhaar) {
    }

    @GetMapping("/api/applications/profile-completion")
    public ApiResponse<Status> status() {
        return ApiResponse.ok(profileCompletion.status());
    }

    @PostMapping("/api/applications/profile-completion/aadhaar")
    public ApiResponse<Map<String, Object>> completeAadhaar(@RequestBody AadhaarRequest req) {
        profileCompletion.completeAadhaar(req == null ? null : req.aadhaar());
        return ApiResponse.ok(Map.of("saved", true));
    }

    @PutMapping("/api/applications/profile-completion/address")
    public ApiResponse<Map<String, Object>> saveAddress(@RequestBody CommAddress req) {
        profileCompletion.saveCommAddress(req);
        return ApiResponse.ok(Map.of("saved", true));
    }

    /** Staff: add the Aadhaar number to a customer who has none; staff see the duplicate / mismatch flags. */
    @PostMapping("/api/customers/{customerId}/aadhaar")
    public ApiResponse<AadhaarOutcome> addAadhaar(@PathVariable Long customerId, @RequestBody AadhaarRequest req) {
        ProfileCompletionService.requireStaffEditor();
        customerService.assertVisible(customerId);
        return ApiResponse.ok(profileCompletion.completeAadhaarByStaff(customerId, req == null ? null : req.aadhaar()));
    }

    /** Staff: set the structured communication address. */
    @PutMapping("/api/customers/{customerId}/comm-address")
    public ApiResponse<Map<String, Object>> saveCommAddress(@PathVariable Long customerId,
                                                            @RequestBody CommAddress req) {
        ProfileCompletionService.requireStaffEditor();
        customerService.assertVisible(customerId);
        profileCompletion.saveCommAddressByStaff(customerId, req);
        return ApiResponse.ok(Map.of("saved", true));
    }
}
