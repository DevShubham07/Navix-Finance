"use client";

import * as React from "react";
import { useMutation, useQueries, useQuery, useQueryClient } from "@tanstack/react-query";
import { AlertTriangle, BarChart3, FileText, Landmark, ListOrdered, Loader2, Send, ShieldAlert, UserCheck, Users } from "lucide-react";
import { Badge, ConfirmDialog, EmptyState, ErrorState, Skeleton, toast } from "@/components/ui";
import { Field, FieldGrid } from "@/components/ui/field-grid";
import { Section } from "@/components/staff/detail-parts";
import { PermissionGate, errMessage } from "@/components/staff/live-pipeline";
import { ResumeLinkDialog } from "@/components/staff/resume-link-dialog";
import type { TabCtx } from "@/components/staff/customer-360/types";
import {
  ApplicationApiError,
  staffApi,
  type AaAccount,
  type AaNum,
  type AaReport,
  type AaView,
} from "@/lib/api/applications";
import { formatDateTime } from "@/lib/utils";

/**
 * Customer 360 · Account Aggregator — the Digitap AA consent (CT001 one-time + CT003/CT035 periodic),
 * the on-demand CT003 pulls, and the stored type3 report of each, rendered: account + holders, the
 * all-bank summary, month-by-month analysis, risk signals and the transaction list.
 */

const num = (v: AaNum | unknown): number | null => {
  if (v == null || v === "") return null;
  const n = typeof v === "number" ? v : Number(v);
  return Number.isFinite(n) ? n : null;
};
const INR = new Intl.NumberFormat("en-IN", { style: "currency", currency: "INR", maximumFractionDigits: 2 });
/** Display only — these are the bank's figures in rupees, never fed into loan math. */
const inr = (v: AaNum | unknown) => {
  const n = num(v);
  return n == null ? "—" : INR.format(n);
};
const count = (v: AaNum | unknown) => {
  const n = num(v);
  return n == null ? "—" : Number.isInteger(n) ? String(n) : n.toFixed(2);
};
const txt = (v: unknown) => (v == null || v === "" || v === "NA" ? "—" : String(v));

const STATUS_TONE: Record<AaView["status"], "success" | "error" | "warning" | "neutral"> = {
  PASS: "success", FAIL: "error", REVIEW: "warning", PENDING: "warning", NONE: "neutral",
};

/** Rows of the month-by-month table: [label, report key, kind]. */
const MONTH_ROWS: Array<[string, string, "inr" | "count"]> = [
  ["Credits (₹)", "Total Amount of Credit Transactions", "inr"],
  ["Credits (no.)", "Total No. of Credit Transactions", "count"],
  ["Debits (₹)", "Total Amount of Debit Transactions", "inr"],
  ["Debits (no.)", "Total No. of Debit Transactions", "count"],
  ["Salary credits (₹)", "Total Amount of Salary Credits", "inr"],
  ["Salary credits (no.)", "Total No of Salary Credits", "count"],
  ["Average EOD balance", "Average EOD Balance", "inr"],
  ["Min EOD balance", "Min EOD Balance", "inr"],
  ["Max EOD balance", "Max EOD Balance", "inr"],
  ["Closing balance", "Closing Balance", "inr"],
  ["Surplus", "Surplus Amount", "inr"],
  ["Debit / credit ratio", "Debit/Credit Ratio", "count"],
  ["Cash deposits (₹)", "Total Amount of Cash Deposits", "inr"],
  ["Cash withdrawals (₹)", "Total Amount of Cash Withdrawals", "inr"],
  ["EMI / loan payments (₹)", "Total Amount of EMI / loan Payments", "inr"],
  ["EMI / loan payments (no.)", "No. of EMI / loan payments", "count"],
  ["Loan disbursals (₹)", "Total Amount of Loan Disbursal", "inr"],
  ["Inward bounces (no.)", "Total No.of I / W Bounced", "count"],
  ["Penalty charges (₹)", "Total Amount of Penalty Charges", "inr"],
  ["Gambling (₹)", "Total Amount of Gambling Transactions", "inr"],
  ["Transactions (no.)", "No. of transactions in BS", "count"],
];

