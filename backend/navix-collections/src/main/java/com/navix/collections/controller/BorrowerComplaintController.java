package com.navix.collections.controller;

import com.navix.collections.dto.ComplaintDtos.BorrowerComplaintView;
import com.navix.collections.dto.ComplaintDtos.BorrowerRaiseRequest;
import com.navix.collections.service.ComplaintService;
import com.navix.common.web.ApiResponse;
import jakarta.validation.Valid;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** Borrower-owned: the customer id comes only from the JWT inside {@link ComplaintService}. */
@RestController
@RequestMapping("/api/applications/complaints")
@RequiredArgsConstructor
public class BorrowerComplaintController {

    private final ComplaintService service;

    @PostMapping
    public ApiResponse<BorrowerComplaintView> raise(@Valid @RequestBody BorrowerRaiseRequest r) {
        return ApiResponse.ok(service.raiseAsBorrower(r.category(), r.loanId(), r.description()));
    }

    @GetMapping
    public ApiResponse<List<BorrowerComplaintView>> mine() {
        return ApiResponse.ok(service.listMine());
    }
}
