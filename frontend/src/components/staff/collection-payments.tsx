"use client";

import * as React from "react";
import { useMutation, useQuery, useQueryClient } from "@tanstack/react-query";
import { CheckCircle2, HandCoins, Loader2, Send, ShieldCheck, XCircle } from "lucide-react";
import { EmptyState, ErrorState, Input, Select, Skeleton, StatusBadge, toast } from "@/components/ui";
import { PaymentProofLink } from "@/components/ui/payment-proof-link";
import { ProofFilePicker, ProofThumbnail } from "@/components/ui/proof-viewer";
import { errMessage, PermissionGate } from "@/components/staff/live-pipeline";
import {
  collectionsApi,
  paiseToINR,
  rupeesToPaise,
  sendPayLink,
  storageApi,
  COLLECTION_PAYMENT_KINDS,
  type CollectionPaymentKind,
  type CollectionPaymentView,
} from "@/lib/api/applications";
import { formatDateTime } from "@/lib/utils";
import { useStaffMe } from "@/components/staff/pipeline/hooks";
import { approverOf, canApproveStage, stageLockReason } from "@/lib/collections/stage";
import { parsePositiveRupees, sanitizeRupeeInput } from "@/lib/collections/rupee-amount-input";

/**
 * The collections payment chain (V47; revamp.md decisions 43, 44) on the staff side.
 *
 * <p>Three surfaces, one rule: **the officer who takes a payment never books it.** They record it
 * here; the Accountant validates it against the bank on their own queue; only that validation
 * credits the loan. A settlement takes one extra hop through the Collection Head, because it writes
 * off part of the debt.
 */

/** Human labels only — the tone comes from `StatusBadge kind="collectionPayment"`. */
const STATUS_LABEL: Record<string, string> = {
  PENDING_HEAD: "Awaiting Collection Head",
  PENDING_ACCOUNTANT: "Awaiting accountant",
  VALIDATED: "Validated",
  REJECTED: "Rejected",
};

export function PaymentStatusPill({ status }: { status: string }) {
  return (
    <StatusBadge kind="collectionPayment" value={status}>
      {STATUS_LABEL[status] ?? status}
    </StatusBadge>
  );
}

function kindLabel(kind: CollectionPaymentKind) {
  return COLLECTION_PAYMENT_KINDS.find((k) => k.value === kind)?.label ?? kind;
}

/**
 * Upload a payment screenshot the way the borrower's /repay does (presign -> browser->S3 PUT) and
 * return its key. A repayment-proof key is what the ledger presigns, so once the accountant
 * validates the payment the same screenshot shows on the loan's repayment rows too.
 */
export async function uploadPaymentProof(file: File): Promise<string> {
  const up = await storageApi.presignUpload({
    category: "REPAYMENT_PROOF",
    // The key is copied onto payment.proof_url (varchar 255) on validation, so keep it short.
    filename: file.name.slice(-100),
    contentType: file.type || "application/octet-stream",
  });
  await storageApi.putToPresignedUrl(up.url, file);
  return up.key;
}

// ---------------------------------------------------------------------------
// Record a payment — Collection Executive / Head, on the case detail page
// ---------------------------------------------------------------------------

