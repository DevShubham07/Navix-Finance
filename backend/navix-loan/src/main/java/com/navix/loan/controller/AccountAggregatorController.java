package com.navix.loan.controller;

import com.navix.common.web.ApiResponse;
import com.navix.loan.service.AccountAggregatorService;
import com.navix.loan.service.AccountAggregatorService.AaConnection;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** Staff Account Aggregator register (role-checked in the service: credit, collections, ADMIN). */
@RestController
@RequestMapping("/api/applications/aa-connections")
@RequiredArgsConstructor
public class AccountAggregatorController {

    private final AccountAggregatorService accountAggregator;

    @GetMapping
    public ApiResponse<List<AaConnection>> list() {
        return ApiResponse.ok(accountAggregator.connections());
    }
}
