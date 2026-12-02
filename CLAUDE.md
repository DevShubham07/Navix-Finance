# CLAUDE.md

> **⚠️ Rebrand (2026-07-22): the product is now "DhanBoost" (domain `dhanboost.com`).**
> The user-visible brand across the frontend + backend was renamed NAVIX → **DhanBoost**. The
> **internal namespace is deliberately kept as `navix`** — Java packages (`com.navix.*`), Maven
> modules (`navix-*`), env vars (`NAVIX_*`), SSM paths (`/navix/…`), session cookies
> (`navix_borrower`/`navix_staff`), the DB name, and the seeded staff logins (`*.navix.example`,
> `navixfinance@gmail.com`). The **legal entity** stays `NAVIX Finance Private Limited` (CIN
> `U64990HR2026PTC144926`) — the technology platform; the **lender of record is the NBFC partner
> MLB Securities** (named on the KFS, sanction letter and borrower footer). The **live SES-verified
> email domain is still `navixfinance.com`**, so `aws.md` and the integration guides under `docs/`
> intentionally keep those `navix` identifiers. Logo: the green rupee/growth-arrow art
> (`docs/brand/dhanboost-logo-sheet.jpeg`) — app-icon tile `frontend/public/navix-mark.png` (+ `-64`,
> `src/app/icon.png`, `apple-icon.png`), transparent mark `frontend/public/dhanboost-mark.png`
> (schema.org logo + the PDF-header base64 in `lib/export/brand-mark.ts`). The tile supplies its own
> background, so `.brand-mark--img` / `.logo--img` / `.offer-logo` carry **no** navy plate. Outside
> code: `dhanboost.com` must be SES-verified before `From: @dhanboost.com` mail will deliver.
> Below, "NAVIX" in infra/namespace contexts = the retained internal name; the product is DhanBoost.

Guidance for Claude Code (and any human) working in this repo — the **single onboarding doc**: what
DhanBoost is, the lifecycle, the borrower flow, the staff flow, how to run it, and what is real vs.
deferred. A from-scratch rebuild spec lives in [`docs/PRD_REBUILD.md`](docs/PRD_REBUILD.md).

> Historical database migrations are immutable even where their comments describe an older workflow.
> Where this file and code disagree, **code wins** — fix this file.

## Code-review graph (required for code work)

Use the repository's `code-review-graph` before broad text searches or manual dependency tracing.
For implementation, debugging, refactoring, and review tasks, query the graph first to locate the
relevant symbols, callers, dependents, execution flows, and tests; use ordinary file search only to
fill gaps or inspect exact text. Before reviewing or handing off code changes, run
`code-review-graph detect-changes --brief` (or the equivalent MCP change/review tools) to inspect the
blast radius and test coverage.

The graph is local state under `.code-review-graph/` and is intentionally gitignored. Native Windows
agent hooks call `scripts/code-review-graph-hook.ps1` after edits, a CRG watch daemon refreshes changes
made outside agents, and the git pre-commit hook provides a final incremental update. If the graph is
missing or stale, run `code-review-graph build` once, then `code-review-graph update` as needed. Do not
hand-edit the graph database or commit generated graph artifacts.

---

## Working Agreements

### Asking vs. Assuming
Before implementing any multi-file or multi-step feature, ask clarifying questions about scope,
target branch, and acceptance criteria. Do NOT assume requirements. If a request is ambiguous
(product names, repo names, account names), confirm before researching or coding.

