# Knight Fintech (KFT / Aurix): partner integration

Status: **UAT credentials received. Every API except fetch_leads was verified working from production AWS
on 2026-12-08 (IST). Nothing is built in the codebase yet.**

Source material (not committed), from two handover zips:
- `re__navix____kft___product___tech_integrations.zip`: `API Documentation( UTM Auth Consent) V1.0.pdf`,
  `TokenHandover Workflow_M.pdf`, `NAVIX - UTM UAT Curls.txt`.
- `navix____kft___product___tech_integrations.zip`: the same two PDFs, plus `Single Offer_API_Document (1.2).pdf`,
  `Single Offers API- Responses.docx`, `Offer_API_*`, `cURL Offer API.txt`, `Token Generation API.txt`,
  `Fetch_Loan_Applications_API_Documentation V1.1.pdf`, `API Workflow Journey_Unify.pdf`,
  `Data Flow Architecture (1).png`, `Onboarding Details.xlsx`.

## 1. What it is: two integration models

KFT runs a multi-lender loan marketplace on its "Aurix" platform (IDFC, Hero FinCorp, Aditya Birla, Poonawalla,
Prefr, Freo, Unity SFB, CreditSea… in UAT). We are the **partner (LSP)** and send customers to it. KFT
offers two ways to do that, and **which one we use is a product decision that has not been made**:

**A. UTM handover (KFT runs the whole journey).** We OTP-verify the mobile and send the customer to KFT,
which collects PAN, DOB, address and income itself.
```
utm_generation → generate_token → <UTM URL>&AuthToken=<token> → (optional) consent → redirect to KFT
```

**B. Single Offers API (we run onboarding; KFT returns offers).** We send the full profile we already
hold: PAN-verified status, bureau soft-pull payload, address, income and consents. KFT runs its multi-lender BRE
and returns offers. **We display the offers**, and the customer clicks one and finishes the loan on KFT (VKYC,
eSign, mandate, disbursal by the lender).
```
generate_token → eligible_offers → show offers → redirect to the chosen OfferRedirectionUrl
                                 → fetch_leads (poll status / reconciliation)
```
Model B matches what DhanBoost already collects at intake (PAN, Aadhaar, CRIF bureau, salary,
employer, address, consents), so it needs no re-entry by the customer.

## 2. UAT environment

| Item | Value |
|---|---|
| Auth / UTM host | **`https://nx-auth-api-uat.aurix-partner.com`** (gotcha 1) |
| Offers / fetch_leads host | **`https://nx-api-uat.aurix-partner.com`** |
| Customer web (UTM and offer links land here) | `https://nx-web-uat.aurix-partner.com/` |
| LSP portal | `https://nx-lsp-app-uat.aurix-partner.com/` (login in the KFT email) |
| UTM Source / Partner Code | `NX` |
| `K-Aurix-Version` | **`v3` for every API** (gotcha 4) |
| `K-Aurix-AudienceSecretCode` | in the KFT email. **Do not commit it.** Store it in SSM `/navix/<env>/…` when we build |
| Our production egress IP (give to KFT) | `3.109.169.131` (NAT, `aws.md` §5.1) |
| KFT's IPs (they ask us to whitelist) | Dev `114.143.190.210`, `49.249.211.202`, `45.126.168.9–14` · UAT `20.207.146.91` · Prod `98.70.219.33`. Relevant only if KFT calls us (it doesn't in either model today) |

The sample cURLs in the second zip use another partner's hosts (`test-auth-api-uat`, `test-api-uat`,
which no longer resolve), `K-Aurix-Version: v1` and their secret. **Ours are the `nx-` hosts above.**

## 3. API reference (as tested; it differs from the PDFs in places)

Responses use `{"Data": {...}, "Meta": {"Timestamp", "Success", "StatusCode", "Message", "CustomErrorCode", "IsRetryAllowed", ...}}`.
Check `Meta.Success` / `Meta.StatusCode`. KFT's sample responses for the Offers API are wrapped in a serialized
.NET `Task` (`{"Result": {...}, "Id", "Status", "IsCompleted", …}`), but our live calls returned the plain
envelope. **Parse defensively (`Result ?? root`).**

### 3.1 UTM generation: `POST nx-auth-api-uat/api/utm_generation` (model A)

Headers: `Content-Type: application/json`, `K-Aurix-Version: v3`, **`X-Aurix-PartnerCustomerId: <our id>`**
(required). No secret is needed.

```json
{ "UTMSource": "NX", "UTMMedium": "Sms", "UTMCampaign": "new_year", "MobileNumber": "9561362974" }
```
→ `200 {"Data":{"UTM":"https://nx-web-uat.aurix-partner.com/?utm_code=UTM-20261205070532-36c72189"}, ...}`

- **KFT permanently binds a mobile number to the first PartnerCustomerId it is sent with.** Repeating the
  same (mobile, id) pair returns the same `utm_code`. The same mobile with a different id, or the same id with a
  different mobile, is refused with `"Mobile Number is already existing with Another Partner Customer Id."`.
