package com.navix.collections.dto;

import com.navix.collections.entity.Complaint;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.time.Instant;
import java.util.List;

public final class ComplaintDtos {

    private ComplaintDtos() {
    }

    // Length caps here are a first line; ComplaintService re-checks the trimmed value (10..2000).
    public record BorrowerRaiseRequest(@NotBlank @Size(max = 30) String category, Long loanId,
                                       @NotBlank @Size(max = 4000) String description) {
    }

    public record StaffCreateRequest(@NotNull Long customerId, Long loanId,
                                     @NotBlank @Size(max = 30) String category,
                                     @NotBlank @Size(max = 4000) String description, Long againstStaffId) {
    }

    public record AssignRequest(@NotNull Long assigneeId) {
    }

    public record StatusRequest(@NotBlank @Size(max = 20) String status, @Size(max = 4000) String resolution) {
    }

    /** What a borrower sees: no staff ids, no internal notes - only status, ticket, category, dates, resolution. */
    public record BorrowerComplaintView(String ticketNo, String category, String status, Long loanId,
                                        String description, Instant createdAt, String resolution) {
        public static BorrowerComplaintView of(Complaint c) {
            boolean done = Complaint.RESOLVED.equals(c.getStatus()) || Complaint.CLOSED.equals(c.getStatus());
            return new BorrowerComplaintView(c.getTicketNo(), c.getCategory(), c.getStatus(), c.getLoanId(),
                    c.getDescription(), c.getCreatedAt(), done ? c.getResolution() : null);
        }
    }

    public record StaffComplaintView(Long id, String ticketNo, Long customerId, Long loanId, String source,
                                     String category, String description, Long againstStaffId,
                                     String status, Long raisedBy, Long assignedTo, String assignedToName,
                                     String resolution, Instant slaDueAt, Instant resolvedAt, Long resolvedBy,
                                     Instant createdAt, Instant updatedAt) {
    }

    public record StaffComplaintPage(List<StaffComplaintView> rows, int page, int size, long total) {
    }
}
