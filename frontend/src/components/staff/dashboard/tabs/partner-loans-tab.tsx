"use client";

import * as React from "react";
import Link from "next/link";
import { Bar, BarChart, CartesianGrid, Legend, ResponsiveContainer, Tooltip, XAxis, YAxis } from "recharts";
import { AlertTriangle, ArrowUpRight, Send, Users, X, type LucideIcon } from "lucide-react";
import {
  Drawer,
  DrawerBody,
  DrawerHeader,
  DrawerTitle,
  EmptyState,
} from "@/components/ui";
import {
  dashboardApi,
  type DashTone,
  type PartnerLoanRecord,
  type PartnerProduct,
} from "@/lib/api/applications";
import { formatDateTime } from "@/lib/utils";
import { ChartCard } from "../chart-card";
import { AXIS_TICK, CURSOR, GRID_STROKE } from "../chart-parts";
import { ChartTooltip } from "../chart-tooltip";
import { CARD_HIGHLIGHT, TEXT, TONE_SOLID, gradientCss } from "../colors";
import { fmtDay, nf } from "../fmt";
import type { DashTabProps } from "../tab-props";
import { Segmented, chartBox } from "../ui-bits";
import { useDashQuery } from "../use-dash-query";

type Category = "ALL" | PartnerProduct;
type Filter = "ALL" | "UNIQUE" | "SENT" | "FAILED" | "SIGNUP" | "DASHBOARD";

const isoDay = (d: Date) => d.toISOString().slice(0, 10);
const daysAgo = (n: number) => isoDay(new Date(Date.now() - n * 86_400_000));

const FILTER_TITLE: Record<Filter, string> = {
  ALL: "All handovers",
  UNIQUE: "Unique customers",
  SENT: "Sent to Aurix",
  FAILED: "Failed handovers",
  SIGNUP: "From signup",
  DASHBOARD: "From dashboard",
};

/** The rows a clicked card stands for; UNIQUE keeps each customer's newest row (records are newest first). */
function rowsFor(records: PartnerLoanRecord[], f: Filter): PartnerLoanRecord[] {
  switch (f) {
    case "UNIQUE": {
      const seen = new Set<number>();
      return records.filter((r) => (seen.has(r.customerId) ? false : (seen.add(r.customerId), true)));
    }
    case "SENT":
    case "FAILED":
      return records.filter((r) => r.status === f);
    case "SIGNUP":
    case "DASHBOARD":
      return records.filter((r) => r.source === f);
    default:
      return records;
  }
}

const split = (rows: PartnerLoanRecord[]) => ({
  business: rows.filter((r) => r.product === "BUSINESS").length,
  personal: rows.filter((r) => r.product === "PERSONAL").length,
});

