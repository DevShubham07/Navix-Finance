"use client";

import * as React from "react";
import Link from "next/link";
import { Bar, BarChart, CartesianGrid, Cell, Legend, ResponsiveContainer, Tooltip, XAxis, YAxis } from "recharts";
import {
  AlarmClock,
  CheckCircle2,
  ClipboardCheck,
  HandCoins,
  IndianRupee,
  LogIn,
  ShieldAlert,
  UserX,
  type LucideIcon,
} from "lucide-react";
import { dashboardApi, paiseToINR, type DashRecovery } from "@/lib/api/applications";
import { formatInrCompact } from "@/lib/staff/format-inr";
import { ChartCard, SectionTitle } from "../chart-card";
import { AXIS_TICK, CURSOR, DeltaPill, GRID_STROKE, ProgressBar } from "../chart-parts";
import { ChartTooltip } from "../chart-tooltip";
import { NAVY, TEXT, TONE_SOLID, TONE_TINT, WHITE } from "../colors";
import { fmtDay, fmtDayLong, nf } from "../fmt";
import { deltaPct } from "../kpi-card";
import type { DashTabProps } from "../tab-props";
import { IconSquare, chartBox } from "../ui-bits";
import { useDashQuery } from "../use-dash-query";

/**
 * The Recovery dashboard — the cases the Collection Head has SENT to Recovery (only loans more than 6 days
 * past due can be sent). The Admin overview's "Recovery" tab, and the whole Dashboard for the Recovery Head /
 * Recovery Executive views.
 *
 * Read top to bottom it answers, in order:
 *   1. What is in Recovery right now (the book, unallocated, NPA, what needs a call today)?
 *   2. What happened this period (recovered ₹, closed, new into recovery, waiting for approval)?
 *   3. Where the book sits by age, and how the money came in day by day.
 *   4. (Team views) How many due loans Collections cured before handing over — the handover funnel.
 *   5. (Team views) Each recovery executive's book and period.
 *   6. The cases to act on first.
 *
 * Every card says in its ⓘ exactly what it counts, so the numbers can't be misread.
 */

/** Age ladder: one hue, light → dark as the debt ages (an ordinal magnitude, so sequential). */
const LADDER = ["#F3A29C", "#E0675F", "#B3261E", "#6E1712"] as const;
/** Entered vs closed (counts, one axis): validated pair — orange / blue. */
const ENTERED = TONE_SOLID.orange;
const CLOSED = TONE_SOLID.blue;
const RECOVERED = TONE_SOLID.emerald;

type Kpi = {
  label: string;
  value: string;
  sub?: string;
  info: string;
  icon: LucideIcon;
  tone: keyof typeof TONE_SOLID;
  cur?: number;
  prev?: number;
  /** Up is good for this figure (drives the delta chip's colour). */
  goodWhenUp?: boolean;
};

