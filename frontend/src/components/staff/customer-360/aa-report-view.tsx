"use client";

import * as React from "react";
import { useQuery } from "@tanstack/react-query";
import { Area, AreaChart, Bar, BarChart, CartesianGrid, ResponsiveContainer, Tooltip, XAxis, YAxis } from "recharts";
import {
  AlertTriangle, ArrowDownLeft, ArrowUpRight, Banknote, CheckCircle2, CreditCard, Landmark, Receipt,
  Scale, Search, ShieldAlert, UserCheck, Wallet,
} from "lucide-react";
import { Badge, ErrorState, Skeleton } from "@/components/ui";
import { AXIS_TICK, BarGradient, CURSOR, GRID_STROKE } from "@/components/staff/dashboard/chart-parts";
import { SERIES, TONE_SOLID, TONE_TINT, gradientCss } from "@/components/staff/dashboard/colors";
import { staffApi, type AaAccount, type AaNum, type AaReport, type AaTxn, type DashTone } from "@/lib/api/applications";

/**
 * The Digitap type3 report as ONE screen: nothing to expand. Colour carries meaning and is never alone:
 * money in = emerald + ↑, money out = red + ↓, risk = red/amber with an icon and a label, the
 * categorical hues (validated, CVD-safe) only identify categories/payment modes and always sit next to
 * their name. Every chart shows exact rupees on hover. Shared by the Customer 360 tab and the register.
 */

// ------------------------------------------------------------------ formatting

const num = (v: AaNum | unknown): number | null => {
  if (v == null || v === "") return null;
  const n = typeof v === "number" ? v : Number(v);
  return Number.isFinite(n) ? n : null;
};
const INR = new Intl.NumberFormat("en-IN", { style: "currency", currency: "INR", maximumFractionDigits: 0 });
const INR2 = new Intl.NumberFormat("en-IN", { style: "currency", currency: "INR", maximumFractionDigits: 2 });
/** Display only — the bank's figures in rupees, never fed into loan math. */
const inr = (v: AaNum | unknown) => {
  const n = num(v);
  return n == null ? "—" : INR.format(n);
};
const inrExact = (v: AaNum | unknown) => {
  const n = num(v);
  return n == null ? "—" : INR2.format(n);
};
/** Axis/tile shorthand: ₹1.2L, ₹45.3k. */
const inrShort = (v: number) => {
  const a = Math.abs(v);
  const s = a >= 1e7 ? `${(a / 1e7).toFixed(1)}Cr` : a >= 1e5 ? `${(a / 1e5).toFixed(1)}L` : a >= 1e3 ? `${(a / 1e3).toFixed(1)}k` : a.toFixed(0);
  return `${v < 0 ? "−" : ""}₹${s}`;
};
const cnt = (v: AaNum | unknown) => {
  const n = num(v);
  return n == null ? "—" : Number.isInteger(n) ? String(n) : n.toFixed(2);
};
const txt = (v: unknown) => (v == null || v === "" || v === "NA" ? "—" : String(v));
/** "July 2025*" → "Jul 25*" (the * marks a partial month). */
const shortMonth = (m: string) => {
  const partial = m.endsWith("*");
  const [mon, yr] = m.replace("*", "").trim().split(" ");
  return `${(mon ?? "").slice(0, 3)} ${(yr ?? "").slice(2)}${partial ? "*" : ""}`;
};

/** Category / payment-mode identity hues — reference categorical slots minus green and red, which mean
 *  money in / out here. Validated: worst adjacent CVD ΔE 11.8, normal-vision 20.5. Text always beside. */
const CAT_COLORS = ["#257de0", "#f47230", "#00b894", "#f2a600", "#ee7fac", "#6a4ce2"] as const;
const OTHER_COLOR = "#8593A6";
const IN = TONE_SOLID.emerald;
const OUT = TONE_SOLID.red;

// ------------------------------------------------------------------ report

export function ReportView({ applicationId, txnId }: { applicationId: number; txnId: string }) {
  const q = useQuery({
    queryKey: ["aa-report", applicationId, txnId],
    queryFn: () => staffApi.aaReport(applicationId, txnId),
    staleTime: Infinity, // a stored report never changes
    retry: false,
  });
  if (q.isLoading) return <Skeleton variant="line" rows={8} />;
  if (q.error) return <ErrorState error={q.error} onRetry={() => void q.refetch()} />;
  const r: AaReport = q.data ?? {};
  const accounts = (r.banks ?? []).flatMap((b) => (b.accounts ?? []).map((a) => ({ bank: b.bank ?? "Bank", a })));
  return (
    <div className="space-y-5">
      <div className="flex flex-wrap items-center gap-2 text-xs">
        <Chip>{`Txn ${txt(r.txn_id)}`}</Chip>
        <Chip>{txt(r.report_fetch_type)}</Chip>
        <Chip>{`Statement ${txt(r.statement_start_date)} → ${txt(r.statement_end_date)}`}</Chip>
        {r.duration_in_month != null ? <Chip>{`${r.duration_in_month} months`}</Chip> : null}
        <Chip>{`${accounts.length} account${accounts.length === 1 ? "" : "s"}`}</Chip>
        {r.report_fetch_time ? <Chip>{`Fetched ${r.report_fetch_time.slice(0, 16).replace("T", " ")}`}</Chip> : null}
      </div>
      <HeroTiles r={r} accounts={accounts.map((x) => x.a)} />
      {accounts.map(({ bank, a }, i) => (
        <AccountView key={`${bank}-${a.account_number ?? i}`} bank={bank} a={a} r={r} />
      ))}
    </div>
  );
}

