"use client";

import * as React from "react";
import Link from "next/link";
import { useMutation, useQuery, useQueryClient } from "@tanstack/react-query";
import { Loader2 } from "lucide-react";
import { PageHeader } from "@/components/staff/staff-ui";
import { errMessage } from "@/components/staff/live-pipeline";
import { Badge, Drawer, EmptyState, ErrorState, Select, Skeleton, toast } from "@/components/ui";
import { useStaffSession } from "@/lib/auth/staff-session";
import { can as rbacCan } from "@/lib/auth/rbac";
import {
  COMPLAINT_CATEGORIES,
  COMPLAINT_STATUSES,
  collectionsApi,
  complaintsApi,
  type ComplaintStatus,
  type StaffComplaint,
} from "@/lib/api/applications";
import { formatDate, formatDateTime } from "@/lib/utils";

const PAGE_SIZE = 25;
const categoryLabel = (v: string) => COMPLAINT_CATEGORIES.find((c) => c.value === v)?.label ?? v;
const statusVariant = (s: ComplaintStatus) =>
  s === "OPEN" ? "error" : s === "IN_PROGRESS" ? "warning" : s === "RESOLVED" ? "success" : "neutral";

export default function ComplaintsPage() {
  const qc = useQueryClient();
  const sess = useStaffSession().session;
  const real = sess?.realRole;
  // Heads/ADMIN manage (assign / resolve); executives and the agency only read what they can reach.
  const canManage = real === "ADMIN" || real === "COLLECTION_HEAD";
  const allowed = sess?.role != null && rbacCan(sess.realRole, sess.role, "collections:interact")
    || sess?.role != null && rbacCan(sess.realRole, sess.role, "collections:overview");

  const [status, setStatus] = React.useState("");
  const [category, setCategory] = React.useState("");
  const [page, setPage] = React.useState(0);
  const [selected, setSelected] = React.useState<StaffComplaint | null>(null);

  const q = useQuery({
    queryKey: ["staff-complaints", status, category, page],
    queryFn: () => complaintsApi.list({ status: status || undefined, category: category || undefined, page, size: PAGE_SIZE }),
    enabled: !!allowed,
  });
  const rows = q.data?.rows ?? [];
  const total = q.data?.total ?? 0;
  const pages = Math.max(1, Math.ceil(total / PAGE_SIZE));

  const refresh = (c: StaffComplaint) => {
    setSelected(c);
    qc.invalidateQueries({ queryKey: ["staff-complaints"] });
    qc.invalidateQueries({ queryKey: ["case-complaints"] });
    qc.invalidateQueries({ queryKey: ["collection-stage-history"] });
  };

  return (
    <div>
      <PageHeader title="Complaints" subtitle="Borrower and staff-logged complaints. Each has a 30-day resolution target." />
      <div className="mb-4 flex flex-wrap gap-3">
        <Select
          label="Status"
          value={status}
          onChange={(e) => { setStatus(e.target.value); setPage(0); }}
          options={[{ value: "", label: "All" }, ...COMPLAINT_STATUSES.map((s) => ({ value: s, label: s.replace("_", " ") }))]}
        />
        <Select
          label="Category"
          value={category}
          onChange={(e) => { setCategory(e.target.value); setPage(0); }}
          options={[{ value: "", label: "All" }, ...COMPLAINT_CATEGORIES.map((c) => ({ value: c.value, label: c.label }))]}
        />
      </div>

      {q.isLoading ? (
        <Skeleton className="h-40 w-full" />
      ) : q.error ? (
        <ErrorState error={q.error} onRetry={() => void q.refetch()} />
      ) : rows.length === 0 ? (
        <EmptyState title="No complaints match." />
      ) : (
        <div className="overflow-x-auto rounded border border-line bg-white shadow-sm">
          <table className="staff-data-table w-full">
            <thead>
              <tr>
                <th>Ticket</th>
                <th>Category</th>
                <th>Customer</th>
                <th>Status</th>
                <th>Assigned</th>
                <th>Raised</th>
                <th>Due by</th>
              </tr>
            </thead>
            <tbody>
              {rows.map((r) => (
                <tr key={r.id} className="cursor-pointer hover:bg-grey-100" onClick={() => setSelected(r)}>
                  <td className="font-mono">{r.ticketNo}</td>
                  <td>{categoryLabel(r.category)}</td>
                  <td>
                    <Link href={`/staff/customers/${r.customerId}`} onClick={(e) => e.stopPropagation()} className="underline">
                      #{r.customerId}
                    </Link>
                  </td>
                  <td><Badge variant={statusVariant(r.status)}>{r.status.replace("_", " ")}</Badge></td>
                  <td>{r.assignedToName ?? "—"}</td>
                  <td>{formatDate(r.createdAt)}</td>
                  <td>{formatDate(r.slaDueAt)}</td>
                </tr>
              ))}
            </tbody>
          </table>
        </div>
      )}
      {pages > 1 && (
        <div className="mt-3 flex items-center justify-end gap-2 text-sm">
          <button className="btn btn-sm btn-outline" disabled={page === 0} onClick={() => setPage((p) => p - 1)}>Previous</button>
          <span>Page {page + 1} of {pages}</span>
          <button className="btn btn-sm btn-outline" disabled={page + 1 >= pages} onClick={() => setPage((p) => p + 1)}>Next</button>
        </div>
      )}

      <Drawer open={selected != null} onClose={() => setSelected(null)} aria-label="Complaint detail">
        {selected && <ComplaintDetail key={selected.id} c={selected} canManage={canManage} onChanged={refresh} />}
      </Drawer>
    </div>
  );
}

