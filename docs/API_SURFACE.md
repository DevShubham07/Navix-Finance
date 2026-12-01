# DhanBoost — backend API surface

> Extracted from `CLAUDE.md` (2026-08-24) to keep the onboarding doc small. Reference material:
> read it when you need it, not on every session. Rules and invariants stay in `CLAUDE.md`.

> ⚠️ The controllers are the source of truth; this is a map, not a contract.

## 11. Backend API surface (`/api/applications`)

All actions resolve the actor from the **JWT bearer** (`JwtAuthFilter` → `ActorContext`) and enforce
`requireRole`. Maker-checker actions return `FORBIDDEN_ROLE`, `SOD_VIOLATION`, or `ILLEGAL_TRANSITION`
(422) on violation; a missing/invalid bearer on a protected route → plain **401**.

> **Migration-added endpoints (full list in `QA_CHECKLIST.md` §B):**
> - **Auth:** `POST /api/auth/staff/login`, `POST /api/auth/borrower/otp/request`, `POST /api/auth/borrower/login`.
> - **Password auth (V34):** borrowers sign in by **password OR OTP** — `POST /api/auth/borrower/password-login`
>   (mobile+password), `POST …/borrower/set-password` (authed; optional signup step / profile). **Forgot-password**
>   for both audiences — `POST /api/auth/{borrower,staff}/forgot-password` (email+mobile gate, generic ack, no
>   enumeration) emails a **one-time reset link** (30-min, single-use, hashed at rest; surfaced in the backend
>   log when `NAVIX_EMAIL_PROVIDER=log`), redeemed at `POST /api/auth/{borrower,staff}/reset-password`
>   (token+new password; ≥10-char alnum policy; `subjectType` guards cross-audience reuse). Borrower JWT TTL is
>   **7 days** (`navix.auth.borrower-ttl-seconds`); staff stays 1 day.
> - **Onboarding verification** (BORROWER, ownership-checked): `POST /api/applications/{id}/verify/{pan,
>   email,address,digilocker/init,bureau,salary,penny-drop,selfie,agreement,presign-upload}`,
>   `POST …/verify/digilocker/complete`, `GET …/verify/{digilocker/status,summary}`; `submit-kyc` is gated
>   (`KYC_INCOMPLETE` — every REQUIRED check attempted **and**, since V75, `intakeCardsComplete`: the typed
>   Aadhaar number plus `AADHAAR_CARD_FRONT`/`AADHAAR_CARD_BACK`/`PAN_CARD_FRONT`/`PAN_CARD_BACK` on file).
>   `POST …/verify/documents` allow-lists those four alongside `BANK_STATEMENT`/`BANK_PROOF`/`AADHAAR_FRONT`/
>   `AADHAAR_BACK` (`UNSUPPORTED_DOC_TYPE` otherwise; `filePassword` optional). `verify/pan` and
>   `digilocker/complete` return `derived.aadhaarMismatch` + `derived.applicationRejected` when the typed
>   Aadhaar disagrees with the provider's masked copy — the application is already `REJECTED`
>   (`FRAUD_REJECTED`) by then. Staff-readable `GET /api/applications/{id}/verifications`, `GET …/documents/{docId}/url`.
>   `digilocker/complete` no longer answers only the retryable `DIGILOCKER_NOT_READY`: the provider's
>   verdicts are classified (§14), so it also returns **`DIGILOCKER_UPSTREAM_DOWN`** (DigiLocker itself is
>   down — back off rather than keep polling at 4s), **`DIGILOCKER_CONSENT_DENIED`** (the borrower
>   declined — terminal for that consent session) and **`DIGILOCKER_PROVIDER_ERROR`** for anything else.
>   `digilocker/init` caps consent sessions at **5 per application per rolling 24 h**, then returns a
>   skippable row that routes the borrower to the manual Aadhaar-card upload.
> - **Email OTP (both addresses).** `POST …/verify/email/otp` + `…/verify/email/otp/confirm` (PERSONAL)
>   and `POST …/verify/official-email/otp` + `…/verify/official-email/otp/confirm` (OFFICIAL/work).
>   Inbox control, distinct from `…/verify/email`, the provider deliverability + employer-match check
>   that runs against the *same* work address. Both write their own check type (`EMAIL_OTP` /
>   `OFFICIAL_EMAIL_OTP`), both deliberately outside `REQUIRED` and `KNOWN_CHECKS`, and the address is
>   always resolved server-side from the saved profile. Screen 6 is gated on them in
>   `JourneyService.emailsSettled`, **not** in `submit-kyc` — a work address we could not deliver to is
>   recorded `REVIEW` and waved through to the credit team (revamp.md decision 10), while an
>   unreachable personal address must be replaced.
> - **Payment block:** `GET /api/payment-settings` (any authed; presigned QR/PDF URLs), `PUT` (ADMIN).