function Chip({ children }: { children: React.ReactNode }) {
  return <span className="rounded-full border border-line bg-white px-2.5 py-0.5 font-medium text-navy">{children}</span>;
}

/** Vivid gradient tile, white text; `title` carries the exact figure on hover. */
function Tile({ tone, label, value, sub, icon: Icon, title }: {
  tone: DashTone; label: string; value: string; sub?: string; icon: typeof Wallet; title?: string;
}) {
  return (
    <div className="rounded-xl p-3 text-white shadow-sm" style={{ background: gradientCss(tone) }} title={title}>
      <div className="flex items-center justify-between text-[11px] font-semibold uppercase tracking-wide text-white/85">
        <span>{label}</span>
        <Icon size={16} className="text-white/80" />
      </div>
      <div className="mt-1 font-mono text-xl font-bold leading-tight">{value}</div>
      {sub ? <div className="mt-0.5 text-[11px] text-white/85">{sub}</div> : null}
    </div>
  );
}

function HeroTiles({ r, accounts }: { r: AaReport; accounts: AaAccount[] }) {
  const s = r.request_level_summary_var ?? {};
  const credits = num(s["Total Amount of Credit Transactions"]) ?? 0;
  const debits = num(s["Total Amount of Debit Transactions"]) ?? 0;
  const net = credits - debits;
  const salary = accounts.reduce((t, a) => t + (num(a.analysis_data?.Overall?.["Total Amount of Salary Credits"]) ?? 0), 0);
  const salaryN = accounts.reduce((t, a) => t + (num(a.analysis_data?.Overall?.["Total No of Salary Credits"]) ?? 0), 0);
  const bounces = (num(s["Total No. of I/W Bounced"]) ?? 0) + (num(s["Total Number of Outward Cheque Bounces"]) ?? 0);
  const emi = num(s["Total Amount of EMI / loan Payments"]) ?? 0;
  const loans = num(s["totalLoanDisbursal"]) ?? 0;
  const balances = accounts.map((a) => num(a.current_balance)).filter((v): v is number => v != null);
  const balance = balances.reduce((t, v) => t + v, 0);
  const asOf = accounts.map((a) => a.balance_date_time).filter(Boolean).sort().pop();
  return (
    <div className="grid grid-cols-2 gap-3 md:grid-cols-3 xl:grid-cols-9">
      <Tile tone={balance > 0 ? "navy" : "red"} icon={Landmark} label="Current balance" value={balances.length ? inrShort(balance) : "—"}
        sub={asOf ? `as of ${asOf.slice(0, 16).replace("T", " ")}` : "Not reported"} title={inrExact(balance)} />
      <Tile tone="emerald" icon={ArrowDownLeft} label="Money in" value={inrShort(credits)} sub={`${cnt(s["Total No. of Credit Transactions"])} credits`} title={inrExact(credits)} />
      <Tile tone="red" icon={ArrowUpRight} label="Money out" value={inrShort(debits)} sub={`${cnt(s["Total No. of Debit Transactions"])} debits`} title={inrExact(debits)} />
      <Tile tone={net >= 0 ? "teal" : "orange"} icon={Scale} label="Net flow" value={inrShort(net)} sub={net >= 0 ? "More in than out" : "More out than in"} title={inrExact(net)} />
      <Tile tone="royal" icon={Wallet} label="Avg daily balance" value={inrShort(num(s["Average EOD Balance"]) ?? 0)} sub={`Min ${inr(s["Min EOD Balance"])} · Max ${inr(s["Max EOD Balance"])}`} title={inrExact(s["Average EOD Balance"])} />
      <Tile tone="violet" icon={Banknote} label="Salary credits" value={salaryN > 0 ? inrShort(salary) : "None"} sub={salaryN > 0 ? `${salaryN} salary credits` : "No salary detected"} title={inrExact(salary)} />
      <Tile tone="amber" icon={CreditCard} label="EMI / loan paid" value={inrShort(emi)} sub={`${cnt(s["No. of EMI / loan payments"])} payments`} title={inrExact(emi)} />
      <Tile tone="sky" icon={Landmark} label="Loans received" value={inrShort(loans)} sub="Loan disbursals in" title={inrExact(loans)} />
      <Tile tone={bounces > 0 ? "red" : "navy"} icon={bounces > 0 ? AlertTriangle : CheckCircle2} label="Bounces" value={String(bounces)} sub={bounces > 0 ? "Inward + cheque bounces" : "No bounces"} />
    </div>
  );
}

// ------------------------------------------------------------------ account

