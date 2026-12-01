package com.navix.collections.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.Set;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

/** A customer complaint (V113). Enum-like columns are plain strings, validated against the sets below. */
@Entity
@Table(name = "complaint")
@Getter
@Setter
@NoArgsConstructor
public class Complaint {

    public static final String BORROWER = "BORROWER";
    public static final String STAFF = "STAFF";
    public static final String HARASSMENT_CONDUCT = "HARASSMENT_CONDUCT";
    public static final Set<String> CATEGORIES =
            Set.of(HARASSMENT_CONDUCT, "PAYMENT", "CHARGES", "DATA_PRIVACY", "OTHER");
    public static final String OPEN = "OPEN";
    public static final String IN_PROGRESS = "IN_PROGRESS";
    public static final String RESOLVED = "RESOLVED";
    public static final String CLOSED = "CLOSED";
    public static final Set<String> STATUSES = Set.of(OPEN, IN_PROGRESS, RESOLVED, CLOSED);

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "ticket_no", nullable = false)
    private String ticketNo;

    @Column(name = "customer_id", nullable = false)
    private Long customerId;

    @Column(name = "loan_id")
    private Long loanId;

    @Column(name = "source", nullable = false)
    private String source;

    @Column(name = "category", nullable = false)
    private String category;

    @Column(name = "description", nullable = false)
    private String description;

    @Column(name = "against_staff_id")
    private Long againstStaffId;

    @Column(name = "status", nullable = false)
    private String status = OPEN;

    @Column(name = "raised_by")
    private Long raisedBy;

    @Column(name = "assigned_to")
    private Long assignedTo;

    @Column(name = "resolution")
    private String resolution;

    @Column(name = "sla_due_at", nullable = false)
    private Instant slaDueAt;

    @Column(name = "resolved_at")
    private Instant resolvedAt;

    @Column(name = "resolved_by")
    private Long resolvedBy;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt = Instant.now();

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt = Instant.now();
}
