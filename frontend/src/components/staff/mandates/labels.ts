import type { BadgeVariant } from "@/components/ui/badge";

/** Mandate status as the console shows it (CANCELLED is derived server-side from cancelled_at). */
export const MANDATE_STATUS: Record<string, { label: string; tone: BadgeVariant }> = {
  ACTIVE: { label: "Active", tone: "success" },
  PENDING_AUTHORIZATION: { label: "Awaiting authorisation", tone: "warning" },
  AUTHORIZATION_FAILED: { label: "Authorisation failed", tone: "error" },
  EXPIRED: { label: "Expired", tone: "error" },
  CANCELLED: { label: "Cancelled", tone: "neutral" },
  BANK_UNSUPPORTED: { label: "Bank not supported", tone: "warning" },
  REVOKED: { label: "Revoked by customer/bank", tone: "error" },
};

export const DEBIT_STATUS: Record<string, { label: string; tone: BadgeVariant }> = {
  SCHEDULED: { label: "Scheduled", tone: "warning" },
  IN_PROGRESS: { label: "In progress", tone: "info" },
  SUCCEEDED: { label: "Succeeded", tone: "success" },
  FAILED: { label: "Failed", tone: "error" },
  FAILED_TECHNICAL: { label: "Failed (technical)", tone: "error" },
  CANCELLED: { label: "Cancelled", tone: "neutral" },
  SKIPPED: { label: "Skipped", tone: "neutral" },
};

/** eNACH checklist labels (server groups the customer's newest mandate; NONE = never registered). */
export const ENACH_LABEL: Record<string, string> = { ACTIVE: "Active", PENDING: "Pending", FAILED: "Failed", NONE: "None" };
export const ENACH_TONE: Record<string, BadgeVariant> = { ACTIVE: "success", PENDING: "warning", FAILED: "error", NONE: "neutral" };

/** The grouped eNACH state of a stored mandate status (mirrors the worklist SQL). */
export function enachGroup(status: string | null | undefined): string {
  if (!status) return "NONE";
  if (status === "ACTIVE") return "ACTIVE";
  if (status === "PENDING_AUTHORIZATION") return "PENDING";
  return "FAILED"; // AUTHORIZATION_FAILED, EXPIRED, BANK_UNSUPPORTED, REVOKED, CANCELLED
}

/** Who presented a debit: the staffer for a manual one, the sweep for a scheduled one. */
export function presentedBy(d: { trigger: string; actorName: string | null; actorRole: string | null }): string {
  if (d.actorName) return `${d.actorName}${d.actorRole ? ` (${d.actorRole.replace(/_/g, " ").toLowerCase()})` : ""}`;
  return d.trigger === "SCHEDULED" ? "Automatic sweep" : "—";
}