/** The all-bank headline figures (request_level_summary_var). */
const KPIS: Array<[string, string, "inr" | "count"]> = [
  ["Average EOD balance", "Average EOD Balance", "inr"],
  ["Total credits", "Total Amount of Credit Transactions", "inr"],
  ["Credit txns", "Total No. of Credit Transactions", "count"],
  ["Total debits", "Total Amount of Debit Transactions", "inr"],
  ["Debit txns", "Total No. of Debit Transactions", "count"],
  ["Max EOD balance", "Max EOD Balance", "inr"],
  ["Min EOD balance", "Min EOD Balance", "inr"],
  ["Cash withdrawals", "Total Amount of Cash Withdrawals", "inr"],
  ["EMI / loan payments", "Total Amount of EMI / loan Payments", "inr"],
  ["Loan disbursals", "totalLoanDisbursal", "inr"],
  ["Inward bounces", "Total No. of I/W Bounced", "count"],
  ["Outward cheque bounces", "Total Number of Outward Cheque Bounces", "count"],
];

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
  const [confirm, setConfirm] = React.useState(false);
  const q = useQuery({
    queryKey: ["aa", applicationId],
    queryFn: () => staffApi.aaStatus(applicationId),
    retry: false,
    refetchInterval: (x) => (x.state.data?.pulls.some((p) => p.status === "PENDING") ? 15_000 : false),
  });
  const pull = useMutation({
    mutationFn: () => staffApi.aaPull(applicationId),
    onSettled: () => {
      setConfirm(false);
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
      .forEach((p) => out.push({ txnId: p.txnId, label: `CT003 pull · ${p.at ? formatDateTime(p.at) : p.txnId}` }));
    return out;
  }, [v]);
  const [txnId, setTxnId] = React.useState<string | null>(null);
  const shown = txnId && reports.some((r) => r.txnId === txnId) ? txnId : (reports[0]?.txnId ?? null);

  if (q.isLoading) return <Skeleton variant="line" rows={4} />;
  if (q.error) return <ErrorState error={q.error} onRetry={() => void q.refetch()} />;
  if (!v) return null;
  const sm = v.summary;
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
            <button
              type="button"
              className="btn btn-sm btn-primary"
              disabled={pull.isPending || v.pulls.some((p) => p.status === "PENDING")}
              onClick={() => setConfirm(true)}
            >
              {pull.isPending ? <Loader2 size={14} className="animate-spin" /> : null}
              Pull CT003 now
            </button>
          </PermissionGate>
          )
        }
      >
        <ConfirmDialog
          open={confirm}
          title="Pull the latest statement?"
          body="Each pull is billable (max 5 per month per consent)."
          confirmLabel="Pull CT003"
          busy={pull.isPending}
          onClose={() => setConfirm(false)}
          onConfirm={() => pull.mutate()}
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
              <thead><tr><th>Periodic txn</th><th>Status</th><th>When</th><th>By</th></tr></thead>
              <tbody>
                {v.pulls.map((p) => (
                  <tr key={p.txnId}>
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

export function ReportView({ applicationId, txnId }: { applicationId: number; txnId: string }) {
  const q = useQuery({
    queryKey: ["aa-report", applicationId, txnId],
    queryFn: () => staffApi.aaReport(applicationId, txnId),
    staleTime: Infinity, // a stored report never changes
    retry: false,
  });
  if (q.isLoading) return <Skeleton variant="line" rows={6} />;
  if (q.error) return <ErrorState error={q.error} onRetry={() => void q.refetch()} />;
  const r: AaReport = q.data ?? {};
  const summary = r.request_level_summary_var ?? {};
  const accounts = (r.banks ?? []).flatMap((b) => (b.accounts ?? []).map((a) => ({ bank: b.bank ?? "Bank", a })));
  return (
    <>
      <Section title="Report" icon={FileText}>
        <FieldGrid cols={4}>
          <Field label="Txn" mono>{r.txn_id}</Field>
          <Field label="Fetch type">{r.report_fetch_type}</Field>
          <Field label="Fetched at">{r.report_fetch_time ? r.report_fetch_time.slice(0, 19).replace("T", " ") : null}</Field>
          <Field label="Statement period">{r.statement_start_date && r.statement_end_date ? `${r.statement_start_date} – ${r.statement_end_date}` : null}</Field>
          <Field label="Consent window">{r.start_date && r.end_date ? `${r.start_date} – ${r.end_date}` : null}</Field>
          <Field label="Months">{r.duration_in_month != null ? String(r.duration_in_month) : null}</Field>
          <Field label="Accounts">{String(accounts.length)}</Field>
          <Field label="Report version">{r.dg_report_version}</Field>
        </FieldGrid>
      </Section>

      <Section title={accounts.length > 1 ? "Summary · all accounts" : "Summary"} icon={BarChart3}>
        <div className="grid grid-cols-2 gap-2 md:grid-cols-4 lg:grid-cols-6">
          {KPIS.map(([label, key, kind]) => (
            <div key={key} className="rounded border border-line bg-grey-50 p-2">
              <div className="text-xs text-muted">{label}</div>
              <div className="font-mono text-sm font-semibold text-navy">{kind === "inr" ? inr(summary[key]) : count(summary[key])}</div>
            </div>
          ))}
        </div>
      </Section>

      {accounts.map(({ bank, a }, i) => (
        <AccountView key={`${bank}-${a.account_number ?? i}`} bank={bank} a={a} r={r} />
      ))}
    </>
  );
}

function AccountView({ bank, a, r }: { bank: string; a: AaAccount; r: AaReport }) {
  const holders = a.customer_info?.holders ?? [];
  const months = Object.keys(a.analysis_data ?? {}).filter((k) => !k.startsWith("Overall"));
  const overall = a.analysis_data?.Overall ?? {};
  const employer = overall["Employer Name"];
  const salary = a.monthly_salary_analysis ?? [];
  const fraud = a.fraud_analysis ?? [];
  const flagged = fraud.filter((f) => f.result === "applicable");
  return (
    <Section title={`${bank} · ${a.account_number ?? ""}`} icon={Landmark}>
      <div className="space-y-4">
        <AccountChecks a={a} r={r} />
        <FieldGrid cols={4}>
          <Field label="Account type">{a.account_type}</Field>
          <Field label="Account status" tone={a.account_status === "ACTIVE" ? "success" : a.account_status ? "warning" : "ink"}>{a.account_status}</Field>
          <Field label="IFSC" mono>{a.ifsc_code}</Field>
          <Field label="MICR" mono>{a.micr_code}</Field>
          <Field label="Branch">{a.location}</Field>
          <Field label="Opened on">{a.opening_date}</Field>
          <Field label="Current balance">{inr(a.current_balance)}</Field>
          <Field label="Balance as of">{a.balance_date_time ? a.balance_date_time.slice(0, 16).replace("T", " ") : null}</Field>
          <Field label="OD limit">{inr(a.current_od_Limit)}</Field>
          <Field label="Drawing limit">{inr(a.drawing_limit)}</Field>
          <Field label="Transactions from">{a.transaction_start_date && a.transaction_end_date ? `${a.transaction_start_date} – ${a.transaction_end_date}` : null}</Field>
          <Field label="Credit count">{a.credit_count_threshold}</Field>
        </FieldGrid>

        <Block title={`Holders · ${a.customer_info?.holding_type ?? "—"}`} icon={Users}>
          {holders.length === 0 ? (
            <p className="text-sm text-muted">No holder details shared by the bank.</p>
          ) : (
            <div className="staff-table-scroll">
              <table className="staff-data-table">
                <thead><tr><th>Name</th><th>PAN</th><th>DOB</th><th>Mobile</th><th>Email</th><th>Address</th><th>CKYC</th><th>Nominee</th><th className="text-right">Name match (PAN)</th></tr></thead>
                <tbody>
                  {holders.map((h, i) => (
                    <tr key={i}>
                      <td className="font-semibold">{txt(h.name)}</td>
                      <td className="font-mono">{txt(h.pan)}</td>
                      <td>{txt(h.dob)}</td>
                      <td className="font-mono">{txt(h.contact_number)}</td>
                      <td>{txt(h.email === "na@na.na" ? null : h.email)}</td>
                      <td className="max-w-xs whitespace-normal">{txt(h.address)}</td>
                      <td>{txt(h.ckyc_compliance)}</td>
                      <td>{txt(h.nominee)}</td>
                      <td className="text-right"><MatchPill score={h.navix_name_match} threshold={r.navix_name_match_threshold} /></td>
                    </tr>
                  ))}
                </tbody>
              </table>
            </div>
          )}
        </Block>

        {months.length > 0 ? (
          <Block title="Month by month" icon={BarChart3} hint="* = partial month">
            <div className="staff-table-scroll">
              <table className="staff-data-table">
                <thead>
                  <tr>
                    <th>Metric</th>
                    {months.map((m) => <th key={m} className="whitespace-nowrap text-right">{m}</th>)}
                    <th className="text-right">Overall</th>
                  </tr>
                </thead>
                <tbody>
                  {MONTH_ROWS.map(([label, key, kind]) => {
                    const fmt = kind === "inr" ? inr : count;
                    return (
                      <tr key={key}>
                        <td className="whitespace-nowrap">{label}</td>
                        {months.map((m) => <td key={m} className="text-right font-mono">{fmt(a.analysis_data?.[m]?.[key])}</td>)}
                        <td className="text-right font-mono font-semibold">{fmt(overall[key])}</td>
                      </tr>
                    );
                  })}
                </tbody>
              </table>
            </div>
          </Block>
        ) : null}

        <Block title="Salary" icon={BarChart3}>
          {salary.length === 0 ? (
            <p className="text-sm text-muted">No salary credits detected on this account{employer ? "" : "; no employer identified"}.</p>
          ) : (
            <>
              {employer ? <p className="mb-2 text-sm">Employer on statement: <b>{String(employer)}</b></p> : null}
              <GenericTable rows={salary} />
            </>
          )}
        </Block>

        <Block
          title="Risk signals"
          icon={AlertTriangle}
          hint={`${flagged.length} flagged · ${fraud.length - flagged.length} checks not applicable`}
        >
          {flagged.length === 0 ? (
            <p className="text-sm text-muted">No risk signal raised.</p>
          ) : (
            <div className="space-y-2">
              {flagged.map((f) => (
                <details key={f.type} className="rounded border border-warning-200 bg-warning-50 p-2 text-sm">
                  <summary className="cursor-pointer">
                    <b>{f.type}</b>
                    {f.dg_bdtin_code ? <span className="ml-2 font-mono text-xs text-muted">{f.dg_bdtin_code}</span> : null}
                    <span className="ml-2 text-muted">{(f.transactions ?? []).length} txns</span>
                  </summary>
                  {(f.transactions ?? []).length > 0 ? (
                    <div className="staff-table-scroll mt-2">
                      <table className="staff-data-table">
                        <thead><tr><th>Date</th><th>Narration</th><th>Category</th><th className="text-right">Amount</th><th className="text-right">Balance</th></tr></thead>
                        <tbody>
                          {(f.transactions ?? []).map((t, i) => (
                            <tr key={i}>
                              <td className="whitespace-nowrap">{txt(t.transaction_date ?? t.date)}</td>
                              <td className="max-w-md whitespace-normal">{txt(t.narration)}</td>
                              <td>{txt(t.category)}</td>
                              <td className="text-right font-mono">{inr(t.amount)}</td>
                              <td className="text-right font-mono">{inr(t.balance)}</td>
                            </tr>
                          ))}
                        </tbody>
                      </table>
                    </div>
                  ) : null}
                </details>
              ))}
            </div>
          )}
        </Block>

        {(a.tamper_detection_details ?? []).length > 0 ? (
          <Block title="Tamper detection" icon={ShieldAlert}>
            <pre className="max-h-60 overflow-auto rounded border border-error-200 bg-error-50 p-2 text-xs">
              {JSON.stringify(a.tamper_detection_details, null, 2)}
            </pre>
          </Block>
        ) : null}
        {(a.loan_analysis ?? []).length > 0 ? (
          <Block title="Loans seen on the statement" icon={ListOrdered}><GenericTable rows={a.loan_analysis!} /></Block>
        ) : null}
        {(a.recurrent_cr?.recurrent_transaction ?? []).length > 0 ? (
          <Block title="Recurring credits" icon={ListOrdered}><GenericTable rows={a.recurrent_cr!.recurrent_transaction!} /></Block>
        ) : null}
        {(a.recurrent_dr?.recurrent_transaction ?? []).length > 0 ? (
          <Block title="Recurring debits" icon={ListOrdered}><GenericTable rows={a.recurrent_dr!.recurrent_transaction!} /></Block>
        ) : null}

        <Transactions a={a} />
      </div>
    </Section>
  );
}

const PAGE = 50;

function Transactions({ a }: { a: AaAccount }) {
  const all = React.useMemo(() => [...(a.transactions ?? [])].reverse(), [a.transactions]); // newest first
  const [dir, setDir] = React.useState<"all" | "cr" | "dr">("all");
  const [q, setQ] = React.useState("");
  const [page, setPage] = React.useState(0);
  const rows = React.useMemo(() => {
    const needle = q.trim().toLowerCase();
    return all.filter((t) => {
      const amt = num(t.amount) ?? 0;
      if (dir === "cr" && amt <= 0) return false;
      if (dir === "dr" && amt >= 0) return false;
      if (!needle) return true;
      return [t.narration, t.category, t.payment_mode, t.remitter_beneficiary].some((s) => s?.toLowerCase().includes(needle));
    });
  }, [all, dir, q]);
  const pages = Math.max(1, Math.ceil(rows.length / PAGE));
  const p = Math.min(page, pages - 1);
  return (
    <Block title={`Transactions · ${all.length}`} icon={ListOrdered}>
      <div className="mb-2 flex flex-wrap items-center gap-2 text-sm">
        {(["all", "cr", "dr"] as const).map((d) => (
          <button key={d} type="button" className={`cal-preset ${dir === d ? "on" : ""}`} onClick={() => { setDir(d); setPage(0); }}>
            {d === "all" ? "All" : d === "cr" ? "Credits" : "Debits"}
          </button>
        ))}
        <input
          className="field-input ml-auto w-64 rounded border border-line px-2 py-1 text-sm"
          placeholder="Search narration, category, mode…"
          value={q}
          onChange={(e) => { setQ(e.target.value); setPage(0); }}
          aria-label="Search transactions"
        />
      </div>
      {rows.length === 0 ? (
        <p className="text-sm text-muted">No transactions match.</p>
      ) : (
        <>
          <div className="staff-table-scroll">
            <table className="staff-data-table">
              <thead>
                <tr><th>Date</th><th>Narration</th><th>Mode</th><th>Category</th><th className="text-right">Debit</th><th className="text-right">Credit</th><th className="text-right">Balance</th></tr>
              </thead>
              <tbody>
                {rows.slice(p * PAGE, (p + 1) * PAGE).map((t, i) => {
                  const amt = num(t.amount) ?? 0;
                  return (
                    <tr key={t.transaction_id ?? i}>
                      <td className="whitespace-nowrap">{txt(t.date)}</td>
                      <td className="max-w-md whitespace-normal break-words">{txt(t.narration?.trim())}</td>
                      <td>{txt(t.payment_mode ?? t.mode_from_source)}</td>
                      <td>{txt(t.category)}</td>
                      <td className="text-right font-mono text-error-700">{amt < 0 ? inr(-amt) : ""}</td>
                      <td className="text-right font-mono text-success-700">{amt > 0 ? inr(amt) : ""}</td>
                      <td className="text-right font-mono">{inr(t.balance)}</td>
                    </tr>
                  );
                })}
              </tbody>
            </table>
          </div>
          <div className="mt-2 flex items-center justify-between text-sm text-muted">
            <span>{`${p * PAGE + 1}–${Math.min((p + 1) * PAGE, rows.length)} of ${rows.length}`}</span>
            <span className="flex gap-2">
              <button type="button" className="btn btn-sm" disabled={p === 0} onClick={() => setPage(p - 1)}>Previous</button>
              <button type="button" className="btn btn-sm" disabled={p >= pages - 1} onClick={() => setPage(p + 1)}>Next</button>
            </span>
          </div>
        </>
      )}
    </Block>
  );
}

function Block({ title, icon: Icon, hint, children }: { title: string; icon: typeof Landmark; hint?: string; children: React.ReactNode }) {
  return (
    <div>
      <div className="mb-1.5 flex items-center gap-1.5 text-xs font-semibold uppercase tracking-wide text-muted">
        <Icon size={14} /> <span>{title}</span>
        {hint ? <span className="ml-2 font-normal normal-case tracking-normal">{hint}</span> : null}
      </div>
      {children}
    </div>
  );
}

/** Digitap documents these lists' columns loosely; render whatever keys the rows carry. */
function GenericTable({ rows }: { rows: Array<Record<string, unknown>> }) {
  const cols = Array.from(new Set(rows.flatMap((r) => Object.keys(r)))).slice(0, 10);
  const cell = (v: unknown) => (v != null && typeof v === "object" ? JSON.stringify(v) : txt(v));
  return (
    <div className="staff-table-scroll">
      <table className="staff-data-table">
        <thead><tr>{cols.map((c) => <th key={c}>{c.replace(/_/g, " ")}</th>)}</tr></thead>
        <tbody>
          {rows.map((r, i) => (
            <tr key={i}>{cols.map((c) => <td key={c} className="max-w-xs whitespace-normal break-words">{cell(r[c])}</td>)}</tr>
          ))}
        </tbody>
      </table>
    </div>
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

function MatchPill({ score, threshold = 0.6 }: { score?: number | null; threshold?: number }) {
  if (score == null) return <span className="text-muted">—</span>;
  const pct = Math.round(score * 100);
  const tone = score >= threshold ? "success" : score >= threshold / 2 ? "warning" : "error";
  return <Badge variant={tone} size="sm">{`${pct}%`}</Badge>;
}

/** Is this the borrower's salary account, and does the bank's holder name match the PAN name? */
function AccountChecks({ a, r }: { a: AaAccount; r: AaReport }) {
  const holder = a.customer_info?.holders?.find((h) => h.navix_name_match === a.navix_name_match)?.name;
  const salary = a.navix_salary_account_match;
  return (
    <div className="grid gap-2 md:grid-cols-2">
      <div className={`rounded border p-2 text-sm ${a.navix_name_matched ? "border-success-600 bg-success-50" : a.navix_name_match != null ? "border-warning-800 bg-warning-50" : "border-line bg-grey-50"}`}>
        <div className="mb-1 flex items-center gap-1.5 text-xs font-semibold uppercase tracking-wide text-muted">
          <UserCheck size={14} /> Name match · {r.navix_pan_name_source === "PROFILE" ? "profile" : "PAN"} vs bank
          <span className="ml-auto"><MatchPill score={a.navix_name_match} threshold={r.navix_name_match_threshold} /></span>
        </div>
        <div>{r.navix_pan_name_source === "PROFILE" ? "Profile name (no PAN name on file)" : "PAN"}: <b>{txt(r.navix_pan_name)}</b></div>
        <div>Account holder: <b>{txt(holder)}</b></div>
        {a.navix_name_match == null ? (
          <div className="mt-1 text-xs text-muted">No PAN name or holder name to compare.</div>
        ) : null}
      </div>
      <div className={`rounded border p-2 text-sm ${salary === true ? "border-success-600 bg-success-50" : salary === false ? "border-error-600 bg-error-50" : "border-line bg-grey-50"}`}>
        <div className="mb-1 flex items-center gap-1.5 text-xs font-semibold uppercase tracking-wide text-muted">
          <Landmark size={14} /> Salary account
          <span className="ml-auto">
            {salary === true ? <Badge variant="success" size="sm">Matches</Badge> : salary === false ? <Badge variant="error" size="sm">Different account</Badge> : <Badge variant="neutral" size="sm">Unknown</Badge>}
          </span>
        </div>
        <div>On file: <b>{[r.navix_salary_bank, r.navix_salary_account_last4 ? `ending ${r.navix_salary_account_last4}` : null].filter(Boolean).join(", ") || "—"}</b></div>
        <div>Connected: <b>{txt(a.account_number)}</b>{a.ifsc_code ? ` · ${a.ifsc_code}` : ""}</div>
      </div>
    </div>
  );
}