/** Admin tab: handovers of borrowers to partner lenders on Aurix (Knight Fintech). Our side only. */
export function PartnerLoansTab({ params }: DashTabProps) {
  const [category, setCategory] = React.useState<Category>("ALL");
  const [from, setFrom] = React.useState(() => daysAgo(30));
  const [to, setTo] = React.useState(() => isoDay(new Date()));
  const [filter, setFilter] = React.useState<Filter | null>(null);

  const q = useDashQuery("partner-loans", params, [category, from, to], () =>
    dashboardApi.partnerLoans({ product: category, from, to }),
  );
  const d = q.data;
  const records = React.useMemo(() => d?.records ?? [], [d]);
  const capped = d != null && d.totals.handovers > records.length;

  const cards: { f: Filter; title: string; value: number; tone: DashTone; icon: LucideIcon; sub: string }[] = d
    ? [
        { f: "ALL", title: "Handovers", value: d.totals.handovers, tone: "navy", icon: Send, sub: "Customers sent towards Aurix" },
        { f: "UNIQUE", title: "Unique customers", value: d.totals.uniqueCustomers, tone: "emerald", icon: Users, sub: "Distinct customers" },
        { f: "SENT", title: "Sent to Aurix", value: d.totals.sent, tone: "teal", icon: ArrowUpRight, sub: "Redirect issued" },
        { f: "FAILED", title: "Failed", value: d.totals.failed, tone: "red", icon: AlertTriangle, sub: "Partner call failed" },
      ]
    : [];

  const hoverLines = (f: Filter): [string, string][] => {
    if (!d) return [];
    if (f === "ALL" || f === "SENT" || f === "FAILED") {
      const key = f === "ALL" ? "handovers" : f === "SENT" ? "sent" : "failed";
      return [
        ["Business", nf(d.byProduct.BUSINESS[key])],
        ["Personal", nf(d.byProduct.PERSONAL[key])],
      ];
    }
    const s = split(rowsFor(records, f));
    return [["Business", nf(s.business)], ["Personal", nf(s.personal)]];
  };

  return (
    <div className="space-y-5">
      <div className="flex flex-wrap items-center gap-3">
        <Segmented<Category>
          label="Loan category"
          value={category}
          onChange={setCategory}
          options={[["ALL", "All"], ["PERSONAL", "Personal loan"], ["BUSINESS", "Business loan"]]}
        />
        <label className="flex items-center gap-1.5 text-xs text-muted">
          From
          <input type="date" value={from} max={to} onChange={(e) => e.target.value && setFrom(e.target.value)} className="rounded border border-line px-2 py-1 text-xs" />
        </label>
        <label className="flex items-center gap-1.5 text-xs text-muted">
          To
          <input type="date" value={to} min={from} onChange={(e) => e.target.value && setTo(e.target.value)} className="rounded border border-line px-2 py-1 text-xs" />
        </label>
      </div>

      <div className="grid gap-4 sm:grid-cols-2 xl:grid-cols-5">
        {cards.map((c) => (
          <PartnerKpi
            key={c.f}
            title={c.title}
            value={c.value}
            tone={c.tone}
            icon={c.icon}
            sub={c.sub}
            lines={hoverLines(c.f)}
            onOpen={() => setFilter(c.f)}
          />
        ))}
        {d && (
          <div
            className="relative flex flex-col overflow-hidden rounded-xl p-4 text-white shadow-md"
            style={{ backgroundImage: gradientCss("violet") }}
          >
            <span aria-hidden className="pointer-events-none absolute -right-10 -top-10 h-36 w-36 rounded-full" style={{ background: CARD_HIGHLIGHT }} />
            <span className="relative text-xs font-semibold uppercase tracking-wide text-white/90">Signup vs dashboard</span>
            <span className="relative mt-3 grid grid-cols-2 gap-2">
              {(["SIGNUP", "DASHBOARD"] as const).map((s) => {
                const rows = rowsFor(records, s);
                const sp = split(rows);
                return (
                  <button
                    key={s}
                    type="button"
                    onClick={() => setFilter(s)}
                    title={`Business ${sp.business} · Personal ${sp.personal}`}
                    aria-label={`${FILTER_TITLE[s]}: ${d.bySource[s]}. Business ${sp.business}, personal ${sp.personal}. Open the records.`}
                    className="rounded-lg bg-white/15 p-2 text-left transition hover:bg-white/25 focus:outline-none focus-visible:ring-2 focus-visible:ring-white/70"
                  >
                    <span className="block text-[11px] text-white/80">{s === "SIGNUP" ? "From signup" : "From dashboard"}</span>
                    <span className="font-serif text-2xl font-bold tabular-nums">{nf(d.bySource[s])}</span>
                    <span className="block text-[10px] text-white/70">B {sp.business} · P {sp.personal}</span>
                  </button>
                );
              })}
            </span>
          </div>
        )}
      </div>

      <ChartCard
        title="Handovers per day"
        subtitle="Business, personal and failed, per day"
        info="Each bar is one calendar day (IST) in the range. Hover for the exact counts. Failed are handovers where Aurix could not be reached."
        accent={TONE_SOLID.teal}
        loading={q.isLoading}
        error={q.error}
        onRetry={() => void q.refetch()}
        empty={!q.isLoading && !!d && d.daily.every((r) => r.business + r.personal + r.failed === 0)}
        emptyTitle="No handovers in this period"
      >
        <div className={chartBox}>
          <ResponsiveContainer width="100%" height="100%">
            <BarChart data={d?.daily ?? []} margin={{ top: 8, right: 8, left: 0, bottom: 0 }}>
              <CartesianGrid stroke={GRID_STROKE} vertical={false} />
              <XAxis dataKey="date" tick={AXIS_TICK} tickFormatter={fmtDay} minTickGap={16} />
              <YAxis tick={AXIS_TICK} width={32} allowDecimals={false} />
              <Tooltip
                cursor={CURSOR}
                content={<ChartTooltip labels={{ business: "Business", personal: "Personal", failed: "Failed" }} />}
              />
              <Legend iconType="circle" iconSize={8} wrapperStyle={{ fontSize: 11, color: TEXT.axis }} />
              <Bar isAnimationActive={false} stackId="a" dataKey="business" name="Business" fill={TONE_SOLID.royal} />
              <Bar isAnimationActive={false} stackId="a" dataKey="personal" name="Personal" fill={TONE_SOLID.emerald} />
              <Bar isAnimationActive={false} stackId="a" dataKey="failed" name="Failed" fill={TONE_SOLID.red} radius={[4, 4, 0, 0]} />
            </BarChart>
          </ResponsiveContainer>
        </div>
      </ChartCard>

      <ChartCard
        title="Records"
        subtitle={capped ? `Newest ${records.length} of ${nf(d?.totals.handovers)}` : undefined}
        loading={q.isLoading}
        empty={!q.isLoading && records.length === 0}
        emptyTitle="No handovers in this period"
      >
        <RecordsTable rows={records} />
      </ChartCard>

      <Drawer open={filter != null} onClose={() => setFilter(null)} aria-labelledby="partner-drawer-title" className="sm:max-w-2xl lg:max-w-4xl">
        <DrawerHeader>
          <div className="flex items-start justify-between gap-3">
            <div>
              <DrawerTitle id="partner-drawer-title">{filter ? FILTER_TITLE[filter] : ""}</DrawerTitle>
              <p className="m-0 text-xs text-muted">
                {fmtDay(from)} to {fmtDay(to)} · {category === "ALL" ? "All categories" : category === "PERSONAL" ? "Personal loan" : "Business loan"}
              </p>
            </div>
            <button type="button" onClick={() => setFilter(null)} aria-label="Close records" className="rounded p-1 text-muted hover:bg-grey-100 hover:text-ink">
              <X size={18} />
            </button>
          </div>
          {filter && (
            <p className="m-0 mt-2 rounded bg-navy-tint px-3 py-1.5 text-xs font-semibold text-navy" data-testid="partner-records-total">
              {nf(rowsFor(records, filter).length)} record{rowsFor(records, filter).length === 1 ? "" : "s"}
              {capped ? " (newest 500 only)" : ""}
            </p>
          )}
        </DrawerHeader>
        <DrawerBody>
          {filter && rowsFor(records, filter).length === 0 ? (
            <EmptyState title="No records" />
          ) : (
            filter && <RecordsTable rows={rowsFor(records, filter)} />
          )}
        </DrawerBody>
      </Drawer>
    </div>
  );
}

