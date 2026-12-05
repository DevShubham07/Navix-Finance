"use client";

/**
 * "Close at amount paid": the Collection Head / Admin closes a part-paid loan by settlement at exactly
 * the verified amount already paid; the rest of the balance is waived (SettlementService.settleAtPaid).
 *
 * Two entry points share one confirmation dialog: the Collections tab card ({@link SettleAtPaidSection})
 * and the detail popup's header button ({@link SettleAtPaidHeaderButton}), so the action is one click
 * away whichever tab the popup opened on.
 */

import * as React from "react";
import { useMutation, useQuery, useQueryClient } from "@tanstack/react-query";
import { CheckCircle2 } from "lucide-react";
import { ConfirmDialog, toast } from "@/components/ui";
import { Field, FieldGrid } from "@/components/ui/field-grid";
import { Section } from "@/components/staff/detail-parts";
import { errMessage } from "@/components/staff/live-pipeline";
import { useStaffSession } from "@/lib/auth/staff-session";
import { formatDateTime } from "@/lib/utils";
import { collectionsApi, paiseToINR, type SettleAtPaidPreview } from "@/lib/api/applications";

const LIVE = ["ACTIVE", "OVERDUE", "IN_COLLECTIONS"];

/**
 * Who may close a loan at the amount paid (or direct-close it with nothing paid): the Collection Head
 * (working as Head) or ADMIN (working as Admin or Collection Head), on a Collection- or Recovery-stage
 * case. Mirrors SettlementService.settleAtPaid; the server decides.
 */
export function mayCloseAtPaid(realRole: string | undefined, role: string | undefined): boolean {
  if (realRole === "ADMIN") return role === "ADMIN" || role === "COLLECTION_HEAD";
  return realRole === "COLLECTION_HEAD" && role === "COLLECTION_HEAD";
}

/** Nothing owed, or the loan is no longer live (e.g. just closed): its entry points stay hidden. */
function hidden(p: SettleAtPaidPreview | undefined): boolean {
  return !p || p.blockCode === "NOTHING_OUTSTANDING" || p.blockCode === "LOAN_NOT_LIVE";
}

/** Nothing paid: closing waives the whole balance — the "Direct close". */
function label(p: SettleAtPaidPreview): string {
  return p.paidPaise > 0 ? `Close at amount paid (${paiseToINR(p.paidPaise)})` : "Direct close (waive all)";
}

function usePreview(caseId: string | null) {
  return useQuery({
    queryKey: ["collections-settle-at-paid", caseId],
    queryFn: () => collectionsApi.settleAtPaidPreview(caseId as string),
    enabled: caseId != null,
    retry: false,
  });
}

/** The confirmation (with the required reason) and the mutation behind both entry points. */
function SettleAtPaidDialog({
  caseId,
  preview: p,
  open,
  onClose,
  onSettled,
}: {
  caseId: string;
  preview: SettleAtPaidPreview;
  open: boolean;
  onClose: () => void;
  onSettled: () => void;
}) {
  const qc = useQueryClient();
  const pending = p.pendingProposals ?? [];
  const [note, setNote] = React.useState("");
  const [noteError, setNoteError] = React.useState<string | null>(null);
  const settle = useMutation({
    mutationFn: () => collectionsApi.settleAtPaid(caseId, note.trim()),
    onSuccess: (s) => {
      setNote("");
      onClose();
      for (const key of [
        "collections-settle-at-paid",
        "collections-settlements",
        "collections-case-by-loan",
        "collections-worklist",
        "customer-detail",
        "staff-application",
        "staff-repayments",
      ]) {
        void qc.invalidateQueries({ queryKey: [key] });
      }
      onSettled();
      toast.success(`Loan closed by settlement at ${paiseToINR(s.settlementAmountPaise)}`);
    },
  });
  React.useEffect(() => {
    if (open) {
      settle.reset();
      setNoteError(null);
    }
    // eslint-disable-next-line react-hooks/exhaustive-deps -- reset once per opening
  }, [open]);

  return (
    <ConfirmDialog
      open={open}
      title={p.paidPaise > 0 ? `Close this loan at ${paiseToINR(p.paidPaise)}?` : "Direct close this loan with nothing paid?"}
      confirmLabel="Settle and close loan"
      busy={settle.isPending}
      onClose={onClose}
      onConfirm={() => {
        if (!note.trim()) {
          setNoteError("Give a reason for the settlement.");
          return;
        }
        settle.mutate();
      }}
      body={
        <div className="space-y-2">
          <p>
            The {paiseToINR(p.paidPaise)} already paid becomes the full &amp; final settlement amount. The remaining{" "}
            <strong>{paiseToINR(p.outstandingPaise)}</strong> is waived and the loan is closed now. The borrower is told
            the loan is closed and gets the Settlement Letter and Settlement Closure Letter. This cannot be undone.
          </p>
          {pending.length > 0 && (
            <div className="rounded border border-warning-300 bg-warning-50 p-2 text-xs">
              <p className="font-semibold text-warning-800">
                {pending.length} settlement proposal{pending.length > 1 ? "s are" : " is"} still pending. Closing will
                reject {pending.length > 1 ? "them" : "it"}:
              </p>
              <table className="mt-1 w-full">
                <thead>
                  <tr className="text-left text-muted">
                    <th className="font-medium">Proposed on</th>
                    <th className="font-medium">Amount</th>
                    <th className="font-medium">Proposed by</th>
                  </tr>
                </thead>
                <tbody>
                  {pending.map((s) => (
                    <tr key={s.id}>
                      <td>{formatDateTime(s.createdAt)}</td>
                      <td className="font-mono">{paiseToINR(s.settlementAmountPaise ?? 0)}</td>
                      <td>{s.proposedByName ?? "—"}</td>
                    </tr>
                  ))}
                </tbody>
              </table>
            </div>
          )}
          <label className="block text-xs font-semibold text-ink">
            Reason (required)
            <textarea
              className="field mt-1 w-full"
              rows={3}
              maxLength={500}
              value={note}
              onChange={(e) => {
                setNote(e.target.value);
                if (e.target.value.trim()) setNoteError(null);
              }}
              placeholder="e.g. Borrower lost job; agreed to close at the amount paid"
            />
          </label>
          {noteError && <p className="text-xs text-error-700">{noteError}</p>}
          {settle.error && <p className="text-xs text-error-700">{errMessage(settle.error)}</p>}
        </div>
      }
    />
  );
}

