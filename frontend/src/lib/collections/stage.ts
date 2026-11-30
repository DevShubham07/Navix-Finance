import type { StaffRole } from "@/lib/auth/rbac";

/**
 * Collection vs Recovery — mirrors the backend `CollectionStage` (navix-common). Decided LIVE from days
 * past due, never stored:
 *
 *  - **Collection** — not yet due, or 1–7 days past due → Collection Head / Collection Executive.
 *  - **Recovery** — **more than 7 days past due (DPD 8+)** → Recovery Head / Recovery Executive.
 *
 * When a loan crosses the line its case leaves the collection executive's desk and lands, unallocated,
 * in the Recovery Head's queue. Collections keeps read access (history), not actions. ADMIN acts on both.
 * The server refuses a wrong-stage action with `RECOVERY_STAGE` / `COLLECTION_STAGE`; these helpers only
 * hide buttons that would be refused.
 */
export type CollectionStage = "COLLECTION" | "RECOVERY";

/** First day past due that belongs to Recovery. Keep equal to `CollectionStage.RECOVERY_START_DPD`. */
export const RECOVERY_START_DPD = 8;

/** One-line rule for UI copy. */
export const RECOVERY_RULE = "Recovery handles loans more than 7 days past due (DPD 8+); Collections handles up to DPD 7.";

export function stageOf(dpd: number | null | undefined): CollectionStage {
  return (dpd ?? 0) >= RECOVERY_START_DPD ? "RECOVERY" : "COLLECTION";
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
 * Whether the WORKING role may act on a loan in `stage` — UI scoping, like every other button in the
 * console (an ADMIN working as Collection Head sees a Collection Head's buttons). The server decides on
 * the real role. A non-desk role is not decided here (its own permission gates apply).
 */
export function canActOnStage(workingRole: StaffRole | undefined, stage: CollectionStage | null | undefined): boolean {
  if (!workingRole || workingRole === "ADMIN") return true;
  const team = teamOf(workingRole);
  return team == null || stage == null || team === stage;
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
    ? "More than 7 days past due — the Recovery team handles this loan."
    : "Not yet in Recovery — Collections handles loans up to 7 days past due.";
}

export const STAGE_LABEL: Record<CollectionStage, string> = {
  COLLECTION: "Collection",
  RECOVERY: "Recovery",
};

/** The DPD buckets each team works, in register order (bucket ids as the backend sends them). */
export const RECOVERY_BUCKETS = ["T8_T30", "T30_T60", "T60_T90", "T90_PLUS"] as const;
