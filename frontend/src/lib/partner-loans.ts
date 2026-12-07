import type { PartnerProduct } from "@/lib/api/applications";

export type ProductId = "PAYDAY" | PartnerProduct;

export interface LoanProductCopy {
  id: ProductId;
  title: string;
  oneLiner: string;
  details: string;
  /** Offered by partner lenders via Aurix (Knight Fintech), not by DhanBoost. */
  partner: boolean;
}

const PARTNER_DETAILS =
  "Offered by RBI-regulated partner lenders through Aurix, a platform of Knight Fintech Private Limited. You'll complete the application on Aurix; the lender decides approval, pricing and disbursal.";

/** No amounts or rates for the partner products: the lender decides them. */
export const LOAN_PRODUCTS: LoanProductCopy[] = [
  {
    id: "PAYDAY",
    title: "Payday loan",
    oneLiner: "A short salary advance, repaid in one go on your salary day.",
    details:
      "Our own product. Borrow against your salary and repay once on payday. Fully digital, with the full cost shown up front.",
    partner: false,
  },
  {
    id: "BUSINESS",
    title: "Business loan",
    oneLiner: "Funds to run or grow your business, from our partner lenders.",
    details: PARTNER_DETAILS,
    partner: true,
  },
  {
    id: "PERSONAL",
    title: "Personal loan",
    oneLiner: "A longer-term personal loan with monthly EMIs, from our partner lenders.",
    details: PARTNER_DETAILS,
    partner: true,
  },
];

/** KFT's wording, with Hoora Technologies Limited replaced by NAVIX Finance Private Limited (DhanBoost). */
export const KFT_CONSENT_PARAGRAPHS: string[] = [
  "By proceeding, I authorize Aurix Partner, a platform owned and operated by Knight Fintech Private Limited, acting as a Technology Service Provider (TSP), to process my loan application received through the LSP and retrieve my credit information from authorized Credit Information Companies for eligibility assessment, credit evaluation, and loan processing.",
  "I understand that the loan details and loan terms displayed are indicative only and may change based on my updated credit profile, verification, and the participating lender's final assessment.",
  "I acknowledge that the final decision regarding loan approval, sanction, pricing, and disbursement rests solely with the participating lender.",
];
/** The last sentence is rendered separately so the policy names can link to /privacy and /terms. */
export const KFT_CONSENT_TEXT = KFT_CONSENT_PARAGRAPHS.join(" ") +
  " By proceeding, I confirm that I agree to the Privacy Policy and Terms & Conditions of Aurix Partner, a platform owned and operated by Knight Fintech Private Limited and Privacy Policy and Terms & Conditions of NAVIX Finance Private Limited (DhanBoost).";
export const KFT_CONSENT_VERSION = "kft-2026-12-08";

export const productFromParam = (v: string | null | undefined): ProductId | null => {
  const u = (v ?? "").toUpperCase();
  return u === "PAYDAY" || u === "BUSINESS" || u === "PERSONAL" ? u : null;
};