function AccountView({ bank, a, r }: { bank: string; a: AaAccount; r: AaReport }) {
  const months = Object.keys(a.analysis_data ?? {}).filter((k) => !k.startsWith("Overall"));
  const txns = React.useMemo(() => a.transactions ?? [], [a.transactions]);
  const cats = React.useMemo(() => categoryColors(txns), [txns]);
  return (
    <section className="overflow-hidden rounded-xl border border-line bg-white shadow-sm">
      <div className="flex flex-wrap items-center gap-x-6 gap-y-2 px-4 py-3 text-white" style={{ background: gradientCss("navy") }}>
        <div>
          <div className="text-[11px] uppercase tracking-wide text-white/70">Bank account</div>
          <div className="text-lg font-semibold">{bank} <span className="font-mono">{a.account_number}</span></div>
        </div>
        <Head label="Type" value={txt(a.account_type)} />
        <Head label="Status" value={txt(a.account_status)} />
        <Head label="IFSC" value={txt(a.ifsc_code)} mono />
        <Head label="Branch" value={txt(a.location)} />
        <Head label="Opened" value={txt(a.opening_date)} />
        <Head label="Statement" value={`${txt(a.transaction_start_date)} → ${txt(a.transaction_end_date)}`} />
        <div className="ml-auto text-right">
          <div className="text-[11px] uppercase tracking-wide text-white/70">Current balance</div>
          <div className="font-mono text-2xl font-bold" title={inrExact(a.current_balance)}>{inr(a.current_balance)}</div>
          <div className="text-[11px] text-white/70">{a.balance_date_time ? `as of ${a.balance_date_time.slice(0, 16).replace("T", " ")}` : ""}</div>
        </div>
      </div>

      <div className="space-y-5 p-4">
        <div className="grid gap-3 lg:grid-cols-3">
          <NameCheck a={a} r={r} />
          <SalaryCheck a={a} r={r} />
          <RiskCheck a={a} />
        </div>

        {months.length > 0 ? (
          <div className="grid gap-4 lg:grid-cols-2">
            <CashFlowChart a={a} months={months} />
            <BalanceChart a={a} months={months} />
          </div>
        ) : null}

        <div className="grid gap-4 lg:grid-cols-2">
          <FlowBars title="Where the money goes" icon={ArrowUpRight} color={OUT} txns={txns} dir="dr" />
          <FlowBars title="Where the money comes from" icon={ArrowDownLeft} color={IN} txns={txns} dir="cr" />
        </div>
        <ModeStrip txns={txns} />

        {months.length > 0 ? <MonthHeat a={a} months={months} /> : null}

        <RiskSignals a={a} />
        <Holders a={a} r={r} />
        <Extras a={a} />
        <TransactionList txns={txns} cats={cats} />
      </div>
    </section>
  );
}

function Head({ label, value, mono }: { label: string; value: string; mono?: boolean }) {
  return (
    <div>
      <div className="text-[11px] uppercase tracking-wide text-white/70">{label}</div>
      <div className={`text-sm font-semibold ${mono ? "font-mono" : ""}`}>{value}</div>
    </div>
  );
}

function Panel({ title, icon: Icon, right, children, tone = "line" }: {
  title: string; icon: typeof Wallet; right?: React.ReactNode; children: React.ReactNode; tone?: "line" | "good" | "warn" | "bad";
}) {
  const border = { line: "border-line", good: "border-success-600", warn: "border-warning-800", bad: "border-error-600" }[tone];
  const bg = { line: "bg-white", good: "bg-success-50", warn: "bg-warning-50", bad: "bg-error-50" }[tone];
  return (
    <div className={`rounded-lg border ${border} ${bg} p-3`}>
      <div className="mb-2 flex items-center gap-1.5 text-xs font-semibold uppercase tracking-wide text-muted">
        <Icon size={14} /> <span>{title}</span>
        {right ? <span className="ml-auto normal-case tracking-normal">{right}</span> : null}
      </div>
      {children}
    </div>
  );
}

// ------------------------------------------------------------------ checks

export function MatchPill({ score, threshold = 0.6 }: { score?: number | null; threshold?: number }) {
  if (score == null) return <span className="text-muted">—</span>;
  const pct = Math.round(score * 100);
  const tone = score >= threshold ? "success" : score >= threshold / 2 ? "warning" : "error";
  return <Badge variant={tone} size="sm">{`${pct}% ${score >= threshold ? "match" : "weak"}`}</Badge>;
}

function NameCheck({ a, r }: { a: AaAccount; r: AaReport }) {
  const holder = a.customer_info?.holders?.find((h) => h.navix_name_match === a.navix_name_match)?.name;
  const score = a.navix_name_match;
  const pct = score == null ? null : Math.round(score * 100);
  const tone = a.navix_name_matched ? "good" : score != null ? (score >= (r.navix_name_match_threshold ?? 0.6) / 2 ? "warn" : "bad") : "line";
  return (
    <Panel title={`Name · ${r.navix_pan_name_source === "PROFILE" ? "profile" : "PAN"} vs bank`} icon={UserCheck} tone={tone}
      right={<MatchPill score={score} threshold={r.navix_name_match_threshold} />}>
      {pct != null ? (
        <div className="mb-2 h-2 w-full overflow-hidden rounded-full bg-white/70" title={`${pct}% name match`}>
          <div className="h-full rounded-full" style={{ width: `${pct}%`, background: a.navix_name_matched ? IN : pct >= 30 ? TONE_SOLID.amber : OUT }} />
        </div>
      ) : null}
      <div className="text-sm">{r.navix_pan_name_source === "PROFILE" ? "Profile" : "PAN"}: <b>{txt(r.navix_pan_name)}</b></div>
      <div className="text-sm">Bank holder: <b>{txt(holder)}</b></div>
    </Panel>
  );
}

function SalaryCheck({ a, r }: { a: AaAccount; r: AaReport }) {
  const m = a.navix_salary_account_match;
  return (
    <Panel title="Salary account" icon={Landmark} tone={m === true ? "good" : m === false ? "bad" : "line"}
      right={m === true ? <Badge variant="success" size="sm">✓ Same account</Badge> : m === false ? <Badge variant="error" size="sm">✕ Different account</Badge> : <Badge variant="neutral" size="sm">Unknown</Badge>}>
      <div className="text-sm">On file: <b>{[r.navix_salary_bank, r.navix_salary_account_last4 ? `…${r.navix_salary_account_last4}` : null].filter(Boolean).join(" ") || "—"}</b></div>
      <div className="text-sm">Connected: <b className="font-mono">{txt(a.account_number)}</b> {a.ifsc_code ? <span className="font-mono text-xs text-muted">{a.ifsc_code}</span> : null}</div>
    </Panel>
  );
}

