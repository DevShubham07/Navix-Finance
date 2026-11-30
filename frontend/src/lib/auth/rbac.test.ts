import { describe, expect, it } from "vitest";
import { can, canWorkAs, effectivePermissions, hasPermission, workingRolesFor } from "./rbac";

describe("working roles", () => {
  it("ADMIN can work as Admin (first, the default) plus 9 operational roles, never DSA", () => {
    const roles = workingRolesFor("ADMIN");
    expect(roles).toHaveLength(10);
    expect(roles).toContain("RECOVERY_HEAD");
    expect(roles).toContain("RECOVERY_EXECUTIVE");
    expect(roles[0]).toBe("ADMIN");
    expect(roles).not.toContain("DSA");
  });

  it("canWorkAs matrix", () => {
    expect(canWorkAs("CREDIT_HEAD", "CREDIT_EXECUTIVE")).toBe(true);
    expect(canWorkAs("CREDIT_HEAD", "COLLECTION_HEAD")).toBe(false);
    expect(canWorkAs("COLLECTION_HEAD", "COLLECTION_EXECUTIVE")).toBe(true);
    expect(canWorkAs("RECOVERY_HEAD", "RECOVERY_EXECUTIVE")).toBe(true);
    expect(canWorkAs("RECOVERY_HEAD", "COLLECTION_HEAD")).toBe(false);
    expect(canWorkAs("COLLECTION_HEAD", "RECOVERY_EXECUTIVE")).toBe(false);
    expect(canWorkAs("CREDIT_EXECUTIVE", "CREDIT_HEAD")).toBe(false);
    expect(canWorkAs("ACCOUNTANT", "ACCOUNTANT")).toBe(true);
    expect(canWorkAs("DSA", "DSA")).toBe(true);
    expect(canWorkAs("ADMIN", "ADMIN")).toBe(true);
  });
});

describe("effectivePermissions", () => {
  it("ADMIN working as Credit Head has exactly Credit Head's permissions", () => {
    const p = effectivePermissions("ADMIN", "CREDIT_HEAD");
    expect(new Set(p)).toEqual(new Set(effectivePermissions("CREDIT_HEAD", "CREDIT_HEAD")));
    for (const x of ["staff:manage", "customer:manage", "verification:retry", "loan:register"] as const) {
      expect(p).not.toContain(x);
    }
  });

  it("ADMIN working as Admin has the admin pages but no stage work", () => {
    const p = effectivePermissions("ADMIN", "ADMIN");
    expect(p).toContain("staff:manage");
    expect(p).toContain("verification:retry");
    for (const x of ["loan:review", "loan:pipeline", "collections:manage"] as const) {
      expect(p).not.toContain(x);
    }
  });

  it("ADMIN working as Admin still gets the Mandate tab's actions", () => {
    const p = effectivePermissions("ADMIN", "ADMIN");
    expect(p).toContain("mandate:override");
    expect(p).toContain("mandate:debit");
  });

  it("Credit Head assigns but does not decide", () => {
    const p = effectivePermissions("CREDIT_HEAD", "CREDIT_HEAD");
    expect(p).not.toContain("loan:review");
    expect(p).not.toContain("kyc:approve");
    expect(p).toContain("loan:approve");
  });

  it("Credit Head working as Executive decides but loses the book-wide view", () => {
    const p = effectivePermissions("CREDIT_HEAD", "CREDIT_EXECUTIVE");
    expect(p).toContain("loan:review");
    expect(p).not.toContain("customer:view:all");
  });

  it("Collection Head has no field-work permission", () => {
    expect(effectivePermissions("COLLECTION_HEAD", "COLLECTION_HEAD")).not.toContain("collections:interact");
    expect(effectivePermissions("COLLECTION_HEAD", "COLLECTION_EXECUTIVE")).toContain("collections:interact");
  });

  it("has no duplicates", () => {
    const p = effectivePermissions("ADMIN", "CREDIT_HEAD");
    expect(new Set(p).size).toBe(p.length);
  });
});

describe("can", () => {
  it("is false while the session is unknown", () => {
    expect(can(undefined, "CREDIT_HEAD", "loan:approve")).toBe(false);
    expect(can("CREDIT_HEAD", undefined, "loan:approve")).toBe(false);
    expect(can("CREDIT_HEAD", "CREDIT_HEAD", "loan:approve")).toBe(true);
  });
});

describe("mandate:override", () => {
  it("is held by DISBURSEMENT_HEAD and ADMIN only (ADMIN acts on it as Disbursement Head, like a release)", () => {
    const roles = ["DISBURSEMENT_HEAD", "ADMIN", "CREDIT_HEAD", "CREDIT_EXECUTIVE", "ACCOUNTANT", "COLLECTION_HEAD", "COLLECTION_EXECUTIVE", "TELECALLER", "DSA"] as const;
    expect(roles.filter((r) => hasPermission(r, "mandate:override"))).toEqual(["DISBURSEMENT_HEAD", "ADMIN"]);
    expect(can("ADMIN", "DISBURSEMENT_HEAD", "mandate:override")).toBe(true);
  });
});

describe("mandate:debit", () => {
  it("grants mandate:debit to COLLECTION_EXECUTIVE, COLLECTION_HEAD and ADMIN only", () => {
    const roles = ["COLLECTION_HEAD", "COLLECTION_EXECUTIVE", "ADMIN", "DISBURSEMENT_HEAD", "CREDIT_HEAD", "CREDIT_EXECUTIVE", "ACCOUNTANT", "TELECALLER", "DSA"] as const;
    expect(roles.filter((r) => hasPermission(r, "mandate:debit"))).toEqual(["COLLECTION_HEAD", "COLLECTION_EXECUTIVE", "ADMIN"]);
  });
});

describe("the recovery agency (external) is firewalled to its recovery book", () => {
  it("never holds a whole-book or money-approval token", () => {
    for (const r of ["RECOVERY_HEAD", "RECOVERY_EXECUTIVE"] as const) {
      for (const p of ["customer:view:all", "customer:assign", "loan:register", "leads:import", "recovery:approve", "staff:manage", "mandate:debit", "mandate:override", "loan:activate"] as const) {
        expect(can(r, r, p)).toBe(false);
      }
      expect(can(r, r, "customer:view")).toBe(true);
    }
  });

  it("the Head runs the cases and the team; the Executive works their own cases", () => {
    expect(can("RECOVERY_HEAD", "RECOVERY_HEAD", "collections:manage")).toBe(true);
    expect(can("RECOVERY_HEAD", "RECOVERY_HEAD", "recovery:team")).toBe(true);
    expect(can("RECOVERY_EXECUTIVE", "RECOVERY_EXECUTIVE", "recovery:team")).toBe(false);
    expect(can("RECOVERY_EXECUTIVE", "RECOVERY_EXECUTIVE", "collections:interact")).toBe(true);
  });

  it("Admin approves recovery money and opens the Recovery dashboard", () => {
    expect(can("ADMIN", "ADMIN", "recovery:approve")).toBe(true);
    expect(can("ADMIN", "ADMIN", "recovery:dashboard")).toBe(true);
    expect(can("COLLECTION_HEAD", "COLLECTION_HEAD", "recovery:approve")).toBe(false);
  });
});
