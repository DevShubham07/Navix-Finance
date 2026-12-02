"use client";

import * as React from "react";
import Link from "next/link";
import { useRouter } from "next/navigation";
import { useQuery } from "@tanstack/react-query";
import { CheckCircle2, Landmark, Loader2, Lock, ShieldCheck, UploadCloud, User } from "lucide-react";
import { Input } from "@/components/ui";
import { WizardActions } from "@/components/borrower/wizard-actions";
import { Reassurance } from "@/components/borrower/reassurance";
import { offerApi, verificationApi } from "@/lib/api/applications";
import { useOffer, nextOfferRoute } from "@/lib/offer";
import { formatDateTime } from "@/lib/utils";
import { formatApiError } from "@/lib/api/errors";
import { compressImage } from "@/lib/compress-image";
import { DOC_UPLOAD_ACCEPT, DOC_UPLOAD_MAX_BYTES, checkDocumentFile } from "@/lib/upload-file-types";

const IFSC_RE = /^[A-Z]{4}0[A-Z0-9]{6}$/;

function maskAccount(account: string | null): string {
  if (!account || account.length < 4) return "—";
  return `•••• ${account.slice(-4)}`;
}

/**
 * Screen 11, the last one: where this advance is paid.
 *
 * <p>Confirming the salary account as-is costs nothing and cannot fail. Entering a different account
 * runs a penny drop, and three failures earn a 12-hour lock (revamp.md decisions 9 and 40) — so the
 * "use a different account" path is deliberately the secondary one, behind a link.
 *
 * <p>With the BRE rule aa-payout-lock on (the default), the money goes only to an account the customer
 * connected through the Account Aggregator: no connection = connect first; no "different account" option;
 * when the account on file is not the AA one, they type the AA account's full number (AA gives only the
 * last 4 digits). The server enforces all of it; the penny drop and the cheque fallback still apply.
 *
 * <p>On success the application leaves the borrower's hands: the backend transitions it to
 * DISBURSEMENT_PENDING, so this page routes to the live status tracker rather than another step.
 */
