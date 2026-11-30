import type { StaffRole } from "@/lib/auth/rbac";

/**
 * Collection vs Recovery — mirrors the backend `CollectionStage` (navix-common). The stage is STORED on the
 * case (V111), never inferred from days past due:
 *
 *  - **Collection** — every case, until the Collection Head sends it to Recovery.
 *  - **Recovery** — a case the Collection Head (or Admin) has **sent to Recovery**. Only a loan **more than
 *    7 days past due (DPD 8+)** may be sent. The external recovery agency (Recovery Head / Executive) then
 *    works it — and the collections team keeps working it too.
 *
 * Nothing moves to Recovery by itself. The Collection Head (or Admin) can recall a case. Money on a Recovery
 * case is decided by Admin. The server refuses a wrong-stage action (`COLLECTION_STAGE`,
 * `RECOVERY_ADMIN_APPROVAL`); these helpers only hide buttons that would be refused.
 */
export type CollectionStage = "COLLECTION" | "RECOVERY";

/** First day past due on which a case may be SENT to Recovery. Keep equal to `CollectionStage.RECOVERY_START_DPD`. */
export const RECOVERY_START_DPD = 8;

/** One-line rule for UI copy. */
export const RECOVERY_RULE =
  "The Collection Head sends a case to Recovery once the loan is more than 7 days past due (DPD 8+); Collections keeps working it.";

/** Whether a loan this many days past due may be sent to Recovery. */
export function eligibleForRecovery(dpd: number | null | undefined): boolean {
  return (dpd ?? 0) >= RECOVERY_START_DPD;
}

/** Whether the WORKING role may send a case to Recovery / recall it: the Collection Head and Admin. */
export function canHandOver(workingRole: StaffRole | undefined): boolean {
  return workingRole === "COLLECTION_HEAD" || workingRole === "ADMIN";
}

/** The team a desk role belongs to, or null for any other role (ADMIN included). */
export function teamOf(role: StaffRole | undefined): CollectionStage | null {
  if (role === "COLLECTION_HEAD" || role === "COLLECTION_EXECUTIVE") return "COLLECTION";
  if (role === "RECOVERY_HEAD" || role === "RECOVERY_EXECUTIVE") return "RECOVERY";
  return null;
}

export function isRecoveryRole(role: StaffRole | undefined): boolean {
  return teamOf(role) === "RECOVERY";
}

/**
 * Whether the WORKING role may act on a case in `stage` — UI scoping, like every other button in the
 * console. Admin and the collections team act on either stage (collections keeps working a case it sent to
 * Recovery); the recovery agency only on Recovery cases. The server decides on the real role.
 */
export function canActOnStage(workingRole: StaffRole | undefined, stage: CollectionStage | null | undefined): boolean {
  if (teamOf(workingRole) !== "RECOVERY") return true;
  return stage === "RECOVERY";
}

/**
 * Which team's executives the WORKING role assigns on a case in `stage`: a desk role always its own team
 * (each team has its own officer slot on the case — the Collection Head keeps assigning collection
 * executives after sending a case to Recovery); Admin the case's stage.
 */
export function assignTeam(workingRole: StaffRole | undefined, stage: CollectionStage | null | undefined): CollectionStage {
  return teamOf(workingRole) ?? stage ?? "COLLECTION";
}

/**
 * Whether the WORKING role may DECIDE money (approve/reject a settlement, release a settlement payment)
 * on a loan in `stage`: a Collection-stage loan → the Collection Head; a Recovery-stage loan → Admin
 * only (the recovery agency is external). Mirrors the server's `assertMayApprove`
 * (`RECOVERY_ADMIN_APPROVAL`). The Admin working role decides Recovery-stage money only — Collection-stage
 * decisions stay with the Collection Head working role, as before.
 */
export function canApproveStage(workingRole: StaffRole | undefined, stage: CollectionStage | null | undefined): boolean {
  const s = stage ?? "COLLECTION";
  if (workingRole === "ADMIN") return s === "RECOVERY";
  if (workingRole === "COLLECTION_HEAD") return s === "COLLECTION";
  return false;
}

/** Who decides money on a loan in `stage`, for "Awaiting …" copy. */
export function approverOf(stage: CollectionStage | null | undefined): string {
  return stage === "RECOVERY" ? "Admin" : "Collection Head";
}

/** Why a button is missing on a row, for a tooltip/badge. */
export function stageLockReason(stage: CollectionStage): string {
  return stage === "RECOVERY"
    ? "Sent to Recovery — money on this loan is decided by Admin."
    : "Not sent to Recovery — the Collection Head hands cases over.";
}

export const STAGE_LABEL: Record<CollectionStage, string> = {
  COLLECTION: "Collection",
  RECOVERY: "Recovery",
};

/** The DPD buckets each team works, in register order (bucket ids as the backend sends them). */
export const RECOVERY_BUCKETS = ["T8_T30", "T30_T60", "T60_T90", "T90_PLUS"] as const;
