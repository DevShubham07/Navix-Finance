"use client";

/**
 * The Collection → Recovery handover (V111). Nothing goes to Recovery by itself: the Collection Head (or
 * Admin) sends a loan there once it is more than 6 days past due, and can recall it. The collections team
 * keeps working a case it has sent; the external recovery agency reaches only sent cases.
 *
 *  - `SendToRecoveryDialog` — one or many loans (the DPD register's selection, or a single case).
 *  - `RecallFromRecoveryDialog` — take a case back, with a reason.
 *  - `RecoveryHandoverPanel` — the per-case block in Customer 360 / the loan dialog: where the case is,
 *    the button for the next step, and the send/recall trail.
 */

import * as React from "react";
import { useMutation, useQuery, useQueryClient } from "@tanstack/react-query";
import { ArrowRightLeft, Loader2, Undo2 } from "lucide-react";
import { Dialog, DialogHeader, DialogTitle, toast } from "@/components/ui";
import { collectionsApi, type CaseDetailView, type RecoveryHandoverResult } from "@/lib/api/applications";
import { RECOVERY_START_DPD, canHandOver, eligibleForRecovery } from "@/lib/collections/stage";
import { errMessage } from "@/components/staff/pipeline/hooks";
import type { StaffRole } from "@/lib/auth/rbac";
import { formatDateTime } from "@/lib/utils";

/** Every surface that shows a case's stage. */
const HANDOVER_INVALIDATE_KEYS = [
  ["collections-worklist"],
  ["collections-cases"],
  ["collection-cases"],
  ["collection-case"],
  ["collections-case-by-loan"],
  ["collections-interactions"],
  ["collection-stage-history"],
  ["staff-queue"],
  ["staff-dashboard-queue"],
  ["dashboard"],
] as const;

/** Human labels for the case audit trail (collection_stage_event.action). */
const TRAIL_LABEL: Record<string, string> = {
  SENT_TO_RECOVERY: "Sent to Recovery",
  RECALLED: "Recalled to Collections",
  ASSIGNED: "Assigned",
  INTERACTION_LOGGED: "Interaction logged",
  PAYMENT_RAISED: "Payment recorded",
  PAYMENT_APPROVED: "Payment approved",
  PAYMENT_REJECTED: "Payment rejected",
  SETTLEMENT_PROPOSED: "Settlement proposed",
  SETTLEMENT_APPROVED: "Settlement approved",
  SETTLEMENT_REJECTED: "Settlement rejected",
  DEBIT_PRESENTED: "NACH debit presented",
  DEBIT_CANCELLED: "NACH debit cancelled",
  PAY_LINK_SENT: "Pay link sent",
  COMPLAINT_RAISED: "Complaint raised",
  COMPLAINT_UPDATED: "Complaint updated",
};

function useInvalidateHandover() {
  const qc = useQueryClient();
  return () => {
    for (const key of HANDOVER_INVALIDATE_KEYS) qc.invalidateQueries({ queryKey: key });
  };
}

