package com.navix.collections.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.UUID;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

/**
 * Append-only trail of a case (V111, widened in V112): every send to / recall from Recovery, assignment,
 * interaction, payment, settlement and debit action, with who did it, the DPD at that moment and a note.
 */
@Entity
@Table(name = "collection_stage_event")
@Getter
@Setter
@NoArgsConstructor
public class CollectionStageEvent {

    public static final String SENT_TO_RECOVERY = "SENT_TO_RECOVERY";
    public static final String RECALLED = "RECALLED";
    // V112: the rest of the case trail.
    public static final String ASSIGNED = "ASSIGNED";
    public static final String INTERACTION_LOGGED = "INTERACTION_LOGGED";
    public static final String PAYMENT_RAISED = "PAYMENT_RAISED";
    public static final String PAYMENT_APPROVED = "PAYMENT_APPROVED";
    public static final String PAYMENT_REJECTED = "PAYMENT_REJECTED";
    public static final String SETTLEMENT_PROPOSED = "SETTLEMENT_PROPOSED";
    public static final String SETTLEMENT_APPROVED = "SETTLEMENT_APPROVED";
    public static final String SETTLEMENT_REJECTED = "SETTLEMENT_REJECTED";
    public static final String DEBIT_PRESENTED = "DEBIT_PRESENTED";
    public static final String DEBIT_CANCELLED = "DEBIT_CANCELLED";
    // V112 allows these; written by PayLinkService (Phase 3) and ComplaintService.
    public static final String PAY_LINK_SENT = "PAY_LINK_SENT";
    public static final String COMPLAINT_RAISED = "COMPLAINT_RAISED";
    public static final String COMPLAINT_UPDATED = "COMPLAINT_UPDATED";

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "case_id", nullable = false)
    private UUID caseId;

    @Column(name = "loan_id", nullable = false)
    private Long loanId;

    @Column(name = "action", nullable = false)
    private String action;

    @Column(name = "dpd", nullable = false)
    private int dpd;

    @Column(name = "actor_id")
    private Long actorId;

    @Column(name = "actor_role")
    private String actorRole;

    @Column(name = "note")
    private String note;

    @Column(name = "from_officer_id")
    private Long fromOfficerId;

    @Column(name = "to_officer_id")
    private Long toOfficerId;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt = Instant.now();
}
