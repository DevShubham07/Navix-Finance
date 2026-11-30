package com.navix.common.collections;

import com.navix.common.exception.BusinessException;

import java.util.Set;

/**
 * Which team works an overdue loan, decided LIVE from its days past due — never stored, exactly like
 * the DPD bucket it is read off.
 *
 * <ul>
 *   <li>{@link #COLLECTION} — not yet due, or DPD 1..7: the Collection Head / Collection Executive.</li>
 *   <li>{@link #RECOVERY} — DPD {@value #RECOVERY_START_DPD} and beyond, i.e. <b>more than 7 days past
 *       due</b>: the Recovery Head / Recovery Executive.</li>
 * </ul>
 *
 * <p>The handoff is one-way in practice (DPD only grows until the loan closes). When a loan crosses
 * the line its case leaves the collection executive's desk and lands, unallocated, in the Recovery
 * Head's queue; collections keeps READ access to it (the history is theirs) but can no longer act.
 * ADMIN acts on either stage.
 *
 * <p>This is the single source of the threshold. The worklist SQL and the frontend
 * ({@code lib/collections/stage.ts}) mirror {@link #RECOVERY_START_DPD}; change them together.
 */
public enum CollectionStage {
    COLLECTION,
    RECOVERY;

    /** First day past due that belongs to Recovery: a loan more than 7 days past due. */
    public static final int RECOVERY_START_DPD = 8;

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

    /** The stage a loan this many days past due is in. */
    public static CollectionStage of(int dpd) {
        return dpd >= RECOVERY_START_DPD ? RECOVERY : COLLECTION;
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
     * True when {@code role} may ACT on a loan in this stage: ADMIN always, a desk role only on its own
     * team's stage. Every other role is not a desk role and is decided by its own guard.
     */
    public boolean actionableBy(String role) {
        if ("ADMIN".equals(role)) return true;
        CollectionStage team = teamOf(role);
        return team == null || team == this;
    }

    /**
     * Throws when a desk role acts on the other team's stage. {@code RECOVERY_STAGE}: a collections
     * role on a loan more than 7 days past due. {@code COLLECTION_STAGE}: a recovery role on a loan
     * that has not reached DPD 8 yet. A no-op for ADMIN and for non-desk roles.
     */
    public static void requireActionable(String role, int dpd) {
        CollectionStage stage = of(dpd);
        if (stage.actionableBy(role)) return;
        if (stage == RECOVERY) {
            throw new BusinessException("RECOVERY_STAGE", "This loan is " + dpd
                    + " days past due — more than 7 days, so it is handled by the Recovery team");
        }
        throw new BusinessException("COLLECTION_STAGE", "This loan is " + dpd
                + " days past due — Recovery takes over only once a loan is more than 7 days past due (DPD 8+)");
    }
}
