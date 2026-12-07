"use client";

import * as React from "react";
import Link from "next/link";
import { Suspense } from "react";
import { useRouter, useSearchParams } from "next/navigation";
import { ApplicationApiError, partnerLoansApi, type PartnerSource } from "@/lib/api/applications";
import { KFT_CONSENT_PARAGRAPHS, KFT_CONSENT_VERSION, LOAN_PRODUCTS, productFromParam } from "@/lib/partner-loans";

function ConsentInner() {
  const router = useRouter();
  const sp = useSearchParams();
  const pid = productFromParam(sp.get("product"));
  const product = LOAN_PRODUCTS.find((p) => p.id === pid && p.partner);
  const source: PartnerSource = sp.get("source") === "dashboard" ? "DASHBOARD" : "SIGNUP";
  const backHref = source === "DASHBOARD" ? "/partner-loans" : "/signup/choose";
  const [agreed, setAgreed] = React.useState(false);
  const [busy, setBusy] = React.useState(false);
  const [error, setError] = React.useState<string>();

  if (!product || (product.id !== "BUSINESS" && product.id !== "PERSONAL")) {
    return (
      <div className="container max-w-content py-10">
        <p className="text-sm text-muted">Choose a loan option first.</p>
        <Link href={backHref} className="btn btn-outline mt-3">Back</Link>
      </div>
    );
  }

  async function go() {
    if (!product || (product.id !== "BUSINESS" && product.id !== "PERSONAL")) return;
    setBusy(true);
    setError(undefined);
    try {
      const { url } = await partnerLoansApi.handover({
        product: product.id,
        source,
        consentVersion: KFT_CONSENT_VERSION,
        consentGiven: true,
      });
      window.location.assign(url);
    } catch (e) {
      const code = e instanceof ApplicationApiError ? e.code : "";
      setError(
        code === "PARTNER_UNAVAILABLE"
          ? "Our partner is not reachable right now, please try again in a few minutes."
          : code === "PARTNER_NOT_AVAILABLE"
            ? "This option is not available for you yet."
            : "Something went wrong, please try again.",
      );
      setBusy(false);
    }
  }

  return (
    <div className="container max-w-content py-10">
      <h1 className="mb-1">{product.title}</h1>
      <p className="mb-5 text-sm text-muted">{product.oneLiner} {product.details}</p>

      <div className="form-card">
        <p className="mb-2 text-sm font-semibold text-navy">Your consent</p>
        <div className="space-y-2 text-sm text-ink">
          {KFT_CONSENT_PARAGRAPHS.map((t) => <p key={t}>{t}</p>)}
          <p>
            By proceeding, I confirm that I agree to the Privacy Policy and Terms &amp; Conditions of Aurix Partner, a
            platform owned and operated by Knight Fintech Private Limited and the{" "}
            <Link href="/privacy" target="_blank" className="arrow-link">Privacy Policy</Link> and{" "}
            <Link href="/terms" target="_blank" className="arrow-link">Terms &amp; Conditions</Link> of NAVIX Finance
            Private Limited (DhanBoost).
          </p>
        </div>
        <label className="checkbox mt-4">
          <input type="checkbox" checked={agreed} onChange={(e) => setAgreed(e.target.checked)} />
          <span>I have read and agree to the above.</span>
        </label>
        {error ? <p className="mt-3 text-sm text-error-600">{error}</p> : null}
      </div>

      <div className="mt-5 flex items-center justify-between gap-3">
        <button type="button" className="btn btn-outline" disabled={busy} onClick={() => router.push(backHref)}>
          Back
        </button>
        <button type="button" className="btn btn-navy" disabled={!agreed || busy} onClick={() => void go()}>
          {busy ? "Taking you to Aurix…" : "Continue"}
        </button>
      </div>
    </div>
  );
}

export default function PartnerConsentPage() {
  return (
    <Suspense fallback={null}>
      <ConsentInner />
    </Suspense>
  );
}
