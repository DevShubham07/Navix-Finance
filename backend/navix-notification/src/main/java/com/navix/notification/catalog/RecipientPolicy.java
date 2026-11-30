package com.navix.notification.catalog;

/**
 * How a {@link NotificationType}'s audience is resolved into concrete recipients. A type's audience
 * is a {@code Set} of these, so one notification can fan out across a role (e.g. all ACTIVE credit
 * heads) <b>and</b> target multiple groups (borrower + disbursement heads) in a single declaration.
 * {@code TO_ADMINS} resolves to every ACTIVE staff user with role ADMIN.
 */
public enum RecipientPolicy {
    TO_BORROWER,
    TO_ASSIGNED_EXECUTIVE,
    /**
     * The credit team — Credit Heads + Credit Executives. Replaced {@code TO_KYC_APPROVERS} when the
     * dedicated KYC_APPROVER role was deleted (V45) and the credit roles absorbed its work.
     */
    TO_CREDIT_TEAM,
    TO_CREDIT_HEADS,
    TO_CREDIT_EXECUTIVES,
    TO_DISBURSEMENT_HEADS,
    TO_ACCOUNTANTS,
    TO_COLLECTION_HEADS,
    TO_COLLECTION_EXECUTIVES,
    TO_RECOVERY_HEADS,
    TO_RECOVERY_EXECUTIVES,
    /**
     * The Heads of the team that owns the loan's live stage: Recovery Heads when the context says the
     * loan is in RECOVERY (DPD 8+, {@code CollectionStage}), else Collection Heads.
     */
    TO_STAGE_HEADS,
    /** As {@link #TO_STAGE_HEADS}, for the stage's executives. */
    TO_STAGE_EXECUTIVES,
    /**
     * Who decides money on the loan's live stage: the Collection Heads on a Collection-stage loan, the
     * ADMINs on a Recovery-stage one (the recovery agency is external and never approves settlements or
     * payment releases).
     */
    TO_STAGE_APPROVERS,
    TO_ADMINS,
    TO_STAFF_SUBJECT
}
