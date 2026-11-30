"use client";

/**
 * Recovery team — the Recovery Head runs their agency's staff: create a Recovery Executive with a
 * password, or e-mail an invite, and enable / disable them. The recovery agency is an external
 * organisation, so the server (StaffService / InviteService) lets this role manage Recovery Executives
 * and nothing else; ADMIN can open the page too. Executives see only the recovery customers (loans more
 * than 7 days past due) whose cases they hold — never the rest of the customer database.
 */

import * as React from "react";
import { useMutation, useQuery, useQueryClient } from "@tanstack/react-query";
import { Loader2, Mail, RefreshCw, UserPlus } from "lucide-react";
import { EmptyState, ErrorState, Input, Skeleton, toast } from "@/components/ui";
import { PageHeader } from "@/components/staff/staff-ui";
import { errMessage, useCan, NoAccessNotice } from "@/components/staff/live-pipeline";
import { adminApi, type StaffResponse } from "@/lib/api/applications";
import { formatDateTime } from "@/lib/utils";

const ROLE = "RECOVERY_EXECUTIVE" as const;

export default function RecoveryTeamPage() {
  const can = useCan();
  const allowed = can("recovery:team") || can("staff:manage");
  const qc = useQueryClient();

  const staffQ = useQuery({
    queryKey: ["recovery-team"],
    queryFn: async () => (await adminApi.listStaff()).filter((s) => s.role === ROLE),
    enabled: allowed,
  });
  const invitesQ = useQuery({
    queryKey: ["recovery-team-invites"],
    queryFn: async () => (await adminApi.listInvites()).filter((i) => i.role === ROLE),
    enabled: allowed,
  });
  const refresh = () => {
    void qc.invalidateQueries({ queryKey: ["recovery-team"] });
    void qc.invalidateQueries({ queryKey: ["recovery-team-invites"] });
  };

  const setStatus = useMutation({
    mutationFn: (s: StaffResponse) =>
      adminApi.updateStaff(s.id, { role: ROLE, status: s.status === "ACTIVE" ? "DISABLED" : "ACTIVE" }),
    onSuccess: (s) => {
      toast.success(`${s.name} is now ${s.status === "ACTIVE" ? "active" : "disabled"}`);
      refresh();
    },
    onError: (e) => toast.error(errMessage(e)),
  });

  if (!allowed) return <NoAccessNotice message="Only the Recovery Head manages the recovery team." />;

  const staff = staffQ.data ?? [];
  const pendingInvites = (invitesQ.data ?? []).filter(
    (i) => !staff.some((s) => s.email.toLowerCase() === i.email.toLowerCase()),
  );

  return (
    <div>
      <PageHeader
        title="Recovery team"
        subtitle="Your Recovery Executives. Each one sees only the recovery customers (cases the Collection Head sent to Recovery) whose cases you assign them — never the rest of the customer database, and a customer drops out once their loan closes."
      >
        <button
          onClick={refresh}
          className="flex items-center gap-1.5 rounded border border-line px-3 py-1.5 text-xs text-muted hover:bg-grey-100 hover:text-ink"
        >
          {staffQ.isFetching ? <Loader2 size={13} className="animate-spin" /> : <RefreshCw size={13} />} Refresh
        </button>
      </PageHeader>

      <div className="grid grid-cols-1 gap-4 xl:grid-cols-[2fr_1fr]">
        <section className="card p-0">
          <h2 className="m-0 border-b border-line px-4 py-3 text-sm font-semibold text-navy">
            Recovery Executives ({staff.length})
          </h2>
          {staffQ.isLoading ? (
            <div className="p-4">
              <Skeleton variant="row" />
            </div>
          ) : staffQ.error ? (
            <ErrorState error={staffQ.error} onRetry={() => void staffQ.refetch()} className="py-6" />
          ) : staff.length === 0 ? (
            <EmptyState title="No Recovery Executives yet." hint="Add one with the form on the right." className="py-8" />
          ) : (
            <div className="staff-table-scroll">
              <table className="staff-data-table w-full">
                <thead>
                  <tr>
                    <th>Name</th>
                    <th>Email</th>
                    <th>Status</th>
                    <th className="text-right">Action</th>
                  </tr>
                </thead>
                <tbody>
                  {staff.map((s) => (
                    <tr key={s.id}>
                      <td className="font-semibold text-ink">{s.name}</td>
                      <td className="font-mono text-xs">{s.email}</td>
                      <td>
                        <span
                          className={`rounded-full px-2 py-0.5 text-xs font-semibold ${
                            s.status === "ACTIVE" ? "bg-success-50 text-success-700" : "bg-grey-100 text-muted"
                          }`}
                        >
                          {s.status === "ACTIVE" ? "Active" : s.status === "DISABLED" ? "Disabled" : "Invited"}
                        </span>
                      </td>
                      <td className="text-right">
                        {s.status !== "INVITED" && (
                          <button
                            type="button"
                            className="btn btn-sm btn-outline disabled:opacity-50"
                            disabled={setStatus.isPending}
                            onClick={() => setStatus.mutate(s)}
                            title={s.status === "ACTIVE" ? "Signs them out and blocks sign-in" : "Lets them sign in again"}
                          >
                            {s.status === "ACTIVE" ? "Disable" : "Enable"}
                          </button>
                        )}
                      </td>
                    </tr>
                  ))}
                </tbody>
              </table>
            </div>
          )}

          {pendingInvites.length > 0 && (
            <div className="border-t border-line px-4 py-3">
              <p className="m-0 mb-1 text-xs font-semibold text-muted">Invites not yet accepted</p>
              <ul className="m-0 list-none space-y-1 p-0 text-xs">
                {pendingInvites.map((i) => (
                  <li key={i.id} className="flex flex-wrap justify-between gap-2">
                    <span className="font-mono">{i.email}</span>
                    <span className="text-muted">expires {formatDateTime(i.expiresAt)}</span>
                  </li>
                ))}
              </ul>
            </div>
          )}
        </section>

        <AddExecutive onAdded={refresh} />
      </div>
    </div>
  );
}