function RiskCheck({ a }: { a: AaAccount }) {
  const fraud = a.fraud_analysis ?? [];
  const flagged = fraud.filter((f) => f.result === "applicable");
  const tamper = (a.tamper_detection_details ?? []).length;
  const bad = flagged.length > 0 || tamper > 0;
  return (
    <Panel title="Risk signals" icon={ShieldAlert} tone={tamper > 0 ? "bad" : flagged.length > 0 ? "warn" : "good"}
      right={<Badge variant={tamper > 0 ? "error" : flagged.length > 0 ? "warning" : "success"} size="sm">{bad ? `${flagged.length} flagged` : "✓ Clear"}</Badge>}>
      <div className="text-sm">{flagged.length} of {fraud.length} checks raised{tamper > 0 ? ` · ${tamper} tamper finding${tamper === 1 ? "" : "s"}` : ""}</div>
      <div className="text-sm text-muted">{txt(a.credit_count_threshold)}</div>
    </Panel>
  );
}

// ------------------------------------------------------------------ charts

type MonthRow = { m: string; label: string; credits: number; debits: number; net: number; avg: number; min: number; max: number };

function monthRows(a: AaAccount, months: string[]): MonthRow[] {
  return months.map((m) => {
    const d = a.analysis_data?.[m] ?? {};
    const credits = num(d["Total Amount of Credit Transactions"]) ?? 0;
    const debits = num(d["Total Amount of Debit Transactions"]) ?? 0;
    return {
      m, label: shortMonth(m), credits, debits, net: credits - debits,
      avg: num(d["Average EOD Balance"]) ?? 0, min: num(d["Min EOD Balance"]) ?? 0, max: num(d["Max EOD Balance"]) ?? 0,
    };
  });
}

function ChartTip({ active, payload, lines }: { active?: boolean; payload?: Array<{ payload?: MonthRow }>; lines: (r: MonthRow) => Array<[string, string, string]> }) {
  const row = active ? payload?.[0]?.payload : undefined;
  if (!row) return null;
  return (
    <div className="rounded-md border border-line bg-white px-3 py-2 text-xs shadow-lg">
      <div className="mb-1 font-semibold text-navy">{row.m}{row.m.endsWith("*") ? " (partial month)" : ""}</div>
      {lines(row).map(([k, v, c]) => (
        <div key={k} className="flex items-center gap-2">
          <span className="inline-block h-2 w-2 rounded-sm" style={{ background: c }} />
          <span className="text-muted">{k}</span>
          <span className="ml-auto pl-3 font-mono font-semibold text-ink">{v}</span>
        </div>
      ))}
    </div>
  );
}

function Legend({ items }: { items: Array<[string, string]> }) {
  return (
    <div className="flex gap-3 text-xs text-ink">
      {items.map(([label, color]) => (
        <span key={label} className="inline-flex items-center gap-1.5"><span className="inline-block h-2.5 w-2.5 rounded-sm" style={{ background: color }} />{label}</span>
      ))}
    </div>
  );
}

function CashFlowChart({ a, months }: { a: AaAccount; months: string[] }) {
  const data = monthRows(a, months);
  return (
    <Panel title="Money in vs out · by month" icon={Scale} right={<Legend items={[["Money in", IN], ["Money out", OUT]]} />}>
      <div className="h-56">
        <ResponsiveContainer width="100%" height="100%">
          <BarChart data={data} margin={{ top: 6, right: 6, left: 0, bottom: 0 }} barGap={2}>
            <defs>
              <BarGradient id="aa-in" color={IN} />
              <BarGradient id="aa-out" color={OUT} />
            </defs>
            <CartesianGrid stroke={GRID_STROKE} vertical={false} />
            <XAxis dataKey="label" tick={AXIS_TICK} tickLine={false} axisLine={false} interval={0} angle={-30} textAnchor="end" height={40} />
            <YAxis tick={AXIS_TICK} tickLine={false} axisLine={false} width={56} tickFormatter={inrShort} />
            <Tooltip cursor={CURSOR} content={(p) => (
              <ChartTip active={p.active} payload={p.payload as Array<{ payload?: MonthRow }>} lines={(r) => [
                ["Money in", inrExact(r.credits), IN], ["Money out", inrExact(r.debits), OUT],
                ["Net", inrExact(r.net), r.net >= 0 ? IN : OUT],
              ]} />
            )} />
            <Bar dataKey="credits" name="Money in" fill="url(#aa-in)" radius={[4, 4, 0, 0]} maxBarSize={18} />
            <Bar dataKey="debits" name="Money out" fill="url(#aa-out)" radius={[4, 4, 0, 0]} maxBarSize={18} />
          </BarChart>
        </ResponsiveContainer>
      </div>
    </Panel>
  );
}

