import { describe, expect, it } from "vitest";
import { RECOVERY_START_DPD, approverOf, canActOnStage, canApproveStage, isRecoveryRole, stageOf, teamOf } from "./stage";
import { COLLECTION_BUCKETS } from "@/lib/collection-buckets";

describe("Collection vs Recovery stage", () => {
  it("Recovery starts once a loan is MORE than 7 days past due", () => {
    expect(RECOVERY_START_DPD).toBe(8);
    expect(stageOf(0)).toBe("COLLECTION");
    expect(stageOf(7)).toBe("COLLECTION");
    expect(stageOf(8)).toBe("RECOVERY");
    expect(stageOf(120)).toBe("RECOVERY");
    expect(stageOf(null)).toBe("COLLECTION");
  });

  it("the boundary lines up with the DPD buckets: Upcoming + 1–7 collection, 8–30 onwards recovery", () => {
    expect(COLLECTION_BUCKETS.map((b) => [b.bucket, stageOf(b.minDpd)])).toEqual([
      ["UPCOMING", "COLLECTION"],
      ["T0_T7", "COLLECTION"],
      ["T8_T30", "RECOVERY"],
      ["T30_T60", "RECOVERY"],
      ["T60_T90", "RECOVERY"],
      ["T90_PLUS", "RECOVERY"],
    ]);
  });

  it("each desk acts only on its own stage; ADMIN and non-desk roles are not decided here", () => {
    expect(teamOf("COLLECTION_EXECUTIVE")).toBe("COLLECTION");
    expect(teamOf("RECOVERY_HEAD")).toBe("RECOVERY");
    expect(isRecoveryRole("RECOVERY_EXECUTIVE")).toBe(true);
    expect(canActOnStage("COLLECTION_HEAD", "RECOVERY")).toBe(false);
    expect(canActOnStage("COLLECTION_HEAD", "COLLECTION")).toBe(true);
    expect(canActOnStage("RECOVERY_EXECUTIVE", "COLLECTION")).toBe(false);
    expect(canActOnStage("RECOVERY_EXECUTIVE", "RECOVERY")).toBe(true);
    expect(canActOnStage("ADMIN", "RECOVERY")).toBe(true);
    expect(canActOnStage("ACCOUNTANT", "RECOVERY")).toBe(true);
    expect(canActOnStage("COLLECTION_HEAD", undefined)).toBe(true);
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