/** Vivid gradient card, one button; hover/focus shows the exact number and the Business/Personal split. */
function PartnerKpi({
  title, value, tone, icon: Icon, sub, lines, onOpen,
}: {
  title: string; value: number; tone: DashTone; icon: LucideIcon; sub: string; lines: [string, string][]; onOpen: () => void;
}) {
  const [hover, setHover] = React.useState(false);
  return (
    <div
      className="relative"
      onMouseEnter={() => setHover(true)}
      onMouseLeave={() => setHover(false)}
      onFocus={() => setHover(true)}
      onBlur={() => setHover(false)}
    >
      <button
        type="button"
        onClick={onOpen}
        aria-label={`${title}: ${value}. ${lines.map(([k, v]) => `${k} ${v}`).join(", ")}. Open the records behind this number.`}
        style={{ backgroundImage: gradientCss(tone) }}
        className="relative flex h-full w-full flex-col overflow-hidden rounded-xl p-4 text-left text-white shadow-md transition duration-200 hover:-translate-y-0.5 hover:shadow-xl hover:ring-2 hover:ring-white/40 focus:outline-none focus-visible:ring-2 focus-visible:ring-white/70"
      >
        <span aria-hidden className="pointer-events-none absolute -right-10 -top-10 h-36 w-36 rounded-full" style={{ background: CARD_HIGHLIGHT }} />
        <Icon aria-hidden className="pointer-events-none absolute -bottom-3 -right-2 h-24 w-24 text-white/10" />
        <span className="relative flex items-start justify-between gap-2">
          <span className="text-xs font-semibold uppercase tracking-wide text-white/90">{title}</span>
          <Icon aria-hidden size={16} className="shrink-0 text-white" />
        </span>
        <span aria-hidden className="relative mt-2 font-serif text-3xl font-bold leading-none tabular-nums">{nf(value)}</span>
        <span className="relative mt-3 text-xs text-white/80">{sub}</span>
      </button>
      {hover && (
        <div role="tooltip" className="pointer-events-none absolute inset-x-2 top-full z-30 mt-2 rounded-lg bg-navy p-3 text-xs text-white shadow-xl">
          <p className="m-0 mb-1.5 font-semibold">{title}: {value.toLocaleString("en-IN")}</p>
          <dl className="m-0 grid grid-cols-[auto_1fr] gap-x-3 gap-y-1">
            {lines.map(([k, v]) => (
              <React.Fragment key={k}>
                <dt className="text-white/70">{k}</dt>
                <dd className="m-0 text-right tabular-nums">{v}</dd>
              </React.Fragment>
            ))}
          </dl>
          <p className="m-0 mt-1.5 text-[10px] text-white/60">Click to view records</p>
        </div>
      )}
    </div>
  );
}