function BalanceChart({ a, months }: { a: AaAccount; months: string[] }) {
  const data = monthRows(a, months);
  const color = SERIES.collected;
  return (
    <Panel title="Average daily balance · by month" icon={Wallet}>
      <div className="h-56">
        <ResponsiveContainer width="100%" height="100%">
          <AreaChart data={data} margin={{ top: 6, right: 6, left: 0, bottom: 0 }}>
            <defs>
              <linearGradient id="aa-bal" x1="0" y1="0" x2="0" y2="1">
                <stop offset="0%" stopColor={color} stopOpacity={0.35} />
                <stop offset="100%" stopColor={color} stopOpacity={0.03} />
              </linearGradient>
            </defs>
            <CartesianGrid stroke={GRID_STROKE} vertical={false} />
            <XAxis dataKey="label" tick={AXIS_TICK} tickLine={false} axisLine={false} interval={0} angle={-30} textAnchor="end" height={40} />
            <YAxis tick={AXIS_TICK} tickLine={false} axisLine={false} width={56} tickFormatter={inrShort} />
            <Tooltip cursor={{ stroke: color, strokeDasharray: "3 3" }} content={(p) => (
              <ChartTip active={p.active} payload={p.payload as Array<{ payload?: MonthRow }>} lines={(r) => [
                ["Average", inrExact(r.avg), color], ["Lowest", inrExact(r.min), OTHER_COLOR], ["Highest", inrExact(r.max), OTHER_COLOR],
              ]} />
            )} />
            <Area type="monotone" dataKey="avg" name="Average daily balance" stroke={color} strokeWidth={2} fill="url(#aa-bal)" dot={{ r: 3, fill: color }} activeDot={{ r: 5 }} />
          </AreaChart>
        </ResponsiveContainer>
      </div>
    </Panel>
  );
}

/** Top 8 categories by rupees for one direction, as horizontal bars with the exact figure written out. */
function FlowBars({ title, icon, color, txns, dir }: { title: string; icon: typeof Wallet; color: string; txns: AaTxn[]; dir: "cr" | "dr" }) {
  const rows = React.useMemo(() => {
    const m = new Map<string, { amt: number; n: number }>();
    for (const t of txns) {
      const v = num(t.amount) ?? 0;
      if ((dir === "cr" && v <= 0) || (dir === "dr" && v >= 0)) continue;
      const k = t.category?.trim() || "Uncategorised";
      const e = m.get(k) ?? { amt: 0, n: 0 };
      e.amt += Math.abs(v);
      e.n += 1;
      m.set(k, e);
    }
    return Array.from(m, ([k, e]) => ({ k, ...e })).sort((x, y) => y.amt - x.amt);
  }, [txns, dir]);
  const total = rows.reduce((t, r) => t + r.amt, 0);
  const top = rows.slice(0, 8);
  const max = top[0]?.amt ?? 1;
  return (
    <Panel title={title} icon={icon} right={<span className="font-mono text-xs font-semibold" style={{ color }}>{inr(total)}</span>}>
      {top.length === 0 ? (
        <p className="text-sm text-muted">No {dir === "cr" ? "credits" : "debits"} in this statement.</p>
      ) : (
        <div className="space-y-1.5">
          {top.map((r) => (
            <div key={r.k} className="grid grid-cols-[minmax(0,10rem)_1fr_auto] items-center gap-2 text-xs" title={`${r.k}: ${inrExact(r.amt)} in ${r.n} txns (${((r.amt / total) * 100).toFixed(1)}%)`}>
              <span className="truncate text-ink">{r.k}</span>
              <span className="h-3 rounded-full bg-grey-100">
                <span className="block h-3 rounded-full" style={{ width: `${Math.max(2, (r.amt / max) * 100)}%`, background: color, opacity: 0.85 }} />
              </span>
              <span className="w-28 text-right font-mono text-ink">{inr(r.amt)} <span className="text-muted">· {r.n}</span></span>
            </div>
          ))}
          {rows.length > 8 ? <p className="pt-1 text-xs text-muted">+ {rows.length - 8} more categories ({inr(rows.slice(8).reduce((t, r) => t + r.amt, 0))})</p> : null}
        </div>
      )}
    </Panel>
  );
}

/** How the customer pays and gets paid: one stacked bar of transaction counts by payment mode. */
function ModeStrip({ txns }: { txns: AaTxn[] }) {
  const rows = React.useMemo(() => {
    const m = new Map<string, number>();
    for (const t of txns) {
      const k = (t.payment_mode || t.mode_from_source || "Other").trim() || "Other";
      m.set(k, (m.get(k) ?? 0) + 1);
    }
    const all = Array.from(m, ([k, n]) => ({ k, n })).sort((x, y) => y.n - x.n);
    const head = all.slice(0, CAT_COLORS.length - 1);
    const rest = all.slice(CAT_COLORS.length - 1).reduce((t, r) => t + r.n, 0);
    return rest > 0 ? [...head, { k: "Other", n: rest }] : head;
  }, [txns]);
  const total = rows.reduce((t, r) => t + r.n, 0);
  if (total === 0) return null;
  return (
    <Panel title="Payment modes" icon={Receipt} right={<span className="text-xs text-muted">{total} transactions</span>}>
      <div className="flex h-4 w-full gap-[2px] overflow-hidden rounded-full">
        {rows.map((r, i) => (
          <span key={r.k} className="h-full first:rounded-l-full last:rounded-r-full" title={`${r.k}: ${r.n} (${((r.n / total) * 100).toFixed(1)}%)`}
            style={{ width: `${(r.n / total) * 100}%`, background: r.k === "Other" ? OTHER_COLOR : CAT_COLORS[i] }} />
        ))}
      </div>
      <div className="mt-2 flex flex-wrap gap-x-4 gap-y-1 text-xs text-ink">
        {rows.map((r, i) => (
          <span key={r.k} className="inline-flex items-center gap-1.5">
            <span className="inline-block h-2.5 w-2.5 rounded-sm" style={{ background: r.k === "Other" ? OTHER_COLOR : CAT_COLORS[i] }} />
            {r.k} <b className="font-mono">{r.n}</b> <span className="text-muted">{((r.n / total) * 100).toFixed(0)}%</span>
          </span>
        ))}
      </div>
    </Panel>
  );
}

// ------------------------------------------------------------------ month heat table