export function RecoveryTab({ params }: DashTabProps) {
  const q = useDashQuery("recovery", params, [], () => dashboardApi.recovery(params));
  const d = q.data;
  const k = d?.kpis;
  const team = d?.teamView ?? params.view !== "RECOVERY_EXECUTIVE";
  const start = d?.recoveryStartDpd ?? 8;
  const attentionToday = (k?.ptpBroken ?? 0) + (k?.ptpDueToday ?? 0);

  const bookCards: Kpi[] = [
    {
      label: team ? "In recovery now" : "Your recovery cases",
      value: nf(k?.bookCount),
      sub: paiseToINR(k?.bookPaise),
      info: `Live loans more than ${start - 1} days past due today, and what they owe now (principal + interest + late penalty, less payments).`,
      icon: ShieldAlert,
      tone: "red",
    },
    team
      ? {
          label: "Unallocated",
          value: nf(k?.unallocatedCount),
          sub: paiseToINR(k?.unallocatedPaise),
          info: "Recovery loans no recovery executive holds yet. The Recovery Head assigns them on the DPD buckets page.",
          icon: UserX,
          tone: "amber",
        }
      : {
          label: "Promises due today",
          value: nf(k?.ptpDueToday),
          info: "Your cases whose latest promise-to-pay date is today and nothing has been paid since the promise.",
          icon: AlarmClock,
          tone: "amber",
        },
    {
      label: "NPA (90+ days)",
      value: nf(k?.npaCount),
      sub: paiseToINR(k?.npaPaise),
      info: "Of the recovery book, loans more than 90 days past due.",
      icon: HandCoins,
      tone: "navy",
    },
    {
      label: "Needs a call today",
      value: nf(attentionToday + (k?.staleContact ?? 0)),
      sub: `${nf(k?.ptpBroken)} broken · ${nf(k?.ptpDueToday)} due · ${nf(k?.staleContact)} not contacted ${7}d`,
      info: "Broken promises (date passed, nothing paid), promises due today, and cases with no interaction logged for 7 days. Listed under 'Act on these first'.",
      icon: AlarmClock,
      tone: "orange",
    },
  ];

  const periodCards: Kpi[] = [
    {
      label: "Recovered",
      value: paiseToINR(k?.recoveredPaise),
      sub: `from ${nf(k?.recoveredLoans)} loan${k?.recoveredLoans === 1 ? "" : "s"}`,
      info: `Verified payments received in the period on loans that were already ${start}+ days past due when they paid.`,
      icon: IndianRupee,
      tone: "emerald",
      cur: k?.recoveredPaise,
      prev: k?.prevRecoveredPaise,
      goodWhenUp: true,
    },
    {
      label: "Closed from recovery",
      value: nf(k?.closedCount),
      info: `Loans fully repaid (or settled) in the period after reaching DPD ${start}.`,
      icon: CheckCircle2,
      tone: "blue",
      cur: k?.closedCount,
      prev: k?.prevClosedCount,
      goodWhenUp: true,
    },
    team
      ? {
          label: "New into recovery",
          value: nf(k?.enteredCount),
          info: `Loans that reached DPD ${start} during the period still unpaid — the ones Collections could not cure in ${start - 1} days. Fewer is better.`,
          icon: LogIn,
          tone: "orange",
          cur: k?.enteredCount,
          prev: k?.prevEnteredCount,
          goodWhenUp: false,
        }
      : {
          label: "Assigned to you",
          value: nf(k?.enteredCount),
          info: "Recovery cases put on your desk during the period.",
          icon: LogIn,
          tone: "orange",
          cur: k?.enteredCount,
          prev: k?.prevEnteredCount,
        },
    {
      label: "Waiting for approval",
      value: nf((k?.pendingSettlements ?? 0) + (k?.pendingPayments ?? 0)),
      sub: `${nf(k?.pendingSettlements)} settlement${k?.pendingSettlements === 1 ? "" : "s"} · ${nf(k?.pendingPayments)} payment${k?.pendingPayments === 1 ? "" : "s"}`,
      info: "Recovery-stage settlements proposed and settlement payments recorded that wait for Admin's decision (today, not the period). Other payments go straight to the Accountant.",
      icon: ClipboardCheck,
      tone: "violet",
    },
  ];

  if (q.error && !d) {
    return (
      <ChartCard title="Hard Recovery" error={q.error} onRetry={() => void q.refetch()}>
        {null}
      </ChartCard>
    );
  }

  return (
    <div data-testid="recovery-dashboard">
      <RuleBanner start={start} scope={d?.scopeLabel} asOf={d?.asOf} />

      <SectionTitle>Recovery book today</SectionTitle>
      <KpiRow cards={bookCards} loading={q.isLoading} />

      <SectionTitle>This period</SectionTitle>
      <KpiRow cards={periodCards} loading={q.isLoading} />

      <div className="mt-4 grid grid-cols-1 gap-4 xl:grid-cols-2">
        <LadderCard d={d} loading={q.isLoading} />
        <RecoveredCard d={d} loading={q.isLoading} />
      </div>
      <div className="mt-4">
        <FlowCard d={d} loading={q.isLoading} team={team} />
      </div>

      {team && (
        <>
          <SectionTitle>Collections → Recovery handover</SectionTitle>
          <FunnelCard d={d} loading={q.isLoading} />
          <SectionTitle>Recovery team</SectionTitle>
          <TeamCard d={d} loading={q.isLoading} />
        </>
      )}

      <SectionTitle>Act on these first</SectionTitle>
      <AttentionCard d={d} loading={q.isLoading} team={team} />
    </div>
  );
}

/** States the handover rule so nobody has to guess what "recovery" means on this page. */
function RuleBanner({ start, scope, asOf }: { start: number; scope?: string; asOf?: string }) {
  return (
    <div className="mb-2 flex flex-wrap items-center gap-x-4 gap-y-1 rounded-lg border border-line bg-grey-50 px-3 py-2 text-xs text-ink">
      <span>
        <strong className="text-error-700">Hard Recovery</strong> = cases the Collection Head has sent to Recovery (only
        loans more than {start - 1} days past due can be sent). Collections keeps working them; Admin decides their money.
      </span>
      {scope && <span className="text-muted">Showing: {scope}</span>}
      {asOf && <span className="text-muted">Book as of {fmtDayLong(asOf)}</span>}
    </div>
  );
}

