"use client";

import * as React from "react";
import { useRouter } from "next/navigation";
import { Fingerprint } from "lucide-react";
import { Input } from "@/components/ui";
import { WizardActions } from "@/components/borrower/wizard-actions";
import { Reassurance } from "@/components/borrower/reassurance";
import { useOffer, completeOfferStep, nextOfferRoute, prevOfferRoute } from "@/lib/offer";
import { ApplicationApiError, verificationApi } from "@/lib/api/applications";
import { formatApiError } from "@/lib/api/errors";
import { formatAadhaar, isValidAadhaar, normalizeAadhaar } from "@/lib/aadhaar";

/**
 * Offer-journey Aadhaar number (OFFER_AADHAAR) — only listed for a file with no number on it, i.e. a
 * reborrow. Mandatory: `JourneyService` holds the borrower here. The backend compares it with the
 * number on their earlier loan; a mismatch rejects the application (the reason stays staff-only).
 */
export default function LoanAadhaarPage() {
  const router = useRouter();
  const { appId } = useOffer();
  const [digits, setDigits] = React.useState("");
  const [touched, setTouched] = React.useState(false);
  const [busy, setBusy] = React.useState(false);
  const [error, setError] = React.useState<string>();

  const numberOk = isValidAadhaar(digits);
  const next = () => nextOfferRoute("aadhaar");

  const submit = async (e: React.FormEvent) => {
    e.preventDefault();
    if (!numberOk) {
      setTouched(true);
      return;
    }
    if (appId == null) return;
    setBusy(true);
    setError(undefined);
    try {
      const r = await verificationApi.aadhaarNumber(appId, digits);
      if (r.derived?.applicationRejected) {
        router.replace("/application-rejected");
        return;
      }
      await completeOfferStep(appId, "OFFER_AADHAAR", router, next());
    } catch (err) {
      // Already on file (a second tab, a reload after saving): nothing to redo, just move on.
      if (err instanceof ApplicationApiError && err.code === "AADHAAR_LOCKED") {
        await completeOfferStep(appId, "OFFER_AADHAAR", router, next());
        return;
      }
      setError(formatApiError(err, "Could not save your Aadhaar number — please try again."));
      setBusy(false);
    }
  };

  return (
    <form onSubmit={submit} noValidate>
      <div className="form-card">
        <p className="lead mb-4">Enter your Aadhaar number exactly as printed on your card.</p>
        <Input
          label="Aadhaar number"
          required
          inputMode="numeric"
          autoComplete="off"
          value={formatAadhaar(digits)}
          onChange={(e) => {
            setDigits(normalizeAadhaar(e.target.value));
            setError(undefined);
          }}
          placeholder="1234 5678 9012"
          maxLength={14}
          leftIcon={<Fingerprint size={16} />}
          disabled={busy}
          error={
            touched && !numberOk
              ? digits.length === 12
                ? "That doesn't look like a valid Aadhaar number — please check it against your card."
                : "Enter your 12-digit Aadhaar number."
              : undefined
          }
          helperText="12 digits. It must match the Aadhaar on your earlier DhanBoost loan."
        />
        {error ? <p role="alert" className="mt-3 text-sm text-error-600">{error}</p> : null}
      </div>
      <WizardActions backHref={prevOfferRoute("aadhaar")} submit loading={busy} disabled={busy} />
      <Reassurance />
    </form>
  );
}