type HeatKind = "in" | "out" | "bal" | "net" | "risk" | "plain";
const HEAT_ROWS: Array<[string, string, HeatKind, "inr" | "count"]> = [
  ["Money in", "Total Amount of Credit Transactions", "in", "inr"],
  ["Credits (no.)", "Total No. of Credit Transactions", "plain", "count"],
  ["Money out", "Total Amount of Debit Transactions", "out", "inr"],
  ["Debits (no.)", "Total No. of Debit Transactions", "plain", "count"],
  ["Surplus", "Surplus Amount", "net", "inr"],
  ["Salary credits", "Total Amount of Salary Credits", "in", "inr"],
  ["Avg daily balance", "Average EOD Balance", "bal", "inr"],
  ["Lowest balance", "Min EOD Balance", "bal", "inr"],
  ["Closing balance", "Closing Balance", "bal", "inr"],
  ["Cash withdrawn", "Total Amount of Cash Withdrawals", "out", "inr"],
  ["EMI / loan paid", "Total Amount of EMI / loan Payments", "risk", "inr"],
  ["Loans received", "Total Amount of Loan Disbursal", "risk", "inr"],
  ["Bounces", "Total No.of I / W Bounced", "risk", "count"],
  ["Penalty charges", "Total Amount of Penalty Charges", "risk", "inr"],
  ["Gambling", "Total Amount of Gambling Transactions", "risk", "inr"],
];
const RGB = { in: "20,160,107", out: "211,60,50", bal: "37,99,235", risk: "211,60,50" } as const;

function heatStyle(kind: HeatKind, v: number | null, max: number): React.CSSProperties | undefined {
  if (v == null || v === 0 || kind === "plain") return undefined;
  if (kind === "risk") return { background: `rgba(${RGB.risk},0.16)`, color: "#8F1E18", fontWeight: 600 };
  if (kind === "net") return { background: `rgba(${v >= 0 ? RGB.in : RGB.out},${0.08 + 0.42 * Math.min(1, Math.abs(v) / (max || 1))})` };
  return { background: `rgba(${RGB[kind]},${0.06 + 0.44 * Math.min(1, Math.abs(v) / (max || 1))})` };
}

function MonthHeat({ a, months }: { a: AaAccount; months: string[] }) {
  const overall = a.analysis_data?.Overall ?? {};
  return (
    <Panel title="Month by month" icon={Scale} right={<span className="text-xs text-muted">darker = larger · red = risk · * partial month</span>}>
      <div className="staff-table-scroll">
        <table className="staff-data-table">
          <thead>
            <tr>
              <th className="sticky left-0 bg-white">Metric</th>
              {months.map((m) => <th key={m} className="whitespace-nowrap text-right">{shortMonth(m)}</th>)}
              <th className="text-right">Overall</th>
            </tr>
          </thead>
          <tbody>
            {HEAT_ROWS.map(([label, key, kind, fmt]) => {
              const vals = months.map((m) => num(a.analysis_data?.[m]?.[key]));
              const max = Math.max(0, ...vals.map((v) => Math.abs(v ?? 0)));
              const f = fmt === "inr" ? inr : cnt;
              return (
                <tr key={key}>
                  <td className="sticky left-0 whitespace-nowrap bg-white font-medium">{label}</td>
                  {vals.map((v, i) => (
                    <td key={months[i]} className="text-right font-mono" style={heatStyle(kind, v, max)} title={`${label} · ${months[i]}: ${fmt === "inr" ? inrExact(v) : cnt(v)}`}>
                      {f(v)}
                    </td>
                  ))}
                  <td className="text-right font-mono font-semibold">{f(overall[key])}</td>
                </tr>
              );
            })}
          </tbody>
        </table>
      </div>
    </Panel>
  );
}

// ------------------------------------------------------------------ risk, holders, extras

function RiskSignals({ a }: { a: AaAccount }) {
  const fraud = a.fraud_analysis ?? [];
  const flagged = fraud.filter((f) => f.result === "applicable");
  const passed = fraud.filter((f) => f.result !== "applicable");
  const tamper = a.tamper_detection_details ?? [];
  if (fraud.length === 0 && tamper.length === 0) return null;
  return (
    <Panel title="Risk signals" icon={AlertTriangle} tone={tamper.length > 0 ? "bad" : flagged.length > 0 ? "warn" : "good"}>
      {tamper.length > 0 ? (
        <div className="mb-3 rounded border border-error-600 bg-white p-2 text-xs">
          <div className="mb-1 flex items-center gap-1 font-semibold text-error-700"><ShieldAlert size={14} /> Tamper detection</div>
          <pre className="max-h-40 overflow-auto whitespace-pre-wrap">{JSON.stringify(tamper, null, 2)}</pre>
        </div>
      ) : null}
      {flagged.length > 0 ? (
        <div className="grid gap-2 md:grid-cols-2 xl:grid-cols-3">
          {flagged.map((f) => (
            <div key={f.type} className="rounded-lg border border-warning-800 bg-white p-2">
              <div className="flex items-center gap-1.5 text-sm font-semibold text-warning-800">
                <AlertTriangle size={14} /> {f.type}
                <span className="ml-auto rounded-full bg-warning-100 px-2 text-xs">{(f.transactions ?? []).length}</span>
              </div>
              {(f.transactions ?? []).length > 0 ? (
                <ul className="mt-1 space-y-0.5 text-xs">
                  {(f.transactions ?? []).slice(0, 6).map((t, i) => {
                    const v = num(t.amount) ?? 0;
                    return (
                      <li key={i} className="flex gap-2" title={txt(t.narration)}>
                        <span className="whitespace-nowrap text-muted">{txt(t.transaction_date ?? t.date)}</span>
                        <span className="min-w-0 flex-1 truncate">{txt(t.category ?? t.narration)}</span>
                        <span className="font-mono font-semibold" style={{ color: v >= 0 ? TONE_SOLID.emerald : OUT }}>{inr(Math.abs(v))}</span>
                      </li>
                    );
                  })}
                  {(f.transactions ?? []).length > 6 ? <li className="text-muted">+ {(f.transactions ?? []).length - 6} more</li> : null}
                </ul>
              ) : null}
            </div>
          ))}
        </div>
      ) : (
        <p className="text-sm font-semibold text-success-700">✓ No risk signal raised.</p>
      )}
      {passed.length > 0 ? (
        <div className="mt-3 flex flex-wrap gap-1.5">
          {passed.map((f) => (
            <span key={f.type} className="inline-flex items-center gap-1 rounded-full bg-success-50 px-2 py-0.5 text-[11px] text-success-800" title="Not raised">
              <CheckCircle2 size={11} /> {f.type}
            </span>
          ))}
        </div>
      ) : null}
    </Panel>
  );
}