export function RecordPaymentCard({ caseId, onRaised }: { caseId: string; onRaised?: () => void }) {
  const qc = useQueryClient();
  const [kind, setKind] = React.useState<CollectionPaymentKind>("PART_PAYMENT");
  const [amount, setAmount] = React.useState("");
  const [paidOn, setPaidOn] = React.useState(() => new Date().toISOString().slice(0, 10));
  const [txnRef, setTxnRef] = React.useState("");
  const [proofRef, setProofRef] = React.useState("");
  const [proofFile, setProofFile] = React.useState<File | null>(null);
  // Null while the box is empty, a lone ".", or zero — submit stays disabled until it is an amount.
  const rupees = parsePositiveRupees(amount);
  // A case can hold more than one open settlement (an approved figure plus a newer proposal); the
  // server then needs to be told which one a settlement payment pays.
  const [settlementId, setSettlementId] = React.useState("");
  const settlementsQ = useQuery({
    queryKey: ["collections-settlements"],
    queryFn: collectionsApi.listSettlements,
    enabled: kind === "SETTLEMENT",
  });
  const openSettlements = (settlementsQ.data ?? []).filter(
    (st) => st.collectionCaseId === caseId && st.status !== "REJECTED",
  );

  const raise = useMutation({
    mutationFn: async (value: number) =>
      collectionsApi.raisePayment(caseId, {
        kind,
        amountPaise: rupeesToPaise(value),
        paidOn: paidOn || undefined,
        txnRef: txnRef.trim() || undefined,
        // An attached screenshot is the proof; the note box is the fallback when there is none.
        proofRef: proofFile ? await uploadPaymentProof(proofFile) : proofRef.trim() || undefined,
        settlementId: kind === "SETTLEMENT" && settlementId ? settlementId : undefined,
      }),
    onSuccess: (data) => {
      setAmount("");
      setTxnRef("");
      setProofRef("");
      setProofFile(null);
      qc.invalidateQueries({ queryKey: ["collection-payments"] });
      onRaised?.();
      // Was a success line that never cleared; the payment itself stays visible (with its status)
      // in "Payments collected" once the list refetches.
      toast.success(
        `Recorded ${paiseToINR(data.amountPaise)} — ${
          data.status === "PENDING_HEAD" ? "waiting on the Collection Head." : "waiting on the accountant."
        }`,
      );
    },
  });

  const hint = COLLECTION_PAYMENT_KINDS.find((k) => k.value === kind)?.hint;

  return (
    <PermissionGate permission="collections:interact">
      <div className="rounded border border-line bg-white p-5 shadow-sm">
        <div className="mb-3 flex items-center gap-2 text-sm font-semibold text-navy">
          <HandCoins size={16} /> Record a payment
        </div>
        <Select
          label="What did the borrower pay?"
          value={kind}
          onChange={(e) => setKind(e.target.value as CollectionPaymentKind)}
          options={COLLECTION_PAYMENT_KINDS.map((k) => ({ value: k.value, label: k.label }))}
        />
        {hint && <p className="-mt-1 mb-3 text-xs text-muted">{hint}</p>}
        {kind === "SETTLEMENT" && openSettlements.length > 1 && (
          <Select
            label="Which settlement does this pay?"
            value={settlementId}
            onChange={(e) => setSettlementId(e.target.value)}
            options={[
              { value: "", label: "The approved one (if there is exactly one)" },
              ...openSettlements.map((st) => ({
                value: st.id,
                label: `${paiseToINR(st.settlementAmountPaise ?? 0)} · ${st.status === "APPROVED" ? "Approved" : "Proposed"} ${formatDateTime(st.createdAt)}`,
              })),
            ]}
          />
        )}
        <Input
          label="Amount (₹)"
          inputMode="decimal"
          value={amount}
          onChange={(e) => setAmount(sanitizeRupeeInput(e.target.value))}
          placeholder="5000"
        />
        <Input label="Paid on" type="date" value={paidOn} onChange={(e) => setPaidOn(e.target.value)} />
        <Input
          label="Transaction id (optional)"
          value={txnRef}
          onChange={(e) => setTxnRef(e.target.value)}
          placeholder="UTR / UPI reference"
        />
        <ProofFilePicker label="Payment screenshot (optional)" file={proofFile} onChange={setProofFile} />
        {!proofFile && (
          <Input
            label="Proof note (optional)"
            value={proofRef}
            onChange={(e) => setProofRef(e.target.value)}
            placeholder="A note, if you have no screenshot"
          />
        )}
        {raise.error && <p className="mb-2 text-sm text-error-700">{errMessage(raise.error)}</p>}
        <button
          onClick={() => rupees != null && raise.mutate(rupees)}
          disabled={raise.isPending || rupees == null}
          className="btn btn-sm btn-gold btn-block disabled:opacity-50"
        >
          {raise.isPending ? <Loader2 size={13} className="animate-spin" /> : null} Record payment
        </button>
        <p className="mt-2 text-xs text-muted">
          Nothing is credited to the loan until the accountant validates it against the bank.
        </p>
      </div>
    </PermissionGate>
  );
}

// ---------------------------------------------------------------------------
// Send pay link — the approved payment reminder, 08:00-19:00 IST, once per case a day
// ---------------------------------------------------------------------------

/** Whether it is currently inside the 08:00-19:00 IST contact window (the server enforces it too). */
function insideContactHours(now = new Date()): boolean {
  const hour = Number(new Intl.DateTimeFormat("en-GB", { timeZone: "Asia/Kolkata", hour: "2-digit", hour12: false }).format(now)) % 24;
  return hour >= 8 && hour < 19;
}

