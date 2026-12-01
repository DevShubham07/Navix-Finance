"use client";

import * as React from "react";
import { Loader2, Save } from "lucide-react";
import { Input } from "@/components/ui";
import { formatApiError } from "@/lib/api/errors";
import type { CommAddress } from "@/lib/api/applications";

const STATES = [
  "Andaman and Nicobar Islands", "Andhra Pradesh", "Arunachal Pradesh", "Assam", "Bihar", "Chandigarh",
  "Chhattisgarh", "Dadra and Nagar Haveli and Daman and Diu", "Delhi", "Goa", "Gujarat", "Haryana",
  "Himachal Pradesh", "Jammu and Kashmir", "Jharkhand", "Karnataka", "Kerala", "Ladakh", "Lakshadweep",
  "Madhya Pradesh", "Maharashtra", "Manipur", "Meghalaya", "Mizoram", "Nagaland", "Odisha", "Puducherry",
  "Punjab", "Rajasthan", "Sikkim", "Tamil Nadu", "Telangana", "Tripura", "Uttar Pradesh", "Uttarakhand",
  "West Bengal",
];

type Fields = Record<keyof CommAddress, string>;
type Initial = Partial<Record<keyof CommAddress, string | null | undefined>> | null | undefined;

const toFields = (a?: Initial): Fields => ({
  houseNo: a?.houseNo ?? "", building: a?.building ?? "", street: a?.street ?? "", landmark: a?.landmark ?? "",
  city: a?.city ?? "", district: a?.district ?? "", state: a?.state ?? "", pincode: a?.pincode ?? "",
});

export const isValidPin = (v: string) => /^[1-9]\d{5}$/.test(v.trim());

/**
 * The structured communication address (V114): house/flat no. and a 6-digit PIN are required, the rest is
 * optional. `initial` only fills fields the user has not typed in yet, so a late prefill (geolocation result,
 * DigiLocker) never overwrites their input. The save error is shown inline and the button stays live, so a
 * failed save never traps the caller; `onSaveFailed` lets a parent offer to skip.
 */
export function CommAddressForm({
  initial,
  onSave,
  onSaved,
  onSaveFailed,
  submitLabel = "Save address",
  className,
}: {
  initial?: Initial;
  onSave: (a: CommAddress) => Promise<unknown>;
  onSaved?: () => void;
  onSaveFailed?: () => void;
  submitLabel?: string;
  className?: string;
}) {
  const [f, setF] = React.useState<Fields>(() => toFields(initial));
  const [busy, setBusy] = React.useState(false);
  const [error, setError] = React.useState<string>();
  const [saved, setSaved] = React.useState(false);
  const [touched, setTouched] = React.useState(false);

  const initialKey = JSON.stringify(initial ?? null);
  React.useEffect(() => {
    const next = toFields(initial);
    setF((prev) => {
      const merged = { ...prev };
      (Object.keys(next) as (keyof Fields)[]).forEach((k) => {
        if (!prev[k].trim() && next[k]) merged[k] = next[k];
      });
      return merged;
    });
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [initialKey]);

  const set = (k: keyof Fields) => (e: React.ChangeEvent<HTMLInputElement>) => {
    setSaved(false);
    const v = k === "pincode" ? e.target.value.replace(/\D/g, "").slice(0, 6) : e.target.value;
    setF((p) => ({ ...p, [k]: v }));
  };

  const houseErr = touched && !f.houseNo.trim() ? "Enter your house / flat number" : undefined;
  const pinErr = touched && !isValidPin(f.pincode) ? "Enter a valid 6-digit PIN code" : undefined;

  const submit = async (e: React.FormEvent) => {
    e.preventDefault();
    setTouched(true);
    if (!f.houseNo.trim() || !isValidPin(f.pincode)) return;
    setBusy(true);
    setError(undefined);
    try {
      await onSave({
        houseNo: f.houseNo.trim(), building: f.building.trim() || null, street: f.street.trim() || null,
        landmark: f.landmark.trim() || null, city: f.city.trim() || null, district: f.district.trim() || null,
        state: f.state.trim() || null, pincode: f.pincode.trim(),
      });
      setSaved(true);
      onSaved?.();
    } catch (err) {
      setError(formatApiError(err, "Could not save your address, please try again."));
      onSaveFailed?.();
    } finally {
      setBusy(false);
    }
  };

  return (
    <form onSubmit={submit} className={className} noValidate>
      <div className="grid gap-3 sm:grid-cols-2">
        <Input label="House / flat no." required value={f.houseNo} onChange={set("houseNo")} maxLength={120}
          error={houseErr} className="!mb-0" autoComplete="address-line1" />
        <Input label="Building / apartment" value={f.building} onChange={set("building")} maxLength={120}
          className="!mb-0" autoComplete="address-line2" />
        <Input label="Street / locality" value={f.street} onChange={set("street")} maxLength={120} className="!mb-0" />
        <Input label="Landmark" value={f.landmark} onChange={set("landmark")} maxLength={120} className="!mb-0" />
        <Input label="Village / city" value={f.city} onChange={set("city")} maxLength={120} className="!mb-0"
          autoComplete="address-level2" />
        <Input label="District" value={f.district} onChange={set("district")} maxLength={120} className="!mb-0" />
        <Input label="State" value={f.state} onChange={set("state")} maxLength={120} list="comm-address-states"
          className="!mb-0" autoComplete="address-level1" />
        <Input label="PIN code" required inputMode="numeric" value={f.pincode} onChange={set("pincode")}
          error={pinErr} className="!mb-0" autoComplete="postal-code" />
      </div>
      <datalist id="comm-address-states">
        {STATES.map((s) => <option key={s} value={s} />)}
      </datalist>
      {error ? <p role="alert" className="mt-3 text-sm text-error-600">{error}</p> : null}
      {saved ? <p className="mt-3 text-sm text-success-700">Address saved.</p> : null}
      <button type="submit" disabled={busy} className="btn btn-navy mt-4 disabled:opacity-50">
        {busy ? <Loader2 size={16} className="animate-spin" /> : <Save size={16} />} {submitLabel}
      </button>
    </form>
  );
}