function Holders({ a, r }: { a: AaAccount; r: AaReport }) {
  const holders = a.customer_info?.holders ?? [];
  if (holders.length === 0) return null;
  return (
    <Panel title={`Account holders · ${txt(a.customer_info?.holding_type)}`} icon={UserCheck}>
      <div className="staff-table-scroll">
        <table className="staff-data-table">
          <thead><tr><th>Name</th><th>Name match</th><th>PAN</th><th>DOB</th><th>Mobile</th><th>Email</th><th>Address</th><th>CKYC</th><th>Nominee</th></tr></thead>
          <tbody>
            {holders.map((h, i) => (
              <tr key={i}>
                <td className="font-semibold">{txt(h.name)}</td>
                <td><MatchPill score={h.navix_name_match} threshold={r.navix_name_match_threshold} /></td>
                <td className="font-mono">{txt(h.pan)}</td>
                <td>{txt(h.dob)}</td>
                <td className="font-mono">{txt(h.contact_number)}</td>
                <td>{txt(h.email === "na@na.na" ? null : h.email)}</td>
                <td className="max-w-xs whitespace-normal">{txt(h.address)}</td>
                <td>{txt(h.ckyc_compliance)}</td>
                <td>{txt(h.nominee)}</td>
              </tr>
            ))}
          </tbody>
        </table>
      </div>
    </Panel>
  );
}

/** Salary / loan / recurring lists: Digitap documents their columns loosely, so render whatever keys rows carry. */
function Extras({ a }: { a: AaAccount }) {
  const blocks: Array<[string, Array<Record<string, unknown>>]> = [
    ["Salary credits detected", a.monthly_salary_analysis ?? []],
    ["Loans seen on the statement", a.loan_analysis ?? []],
    ["Recurring credits", a.recurrent_cr?.recurrent_transaction ?? []],
    ["Recurring debits", a.recurrent_dr?.recurrent_transaction ?? []],
  ];
  const shown = blocks.filter(([, rows]) => rows.length > 0);
  return (
    <>
      {(a.monthly_salary_analysis ?? []).length === 0 ? (
        <div className="flex items-center gap-2 rounded-lg border border-warning-800 bg-warning-50 px-3 py-2 text-sm text-warning-800">
          <Banknote size={15} /> No salary credits detected on this account.
        </div>
      ) : null}
      {shown.map(([title, rows]) => {
        const cols = Array.from(new Set(rows.flatMap((r) => Object.keys(r)))).slice(0, 10);
        return (
          <Panel key={title} title={title} icon={Receipt}>
            <div className="staff-table-scroll">
              <table className="staff-data-table">
                <thead><tr>{cols.map((c) => <th key={c}>{c.replace(/_/g, " ")}</th>)}</tr></thead>
                <tbody>
                  {rows.map((r, i) => (
                    <tr key={i}>{cols.map((c) => <td key={c} className="max-w-xs whitespace-normal break-words">{r[c] != null && typeof r[c] === "object" ? JSON.stringify(r[c]) : txt(r[c])}</td>)}</tr>
                  ))}
                </tbody>
              </table>
            </div>
          </Panel>
        );
      })}
    </>
  );
}

// ------------------------------------------------------------------ transactions

/** The most frequent categories get a fixed identity hue; everything else is grey "other". */
function categoryColors(txns: AaTxn[]): Map<string, string> {
  const counts = new Map<string, number>();
  for (const t of txns) {
    const k = t.category?.trim();
    if (k) counts.set(k, (counts.get(k) ?? 0) + 1);
  }
  const top = Array.from(counts).sort((x, y) => y[1] - x[1]).slice(0, CAT_COLORS.length);
  return new Map(top.map(([k], i) => [k, CAT_COLORS[i]]));
}

