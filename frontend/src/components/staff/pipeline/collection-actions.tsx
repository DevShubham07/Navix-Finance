"use client";

/**
 * Collections action cluster for the "Awaiting repayment" rows on /staff/applications.
 *
 * Replaces the old two-step "Collectible loans → Open case → go to the case page → assign an
 * officer" journey with a single control: pick a collections executive on the row and assign.
 * A collection case is a bookkeeping artefact, not a decision — `CollectionsService.openCase` is
 * idempotent and only needs the loan to exist — so this cluster opens one on demand behind the
 * assign and never asks a human to create it first.
 *
 * Role split mirrors the backend (`CollectionsService.assignOfficer`): only a COLLECTION_HEAD (or
 * ADMIN) may assign, so a Collection Executive sees the current assignment and the link into the
 * case workspace, but no picker.
 */

import * as React from "react";
import { STAGE_LABEL, canActOnStage, stageLockReason, stageOf, type CollectionStage } from "@/lib/collections/stage";
import { useQuery, useMutation, useQueryClient } from "@tanstack/react-query";
import Link from "next/link";
import { Loader2, ArrowRight, UserPlus } from "lucide-react";
import { ErrorState, Select, toast } from "@/components/ui";
import { collectionsApi, type ApplicationView, type CaseView } from "@/lib/api/applications";
import { useStaffMe, useCan, errMessage } from "@/components/staff/pipeline/hooks";
import { WorklistAssignActions } from "@/components/staff/collections-assign";

/** Shared across every row on the page — one request, deduped by React Query's key. */
export function useCollectionCases() {
  return useQuery({
    queryKey: ["collections-cases"],
    queryFn: collectionsApi.listCases,
    staleTime: 30_000,
  });
}

/** Whole IST days from `dueDate` (yyyy-MM-dd) to today, floored at 0. */
function daysPastDue(dueDate: string): number {
  const today = new Date().toLocaleDateString("en-CA", { timeZone: "Asia/Kolkata" });
  const ms = Date.parse(`${today}T00:00:00Z`) - Date.parse(`${dueDate.slice(0, 10)}T00:00:00Z`);
  return Math.max(0, Math.round(ms / 86_400_000));
}

