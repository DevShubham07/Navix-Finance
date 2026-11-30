"use client";

/**
 * Communication tab → "Messages sent": everything the software sent this customer (in-app, SMS,
 * e-mail, WhatsApp), newest first, with each channel's delivery outcome. For an e-mail that carried a
 * file (the NOC, the signed sanction letter…) it names the file and downloads the exact copy that was
 * sent, kept at send time (V107) — independent of the refreshed copy in the Documents tab.
 */

import * as React from "react";
import { useQuery } from "@tanstack/react-query";
import { Download, Loader2, Paperclip } from "lucide-react";
import { EmptyState, ErrorState, Skeleton, toast } from "@/components/ui";
import { errMessage } from "@/components/staff/live-pipeline";
import { customersApi, type SentAttachmentView, type SentMessageView } from "@/lib/api/applications";
import { formatDateTime } from "@/lib/utils";

const CHANNEL_LABEL: Record<string, string> = { IN_APP: "In-app", SMS: "SMS", EMAIL: "E-mail", WHATSAPP: "WhatsApp" };

const STATUS_TONE: Record<string, string> = {
  SENT: "bg-success-50 text-success-700",
  DELIVERED: "bg-success-50 text-success-700",
  FAILED: "bg-error-50 text-error-700",
  BOUNCED: "bg-error-50 text-error-700",
  SKIPPED: "bg-grey-100 text-muted",
};

const kb = (bytes: number) => (bytes < 1024 ? `${bytes} B` : `${(bytes / 1024).toFixed(1)} KB`);

export function SentMessages({ customerId }: { customerId: number }) {
  const q = useQuery({
    queryKey: ["customer-sent-messages", customerId],
    queryFn: () => customersApi.sentMessages(customerId),
  });
  if (q.error) return <ErrorState error={q.error} onRetry={() => void q.refetch()} />;
  if (q.isLoading) return <Skeleton variant="line" rows={3} />;
  const messages = q.data ?? [];
  if (messages.length === 0) return <EmptyState title="No messages sent to this customer yet." />;
  return (
    <ul className="space-y-2">
      {messages.map((m) => (
        <MessageRow key={m.id} customerId={customerId} message={m} />
      ))}
    </ul>
  );
}

function MessageRow({ customerId, message }: { customerId: number; message: SentMessageView }) {
  return (
    <li className="rounded border border-line bg-white p-3">
      <div className="flex flex-wrap items-baseline justify-between gap-2">
        <span className="text-[11.2px] font-semibold text-navy">{message.title}</span>
        <span className="text-[9.6px] text-muted">{message.createdAt ? formatDateTime(message.createdAt) : "—"}</span>
      </div>
      {message.body && <p className="mt-1 whitespace-pre-line text-[10.4px] text-ink">{message.body}</p>}
      <div className="mt-2 flex flex-wrap gap-1.5">
        {message.deliveries.map((d) => (
          <span
            key={d.id}
            className={`rounded-full px-2 py-0.5 text-[9.6px] font-semibold ${STATUS_TONE[d.status] ?? "bg-grey-100 text-muted"}`}
            title={[d.address, d.error].filter(Boolean).join(" · ") || undefined}
          >
            {CHANNEL_LABEL[d.channel] ?? d.channel} · {d.status.toLowerCase()}
          </span>
        ))}
      </div>
      {message.deliveries.flatMap((d) =>
        d.attachments.map((a) => (
          <AttachmentRow key={`${d.id}-${a.index}`} customerId={customerId} deliveryId={d.id} file={a} />
        )),
      )}
    </li>
  );
}

function AttachmentRow({ customerId, deliveryId, file }: { customerId: number; deliveryId: number; file: SentAttachmentView }) {
  const [busy, setBusy] = React.useState(false);
  const open = async () => {
    setBusy(true);
    try {
      const { url } = await customersApi.sentMessageAttachment(customerId, deliveryId, file.index);
      window.open(url, "_blank", "noopener,noreferrer");
    } catch (e) {
      toast.error(errMessage(e));
    } finally {
      setBusy(false);
    }
  };
  return (
    <div className="mt-2 flex flex-wrap items-center gap-2 text-[10.4px]">
      <Paperclip size={12} className="text-muted" />
      <span className="font-semibold text-ink">{file.fileName}</span>
      <span className="text-muted" title={`SHA-256 ${file.sha256}`}>
        {kb(file.sizeBytes)} · SHA-256 {file.sha256.slice(0, 12)}…
      </span>
      {file.copyKept ? (
        <button type="button" className="btn btn-sm btn-outline" onClick={open} disabled={busy}>
          {busy ? <Loader2 size={13} className="animate-spin" /> : <Download size={13} />} Copy sent
        </button>
      ) : (
        <span className="italic text-muted">no copy was kept</span>
      )}
    </div>
  );
}