export function SendPayLinkCard({ caseId, onSent }: { caseId: string; onSent?: () => void }) {
  const qc = useQueryClient();
  const [open, setOpen] = React.useState(() => insideContactHours());
  // The window opens/closes while the page is open: re-check every minute.
  React.useEffect(() => {
    const t = setInterval(() => setOpen(insideContactHours()), 60_000);
    return () => clearInterval(t);
  }, []);
  const send = useMutation({
    mutationFn: () => sendPayLink(caseId),
    onSuccess: (r) => {
      toast.success(`Payment reminder sent — ${paiseToINR(r.outstandingPaise)} outstanding.`);
      qc.invalidateQueries({ queryKey: ["collection-stage-history"] });
      onSent?.();
    },
    onError: (e) => toast.error(errMessage(e)),
  });
  return (
    <PermissionGate permission="collections:interact">
      <div className="rounded border border-line bg-white p-5 shadow-sm">
        <div className="mb-2 flex items-center gap-2 text-sm font-semibold text-navy">
          <Send size={16} /> Send pay link
        </div>
        <p className="mb-3 text-xs text-muted">
          Sends the borrower the approved payment reminder with the live amount and the pay link. Allowed 8am–7pm IST,
          once per case a day.
        </p>
        <button
          onClick={() => send.mutate()}
          disabled={send.isPending || !open}
          title={open ? undefined : "Payment links can only be sent between 8am and 7pm IST"}
          className="btn btn-sm btn-outline btn-block disabled:opacity-50"
        >
          {send.isPending ? <Loader2 size={13} className="animate-spin" /> : null} Send pay link
        </button>
        {!open && <p className="mt-2 text-xs text-muted">Outside contact hours (8am–7pm IST).</p>}
      </div>
    </PermissionGate>
  );
}

// ---------------------------------------------------------------------------
// A case's payment history
// ---------------------------------------------------------------------------

export function CasePaymentsCard({ caseId }: { caseId: string }) {
  const q = useQuery({
    queryKey: ["collection-payments", "case", caseId],
    queryFn: () => collectionsApi.listCasePayments(caseId),
    enabled: !!caseId,
  });
  const rows = q.data ?? [];

  return (
    <div className="rounded border border-line bg-white p-5 shadow-sm text-sm">
      <div className="mb-3 flex items-center gap-2 text-sm font-semibold text-navy">
        <ShieldCheck size={16} /> Payments collected
      </div>
      {q.isLoading ? (
        <Skeleton variant="line" rows={3} />
      ) : q.error ? (
        // Without this branch a failed GET read as "No payments recorded on this case yet."
        <ErrorState error={q.error} onRetry={() => void q.refetch()} className="py-4" />
      ) : rows.length === 0 ? (
        <EmptyState title="No payments recorded on this case yet." className="py-4" />
      ) : (
        <ul className="divide-y divide-line">
          {rows.map((p) => (
            <li key={p.id} className="py-2.5">
              <div className="flex items-baseline justify-between gap-3">
                <span className="font-semibold text-navy">{paiseToINR(p.amountPaise)}</span>
                <PaymentStatusPill status={p.status} />
              </div>
              <div className="mt-0.5 text-xs text-muted">
                {kindLabel(p.kind)} · paid {p.paidOn ?? "—"} · recorded by {p.raisedByName ?? `#${p.raisedBy}`}
                {p.txnRef ? ` · ${p.txnRef}` : ""}
                {p.proofUrl && (
                  <>
                    {" · "}
                    <PaymentProofLink url={p.proofUrl} />
                  </>
                )}
              </div>
              {p.remarks && (
                <div className="mt-1 text-xs text-ink">
                  <span className="text-muted">{p.validatedByName ?? "Reviewer"}:</span> {p.remarks}
                </div>
              )}
            </li>
          ))}
        </ul>
      )}
    </div>
  );
}

// ---------------------------------------------------------------------------
// The Collection Head's approval queue (settlement payments only)
// ---------------------------------------------------------------------------