function KpiRow({ cards, loading }: { cards: Kpi[]; loading: boolean }) {
  return (
    <div className="grid grid-cols-1 gap-4 sm:grid-cols-2 xl:grid-cols-4">
      {cards.map((c) => {
        const Icon = c.icon;
        const delta = c.cur != null && c.prev != null ? deltaPct(c.cur, c.prev) : null;
        return (
          <div
            key={c.label}
            title={`${c.label}: ${c.value}${c.sub ? ` (${c.sub})` : ""}. ${c.info}`}
            className="rounded-xl border border-line p-4 shadow-sm"
            style={{
              borderLeft: `5px solid ${TONE_SOLID[c.tone]}`,
              background: `linear-gradient(90deg, ${TONE_TINT[c.tone]}, ${WHITE} 60%)`,
            }}
          >
            <div className="flex items-center gap-2">
              <IconSquare color={TONE_SOLID[c.tone]}>
                <Icon size={16} />
              </IconSquare>
              <span className="text-xs font-semibold text-muted">{c.label}</span>
            </div>
            <div className="mt-2 flex flex-wrap items-center gap-2">
              <span className="font-serif text-2xl font-bold tabular-nums text-navy">{loading ? "…" : c.value}</span>
              {delta != null && <DeltaPill pct={delta} goodWhenUp={c.goodWhenUp ?? true} />}
            </div>
            {c.sub && <p className="m-0 mt-0.5 text-xs text-muted tabular-nums">{loading ? "" : c.sub}</p>}
            <p className="m-0 mt-2 text-[11px] leading-snug text-muted">{c.info}</p>
          </div>
        );
      })}
    </div>
  );
}

function LadderCard({ d, loading }: { d?: DashRecovery; loading: boolean }) {
  const rows = (d?.buckets ?? []).map((b) => ({ ...b, label: b.label }));
  const empty = rows.every((r) => r.count === 0);
  return (
    <ChartCard
      title="Recovery book by age"
      subtitle="What is owed in each days-past-due band, today"
      info="Outstanding today per DPD band of the recovery book. Hover a bar for the loan count and how many have no recovery executive."
      accent={LADDER[2]}
      loading={loading}
      empty={!loading && empty}
      emptyTitle="No cases have been sent to Recovery."
    >
      <div className={chartBox}>
        <ResponsiveContainer width="100%" height="100%">
          <BarChart data={rows} margin={{ top: 8, right: 8, left: 0, bottom: 0 }} barCategoryGap="22%">
            <CartesianGrid stroke={GRID_STROKE} vertical={false} />
            <XAxis dataKey="label" tick={AXIS_TICK} />
            <YAxis tick={AXIS_TICK} width={58} tickFormatter={(v: number) => formatInrCompact(v)} />
            <Tooltip
              cursor={CURSOR}
              content={
                <ChartTooltip
                  kinds={{ outstandingPaise: "paise" }}
                  labels={{ outstandingPaise: "Outstanding" }}
                  title={(l) => String(l ?? "")}
                  extra={(r) => [
                    { label: "Loans", value: nf(r.count as number) },
                    { label: "Unallocated", value: nf(r.unallocated as number) },
                  ]}
                />
              }
            />
            <Bar isAnimationActive={false} dataKey="outstandingPaise" name="Outstanding" radius={[4, 4, 0, 0]}>
              {rows.map((r, i) => (
                <Cell key={r.key} fill={LADDER[Math.min(i, LADDER.length - 1)]} />
              ))}
            </Bar>
          </BarChart>
        </ResponsiveContainer>
      </div>
      <ul className="m-0 mt-2 grid list-none grid-cols-1 gap-x-4 gap-y-1 p-0 text-xs sm:grid-cols-2">
        {rows.map((r, i) => (
          <li key={r.key} className="flex items-center gap-1.5 whitespace-nowrap text-ink">
            <span aria-hidden className="inline-block h-2 w-2 rounded-full" style={{ background: LADDER[i] }} />
            <span className="text-muted">{r.label}:</span>
            <b className="tabular-nums">{nf(r.count)}</b>
            {r.unallocated > 0 && <span className="text-muted">({nf(r.unallocated)} unalloc.)</span>}
          </li>
        ))}
      </ul>
    </ChartCard>
  );
}