### Shell Environment
This is a Windows machine using Git Bash and PowerShell. Never emit Windows `^` line continuations
in bash commands (use `\`). For curl with file payloads use `MSYS_NO_PATHCONV=1` only on path args,
and prefer `--data-binary @file` over inline bodies to avoid arg-length limits. Avoid PowerShell
here-strings in git commit messages — use `git commit -F <file>` instead.

---

## 1. What DhanBoost is

A salary-linked, single-repayment lending platform (India). A salaried borrower draws a short
advance, pays an upfront fee, and repays **once** on their salary day. All money is **integer
paise**, rounded HALF_UP.

| Rule | Value |
|---|---|
| Eligible limit | **25% of monthly salary**, floored to ₹100 (ADMIN per-customer override wins, V69) |
| Min / max loan | ₹1,000 / ₹10,00,000 |
| Processing fee | **10%** of principal, upfront (minus any repay-now discount, V95) |
| GST | **18% on the fee**, upfront |
| Interest | **1%/day** on principal, for the days actually held (prepay = pay less) |
| Due date | the borrower's salary credit date, the **latest** one ≤ **40 days** after disbursal |
| Grace | per loan (`loan.grace_days`); **0** for everything disbursed/not-yet-due since V91 |
| Late penalty | **2%/day** on principal, capped per loan (`loan.penalty_cap_days`): **90 days** since V110; loans already overdue/closed on 2026-11-30 keep **30** |
| Repayment | one installment — manual UPI/bank + proof, PayU checkout (flagged), or NACH debit (flagged) |

Borrower **receives** `principal − fee − GST` and **repays** `principal + interest` (+ penalty if
late). Risk categories A/B/C/D are staff-only and never change the price. **Maker-checker
separation of duties (SoD)** is a hard requirement throughout.

Monorepo: **backend** Spring Boot 3.4.1 / Java 21, Maven multi-module `com.navix`; **frontend**
Next.js 15.1.12 (App Router, `src/`), React 19, Tailwind 3.4, TypeScript 5.7.

---

## 2. Current state

The full loan lifecycle runs end-to-end in production: one `loan_application` aggregate (§5), a
Next.js frontend behind a BFF (§8), real JWT + Spring Security (§7), real verification providers
(Signzy · Fintrix · Digitap), S3 documents, Aadhaar eSign, and a two-phase borrower journey (intake →
credit sanction → offer journey, §6). Deployed Vercel → ALB → ECS Fargate → RDS/S3/SSM (`aws.md`);
**CI deploys both tiers on every push to `main`**.

Shipped and behind flags (see §12 for each flag's state): PayU repayment checkout, Digio eMandate +
NACH debit, admin customer messaging + templates + repay-now discount + reapply allowance, reference
OTP, admin eSign documents, onboarding waitlist, applications-closed switch. Per-feature history:
[`docs/STATE.md`](docs/STATE.md) (partly stale — trust code first).

**Live landmines — read before you deploy anything:**
- **Every push to `main` is a production deploy** (frontend + backend). There are no path filters;
  use `[skip ci]` in the message for a docs-only commit.
- **eSign refuses to boot without its callback parameters.** `navix.esign.callback-url` +
  `callback-secret` (SSM `/navix/<env>/navix/esign/…`) are mandatory when the provider is `signzy`
  (Signzy rejected 156/156 contracts sent without one, silently, for four weeks).
- **`ProductionConfigGuard` fails closed**: the backend refuses to start with the built-in
  `AUTH_SECRET` (or one < 32 chars), mock OTP, SMS dev-echo, mock eSign, `log` email, Digio mock with
  `digio-mandate` on, or PayU on without credentials / on `test.payu.in` — unless
  `NAVIX_ALLOW_DEV_DEFAULTS=true` (local stacks only).
- **The credit-score auto-reject is suspended** (`bureau-auto-reject`, V64): every bureau result goes
  to a human until the floor (`MIN_BUREAU_SCORE = 550`) is recalibrated against CRIF.
- **A fresh database starts in waitlist mode**: V76 seeds `onboarding-paused` **ON**.
- **The simulation stack holds a copy of real customer data** (`scripts/sim/`, RDS
  `navix-finance-sim`, SSM `/navix/sim/*`). The BFF routes the staff login whose email equals
  `SIM_LOGIN_EMAIL` to `SIM_BACKEND_BASE_URL`; exports are labelled `SIMULATION`. Treat it as PII.

---

## 3. Monorepo layout

```
backend/                       Spring Boot, Maven multi-module (com.navix)
  navix-common/                ApiResponse envelope, BusinessException(422), FeatureFlagService, JwtService,
                               ActorContext/CurrentActor/ActingRole, ports (VerificationPort, EsignPort,
                               MandatePort, LoanDirectory, …), notification events, Masking/Aadhaar utils
  navix-iam/                   staff users, invites, blocklist, expenses, payment settings, feature-flag API
  navix-loan/                  ★ the aggregate: ApplicationStatus, ApplicationFlowService, JourneyService,
                               OfferService, LoanService, LoanMath, RepaymentService, customers, DSA, leads,
                               referral, mandates/debits, PayU, messaging/templates, eSign documents
  navix-collections/           cases, DPD, settlements, collection payments, manual NACH debit, auto-assign
  navix-verification/          Signzy / Fintrix / Digitap / Digio clients behind RoutingVerificationPort
  navix-notification/          events → dispatcher → IN_APP / SMS / EMAIL / WHATSAPP; SES feedback listener
  navix-storage/               S3 presign (/api/storage)
  navix-income-risk/           live: LimitCalculator + RiskAdapter only (rest is legacy, unrouted)
  navix-onboarding/, navix-kyc/ legacy; their routes are denyAll in SecurityConfig — do not build on them
  navix-app/                   ★ the only bootable module: auth, SecurityConfig, JwtAuthFilter, schedulers,
                               dashboard, reports, search, skip trace, BSA, provider workbench, Flyway
    src/main/resources/db/migration/   V1..V116 (the real schema)
  (navix-disbursement/ is a dead directory — only a stale target/, not in the pom)
frontend/src/
  app/(marketing)/             public site — raw-HTML pages from _content/*.ts + marketing-scripts.tsx
  app/(borrower)/              login, /signup/* intake, /loan/* offer journey, dashboard, repay, reloan…
  app/staff/                   the back-office console (§7)
  app/api/                     ★ the BFF (auth/*, borrower/*, staff/*, admin/*, payu/*, storage, contact…)
  lib/api/                     applications.ts (all typed clients), live-journey.ts (borrower seam), bff-*.ts
  lib/auth/rbac.ts             StaffRole, permission tokens, working-role hierarchy (mirrors backend)
  lib/calc/                    frontend loan math (mirrors LoanMath)
  middleware.ts                network guard + /staff/* session gate
docker-compose.yml             Postgres 16 + Adminer
```

---

## 4. Run it locally (Windows)

This machine runs **Postgres on :5433** (a native PG holds :5432 — the untracked
`docker-compose.override.yml` remaps with `ports: !override`) and the **backend on :8090** (Windows
http.sys can reserve :8080). **Java 21** is required (`C:\Program Files\Java\jdk-21`).

```powershell
docker compose up -d                                   # Postgres 16 (db/user/pass: navix) + Adminer :8081
cd backend; .\mvnw clean install -DskipTests           # always clean-install the sibling jars first
# then run the jar with DB_URL=jdbc:postgresql://localhost:5433/navix, DB_USERNAME/DB_PASSWORD=navix,
# -Dserver.port=8090 -Duser.timezone=Asia/Kolkata, NAVIX_SMS_MOCK=true, NAVIX_ALLOW_DEV_DEFAULTS=true
cd frontend; npm install; npm run dev                  # http://localhost:3000, BACKEND_BASE_URL=http://localhost:8090
```

- **`scripts/run-demo.ps1`** is the fully offline stack (no AWS/SSM). `run-local.ps1` and the
  compose override are local-only — never commit them.
- **`frontend/.env.local` points at production.** Override `BACKEND_BASE_URL` in-process for a local
  run and prove the target before logging in.
- Flyway applies every migration on boot; Swagger at `/swagger-ui.html`.
- **Demo logins:** borrower `/login` → any 10-digit mobile; with `NAVIX_SMS_MOCK=true` the OTP is
  **`123456`**. Staff `/staff/login` (email + password). V92 blanked the published seed passwords;
  on the offline stack restore them with `scripts/restore-demo-logins.sql`.
- **Seed data:** `scripts/seed-demo-data.ps1` (+ `seed-demo-sql.sql`) is **stale** (fails at
  submit-kyc and calls retired endpoints) — insert rows directly for targeted tests.

**Tests**
```powershell
cd backend; .\mvnw test                     # unit suite, no Docker
.\mvnw -pl navix-app -Pit test              # Testcontainers IT — needs Docker; CI runs it. It is the only
                                            # guard for Spring wiring breaks that pass unit tests.
cd frontend; npx tsc --noEmit; npx eslint .; npm test   # typecheck, lint, vitest
npm run test:e2e                            # Playwright against an already-running stack (E2E_BASE_URL)
```
CI runs the backend unit + IT suites and frontend `tsc` + ESLint; it does **not** run vitest,
Playwright or `next build` (Vercel builds). ⚠️ Running `npm run build` while `npm run dev` is up
corrupts `.next` (`Cannot find module './638.js'`) — kill dev, delete `.next`, restart.

---

## Verification Rules

Never report tests or builds as passing based on grepped output — always check the actual exit
code (`echo $?` or `set -o pipefail`). Run typecheck + lint before every commit. Never claim a
deploy succeeded until you have verified the running image/commit SHA matches what was just
pushed.

---

## 5. The lifecycle (the spine)

One aggregate — a `loan_application` row with one `status`, validated by
`ApplicationStatus.canTransitionTo` and logged to the append-only `application_event` (which also
records `acting_role`, V78). **No stage-skipping.**

| From | To |
|---|---|
| DRAFT | KYC_PENDING, PRE_APPROVED, REJECTED, CANCELLED |
| KYC_PENDING | CREDIT_EXEC_PENDING, KYC_APPROVED, KYC_REJECTED, REJECTED, CANCELLED |
| KYC_APPROVED | CREDIT_EXEC_PENDING, SANCTIONED, REJECTED, CANCELLED |
| PRE_APPROVED | SANCTIONED, DISBURSEMENT_PENDING, REJECTED, CANCELLED |
| CREDIT_EXEC_PENDING | SANCTIONED, REJECTED, CANCELLED |
| SANCTIONED | DISBURSEMENT_PENDING, REJECTED, CANCELLED |
| DISBURSEMENT_PENDING | DISBURSED, REJECTED |
| DISBURSED → ACTIVE → CLOSED / OVERDUE; OVERDUE → CLOSED / DEFAULTED; DEFAULTED → OVERDUE / WRITTEN_OFF | |

Retired values stay in the enum/CHECK for historical rows only: `REVIEW_PENDING`,
`CREDIT_EXEC_APPROVED`, `CREDIT_HEAD_PENDING`, `CREDIT_HEAD_APPROVED`, `ACCOUNTANT_PENDING`.
`DISBURSEMENT_FAILED` has an outbound edge (`retry-disbursement`) but **nothing transitions into it**
— a dead state; do not build on it.

**Credit.** `CREDIT_EXEC_PENDING` is the single credit stage. The Credit Head assigns to self or an
**ACTIVE** Credit Executive and may reassign (keeps the stage and any review data). The Head can
decide any file; an Executive only files assigned to them; ADMIN keeps oversight. Decisions:
`sanction` (amount + repayment date → `SANCTIONED`; refused while an `AADHAAR_DUPLICATE` review is
unresolved), `reject-lead` (30-day cooling-off), `mark-pending` (park and ask for a document).

**Disbursement (no accountant hop since V47/V48).** The Disbursement Head makes the transfer and
records its id: `DISBURSEMENT_PENDING → DISBURSED → ACTIVE`, writing `loan.disbursal_txn_ref`; an
accept without `txnRef` is `TXN_REF_REQUIRED`. ADMIN may force `SANCTIONED → DISBURSEMENT_PENDING`.
Every newly disbursed loan is auto-assigned to a collections officer (`CollectionAutoAssigner`).

**Offer journey (`SANCTIONED`).** The borrower walks `OfferStep` (§6); confirming the disbursal
account routes to `DISBURSEMENT_PENDING` — unless `digio-mandate` is on and the customer holds no
usable UMRN, in which case the registered mandate hands the file off. A sanction never expires.

**Collection → Recovery handover (V108, manual since V111).** Nothing moves to Recovery by itself. The
stage is **stored** on the case (`collection_case.sent_to_recovery_at`; `navix-common` `CollectionStage`,
mirrored in `frontend/src/lib/collections/stage.ts`): every case is **Collection** until the **Collection
Head (or ADMIN) sends it to Recovery** — `POST /api/collections/recovery/send {loanIds, note}` (DPD register
bulk action, or the Customer 360 Collections tab). Only a LIVE loan **more than 6 days past due**
(`RECOVERY_START_DPD = 7`) can be sent; others come back in `skipped` (`NOT_ELIGIBLE_FOR_RECOVERY`,
`LOAN_NOT_LIVE`, `ALREADY_IN_RECOVERY`). The Collection Head/ADMIN can **recall** a case with a reason
(`POST /api/collections/cases/{id}/recall`; the agency loses reach at once). Every send/recall — and, since V112, every assign, interaction, payment, settlement and debit action — is appended
to `collection_stage_event` (`GET …/cases/{id}/stage-history`). **Pay link** (`POST …/cases/{id}/pay-link`, `PayLinkService`) re-sends the existing `PAYMENT_OVERDUE`/`PAYMENT_DUE_SOON` reminder (no new DLT template), 08:00–19:00 IST only, once per case per IST day. **Complaints** (V113, `ComplaintService`): borrower `POST/GET /api/applications/complaints`, staff `/api/collections/complaints`; a `HARASSMENT_CONDUCT` complaint can't be resolved by the staffer it names; `COMPLAINT_RAISED` is IN_APP to Admin + Collection Heads. V111 kept in Recovery only the cases the
agency already held (a recovery officer set); the rest went back to Collections. V115 then recalled those live carry-overs too (newest send by `SYSTEM`; a `RECALLED` trail row each), so the agency holds only cases a person sent. One `collection_case`, two
officer slots: `assigned_officer_id` = collection officer, `recovery_officer_id` = recovery officer (null =
the Recovery Head's "Unallocated"; cleared on send and on recall). **Collections keeps working a case after
sending it** — Collection Head/Executive act on both stages through their own slot (each Head assigns its own
team; ADMIN's slot follows the officer's role). The agency acts only on sent cases (`COLLECTION_STAGE`
otherwise) and its lists (worklist, settlements, payments, officers) are pinned to them server-side. **Money
on a recovery-stage loan is never the agency's call** (`CollectionsService.assertMayApprove`,
`RECOVERY_ADMIN_APPROVAL`): settlements are approved/rejected and settlement payments released by **ADMIN**
(Settlements page, `recovery:approve`) — not the Collection Head either; every other payment goes straight to
the Accountant (or ADMIN). A send notifies the Recovery Heads (`CASE_SENT_TO_RECOVERY`); the `TO_STAGE_*`
policies reach both Heads on a recovery case and `TO_STAGE_APPROVERS` = Collection Heads, or ADMINs on a
recovery case. The **Hard Recovery dashboard** (everything sent to Recovery is labelled "Hard Recovery") (`GET /api/dashboard/recovery`, `RecoveryDashboardService`) is the
Admin overview's "Recovery" tab and the Recovery roles' Dashboard: book/unallocated/NPA, recovered ₹ (paid on
or after the day the case was sent), closed while in recovery, sent per day, the handover funnel,
per-executive table and an act-first list.

**Repay → close.** Manual payments go `PENDING_VERIFICATION` → Accountant **verify / reject**. A
**PayU** payment and a **NACH** debit are recorded `VERIFIED` in one step (gateway- or
bank-confirmed). When the penalty-aware outstanding reaches 0, the loan closes and
`closeForLoan` moves the application `ACTIVE/OVERDUE → CLOSED`. An approved settlement caps the
payable and closes the loan when met. **Close at amount paid** (`GET/POST /api/collections/cases/{id}/settle-at-paid {note}`,
`SettlementService.settleAtPaid`): on a part-paid live loan the Collection Head (Collection-stage case) or ADMIN (any
case; the only one on Recovery) records the verified amount paid as an APPROVED settlement in one confirmed step
(decider = proposer = approver — the deliberate SoD exception, reason required, trail row `SETTLEMENT_APPROVED`) and the
loan closes `SETTLED`; refused while a proposal is pending or money is in flight (`NocService.moneyInFlight`). No
SETTLEMENT_APPROVED message (its copy says "pay it"); LOAN_CLOSED + the settlement letters follow as usual. UI:
`components/staff/collections/settle-at-paid.tsx` — the Collections-tab card and the detail popup's header button.
**Revenue Performance** (`DashboardService.daily`) books the PF on the disbursal day and, at closure, only the
interest/penalty actually received above the principal (`earnedOnClosure`) — a waiver is never revenue. The audit action tells the two apart: `REPAID` ("Loan fully
repaid") vs `SETTLED` ("Closed by approved settlement of ₹X", `closeForLoanBySettlement`); both send
LOAN_CLOSED. Settlement closures before this change read `REPAID` — V109 appended a `CLOSURE_CORRECTED`
row to each; the `settlement` table stays the source of truth.

**Loan letters & the NOC (V106).** Three PDFs (`navix-loan/.../pdf`, shared look in `LetterPdf`):
the **Settlement Letter** (`GET /api/loan/{id}/settlement-letter`, from approval onwards — dues on the
approval day, settlement figure, waiver, paid, balance) and, once CLOSED, the **NOC** or — for a loan
closed by settlement — the **Settlement Closure Letter** (`GET /api/loan/{id}/closure-certificate`).
Downloadable on the borrower dashboard + Past loans and the staff Customer 360 loan card (+ Settlements
page rows). The NOC download is refused (`NOC_NOT_READY`) while `NocService.holdReason` finds anything
unreconciled: a `PENDING_VERIFICATION` payment, an open PayU order or unresolved PayU review row, a
NACH debit in flight / `FAILED_TECHNICAL`, a pending collections payment, a balance above 0, or
an approved settlement below what was actually paid (`SETTLEMENT_NEEDS_REVIEW` — the settlement
letter download refuses the same).
**Auto-NOC:** closing stamps `loan.noc_due_on` = max(closedOn, today) + 2; `NocDispatchScheduler`
(11:00 IST, flag `noc-auto-send`) e-mails it (`LOAN_NOC_ISSUED`, IN_APP + EMAIL, PDF attached) once the
checks pass, retrying daily and recording `noc_hold_reason`; `noc_sent_at` is set once, by a guarded
UPDATE. The LOAN_CLOSED e-mail no longer attaches it. Loans closed before V106 have no `noc_due_on`
and are never auto-sent. **Every generation is filed in the application's documents**
(`LoanLetterArchive`, doc types `SETTLEMENT_LETTER` / `NOC` / `SETTLEMENT_CLOSURE_LETTER`, S3 +
the newest row refreshed in place; filing the NOC withdraws a `SETTLEMENT_CLOSURE_LETTER` row and vice
versa — one closure document per loan). Both settlement letters list "Payments received" (date, mode,
reference, amount — `RepaymentService.verifiedPaymentLines`); the NOC states the total only. The
LOAN_CLOSED in-app/e-mail copy follows the action (`SETTLED` → Settlement Closure Letter, never "NOC");
the SMS/WhatsApp wording is template-locked. Loans closed before V106: ADMIN → Settings → "Closure letters for
past loans" files their NOC / Settlement Closure Letter + Settlement Letter in batches (`/api/admin/loans/closure-letters[/backfill]`, sends nothing,
skips loans with unreconciled payments).

**What was sent (V107).** Every e-mail attachment is copied, before the send, to
`notifications/<notification id>/<file>` in S3 (`EmailAttachmentArchive`; never overwritten) and
described on `notification_delivery.attachments` (name, type, size, SHA-256, S3 key). Customer 360 →
Communication → "Messages sent" lists every message sent to the customer with its per-channel outcome
and downloads the exact file an e-mail carried (`GET /api/customers/{id}/sent-messages`).

**NACH debit (`digio-debit`, off).** `MandateDebitScheduler` presents at **DPD 1, 3, 5, 9** (10:00
IST); collections staff can present manually **from the due date on** (`LOAN_NOT_DUE` before;
`POST /api/collections/loans/{loanId}/debit`, `mandate:debit`, executives only on their own cases) — the
"Debit now" panel of the Mandate tab, reached from the **Mandates & debits** page, which Collection Head,
Collection Executive (own cases only, `MandateDashboardService.scoped`) and ADMIN can open. The debit's
`frequency` is read from the mandate at Digio (`DigioMandateClient.debitFrequencyFor`; HDFC mandates are filed
Monthly and an `adhoc` debit on them is refused), falling back to the UMRN-prefix filing rule. A second,
**reconcile-only pass at 15:30 IST** (`afternoon()`) also re-reads up to 50 stale mandates from Digio
(`MandateService.refreshStale`: pending past `expire-in-days`, ACTIVE not yet `register_success`; gated by
`digio-mandate`). A mandate revoked/cancelled at the bank or by us is `REVOKED` (V116; `cancelled_at` = we did
it). Digio's error `message` is logged with digit runs masked. Double-debit guards: `uq_mandate_debit_in_flight`
(V84) + an advisory lock; caps 4 attempts per loan, 3 presentations per row. Outcomes come from a
**polling** reconcile pass (50 rows/run) — **there is no Digio webhook receiver**. Re-presentation
uses a terminal **denylist** (`DebitService.TERMINAL_MARKERS`, matched on code and reason): an
unseen failure code is retried. `mandate_debit.updated_at` on an open row means "last attempted".
Staff (Heads/ADMIN) can **cancel an ACTIVE mandate** (V88; refused while a debit is in flight) and
**change the mandate account** (penny-drop through `VerificationPort`, then withdraw every old
mandate, then re-invite). Not built: UPI AutoPay, mandate amendment, settlement reconciliation.

**Reborrow.** `ApplicationFlowService.reborrow` mints a **new** application for a borrower with a
**CLOSED** loan (else `NO_PRIOR_LOAN`), reusing the saved profile — salary day, KYC, sanction
ceiling, DigiLocker evidence, references, disbursal account. Never carried: the
eSign, the **selfie** and the **geo address** (retaken on every reborrow), and the Aadhaar number — the
reborrow's offer journey asks for it (`OFFER_AADHAAR`, `/loan/aadhaar`) and compares it with the earlier
sanctioned file (mismatch → `FRAUD_REJECTED` under `bre-aadhaar-mismatch-reject`). Standing (`isDisqualifiedByHistory`: repaid > 5 days late or never fully repaid) is the
**only** gate — disqualified → auto-reject (`PAST_DELINQUENCY`, no time box, bypassed only by an
ADMIN one-use **reapply allowance**); clean → `PRE_APPROVED` → `SANCTIONED` via
`carryOverForReapply`. The best unlocked **repay-now discount** offer is pinned on the new file.
Blocked while a live application/loan exists. Old cases with no Aadhaar number on any of their profile rows or no structured communication address (V114) are refused `PROFILE_INCOMPLETE` (`ProfileCompletionService`; not applied to the delinquency auto-reject) until they add them; `/reloan` shows the completion card inline.

**Invariants**
- Every assignment, reassignment and decision is appended to `application_event`.
- **Grace is per loan** (`loan.grace_days`, V90), stamped at disbursal from
  `LoanMath.SALARY_GRACE_DAYS` (**0** since V91). Loans already due or closed on 2026-10-24 keep 1.
  Changing the constant never touches an existing loan.
- The DPD bucket is computed on read, never stored.
- Signed loan terms are locked after eSign; editing a verified profile field re-triggers that check.

---

## 6. Borrower flow

Seam: `frontend/src/lib/api/live-journey.ts`. The borrower can only call borrower actions
(`requireRole("BORROWER")`), and everything they read is ownership-checked.

1. **Login** — `/login`, mobile + OTP (SMS + WhatsApp `dhanboost_otp`) or mobile + password
   (Turnstile). Cookie `navix_borrower`; identity = a numeric `customerId` derived from the mobile.
2. **Gates** — `onboarding-paused` on and no loan → one-form waitlist at `/apply` ("under review");
   `applications-closed` → `/applications-closed`; self-employed → `/signup/self-employed` (90-day
   block); any auto-reject → `/application-rejected` (never shows the reason).
3. **Phase-1 intake (`/signup/*`, `DRAFT`)** — `start` → `otp` → `set-password` (optional) →
   `employment` → `employer` → `email` (personal + official, both OTP-confirmed) → `bank` →
   `payslips` → `aadhaar` → `pan-card` → `consent` → `submitted`. Resume is answered server-side
   (`GET …/journey`). External verification APIs fire at `consent` (PAN, email, bureau, salary,
   employment); a CRIF KBA challenge sends the borrower to `/credit-question`.
   - `aadhaar`: typed 12-digit number (Verhoeff, stored in full, `INVALID_AADHAAR`) + both card sides
     (`AADHAAR_CARD_FRONT/BACK`); `pan-card`: `PAN_CARD_FRONT/BACK`. Photos or PDFs, optional file
     password. `submit-kyc` refuses (`KYC_INCOMPLETE`) until PAN/EMAIL/BUREAU/SALARY were attempted and
     the number + four images are on file. The number is **locked** (`AADHAAR_LOCKED`) once a provider
     has read it or the file leaves `DRAFT`.
   - **Profile completion (V114):** old cases add the Aadhaar number (Verhoeff, locked, 5 tries/day, a mismatch or duplicate only raises a REVIEW row, never a reject) and a structured communication address from a dashboard card, the profile page and the `/loan/address` step (house no. + PIN required; a failed save offers "Skip for now"); staff add both in Customer 360 → Addresses. The KFS prints the structured address.
   - **Fraud rules:** typed Aadhaar vs the masked Aadhaar from PAN/DigiLocker (`Aadhaar.matchesMasked`)
     and entered DOB vs DigiLocker DOB (1 Jan → year only) — a mismatch auto-rejects as
     `FRAUD_REJECTED` (365 days). A number another customer holds is accepted but flagged
     (`AADHAAR_DUPLICATE` REVIEW, staff-only, blocks `sanction`); at `submit-kyc` a number already on
     another customer's **submitted** file auto-rejects `AADHAAR_DUPLICATE` (permanent). Staff see the
     full number; the borrower sees only "rejected".
4. **Credit** — `KYC_PENDING` → Credit Head assigns → the Executive's decision is final (§5).
5. **Phase-3 offer journey (`/loan/*`, `SANCTIONED`)** — `amount` (≤ sanctioned ceiling) →
   `repayment-date` (preselected, locked) → `aadhaar` (only when the file has no number — a reborrow) → `digilocker` (manual Aadhaar upload fallback; 5 consent
   sessions/24 h) → `references` (two; OTP-confirmed when `reference-otp` is on) → `summary` →
   `selfie` (Digitap Face Liveness v4, Signzy liveness fallback; never blocks) → `address` (geolocation
   reverse-geocode, **mandatory** — no typed fallback; `LOCATION_REQUIRED` without coordinates) → `sanction-letter` (KFS PDF + Aadhaar eSign redirect, drawn
   signature fallback) → `sanctioned` 🎉 → `disbursal-account` (₹1 penny drop unless this account was already
   verified on the file; 3 fails, provider errors included, = 12 h lock; cancelled-cheque/passbook fallback.
   **AA payout lock** (`bre-aa-payout-lock`, default on, only while `aa-enabled` is on): the payout account
   must be one in the customer's newest PASS AA consent on any file (last 4 + IFSC bank code — AA numbers
   are masked; the borrower types the full number); none → `AA_REQUIRED` + a "Connect my bank" card
   (`/bank-connect?appId=N&then=payout`); another account → `ACCOUNT_NOT_AA`, no strike; no "different
   account" option. With the rule off: confirm the salary account or enter a new one, as before) → `mandate` (Digio, only when
   `digio-mandate` is on and no usable UMRN).
6. **Track** — `/loan/status` polls the status + audit trail.
7. **Active loan** — `/dashboard` shows net disbursed, the salary-linked **due date**, total repayable.
8. **Repay** — `/repay` quotes today / due-day balances (prepayment-aware) and offers PayU "Pay now"
   when `payu-repayment` is on (card fee 2.36% passed through), or manual UPI/bank + screenshot proof.
9. **Reborrow** — `/reloan` → `borrowerApi.reborrow()` (§5).
10. **Account menu** — Past loans (`/loans`), Past transactions (`/transactions`), Support,
    Settings (notification preferences), Profile (self-edit non-identity fields), Sign out.

---

## 7. Staff & admin

**Staff and borrower auth are separate namespaces** — different endpoints, cookies, JWT audiences.

| | Borrower | Staff / Admin |
|---|---|---|
| Login | OTP (`/api/auth/borrower/otp/request` → `/login`) or `/password-login`; forgot/reset link | `POST /api/auth/staff/login` (email + password); forgot/reset link; invite accept |
| Token | HS256, audience `borrower`, sub = customerId, **7 days** | audience `staff`, sub = staffId, role + `sid` claim, **1 day** |
| Cookie | `navix_borrower` `{token,id,customerId,name,mobile}` | `navix_staff` `{token,id,name,role,sim?}` |
| UI | `/login` → `/dashboard` | `/staff/login` → `/staff/dashboard` (DSA → `/staff/dsa/leads`) |

- The BFF stores the JWT in its httpOnly cookie and forwards `Authorization: Bearer`; `JwtAuthFilter`
  populates `ActorContext`; services call `requireRole(...)`; SoD is checked as described in §12.
- **One live staff session per staffer** (`StaffSessionRegistry`): a second login without `force` →
  `SESSION_CONFLICT`; disabling a user or changing their role revokes the session.
- Sign-in throttle: 3 wrong passwords per 15 min → 30 s cool-off (`TOO_MANY_ATTEMPTS`; successes
  don't count). Passwords: ≥ 8 chars, ≤ 72 bytes, with a letter, a digit and a special character
  (`PasswordPolicy`; staff "create account" checks only the length). Turnstile on both password logins and both forgot-password forms.

**Roles** (`StaffRole`, mirrored in `frontend/src/lib/auth/rbac.ts`):

| Role | Does |
|---|---|
| `CREDIT_HEAD` | assign/reassign credit files; reject a lead; works as Credit Executive for files assigned to them |
| `CREDIT_EXECUTIVE` | **the final credit decision** on assigned files (sanction / reject / park); holds `kyc:approve` |
| `DISBURSEMENT_HEAD` | transfer + release with a txn id; mandate overrides; settle referral payouts |
| `ACCOUNTANT` | verify / reject repayments; resolve PayU review rows; transactions ledger |
| `COLLECTION_HEAD` | assign cases, approve/reject settlements and field payments, Loans register, skip trace, mandates console |
| `COLLECTION_EXECUTIVE` | only their own cases (`CASE_NOT_ASSIGNED` otherwise): interactions, payments, settlement proposals, manual debit |
| `RECOVERY_HEAD` | **external recovery agency** (one agency) working the cases the **Collection Head sends to Recovery** (only loans **more than 6 days past due, DPD 7+** can be sent): assigns recovery cases, proposes settlements, **creates / invites / enables / disables its own Recovery Executives** (Staff → Recovery team; `StaffService`/`InviteService` allow that role only; the agency never sees invite tokens, and a Recovery Executive invite is refused — at issue and again at accept — for any address that already has a staff account, any letter case, so it can never rewrite an existing account). Never approves money. Dashboard = the Recovery dashboard |
| `RECOVERY_EXECUTIVE` | the agency's field staff: only the recovery cases they hold as recovery officer |
| `TELECALLER` | lead list + call logs + remarks; no lifecycle authority |
| `DSA` | external agent: own leads only; 3.5% of net disbursed on the lead's first loan, payable once repaid |
| `ADMIN` | oversight; bypasses role checks and the credit SoD, so may walk a loan solo by switching working role; corrections, flags in Settings, reports, messaging, eSign documents |

> **⚠ The recovery agency is firewalled by an ALLOWLIST** (`navix-app` `RecoveryAgencyFirewall`, after
> `JwtAuthFilter`): a token whose REAL role is `RECOVERY_*` reaches only auth, own profile, notifications,
> preferences, feature flags, storage, `/api/collections/**`, `/api/dashboard/recovery`, `/api/customers/**`,
> `/api/applications/**`, `/api/loan/**`, global search, skip trace, and `/api/staff` + `/api/staff/{id}` +
> `/api/staff/invites` (team management) — everything else is `403 AGENCY_FORBIDDEN`, and a few
> whole-book paths inside those areas are denied too (credit queue, stats, customer export, collection
> handover, PayU review). Inside, data is the **live recovery book** (`CollectionCaseDirectory.recoveryBook*`:
> ACTIVE/OVERDUE/IN_COLLECTIONS loans whose case was sent to Recovery; a Recovery Executive only their cases): `CustomerService.scope`,
> `RepaymentService.requireReadableLoan`, `CollectionsService.requireAgencyReach`, and the settlements /
> payments lists (live loans only). A customer drops out of reach when the loan closes. Writes inside
> `/api/customers`, `/api/applications` and `/api/loan` are deny-by-default for the agency (only a remark or
> a call log on its customers). The agency never approves/rejects settlements or releases/validates
> payments (approver lists are COLLECTION_HEAD + ADMIN), never presents or cancels a NACH debit, and never
> invites, cancels or re-accounts a mandate. **A new endpoint is closed to the agency by default — add it to
> the allowlist only if the agency's work needs it, and scope it.**

> **⚠ `DSA` is an authz *exclusion*, not just an absence of permissions.** Several controllers gate
> with a deny-list (`requireStaff()` rejects only BORROWER/ANONYMOUS), so a new role is
> open-by-default there. `DSA` is explicitly rejected in `CustomerController.requireStaff`,
> `ApplicationController.{requireStaff, requireBorrowerOwnsOrStaff}`,
> `DecisionHistoryController.requireStaff`, `CustomerService.{list, detail}`,
> `ApplicationFlowService.search`, `GlobalSearchService.requireSearchingStaff`, the loan reads, and
> skip-trace/BSA reads. **If you add another staff-open surface, add the DSA rejection too** —
> `hasRole("STAFF")` in `SecurityConfig` is audience-level and a DSA token satisfies it.

**Permission tokens** (`rbac.ts`; backend guards mirror them): `kyc:approve`, `loan:review`,
`loan:approve` (gates **assignment**), `loan:disburse`, `loan:activate`, `loan:pipeline`,
`loan:register`, `collections:manage`, `collections:interact`, `collections:overview`,
`staff:manage`, `customer:view` (all but DSA), `customer:view:all`, `customer:assign`,
`customer:manage`, `document:upload`, `leads:manage`, `leads:import` (every role), `referral:payout`,
`mandate:override` (this application's own newest `BANK_UNSUPPORTED` attempt only), `mandate:debit`,
`verification:retry`, `dsa:portal` (DSA only — not ADMIN), `dsa:manage`, `waitlist:view`,
`message:send`, `recovery:dashboard` (ADMIN), `recovery:approve` (ADMIN — recovery-stage money),
`recovery:team` (RECOVERY_HEAD). The Admin working role uses the narrower `ADMIN_ROLE_PERMISSIONS` set.

**Working role (switcher).** A header pill picks the working role: ADMIN → Admin (default), Credit
Head, Credit Executive, Disbursement Head, Accountant, Collection Head, Collection Executive,
Recovery Head, Recovery Executive, Telecaller (never DSA); CREDIT_HEAD / COLLECTION_HEAD /
RECOVERY_HEAD → Head/Executive; others fixed.
Each working role shows only its own tabs and buttons. Stored in localStorage
`navix-staff-working-role:<staffId>`, sent as `X-Acting-Role`, validated by `ActingRole.normalize`
(illegal values ignored). **Authorization stays on the real JWT role**; `effectiveRole()` only
scopes lists. The timeline reads "by Meera Krishnan · ADMIN (as Credit Executive)". Spec:
[`docs/design/claude-design-role-modes.md`](docs/design/claude-design-role-modes.md).

**Console pages** (`components/staff/staff-nav.ts` is the single nav + gate list, shared by the
sidebar and Cmd/Ctrl+K search):
- *Overview:* dashboard (Admin tabs: snapshot, team, calendar, India map, company-wise, staff
  reports, collection allocation; per-role views; monthly targets), staff performance, my decisions.
- *Customers & credit:* `/staff/applications` (the one stage console, rendered per working role),
  customers register (`?seg=` lifecycle segments) + customer 360 (pop-up and
  `/staff/customers/[id]`, 22 tabs: Customer, Loan, Disbursal, Repayment, Collections, Third-party
  logs, Banking, Account Aggregator (consent, CT003 pulls and the stored Digitap type3 report rendered —
  `GET /api/applications/{id}/verify/aa/report/{txnId}`, staff roles only, trimmed server-side, annotated
  with the holder-vs-PAN name match and a salary-account check; "Check balance (CT035)" = a periodic pull
  with `template=CT035`, once per IST day, only when the consent carries CT035; "Send link to customer" = resume link
  check `BANK_AA` → `/login?next=/bank-connect?appId=N`, a standalone borrower page usable at any live
  stage, sendable by credit, collections and ADMIN), Credit report, BRE, AI Analyzer, Journey, References, Documents, Addresses, Dedupe,
  Communication, Activity, Sanction, Follow-ups, Mandate, Verifications), all applications,
  rejections, **Account Aggregator register** (`/staff/account-aggregator`, every AA consent attempt —
  `GET /api/applications/aa-connections`, Credit Head / Collection Head / ADMIN; "Open report" per row), onboarding waitlist, blocklist, customer messages, templates. **Blocklist and
  "Block customer" are one block (V103):** a customer is blocked for new applications and reborrows
  when they hold a `BLOCKED_BY_STAFF` row **or** any of their identifiers (login + profile mobile,
  PAN, Aadhaar, salary / payout account — `CustomerBlocklistKeys`) is an active `blocklist_entry`
  (`ApplicationFlowService.assertNotBlocked`, same neutral `NOT_ELIGIBLE` message). Files already in
  progress are not touched. Values are stored normalised (`BlocklistKey`), (type, value) is unique.
  "Block customer" writes every identifier as an entry linked by `customer_id`; unblocking a customer
  clears every matching entry; removing a customer's last linked entry on the blocklist page lifts
  their staff block (`BlocklistEntryRemovedEvent`). `DEVICE` entries match nothing (no device id is
  captured).
- *Leads & sales:* leads, telecalling, leads dashboard, lead import (CSV/XLSX via S3, background
  job), referral payouts.
- *Collections:* Loans register, DPD buckets worklist (Upcoming, 1–7, 8–30, 31–60, 61–90, 90+),
  Mandates & debits, settlements, refunds owed (NACH overpayments). (The `settlements/dashboard`
  folder in the working tree is untracked and has no backend endpoint — not shipped.)
- *Finance & reports:* transactions ledger, company expenses, **Reports** (45 reports in 10 groups,
  CSV + typed Excel (`GET /api/reports/{key}/xlsx`, `ReportXlsxWriter`) + branded PDF from one server table; the Collection Head may run `enach-status` only (Excel on Mandates & debits); groups live in both `ReportService` and
  `lib/reports/categories.ts` — change together) + customer data export (field picker;
  `includeIdNumbers` returns full Aadhaar/PAN/UAN/account, logged).
- *DSA:* my leads, my earnings.
- *Team & settings:* staff, DSA admin, invites, Provider API dashboard (call history filters by
  application **or customer id**), eSign documents, **BRE rules**
  (`/staff/admin/bre`, ADMIN: every auto-reject / auto-accept rule with its on/off switch and editable
  numbers, the Customer-360 advisory rules, read-only review/always-on checks, and links to the intake
  gates), Settings (onboarding-paused, applications-closed, PayU gateway, company payment block).

Settlement and repayment approvals enforce **SoD** (proposer ≠ approver) server-side. Staff screens
carry ⓘ info-tooltips (`components/ui/tooltip.tsx`).

---

## 8. Frontend architecture

- **Route groups:** `(marketing)` public site (pages are generated raw-HTML strings in
  `_content/*.ts`, rendered via `MarketingHtml`, behaviour in `marketing-scripts.tsx`), `(borrower)`,
  `staff/`.
- **Middleware** (`src/middleware.ts`): (1) **network guard** (`lib/network-guard.ts`) — non-India
  (`x-vercel-ip-country`, Vercel-only) and VPN/proxy/Tor (proxycheck.io, `PROXYCHECK_API_KEY`) →
  `/network-blocked` (403) or a `NETWORK_BLOCKED` envelope on `/api/*`; fails open on vendor errors;
  clean verdict cached 30 min in the IP-bound HMAC cookie `dbx_net_ok`; verified Google/Bing/Apple
  crawlers pass (`lib/verified-crawlers.ts`, fails closed); `NETWORK_GUARD_DISABLED=true` kill
  switch; (2) `/staff/*` gate — decodes the cookie JWT `exp` (no signature check), redirects to
  `/staff/login?redirect=` and deletes a bad cookie. Real RBAC is server-side. `/api/payu/*` and
  static files are excluded.
- **BFF:** every backend call goes through `src/app/api/*` route handlers (optional catch-alls
  `[[...path]]`; `borrower/loan` and `staff/loan` use `[...path]` with a POST allow-list regex).
  Shared helpers `lib/api/bff-session.ts` (cookies) and `lib/api/bff-proxy.ts` (`proxyToBackend`
  forwards Bearer, `X-Request-Id`, `X-Acting-Role`; 502 `BACKEND_UNREACHABLE`; `rejectCrossSite` login
  CSRF guard). `api/payu/return` (303 back to `/repay?order=`) and `api/payu/webhook` are anonymous.
  `lib/api/sim-routing.ts` routes the simulation login (§2).
- **Typed client:** `lib/api/applications.ts` (`borrowerApi`, `journeyApi`, `verificationApi`,
  `offerApi`, `staffApi`, `customersApi`, `collectionsApi`, `dashboardApi`, `reportsApi`, `adminApi`,
  `mandatesApi`, `customerMessagesApi`, `esignDocsApi`, …) unwraps `ApiResponse<T>` and throws
  `ApplicationApiError` with `error.code`. Money helpers `rupeesToPaise` / `paiseToINR`. React Query
  for server state; Zustand only for the signup draft.
- **Security headers** (`next.config.mjs`): CSP (Turnstile, GA, S3, `*.signzy.app` frames,
  `form-action` PayU), Permissions-Policy (camera for Signzy liveness, geolocation self), HSTS 2y,
  `X-Frame-Options SAMEORIGIN`; host `staff.dhanboost.com` redirects non-staff paths to `/staff`.
- **Design system:** **Inter** for every face (`font-serif` = display weight, `font-mono` = tabular
  figures), navy `#0C2540`, accent **emerald `#14A06B`** (the token is still *named* `gold`), cream
  `#FDFBF6`; type scale at 80% (body 12.8px) via tokens. Tokens in `tailwind.config.ts` +
  `globals.css :root`; component classes `.btn*`/`.card`/`.field`/`.cal-*`/`.staff-data-table`. The
  marketing site re-declares the same tokens under `.navix-mkt` (`marketing-theme.css`, generated —
  don't hand-edit). **Re-skin by remapping token values, never by renaming** — names are
  load-bearing.
- **CSS scope:** never apply global scaling like `html { font-size: X% }` or global rem overrides.
  Font-size and spacing changes must be scoped to specific utilities/components so the staff
  sidebar and dense tables are not broken.
- **Async states:** `components/ui` `skeleton` / `EmptyState` / `ErrorState(onRetry)`; toasts only in
  the staff shell.
- **Global search (Cmd/Ctrl+K):** pages resolve locally from `staff-nav.ts` through `navVisible`;
  records come from `GET /api/staff/search` (role-scoped groups, delegated to each list page's own
  service). Hidden for DSA and when `global-search` is off.
- **Exports:** `lib/export/*` — CSV (RFC-4180, formula-neutralised, BOM) and branded jsPDF.
- **SEO:** `metadataBase` is `https://www.dhanboost.com`; `sitemap.ts`, `robots.ts`, JSON-LD
  (Organization/WebSite/FAQ/Article); IndexNow runs on Vercel production `postbuild`.

---

## 9. Loan math (`navix-loan/.../LoanMath.java`, mirrored in `frontend/src/lib/calc/loan-math.ts`)

Integer paise (`long`), `BigDecimal` rates, `HALF_UP`. Constants: `PROCESSING_FEE_RATE=0.10`,
`GST_RATE=0.18`, `DAILY_INTEREST_RATE=0.01`, `LATE_PENALTY_RATE=0.02`, `LATE_PENALTY_CAP_DAYS=90` (stamped on `loan.penalty_cap_days` at disbursal; legacy rows 30),
`LIMIT_PCT_OF_SALARY=0.25`, `LIMIT_ROUNDING_PAISE=10_000`, `MIN_LOAN_PAISE=100_000`,
`MAX_INSTANT_LOAN_PAISE=100_000_000`, `MAX_TERM_DAYS=40`, `SALARY_GRACE_DAYS=0`.

- fee = round(P × 0.10) − fee discount; GST = round(fee × 0.18); **net = P − fee − GST**.
- **Due date at disbursal** (`LoanService.disburse`) = the Credit Executive's
  `approved_repayment_date` — the date the summary and signed KFS quote — when it is after the payout
  day; only a date that has already passed (a sanction never expires) falls back to
  `dueDateFromSalary(payoutDay, salaryDay)`.
- `dueDateFromSalary(disbursedOn, salaryDay)` = the **latest** salary date strictly after disbursal
  and ≤ disbursal + 40 days (salary day clamped to month length).
- **No Sunday due dates** (`LoanMath.requireNotSunday`, `DUE_DATE_SUNDAY`): sanction and the ADMIN
  salary-day edit refuse a salary day that projects a Sunday; a reborrow that would carry one goes to
  the credit queue (`REBORROW_CREDIT_REVIEW`) instead of auto-sanction. Never shifted silently; files
  sanctioned before this rule keep their signed date, and the disbursal fallback is unchanged.
- **Outstanding is compute-on-read** (`RepaymentService.breakdown`): `days = DAYS.between(disbursedOn,
  asOf)`; interest on `min(days, tenure + grace)`; penalty on `min(max(0, dpd − grace), loan.penalty_cap_days)` days;
  minus Σ VERIFIED payments; capped by an approved settlement. This one figure is used everywhere
  (`/api/loan/{id}`, `/outstanding`, collections, reports). `loan.outstanding` is only a cache; a
  loan closes only when this balance hits 0.

**Worked example** (₹10,000): fee ₹1,000 · GST ₹180 · **net ₹8,820**. Disbursed 2026-06-03, salary
day 30 → due **2026-06-30** (27 days) → total ₹12,700. Disbursed 2026-06-24, salary day 30 → due
**2026-07-30** (36 days) → total ₹13,600. First loan, grace 0, still unpaid on 2026-07-05: interest
capped at 27 days + 5 penalty days (₹1,000) → ₹13,700. Prepaid on 2026-06-10 (7 days) → ₹10,700.

---

## 10. Data model & migrations

Flyway migrations live in **`backend/navix-app/src/main/resources/db/migration/`** — **V1..V116**,
contiguous, applied on boot. Each file's header comment explains *why*; the index is
[`docs/MIGRATIONS.md`](docs/MIGRATIONS.md).

- **Historical migrations are immutable**; retired statuses/roles stay in enums/CHECKs.
- **All money is `BIGINT` paise.** No FK constraints (indexes only) — a deliberate schema convention.
- The per-person key is **`customer_id`** (renamed from `applicant_id`, V33); code uses `customerId` /
  `CustomerProfile`. Only `co_applicant` keeps the old name; external bureau JSON keys are not ours.
- Identity uniqueness on `customer_profile` is customer-scoped (V23), so a returning borrower can
  re-onboard; Aadhaar duplicates across customers are flagged, not refused.
- Core tables: `loan_application` (status, eligible_limit, sanctioned_amount_paise,
  approved_repayment_date, assigned_executive_id, journey_step, reapplied_from, salary_credit_day,
  disbursal account, fee_discount_*), `application_event` (append-only, SoD source of truth),
  `loan` (principal, fee, gst, net_disbursed, due_date, grace_days, disbursal_txn_ref, status),
  `payment`, `application_verification`, `application_document` (S3 key + optional file password),
  `customer_profile`, `application_rejection` (reason_code, blocked_until).

---

## 11. Backend API surface

**Controllers are the source of truth**; the map is [`docs/API_SURFACE.md`](docs/API_SURFACE.md).

- Every action resolves the actor from the **JWT bearer** and enforces `requireRole`. A missing or
  invalid bearer → **401**. `SecurityConfig`: `/api/auth/**`, `/api/contact`, `/api/webhooks/**` (each
  checks its own secret), actuator and docs are public; `/api/staff`, `/api/admin`, `/api/dsa`,
  `/api/collections`, `/api/dashboard`, `/api/mandates`, `/api/customer-messages` need the staff
  audience; legacy `/api/kyc/**` and `GET /api/borrower/*` are denyAll.
- Business errors are `BusinessException` → **422** with a code (`FORBIDDEN_ROLE`, `SOD_VIOLATION`,
  `ILLEGAL_TRANSITION`, `TXN_REF_REQUIRED`, …), wrapped in the `ApiResponse<T>` envelope.
- Staff-only fields (credit score, ★ rating, BRE, AADHAAR_DUPLICATE rows) are **stripped** for a
  borrower reading their own data.

---

## 12. Conventions & key decisions

- **Money = integer paise (`long`), HALF_UP.** Never floats.
- **One aggregate.** Don't reintroduce fragmented per-stage entities.
- **SoD is mandatory and server-side.** Settlements and collection payments check the actor
  (proposer ≠ approver, `SOD_VIOLATION`). Credit vs disbursement separation is by **role** today —
  the event-trail helper `ApplicationFlowService.actorOf` exists but is never called. Never collapse
  two maker-checker steps onto one actor. **Every approve has a reject**, SoD-checked and audited.
- **JWT identity** stays localized to `JwtAuthFilter`/`SecurityConfig`; authz lives in the services.
- **Separate staff/borrower sessions** — never share a cookie or BFF namespace.
- **Notifications are event-driven and non-blocking.** Domain code publishes a Spring event; the
  `@TransactionalEventListener(AFTER_COMMIT) @Async` listener dispatches. Adding one = a
  `NotificationType` + template + audience. Never make business logic depend on a delivery.
- **Ports, not providers.** Identity/bureau/penny-drop/DigiLocker go through `VerificationPort`;
  eSign through `EsignPort`; mandates through `MandatePort`.
- **Schedulers are single-instance** (no distributed lock): payment reminders 09:00 **server time (UTC — 14:30 IST; the cron has no zone)**, employment retry
  hourly :30, provider health hourly :15, NACH debit sweep 10:00 IST + reconcile/mandate refresh 15:30 IST, NOC sweep 11:00 IST, PayU
  reconcile every 5 min, provider-history purge 02:15.
- **Feature flags** live in `feature_flag`, are changed by SQL **except** the ADMIN-flippable ones, and
  are read uncached via `FeatureFlagService.isEnabled(key, defaultWhenMissing)`. ADMIN can flip
  `onboarding-paused`, `applications-closed`, `payu-repayment` (Staff → Settings) and the **BRE rules**
  (Staff → BRE rules: `bureau-auto-reject` plus the `bre-*` keys below, upserted by `BreRuleService`).
  BRE numbers (block days, score floor, late tolerance, advisory thresholds) live in `bre_threshold`
  (V104; a missing row = the code default). Every BRE default reproduces the pre-tab behaviour; a rule
  switched OFF is skipped entirely (a mismatch is still written to the check's `derived` as evidence).
  A borrower token never sees `bre-*` / `bureau-auto-reject` in `GET /api/feature-flags`, except
  `bre-self-employed-reject`.

| Flag | Seed | Missing row ⇒ | Gates |
|---|---|---|---|
| `referral` | on | env default (on) | refer-a-friend |
| `fintrix-bureau` | on | on | Fintrix CRIF as bureau primary |
| `bureau-auto-reject` | **off** (V64) | off | auto-reject below score 550 |
| `digitap-pan`, `digitap-email` | off | off | Digitap fallback legs (not provisioned, 412) |
| `digitap-crif` | no row | off | Digitap CRIF leg (endpoint 401s) |
| `employment-auto-retry` | on | on | hourly EPFO re-run |
| `global-search` | on | **on** | Cmd/Ctrl+K palette |
| `onboarding-paused` | **on** (V76) | off | waitlist mode for new borrowers |
| `applications-closed` | no row | off | refuse every new application/reborrow |
| `digio-mandate` | off | off | eMandate offer step (real NPCI filing, no sandbox) |
| `digio-debit` | off | off | NACH debit presentation (moves real money) |
| `payu-repayment` | off | off | PayU checkout (refused without credentials) |
| `bre-self-employed-reject` | no row | **on** | self-employed intake auto-reject (BRE tab) |
| `bre-aadhaar-mismatch-reject`, `bre-dob-mismatch-reject` | no row | **on** | FRAUD_REJECTED on typed Aadhaar / DOB vs PAN record / DigiLocker |
| `bre-aadhaar-duplicate-reject`, `bre-aadhaar-duplicate-sanction-block` | no row | **on** | duplicate-Aadhaar auto-reject at submit-kyc; sanction refusal while unresolved |
| `bre-past-delinquency-reject` | no row | **on** | reborrow auto-reject on a late/unpaid history |
| `bre-pincode-blocked-reject` | no row | **on** | NEW customer whose verified pin (PAN zip, DigiLocker Aadhaar, geolocation address) is in `blocked_pincode` (V105, ADMIN-edited on the BRE tab) → permanent `PINCODE_BLOCKED` |
| `bre-aa-payout-lock` | no row | **on** | payout only to an AA-verified account (only while `bre-aa-enabled` is on) |
| `bre-reborrow-auto-sanction` | no row | **on** | clean reborrow lands on SANCTIONED (off → credit queue, action `REBORROW_CREDIT_REVIEW`) |
| `bre-advisory-<rule>` (10) | no row | **on** | Customer-360 advisory BRE rules, evaluated in the browser |
| `admin-messaging` | off | off | customer messaging, templates writes, discount offers |
| `reference-otp` | off | off | OTP-confirm each reference |
| `esign-documents` | off | off | admin eSign documents (billable, binding) |
| `noc-auto-send` | no row | **on** | daily NOC e-mail from the second day after closure (kill switch) |

  The DB seed is not the production state — e.g. `digio-mandate` is on in production per the Digio
  runbook. Check the live table before reasoning about a flag.
- **Secrets** never committed — env / **SSM SecureString** (`/navix/<env>/…`; the live task-def only
  sets `NAVIX_ENV=dev` + `AWS_REGION`, everything else is SSM). Key groups: `AUTH_SECRET`,
  `BORROWER_AUTH_TTL_SECONDS`, `NAVIX_APP_BASE_URL`, `DB_*`, `SIGNZY_*` (+ `_PROD_*`, `_BSA_AUTH_TOKEN`),
  `DIGITAP_*`, `FINTRIX_*`, `NAVIX_VERIFICATION_CHAIN` (default **`signzy,fintrix,digitap`**),
  `NAVIX_VERIFICATION_BUREAU_NO_HIT_FALL_THROUGH` (true), `NAVIX_ESIGN_*`, `NAVIX_DIGIO_*` (incl.
  `CORPORATE_ACCOUNT_NUMBER` — unset ⇒ every debit refuses `DEBIT_NOT_CONFIGURED`), `NAVIX_PAYU_*`,
  `NAVIX_S3_*`, `NAVIX_SMS_*`, `NAVIX_WHATSAPP_*`, `NAVIX_EMAIL_*`, `NAVIX_SES_*`, `NAVIX_CAPTCHA_SECRET`
  + `NEXT_PUBLIC_TURNSTILE_SITE_KEY` (unset = skipped; deploy the site key **before** the secret),
  `NAVIX_STATIC_EGRESS_IP` (Digitap allow-list), `PROXYCHECK_API_KEY`, `NETWORK_GUARD_*`, `SIM_*`,
  `NAVIX_BUREAU_FIXTURE` (offline credit brief), `NAVIX_ALLOW_DEV_DEFAULTS`.

---

## Git & Deploy Defaults

Commit and push directly to `main` unless told otherwise — do not create side branches. Confirm
which GitHub account is active (`gh auth status`) before pushing; this repo is pushed under
multiple accounts (kartikjindal, meetzy-india). If push fails on OAuth scope, run
`gh auth refresh -s workflow`.

> A push to `main` **is** the production deploy (`.github/workflows/ci.yml`: backend image tagged
> with the full SHA, task-def cloned from the live revision with only the image swapped; frontend via
> `vercel deploy --prod` to project `dhanboost`). Don't hand-build images. Rollback =
> `workflow_dispatch` with `deploy_tag`. Verify the running SHA before claiming a deploy.

---

## 13. External integrations

Who does what, auth, hosts, live status and per-API gotchas →
[`docs/INTEGRATIONS.md`](docs/INTEGRATIONS.md) (bureau order there predates 2026-10-10), plus
`docs/signzy/`, `docs/digitap/`, `docs/fintrix/`, `docs/digio/` (runbook 14 is the latest truth),
`docs/payu/README.md`, `docs/sms-dlt/`, `docs/whatsapp/WHATSAPP_GUIDE.md`,
`docs/BANK_STATEMENT_ANALYSIS.md`.

- **Verification chain** (`RoutingVerificationPort`, one global order, default
  `signzy,fintrix,digitap`): bureau = Fintrix CRIF (`crif_combine`, carries the vendor PDF) →
  Digitap Experian (Signzy's bureau leg skips itself); PAN = Signzy → Fintrix → Digitap; email =
  Signzy → Digitap; address = Signzy reverse-geocode → Digitap; employment = Digitap UAN only;
  penny-drop + DigiLocker = Signzy only; selfie = Digitap Face Liveness v4, Signzy liveness iframe as
  secondary. Bureau alone walks **past a no-hit**. `answerBureauChallenge` (CRIF KBA) bypasses the
  chain to Fintrix — an `order_id` belongs to one vendor. Throw `CapabilityNotSupportedException` to
  skip, `VerificationException` to fall through, `TerminalVerificationException` to stop.
- Every provider call lands in `provider_api_execution` (ADMIN Provider API dashboard), credentials
  stripped, joinable to logs by `requestId`. ADMINs are alerted on `PROVIDER_BALANCE_EXHAUSTED` /
  `PROVIDER_CAPABILITY_DOWN`.
- ⚠️ **Every eSign initiate (borrower KFS or admin document) and every Digio mandate is real,
  billable and legally binding; there is no sandbox.** The drawn-signature fallback never calls
  `EsignPort`.
- **Our DB row is the source of truth** for every redirect/poll flow (DigiLocker, liveness, eSign,
  mandate, BSA, PayU); provider callbacks only accelerate.
- **No verification hard-blocks a borrower.** A failed check is `REVIEW` for a human, not a decline
  (the fraud rules in §6 are the deliberate exception).
- On-demand, billable staff tools never run in the lifecycle: Digitap **Skip Tracer** (Collection
  Head/ADMIN, `skip_trace`) and Signzy **Bank Statement Analysis** (credit roles/ADMIN — read-back is
  403 on our account, so don't press Run).
- **PayU:** credit `transaction_amount` (not `amt`), every signal re-checked with `verify_payment`,
  reconcile every 5 min, anomalies land in the Accountant's review queue (resolution is record-only;
  refunds happen in the PayU dashboard).
- **SMS (UltronSMS, sender `DHANBT`):** text must match the DLT template char-for-char, use `Rs.` not
  `₹`, and any URL must be exactly the whitelisted `https://dhanboost.com/login`. The `DHANBOOST_*_V1`
  batch is approved and defaulted in `application.yml`.
- **WhatsApp (SmartChat)** mirrors borrower SMS; wording lives with Meta, so never reorder the keys in
  `NotificationTemplates.whatsapp(type, templateName, orderedKeys…)` or rename a template without an
  approved one of that name. Check the `_164` name suffix the portal adds.
- **Email:** `EmailClient` = `log` | `smtp` | `ses` | `resend`; SES bounces/complaints arrive over
  SNS→SQS into `email_suppression`.

---

## 14. Known gaps (go-live backlog)

- Real bank **payout** (NEFT/IMPS) at disbursement — today the Disbursement Head transfers by hand.
- **Known defects** (full list: `docs/PRD_REBUILD.md` Appendix G): referral codes can't be
  redeemed; the reminder cron runs on UTC; the bureau-question path never submits KYC; ADMIN can
  record and verify the same repayment. (Fixed 2026-11-13: the loan is now booked on the Credit
  Executive's `approved_repayment_date`; the blocklist now blocks.)
- Bureau score floor recalibration (then re-enable `bureau-auto-reject`).
- DB: FK constraints; drop the legacy `bytea` doc column; PII-at-rest encryption. The raw Aadhaar
  number (V75) and unredacted card images are a deliberate, product-approved exception to masking.
- Distributed locks before running more than one backend task.
- Middleware JWT signature verification (today it reads `exp` only).
- Digio webhook receiver; UPI AutoPay; mandate amendment.

---

## 15. Reference

- **[`docs/PRD_REBUILD.md`](docs/PRD_REBUILD.md)** — the full rebuild spec / prompt for recreating the platform.
- [`docs/API_SURFACE.md`](docs/API_SURFACE.md) · [`docs/INTEGRATIONS.md`](docs/INTEGRATIONS.md) ·
  [`docs/MIGRATIONS.md`](docs/MIGRATIONS.md) · [`docs/STATE.md`](docs/STATE.md)
- **`aws.md`** — the cloud deployment (resource ids, SSM layout, smoke tests). Its revision numbers
  and manual-deploy recipe predate CI.
- `docs/digio/`, `docs/payu/`, `docs/whatsapp/`, `docs/sms-dlt/` — per-provider knowledge bases.
- Historical (don't treat as current): `FUTURE.md`, `PRODUCTION_READINESS.md`, `QA_CHECKLIST.md`,
  `plan.md`, `revamp.md`, `ADMIN_CONSOLE_REVAMP_PLAN.md`, `OPS_UI_UX_OPTIMIZATION_PLAN.md`,
  `PRODUCT_GAPS.md`, `NAVIX_Finance_Product_Flow.md`, `Digilocker_API_Guide.md` (obsolete).
- `AGENTS.md` is the Codex copy of this file and lags it.