export function CollectionPaymentApprovalQueue() {
  const qc = useQueryClient();
  const q = useQuery({
    queryKey: ["collection-payments", "PENDING_HEAD"],
    queryFn: () => collectionsApi.listPayments("PENDING_HEAD"),
    refetchInterval: 10000,
  });
  const onDone = () => qc.invalidateQueries({ queryKey: ["collection-payments"] });

  return (
    <QueueShell
      title="Settlement payments to approve"
      info="Payments recorded against a settlement. Approving does both halves of your decision — it approves the settlement itself and releases the payment to the accountant to validate. Rejecting (with remarks) sends it back to the officer; the settlement itself is left as it is. You cannot decide one you recorded yourself."
      rows={q.data ?? []}
      loading={q.isLoading}
      empty="No settlement payments waiting on you."
      error={q.error}
      actions={(p) => <HeadActions payment={p} onDone={onDone} />}
      proofActions={(p, close) => (
        <HeadActions
          payment={p}
          onDone={() => {
            close();
            return onDone();
          }}
        />
      )}
    />
  );
}

/** The Collection Head's approve / reject on a settlement payment (remarks mandatory on reject). */
function HeadActions({ payment, onDone }: { payment: CollectionPaymentView; onDone: () => unknown }) {
  const role = useStaffMe().data?.role;
  const [remarks, setRemarks] = React.useState("");
  const m = useMutation({
    mutationFn: (approve: boolean) =>
      approve
        ? collectionsApi.headApprovePayment(payment.id)
        : collectionsApi.headRejectPayment(payment.id, remarks.trim()),
    onSuccess: (_data, approve) => {
      toast.success(approve ? "Settlement payment approved" : "Settlement payment rejected");
      return onDone();
    },
  });

  // A Collection-stage payment is the Collection Head's to release; a Recovery-stage one (sent to Recovery) is
  // Admin's — the recovery agency is external. Anyone else reads it; the server refuses the decision.
  if (!canApproveStage(role, payment.stage)) {
    return (
      <span className="text-xs italic text-muted" title={payment.stage ? stageLockReason(payment.stage) : undefined}>
        Awaiting {approverOf(payment.stage)}
      </span>
    );
  }
  return (
    <div className="w-full max-w-sm">
      <label className="mb-1 block text-xs font-medium text-muted">Remarks (required to reject)</label>
      <textarea
        rows={2}
        value={remarks}
        onChange={(e) => setRemarks(e.target.value)}
        placeholder="Screenshot doesn't match / wrong amount…"
        className="mb-2 w-full rounded border border-line px-3 py-2 text-sm"
      />
      {m.error && <p className="mb-2 text-xs text-error-700">{errMessage(m.error)}</p>}
      <div className="flex gap-2">
        <button
          onClick={() => m.mutate(true)}
          disabled={m.isPending}
          className="btn btn-sm btn-navy disabled:opacity-50"
        >
          {m.isPending && m.variables === true ? (
            <Loader2 size={13} className="animate-spin" />
          ) : (
            <CheckCircle2 size={13} />
          )}{" "}
          Approve
        </button>
        <button
          onClick={() => m.mutate(false)}
          disabled={m.isPending || !remarks.trim()}
          className="btn btn-sm btn-outline disabled:opacity-50"
          title={remarks.trim() ? undefined : "Say why before rejecting"}
        >
          {m.isPending && m.variables === false ? (
            <Loader2 size={13} className="animate-spin" />
          ) : (
            <XCircle size={13} />
          )}{" "}
          Reject
        </button>
      </div>
    </div>
  );
}

// ---------------------------------------------------------------------------
// The Accountant's validation queue
// ---------------------------------------------------------------------------

export function CollectionPaymentValidationQueue() {
  const qc = useQueryClient();
  const q = useQuery({
    queryKey: ["collection-payments", "PENDING_ACCOUNTANT"],
    queryFn: () => collectionsApi.listPayments("PENDING_ACCOUNTANT"),
    refetchInterval: 10000,
  });

  return (
    <QueueShell
      title="Collections payments to validate"
      info="Money the collections team took from borrowers. Validating credits it to the loan; rejecting sends it back to the officer and the Collection Head with your remarks."
      rows={q.data ?? []}
      loading={q.isLoading}
      empty="No collections payments awaiting validation."
      error={q.error}
      actions={(p) => (
        <ValidateActions
          payment={p}
          onDone={() => qc.invalidateQueries({ queryKey: ["collection-payments"] })}
        />
      )}
      proofActions={(p, close) => (
        <ValidateActions
          payment={p}
          onDone={() => {
            close();
            return qc.invalidateQueries({ queryKey: ["collection-payments"] });
          }}
        />
      )}
    />
  );
}

