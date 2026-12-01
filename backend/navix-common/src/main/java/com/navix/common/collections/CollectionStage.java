package com.navix.common.collections;

import com.navix.common.exception.BusinessException;

import java.util.Set;

/**
 * Which team works an overdue loan's case.
 *
 * <ul>
 *   <li>{@link #COLLECTION} — every case, until the Collection Head sends it to Recovery: the
 *       Collection Head / Collection Executive.</li>
 *   <li>{@link #RECOVERY} — a case the Collection Head (or ADMIN) has SENT to Recovery
 *       ({@code collection_case.sent_to_recovery_at}, V111): the external recovery agency (Recovery Head /
 *       Recovery Executive) works it, and the collections team keeps working it too.</li>
 * </ul>
 *
 * <p>The stage is STORED on the case, never inferred from DPD: nothing moves to Recovery by itself.
 * Days past due only sets the floor for sending — a loan more than 6 days past due
 * ({@value #RECOVERY_START_DPD}+). The Collection Head (or ADMIN) may recall a case to Collections.
 *
 * <p>Who may act: ADMIN and the collections team on either stage; the recovery agency on Recovery
 * cases only (its reach is the recovery book). Money decisions on a Recovery case are ADMIN's
 * ({@code RECOVERY_ADMIN_APPROVAL}). The frontend mirror is {@code lib/collections/stage.ts}.
 */
public enum CollectionStage {
    COLLECTION,
    RECOVERY;

    /** First day past due on which a case may be SENT to Recovery: a loan more than 6 days past due. */
    public static final int RECOVERY_START_DPD = 7;

    public static final String COLLECTION_HEAD = "COLLECTION_HEAD";
    public static final String COLLECTION_EXECUTIVE = "COLLECTION_EXECUTIVE";
    public static final String RECOVERY_HEAD = "RECOVERY_HEAD";
    public static final String RECOVERY_EXECUTIVE = "RECOVERY_EXECUTIVE";

    /** Every role that works overdue loans (heads + executives of both teams). ADMIN is separate. */
    public static final Set<String> DESK_ROLES = Set.of(COLLECTION_HEAD, COLLECTION_EXECUTIVE,
            RECOVERY_HEAD, RECOVERY_EXECUTIVE);

    /** The two heads. */
    public static final Set<String> HEAD_ROLES = Set.of(COLLECTION_HEAD, RECOVERY_HEAD);

    /** The two executives (case-scoped roles). */
    public static final Set<String> EXECUTIVE_ROLES = Set.of(COLLECTION_EXECUTIVE, RECOVERY_EXECUTIVE);

    /**
     * The external recovery agency's roles. The agency is a separate organisation: these roles are
     * firewalled to the live recovery book (see {@code RecoveryAgencyFirewall} and the recovery-book
     * scoping in the services), never the whole customer database.
     */
    public static boolean isRecoveryRole(String role) {
        return RECOVERY_HEAD.equals(role) || RECOVERY_EXECUTIVE.equals(role);
    }

    /** The stage of a case: RECOVERY once it has been sent there. */
    public static CollectionStage of(boolean sentToRecovery) {
        return sentToRecovery ? RECOVERY : COLLECTION;
    }

    /** Whether a loan this many days past due may be sent to Recovery (more than 6 days past due). */
    public static boolean eligibleForRecovery(int dpd) {
        return dpd >= RECOVERY_START_DPD;
    }

    /** The team a desk role belongs to, or null for every other role (ADMIN included). */
    public static CollectionStage teamOf(String role) {
        if (COLLECTION_HEAD.equals(role) || COLLECTION_EXECUTIVE.equals(role)) return COLLECTION;
        if (RECOVERY_HEAD.equals(role) || RECOVERY_EXECUTIVE.equals(role)) return RECOVERY;
        return null;
    }

    public String headRole() {
        return this == RECOVERY ? RECOVERY_HEAD : COLLECTION_HEAD;
    }

    public String executiveRole() {
        return this == RECOVERY ? RECOVERY_EXECUTIVE : COLLECTION_EXECUTIVE;
    }

    /** "Collection" / "Recovery", for messages. */
    public String label() {
        return this == RECOVERY ? "Recovery" : "Collection";
    }

    /**
     * True when {@code role} may ACT on a case in this stage: ADMIN and the collections team on either
     * stage (collections keeps working a case after the handover), the recovery agency on RECOVERY only.
     * Every other role is not a desk role and is decided by its own guard.
     */
    public boolean actionableBy(String role) {
        return teamOf(role) != RECOVERY || this == RECOVERY;
    }

    /**
     * Throws {@code COLLECTION_STAGE} when a recovery role acts on a case that has not been sent to
     * Recovery. A no-op for ADMIN, the collections team and non-desk roles.
     */
    public static void requireActionable(String role, CollectionStage stage) {
        if (stage.actionableBy(role)) return;
        throw new BusinessException("COLLECTION_STAGE",
                "This case has not been sent to Recovery — the Collection Head hands cases over");
    }
}
