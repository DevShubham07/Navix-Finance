"use client";

import * as React from "react";
import { Suspense } from "react";
import { useRouter, useSearchParams } from "next/navigation";
import { Loader2 } from "lucide-react";
import { AccountAggregatorStep } from "@/components/borrower/account-aggregator-step";
import { useBorrowerSession } from "@/lib/api/live-journey";

/**
 * Standalone Account Aggregator page — where the "Send link to customer" link from Customer 360 lands
 * (`/login?next=/bank-connect?appId=N`). Works at any stage of the file, unlike the intake / offer
 * steps, which their journey guards only show at one point. Ownership is checked server-side on every
 * AA call. Deliberately outside /signup and /loan so neither journey guard redirects off it.
 */
function BankConnectInner() {
  const router = useRouter();
  const params = useSearchParams();
  const session = useBorrowerSession();
  const raw = Number(params.get("appId"));
  const appId = Number.isFinite(raw) && raw > 0 ? raw : null;
  // then=payout: sent here from the disbursal-account step, which needs the connection to pay out.
  const toPayout = params.get("then") === "payout";

  React.useEffect(() => {
    if (session.isLoading || session.data) return;
    const here = `/bank-connect${appId != null ? `?appId=${appId}${toPayout ? "&then=payout" : ""}` : ""}`;
    router.replace(`/login?next=${encodeURIComponent(here)}`);
  }, [session.isLoading, session.data, appId, toPayout, router]);

  if (session.isLoading || !session.data) {
    return (
      <div className="container max-w-content py-16 text-center">
        <Loader2 size={28} className="mx-auto animate-spin text-navy" />
      </div>
    );
  }
  if (appId == null) {
    return (
      <div className="container max-w-content py-10">
        <div className="form-card text-sm text-ink">This link is incomplete. Please open the link from your email again.</div>
      </div>
    );
  }
  return (
    <div className="container max-w-content py-10">
      <AccountAggregatorStep mode="standalone" appId={appId} onDone={() => router.push(toPayout ? "/loan/disbursal-account" : "/dashboard")} />
    </div>
  );
}

export default function BankConnectPage() {
  return (
    <Suspense
      fallback={
        <div className="container max-w-content py-16 text-center">
          <Loader2 size={28} className="mx-auto animate-spin text-navy" />
        </div>
      }
    >
      <BankConnectInner />
    </Suspense>
  );
}