function ValidateActions({ payment, onDone }: { payment: CollectionPaymentView; onDone: () => void }) {
  const [remarks, setRemarks] = React.useState("");
  const m = useMutation({
    mutationFn: (accept: boolean) => collectionsApi.validatePayment(payment.id, accept, remarks.trim() || undefined),
    onSuccess: (_data, accept) => {
      toast.success(accept ? "Payment validated" : "Payment rejected");
      return onDone();
    },
  });

  return (
    <div className="w-full max-w-sm">
      <label className="mb-1 block text-xs font-medium text-muted">Remarks</label>
      <textarea
        rows={2}
        value={remarks}
        onChange={(e) => setRemarks(e.target.value)}
        placeholder="Matched on the statement / amount doesn't match…"
        className="mb-2 w-full rounded border border-line px-3 py-2 text-sm"
      />
      {m.error && <p className="mb-2 text-xs text-error-700">{errMessage(m.error)}</p>}
      <div className="flex gap-2">
        <button
          onClick={() => m.mutate(true)}
          disabled={m.isPending}
          className="btn btn-sm btn-navy disabled:opacity-50"
        >
          {m.isPending ? <Loader2 size={13} className="animate-spin" /> : <CheckCircle2 size={13} />} Validate
        </button>
        {/* Remarks are mandatory on a reject — the officer has to be able to act on it. */}
        <button
          onClick={() => m.mutate(false)}
          disabled={m.isPending || !remarks.trim()}
          className="btn btn-sm btn-outline disabled:opacity-50"
          title={remarks.trim() ? undefined : "Say why before rejecting"}
        >
          <XCircle size={13} /> Reject
        </button>
      </div>
    </div>
  );
}

// ---------------------------------------------------------------------------

function QueueShell({
  title,
  info,
  rows,
  loading,
  empty,
  error,
  actions,
  proofActions,
}: {
  title: string;
  info: string;
  rows: CollectionPaymentView[];
  loading: boolean;
  empty: string;
  error: unknown;
  actions: (p: CollectionPaymentView) => React.ReactNode;
  /** Decision buttons repeated under the screenshot in the viewer, so the checker decides while looking at it. */
  proofActions?: (p: CollectionPaymentView, close: () => void) => React.ReactNode;
}) {
  return (
    <section>
      <div className="mb-1 flex items-baseline gap-2">
        <h3 className="font-serif text-lg text-navy">{title}</h3>
        <span className="text-xs text-muted">({rows.length})</span>
      </div>
      <p className="mb-3 text-xs text-muted">{info}</p>
      {error ? <p className="mb-2 text-sm text-error-700">{errMessage(error)}</p> : null}
      {loading ? (
        <div className="space-y-3">
          <Skeleton variant="row" />
          <Skeleton variant="row" />
        </div>
      ) : rows.length === 0 ? (
        <EmptyState title={empty} className="rounded border border-line bg-white" />
      ) : (
        <ul className="space-y-3">
          {rows.map((p) => (
            <li
              key={p.id}
              className="flex flex-col gap-3 rounded border border-line bg-white p-4 shadow-sm sm:flex-row sm:items-start sm:justify-between"
            >
              <div className="flex gap-3 text-sm">
                {p.proofUrl && (
                  <ProofThumbnail
                    src={p.proofUrl}
                    title={`Payment screenshot · ${paiseToINR(p.amountPaise)} · loan #${p.loanId}${p.txnRef ? ` · ${p.txnRef}` : ""}`}
                    footer={proofActions ? (close) => proofActions(p, close) : undefined}
                  />
                )}
                <div>
                <div className="font-semibold text-navy">
                  {paiseToINR(p.amountPaise)} · {kindLabel(p.kind)}
                </div>
                <div className="mt-0.5 text-xs text-muted">
                  {p.borrowerName ?? "Borrower"} · loan #{p.loanId} · paid {p.paidOn ?? "—"}
                  {p.txnRef ? ` · ${p.txnRef}` : ""}
                </div>
                <div className="mt-0.5 text-xs text-muted">
                  Recorded by {p.raisedByName ?? `#${p.raisedBy}`} on {formatDateTime(p.raisedAt)}
                </div>
                {p.proofUrl ? (
                  <div className="mt-1 text-xs">
                    <PaymentProofLink
                      url={p.proofUrl}
                      label="View screenshot"
                      footer={proofActions ? (close) => proofActions(p, close) : undefined}
                    />
                  </div>
                ) : (
                  p.proofRef && <div className="mt-1 text-xs text-ink">Proof: {p.proofRef}</div>
                )}
                </div>
              </div>
              {actions(p)}
            </li>
          ))}
        </ul>
      )}
    </section>
  );
}
