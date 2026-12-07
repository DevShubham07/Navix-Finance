"use client";

import * as React from "react";
import { useRouter } from "next/navigation";
import { useQuery } from "@tanstack/react-query";
import { LoanProductCard } from "@/components/borrower/loan-product-card";
import { beginPaydayIntake, useOnboarding } from "@/lib/onboarding";
import { fetchBorrowerSession } from "@/lib/api/live-journey";
import { partnerLoansApi } from "@/lib/api/applications";
import { formatApiError } from "@/lib/api/errors";
import { LOAN_PRODUCTS } from "@/lib/partner-loans";

/** Shown once, after OTP, to a borrower with no application yet. Payday continues today's intake. */
export default function SignupChoosePage() {
  const router = useRouter();
  const { mounted, draft, setAppId } = useOnboarding();
  const [busy, setBusy] = React.useState(false);
  const [error, setError] = React.useState<string>();
  // A failed availability call means "not available": the options show Coming soon rather than erroring.
  const avail = useQuery({
    queryKey: ["partner-loans-availability"],
    queryFn: partnerLoansApi.availability,
    retry: false,
  });
  const available = avail.data?.available === true;

  async function payday() {
    setBusy(true);
    setError(undefined);
    try {
      const session = await fetchBorrowerSession();
      if (!session) {
        router.replace("/signup/start");
        return;
      }
      await beginPaydayIntake(session, draft, setAppId, router);
    } catch (e) {
      setError(formatApiError(e, "Something went wrong, please try again."));
      setBusy(false);
    }
  }

  return (
    <div>
      <p className="lead mb-1">What are you looking for?</p>
      <p className="mb-5 text-sm text-muted">
        Hover or tap the ⓘ on a card to read more. Business and personal loans are offered by partner lenders.
      </p>
      <div className="grid gap-4 md:grid-cols-3">
        {LOAN_PRODUCTS.map((p) => (
          <LoanProductCard
            key={p.id}
            product={p}
            selected={mounted && draft.product === p.id.toLowerCase()}
            comingSoon={p.partner && !available}
            busy={busy && !p.partner}
            actionLabel={p.partner ? "Continue" : "Continue with payday loan"}
            onPick={() =>
              p.partner ? router.push(`/partner-loans/consent?product=${p.id.toLowerCase()}&source=signup`) : void payday()
            }
          />
        ))}
      </div>
      {error ? <p className="mt-3 text-sm text-error-600">{error}</p> : null}
    </div>
  );
}
