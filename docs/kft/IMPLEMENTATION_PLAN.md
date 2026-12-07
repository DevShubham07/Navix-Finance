# KFT (Aurix) UTM handover: implementation plan

Spec for the build. API facts are in [`README.md`](README.md) in this folder (read §3 and §5 first). The decisions
below were made by the product owner on 2026-12-08.

## Decisions (confirmed)

1. **Homepage**: rework the hero so it presents three products: **Payday loan** (ours), **Business loan**
   and **Personal loan** (partner lenders via Aurix / Knight Fintech). Add a products section and update `/products`.
   **No amounts or rates** for the partner products. It goes **live now** for everyone.
2. **New signup step**: after `/signup/start` (PAN + mobile) and `/signup/otp`, a **3-choice page**. Each card has
   a one-liner and an ⓘ that shows a longer description on hover (and on tap/focus).
   Payday continues today's flow. Business/Personal lead to **our consent screen**, then
   **KFT's Consent API**, then a redirect to KFT.
3. **Who sees it**: **new borrowers** (no application of any status) after OTP. Returning borrowers keep
   today's routing. Every logged-in borrower also gets a **"More loan options" card on `/dashboard`**.
4. **Product**: both partner products use the same KFT UTM link, tagged with `UTMCampaign=business_loan` or
   `personal_loan`. We ask KFT separately for a deep link that preselects the product.
5. **Go-live**: deploy with the feature ON, but the partner options are **active only for an allowlist of
   mobiles** (SSM, initially one tester number). Everyone else sees Business/Personal as **"Coming soon"**,
   with the hover text but no button. KFT production host/secret are swapped in SSM later, with no code change.
6. **Consent text**: KFT's wording from `Onboarding Details.xlsx` row 2, with "Hoora Technologies Limited"
   replaced by **NAVIX Finance Private Limited (DhanBoost)** and links to our `/privacy` and `/terms`.
