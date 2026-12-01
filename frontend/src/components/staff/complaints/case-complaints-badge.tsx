"use client";

import * as React from "react";
import Link from "next/link";
import { useMutation, useQuery, useQueryClient } from "@tanstack/react-query";
import { Loader2, MessageSquareWarning } from "lucide-react";
import { Badge, Select, toast } from "@/components/ui";
import { errMessage } from "@/components/staff/live-pipeline";
import { COMPLAINT_CATEGORIES, complaintsApi, type ComplaintCategory } from "@/lib/api/applications";

/**
 * Customer 360 -> Collections: "Open complaint" badge for the loan's case, plus a small form to log one
 * on the customer's behalf (a call where they complained). The server scopes both to cases the caller
 * can reach, so a failed read simply shows nothing.
 */
export function CaseComplaintsBadge({ customerId, loanId }: { customerId: number; loanId: number | null }) {
  const qc = useQueryClient();
  const [formOpen, setFormOpen] = React.useState(false);
  const [category, setCategory] = React.useState<ComplaintCategory>("HARASSMENT_CONDUCT");
  const [text, setText] = React.useState("");
  const q = useQuery({
    queryKey: ["case-complaints", customerId],
    queryFn: () => complaintsApi.list({ customerId, size: 50 }),
    retry: false,
  });
  const open = (q.data?.rows ?? []).filter(
    (r) => (loanId == null || r.loanId === loanId) && (r.status === "OPEN" || r.status === "IN_PROGRESS"),
  );
  const log = useMutation({
    mutationFn: () =>
      complaintsApi.create({ customerId, loanId: loanId ?? undefined, category, description: text.trim() }),
    onSuccess: (c) => {
      toast.success(`Complaint ${c.ticketNo} logged.`);
      setText("");
      setFormOpen(false);
      qc.invalidateQueries({ queryKey: ["case-complaints", customerId] });
      qc.invalidateQueries({ queryKey: ["collection-stage-history"] });
    },
    onError: (e) => toast.error(errMessage(e)),
  });
  const tooShort = text.trim().length < 10;

  return (
    <div className="rounded border border-line bg-white p-4 shadow-sm">
      <div className="flex flex-wrap items-center gap-2 text-sm font-semibold text-navy">
        <MessageSquareWarning size={16} /> Complaints
        {open.length > 0 && (
          <Link href="/staff/collections/complaints" className="no-underline">
            <Badge variant="error">Open complaint{open.length > 1 ? `s (${open.length})` : ""}</Badge>
          </Link>
        )}
        <button type="button" className="btn btn-xs btn-outline ml-auto" onClick={() => setFormOpen((v) => !v)}>
          {formOpen ? "Cancel" : "Log a complaint"}
        </button>
      </div>
      {open.length === 0 && !formOpen && <p className="mt-1 text-xs text-muted">No open complaints on this case.</p>}
      {formOpen && (
        <div className="mt-3">
          <Select
            label="Category"
            value={category}
            onChange={(e) => setCategory(e.target.value as ComplaintCategory)}
            options={COMPLAINT_CATEGORIES.map((c) => ({ value: c.value, label: c.label }))}
          />
          <textarea
            rows={3}
            maxLength={2000}
            value={text}
            onChange={(e) => setText(e.target.value)}
            placeholder="What the customer said (10 to 2000 characters)"
            className="mb-1 w-full rounded border border-line px-3 py-2 text-sm"
          />
          <div className="mb-2 text-right text-xs text-muted">{text.trim().length}/2000</div>
          <button
            type="button"
            className="btn btn-sm btn-gold btn-block disabled:opacity-50"
            disabled={tooShort || log.isPending}
            onClick={() => log.mutate()}
          >
            {log.isPending ? <Loader2 size={13} className="animate-spin" /> : null} Log complaint
          </button>
        </div>
      )}
    </div>
  );
}