- Errors seen: `400 "Invalid UTMSource."` (wrong host), `400 "Missing UTM parameters."`,
  `400 "partnerCustomerId cannot be …"` (header missing or misnamed).

### 3.2 Generate token: `POST nx-auth-api-uat/api/generate_token` (both models)

Headers: `Content-Type: application/json`, `K-Aurix-Version: v3`, `K-Aurix-AudienceSecretCode: <secret>`.

```json
{ "PartnerCustomerID": "NAV1234", "MobileNumber": "9561362974" }
```
→ `200 {"Data":{"Token":"…","TokenValidTill":"…+05:30","RefreshToken":"…","PartnerId":null}, ...}`

- **The token is per customer.** Mint one per `PartnerCustomerID` and use it for that customer's calls.
  `MobileNumber` is mandatory per the Offers PDF. Without it the call still returned 200 here.
- UAT tokens last **about 30 days**. A `RefreshToken` is returned, but no refresh endpoint is documented.
- Model A: final link = `<UTM URL>&AuthToken=<URL-encoded Token>` (the PDF also spells it `Authtoken`, so confirm).

### 3.3 Eligible offers: `POST nx-api-uat/api/eligible_offers` (model B)

Headers: `Content-Type: application/json`, **`K-Aurix-Version: v3`**, **`X-Aurix-Token: <token>`**,
`X-Aurix-PartnerCustomerId: <id>`. With `v1`, or with `K-Aurix-Token` / `AUTHTOKEN`, the call returns `401 Unauthorized`.

The body is large; see `Offer_API_Sample_Request` and Offer PDF v1.2 §2.4 (70 fields). Its main blocks are
`PersonalInformation` (name split, mobile, email, PAN, Aadhaar, DOB, Age, Gender, Qualification),
`EmploymentDetails` (`EntityType`, `EmploymentType`, employer, company email), `IncomeInformation`,
`PanVerificationDTO`, `BusinessDetailsDTO` (business loans only), `ProductDetails` (`ProductType`
`PersonalLoan`|`UnSecBusinessLoan`, `LoanPurpose` from a master list, `RequestedAmount`), `Addresses[]`
(incl. lat/long), `Consents[]` and `BureauInformation` (`BureauVendor` CRIF|CIBIL|EXPERIAN|EQUIFAX, ref id,
date and **the full bureau JSON as `Payload`**). Validation is strict, and each missing field gets its own 400
(see `Single Offers API- Responses.docx`). "No offers" comes back as `Success:false, 400 "No data found"`.

