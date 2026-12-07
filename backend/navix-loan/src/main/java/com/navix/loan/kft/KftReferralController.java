package com.navix.loan.kft;

import com.navix.common.exception.BusinessException;
import com.navix.common.security.ActorContext;
import com.navix.common.security.CurrentActor;
import com.navix.common.web.ApiResponse;
import java.util.Map;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** Borrower-only partner-loan endpoints. The literal path outranks ApplicationController's {@code /{id}} mappings. */
@RestController
@RequestMapping("/api/applications/partner-loans")
@RequiredArgsConstructor
public class KftReferralController {

    private final KftReferralService service;

    public record HandoverRequest(String product, String source, String consentVersion, Boolean consentGiven) {
    }

    @GetMapping("/availability")
    public ApiResponse<Map<String, Boolean>> availability() {
        return ApiResponse.ok(Map.of("available", service.availability(borrowerId())));
    }

    @PostMapping("/handover")
    public ApiResponse<Map<String, String>> handover(@RequestBody HandoverRequest body) {
        return ApiResponse.ok(Map.of("url", service.handover(borrowerId(), body.product(), body.source(),
                body.consentVersion(), Boolean.TRUE.equals(body.consentGiven()))));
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
}