export function SendToRecoveryDialog({
  loanIds,
  open,
  onClose,
  onDone,
}: {
  loanIds: number[];
  open: boolean;
  onClose: () => void;
  /** Called once the send finished — the register clears its selection here. */
  onDone?: () => void;
}) {
  const invalidate = useInvalidateHandover();
  const [note, setNote] = React.useState("");
  const [result, setResult] = React.useState<RecoveryHandoverResult | null>(null);

  React.useEffect(() => {
    if (open) {
      setNote("");
      setResult(null);
    }
  }, [open]);

  const m = useMutation({
    mutationFn: () => collectionsApi.sendToRecovery([...loanIds], note.trim() || undefined),
    onSuccess: (r) => {
      setResult(r);
      invalidate();
      onDone?.();
      if (r.sent.length > 0) {
        toast.success(`${r.sent.length} loan${r.sent.length === 1 ? "" : "s"} sent to Recovery`);
      }
      if (r.skipped.length === 0) onClose();
    },
  });

  if (!open) return null;
  const n = loanIds.length;

  return (
    <Dialog open onClose={onClose} className="max-w-md" aria-label="Send to Recovery">
      <DialogHeader>
        <DialogTitle>
          Send {n === 1 ? `loan #${loanIds[0]}` : `${n} loans`} to Recovery
        </DialogTitle>
        <p className="text-sm text-muted">
          The recovery agency gets {n === 1 ? "this case" : "these cases"} in its Unallocated queue. Your collections
          executive stays on {n === 1 ? "it" : "them"} and keeps working. Only loans more than{" "}
          {RECOVERY_START_DPD - 1} days past due can be sent; the rest are skipped. Settlements and payments on a
          Recovery case are decided by Admin.
        </p>
      </DialogHeader>

      {result ? (
        <div className="space-y-2 text-sm">
          <p>
            <strong>{result.sent.length}</strong> sent · <strong>{result.skipped.length}</strong> skipped
          </p>
          {result.skipped.length > 0 && (
            <ul className="max-h-48 space-y-1 overflow-y-auto rounded border border-line p-2 text-xs">
              {result.skipped.map((s) => (
                <li key={s.loanId}>
                  <span className="font-mono">#{s.loanId}</span> — {s.message}
                </li>
              ))}
            </ul>
          )}
          <div className="flex justify-end pt-2">
            <button onClick={onClose} className="btn btn-navy">
              Done
            </button>
          </div>
        </div>
      ) : (
        <>
          <label className="field">
            <span>Note for the recovery agency (optional)</span>
            <textarea
              value={note}
              onChange={(e) => setNote(e.target.value)}
              maxLength={500}
              rows={3}
              placeholder="e.g. Not reachable on any number since the due date"
              className="w-full rounded border border-line px-3 py-2 text-sm"
            />
          </label>
          {m.error && <p className="mt-2 text-sm text-error-700">{errMessage(m.error)}</p>}
          <div className="mt-5 flex justify-end gap-2">
            <button onClick={onClose} className="btn btn-outline">
              Cancel
            </button>
            <button
              onClick={() => m.mutate()}
              disabled={n === 0 || m.isPending}
              className="btn btn-navy disabled:opacity-50"
            >
              {m.isPending && <Loader2 size={14} className="animate-spin" />} Send to Recovery
            </button>
          </div>
        </>
      )}
    </Dialog>
  );
}

export function RecallFromRecoveryDialog({
  caseId,
  loanId,
  open,
  onClose,
}: {
  caseId: string;
  loanId: number;
  open: boolean;
  onClose: () => void;
}) {
  const invalidate = useInvalidateHandover();
  const [note, setNote] = React.useState("");
  React.useEffect(() => {
    if (open) setNote("");
  }, [open]);

  const m = useMutation({
    mutationFn: () => collectionsApi.recallFromRecovery(caseId, note.trim()),
    onSuccess: () => {
      invalidate();
      toast.success(`Loan #${loanId} is back with Collections`);
      onClose();
    },
  });

  if (!open) return null;
  return (
    <Dialog open onClose={onClose} className="max-w-md" aria-label="Recall from Recovery">
      <DialogHeader>
        <DialogTitle>Recall loan #{loanId} from Recovery</DialogTitle>
        <p className="text-sm text-muted">
          The recovery agency loses access to this borrower at once, and its recovery executive is taken off the
          case. Your collections executive carries on.
        </p>
      </DialogHeader>
      <label className="field">
        <span>Reason (required)</span>
        <textarea
          value={note}
          onChange={(e) => setNote(e.target.value)}
          maxLength={500}
          rows={3}
          placeholder="e.g. Borrower agreed to pay on salary day"
          className="w-full rounded border border-line px-3 py-2 text-sm"
        />
      </label>
      {m.error && <p className="mt-2 text-sm text-error-700">{errMessage(m.error)}</p>}
      <div className="mt-5 flex justify-end gap-2">
        <button onClick={onClose} className="btn btn-outline">
          Cancel
        </button>
        <button
          onClick={() => m.mutate()}
          disabled={!note.trim() || m.isPending}
          className="btn btn-navy disabled:opacity-50"
        >
          {m.isPending && <Loader2 size={14} className="animate-spin" />} Recall to Collections
        </button>
      </div>
    </Dialog>
  );
}