Live UAT response (KFT's sample profile, requested ₹1,00,000): **200, 8 offers**:
```json
{ "OfferCode": "OFF-20261207192940-085edbfb", "OfferType": "Organic", "LoanAmount": 10000000.0,
  "ROI": 20.1, "Tenure": 84, "EMI": 0.0, "ProcessingFee": 3.0, "OfferLikelihood": "1",
  "OfferRedirectionUrl": "https://nx-web-uat.aurix-partner.com/?utm_code=UTM-…&offer_code=OFF-…",
  "Lender": { "Id": null, "DisplayName": "IDFC FIRST BANK LIMITED", "LenderLogo": null } }
```
- The redirect reuses the customer's `utm_code` from 3.1, so the (mobile, id) binding applies here too.
- **The units are unclear and must be confirmed.** `LoanAmount` came back as 10000000 against a ₹1 lakh ask, so
  is it rupees or paise? `EMI` is always 0, `Tenure` is sometimes 0 (months?), `ProcessingFee` looks like
  a percent and is sometimes null, and `ROI` ranges up to 80.29. Don't display these until KFT defines them.

### 3.4 Fetch leads: `POST nx-api-uat/api/fetch_leads` (status / reconciliation) ❌ not working yet

Headers that authenticate: `K-Aurix-Version: v3`, **`X-Aurix-Token`** (the PDF says `AUTHTOKEN`, which gives
401). Body per PDF v1.1: `partnerCustomerId` | `applicationId` | `offerCode`, plus optional `startDate`,
`endDate`, `applicationStatus[]`, `mobileNumber`, `pan`, `productType`, `lenderName`, `pageNumber`, `pageSize`.
**Every call returns `400 {"ModelState":{"request.ProductType":["ProductType is required."]}}`,** whatever we
put in `productType`/`ProductType`: `PersonalLoan`, `Personal Loan`, `UnSecBusinessLoan`, `PL`, ints, or a query
param. Ask KFT for a working sample request. This is our only way to learn the application status and disbursal
for a customer we sent, because there is no webhook.

### 3.5 Consent: `POST nx-auth-api-uat/api/consent` (model A, optional) — not tested

Headers: `K-Aurix-Token` (probably `X-Aurix-Token`, by analogy with 3.3), `X-Aurix-PartnerCustomerId`,
`K-Aurix-Version: v3`. Body: `MobileNumber`, `IsConsentGiven`, `ConsentDescription`, `ConsentTimestamp`,
`PartnerCode: "NX"`, `PartnerCustID`. It was skipped because it records a consent against a real mobile. If
we skip it, KFT shows its own pop-up.

## 4. Verified from production AWS (2026-12-08, 00:49 and 01:00 IST)

These were one-off Fargate tasks from the `navix-aa-probe` task definition with a command override, run in the
**production private subnets** (`navix-cluster`, SG `sg-040c4365f3a355186`, `assignPublicIp=DISABLED`). They used
the same NAT as the backend.

| Check | Result |
|---|---|
| Egress IP | `3.109.169.131` ✅ |
| `utm_generation` | **200**, UTM link ✅ |
| `generate_token` (UAT secret) | **200**, token ✅ |
| `eligible_offers` | **200**, 8 lender offers ✅ |
| `fetch_leads` | reachable and authenticated, but **400 `ProductType is required`** ❌ (3.4) |
| Strict TLS, both hosts, without the intermediate certificate | ❌ `unable to get local issuer certificate` (gotcha 3) |
| `nx-web-uat` landing page | 200 `text/html` (from a laptop; shows only that the page loads) |
| A UTM+AuthToken or offer link lands the customer authenticated | **not tested** |

UAT also answers from a laptop, so it isn't IP-whitelisted. Ask whether production will be.

To re-run, use `aws ecs run-task` on `navix-aa-probe` with the three private subnets and the SG above. Override
the `probe` command with an `apk add curl openssl jq` script that supplies the Sectigo intermediate via
`--cacert`. Logs go to `/ecs/navix-finance`, stream `aa-probe/probe/<taskId>`. **Pass the secret by an SSM `secrets`
reference rather than an env override.** (The two 2026-12-08 runs put the UAT secret in the override, so it is
visible in the stopped-task description and CloudTrail.)

## 5. Gotchas (read before building)

1. **Hosts.** The email's `vc-auth-api-uat` rejects us (`Invalid UTMSource`), and the second zip's `test-*`
   hosts belong to another partner. Use `nx-auth-api-uat` (auth, UTM, consent) and `nx-api-uat` (offers, leads).
2. **Header names differ from the PDFs.** Use `X-Aurix-PartnerCustomerId` (not `K-…`) and `X-Aurix-Token`
   (not `K-Aurix-Token` / `AUTHTOKEN`). Any other name returns 400 or 401.
3. **KFT serves an incomplete TLS chain** (leaf `*.aurix-partner.com` only; the SSL2BUY/Sectigo intermediate
   is missing). Browsers and Windows `curl.exe` cope, but **Java 21 fails with `PKIX path building failed`**
   (reproduced with JDK 21; `-Dcom.sun.security.enableAIAcaIssuers=true` fixes it). Ask KFT to serve the full
   chain. Otherwise, use that JVM flag or a client-only trust store with
   `http://crt.sectigo.com/SSL2BUYEMEARSADomainValidationSecureServerCA.crt`. **Never disable certificate validation.**
4. **`K-Aurix-Version: v3` everywhere.** The docs say blank (UTM/consent) or `v1` (offers/leads), but
   offers returns 401 with `v1`.
5. **`PartnerCustomerId` ↔ mobile is a permanent 1:1 binding at KFT.** Derive it from our `customer_id`
   (prefixed, non-guessable), never reuse or change it, and agree with KFT on what happens when a borrower
   changes mobile number.
6. **Model B sends a lot of PII to a third party**: full Aadhaar, PAN, DOB, address, lat/long and the whole
   bureau report. That needs an explicit consent line naming KFT, and a review of whether the bureau
   payload may legally be shared (CRIF terms). Don't send the Aadhaar number, which is optional in their spec.
7. **Their consent text names someone else.** `Onboarding Details.xlsx` row 2 names "Hoora Technologies
   Limited", another partner. Our version must name NAVIX Finance / DhanBoost and the right policies.
8. The PDFs are templated from other partners ("Digit Money", "MFO", "Uni Cards", "Purple Talk", "Muthoot"),
   so read them as indicative only.

## 6. What KFT needs from us (`Onboarding Details.xlsx`)

SMS template ID + header (for KFT-sent SMS); confirmation of the consent text (gotcha 7); min/max loan
range to show; brand colour palette; logo; customer-journey screenshots; whitelisting of KFT's IPs (§2); PAN, GST and
CIN; privacy policy + T&C URLs (DPDP); legal and trade name; bank account (IFSC + MICR).

## 7. Open questions for KFT

- Production hosts and secret, and whether `3.109.169.131` must be whitelisted.
- Fix the TLS chain (gotcha 3).
- A **working `fetch_leads` request** (3.4), the list of `applicationStatus` values, and whether a status webhook exists.
- Units and semantics of the offer fields (3.3), plus lender logos (`LenderLogo` is null).
- Token refresh contract. `AuthToken` vs `Authtoken` casing (model A).
- Which model they expect from us, A or B, and whether both can run side by side.
- Commercials and attribution (out of scope here).
