"use client";

import { useRouter } from "next/navigation";
import { useQuery } from "@tanstack/react-query";
import { LoanProductCard } from "@/components/borrower/loan-product-card";
import { partnerLoansApi } from "@/lib/api/applications";
import { LOAN_PRODUCTS } from "@/lib/partner-loans";

/** More loan options: business and personal loans from partner lenders on Aurix (Knight Fintech). */
export default function PartnerLoansPage() {
  const router = useRouter();
  const avail = useQuery({ queryKey: ["partner-loans-availability"], queryFn: partnerLoansApi.availability, retry: false });
  const available = avail.data?.available === true;
  return (
    <div className="container max-w-content py-10">
      <h1 className="mb-1">More loan options</h1>
      <p className="mb-6 text-sm text-muted">
        Offered by partner lenders through Aurix, a platform of Knight Fintech Private Limited. The lender decides
        approval, pricing and disbursal.
      </p>
      <div className="grid gap-4 md:grid-cols-2">
        {LOAN_PRODUCTS.filter((p) => p.partner).map((p) => (
          <LoanProductCard
            key={p.id}
            product={p}
            comingSoon={!available}
            actionLabel="Continue"
            onPick={() => router.push(`/partner-loans/consent?product=${p.id.toLowerCase()}&source=dashboard`)}
          />
        ))}
      </div>
    </div>
  );
}
