"use client";

import * as React from "react";
import { useRouter } from "next/navigation";
import { useQuery } from "@tanstack/react-query";
import { MapPin, Loader2, Navigation } from "lucide-react";
import { Reassurance } from "@/components/borrower/reassurance";
import { StepResultBanner } from "@/components/borrower/step-result-banner";
import { saveProfileSlice } from "@/lib/onboarding";
import { useOffer, completeOfferStep, nextOfferRoute, prevOfferRoute } from "@/lib/offer";
import { CommAddressForm } from "@/components/borrower/comm-address-form";
import { borrowerApi, verificationApi, type StepResult } from "@/lib/api/applications";
import { formatApiError } from "@/lib/api/errors";

/**
 * Screen 7: geo address verification. Geo tagging is mandatory — there is no typed-address fallback;
 * a borrower who blocks location stays here until they allow it. The backend refuses a request without
 * coordinates (LOCATION_REQUIRED).
 *
 * Below the geolocation sits the structured communication address (V114). The step advances once the
 * location is captured AND the address is saved — or already on file, or the borrower skips after a failed
 * save (a backend hiccup never traps them; the dashboard card asks again later). The server-side journey
 * step is untouched: it still keys on the geo ADDRESS check alone.
 */
export default function LoanAddressPage() {
  const router = useRouter();
  const { appId } = useOffer();
  const [busy, setBusy] = React.useState(false);
  const [result, setResult] = React.useState<StepResult | null>(null);
  const [error, setError] = React.useState<string>();
  const [geoDone, setGeoDone] = React.useState(false);
  const [addrSaved, setAddrSaved] = React.useState(false);
  const [saveFailed, setSaveFailed] = React.useState(false);
  const [skipped, setSkipped] = React.useState(false);
  const advanced = React.useRef(false);

  // What is already on the profile (a reborrow carries the address over). A failed read fails open.
  const profileQ = useQuery({
    queryKey: ["live-profile", appId],
    queryFn: () => borrowerApi.getProfile(appId as number),
    enabled: appId != null,
    retry: false,
  });
  const p = profileQ.data;
  const addressOk = addrSaved || skipped || !!p?.commHouseNo || profileQ.isError;
  const geoResolved = result?.derived as Record<string, unknown> | undefined;
  const str = (v: unknown) => (typeof v === "string" && v ? v : null);

  React.useEffect(() => {
    if (appId == null || !geoDone || !addressOk || profileQ.isLoading || advanced.current) return;
    advanced.current = true;
    void completeOfferStep(appId, "OFFER_ADDRESS", router, nextOfferRoute("address"));
  }, [appId, geoDone, addressOk, profileQ.isLoading, router]);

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
        setGeoDone(true);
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

        <div className="mt-6">
          <h3 className="font-serif text-lg text-navy">Your full address</h3>
          <p className="mb-3 text-sm text-muted">
            {geoDone && !addressOk
              ? "Location captured. Add your house number and PIN code to continue."
              : "This is the address we will use to write to you. House number and PIN code are required."}
          </p>
          <CommAddressForm
            initial={{
              houseNo: p?.commHouseNo, building: p?.commBuilding, street: p?.commStreet, landmark: p?.commLandmark,
              city: p?.commCity, district: p?.commDistrict ?? str(geoResolved?.district),
              state: p?.commState ?? str(geoResolved?.state), pincode: p?.commPincode ?? str(geoResolved?.pincode),
            }}
            onSave={(a) => borrowerApi.saveCommAddress(a)}
            onSaved={() => { setSaveFailed(false); setAddrSaved(true); }}
            onSaveFailed={() => setSaveFailed(true)}
            submitLabel={geoDone ? "Save address and continue" : "Save address"}
          />
          {saveFailed && geoDone && !addrSaved ? (
            <button type="button" onClick={() => setSkipped(true)} className="btn btn-outline btn-sm mt-3">
              Skip for now
            </button>
          ) : null}
        </div>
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