function RecordsTable({ rows }: { rows: PartnerLoanRecord[] }) {
  return (
    <div className="overflow-x-auto">
      <table className="staff-data-table w-full text-xs">
        <thead>
          <tr>
            {["Time", "Customer", "Mobile", "Product", "Source", "Status", "Error", "utm_code"].map((h) => (
              <th key={h} className="px-2 py-1.5 text-left">{h}</th>
            ))}
          </tr>
        </thead>
        <tbody>
          {rows.map((r) => (
            <tr key={r.id} className="border-t border-line">
              <td className="whitespace-nowrap px-2 py-1.5">{formatDateTime(r.createdAt)}</td>
              <td className="px-2 py-1.5">
                <Link href={`/staff/customers/${r.customerId}`} className="font-medium text-navy hover:underline">{r.customerId}</Link>
              </td>
              <td className="px-2 py-1.5 tabular-nums">{r.mobile}</td>
              <td className="px-2 py-1.5">{r.product === "BUSINESS" ? "Business" : "Personal"}</td>
              <td className="px-2 py-1.5">{r.source === "SIGNUP" ? "Signup" : "Dashboard"}</td>
              <td className="px-2 py-1.5">
                <span className={r.status === "SENT" ? "font-semibold text-success-700" : "font-semibold text-error-700"}>{r.status}</span>
              </td>
              <td className="px-2 py-1.5">{r.errorCode ?? "—"}</td>
              <td className="px-2 py-1.5 font-mono">{r.utmCode ?? "—"}</td>
            </tr>
          ))}
        </tbody>
      </table>
    </div>
  );
}
