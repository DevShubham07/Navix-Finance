package com.navix.loan.kft;

import com.navix.common.web.ApiResponse;
import java.util.Map;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

/** Under {@code /api/staff/**} (staff audience); ADMIN enforced in the service. */
@RestController
@RequiredArgsConstructor
public class KftSwitchController {

    private final KftSwitchService service;

    @GetMapping("/api/staff/partner-loans-switch")
    public ApiResponse<KftSwitchService.Status> status() {
        return ApiResponse.ok(service.status());
    }

    @PutMapping("/api/staff/partner-loans-switch")
    public ApiResponse<KftSwitchService.Status> set(@RequestBody Map<String, Boolean> body) {
        return ApiResponse.ok(service.setEnabled(Boolean.TRUE.equals(body.get("enabled"))));
    }
}