function ComplaintDetail({
  c,
  canManage,
  onChanged,
}: {
  c: StaffComplaint;
  canManage: boolean;
  onChanged: (c: StaffComplaint) => void;
}) {
  const [assignee, setAssignee] = React.useState("");
  const [resolution, setResolution] = React.useState("");
  const officersQ = useQuery({
    queryKey: ["complaint-officers"],
    queryFn: () => collectionsApi.listOfficers("ALL"),
    enabled: canManage,
  });
  const assign = useMutation({
    mutationFn: () => complaintsApi.assign(c.id, Number(assignee)),
    onSuccess: (r) => { toast.success("Assigned."); onChanged(r); },
    onError: (e) => toast.error(errMessage(e)),
  });
  const move = useMutation({
    mutationFn: (s: ComplaintStatus) => complaintsApi.setStatus(c.id, s, s === "RESOLVED" ? resolution.trim() : undefined),
    onSuccess: (r) => { toast.success(`Marked ${r.status.replace("_", " ").toLowerCase()}.`); onChanged(r); },
    onError: (e) => toast.error(errMessage(e)),
  });
  const closed = c.status === "CLOSED";

  return (
    <div className="p-6">
      <div className="mb-1 font-mono text-sm text-muted">{c.ticketNo}</div>
      <h2 className="mb-2 text-lg">{categoryLabel(c.category)}</h2>
      <div className="mb-3 flex flex-wrap items-center gap-2 text-xs text-muted">
        <Badge variant={statusVariant(c.status)}>{c.status.replace("_", " ")}</Badge>
        <span>Raised {formatDateTime(c.createdAt)} ({c.source === "BORROWER" ? "by the borrower" : "by staff"})</span>
        <span>Due by {formatDate(c.slaDueAt)}</span>
      </div>
      <p className="mb-4 whitespace-pre-wrap rounded border border-line bg-grey-100 p-3 text-sm">{c.description}</p>
      <div className="mb-4 text-sm">
        <div>Customer: <Link href={`/staff/customers/${c.customerId}`} className="underline">#{c.customerId}</Link>{c.loanId != null && <> · Loan #{c.loanId}</>}</div>
        <div>Assigned to: {c.assignedToName ?? "nobody yet"}</div>
        {c.resolution && <div className="mt-2"><strong>Resolution:</strong> {c.resolution}</div>}
      </div>

      {canManage && !closed && (
        <>
          <div className="mb-4">
            <Select
              label="Assign to"
              value={assignee}
              onChange={(e) => setAssignee(e.target.value)}
              options={[{ value: "", label: "Choose…" }, ...(officersQ.data ?? []).map((o) => ({ value: o.id, label: o.name }))]}
            />
            <button className="btn btn-sm btn-outline disabled:opacity-50" disabled={!assignee || assign.isPending} onClick={() => assign.mutate()}>
              {assign.isPending ? <Loader2 size={13} className="animate-spin" /> : null} Assign
            </button>
          </div>
          {c.status !== "RESOLVED" && (
            <div className="mb-3">
              <label className="mb-1 block text-xs font-medium text-muted">Resolution (5 to 2000 characters)</label>
              <textarea
                rows={3}
                maxLength={2000}
                value={resolution}
                onChange={(e) => setResolution(e.target.value)}
                className="mb-2 w-full rounded border border-line px-3 py-2 text-sm"
              />
              <div className="flex gap-2">
                {c.status === "OPEN" && (
                  <button className="btn btn-sm btn-outline disabled:opacity-50" disabled={move.isPending} onClick={() => move.mutate("IN_PROGRESS")}>
                    Start work
                  </button>
                )}
                <button className="btn btn-sm btn-gold disabled:opacity-50" disabled={move.isPending || resolution.trim().length < 5} onClick={() => move.mutate("RESOLVED")}>
                  Resolve
                </button>
              </div>
            </div>
          )}
          {c.status === "RESOLVED" && (
            <div className="flex gap-2">
              <button className="btn btn-sm btn-gold disabled:opacity-50" disabled={move.isPending} onClick={() => move.mutate("CLOSED")}>Close</button>
              <button className="btn btn-sm btn-outline disabled:opacity-50" disabled={move.isPending} onClick={() => move.mutate("IN_PROGRESS")}>Reopen</button>
            </div>
          )}
        </>
      )}
      {!canManage && <p className="text-xs text-muted">The Collection Head or Admin assigns and resolves complaints.</p>}
    </div>
  );
}