function RecoveredCard({ d, loading }: { d?: DashRecovery; loading: boolean }) {
  const rows = d?.trend ?? [];
  const total = rows.reduce((s, r) => s + r.recoveredPaise, 0);
  return (
    <ChartCard
      title="Recovered per day"
      subtitle={`Total ${paiseToINR(total)} in the period`}
      info="Verified payments per day on loans that were already 7+ days past due when they paid."
      accent={RECOVERED}
      loading={loading}
      empty={!loading && total === 0}
      emptyTitle="Nothing recovered in this period yet."
    >
      <div className={chartBox}>
        <ResponsiveContainer width="100%" height="100%">
          <BarChart data={rows} margin={{ top: 8, right: 8, left: 0, bottom: 0 }}>
            <CartesianGrid stroke={GRID_STROKE} vertical={false} />
            <XAxis dataKey="date" tick={AXIS_TICK} tickFormatter={(v: string) => fmtDay(v)} minTickGap={12} />
            <YAxis tick={AXIS_TICK} width={58} tickFormatter={(v: number) => formatInrCompact(v)} />
            <Tooltip
              cursor={CURSOR}
              content={<ChartTooltip kinds={{ recoveredPaise: "paise" }} labels={{ recoveredPaise: "Recovered" }} hide={["entered", "closed"]} />}
            />
            <Bar isAnimationActive={false} dataKey="recoveredPaise" name="Recovered" fill={RECOVERED} radius={[4, 4, 0, 0]} />
          </BarChart>
        </ResponsiveContainer>
      </div>
    </ChartCard>
  );
}

/** Counts in and out of recovery per day — same unit, one axis. */
function FlowCard({ d, loading, team }: { d?: DashRecovery; loading: boolean; team: boolean }) {
  const rows = d?.trend ?? [];
  const any = rows.some((r) => r.entered > 0 || r.closed > 0);
  const inLabel = team ? "Sent to Recovery" : "Assigned to you";
  return (
    <ChartCard
      title={team ? "Into vs out of recovery" : "Your cases in vs closed"}
      subtitle={
        team
          ? "Cases sent to Recovery each day, against recovery loans closed"
          : "Recovery cases put on your desk each day, against your cases closed"
      }
      info="Orange: cases the Collection Head sent to Recovery (team views) or that were assigned to you (executive view). Blue: recovery loans fully closed that day. When orange runs above blue the book grows."
      accent={NAVY}
      loading={loading}
      empty={!loading && !any}
      emptyTitle="No movement in this period."
    >
      <div className={chartBox}>
        <ResponsiveContainer width="100%" height="100%">
          <BarChart data={rows} margin={{ top: 8, right: 8, left: 0, bottom: 0 }} barGap={2}>
            <CartesianGrid stroke={GRID_STROKE} vertical={false} />
            <XAxis dataKey="date" tick={AXIS_TICK} tickFormatter={(v: string) => fmtDay(v)} minTickGap={12} />
            <YAxis tick={AXIS_TICK} width={32} allowDecimals={false} />
            <Tooltip
              cursor={CURSOR}
              content={<ChartTooltip labels={{ entered: inLabel, closed: "Closed" }} hide={["recoveredPaise"]} />}
            />
            <Legend iconType="circle" iconSize={8} wrapperStyle={{ fontSize: 11, color: TEXT.axis }} />
            <Bar isAnimationActive={false} dataKey="entered" name={inLabel} fill={ENTERED} radius={[4, 4, 0, 0]} />
            <Bar isAnimationActive={false} dataKey="closed" name="Closed" fill={CLOSED} radius={[4, 4, 0, 0]} />
          </BarChart>
        </ResponsiveContainer>
      </div>
    </ChartCard>
  );
}