7. **Blocked customers may be sent to KFT** (a staff block or a blocklist hit does not stop the handover; KFT's lenders decide).
8. **Settings toggle**: ADMIN can switch partner loans on/off in Staff → Admin → Settings (flips `kft-referral`).
9. **Staff**: every handover is stored. It shows in **Customer 360 → Activity**, and a new **Admin dashboard tab
   "Partner loans"** has a **Personal / Business category selector**.

## Assumptions (not separately confirmed: flag if wrong)

- A1. `PartnerCustomerId` = `DB` + our `customerId` (e.g. `DB10234`). `customerId` is derived from the
  login mobile, which matches KFT's permanent mobile↔id binding.
- A2. The mobile sent to KFT is always the **OTP-verified login mobile** read server-side
  (`BorrowerIdentityPort.loginMobile`), never a value from the browser.
- A3. *(Removed: decision 7. Blocked customers are not gated.)*
- A4. Choosing Business/Personal at signup **does not create a DhanBoost application**. Payday creates the
  draft exactly as today. A KFT-only borrower may therefore never appear in the Customers register. The
  admin tab is where they show up (Customer 360 shows the row once they exist as a customer).
- A5. Handover order: **token → consent → UTM → redirect** to `<UTM>&AuthToken=<url-encoded token>`. A new
  token is minted per handover (no caching). The handover API sends KFT no profile data beyond mobile + id.
- A6. The feature flag `kft-referral` is seeded **ON** by migration and ADMIN flips it from Settings (decision 8).
  The SSM allowlist and secret remain the other controls.
- A7. The admin tab shows only **our** side (handovers, consents, failures). KFT's loan status needs
  `fetch_leads`, which doesn't work yet (README §3.4), so there are no approval/disbursal numbers yet.
- A8. Admin sees the full mobile on the Partner loans tab (staff see full mobiles elsewhere).
- A9. TLS: a KFT-only `SSLContext` (JDK default trust + the bundled Sectigo intermediate). No global JVM flag.
- A10. `CLAUDE.md` is **not** edited in this change (it has uncommitted edits of yours). The docs live here.

## Contract (backend ↔ frontend), fixed so the two sides can be built in parallel

Borrower (through the existing BFF catch-all `/api/borrower/applications/[[...path]]` → backend `/api/applications/...`):

```
GET  /api/applications/partner-loans/availability
     → ApiResponse<{ available: boolean }>      // false: flag off | secret blank | mobile not allowlisted
POST /api/applications/partner-loans/handover
     body { product: "BUSINESS"|"PERSONAL", source: "SIGNUP"|"DASHBOARD", consentVersion: string, consentGiven: true }
     → ApiResponse<{ url: string }>               // 422 PARTNER_UNAVAILABLE | PARTNER_NOT_AVAILABLE | CONSENT_REQUIRED
```

Staff (staff BFF already proxies `/api/dashboard/**`):

```
GET  /api/dashboard/partner-loans?product=ALL|BUSINESS|PERSONAL&from=YYYY-MM-DD&to=YYYY-MM-DD   (ADMIN only)
     → ApiResponse<{
         totals: { handovers, uniqueCustomers, sent, failed },          // all scoped to product + range
         byProduct: { BUSINESS: {handovers, sent, failed}, PERSONAL: {...} },
         bySource:  { SIGNUP: n, DASHBOARD: n },
         daily: [ { date, business, personal, failed } ],               // every day in range, zero-filled
         records: [ { id, createdAt, customerId, mobile, partnerCustomerId, product, source, status,
                      errorCode, utmCode, consentAt } ]                // newest first, max 500
       }>
```

## Backend (`backend/`)

- **V117__kft_referral.sql**: table `kft_referral` (`id bigserial pk`, `customer_id bigint not null`,
  `partner_customer_id varchar(40) not null`, `mobile varchar(10) not null`, `product varchar(20) not null`
  CHECK in (BUSINESS, PERSONAL), `source varchar(20) not null` CHECK in (SIGNUP, DASHBOARD),
  `consent_version varchar(40) not null`, `consent_at timestamptz not null`, `utm_code varchar(80)`,
  `status varchar(10) not null` CHECK in (SENT, FAILED), `error_code varchar(80)`,
  `created_at timestamptz not null default now()`). Indexes on `(customer_id)` and `(created_at)`. No FKs
  (repo convention). Then `insert into feature_flag (flag_key, enabled, description, created_at) values
  ('kft-referral', true, '…', now()) on conflict do nothing`. Header comment explains why.
- **`application.yml`** `navix.kft`: `auth-base-url: ${NAVIX_KFT_AUTH_BASE_URL:https://nx-auth-api-uat.aurix-partner.com}`,
  `audience-secret: ${NAVIX_KFT_AUDIENCE_SECRET:}`, `utm-source: ${NAVIX_KFT_UTM_SOURCE:NX}`,
  `partner-code: ${NAVIX_KFT_PARTNER_CODE:NX}`, `api-version: ${NAVIX_KFT_API_VERSION:v3}`,
  `allowed-mobiles: ${NAVIX_KFT_ALLOWED_MOBILES:}` (comma list; blank = everyone). SSM:
  `/navix/dev/navix/kft/audience-secret`, `/navix/dev/navix/kft/allowed-mobiles` (set by the lead, not the build).
- **Package `com.navix.loan.kft`**:
  - `KftProperties`: a `@ConfigurationProperties("navix.kft")` record, registered the same way `PayuProperties` is.
  - `KftClient`: `RestClient` over a JDK `HttpClient` with the KFT `SSLContext` (A9; PEM at
    `src/main/resources/kft/sectigo-ssl2buy-intermediate.pem`, fetched from
    `http://crt.sectigo.com/SSL2BUYEMEARSADomainValidationSecureServerCA.crt` and converted). Timeouts 5 s
    connect / 15 s read. Methods: `token(pcid, mobile)`, `consent(token, pcid, mobile, description, at)`,
    `utm(pcid, mobile, campaign)`. Headers per README §3 (`K-Aurix-Version`, `X-Aurix-PartnerCustomerId`,
    `K-Aurix-AudienceSecretCode`). **The Consent API's token header is untested.** Try `X-Aurix-Token` first
    and `K-Aurix-Token` second against UAT with pcid `NAV1234` / mobile `9561362974` (already bound together
    at KFT), and keep whichever returns 200. Parse `Meta.Success`/`StatusCode`, tolerating a `Result` wrapper.
    Throws a `KftException(code)` on any failure. **Never log the token or the secret.** Log the call, status
    and `Meta.Message` only.
  - `KftReferralService`: `availability(customerId)` per the contract. `handover(customerId, product, source,
    consentVersion)` does A2 → A5, persists a row (`SENT` + `utm_code`, or `FAILED` + error code), and on
    failure throws `BusinessException("PARTNER_UNAVAILABLE", …)` after saving the FAILED row
    (`REQUIRES_NEW` or save-before-throw, so the row survives). `consentGiven != true` → `CONSENT_REQUIRED`.
    `availability=false` → `PARTNER_NOT_AVAILABLE`.
  - **Settings switch**: `KftSwitchService` + `GET/PUT /api/staff/partner-loans-switch` (ADMIN only), modelled on
    `IntakeSwitchService` / `IntakeSwitchController` (`applications-closed`): upsert the `kft-referral` row,
    record who/when, return `{ enabled, configured (secret non-blank), allowlistSize, updatedBy, updatedAt }`.
    Add `kft-referral` to whatever list in `FeatureFlagService` documents the ADMIN-flippable flags.
  - `KftReferralController` at `/api/applications/partner-loans`: `requireRole("BORROWER")`, customerId from
    the actor. Make sure the literal path wins over `ApplicationController`'s `/{id}` mappings, and check
    `SecurityConfig` and `RecoveryAgencyFirewall` (borrower-only, so the agency must not reach it).
  - `PartnerLoansDashboardService` + a mapping under `/api/dashboard/partner-loans`, ADMIN only (follow how
    `RecoveryDashboardService` is exposed and guarded).
  - **Customer 360 Activity**: add `kft_referral` rows to `CustomerService.activity(customerId)` as entries
    reading "Sent to partner lender (Business loan) via Aurix — SENT" (or "FAILED: <code>"), timestamped
    `created_at`, using the existing `ActivityEntry` shape.
- **Tests (unit, no Docker)**: `KftClient` response parsing (success, `Result`-wrapped, failure Meta);
  service gating (flag off, blank secret, allowlist miss, allowlist blank = allow; blocked customer IS allowed); switch service ADMIN-only; URL assembly with a
  token containing `+/=` (must be URL-encoded); FAILED row saved on client failure; dashboard aggregation
  zero-fills days and filters by product.
- Run `./mvnw clean install -DskipTests` then `./mvnw test` (exit code 0). The IT suite needs Docker (not
  available locally; CI runs it).

## Frontend (`frontend/src/`)

- **Copy**: `lib/partner-loans.ts` holds the product list `{ id: "PAYDAY"|"BUSINESS"|"PERSONAL", title, oneLiner,
  details, partner: boolean }`, `KFT_CONSENT_TEXT` (decision 6) and `KFT_CONSENT_VERSION = "kft-2026-12-08"`.
  Draft copy (no numbers):
  - Payday loan: "A short salary advance, repaid in one go on your salary day." Hover: "Our own product.
    Borrow against your salary and repay once on payday. Fully digital, with the full cost shown up front."
  - Business loan: "Funds to run or grow your business, from our partner lenders." Hover: "Offered by
    RBI-regulated partner lenders through Aurix, a platform of Knight Fintech Private Limited. You'll
    complete the application on Aurix; the lender decides approval, pricing and disbursal."
  - Personal loan: "A longer-term personal loan with monthly EMIs, from our partner lenders." Hover: same
    partner disclaimer.
- **API**: in `lib/api/applications.ts`, `partnerLoansApi.availability()`, `partnerLoansApi.handover(...)` and
  `dashboardApi.partnerLoans(params)`, following existing client patterns (unwrap `ApiResponse`, throw
  `ApplicationApiError`).
- **`/signup/start`**: read `?product=payday|business|personal` into the signup draft (`draft.patch({ product })`).
- **`/signup/otp`**: after the session is established and `queryClient.clear()`, call
  `borrowerApi.myApplications()`. If it returns an empty list, `router.replace("/signup/choose")` and stop.
  Otherwise (including errors) keep today's flow. Extract today's "create draft → save slice → completeStep(OTP)"
  into one helper so the choose page reuses it.
- **`/signup/choose`**: three cards, the ⓘ via `components/ui/tooltip.tsx` (it must work on hover, focus
  and tap), preselected from `draft.product`. Payday runs the helper above. Business/Personal, when
  `availability.available`, go to `/partner-loans/consent?product=business&source=signup`. When not available
  they show a "Coming soon" badge and a disabled button. Check that the signup layout's `useJourneyGuard(appId)`
  copes with no app id. If it doesn't, put the page outside the signup layout.
- **`/partner-loans`** (logged-in borrower page; dashboard entry): Business + Personal cards → consent page,
  with the same availability gating.
- **`/partner-loans/consent`**: product summary, the consent text, a required checkbox, then Continue →
  `handover` → `window.location.assign(url)`. Show a busy state and errors (`PARTNER_UNAVAILABLE`: "Our partner
  is not reachable right now, please try again in a few minutes"). Back returns to where the user came from.
- **`/dashboard`**: a "More loan options" card for every logged-in borrower → `/partner-loans` (shows "Coming
  soon" when unavailable).
- **Homepage** (`app/(marketing)/_content/home.ts`, raw HTML): rework the hero to present the three products
  (headline, three product chips/cards, CTA `Apply now` → `/signup/start`). Partner cards link to
  `/signup/start?product=business|personal`, and every partner mention carries "via partner lenders on Aurix
  (Knight Fintech)". Add a "Our loan products" section. **No numbers** for partner products. Keep the existing
  payday figures where they are accurate. Don't hand-edit `marketing-theme.css` (generated). Use existing
  classes or inline styles. Update `_content/products.ts` the same way.
- **Settings**: in `app/staff/admin/settings`, add a "Partner loans (Aurix / Knight Fintech)" card next to the
  applications-closed switch. It has an on/off toggle (confirm dialog), a status line ("Credentials configured" /
  "Not configured", "Allowlist: N numbers" or "Open to everyone") and who changed it last. Client:
  `adminApi.partnerLoansSwitch()` / `setPartnerLoansSwitch(enabled)`.
- **Admin tab "Partner loans"**: register it in `components/staff/dashboard/registry.tsx` (`ADMIN_TABS` +
  `ADMIN_TAB_REGISTRY`) as `tabs/partner-loans-tab.tsx`. It has:
  - a **category selector** (segmented control: All · Personal loan · Business loan) and a date range
    (default last 30 days);
  - **vivid gradient KPI cards** with white text: Handovers (navy), Unique customers (emerald), Sent to KFT
    (teal), Failed (red), From signup vs dashboard (violet). **Hover** shows the exact number plus its
    Business/Personal split. **Click** opens a records drawer filtered to that card, whose row count equals
    the number clicked;
  - a **daily stacked bar chart** (Business / Personal / Failed), with exact counts per day on hover;
  - a **records table** (time, customer id, mobile, product, source, status, error, utm_code) with
    customer id linking to Customer 360.
- Run `npx tsc --noEmit`, `npx eslint .` and `npm test` (exit codes 0).

## Ops / rollout (lead, not the build agents)

1. SSM: `/navix/dev/navix/kft/audience-secret` (UAT secret, SecureString) and `/navix/dev/navix/kft/allowed-mobiles`
   = the tester number.
2. Review, test, commit to `main` (that is the production deploy), and verify the running SHA.
3. Smoke test from the tester's phone: signup → choose → Business → consent → lands on `nx-web-uat`; check the
   row and the admin tab.
4. When KFT sends production values: update `auth-base-url` + secret in SSM, then empty the allowlist (= everyone)
   and restart.