/** Two ways in: an account with a password the Head hands over, or an e-mailed invite link. */
function AddExecutive({ onAdded }: { onAdded: () => void }) {
  const [mode, setMode] = React.useState<"create" | "invite">("create");
  const [name, setName] = React.useState("");
  const [email, setEmail] = React.useState("");
  const [password, setPassword] = React.useState("");

  const reset = () => {
    setName("");
    setEmail("");
    setPassword("");
  };

  const create = useMutation({
    mutationFn: () => adminApi.createStaff({ email: email.trim(), name: name.trim(), role: ROLE, password }),
    onSuccess: (s) => {
      toast.success(`${s.name} can now sign in at /staff/login`);
      reset();
      onAdded();
    },
  });
  const invite = useMutation({
    mutationFn: () => adminApi.createInvite({ email: email.trim(), role: ROLE }),
    onSuccess: (i) => {
      toast.success(`Invite sent to ${i.email}`);
      reset();
      onAdded();
    },
  });
  const m = mode === "create" ? create : invite;
  const ready = mode === "create" ? name.trim() && email.trim() && password.length >= 8 : email.trim();

  return (
    <section className="card">
      <h2 className="m-0 mb-1 text-sm font-semibold text-navy">Add a Recovery Executive</h2>
      <p className="m-0 mb-3 text-xs text-muted">They can work only the recovery cases you assign them.</p>
      <div className="mb-3 flex gap-2" role="tablist">
        {(["create", "invite"] as const).map((k) => (
          <button
            key={k}
            type="button"
            role="tab"
            aria-selected={mode === k}
            onClick={() => setMode(k)}
            className={`btn btn-sm ${mode === k ? "btn-navy" : "btn-outline"}`}
          >
            {k === "create" ? <UserPlus size={13} /> : <Mail size={13} />} {k === "create" ? "Create account" : "Invite by e-mail"}
          </button>
        ))}
      </div>
      <form
        onSubmit={(e) => {
          e.preventDefault();
          if (ready) m.mutate();
        }}
      >
        {mode === "create" && <Input label="Full name" value={name} onChange={(e) => setName(e.target.value)} />}
        <Input label="E-mail" type="email" value={email} onChange={(e) => setEmail(e.target.value)} />
        {mode === "create" && (
          <Input
            label="Temporary password"
            type="password"
            value={password}
            onChange={(e) => setPassword(e.target.value)}
            helperText="At least 8 characters. Share it with them privately."
          />
        )}
        {m.error && <p className="mb-2 text-sm text-error-700">{errMessage(m.error)}</p>}
        <button type="submit" className="btn btn-navy disabled:opacity-50" disabled={!ready || m.isPending}>
          {m.isPending && <Loader2 size={14} className="animate-spin" />} {mode === "create" ? "Create account" : "Send invite"}
        </button>
      </form>
    </section>
  );
}
