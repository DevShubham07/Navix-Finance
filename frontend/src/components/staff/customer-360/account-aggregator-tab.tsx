"use client";

import * as React from "react";
import { useMutation, useQueries, useQuery, useQueryClient } from "@tanstack/react-query";
import { Landmark, Loader2, Send, ShieldAlert, Wallet } from "lucide-react";
import { Badge, ConfirmDialog, EmptyState, ErrorState, Skeleton, toast } from "@/components/ui";
import { Field, FieldGrid } from "@/components/ui/field-grid";
import { Section } from "@/components/staff/detail-parts";
import { PermissionGate, errMessage } from "@/components/staff/live-pipeline";
import { ResumeLinkDialog } from "@/components/staff/resume-link-dialog";
import type { TabCtx } from "@/components/staff/customer-360/types";
import {
  ApplicationApiError,
  staffApi,
  type AaView,
} from "@/lib/api/applications";
import { formatDateTime } from "@/lib/utils";
import { ReportView } from "@/components/staff/customer-360/aa-report-view";

/**
 * Customer 360 · Account Aggregator — the Digitap AA consent (CT001 one-time + CT003/CT035 periodic),
 * the on-demand CT003 pulls, and the stored type3 report of each (rendered by aa-report-view).
 */

const STATUS_TONE: Record<AaView["status"], "success" | "error" | "warning" | "neutral"> = {
  PASS: "success", FAIL: "error", REVIEW: "warning", PENDING: "warning", NONE: "neutral",
};

export function AccountAggregatorTab({ detail, applicationId }: TabCtx) {
  // The consent lives on one application; a reborrow does not carry it, so look across every file.
  const appIds = detail.applications.map((a) => a.id);
  const views = useQueries({
    queries: appIds.map((id) => ({
      queryKey: ["aa-view", id],
      queryFn: () => staffApi.aaView(id),
      retry: false,
    })),
  });
  const forbidden = views.some((v) => v.error instanceof ApplicationApiError && v.error.code === "FORBIDDEN_ROLE");
  const withAa = appIds.filter((_, i) => views[i].data && views[i].data!.status !== "NONE");
  const [picked, setPicked] = React.useState<number | null>(null);
  const appId = picked ?? (applicationId != null && withAa.includes(applicationId) ? applicationId : (withAa[0] ?? null));

  if (appIds.length === 0) return <EmptyState title="No application to show yet." />;
  if (forbidden) {
    return <EmptyState icon={<ShieldAlert size={22} />} title="Account Aggregator data is limited to credit, collections and admin roles." />;
  }
  if (views.some((v) => v.isLoading)) return <Skeleton variant="line" rows={4} />;
  if (appId == null) {
    // Nothing connected anywhere: offer the link on the file in view (else the newest one).
    const target = applicationId ?? appIds[0];
    return (
      <EmptyState
        icon={<Landmark size={22} />}
        title="No Account Aggregator consent"
        hint="This customer has not connected a bank through the Account Aggregator on any application. Send them a link to connect their salary account."
        action={<SendAaLinkButton applicationId={target} />}
      />
    );
  }
  return (
    <div className="space-y-4">
      {withAa.length > 1 ? (
        <div className="flex flex-wrap items-center gap-2 text-sm">
          <span className="text-muted">Application:</span>
          {withAa.map((id) => (
            <button key={id} type="button" className={`cal-preset ${id === appId ? "on" : ""}`} onClick={() => setPicked(id)}>
              #{id}
            </button>
          ))}
        </div>
      ) : null}
      {applicationId != null && appId !== applicationId && withAa.length > 0 && views[appIds.indexOf(applicationId)]?.data?.status !== "PASS" ? (
        // A reborrow does not carry the consent: the file in view has none even though an older one does.
        <div className="flex flex-wrap items-center gap-2 rounded border border-warning-800 bg-warning-50 p-2 text-sm">
          <span>Application #{applicationId} (in view) has no bank connection; showing #{appId}.</span>
          <span className="ml-auto"><SendAaLinkButton applicationId={applicationId} /></span>
        </div>
      ) : null}
      <ConsentAndReports applicationId={appId} />
    </div>
  );
}

