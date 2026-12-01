import { describe, expect, it } from "vitest";
import {
  RECOVERY_START_DPD,
  approverOf,
  assignTeam,
  canActOnStage,
  canApproveStage,
  canHandOver,
  eligibleForRecovery,
  isRecoveryRole,
  teamOf,
} from "./stage";

describe("Collection → Recovery handover", () => {
  it("a loan may be SENT to Recovery once it is more than 6 days past due (DPD 7+) — never automatically", () => {
    expect(RECOVERY_START_DPD).toBe(7);
    expect(eligibleForRecovery(0)).toBe(false);
    expect(eligibleForRecovery(6)).toBe(false);
    expect(eligibleForRecovery(7)).toBe(true);
    expect(eligibleForRecovery(null)).toBe(false);
  });

  it("only the Collection Head and Admin hand cases over", () => {
    expect(canHandOver("COLLECTION_HEAD")).toBe(true);
    expect(canHandOver("ADMIN")).toBe(true);
    for (const r of ["COLLECTION_EXECUTIVE", "RECOVERY_HEAD", "RECOVERY_EXECUTIVE", "ACCOUNTANT"] as const) {
      expect(canHandOver(r)).toBe(false);
    }
  });

  it("collections works both stages; the agency only Recovery", () => {
    expect(teamOf("COLLECTION_EXECUTIVE")).toBe("COLLECTION");
    expect(teamOf("RECOVERY_HEAD")).toBe("RECOVERY");
    expect(isRecoveryRole("RECOVERY_EXECUTIVE")).toBe(true);
    expect(canActOnStage("COLLECTION_HEAD", "RECOVERY")).toBe(true);
    expect(canActOnStage("COLLECTION_EXECUTIVE", "RECOVERY")).toBe(true);
    expect(canActOnStage("COLLECTION_HEAD", "COLLECTION")).toBe(true);
    expect(canActOnStage("RECOVERY_EXECUTIVE", "COLLECTION")).toBe(false);
    expect(canActOnStage("RECOVERY_HEAD", undefined)).toBe(false);
    expect(canActOnStage("RECOVERY_EXECUTIVE", "RECOVERY")).toBe(true);
    expect(canActOnStage("ADMIN", "RECOVERY")).toBe(true);
    expect(canActOnStage("ACCOUNTANT", "RECOVERY")).toBe(true);
  });

  it("each Head assigns its own team's executives; Admin follows the case's stage", () => {
    expect(assignTeam("COLLECTION_HEAD", "RECOVERY")).toBe("COLLECTION");
    expect(assignTeam("RECOVERY_HEAD", "RECOVERY")).toBe("RECOVERY");
    expect(assignTeam("ADMIN", "RECOVERY")).toBe("RECOVERY");
    expect(assignTeam("ADMIN", undefined)).toBe("COLLECTION");
  });
});

describe("who approves money", () => {
  it("Collection Head on collection loans, Admin on recovery loans, never the agency", () => {
    expect(canApproveStage("COLLECTION_HEAD", "COLLECTION")).toBe(true);
    expect(canApproveStage("COLLECTION_HEAD", "RECOVERY")).toBe(false);
    expect(canApproveStage("ADMIN", "RECOVERY")).toBe(true);
    expect(canApproveStage("ADMIN", "COLLECTION")).toBe(false);
    expect(canApproveStage("RECOVERY_HEAD", "RECOVERY")).toBe(false);
    expect(approverOf("RECOVERY")).toBe("Admin");
    expect(approverOf("COLLECTION")).toBe("Collection Head");
  });
});
