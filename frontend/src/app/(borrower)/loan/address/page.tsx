"use client";

import * as React from "react";
import { useRouter } from "next/navigation";
import { MapPin, Loader2, Navigation } from "lucide-react";
import { Reassurance } from "@/components/borrower/reassurance";
import { StepResultBanner } from "@/components/borrower/step-result-banner";
import { saveProfileSlice } from "@/lib/onboarding";
import { useOffer, completeOfferStep, nextOfferRoute, prevOfferRoute } from "@/lib/offer";
import { verificationApi, type StepResult } from "@/lib/api/applications";
import { formatApiError } from "@/lib/api/errors";

/**
 * Screen 7: geo address verification. Geo tagging is mandatory — there is no typed-address fallback;
 * a borrower who blocks location stays here until they allow it. The backend refuses a request without
 * coordinates (LOCATION_REQUIRED).
 */
export default function LoanAddressPage() {
  const router = useRouter();
  const { appId } = useOffer();
  const [busy, setBusy] = React.useState(false);
  const [result, setResult] = React.useState<StepResult | null>(null);
  const [error, setError] = React.useState<string>();

  const verifyCoords = async (latitude: number, longitude: number) => {
    if (appId == null) return;
    setBusy(true);
    setError(undefined);
    try {
      const r = await verificationApi.address(appId, { latitude, longitude });
      // Blocked-pin-code BRE rule: the backend has already rejected the file; the reason stays staff-only.
      if (r.derived?.applicationRejected) {
        router.replace("/application-rejected");
        return;
      }
      setResult(r);
      const resolved = typeof r.derived?.address === "string" ? (r.derived.address as string) : undefined;
      if (resolved) await saveProfileSlice(appId, { address: resolved });
      // Never blocks once the location is captured: an unresolved address is REVIEW for staff
      // (revamp.md decision 11), and the coordinates themselves are on the check.
      if (r.status === "PASS" || r.status === "REVIEW") {
        void completeOfferStep(appId, "OFFER_ADDRESS", router, nextOfferRoute("address"));
      }
    } catch (err) {
      setError(formatApiError(err, "Could not verify your location — please try again."));
    } finally {
      setBusy(false);
    }
  };

  const useMyLocation = () => {
    setError(undefined);
    if (typeof navigator === "undefined" || !navigator.geolocation) {
      setError("Location isn't available in this browser. Please open this page on your phone with location turned on.");
      return;
    }
    setBusy(true);
    navigator.geolocation.getCurrentPosition(
      (pos) => { void verifyCoords(pos.coords.latitude, pos.coords.longitude); },
      (err) => {
        setBusy(false);
        setError(
          err.code === err.PERMISSION_DENIED
            ? "Location permission is blocked. Allow location for this site in your browser settings, then tap the button again."
            : err.code === err.TIMEOUT
              ? "Getting your location took too long. Make sure location (GPS) is on, then try again."
              : "We couldn't access your location. Turn on location (GPS) and try again.",
        );
      },
      { enableHighAccuracy: true, timeout: 15_000, maximumAge: 0 },
    );
  };

  const back = prevOfferRoute("address");

  return (
    <div>
      <div className="form-card">
        <p className="lead mb-5">
          Confirm where you currently live. Sharing your live location is required to continue. We only
          use it to verify your address, never to track you.
        </p>
        <div className="rounded border border-line bg-grey-100 p-7 text-center">
          <span className="mx-auto mb-3 grid h-14 w-14 place-items-center rounded-full bg-navy-tint text-navy">
            <MapPin size={28} />
          </span>
          <h3 className="font-serif text-lg text-navy">Verify your current address</h3>
          <p className="mx-auto mb-5 max-w-sm text-sm text-muted">
            We&apos;ll match your live location to your address records.
          </p>
          <button type="button" onClick={useMyLocation} disabled={busy} className="btn btn-navy">
            {busy ? <Loader2 size={16} className="animate-spin" /> : <Navigation size={16} />}
            {busy ? "Getting your location…" : error ? "Try again" : "Use my current location"}
          </button>
        </div>
        <StepResultBanner result={result} />
        {error ? <p role="alert" className="mt-3 text-sm text-error-600">{error}</p> : null}
      </div>
      {back ? (
        <div className="mt-8">
          <a href={back} className="btn btn-outline btn-sm">Back</a>
        </div>
      ) : null}
      <Reassurance />
    </div>
  );
}