function ConsentAndReports({ applicationId }: { applicationId: number }) {
  const qc = useQueryClient();
  const [confirm, setConfirm] = React.useState<"CT003" | "CT035" | null>(null);
  const q = useQuery({
    queryKey: ["aa", applicationId],
    queryFn: () => staffApi.aaStatus(applicationId),
    retry: false,
    refetchInterval: (x) => (x.state.data?.pulls.some((p) => p.status === "PENDING") ? 15_000 : false),
  });
  const pull = useMutation({
    mutationFn: (template: "CT003" | "CT035") => staffApi.aaPull(applicationId, template),
    onSettled: () => {
      setConfirm(null);
      void qc.invalidateQueries({ queryKey: ["aa", applicationId] });
    },
    onSuccess: () => toast.success("Pull requested. This page refreshes itself."),
    onError: (e) => toast.error(errMessage(e)),
  });
  const v = q.data;
  const reports = React.useMemo(() => {
    const out: Array<{ txnId: string; label: string }> = [];
    if (v?.summary?.txnId) out.push({ txnId: v.summary.txnId, label: `CT001 · ${v.summary.fetchType ?? "ONETIME"}` });
    v?.pulls
      .filter((p) => p.status === "REPORT_READY")
      .forEach((p) => out.push({
        txnId: p.txnId,
        label: `${p.template === "CT035" ? "Balance check (CT035)" : "CT003 pull"} · ${p.at ? formatDateTime(p.at) : p.txnId}`,
      }));
    return out;
  }, [v]);
  const [txnId, setTxnId] = React.useState<string | null>(null);
  const shown = txnId && reports.some((r) => r.txnId === txnId) ? txnId : (reports[0]?.txnId ?? null);

  if (q.isLoading) return <Skeleton variant="line" rows={4} />;
  if (q.error) return <ErrorState error={q.error} onRetry={() => void q.refetch()} />;
  if (!v) return null;
  const sm = v.summary;
  const templates = v.templates ?? [];
  const hasCt003 = templates.includes("CT003");
  const hasCt035 = templates.includes("CT035");
  const busyPull = v.pulls.some((p) => p.status === "PENDING");
  const istDay = (iso: string) => new Date(iso).toLocaleDateString("en-CA", { timeZone: "Asia/Kolkata" });
  const today = istDay(new Date().toISOString());
  const ct035Today = v.pulls.some((p) => p.template === "CT035" && p.status !== "FAIL" && p.at != null && istDay(p.at) === today);
  return (
    <>
      <Section
        title="Consent"
        icon={Landmark}
        pill={<Badge variant={STATUS_TONE[v.status]} size="sm">{v.status}</Badge>}
        action={
          v.status !== "PASS" ? (
            <SendAaLinkButton applicationId={applicationId} />
          ) : (
          <PermissionGate permission={["kyc:approve", "loan:approve", "collections:manage", "collections:interact"]}>
            <span className="flex flex-wrap gap-2">
              <button
                type="button"
                className="btn btn-sm btn-primary"
                disabled={pull.isPending || busyPull || !hasCt035 || ct035Today}
                title={!hasCt035 ? "This customer's consent does not include CT035 (the balance check). Only consents given while the CT035 template is on (BRE rules) carry it." : ct035Today ? "CT035 can be pulled once a day; already pulled today." : "Fetch today's balance through the Account Aggregator (CT035)"}
                onClick={() => setConfirm("CT035")}
              >
                {pull.isPending && pull.variables === "CT035" ? <Loader2 size={14} className="animate-spin" /> : <Wallet size={14} />}
                Check balance (CT035)
              </button>
              <button
                type="button"
                className="btn btn-sm btn-outline"
                disabled={pull.isPending || busyPull || !hasCt003}
                title={!hasCt003 ? "This customer's consent does not include CT003." : undefined}
                onClick={() => setConfirm("CT003")}
              >
                {pull.isPending && pull.variables === "CT003" ? <Loader2 size={14} className="animate-spin" /> : null}
                Pull CT003 statement
              </button>
            </span>
          </PermissionGate>
          )
        }
      >
        <ConfirmDialog
          open={confirm != null}
          title={confirm === "CT035" ? "Check the customer's balance now?" : "Pull the latest statement?"}
          body={confirm === "CT035"
            ? "Fetches the account's current balance and latest transactions through the Account Aggregator (CT035). Billable; once a day per consent."
            : "Each pull is billable (max 5 per month per consent)."}
          confirmLabel={confirm === "CT035" ? "Check balance" : "Pull CT003"}
          busy={pull.isPending}
          onClose={() => setConfirm(null)}
          onConfirm={() => confirm && pull.mutate(confirm)}
        />
        <FieldGrid cols={4}>
          <Field label="Application" mono>#{applicationId}</Field>
          <Field label="Attempts">{`${v.attempts} of ${v.maxAttempts}`}</Field>
          <Field label="Main txn" mono>{sm?.txnId}</Field>
          <Field label="Fetch type">{sm?.fetchType}</Field>
          <Field label="Bank">{sm?.bankName}</Field>
          <Field label="Account" mono>{sm?.maskedAccount}</Field>
          <Field label="Holder">{sm?.holderName}</Field>
          <Field label="Statement">{sm?.statementStart && sm?.statementEnd ? `${sm.statementStart} – ${sm.statementEnd}` : null}</Field>
        </FieldGrid>
        {!sm ? (
          <p className="mt-2 text-sm text-muted">
            {v.status === "REVIEW"
              ? "The borrower uploaded a bank statement instead (see the Banking tab)."
              : v.status === "FAIL"
                ? "The last consent attempt failed at the bank."
                : "Consent in progress — the report appears here once Digitap generates it."}
          </p>
        ) : null}
        {v.pulls.length > 0 ? (
          <div className="staff-table-scroll mt-3">
            <table className="staff-data-table">
              <thead><tr><th>Pull</th><th>Periodic txn</th><th>Status</th><th>When</th><th>By</th></tr></thead>
              <tbody>
                {v.pulls.map((p) => (
                  <tr key={p.txnId}>
                    <td>{p.template === "CT035" ? <Badge variant="info" size="sm">Balance · CT035</Badge> : <Badge variant="neutral" size="sm">Statement · CT003</Badge>}</td>
                    <td className="font-mono">{p.txnId}</td>
                    <td>{p.status}{p.code ? ` (${p.code})` : ""}</td>
                    <td>{p.at ? formatDateTime(p.at) : "—"}</td>
                    <td>{p.byName ?? "—"}{p.byRole ? ` · ${p.byRole}` : ""}</td>
                  </tr>
                ))}
              </tbody>
            </table>
          </div>
        ) : null}
      </Section>

      {reports.length > 1 ? (
        <div className="flex flex-wrap items-center gap-2 text-sm">
          <span className="text-muted">Report:</span>
          {reports.map((r) => (
            <button key={r.txnId} type="button" className={`cal-preset ${r.txnId === shown ? "on" : ""}`} onClick={() => setTxnId(r.txnId)}>
              {r.label}
            </button>
          ))}
        </div>
      ) : null}
      {shown ? <ReportView applicationId={applicationId} txnId={shown} /> : null}
    </>
  );
}

/** Opens the shared "send the customer a link" dialog for the AA step (BANK_AA → /bank-connect). */
function SendAaLinkButton({ applicationId }: { applicationId: number }) {
  const [open, setOpen] = React.useState(false);
  return (
    <PermissionGate permission={["kyc:approve", "loan:approve", "collections:manage", "collections:interact"]}>
      <button type="button" className="btn btn-sm btn-primary" onClick={() => setOpen(true)}>
        <Send size={14} /> Send link to customer
      </button>
      {open ? <ResumeLinkDialog applicationId={applicationId} checkType="BANK_AA" onClose={() => setOpen(false)} /> : null}
    </PermissionGate>
  );
}
