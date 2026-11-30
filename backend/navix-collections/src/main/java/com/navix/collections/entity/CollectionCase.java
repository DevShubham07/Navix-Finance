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
     * The Recovery Executive who works the case once it has been SENT to Recovery
     * ({@link #sentToRecoveryAt}). Null on a recovery case = "Unallocated" in the Recovery Head's queue.
     * {@link #assignedOfficerId} is untouched by the handover: the collection executive keeps working it.
     */
    @Column(name = "recovery_officer_id")
    private Long recoveryOfficerId;

    /** When {@link #recoveryOfficerId} was last set. */
    @Column(name = "recovery_assigned_at")
    private Instant recoveryAssignedAt;

    /**
     * When the Collection Head (or ADMIN) sent the case to Recovery (V111). Null = Collection stage. The
     * stage is this flag, never the DPD: DPD 8+ only makes a case ELIGIBLE to be sent.
     */
    @Column(name = "sent_to_recovery_at")
    private Instant sentToRecoveryAt;

    /** Staff id that sent the case to Recovery. */
    @Column(name = "sent_to_recovery_by")
    private Long sentToRecoveryBy;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt = Instant.now();

    /** The case's stage: RECOVERY once sent there, else COLLECTION. */
    public com.navix.common.collections.CollectionStage stage() {
        return com.navix.common.collections.CollectionStage.of(sentToRecoveryAt != null);
    }

    /**
     * The officer slot of {@code team}: the recovery officer for the Recovery team, else the collection
     * officer. Both teams work a recovery case, each through its own slot.
     */
    public Long ownerFor(com.navix.common.collections.CollectionStage team) {
        return team == com.navix.common.collections.CollectionStage.RECOVERY ? recoveryOfficerId : assignedOfficerId;
    }

    /** The officer shown as "the" owner to a viewer outside both teams: the recovery officer on a recovery case. */
    public Long stageOwner() {
        return sentToRecoveryAt != null && recoveryOfficerId != null ? recoveryOfficerId : assignedOfficerId;
    }
}