export default function DisbursalAccountPage() {
  const router = useRouter();
  const { appId } = useOffer();
  const [changing, setChanging] = React.useState(false);
  const [account, setAccount] = React.useState("");
  const [ifsc, setIfsc] = React.useState("");
  const [holder, setHolder] = React.useState("");
  const [touched, setTouched] = React.useState(false);
  const [busy, setBusy] = React.useState(false);
  const [error, setError] = React.useState<string>();

  // The bank-proof fallback is a wholly separate submit path — it never touches the penny-drop
  // attempt counter or the lock, so its own file/busy/error state stays independent of the block above.
  const [bankProofFile, setBankProofFile] = React.useState<File | null>(null);
  const [bankProofBusy, setBankProofBusy] = React.useState(false);
  const [bankProofError, setBankProofError] = React.useState<string>();

  const q = useQuery({
    queryKey: ["disbursal-account", appId],
    queryFn: () => offerApi.disbursalAccount(appId as number),
    enabled: appId != null,
  });
  const saved = q.data;

  const lockedUntil = saved?.lockedUntil ?? null;
  const isLocked = lockedUntil != null && new Date(lockedUntil).getTime() > Date.now();

  const aaRequired = saved?.aaRequired === true;
  const aaAccounts = saved?.aaAccounts ?? [];
  const [aaIdx, setAaIdx] = React.useState(0);
  const aaPick = aaAccounts[Math.min(aaIdx, Math.max(0, aaAccounts.length - 1))];
  // The account on file is not the AA one: the borrower types the AA account's full number.
  const aaMode = aaRequired && aaAccounts.length > 0 && saved?.accountNumber == null;
  const typing = changing || aaMode;
  const effIfsc = aaMode && aaPick?.ifsc ? aaPick.ifsc : ifsc;
  const effHolder = aaMode && !holder.trim() ? (aaPick?.holderName ?? saved?.holderName ?? "") : holder;

  const accountOk = /^\d{9,18}$/.test(account) && (!aaMode || !aaPick || account.endsWith(aaPick.last4));
  const ifscOk = IFSC_RE.test(effIfsc);
  const holderOk = effHolder.trim().length > 1;
  const formOk = !typing || (accountOk && ifscOk && holderOk);

  const submit = async () => {
    if (appId == null || !saved) return;
    if (typing && !formOk) { setTouched(true); return; }
    setBusy(true);
    setError(undefined);
    try {
      await offerApi.confirmDisbursalAccount(appId, {
        accountNumber: typing ? account : (saved.accountNumber ?? ""),
        ifsc: typing ? effIfsc : (saved.ifsc ?? ""),
        holderName: typing ? effHolder.trim() : (saved.holderName ?? undefined),
        bank: aaMode ? (aaPick?.bank ?? undefined) : changing ? undefined : (saved.bank ?? undefined),
      });
      router.push(nextOfferRoute("disbursal-account"));
    } catch (err) {
      setError(formatApiError(err, "Invalid account details, please enter the bank details again."));
      setBusy(false);
      // A failed drop burns an attempt — re-read so the remaining count and any lock are current.
      void q.refetch();
    }
  };

  const pickBankProof = (e: React.ChangeEvent<HTMLInputElement>) => {
    const f = e.target.files?.[0] ?? null;
    e.target.value = ""; // allow re-picking the same file after a mistaken selection
    if (!f) return;
    const problem = checkDocumentFile(f, DOC_UPLOAD_MAX_BYTES);
    if (problem) {
      setBankProofError(problem);
      return;
    }
    setBankProofError(undefined);
    setBankProofFile(f);
  };

  /**
   * The fallback path: no penny drop, no lock, no attempts counter — that machinery is exactly
   * what this exists to route around. The account number/IFSC/holder name are still required
   * (the proof confirms the account is theirs; it doesn't tell us where to send money), so this
   * reuses the same `changing` fields — or the saved salary account when the borrower never
   * switched — and the same `formOk` validity gate as the penny-drop submit above.
   */
  const submitBankProof = async () => {
    if (appId == null || !saved) return;
    if (!bankProofFile) { setBankProofError("Choose a cancelled cheque or passbook photo first."); return; }
    if (typing && !formOk) { setTouched(true); return; }
    setBankProofBusy(true);
    setBankProofError(undefined);
    try {
      const upload = await compressImage(bankProofFile);
      const contentType = upload.type || "application/octet-stream";
      const { key, url } = await verificationApi.presignUpload(appId, {
        docType: "BANK_PROOF",
        fileName: upload.name,
        contentType,
      });
      await verificationApi.putToPresignedUrl(url, upload, contentType);
      await verificationApi.uploadedDocuments(appId, { docType: "BANK_PROOF", objectKeys: [key] });
      await offerApi.confirmDisbursalAccount(appId, {
        accountNumber: typing ? account : (saved.accountNumber ?? ""),
        ifsc: typing ? effIfsc : (saved.ifsc ?? ""),
        holderName: typing ? effHolder.trim() : (saved.holderName ?? undefined),
        bank: aaMode ? (aaPick?.bank ?? undefined) : changing ? undefined : (saved.bank ?? undefined),
        useBankProof: true,
      });
      router.push(nextOfferRoute("disbursal-account"));
    } catch (err) {
      setBankProofError(formatApiError(err, "Could not upload your proof — please try again."));
      setBankProofBusy(false);
    }
  };

  if (q.error) {
    return <p className="text-sm text-error-600">{formatApiError(q.error, "Could not load your bank details — please refresh.")}</p>;
  }

  if (q.isLoading || !saved) {
    return (
      <p className="flex items-center gap-2 text-sm text-muted">
        <Loader2 size={16} className="animate-spin" /> Loading your bank details…
      </p>
    );
  }

  if (aaRequired && aaAccounts.length === 0) {
    // Nothing connected yet: the loan can only be paid into an account verified through the Account Aggregator.
    return (
      <div>
        <div className="form-card">
          <p className="lead mb-1">Connect your salary account</p>
          <p className="mb-5 text-sm text-muted">
            We pay your loan only into a bank account verified through the Account Aggregator (RBI-regulated,
            read-only). Connect the account your salary is credited to — it takes about a minute.
          </p>
          <Link href={`/bank-connect?appId=${appId}&then=payout`} className="btn btn-primary">
            <ShieldCheck size={16} /> Connect my bank account
          </Link>
        </div>
        <Reassurance />
      </div>
    );
  }

  return (
    <div>
      <div className="form-card">
        <p className="lead mb-1">Where should we send the money?</p>
        <p className="mb-5 text-sm text-muted">
          {aaRequired
            ? "Your loan is paid into the bank account you connected through the Account Aggregator."
            : "This is the salary account you gave us. Confirm it, or use a different one."}
        </p>

        {aaMode ? (
          <>
            {aaAccounts.length > 1 ? (
              <div className="mb-4 space-y-2">
                {aaAccounts.map((a, i) => (
                  <label key={`${a.last4}-${i}`} className={`flex cursor-pointer items-center gap-3 rounded border p-3 text-sm ${i === aaIdx ? "border-navy bg-navy-tint" : "border-line bg-white"}`}>
                    <input type="radio" name="aa-account" checked={i === aaIdx} onChange={() => { setAaIdx(i); setAccount(""); }} />
                    <span className="font-semibold">{a.bank ?? "Bank"}</span>
                    <span className="font-mono">•••• {a.last4}</span>
                    {a.ifsc ? <span className="font-mono text-muted">{a.ifsc}</span> : null}
                  </label>
                ))}
              </div>
            ) : (
              <dl className="mb-4 rounded border border-line bg-white shadow-sm">
                <Row label="Bank" value={aaPick?.bank ?? "—"} />
                <Row label="Account" value={aaPick ? `•••• ${aaPick.last4}` : "—"} />
                <Row label="IFSC" value={aaPick?.ifsc ?? "—"} />
              </dl>
            )}
            <Input
              label={`Full account number (ending ${aaPick?.last4 ?? ""})`}
              required
              inputMode="numeric"
              value={account}
              onChange={(e) => setAccount(e.target.value.replace(/\D/g, "").slice(0, 18))}
              placeholder="As printed on your cheque book or passbook"
              leftIcon={<Landmark size={16} />}
              error={touched && !accountOk ? `Enter the full number of the account ending ${aaPick?.last4 ?? ""}` : undefined}
            />
            {!aaPick?.ifsc ? (
              <Input
                label="IFSC code"
                required
                value={ifsc}
                onChange={(e) => setIfsc(e.target.value.toUpperCase().replace(/\s/g, "").slice(0, 11))}
                placeholder="HDFC0001234"
                autoCapitalize="characters"
                error={touched && !ifscOk ? "Enter a valid 11-character IFSC" : undefined}
              />
            ) : null}
            <p className="text-xs text-muted">
              We&apos;ll send ₹1 to check this account.
              {!isLocked && saved.attemptsLeft > 0
                ? ` ${saved.attemptsLeft} attempt${saved.attemptsLeft === 1 ? "" : "s"} remaining.`
                : ""}
            </p>
          </>
        ) : !changing ? (
          <>
            <dl className="rounded border border-line bg-white shadow-sm">
              <Row label="Bank" value={saved.bank ?? "—"} />
              <Row label="Account number" value={maskAccount(saved.accountNumber)} />
              <Row label="IFSC" value={saved.ifsc ?? "—"} />
              <Row label="Account holder" value={saved.holderName ?? "—"} />
            </dl>
            {saved.verified ? (
              <p className="mt-3 flex items-center gap-1.5 text-sm text-success-700">
                <CheckCircle2 size={15} /> We&apos;ll reuse the successful verification for this account.
              </p>
            ) : !isLocked && saved.attemptsLeft > 0 ? (
              <p className="mt-3 text-sm text-muted">
                Confirming will perform a ₹1 account check. {saved.attemptsLeft} attempt{saved.attemptsLeft === 1 ? "" : "s"} remaining.
              </p>
            ) : null}
            {aaRequired ? null : (
              <button
                type="button"
                onClick={() => setChanging(true)}
                className="mt-4 text-sm font-semibold text-navy hover:underline"
              >
                Send it to a different account instead
              </button>
            )}
          </>
        ) : (
          <>
            <Input
              label="Account number"
              required
              inputMode="numeric"
              value={account}
              onChange={(e) => setAccount(e.target.value.replace(/\D/g, "").slice(0, 18))}
              placeholder="00123456789012"
              leftIcon={<Landmark size={16} />}
              error={touched && !accountOk ? "Enter a valid account number" : undefined}
            />
            <Input
              label="IFSC code"
              required
              value={ifsc}
              onChange={(e) => setIfsc(e.target.value.toUpperCase().replace(/\s/g, "").slice(0, 11))}
              placeholder="HDFC0001234"
              autoCapitalize="characters"
              error={touched && !ifscOk ? "Enter a valid 11-character IFSC" : undefined}
            />
            <Input
              label="Account holder name"
              required
              value={holder}
              onChange={(e) => setHolder(e.target.value)}
              placeholder="As it appears at your bank"
              leftIcon={<User size={16} />}
              error={touched && !holderOk ? "Enter the name on the account" : undefined}
            />
            <p className="text-xs text-muted">
              We&apos;ll send ₹1 to check this account is real and belongs to you.
              {!isLocked && saved.attemptsLeft > 0
                ? ` ${saved.attemptsLeft} attempt${saved.attemptsLeft === 1 ? "" : "s"} remaining.`
                : ""}
            </p>
            <button
              type="button"
              onClick={() => { setChanging(false); setError(undefined); setTouched(false); }}
              className="mt-3 text-sm font-semibold text-navy hover:underline"
            >
              Use my salary account instead
            </button>
          </>
        )}

        {/* The lock stops the ₹1 check, not the borrower: the bank-proof card below is unaffected by
            it and is how this advance still goes out today. Saying only "try again after <date>"
            read as a dead end, and borrowers waited instead of using the way out directly beneath. */}
        {isLocked ? (
          <p className="mt-4 flex items-start gap-2 rounded border border-warning-100 bg-warning-50 p-4 text-sm text-warning-800">
            <Lock size={15} className="mt-0.5 flex-shrink-0" />
            <span>
              Too many failed account checks. The ₹1 check can run again after{" "}
              {formatDateTime(lockedUntil)} — or skip the wait and upload a cancelled cheque or
              passbook below, which we&apos;ll verify by hand.
            </span>
          </p>
        ) : null}

        {error ? <p className="mt-3 text-sm text-error-600">{error}</p> : null}
      </div>

      {/* The bank-proof fallback. Deliberately ALWAYS rendered — including while `isLocked` — because
          the 12-hour penny-drop lock is exactly the situation this exists to unblock. Nothing here
          reads `isLocked` or `saved.attemptsLeft`; wiring either in would recreate the dead end. */}
      <div className="form-card mt-4">
        <p className="lead mb-1">Not able to verify your account?</p>
        <p className="mb-4 text-sm text-muted">
          Upload a cancelled cheque or your bank passbook instead — we&apos;ll verify it manually
          before your advance is sent.
        </p>
        <input
          type="file"
          accept={DOC_UPLOAD_ACCEPT}
          onChange={pickBankProof}
          className="block w-full text-sm text-ink file:mr-3 file:rounded file:border-0 file:bg-navy file:px-3 file:py-1.5 file:text-sm file:font-semibold file:text-white file:cursor-pointer"
        />
        {bankProofFile ? (
          <p className="mt-2 text-sm text-muted">Selected: {bankProofFile.name}</p>
        ) : null}
        {bankProofError ? <p className="mt-2 text-sm text-error-600">{bankProofError}</p> : null}
        <button
          type="button"
          onClick={submitBankProof}
          disabled={bankProofBusy || !bankProofFile || (typing && !formOk)}
          // While locked the Confirm button below is dead, so this is the only live action on the
          // screen — it has to look like it, or the borrower keeps pressing the big green one.
          className={`btn btn-sm mt-3 ${isLocked ? "btn-navy" : "btn-outline"}`}
        >
          <UploadCloud size={15} />
          {bankProofBusy ? "Uploading…" : "Upload proof & continue"}
        </button>
      </div>

      {/* `formOk` was computed but never reached the button: on the "different account" form,
          Verify & confirm stayed clickable with all three required fields empty. Clicking it burns
          one of only three penny-drop attempts before a 12-hour lock, so an accidental submit is
          expensive here in a way it is not on the other screens. */}
      <WizardActions
        continueLabel={typing ? "Verify & confirm" : "Confirm this account"}
        onContinue={submit}
        loading={busy}
        disabled={busy || (isLocked && (typing || saved.pennyDropRequired)) || !formOk}
      />
      <Reassurance />
    </div>
  );
}

function Row({ label, value }: { label: string; value: string }) {
  return (
    <div className="flex items-baseline justify-between border-b border-grey-200 px-5 py-3 last:border-0">
      <dt className="text-sm text-muted">{label}</dt>
      <dd className="font-mono text-sm font-semibold text-ink">{value}</dd>
    </div>
  );
}