/** Collections tab card: the figures, why it is blocked (if it is), and the button. */
export function SettleAtPaidSection({ caseId, onSettled }: { caseId: string; onSettled: () => void }) {
  const [open, setOpen] = React.useState(false);
  const q = usePreview(caseId);
  const p = q.data;
  if (q.isLoading || q.error || !p || hidden(p)) return null;

  return (
    <Section title="Close at amount paid" icon={CheckCircle2}>
      <FieldGrid cols={3}>
        <Field label="Paid so far" keyLabel tone="ink">{paiseToINR(p.paidPaise)}</Field>
        <Field label="Outstanding today" tone="error">{paiseToINR(p.outstandingPaise)}</Field>
        <Field label="Total dues (gross)">{paiseToINR(p.grossDuePaise)}</Field>
      </FieldGrid>
      <p className="mt-2 text-xs text-muted">
        Records the amount already paid as a full &amp; final settlement and closes the loan. The outstanding balance
        is waived.
      </p>
      {!p.eligible && p.blockMessage && <p className="mt-2 text-xs text-warning-700">{p.blockMessage}</p>}
      <div className="mt-3">
        <button
          type="button"
          className="btn btn-sm btn-gold disabled:opacity-50"
          disabled={!p.eligible}
          onClick={() => setOpen(true)}
        >
          {label(p)}
        </button>
      </div>
      <SettleAtPaidDialog caseId={caseId} preview={p} open={open} onClose={() => setOpen(false)} onSettled={onSettled} />
    </Section>
  );
}

/**
 * Detail popup header button: shown only on a live, part-paid loan whose case the signed-in
 * Collection Head / Admin may settle. Disabled with the reason as its tooltip while blocked.
 */
export function SettleAtPaidHeaderButton({
  loanId,
  loanStatus,
  onSettled,
}: {
  loanId: number | null | undefined;
  loanStatus: string | null | undefined;
  onSettled: () => void;
}) {
  const sess = useStaffSession().session;
  const [open, setOpen] = React.useState(false);
  const roleMayAct = mayCloseAtPaid(sess?.realRole, sess?.role);
  const live = loanId != null && LIVE.includes(String(loanStatus));
  // Same key as the Collections tab's case lookup, so the two share one fetch.
  const caseQ = useQuery({
    queryKey: ["collections-case-by-loan", loanId],
    queryFn: () => collectionsApi.caseByLoan(loanId as number),
    enabled: roleMayAct && live,
    retry: false,
  });
  const c = caseQ.data ?? null;
  const allowed = c != null && roleMayAct;
  const q = usePreview(allowed ? c.id : null);
  const p = q.data;
  if (!allowed || !c || !p || hidden(p)) return null;

  return (
    <>
      <button
        type="button"
        onClick={() => setOpen(true)}
        disabled={!p.eligible}
        title={p.eligible ? `Close the loan by settlement at ${paiseToINR(p.paidPaise)}` : (p.blockMessage ?? undefined)}
        className="inline-flex shrink-0 items-center gap-1 rounded border border-gold bg-gold/10 px-2 py-1 text-xs font-semibold text-navy hover:bg-gold/20 disabled:cursor-not-allowed disabled:opacity-50"
      >
        <CheckCircle2 size={13} /> {label(p)}
      </button>
      <SettleAtPaidDialog caseId={c.id} preview={p} open={open} onClose={() => setOpen(false)} onSettled={onSettled} />
    </>
  );
}
