"use client";

import * as React from "react";
import { InfoTooltip } from "@/components/ui/tooltip";
import type { LoanProductCopy } from "@/lib/partner-loans";
import { cn } from "@/lib/utils";

/**
 * One product card: title, one-liner, an ⓘ with the longer description (hover, focus or tap), and a button.
 * A partner product that is not yet available shows "Coming soon" and a disabled button, never a link.
 */
export function LoanProductCard({
  product,
  comingSoon,
  selected,
  busy,
  actionLabel,
  onPick,
}: {
  product: LoanProductCopy;
  /** Partner product that cannot be started yet (flag off / not allowlisted). */
  comingSoon?: boolean;
  selected?: boolean;
  busy?: boolean;
  actionLabel: string;
  onPick: () => void;
}) {
  return (
    <div
      className={cn(
        "flex flex-col rounded border bg-white p-5 shadow-sm",
        selected ? "border-gold ring-1 ring-gold" : "border-line",
      )}
    >
      <div className="flex items-start justify-between gap-2">
        <h3 className="m-0 flex items-center gap-1.5 text-base text-navy">
          {product.title}
          <InfoTooltip content={product.details} label={`About the ${product.title.toLowerCase()}`} />
        </h3>
        {comingSoon ? (
          <span className="rounded-full bg-grey-100 px-2 py-0.5 text-[11px] font-semibold text-muted">Coming soon</span>
        ) : null}
      </div>
      <p className="mt-2 flex-1 text-sm text-muted">{product.oneLiner}</p>
      {product.partner ? (
        <p className="mt-2 text-[11px] text-muted">Via partner lenders on Aurix (Knight Fintech Private Limited)</p>
      ) : null}
      <button
        type="button"
        className="btn btn-navy mt-4 w-full"
        disabled={comingSoon || busy}
        onClick={onPick}
      >
        {busy ? "Please wait…" : actionLabel}
      </button>
    </div>
  );
}