/**
 * Where a case is (Collection / sent to Recovery), the next step for the Collection Head or Admin, and the
 * send/recall trail. `kase` null = no case yet (a loan nobody has worked): it can still be sent.
 */
export function RecoveryHandoverPanel({
  loanId,
  dpd,
  kase,
  live,
  role,
}: {
  loanId: number;
  dpd: number;
  kase: CaseDetailView | null;
  /** The loan is ACTIVE / OVERDUE / IN_COLLECTIONS — a closed loan is never sent. */
  live: boolean;
  /** The caller's WORKING role (the host surface's own session source). */
  role: StaffRole | undefined;
}) {
  const [sendOpen, setSendOpen] = React.useState(false);
  const [recallOpen, setRecallOpen] = React.useState(false);
  const inRecovery = kase?.stage === "RECOVERY";
  const handOver = canHandOver(role);
  const historyQ = useQuery({
    queryKey: ["collection-stage-history", kase?.id],
    queryFn: () => collectionsApi.stageHistory(kase!.id),
    enabled: kase?.id != null,
  });

  return (
    <div className="rounded-lg border border-line bg-white p-3">
      <div className="flex flex-wrap items-center justify-between gap-2">
        <div className="text-sm">
          <span className="font-semibold text-navy">Stage: </span>
          {inRecovery ? (
            <span className="font-semibold text-error-700">
              Recovery
              {kase?.sentToRecoveryAt && (
                <span className="font-normal text-muted">
                  {" "}
                  · sent {formatDateTime(kase.sentToRecoveryAt)}
                  {kase.sentToRecoveryByName ? ` by ${kase.sentToRecoveryByName}` : ""}
                </span>
              )}
            </span>
          ) : (
            <span className="font-semibold text-ink">Collection</span>
          )}
          {inRecovery && (
            <span className="ml-2 text-xs text-muted">
              Recovery executive: {kase?.recoveryOfficerName ?? "Unallocated"} · Collections executive:{" "}
              {kase?.collectionOfficerName ?? "—"}
            </span>
          )}
        </div>
        {handOver && live && !inRecovery && (
          <button
            onClick={() => setSendOpen(true)}
            disabled={!eligibleForRecovery(dpd)}
            title={
              eligibleForRecovery(dpd)
                ? "Hand this case to the recovery agency"
                : `Only ${dpd} days past due — a loan can go to Recovery once it is more than ${RECOVERY_START_DPD - 1} days past due`
            }
            className="btn btn-sm btn-outline disabled:opacity-50"
          >
            <ArrowRightLeft size={14} /> Send to Recovery
          </button>
        )}
        {handOver && inRecovery && kase && (
          <button onClick={() => setRecallOpen(true)} className="btn btn-sm btn-outline">
            <Undo2 size={14} /> Recall to Collections
          </button>
        )}
      </div>
      {(historyQ.data?.length ?? 0) > 0 && (
        <ul className="mt-2 space-y-1 border-t border-line pt-2 text-xs text-muted">
          {historyQ.data!.map((e, i) => (
            <li key={i}>
              <span className="font-semibold text-ink">{TRAIL_LABEL[e.action] ?? e.action}</span>
              {(e.fromOfficerId != null || e.toOfficerId != null) &&
                ` ${e.fromOfficerName ?? "Unassigned"} → ${e.toOfficerName ?? "Unassigned"}`}{" "}
              · {formatDateTime(e.at)} · {e.actorName ?? "System"}
              {e.actorRole ? ` (${e.actorRole.replace(/_/g, " ").toLowerCase()})` : ""} · DPD {e.dpd}
              {e.note ? ` — “${e.note}”` : ""}
            </li>
          ))}
        </ul>
      )}
      <SendToRecoveryDialog loanIds={[loanId]} open={sendOpen} onClose={() => setSendOpen(false)} />
      {kase && (
        <RecallFromRecoveryDialog
          caseId={kase.id}
          loanId={loanId}
          open={recallOpen}
          onClose={() => setRecallOpen(false)}
        />
      )}
    </div>
  );
}