function FunnelCard({ d, loading }: { d?: DashRecovery; loading: boolean }) {
  const f = d?.funnel;
  const decided = f ? f.due - f.inCollections : 0;
  const cureRate = f && decided > 0 ? (f.paidOnTime + f.curedInCollections) / decided : null;
  const rollRate = f && decided > 0 ? f.reachedRecovery / decided : null;
  const steps = f
    ? [
        { label: "Paid by the due date", n: f.paidOnTime, p: f.paidOnTimePaise, color: TONE_SOLID.emerald, indent: false },
        { label: "Cured by Collections (paid late, never sent to Recovery)", n: f.curedInCollections, p: f.curedPaise, color: TONE_SOLID.teal, indent: false },
        { label: "Still with Collections (overdue, not sent)", n: f.inCollections, p: f.inCollectionsPaise, color: TONE_SOLID.sky, indent: false },
        { label: "Sent to Recovery", n: f.reachedRecovery, p: f.reachedPaise, color: TONE_SOLID.red, indent: false },
        { label: "… recovered and closed", n: f.recoveredClosed, p: f.recoveredClosedPaise, color: TONE_SOLID.blue, indent: true },
        { label: "… still open in Recovery", n: f.stillInRecovery, p: f.stillPaise, color: TONE_SOLID.navy, indent: true },
      ]
    : [];
  return (
    <ChartCard
      title="Where the loans due this period ended up"
      subtitle={f ? `${nf(f.due)} loans fell due (${paiseToINR(f.duePaise)} principal) between the period start and today` : undefined}
      info="Loans whose due date falls in the period (up to today), followed through: paid on time, cured by Collections without being sent on, still overdue with Collections, or sent to Recovery by the Collection Head. Amounts are principal."
      accent={NAVY}
      loading={loading}
      empty={!loading && (!f || f.due === 0)}
      emptyTitle="No loans fell due in this period."
    >
      {f && (
        <div className="grid grid-cols-1 gap-4 lg:grid-cols-[2fr_1fr]">
          <ul className="m-0 list-none space-y-2 p-0">
            {steps.map((s) => (
              <li key={s.label} className={s.indent ? "pl-6" : undefined}>
                <div className="mb-0.5 flex items-baseline justify-between gap-3 text-xs">
                  <span className="text-ink">{s.label}</span>
                  <span className="tabular-nums text-ink">
                    <b>{nf(s.n)}</b> <span className="text-muted">· {paiseToINR(s.p)}</span>
                  </span>
                </div>
                <ProgressBar ratio={f.due > 0 ? s.n / f.due : 0} color={s.color} />
              </li>
            ))}
          </ul>
          <div className="grid grid-cols-1 content-start gap-3">
            <RateTile
              label="Collections cure rate"
              ratio={cureRate}
              hint="Of loans already decided (closed, or sent to Recovery), the share Collections closed itself."
              color={TEXT.good}
            />
            <RateTile
              label="Roll rate into Recovery"
              ratio={rollRate}
              hint="Of the same loans, the share the Collection Head sent to Recovery. Lower is better."
              color={TEXT.bad}
            />
          </div>
        </div>
      )}
    </ChartCard>
  );
}

function RateTile({ label, ratio, hint, color }: { label: string; ratio: number | null; hint: string; color: string }) {
  return (
    <div className="rounded-lg border border-line p-3" title={hint}>
      <p className="m-0 text-xs font-semibold text-muted">{label}</p>
      <p className="m-0 font-serif text-2xl font-bold tabular-nums" style={{ color }}>
        {ratio == null ? "—" : `${(ratio * 100).toFixed(1)}%`}
      </p>
      <p className="m-0 text-[11px] leading-snug text-muted">{hint}</p>
    </div>
  );
}

