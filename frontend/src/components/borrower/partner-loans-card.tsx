"use client";

import Link from "next/link";
import { useQuery } from "@tanstack/react-query";
import { Briefcase } from "lucide-react";
import { partnerLoansApi } from "@/lib/api/applications";

/** Dashboard entry to business / personal loans from partner lenders on Aurix. "Coming soon" until available. */
export function PartnerLoansCard() {
  const q = useQuery({ queryKey: ["partner-loans-availability"], queryFn: partnerLoansApi.availability, retry: false });
  const available = q.data?.available === true;
  return (
    <div className="rounded border border-line bg-white p-5 shadow-sm">
      <div className="mb-1 flex items-center justify-between gap-2 text-sm font-semibold text-navy">
        <span className="flex items-center gap-2"><Briefcase size={16} /> More loan options</span>
        {!available ? (
          <span className="rounded-full bg-grey-100 px-2 py-0.5 text-[11px] font-semibold text-muted">Coming soon</span>
        ) : null}
      </div>
      <p className="mb-3 text-xs text-muted">
        Business and personal loans from partner lenders on Aurix (Knight Fintech Private Limited). The lender
        decides approval, pricing and disbursal.
      </p>
      {available ? (
        <Link href="/partner-loans" className="text-sm font-semibold text-gold-dark hover:underline">
          See options
        </Link>
      ) : null}
    </div>
  );
}
