"use client";

import * as React from "react";
import { Download } from "lucide-react";
import {
  ApplicationApiError,
  borrowerApi,
  openDocument,
  type DocumentContent,
  type LoanView,
} from "@/lib/api/applications";
import { formatDate } from "@/lib/utils";

/**
 * The borrower's loan letters: the Settlement Letter once a full & final settlement is approved,
 * and — once the loan is closed — the NOC (or, for a settled loan, the Settlement Closure Letter).
 * Shared by Past loans (`LoanDetailBody`) and the dashboard so both offer the same downloads.
 */
export function LoanLetters({
  loan,
  settlement,
  className = "mt-3",
}: {
  loan: Pick<LoanView, "id" | "status" | "nocDueOn" | "nocSentAt">;
  /** An approved full & final settlement exists on the loan. */
  settlement: boolean;
  className?: string;
}) {
  const closed = loan.status === "CLOSED" || loan.status === "REPAID";
  if (!closed && !settlement) return null;
  return (
    <div className={`space-y-2 ${className}`}>
      {settlement && (
        <LetterButton label="Download settlement letter" fetch={() => borrowerApi.settlementLetter(loan.id)} />
      )}
      {closed && (
        <LetterButton
          label={settlement ? "Download settlement closure letter" : "Download NOC"}
          fetch={() => borrowerApi.closureCertificate(loan.id)}
        />
      )}
      {closed && !loan.nocSentAt && loan.nocDueOn && (
        <p className="text-xs text-muted">
          We&apos;ll e-mail your {settlement ? "settlement closure letter" : "NOC"} from {formatDate(loan.nocDueOn)}, once
          every payment is reconciled.
        </p>
      )}
    </div>
  );
}

function LetterButton({ label, fetch }: { label: string; fetch: () => Promise<DocumentContent> }) {
  const [busy, setBusy] = React.useState(false);
  const [error, setError] = React.useState<string | null>(null);
  const download = async () => {
    setBusy(true);
    setError(null);
    try {
      openDocument(await fetch(), true);
    } catch (e) {
      // NOC_NOT_READY / SETTLEMENT_NEEDS_REVIEW carry a borrower-readable reason.
      setError(
        e instanceof ApplicationApiError && (e.code === "NOC_NOT_READY" || e.code === "SETTLEMENT_NEEDS_REVIEW")
          ? e.message
          : "Could not download the letter. Please try again.",
      );
    } finally {
      setBusy(false);
    }
  };
  return (
    <>
      <button type="button" className="btn btn-outline btn-block" onClick={download} disabled={busy}>
        <Download size={16} /> {busy ? "Preparing…" : label}
      </button>
      {error && <p className="text-xs text-error-600">{error}</p>}
    </>
  );
}
