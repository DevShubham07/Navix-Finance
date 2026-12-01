package com.navix.collections.controller;

import com.navix.collections.dto.ComplaintDtos.AssignRequest;
import com.navix.collections.dto.ComplaintDtos.StaffComplaintPage;
import com.navix.collections.dto.ComplaintDtos.StaffComplaintView;
import com.navix.collections.dto.ComplaintDtos.StaffCreateRequest;
import com.navix.collections.dto.ComplaintDtos.StatusRequest;
import com.navix.collections.service.ComplaintService;
import com.navix.common.web.ApiResponse;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** Staff side of the complaint register. Role + case-scope checks live in {@link ComplaintService}. */
@RestController
@RequestMapping("/api/collections/complaints")
@RequiredArgsConstructor
public class ComplaintController {

    private final ComplaintService service;

    @GetMapping
    public ApiResponse<StaffComplaintPage> list(@RequestParam(required = false) String status,
            @RequestParam(required = false) String category, @RequestParam(required = false) Long customerId,
            @RequestParam(defaultValue = "0") int page, @RequestParam(defaultValue = "25") int size) {
        return ApiResponse.ok(service.list(status, category, customerId, page, size));
    }

    @PostMapping
    public ApiResponse<StaffComplaintView> create(@Valid @RequestBody StaffCreateRequest r) {
        return ApiResponse.ok(service.create(r.customerId(), r.loanId(), r.category(), r.description(),
                r.againstStaffId()));
    }

    @PostMapping("/{id}/assign")
    public ApiResponse<StaffComplaintView> assign(@PathVariable Long id, @Valid @RequestBody AssignRequest r) {
        return ApiResponse.ok(service.assign(id, r.assigneeId()));
    }

    @PostMapping("/{id}/status")
    public ApiResponse<StaffComplaintView> status(@PathVariable Long id, @Valid @RequestBody StatusRequest r) {
        return ApiResponse.ok(service.updateStatus(id, r.status(), r.resolution()));
    }
}
