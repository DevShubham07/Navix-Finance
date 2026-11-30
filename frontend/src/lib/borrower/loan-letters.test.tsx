/**
 * The borrower's loan-letter downloads (`components/borrower/loan-letters`): which buttons show for
 * a running, settled and closed loan, and that a NOC_NOT_READY refusal shows the server's reason.
 */
import { describe, expect, it, vi, beforeEach } from "vitest";
import { fireEvent, render, screen, waitFor } from "@testing-library/react";
import { ApplicationApiError } from "@/lib/api/applications";

const closureCertificate = vi.fn();
const settlementLetter = vi.fn();
vi.mock("@/lib/api/applications", async (orig) => {
  const actual = await orig<typeof import("@/lib/api/applications")>();
  return {
    ...actual,
    openDocument: vi.fn(),
    borrowerApi: { ...actual.borrowerApi, closureCertificate: (id: number) => closureCertificate(id), settlementLetter: (id: number) => settlementLetter(id) },
  };
});

import { LoanLetters } from "@/components/borrower/loan-letters";

const loan = (status: string, extra: Record<string, unknown> = {}) => ({ id: 41, status, nocDueOn: null, nocSentAt: null, ...extra });

describe("LoanLetters", () => {
  beforeEach(() => vi.clearAllMocks());

  it("shows nothing for an ordinary running loan", () => {
    const { container } = render(<LoanLetters loan={loan("ACTIVE")} settlement={false} />);
    expect(container).toBeEmptyDOMElement();
  });

  it("offers the settlement letter once a settlement is approved", () => {
    render(<LoanLetters loan={loan("OVERDUE")} settlement />);
    expect(screen.getByRole("button", { name: /settlement letter/i })).toBeInTheDocument();
    expect(screen.queryByRole("button", { name: /NOC/ })).toBeNull();
  });

  it("offers the NOC on a closed loan and says when it will be e-mailed", () => {
    render(<LoanLetters loan={loan("CLOSED", { nocDueOn: "2026-12-03" })} settlement={false} />);
    expect(screen.getByRole("button", { name: /download noc/i })).toBeInTheDocument();
    expect(screen.getByText(/e-mail your NOC from/i)).toBeInTheDocument();
  });

  it("offers both letters on a loan closed by settlement", () => {
    render(<LoanLetters loan={loan("CLOSED")} settlement />);
    expect(screen.getByRole("button", { name: /download settlement letter/i })).toBeInTheDocument();
    expect(screen.getByRole("button", { name: /settlement closure letter/i })).toBeInTheDocument();
  });

  it("shows the server's reason while the NOC is not ready", async () => {
    closureCertificate.mockRejectedValue(
      new ApplicationApiError("A payment on this loan is still being verified. Your certificate will be available once it is reconciled.", "NOC_NOT_READY", 422),
    );
    render(<LoanLetters loan={loan("CLOSED")} settlement={false} />);
    fireEvent.click(screen.getByRole("button", { name: /download noc/i }));
    await waitFor(() => expect(screen.getByText(/still being verified/i)).toBeInTheDocument());
  });
});
