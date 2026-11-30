"use client";

/**
 * Staff → Settings (ADMIN): file the NOC / settlement closure letter for loans that closed before
 * letters were kept. Preview first (counts only), then run: batches of 200 behind a loan-id cursor
 * until done. Sends nothing to any customer; skips loans already filed and loans with unreconciled
 * payments (reported by reason).
 */

import * as React from "react";
import { useQuery, useQueryClient } from "@tanstack/react-query";
import { Loader2 } from "lucide-react";
import { ErrorState, Skeleton } from "@/components/ui";
import { errMessage } from "@/components/staff/live-pipeline";
import { adminApi } from "@/lib/api/applications";

type Totals = { examined: number; filed: number; held: number; failed: number; heldByReason: Record<string, number> };

const ZERO: Totals = { examined: 0, filed: 0, held: 0, failed: 0, heldByReason: {} };

const humanReason = (r: string) => r.charAt(0) + r.slice(1).toLowerCase().replace(/_/g, " ");

export function ClosureLetterBackfill() {
  const qc = useQueryClient();
  const status = useQuery({ queryKey: ["closure-letter-status"], queryFn: adminApi.closureLetterStatus });
  const [running, setRunning] = React.useState(false);
  const [totals, setTotals] = React.useState<Totals | null>(null);
  const [error, setError] = React.useState<string | null>(null);

  const run = async () => {
    setRunning(true);
    setError(null);
    let acc: Totals = ZERO;
    setTotals(acc);
    try {
      let after: number | null = 0;
      while (after != null) {
        const b = await adminApi.backfillClosureLetters(after);
        const heldByReason = { ...acc.heldByReason };
        Object.entries(b.heldByReason).forEach(([k, v]) => (heldByReason[k] = (heldByReason[k] ?? 0) + v));
        acc = {
          examined: acc.examined + b.examined,
          filed: acc.filed + b.filed,
          held: acc.held + b.held,
          failed: acc.failed + b.failed,
          heldByReason,
        };
        setTotals(acc);
        after = b.nextAfterLoanId;
      }
    } catch (e) {
      setError(errMessage(e));
    } finally {
      setRunning(false);
      void qc.invalidateQueries({ queryKey: ["closure-letter-status"] });
    }
  };

  return (
    <section className="mb-8 max-w-2xl rounded border border-line bg-white p-5 shadow-sm">
      <div className="mb-1 text-sm font-semibold text-navy">Closure letters for past loans</div>
      <p className="mb-3 text-xs text-muted">
        Loans closed before letters were kept have no NOC (or settlement closure letter) in their documents. This
        files one for each of them. Nothing is sent to any customer. Loans with a payment still being reconciled are
        skipped.
      </p>
      {status.isLoading ? (
        <Skeleton variant="line" rows={1} />
      ) : status.error ? (
        <ErrorState error={status.error} onRetry={() => void status.refetch()} />
      ) : status.data ? (
        <p className="text-sm text-ink">
          <span className="font-semibold">{status.data.closedLoans}</span> closed loans ·{" "}
          <span className="font-semibold">{status.data.withLetter}</span> with a letter on file ·{" "}
          <span className="font-semibold">{status.data.withoutLetter}</span> without
        </p>
      ) : null}
      <button
        type="button"
        className="btn btn-navy mt-3 disabled:opacity-50"
        onClick={run}
        disabled={running || !status.data || status.data.withoutLetter === 0}
      >
        {running && <Loader2 size={14} className="animate-spin" />} {running ? "Filing letters…" : "File missing letters"}
      </button>
      {totals && (
        <div className="mt-3 rounded bg-grey-100 p-3 text-xs text-ink">
          <p>
            Checked {totals.examined} closed loans · filed <span className="font-semibold">{totals.filed}</span> ·
            skipped (payment not reconciled) {totals.held} · failed {totals.failed}
          </p>
          {Object.keys(totals.heldByReason).length > 0 && (
            <ul className="mt-1 list-disc pl-5 text-muted">
              {Object.entries(totals.heldByReason).map(([r, n]) => (
                <li key={r}>
                  {humanReason(r)}: {n}
                </li>
              ))}
            </ul>
          )}
        </div>
      )}
      {error && <p className="mt-2 text-sm text-error-700">{error}</p>}
    </section>
  );
}
