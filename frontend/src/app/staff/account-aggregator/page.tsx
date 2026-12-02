"use client";

import * as React from "react";
import Link from "next/link";
import { useQuery } from "@tanstack/react-query";
import { FileText } from "lucide-react";
import { Badge, EmptyState, ErrorState, Skeleton } from "@/components/ui";
import { PageHeader } from "@/components/staff/staff-ui";
import { NoAccessNotice } from "@/components/staff/live-pipeline";
import { ApplicationApiError, staffApi, type AaConnection } from "@/lib/api/applications";
import { formatDateTime } from "@/lib/utils";
import { Dialog, DialogHeader, DialogTitle } from "@/components/ui/dialog";
import { ReportView } from "@/components/staff/customer-360/account-aggregator-tab";

const STATUSES = ["ALL", "PASS", "PENDING", "FAIL", "REVIEW"] as const;
const LABEL: Record<string, string> = {
  ALL: "All", PASS: "Connected", PENDING: "In progress", FAIL: "Failed", REVIEW: "Statement fallback",
};
const TONE: Record<string, "success" | "warning" | "error" | "neutral"> = {
  PASS: "success", PENDING: "warning", FAIL: "error", REVIEW: "neutral",
};
const PAGE = 50;

/** Every Account Aggregator consent attempt (one row per application), newest first. */
export default function AccountAggregatorRegisterPage() {
  const q = useQuery({ queryKey: ["aa-connections"], queryFn: () => staffApi.aaConnections(), retry: false });
  const [status, setStatus] = React.useState<(typeof STATUSES)[number]>("ALL");
  const [search, setSearch] = React.useState("");
  const [page, setPage] = React.useState(0);
  const [open, setOpen] = React.useState<AaConnection | null>(null);
  const all = React.useMemo(() => q.data ?? [], [q.data]);
  const counts = React.useMemo(() => {
    const c: Record<string, number> = { ALL: all.length };
    all.forEach((r) => (c[r.status] = (c[r.status] ?? 0) + 1));
    return c;
  }, [all]);
  const rows = React.useMemo(() => {
    const needle = search.trim().toLowerCase();
    return all.filter((r) => {
      if (status !== "ALL" && r.status !== status) return false;
      if (!needle) return true;
      return [r.customerName, r.mobile, String(r.customerId ?? ""), String(r.applicationId), r.summary?.bankName, r.summary?.maskedAccount]
        .some((s) => s?.toLowerCase().includes(needle));
    });
  }, [all, status, search]);

  if (q.error instanceof ApplicationApiError && q.error.code === "FORBIDDEN_ROLE") {
    return <NoAccessNotice message="The Account Aggregator register is for the Credit Head, Collection Head and Admin." />;
  }
  const pages = Math.max(1, Math.ceil(rows.length / PAGE));
  const p = Math.min(page, pages - 1);
  return (
    <div>
      <PageHeader
        title="Account Aggregator"
        subtitle="Every bank connection made through the Digitap Account Aggregator — newest first. Open a customer for the full report."
      />
      <div className="mb-3 flex flex-wrap items-center gap-2 text-sm">
        {STATUSES.map((s) => (
          <button key={s} type="button" className={`cal-preset ${status === s ? "on" : ""}`} onClick={() => { setStatus(s); setPage(0); }}>
            {LABEL[s]} · {counts[s] ?? 0}
          </button>
        ))}
        <input
          className="ml-auto w-72 rounded border border-line px-2 py-1 text-sm"
          placeholder="Search name, mobile, customer / app id, bank…"
          value={search}
          onChange={(e) => { setSearch(e.target.value); setPage(0); }}
          aria-label="Search Account Aggregator connections"
        />
      </div>
      <div className="card staff-table-scroll">
        <table className="staff-data-table">
          <thead>
            <tr>
              <th>Customer</th><th>App</th><th>Status</th><th>Bank</th><th>Account</th><th>Holder</th>
              <th>Templates</th><th>Phase</th><th className="text-right">Attempts</th><th className="text-right">Pulls</th>
              <th>Last code</th><th>Updated</th><th>Report</th>
            </tr>
          </thead>
          <tbody>
            {q.isLoading ? (
              <tr><td colSpan={13}><Skeleton variant="line" rows={5} /></td></tr>
            ) : q.error ? (
              <ErrorState error={q.error} onRetry={() => void q.refetch()} inTable={13} />
            ) : rows.length === 0 ? (
              <EmptyState title="No Account Aggregator connections match." inTable={13} />
            ) : (
              rows.slice(p * PAGE, (p + 1) * PAGE).map((r: AaConnection) => (
                <tr key={r.applicationId}>
                  <td>
                    {r.customerId != null ? (
                      <Link href={`/staff/customers/${r.customerId}`} className="font-semibold text-navy hover:underline">
                        {r.customerName ?? `Customer #${r.customerId}`}
                      </Link>
                    ) : (r.customerName ?? "—")}
                    <div className="text-xs text-muted">
                      {r.customerId != null ? `#${r.customerId}` : ""}{r.mobile ? ` · ${r.mobile}` : ""}
                    </div>
                  </td>
                  <td className="font-mono">#{r.applicationId}<div className="text-xs text-muted">{r.applicationStatus ?? ""}</div></td>
                  <td><Badge variant={TONE[r.status] ?? "neutral"} size="sm">{LABEL[r.status] ?? r.status}</Badge></td>
                  <td>{r.summary?.bankName ?? "—"}</td>
                  <td className="font-mono">{r.summary?.maskedAccount ?? "—"}</td>
                  <td>{r.summary?.holderName ?? "—"}</td>
                  <td className="whitespace-nowrap">{(r.templates ?? []).join(", ") || "—"}</td>
                  <td>{r.phase ?? "—"}</td>
                  <td className="text-right">{r.attempts}</td>
                  <td className="text-right">{r.pulls}</td>
                  <td className="font-mono text-xs" title={r.message ?? undefined}>{r.lastCode ?? "—"}</td>
                  <td className="whitespace-nowrap">{r.updatedAt ? formatDateTime(r.updatedAt) : "—"}</td>
                  <td>
                    {r.status === "PASS" && r.summary?.txnId ? (
                      <button type="button" className="btn btn-sm btn-outline whitespace-nowrap" onClick={() => setOpen(r)}>
                        <FileText size={14} /> Open report
                      </button>
                    ) : (
                      <span className="text-xs text-muted">—</span>
                    )}
                  </td>
                </tr>
              ))
            )}
          </tbody>
        </table>
      </div>
      {rows.length > PAGE ? (
        <div className="mt-3 flex items-center justify-between text-sm text-muted">
          <span>{`${p * PAGE + 1}–${Math.min((p + 1) * PAGE, rows.length)} of ${rows.length}`}</span>
          <span className="flex gap-2">
            <button type="button" className="btn btn-sm" disabled={p === 0} onClick={() => setPage(p - 1)}>Previous</button>
            <button type="button" className="btn btn-sm" disabled={p >= pages - 1} onClick={() => setPage(p + 1)}>Next</button>
          </span>
        </div>
      ) : null}
      {open?.summary?.txnId ? (
        <Dialog open onClose={() => setOpen(null)} size="xl" aria-labelledby="aa-report-title">
          <DialogHeader>
            <DialogTitle id="aa-report-title">
              {`Account Aggregator report · ${open.customerName ?? `Customer #${open.customerId ?? "—"}`} · App #${open.applicationId}`}
            </DialogTitle>
          </DialogHeader>
          <div className="max-h-[75vh] space-y-4 overflow-y-auto pr-1">
            <ReportView applicationId={open.applicationId} txnId={open.summary.txnId} />
          </div>
        </Dialog>
      ) : null}
    </div>
  );
}
