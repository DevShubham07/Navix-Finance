package com.navix.collections.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.time.Instant;
import java.util.UUID;

/**
 * An overdue loan being worked by collections. The current DPD bucket is
 * computed live from the due date and is NOT a stored source of truth — the
 * {@code currentBucket} column, if used, is a denormalised snapshot only.
 *
 * TODO: confirm whether currentBucket is materialised or always recomputed.
 */
@Entity
@Table(name = "collection_case")
@Getter
@Setter
@NoArgsConstructor
public class CollectionCase {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;

    /** The real loan this case works (FK to {@code loan.id}, a bigint). */
    @Column(name = "loan_id", nullable = false)
    private Long loanId;

    /** Denormalised snapshot of the live-computed DPD bucket; not authoritative. */
    @Column(name = "current_bucket")
    private String currentBucket;

    /** The assigned collections officer (FK to {@code staff_user.id}, a bigint). */
    @Column(name = "assigned_officer_id")
    private Long assignedOfficerId;

    /**
     * The Recovery Executive who owns the case once the loan is in the RECOVERY stage (DPD 8+, see
     * {@link com.navix.common.collections.CollectionStage}). Null = "Unallocated" in the Recovery Head's
     * queue. {@link #assignedOfficerId} is untouched by the handoff, so collections history stays put.
     */
    @Column(name = "recovery_officer_id")
    private Long recoveryOfficerId;

    /** When {@link #recoveryOfficerId} was last set. */
    @Column(name = "recovery_assigned_at")
    private Instant recoveryAssignedAt;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt = Instant.now();

    /** The officer who owns the case in {@code stage}: the collection or the recovery officer. */
    public Long ownerFor(com.navix.common.collections.CollectionStage stage) {
        return stage == com.navix.common.collections.CollectionStage.RECOVERY ? recoveryOfficerId : assignedOfficerId;
    }
}