function TeamCard({ d, loading }: { d?: DashRecovery; loading: boolean }) {
  const rows = d?.officers ?? [];
  const th = "px-3 py-2 text-right font-semibold";
  return (
    <ChartCard
      title="Recovery executives"
      subtitle="Book held today, and the period's results"
      info="Open cases and outstanding are today's book. Recovered and Closed are the period, on cases each executive holds as recovery officer. Calls = interactions they logged in the period."
      accent={NAVY}
      loading={loading}
      empty={!loading && rows.length === 0}
      emptyTitle="No active recovery executives yet — invite one from Team → Invites."
    >
      <div className="staff-table-scroll">
        <table className="w-full min-w-[46rem] text-xs">
          <thead className="bg-navy text-white">
            <tr>
              <th className="px-3 py-2 text-left font-semibold">Executive</th>
              <th className={th}>Open cases</th>
              <th className={th}>Outstanding</th>
              <th className={th}>Recovered</th>
              <th className={th}>Closed</th>
              <th className={th}>Calls logged</th>
              <th className={th}>PTP due today</th>
              <th className={th}>Broken PTP</th>
              <th className={th}>No contact 7d</th>
            </tr>
          </thead>
          <tbody>
            {rows.map((r) => {
              const unalloc = r.staffId == null;
              return (
                <tr key={r.staffId ?? "unallocated"} className={`border-b border-line ${unalloc ? "bg-amber-50" : "hover:bg-grey-50"}`}>
                  <td className="px-3 py-1.5 font-semibold text-ink">
                    {unalloc ? (
                      <Link href="/staff/collections" className="text-navy underline-offset-2 hover:underline">
                        Unallocated
                      </Link>
                    ) : (
                      r.name
                    )}
                    {r.role === "RECOVERY_HEAD" && <span className="ml-2 text-muted">Head</span>}
                  </td>
                  <td className="px-3 py-1.5 text-right tabular-nums">{nf(r.openCases)}</td>
                  <td className="px-3 py-1.5 text-right font-semibold tabular-nums">{paiseToINR(r.outstandingPaise)}</td>
                  <td className="px-3 py-1.5 text-right tabular-nums" style={{ color: r.recoveredPaise > 0 ? TEXT.good : undefined }}>
                    {unalloc ? "—" : paiseToINR(r.recoveredPaise)}
                  </td>
                  <td className="px-3 py-1.5 text-right tabular-nums">{unalloc ? "—" : nf(r.closed)}</td>
                  <td className="px-3 py-1.5 text-right tabular-nums">{unalloc ? "—" : nf(r.interactions)}</td>
                  <td className="px-3 py-1.5 text-right tabular-nums">{nf(r.ptpDueToday)}</td>
                  <td className="px-3 py-1.5 text-right tabular-nums" style={{ color: r.ptpBroken > 0 ? TEXT.bad : undefined }}>
                    {nf(r.ptpBroken)}
                  </td>
                  <td className="px-3 py-1.5 text-right tabular-nums">{nf(r.staleContact)}</td>
                </tr>
              );
            })}
          </tbody>
        </table>
      </div>
    </ChartCard>
  );
}

function AttentionCard({ d, loading, team }: { d?: DashRecovery; loading: boolean; team: boolean }) {
  const rows = d?.attention ?? [];
  return (
    <ChartCard
      title={team ? "Recovery cases that need someone now" : "Your cases that need you now"}
      subtitle="Unallocated first, then broken promises, promises due today, and cases nobody has called for 7 days — biggest balance first"
      info="At most 12 rows. Open a row to work the case on the DPD buckets page."
      accent={TONE_SOLID.orange}
      loading={loading}
      empty={!loading && rows.length === 0}
      emptyTitle="Nothing needs attention right now."
    >
      <div className="staff-table-scroll">
        <table className="w-full min-w-[42rem] text-xs">
          <thead className="bg-navy text-white">
            <tr>
              <th className="px-3 py-2 text-left font-semibold">Borrower</th>
              <th className="px-3 py-2 text-left font-semibold">Loan</th>
              <th className="px-3 py-2 text-right font-semibold">DPD</th>
              <th className="px-3 py-2 text-right font-semibold">Outstanding</th>
              <th className="px-3 py-2 text-left font-semibold">Recovery exec</th>
              <th className="px-3 py-2 text-left font-semibold">Last contact</th>
              <th className="px-3 py-2 text-left font-semibold">Why</th>
              <th className="px-3 py-2" />
            </tr>
          </thead>
          <tbody>
            {rows.map((r) => (
              <tr key={r.loanId} className="border-b border-line hover:bg-grey-50">
                <td className="px-3 py-1.5">
                  <span className="font-semibold text-ink">{r.borrowerName?.trim() || "—"}</span>
                  {r.mobile && <span className="ml-2 font-mono text-muted">{r.mobile}</span>}
                </td>
                <td className="px-3 py-1.5 font-mono">#{r.loanId}</td>
                <td className="px-3 py-1.5 text-right font-semibold tabular-nums" style={{ color: TEXT.bad }}>{r.dpd}</td>
                <td className="px-3 py-1.5 text-right font-semibold tabular-nums">{paiseToINR(r.outstandingPaise)}</td>
                <td className="px-3 py-1.5">{r.officerName ?? <span className="text-muted">Unallocated</span>}</td>
                <td className="px-3 py-1.5 text-muted">{r.lastContactOn ? fmtDayLong(r.lastContactOn) : "Never"}</td>
                <td className="px-3 py-1.5 text-ink">{r.reason}</td>
                <td className="px-3 py-1.5 text-right">
                  <Link href={`/staff/collections?open=${r.loanId}&tab=collections`} className="btn btn-sm btn-outline">
                    Open
                  </Link>
                </td>
              </tr>
            ))}
          </tbody>
        </table>
      </div>
    </ChartCard>
  );
}
