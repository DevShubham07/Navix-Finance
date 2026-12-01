"use client";

import * as React from "react";
import { Loader2, MailOpen, Pencil, Plus } from "lucide-react";
import { Badge, Input, toast } from "@/components/ui";
import { Dialog, DialogHeader, DialogTitle } from "@/components/ui/dialog";
import { Field, FieldGrid } from "@/components/ui/field-grid";
import { Section } from "@/components/staff/detail-parts";
import { CommAddressForm } from "@/components/borrower/comm-address-form";
import type { TabCtx } from "@/components/staff/customer-360/types";
import { useStaffSession } from "@/lib/auth/staff-session";
import { customersApi } from "@/lib/api/applications";
import { formatApiError } from "@/lib/api/errors";
import { formatAadhaar, isValidAadhaar, normalizeAadhaar } from "@/lib/aadhaar";

/** The roles the backend lets add an Aadhaar number / address (an executive only inside their own book). */
const EDITORS = new Set(["ADMIN", "COLLECTION_HEAD", "COLLECTION_EXECUTIVE"]);

/**
 * Customer 360: the structured communication address (V114) with an editor, and an "Add Aadhaar" action
 * for customers who have no number on file. Staff see the duplicate / mismatch outcome of an Aadhaar add —
 * the borrower never does. The server enforces role + scope; this only decides what to offer.
 */
export function CommAddressSection({ detail, customerId, onChanged }: TabCtx) {
  const role = useStaffSession().session?.role;
  const canEdit = !!role && EDITORS.has(role);
  const p = detail.profile;
  const [editing, setEditing] = React.useState(false);
  const [adding, setAdding] = React.useState(false);

  const line = [p?.commHouseNo, p?.commBuilding, p?.commStreet, p?.commLandmark, p?.commCity, p?.commDistrict,
    p?.commState, p?.commPincode].filter(Boolean).join(", ");

  return (
    <>
      <Section
        title="Communication address"
        icon={MailOpen}
        pill={p?.commHouseNo ? undefined : <Badge variant="warning" size="sm">Not on file</Badge>}
        action={canEdit ? (
          <span className="flex items-center gap-2">
            {!p?.aadhaar ? (
              <button type="button" className="btn btn-outline btn-sm" onClick={() => setAdding(true)}>
                <Plus size={13} /> Add Aadhaar
              </button>
            ) : null}
            <button type="button" className="btn btn-outline btn-sm" onClick={() => setEditing(true)}>
              <Pencil size={13} /> {p?.commHouseNo ? "Edit" : "Add"}
            </button>
          </span>
        ) : undefined}
      >
        <FieldGrid cols={2}>
          <Field label="Address" className="col-span-2">{line || null}</Field>
        </FieldGrid>
      </Section>

      <Dialog open={editing} onClose={() => setEditing(false)} aria-label="Edit communication address">
        <DialogHeader><DialogTitle>Communication address</DialogTitle></DialogHeader>
        <CommAddressForm
          initial={{
            houseNo: p?.commHouseNo, building: p?.commBuilding, street: p?.commStreet, landmark: p?.commLandmark,
            city: p?.commCity, district: p?.commDistrict, state: p?.commState, pincode: p?.commPincode,
          }}
          onSave={(a) => customersApi.saveCommAddress(customerId, a)}
          onSaved={() => { toast.success("Communication address saved"); setEditing(false); onChanged(); }}
        />
      </Dialog>

      <AddAadhaarDialog
        open={adding}
        customerId={customerId}
        onClose={() => setAdding(false)}
        onDone={() => { setAdding(false); onChanged(); }}
      />
    </>
  );
}

function AddAadhaarDialog({ open, customerId, onClose, onDone }: {
  open: boolean; customerId: number; onClose: () => void; onDone: () => void;
}) {
  const [value, setValue] = React.useState("");
  const [busy, setBusy] = React.useState(false);
  const [error, setError] = React.useState<string>();
  const [touched, setTouched] = React.useState(false);

  const submit = async (e: React.FormEvent) => {
    e.preventDefault();
    setTouched(true);
    if (!isValidAadhaar(value)) return;
    setBusy(true);
    setError(undefined);
    try {
      const out = await customersApi.addAadhaar(customerId, normalizeAadhaar(value));
      const flags = [out.duplicate ? "held by another customer (flagged for review)" : null,
        out.mismatch ? "does not match the provider's masked Aadhaar (REVIEW row added)" : null].filter(Boolean);
      toast.success(flags.length ? `Aadhaar saved; ${flags.join("; ")}` : "Aadhaar saved");
      setValue("");
      onDone();
    } catch (err) {
      setError(formatApiError(err, "Could not save the Aadhaar number."));
    } finally {
      setBusy(false);
    }
  };

  return (
    <Dialog open={open} onClose={onClose} aria-label="Add Aadhaar number" size="md">
      <DialogHeader><DialogTitle>Add Aadhaar number</DialogTitle></DialogHeader>
      <form onSubmit={submit} noValidate>
        <Input label="Aadhaar number" required inputMode="numeric" autoComplete="off" value={formatAadhaar(value)}
          onChange={(e) => setValue(normalizeAadhaar(e.target.value))}
          error={touched && !isValidAadhaar(value) ? "Enter a valid 12-digit Aadhaar number" : undefined}
          helperText="Locked once saved. Checked with the Verhoeff digit." />
        {error ? <p role="alert" className="mb-2 text-sm text-error-600">{error}</p> : null}
        <button type="submit" disabled={busy} className="btn btn-navy disabled:opacity-50">
          {busy ? <Loader2 size={16} className="animate-spin" /> : null} Save Aadhaar
        </button>
      </form>
    </Dialog>
  );
}
