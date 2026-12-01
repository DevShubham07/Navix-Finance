"use client";

import * as React from "react";
import { useMutation, useQuery, useQueryClient } from "@tanstack/react-query";
import { ShieldCheck, Loader2, CheckCircle2 } from "lucide-react";
import { Input } from "@/components/ui";
import { CommAddressForm } from "@/components/borrower/comm-address-form";
import { borrowerApi } from "@/lib/api/applications";
import { formatApiError } from "@/lib/api/errors";
import { formatAadhaar, isValidAadhaar, maskAadhaar, normalizeAadhaar } from "@/lib/aadhaar";

export const PROFILE_COMPLETION_KEY = ["profile-completion"] as const;

/**
 * "Complete your profile" for borrowers who predate the Aadhaar number (V75) or the structured address
 * (V114). Renders nothing unless the server says something is missing, and nothing at all if the status call
 * fails: this card must never stand between a borrower and their dashboard. The Aadhaar number is typed once
 * and never shown again (only the masked form); the server answers the same whatever it compared it with.
 */
export function ProfileCompletionCard({
  onCompleted,
  intro,
  aadhaarOnly = false,
}: {
  onCompleted?: () => void;
  intro?: string;
  /** Profile page: the address has its own editor there, so the card only asks for the Aadhaar number. */
  aadhaarOnly?: boolean;
}) {
  const qc = useQueryClient();
  const q = useQuery({
    queryKey: PROFILE_COMPLETION_KEY,
    queryFn: () => borrowerApi.profileCompletion(),
    retry: false,
    refetchOnWindowFocus: false,
  });
  const [aadhaar, setAadhaar] = React.useState("");
  const [touched, setTouched] = React.useState(false);
  const [savedMask, setSavedMask] = React.useState<string | null>(null);
  const [changed, setChanged] = React.useState(false);

  const save = useMutation({
    mutationFn: (digits: string) => borrowerApi.completeAadhaar(digits),
    onSuccess: async (_r, digits) => {
      setSavedMask(maskAadhaar(digits));
      setAadhaar("");
      setChanged(true);
      await qc.invalidateQueries({ queryKey: PROFILE_COMPLETION_KEY });
    },
  });

  const s = q.data;
  const missing = !!s && (s.aadhaarMissing || (!aadhaarOnly && s.addressMissing));
  React.useEffect(() => {
    if (changed && s && !missing) onCompleted?.();
  }, [changed, s, missing, onCompleted]);

  if (!s || (!missing && !savedMask)) return null;
  if (!missing) {
    return (
      <p className="mb-6 flex items-center gap-1.5 text-sm text-success-700">
        <CheckCircle2 size={16} /> Thanks, your profile is complete.
      </p>
    );
  }

  const aadhaarErr = touched && !isValidAadhaar(aadhaar) ? "Enter a valid 12-digit Aadhaar number" : undefined;
  const submitAadhaar = (e: React.FormEvent) => {
    e.preventDefault();
    setTouched(true);
    if (isValidAadhaar(aadhaar)) save.mutate(normalizeAadhaar(aadhaar));
  };

  return (
    <section className="mb-6 rounded border border-gold-soft bg-gold-50/50 p-5 shadow-sm" aria-label="Complete your profile">
      <h2 className="mb-1 flex items-center gap-2 text-base font-semibold text-navy">
        <ShieldCheck size={18} /> Complete your profile
      </h2>
      <p className="mb-4 text-sm text-muted">
        {intro ?? "We need a couple of details for your records. It takes a minute."}
      </p>

      {s.aadhaarMissing ? (
        <form onSubmit={submitAadhaar} className="mb-5" noValidate>
          <Input label="Aadhaar number" required inputMode="numeric" autoComplete="off" value={formatAadhaar(aadhaar)}
            onChange={(e) => setAadhaar(normalizeAadhaar(e.target.value))} error={aadhaarErr}
            helperText="As printed on your Aadhaar card. We never show it back." className="!mb-0" />
          {save.error ? (
            <p role="alert" className="mt-2 text-sm text-error-600">
              {formatApiError(save.error, "Could not save your Aadhaar number, please try again.")}
            </p>
          ) : null}
          <button type="submit" disabled={save.isPending} className="btn btn-navy mt-3 disabled:opacity-50">
            {save.isPending ? <Loader2 size={16} className="animate-spin" /> : null} Save Aadhaar
          </button>
        </form>
      ) : savedMask ? (
        <p className="mb-5 flex items-center gap-1.5 text-sm text-success-700">
          <CheckCircle2 size={16} /> Aadhaar saved ({savedMask})
        </p>
      ) : null}

      {s.addressMissing && !aadhaarOnly ? (
        <div>
          <h3 className="mb-2 text-sm font-semibold text-ink">Your current address</h3>
          <CommAddressForm
            initial={s.prefill ? {
              street: s.prefill.addressLine, landmark: s.prefill.landmark, city: s.prefill.city,
              district: s.prefill.district, state: s.prefill.state, pincode: s.prefill.pincode,
            } : null}
            onSave={(a) => borrowerApi.saveCommAddress(a)}
            onSaved={() => {
              setChanged(true);
              void qc.invalidateQueries({ queryKey: PROFILE_COMPLETION_KEY });
            }}
          />
        </div>
      ) : null}
    </section>
  );
}