export function CollectionAssignActions({ app, compact }: { app: ApplicationView; compact?: boolean }) {
  const qc = useQueryClient();
  const role = useStaffMe().data?.role;
  const can = useCan();

  const casesQ = useCollectionCases();
  const kase: CaseView | undefined = (casesQ.data ?? []).find((c) => c.loanId === app.loanId);

  // Collection (DPD <= 7) vs Recovery (DPD 8+): only the stage's own team acts (ADMIN on both).
  const stage: CollectionStage =
    kase?.stage ?? stageOf(app.loanDueDate ? daysPastDue(app.loanDueDate) : 0);
  const stageOk = canActOnStage(role, stage);
  const canManage = role != null && can("collections:manage") && stageOk;
  const canInteract = role != null && can("collections:interact") && stageOk;

  const officersQ = useQuery({
    queryKey: ["collection-officers", stage],
    queryFn: () => collectionsApi.listOfficers(stage),
    staleTime: 60_000,
    enabled: canManage,
  });
  const officers = officersQ.data ?? [];

  const [officerId, setOfficerId] = React.useState("");

  // Executive path: they may work a case but not assign one (backend gates `assignOfficer` to the
  // Head), so they keep the plain "start collections" they had on the removed collectible-loans
  // panel — without it, removing that panel would have taken a capability away.
  const start = useMutation({
    mutationFn: () => collectionsApi.openCase(app.loanId as number),
    onSuccess: () => {
      qc.invalidateQueries({ queryKey: ["collections-cases"] });
      qc.invalidateQueries({ queryKey: ["staff-queue"] });
      toast.success("Collection case opened");
    },
  });

  const assign = useMutation({
    mutationFn: async (id: number) => {
      // Open the case on demand — idempotent server-side, so a re-assign never duplicates it.
      const caseId = kase?.id ?? (await collectionsApi.openCase(app.loanId as number)).id;
      return collectionsApi.assignOfficer(caseId, id);
    },
    onSuccess: () => {
      qc.invalidateQueries({ queryKey: ["collections-cases"] });
      qc.invalidateQueries({ queryKey: ["staff-queue"] });
      qc.invalidateQueries({ queryKey: ["staff-dashboard-queue"] });
      setOfficerId("");
      toast.success("Officer assigned");
    },
  });

  // No loan minted yet → nothing collectible. (Shouldn't happen in the ACTIVE/OVERDUE queues,
  // but the row renders for any application, so fail closed rather than crash on a null loanId.)
  if (app.loanId == null) return null;
  if (!(canManage || canInteract)) {
    // The other team's loan: show who holds it, read-only, with why there is no button.
    return kase?.assignedOfficerName && !stageOk ? (
      <span
        className="max-w-[9rem] truncate rounded-full bg-grey-100 px-2 py-0.5 text-xs font-semibold text-muted"
        title={stageLockReason(stage)}
      >
        {STAGE_LABEL[stage]} · {kase.assignedOfficerName}
      </span>
    ) : null;
  }

  // On a queue ROW the picker used to be hidden entirely (a full-width <select> forces the register
  // to scroll sideways), which left a Head able to SEE the assignment but never change it — the
  // reason there was no way to put a collections executive on a loan that was still ACTIVE. The
  // shared control opens the same picker in a dialog instead.
  if (compact) {
    return (
      <div className="flex items-center gap-1.5">
        <WorklistAssignActions
          loanId={app.loanId}
          assignedOfficerName={kase?.assignedOfficerName}
          stage={stage}
          compact
        />
        {kase && (
          <Link href={`/staff/collections?open=${app.loanId}`} className="btn btn-sm btn-outline">
            Case <ArrowRight size={14} />
          </Link>
        )}
      </div>
    );
  }

  return (
    <div className="flex items-center gap-1.5">
      {kase?.assignedOfficerName && (
        <span
          className="max-w-[9rem] truncate rounded-full bg-navy-tint px-2 py-0.5 text-xs font-semibold text-navy"
          title={`Assigned officer: ${kase.assignedOfficerName}`}
        >
          {kase.assignedOfficerName}
        </span>
      )}

      {canInteract && !kase && (
        <button
          onClick={() => start.mutate()}
          disabled={start.isPending}
          className="btn btn-sm btn-outline disabled:opacity-50"
          title="Open a collection case for this loan"
        >
          {start.isPending ? <Loader2 size={14} className="animate-spin" /> : null} Start collections
        </button>
      )}

      {kase && (
        <Link href={`/staff/collections?open=${app.loanId}`} className="btn btn-sm btn-outline">
          Case <ArrowRight size={14} />
        </Link>
      )}

      {/* The officer picker is a full-width control, so it renders only on the detail dialog
          (`compact` is the queue row). Assigning from the row would force the grid to scroll. */}
      {canManage && !compact && (
        <>
          {officersQ.isLoading ? (
            <span className="text-xs text-muted">Loading officers…</span>
          ) : officersQ.error ? (
            <ErrorState
              error={officersQ.error}
              title={`Couldn't load officers — ${errMessage(officersQ.error)}`}
              onRetry={() => void officersQ.refetch()}
              className="py-2"
            />
          ) : officers.length === 0 ? (
            <span className="text-xs text-muted">
              No active {stage === "RECOVERY" ? "recovery" : "collections"} executives
            </span>
          ) : (
            <>
              <Select
                aria-label={stage === "RECOVERY" ? "Recovery executive" : "Collections executive"}
                className="!mb-0"
                value={officerId}
                onChange={(e) => setOfficerId(e.target.value)}
              >
                <option value="" disabled>
                  {kase?.assignedOfficerId != null ? "Reassign to…" : "Assign to…"}
                </option>
                {officers.map((s) => (
                  <option key={s.id} value={s.id}>
                    {s.name}
                  </option>
                ))}
              </Select>
              <button
                onClick={() => assign.mutate(Number.parseInt(officerId, 10))}
                disabled={assign.isPending || !officerId}
                className="btn btn-sm btn-navy disabled:opacity-50"
                title="Assign this loan to a collections executive (opens the collection case if there isn't one yet)"
              >
                {assign.isPending ? <Loader2 size={14} className="animate-spin" /> : <UserPlus size={14} />}{" "}
                {kase?.assignedOfficerId != null ? "Reassign" : "Assign"}
              </button>
            </>
          )}
        </>
      )}

      {(assign.error || start.error) && (
        <span className="text-xs text-error-700">{errMessage(assign.error ?? start.error)}</span>
      )}
    </div>
  );
}