| Method + path | Role | Purpose |
|---|---|---|
| `POST /` | borrower | create DRAFT |
| `POST /reborrow` | borrower | returning borrower: new advance reusing saved profile → `PRE_APPROVED` (→ `SANCTIONED` when a prior sanction carries over) / auto-`REJECTED` on a disqualifying history |
| `GET /?status=` · `GET /stats` | staff | list by status (stage queues) · per-status counts |
| `GET /credit-queue` · `GET /credit-executives` | CREDIT_HEAD | the credit queue · assignable **ACTIVE** executives |
| `GET /{id}` · `GET /{id}/events` | any | read application / audit trail |
| `GET /mine` | BORROWER | the caller's own applications, newest-first (backs the account-menu `/loans` + `/transactions`) |
| `GET /{id}/journey` · `POST /{id}/journey/{step}` | BORROWER | server-side intake resume pointer · advance a Phase-1 step |
| `POST /{id}/submit-kyc` | BORROWER | DRAFT → KYC_PENDING (gated on completeness) |
| `POST /{id}/self-employed` | BORROWER | intake gate: self-employed → REJECTED + 90-day block |
| `POST /{id}/kyc-decision` | credit roles / ADMIN | approve/reject KYC |
| `POST /{id}/apply` | BORROWER | set amount/purpose/salaryDay (from `KYC_APPROVED` or `PRE_APPROVED`) |
| `POST /{id}/assign` | CREDIT_HEAD | assign executive → CREDIT_EXEC_PENDING (self or an ACTIVE executive; reassignment keeps the stage) |
| `POST /{id}/sanction` | CREDIT_EXECUTIVE / CREDIT_HEAD | **the final credit decision**: sanctioned amount + repayment date → `SANCTIONED` |
| `POST /{id}/reject-lead` · `POST /{id}/mark-pending` | CREDIT_EXECUTIVE / CREDIT_HEAD | reject (30-day cooling-off) · park the file and ask for a document |
| `POST /{id}/accept-offer` | BORROWER | accept the sanctioned offer (end of the offer journey) |
| `POST /{id}/disbursement-decision` | DISBURSEMENT_HEAD | release with `txnRef` → DISBURSED→ACTIVE (no `txnRef` → `TXN_REF_REQUIRED`) / reject |
| `POST /{id}/force-disbursement-pending` | ADMIN | force `SANCTIONED` → `DISBURSEMENT_PENDING` |
| `POST /{id}/retry-disbursement` | DISBURSEMENT_HEAD | failed → DISBURSEMENT_PENDING |
| `GET /rejections?reason=` · `GET /telecalling` | staff | rejection register · the telecalling queue |
| `POST /{id}/verifications/{checkType}/retry` | staff (`verification:retry`) | re-run one provider check |
| `GET`/`POST /{id}/verifications/{checkType}/resume-link` | credit roles / ADMIN | "send the customer a link" back to a failed/abandoned check (ESIGN, AADHAAR/DIGILOCKER, SELFIE, ADDRESS, or BUREAU when a security question is pending). GET previews; POST `{ "channel": "EMAIL" \| "COPY" }` reopens the step (except ESIGN with no prior attempt, and BUREAU, which never reopens) + rewinds the journey pointer + audits `STEP_REOPENED`/`STEP_LINK_SENT`, then EMAIL notifies the borrower (BUREAU delegates to the existing bureau-nudge send) |
| `POST /{id}/cancel` | borrower/staff | → CANCELLED (pre-disbursement) |
| `PUT /{id}/profile` · `GET /{id}/profile` | borrower writes · any reads | applicant KYC details (PAN masked on read; `aadhaar` — the 12-digit number typed on `/signup/aadhaar`, V75 — is Verhoeff-checked on write (`INVALID_AADHAAR`; a collision with another customer is accepted and written as an `AADHAAR_DUPLICATE` REVIEW row for staff — omitted from the borrower's `verify/summary`, and `sanction` refuses with `AADHAAR_DUPLICATE_UNRESOLVED` until a reviewer overrides it to PASS), locked once a PAN/AADHAAR check has read it or the file has left DRAFT (`AADHAAR_LOCKED`), and returned **in full** to staff; the staff-only credit score/★ rating are **stripped** for a borrower reading their own profile). A DOB in the future or more than 100 years back → `INVALID_DOB` (no age rule here — the ADMIN correction path keeps its own 18+ check) |
| `POST /{id}/documents` · `GET /{id}/documents` · `GET /{id}/documents/{docId}` | borrower uploads · any reads | documents (base64; metadata list + content for view/download) — the auto-generated `CREDIT_BRIEF` PDF rides this list |
| `GET /{id}/credit-brief` | staff only | bureau credit brief: 1–5★ rating + categorized facts (A/B/C) + summary + the `CREDIT_BRIEF` PDF doc id (`CreditBriefView`); borrower/anonymous → `FORBIDDEN_ROLE` |

### Offer journey (`/api/applications/{id}/offer`) — what the borrower walks while `SANCTIONED`

| Method + path | Role | Purpose |
|---|---|---|
| `POST /amount` | BORROWER | choose an amount within the sanctioned ceiling |
| `GET\|POST /references` | BORROWER writes · staff/ADMIN correct | the two references (ADMIN may correct them after the borrower has moved on) |
| `GET /summary` | BORROWER | the full offer: net disbursed, repayment date, total repayable |
| `POST /sanction-letter` | BORROWER | render + store the Key Fact Statement PDF (`SANCTION_LETTER`, S3) |
| `POST /esign/init` · `GET /esign/status` · `POST /esign` | BORROWER | Aadhaar eSign via Signzy's Contract API (redirect + poll) · the manual drawn-signature fallback (§14) |
| `GET\|POST /disbursal-account` | BORROWER | the account the money goes to; confirming it routes the file to `DISBURSEMENT_PENDING` |

### Staff performance & registers

| Method + path | Role | Purpose |
|---|---|---|
| `GET /api/staff/decisions` (+ `/summary`, `/inspectable`) | staff | decision history · per-employee performance totals · who the caller may inspect |
| `GET /api/loans` | ADMIN / COLLECTION_HEAD | the Loans register (`loan:register`) |
| `GET /api/dashboard/{snapshot,monthly,daily,preclosure-week,aum,collection-analysis,team,collections/team,calendar,geo,companies,collection-allocation,leaderboard,role-view,records,targets,recovery}` · `PUT /targets/{month}` | staff | staff dashboard tiles + monthly targets |
| `GET /api/reports` · `GET /api/reports/{key}?from=&to=` | ADMIN (real role) | reports centre: the catalog, and one report as a typed table (columns + raw rows + headline figures) for an inclusive IST period (both omitted = all time). The frontend writes the CSV and the PDF from the same table. PAN is masked; no Aadhaar or bank account is included (the customer export on the next row is the one exception) |
| `GET /api/reports/{key}/xlsx?from=&to=` | ADMIN (real role); COLLECTION_HEAD for `enach-status` only | the same report as a typed .xlsx download (money as 2-dp rupees, real date cells in IST, text formula-neutralised); same gate as the JSON report. Not reachable by DSA or the recovery agency |
| `GET /api/reports/customer-export/fields` · `POST …/match` `{from,to,segment,dpd[],grain}` · `POST …/rows` `{grain,ids≤200,fields[],includeIdNumbers}` | ADMIN (real role) | the customer data export: the field allowlist, the matched ids (same segment / DPD / first-application-date logic as the Customers tab; capped at 50,000, `truncated` flag) and the chosen columns for one page of ids. **The one exception to the report rule above:** with `includeIdNumbers=true` it returns full Aadhaar, PAN, UAN and bank account numbers (without the flag any such field is a 400). Unknown field keys are a 400; `EXPORT_BUSY` (503) when two exports already run, the client retries. Each match, and each rows request that includes ID numbers, logs who and how many, never a value. Credentials, tokens, raw provider JSON, document bytes, S3 keys and similar are not reachable by any key |
| `GET /api/admin/bureau-backfill/preview` · `POST /execute?cohort=` · `POST /reject-sub-floor?limit=` | ADMIN | bureau rescore backfill (V62): preview a cohort · run it · sweep the sub-floor backlog |

### Customers (`/api/customers`) — borrower-centric roll-up

| Method + path | Role | Purpose |
|---|---|---|
| `GET /by-ids?ids=` | staff (all roles) | full rows for exactly these customers, in the order asked for — scoped to the caller's book, capped at 100 ids, silently omitting ids they may not see. Backs the collections export and the dashboard's decided-customer join |
| `GET /book-stats` | staff (all roles) | the caller's **own** book aggregated server-side: lifecycle counts, exposure, DPD buckets, averages, plus `ownedCount`/`ownedOverdue`. Replaces shipping every row so the dashboard could count them in the browser |
| `GET /page?q=&from=&to=&seg=&mine=&page=&size=` | staff (all roles) | one page of the book — search, IST window, lifecycle segment (`unallocated` = nobody owns), "mine" (owned by or decided by the caller) and paging all in SQL; `size` capped at 100; `{rows, page, size, total}` |
| `GET /summary?q=&from=&to=&mine=` | staff (all roles) | the segment-chip counts over the same scoped, filtered book |
| `GET /export?q=&from=&to=&seg=&mine=` | ADMIN | every matching row for "download all customers" (capped at 50k) |
| `GET /{customerId}` | staff (all roles) | one customer's full history: latest profile + all applications + loans + payments |
| `PUT /{customerId}/profile` | ADMIN | correct KYC + salary data (non-identity fields; PAN/Aadhaar/mobile locked) — a monthly-salary change recomputes the eligible limit |
| `GET /{customerId}/changes` | staff (all roles) | audited profile-change history (`profile_change_log`, previous→new per field) |

### Loan ledger, repayments & transactions (`/api/loan`)

| Method + path | Role | Purpose |
|---|---|---|
| `GET /{id}` · `GET /{id}/outstanding?asOf=` | owner borrower or staff (DSA rejected) | disbursed-loan view · **prepayment-aware** balance (interest only to `asOf`) |
| `GET /{id}/outstanding/schedule?asOf=` | owner borrower or staff (DSA rejected) | the three balances the repay screen quotes at once — as of `asOf` (today by default), on the salary day the loan is due, and on the one grace day after it. `due`/`grace` are null with no due date; each field is the identical figure `/outstanding` returns for that date |
| `POST /{id}/repayments` · `GET /{id}/repayments` | borrower writes · owner borrower or staff reads (DSA rejected) | record a manual repayment (→ PENDING_VERIFICATION) · list a loan's repayments |
| `POST /{id}/repayments/{pid}/verify` · `POST …/{pid}/reject` | ACCOUNTANT | confirm proof → reduce outstanding, close at zero · **reject** a pending payment (no recompute; can't reject a VERIFIED one) |
| `GET /pending-repayments` | ACCOUNTANT | repayments awaiting verification (company-wide queue) |
| `GET /{id}/closure-certificate` | owner borrower or staff (DSA rejected) | base64 PDF of a CLOSED loan's **NOC** (or **Settlement Closure Letter** when an approved settlement closed it). `LOAN_NOT_CLOSED` while open, `NOC_NOT_READY` while any payment on it is unreconciled (`NocService.holdReason`). Each render is filed in the application's documents (`NOC` / `SETTLEMENT_CLOSURE_LETTER`) |
| `GET /{id}/settlement-letter` | owner borrower or staff (DSA rejected) | base64 PDF of the **Settlement Letter** — the terms of the loan's operative approved settlement (dues on the approval day, settlement figure, waiver, paid, balance to settle). `NO_APPROVED_SETTLEMENT` otherwise. Each render is filed as a `SETTLEMENT_LETTER` document |
| `GET /transactions?q=&direction=&from=&to=&page=&size=` | ACCOUNTANT/ADMIN | one page of the company-wide ledger (OUTGOING disbursals + INCOMING repayments), searchable, with the period applied in SQL on both halves. `{rows, page, size, total, totalInPaise, totalOutPaise}` — the totals cover the whole filter, not the page |

### Customer messages sent & loan maintenance

| Method + path | Role | Purpose |
|---|---|---|
| `GET /api/customers/{id}/sent-messages` | staff but DSA, within customer scope | the 200 newest messages sent to the customer, each with its per-channel deliveries (address, status, error) and the files an e-mail carried (V107) |
| `GET /api/customers/{id}/sent-messages/deliveries/{deliveryId}/attachments/{index}` | same | `{url}` — presigned link to the kept copy of that exact file; `ATTACHMENT_NOT_KEPT` when none was stored |
| `GET /api/admin/loans/closure-letters` | ADMIN | closure-letter backfill preview: CLOSED loans, with / without a filed NOC or closure letter |
| `POST /api/admin/loans/closure-letters/backfill?afterLoanId=&limit=` | ADMIN | file the missing NOC / closure letter for one batch (≤ 500) of CLOSED loans; sends nothing; skips filed and unreconciled loans; returns counts + `nextAfterLoanId` (null when done) |

### DSA portal (`/api/dsa`) and DSA administration (`/api/admin/dsa`)

`/api/dsa/**` is gated to the **`DSA` role only** (ADMIN oversight goes through `/api/admin/dsa`, so
the portal's "owner comes from the JWT" rule has no exception). Ownership is **always** resolved from
`ActorContext`, never from a request parameter, and a foreign lead id returns `LEAD_NOT_FOUND` rather
than `FORBIDDEN` so the endpoint is not an existence oracle. Attribution is by **PAN**.

| Method + path | Purpose |
|---|---|
| `POST /api/dsa/leads` | add a lead (PAN + name + mobile required). A PAN already held by another DSA **or** by an existing customer → a single generic `LEAD_ALREADY_KNOWN` (the two cases are indistinguishable); the attempt is logged to `dsa_lead_rejection` |
| `GET /api/dsa/leads` · `GET /{id}` · `PUT /{id}` | only the caller's own leads. The view echoes back what the DSA typed + a **coarse** conversion status (`NOT_APPLIED/APPLIED/IN_PROGRESS/DISBURSED/REPAID/DECLINED`) + net disbursed + commission — nothing read out of KYC, and **never a second loan** |
| `POST /api/dsa/leads/{id}/outreach` | SMS (fixed DLT template) or email (DSA-authored subject/body); rate-limited, every send audited to `lead_outreach` |
| `GET /api/dsa/commissions` · `GET /api/dsa/earnings` | own commission rows · totals |
| `GET /api/admin/dsa` (+ `/leads`, `/commissions`, `/outreach`) | ADMIN registers and roll-ups |
| `POST /api/admin/dsa/commissions/{id}/{pay,void,reassign}` · `POST /commissions` | ADMIN settles (txn id), voids, reassigns on dispute, or creates one manually — all appended to `dsa_commission_event` |

**Commission lifecycle:** `ACCRUED` at disbursal (`ApplicationFlowService.finalizeDisbursal`, beside
the referral hook) → `PAYABLE` when the loan fully repays (`RepaymentService.recomputeOutstanding`) →
`PAID` by ADMIN. It goes **`VOID`** instead on an approved settlement (a
`@TransactionalEventListener` on the existing `SettlementApprovedEvent`), a default, or a write-off.
Rate is `DSA_COMMISSION_RATE_BPS = 350`, **snapshotted per row** so changing it never rewrites history.

> ⚠️ **SMS outreach does not deliver yet.** No `DHANBOOST_DSA_LEAD_INVITE_V1` DLT template is
> registered, so live sends fail `006 Invalid template text` and are recorded `FAILED`. Email works.

### Collections (`/api/collections`) and IAM/Admin (`/api/staff`, `/api/admin`)

Authz is enforced **server-side in the services** off the JWT actor (the BFF forwards `Bearer <jwt>`,
not headers): settlement approve/reject enforces **SoD** (proposer ≠ approver) via `ActorContext`, and
**`/api/staff*` + `/api/admin/blocklist` are ADMIN-only** (`requireAdmin`, RBAC Wave 1).

| Method + path | Purpose |
|---|---|
| `GET/POST /api/collections/cases` · `GET /cases/{id}` | list/open/read a case (real **bigint** loan id; open flips the loan → IN_COLLECTIONS) |
| `GET /api/collections/loans` · `GET /api/collections/officers` | collectible loans (ACTIVE/OVERDUE, due ≤ today) · ACTIVE collection officers (assignee picker) |
| `POST /api/collections/recovery/send` · `POST /api/collections/cases/{caseId}/recall` · `GET /api/collections/cases/{caseId}/stage-history` | Collection Head / ADMIN send live loans more than 7 days past due to Recovery (`{loanIds, note}` → `{sent, skipped[]}`) · take a case back (`{note}` required) · the send/recall trail (V111) |
| `POST /api/collections/cases/{caseId}/pay-link` | desk roles + ADMIN, on a case they hold / the agency's book | sends the existing `PAYMENT_OVERDUE` / `PAYMENT_DUE_SOON` reminder with the live outstanding; `OUTSIDE_CONTACT_HOURS` outside 08:00–19:00 IST, `PAY_LINK_RATE_LIMIT` on a second send the same IST day; trails `PAY_LINK_SENT` |
| `GET/POST /api/collections/complaints` · `POST /{id}/assign` · `POST /{id}/status` | desk roles + ADMIN (list/create, scoped to reachable cases); assign/status COLLECTION_HEAD + ADMIN | complaint register (V113); conduct complaints cannot be resolved by the named staffer (`SOD_VIOLATION`) |
| `GET /api/applications/profile-completion` · `POST …/aadhaar {aadhaar}` · `PUT …/address` | BORROWER only (customer from the JWT) | old cases lacking the Aadhaar number / structured address (V114): status + DigiLocker prefill (never the number); Aadhaar is Verhoeff-checked, locked once on any row, 5 tries/24h (`TOO_MANY_ATTEMPTS`), and the reply is identical on match / mismatch / duplicate. `reborrow` refuses `PROFILE_INCOMPLETE` until both are done |
| `POST /api/customers/{id}/aadhaar {aadhaar}` · `PUT /api/customers/{id}/comm-address` | ADMIN, COLLECTION_HEAD, COLLECTION_EXECUTIVE (own book via the Customer-360 scope); DSA and the recovery agency refused | staff twin of the above; the Aadhaar reply shows `{duplicate, mismatch}`, no throttle |
| `GET/POST /api/applications/complaints` | BORROWER only | the borrower's own complaints (customer from the JWT; optional `loanId` must be theirs; 5/day `TOO_MANY_COMPLAINTS`) |
| `POST /cases/{id}/assign` · `GET/POST /cases/{id}/interactions` | assign officer (real staff id) · log/list interactions |
| `POST /cases/{id}/settlements` · `GET /settlements` · `POST /settlements/{id}/{approve,reject}` | propose · list · **approve / reject** (SoD; COLLECTION_HEAD/ADMIN) |
| `GET /api/collections/dpd?dueDate=&asOf=` | days-past-due + bucket helper |
| `GET/PUT/DELETE /api/staff` (+`/{id}`) | ADMIN — staff users: list · update role/status · disable |
| `GET/POST /api/staff/invites` · `POST /accept` | ADMIN — list/create invites (one-time token) · activate |
| `GET/POST/DELETE /api/admin/blocklist` (+`/{id}`) | ADMIN — fraud blocklist: list · add · remove |
| `GET /api/staff/search?q=&limit=` | staff, **never DSA** — the Cmd/Ctrl+K palette. Grouped hits (customer · application · loan · collections · lead · staff · blocklist) chosen **by role** and delegated to the same scoped service each list page calls, so a hit is always a row the caller could already open. Mobile/PAN masked, money in paise, a group the role can't see is **absent** (never empty). Flag `global-search` |
| `GET /api/staff/skip-trace/customers/{customerId}` | staff, **never DSA** (the customer page's own visibility, via `CustomerService.detail`) — every Skip Tracer run for this customer, newest first: status `SUCCESS` / `NO_RECORD` / `FAILED`, who ran it, what was sent (PAN/mobile/name/address) and Digitap's `response` verbatim. Free to read; no provider call |
| `POST /api/staff/skip-trace/customers/{customerId}` | **COLLECTION_HEAD / ADMIN** — one **billable** Digitap Skip Tracing Lite lookup (any HTTP 200 is billed, incl. 103 "no record"). Sends PAN + mobile + name + on-file address; `SKIP_TRACE_NO_IDENTIFIER` (422) when neither PAN nor mobile is on file; a vendor failure is still recorded as a `FAILED` run and surfaces as `SKIP_TRACE_FAILED` (422). Never run by the lifecycle |
| `GET /api/staff/bank-analysis/customers/{customerId}` | staff, **never DSA** (the customer page's own visibility, via `CustomerService.detail`) — the latest Signzy Bank Statement Analysis for this customer, or `null` when none has been run. Advances a still-running report (progress poll, then the report URLs once `ANALYSED`), throttled to one poll per 10s; a provider failure here is non-fatal and surfaces as the row's `message` |
| `GET /api/staff/bank-analysis/customers/{customerId}/history` | as above — every run, newest first. No provider call |
| `POST /api/staff/bank-analysis/customers/{customerId}` | **CREDIT_EXECUTIVE / CREDIT_HEAD / ADMIN** — one **billable** submission of every S3-backed `BANK_STATEMENT` upload on the customer (presigned URLs + the borrower's file passwords) to Signzy's `analyze-statement` on the **production** account. `BSA_NO_STATEMENTS` (422) when nothing is on file, `BSA_IN_PROGRESS` (422) while an earlier run is still analysing, `BSA_FAILED` (422) on a vendor failure (still recorded as a `FAILED` run). Never run by the lifecycle |

### Notifications (`/api/notifications`) — the caller's in-app inbox

All four endpoints are **scoped to the authenticated caller** (`NotificationService` resolves the
recipient from the JWT — `BORROWER` → applicant inbox, else staff inbox); a cross-recipient id → 404.
The borrower/staff BFF namespaces both proxy to the same backend path.

| Method + path | Role | Purpose |
|---|---|---|
| `GET /?page=&size=` | any authed | the caller's notifications, newest-first |
| `GET /unread-count` | any authed | unread in-app count for the bell badge |
| `POST /{id}/read` | any authed | mark one read (idempotent) → fresh unread count |
| `POST /read-all` | any authed | mark all read → fresh unread count (0) |

### Referral (`/api/referral`) — refer-a-friend

All routes are gated by the **`referral` feature flag** (off → `REFERRAL_DISABLED`).

| Method + path | Role | Purpose |
|---|---|---|
| `GET /me` · `POST /apply` · `GET /validate?code=` | BORROWER | the caller's code + reward + earnings (`enabled` mirrors the flag) · redeem a code at signup · live preview |
| `GET /payouts?status=` · `POST /payouts/{id}/pay` · `GET /expenses` | DISBURSEMENT_HEAD/ADMIN | payout queue · settle one (logs a txn id, credits the beneficiary) · expense totals |

### KYC verification dashboard, profiles, preferences & admin registers

| Method + path | Role | Purpose |
|---|---|---|
| `GET /api/applications/{id}/verification-progress` | staff | per-application completion snapshot |
| `POST /api/applications/{id}/verifications/{checkType}/decision` | credit roles / ADMIN | manual PASS/FAIL override (provider MANUAL, audited) |
| `GET /api/applications/verifications/overview?status=&checkType=&q=&needsAttention=&page=&size=` | staff | status tallies over the whole undecided queue + one page of rows. Paged by **application** (a card's checks are never split across pages); by default only applications that still need a reviewer — `needsAttention=false` returns the whole queue |
| `POST /api/applications/{id}/send-reminder` | credit roles / ADMIN | nudge the borrower on outstanding steps (no-op when nothing pending) |
| `PUT /api/applications/{id}/profile/self` | BORROWER | self-edit non-identity profile fields (may invalidate the matching verification → re-verify); a UAN that is not exactly 12 digits → `INVALID_UAN` |
| `GET\|PUT /api/preferences` | BORROWER | notification settings (opt-out suppresses SMS/EMAIL, never IN_APP) |
| `GET\|PUT /api/staff/me` | staff | staff self-profile (role/status stay ADMIN-only); `PUT` also toggles `emailOptIn` (operational-email opt-out, null-guarded so a partial PUT leaves it untouched — STAFF_IAM account/security mail is never suppressible) |
| `GET/POST/DELETE /api/admin/expenses` (+`/{id}`) | ADMIN | company-expense ledger (+ receipt S3 keys) |
| `GET /api/applications/all` | ADMIN | full register of every application (complete + incomplete) |
| `GET /api/feature-flags` | any authed | flag states `{key: enabled}` for UI gating — **read-only** (flags change via SQL or the ADMIN Settings / BRE endpoints, §12). A **borrower** token omits `bre-*` and `bureau-auto-reject`, except `bre-self-employed-reject` |
| `GET /api/staff/bre-rules` | staff, **never DSA** | the BRE catalog: `BreRuleView[]` `{key, group AUTO\|ADVISORY\|REVIEW\|ALWAYS\|GATE, title, checks, outcome, source, toggleable, flagKey, enabled, updatedBy, updatedAt, thresholds[]}`; a threshold is `{key, label, unit, value, defaultValue, min, max, updatedBy, updatedAt}` |
| `PUT /api/staff/bre-rules/{ruleKey}/enabled` | ADMIN | body `{enabled}` — switch a toggleable rule (upserts its `feature_flag` row). `BRE_RULE_NOT_FOUND` · `BRE_RULE_NOT_TOGGLEABLE` |
| `PUT /api/staff/bre-rules/thresholds/{key}` | ADMIN | body `{value}` — whole number inside the threshold's min/max (upserts `bre_threshold`). `BRE_THRESHOLD_NOT_FOUND` · `BRE_THRESHOLD_OUT_OF_RANGE` |

### Admin eSign documents (`/api/admin/esign-documents`) — flag `esign-documents` (off)

| Method + path | Role | Purpose |
|---|---|---|
| `GET /` · `GET /{id}` | ADMIN | list · one document with its signers and status (SENT/COMPLETED/FAILED/EXPIRED) |
| `POST /` | ADMIN | upload a PDF + up to 5 signers, each with drag-and-drop signature boxes → **one real, billable Signzy contract** |
| `POST /{id}/refresh` · `POST /{id}/signers/{signerId}/resend` | ADMIN | re-read signing status · re-send a signer's invite |

The Signzy callback shares `POST /api/webhooks/signzy/contract` (shared-secret header); a contract that is not a borrower sanction falls through to `EsignDocumentService.onCallback`. External signers land on the public `/esign/done` page.
