"use client";

import * as React from "react";
import { useMutation, useQuery, useQueryClient } from "@tanstack/react-query";
import { Loader2 } from "lucide-react";
import { Badge, EmptyState, ErrorState, Select, Skeleton } from "@/components/ui";
import {
  COMPLAINT_CATEGORIES,
  borrowerApi,
  borrowerComplaintsApi,
  type ComplaintCategory,
  type ComplaintStatus,
} from "@/lib/api/applications";
import { formatDate } from "@/lib/utils";

const MAX = 2000;
const statusVariant = (s: ComplaintStatus) =>
  s === "OPEN" ? "warning" : s === "IN_PROGRESS" ? "info" : s === "RESOLVED" ? "success" : "neutral";
const categoryLabel = (v: string) => COMPLAINT_CATEGORIES.find((c) => c.value === v)?.label ?? v;

/** Support page: raise a complaint and follow "My complaints". The customer is the signed-in borrower. */
export function ComplaintsSection() {
  const qc = useQueryClient();
  const [category, setCategory] = React.useState<ComplaintCategory>("PAYMENT");
  const [loanId, setLoanId] = React.useState("");
  const [text, setText] = React.useState("");
  const [error, setError] = React.useState<string | null>(null);
  const [received, setReceived] = React.useState<string | null>(null);

  const mine = useQuery({ queryKey: ["my-complaints"], queryFn: borrowerComplaintsApi.mine });
  const apps = useQuery({ queryKey: ["my-apps"], queryFn: borrowerApi.myApplications });
  const loans = (apps.data ?? []).filter((a) => a.loanId != null);

  const raise = useMutation({
    mutationFn: () =>
      borrowerComplaintsApi.raise({
        category,
        loanId: loanId ? Number(loanId) : undefined,
        description: text.trim(),
      }),
    onSuccess: (c) => {
      setText("");
      setError(null);
      setReceived(`Complaint ${c.ticketNo} received. We will respond within 30 days.`);
      qc.invalidateQueries({ queryKey: ["my-complaints"] });
    },
    onError: (e) => setError(e instanceof Error ? e.message : "Could not submit your complaint."),
  });
  const len = text.trim().length;

  return (
    <section id="complaint" className="mt-10 scroll-mt-24">
      <h2 className="mb-3 font-serif text-xl font-semibold text-navy">Raise a complaint</h2>
      <div className="rounded border border-line bg-white p-5 shadow-sm">
        <Select
          label="What is it about?"
          value={category}
          onChange={(e) => setCategory(e.target.value as ComplaintCategory)}
          options={COMPLAINT_CATEGORIES.map((c) => ({ value: c.value, label: c.label }))}
        />
        {loans.length > 0 && (
          <Select
            label="Which loan? (optional)"
            value={loanId}
            onChange={(e) => setLoanId(e.target.value)}
            options={[
              { value: "", label: "Not about a specific loan" },
              ...loans.map((a) => ({ value: String(a.loanId), label: `Loan #${a.loanId}` })),
            ]}
          />
        )}
        <label className="mb-1 block text-sm font-medium text-ink" htmlFor="complaint-text">Tell us what happened</label>
        <textarea
          id="complaint-text"
          rows={4}
          maxLength={MAX}
          value={text}
          onChange={(e) => setText(e.target.value)}
          className="w-full rounded border border-line px-3 py-2 text-sm"
          placeholder="At least 10 characters"
        />
        <div className="mb-3 text-right text-xs text-muted">{len}/{MAX}</div>
        {error && <p className="mb-2 text-sm text-error-700">{error}</p>}
        {received && !error && (
          <p role="status" className="mb-2 text-sm text-success-700">
            {received}
          </p>
        )}
        <button
          type="button"
          className="btn btn-gold btn-sm disabled:opacity-50"
          disabled={len < 10 || raise.isPending}
          onClick={() => raise.mutate()}
        >
          {raise.isPending ? <Loader2 size={13} className="animate-spin" /> : null} Submit complaint
        </button>
      </div>

      <h3 className="mb-2 mt-6 text-base font-semibold text-navy">My complaints</h3>
      {mine.isLoading ? (
        <Skeleton className="h-20 w-full" />
      ) : mine.error ? (
        <ErrorState error={mine.error} title="Could not load your complaints." onRetry={() => void mine.refetch()} />
      ) : (mine.data ?? []).length === 0 ? (
        <EmptyState title="You have not raised any complaints." />
      ) : (
        <ul className="divide-y divide-line overflow-hidden rounded border border-line bg-white shadow-sm">
          {(mine.data ?? []).map((c) => (
            <li key={c.ticketNo} className="px-5 py-4 text-sm">
              <div className="flex flex-wrap items-center gap-2">
                <span className="font-mono font-semibold text-ink">{c.ticketNo}</span>
                <Badge variant={statusVariant(c.status)}>{c.status.replace("_", " ")}</Badge>
                <span className="text-muted">{categoryLabel(c.category)} · {formatDate(c.createdAt)}</span>
              </div>
              {c.resolution && <p className="mt-2 text-muted"><strong className="text-ink">Resolution:</strong> {c.resolution}</p>}
            </li>
          ))}
        </ul>
      )}
    </section>
  );
}