function TransactionList({ txns, cats }: { txns: AaTxn[]; cats: Map<string, string> }) {
  const all = React.useMemo(() => [...txns].reverse(), [txns]); // newest first
  const [dir, setDir] = React.useState<"all" | "cr" | "dr">("all");
  const [cat, setCat] = React.useState<string | null>(null);
  const [q, setQ] = React.useState("");
  const large = React.useMemo(() => {
    const amts = all.map((t) => Math.abs(num(t.amount) ?? 0)).sort((x, y) => x - y);
    return Math.max(10_000, amts[Math.floor(amts.length * 0.95)] ?? 0); // top 5%, never below ₹10k
  }, [all]);
  const rows = React.useMemo(() => {
    const needle = q.trim().toLowerCase();
    return all.filter((t) => {
      const v = num(t.amount) ?? 0;
      if (dir === "cr" && v <= 0) return false;
      if (dir === "dr" && v >= 0) return false;
      if (cat && (t.category?.trim() ?? "") !== cat) return false;
      if (!needle) return true;
      return [t.narration, t.category, t.payment_mode, t.remitter_beneficiary].some((s) => s?.toLowerCase().includes(needle));
    });
  }, [all, dir, cat, q]);
  const inSum = rows.reduce((t, x) => t + Math.max(0, num(x.amount) ?? 0), 0);
  const outSum = rows.reduce((t, x) => t + Math.max(0, -(num(x.amount) ?? 0)), 0);
  const nIn = all.filter((t) => (num(t.amount) ?? 0) > 0).length;

  return (
    <Panel title={`Transactions · ${all.length}`} icon={Receipt}
      right={<span className="text-xs"><span className="font-mono font-semibold text-success-700">↓ {inr(inSum)}</span> · <span className="font-mono font-semibold text-error-700">↑ {inr(outSum)}</span> · {rows.length} shown</span>}>
      <div className="mb-2 flex flex-wrap items-center gap-2 text-xs">
        {([["all", `All ${all.length}`], ["cr", `↓ Credits ${nIn}`], ["dr", `↑ Debits ${all.length - nIn}`]] as const).map(([d, label]) => (
          <button key={d} type="button" onClick={() => setDir(d)}
            className={`rounded-full border px-3 py-1 font-semibold ${dir === d ? (d === "cr" ? "border-success-600 bg-success-600 text-white" : d === "dr" ? "border-error-600 bg-error-600 text-white" : "border-navy bg-navy text-white") : "border-line bg-white text-ink"}`}>
            {label}
          </button>
        ))}
        <span className="mx-1 h-4 w-px bg-line" />
        {Array.from(cats).map(([k, color]) => (
          <button key={k} type="button" onClick={() => setCat(cat === k ? null : k)}
            className={`inline-flex items-center gap-1.5 rounded-full border px-2.5 py-1 ${cat === k ? "border-navy bg-navy-tint font-semibold" : "border-line bg-white"}`}>
            <span className="inline-block h-2 w-2 rounded-full" style={{ background: color }} />{k}
          </button>
        ))}
        <label className="ml-auto inline-flex items-center gap-1 rounded border border-line bg-white px-2 py-1">
          <Search size={13} className="text-muted" />
          <input className="w-56 bg-transparent text-xs outline-none" placeholder="Search narration, category, mode…" value={q}
            onChange={(e) => setQ(e.target.value)} aria-label="Search transactions" />
        </label>
      </div>
      {rows.length === 0 ? (
        <p className="text-sm text-muted">No transactions match.</p>
      ) : (
        <div className="max-h-[520px] overflow-auto rounded border border-line">
          <table className="w-full border-collapse text-xs">
            <thead className="sticky top-0 z-10 bg-grey-50 text-left text-[11px] uppercase tracking-wide text-muted">
              <tr>
                <th className="px-2 py-1.5">Date</th><th className="px-2 py-1.5">Narration</th><th className="px-2 py-1.5">Category</th>
                <th className="px-2 py-1.5">Mode</th><th className="px-2 py-1.5 text-right">Amount</th><th className="px-2 py-1.5 text-right">Balance</th>
              </tr>
            </thead>
            <tbody>
              {rows.map((t, i) => {
                const v = num(t.amount) ?? 0;
                const credit = v > 0;
                const big = Math.abs(v) >= large;
                const bal = num(t.balance);
                const c = t.category?.trim() ?? "";
                return (
                  <tr key={t.transaction_id ?? i} className="border-t border-line"
                    style={{ background: credit ? TONE_TINT.emerald : i % 2 ? "#FFFFFF" : "#FDFBF6", boxShadow: `inset 3px 0 0 ${credit ? IN : OUT}` }}>
                    <td className="whitespace-nowrap px-2 py-1 pl-3 text-muted">{txt(t.date)}</td>
                    <td className="max-w-md px-2 py-1"><span className="line-clamp-2 break-words" title={t.narration}>{txt(t.narration?.trim())}</span></td>
                    <td className="px-2 py-1">
                      {c ? (
                        <span className="inline-flex items-center gap-1 whitespace-nowrap rounded-full bg-white px-2 py-0.5 ring-1 ring-line">
                          <span className="inline-block h-2 w-2 rounded-full" style={{ background: cats.get(c) ?? OTHER_COLOR }} />{c}
                        </span>
                      ) : "—"}
                    </td>
                    <td className="px-2 py-1 text-muted">{txt(t.payment_mode ?? t.mode_from_source)}</td>
                    <td className={`whitespace-nowrap px-2 py-1 text-right font-mono ${big ? "text-sm font-bold" : "font-semibold"}`} style={{ color: credit ? "#0B6B46" : "#B3261E" }} title={inrExact(v)}>
                      {big ? <span className="mr-1 rounded bg-amber-100 px-1 text-[10px] font-semibold text-amber-800" style={{ background: TONE_TINT.amber }}>LARGE</span> : null}
                      {credit ? "↓ +" : "↑ −"}{inr(Math.abs(v))}
                    </td>
                    <td className={`whitespace-nowrap px-2 py-1 text-right font-mono ${bal != null && bal <= 0 ? "font-semibold text-error-700" : "text-ink"}`} title={inrExact(bal)}>{inr(bal)}</td>
                  </tr>
                );
              })}
            </tbody>
          </table>
        </div>
      )}
    </Panel>
  );
}
