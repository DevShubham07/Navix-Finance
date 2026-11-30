/**
 * Customer 360 → Communication → "Messages sent": each message with its channel outcomes, and an
 * e-mailed file named with a download of the exact copy sent (or a note when none was kept).
 */
import { describe, expect, it, vi } from "vitest";
import { render, screen } from "@testing-library/react";
import { QueryClient, QueryClientProvider } from "@tanstack/react-query";

vi.mock("@/lib/api/applications", async (orig) => {
  const actual = await orig<typeof import("@/lib/api/applications")>();
  return {
    ...actual,
    customersApi: {
      ...actual.customersApi,
      sentMessages: async () => [
        {
          id: 5,
          type: "LOAN_NOC_ISSUED",
          title: "No Objection Certificate (NOC) issued",
          body: "Your NOC for loan 41 has been e-mailed to you.",
          createdAt: "2026-12-03T05:30:00Z",
          applicationId: 900,
          loanId: 41,
          deliveries: [
            { id: 10, channel: "IN_APP", address: null, status: "SENT", error: null, createdAt: null, updatedAt: null, attachments: [] },
            {
              id: 11, channel: "EMAIL", address: "asha@x.test", status: "SENT", error: null, createdAt: null, updatedAt: null,
              attachments: [
                { index: 0, fileName: "DhanBoost-NOC-41.pdf", contentType: "application/pdf", sizeBytes: 4096, sha256: "ab12cd34ef56aa", copyKept: true },
                { index: 1, fileName: "old.pdf", contentType: "application/pdf", sizeBytes: 10, sha256: "ffff", copyKept: false },
              ],
            },
          ],
        },
      ],
    },
  };
});

import { SentMessages } from "@/components/staff/customer-360/sent-messages";

describe("SentMessages", () => {
  it("lists the message, its channels and the file the e-mail carried", async () => {
    render(
      <QueryClientProvider client={new QueryClient()}>
        <SentMessages customerId={7} />
      </QueryClientProvider>,
    );
    expect(await screen.findByText("No Objection Certificate (NOC) issued")).toBeInTheDocument();
    expect(screen.getByText(/E-mail · sent/)).toBeInTheDocument();
    expect(screen.getByText(/In-app · sent/)).toBeInTheDocument();
    expect(screen.getByText("DhanBoost-NOC-41.pdf")).toBeInTheDocument();
    expect(screen.getByRole("button", { name: /copy sent/i })).toBeInTheDocument();
    expect(screen.getByText(/no copy was kept/i)).toBeInTheDocument();
  });
});
