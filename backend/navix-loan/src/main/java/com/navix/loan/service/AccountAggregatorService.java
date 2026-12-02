package com.navix.loan.service;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.navix.common.exception.BusinessException;
import com.navix.common.exception.ResourceNotFoundException;
import com.navix.common.security.ActorContext;
import com.navix.common.security.CurrentActor;
import com.navix.common.storage.DocumentStoragePort;
import com.navix.common.verification.AccountAggregatorPort;
import com.navix.common.verification.ProviderCallContext;
import com.navix.loan.bre.BreRuleCatalog;
import com.navix.loan.bre.BreRuleService;
import com.navix.loan.domain.ApplicationStatus;
import com.navix.loan.entity.ApplicationDocument;
import com.navix.loan.entity.ApplicationVerification;
import com.navix.loan.entity.CustomerProfile;
import com.navix.loan.entity.LoanApplication;
import com.navix.loan.repository.ApplicationDocumentRepository;
import com.navix.loan.repository.ApplicationVerificationRepository;
import com.navix.loan.repository.CustomerProfileRepository;
import com.navix.loan.repository.LoanApplicationRepository;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import lombok.RequiredArgsConstructor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

/**
 * Digitap Account Aggregator (bank-data consent), behind the {@code bre-aa-enabled} flag (default OFF).
 *
 * <p>State is one {@code application_verification} row, check type {@link #BANK_AA}: PENDING while a
 * consent link is open, PASS once the report is retrieved, FAIL when Digitap answers a final *Error code
 * (the borrower may retry while attempts last), REVIEW (provider MANUAL_STATEMENT) when the
 * borrower used the statement fallback. {@code derived} holds {requestId, mainTxnId, attempts, phase,
 * templates, consentEnd, summary, pulls[], lastPolledAt, lastCode}; every write copies it forward.
 * Reports are stored as {@code AA_REPORT} documents. Deliberately not {@code @Transactional}: provider
 * calls must not run inside a DB transaction, and each repository save is its own.
 *
 * <p>There is no webhook receiver — polling ({@link #status}) is the source of truth.
 */
@Service
@RequiredArgsConstructor
public class AccountAggregatorService {

    private static final Logger log = LoggerFactory.getLogger(AccountAggregatorService.class);

    public static final String BANK_AA = "BANK_AA";
    public static final String AA_REPORT = "AA_REPORT";
    /** Roles that may see AA detail and pull on demand. Everyone else (DSA, TELECALLER, …) is refused. */
    public static final Set<String> STAFF_ROLES = Set.of(
            "ADMIN", "CREDIT_HEAD", "CREDIT_EXECUTIVE", "COLLECTION_HEAD", "COLLECTION_EXECUTIVE");
    /** The whole-book register is for Heads and ADMIN; executives see only the files they work on. */
    public static final Set<String> REGISTER_ROLES = Set.of("ADMIN", "CREDIT_HEAD", "COLLECTION_HEAD");

    private static final String PASS = ApplicationVerificationService.PASS;
    private static final String REVIEW = ApplicationVerificationService.REVIEW;
    private static final String PENDING = ApplicationVerificationService.PENDING;
    private static final String FAIL = ApplicationVerificationService.FAIL;
    private static final Duration POLL_GAP = Duration.ofSeconds(10);
    /** A pull still open after this long is given up on so it cannot block new pulls forever. */
    private static final Duration PULL_TIMEOUT = Duration.ofHours(1);
    private static final TypeReference<LinkedHashMap<String, Object>> MAP = new TypeReference<>() {};

    private final BreRuleService bre;
    private final ApplicationVerificationRepository rows;
    private final ApplicationDocumentRepository docs;
    private final CustomerProfileRepository profiles;
    private final LoanApplicationRepository apps;
    private final AccountAggregatorPort aa;
    private final DocumentStoragePort storage;
    private final ObjectMapper json;

    @Value("${navix.app.frontend-base-url:http://localhost:3000}")
    private String frontendBaseUrl;
    @Value("${navix.digitap-aa.callback-url:}")
    private String callbackUrl;

    /** What the borrower page (and, with staff fields, Customer 360) reads. */
    /**
     * {@code salaryBank}/{@code salaryAccountLast4} are the borrower's own salary account, shown on the
     * consent screen so they connect THAT account (the one the loan is underwritten on).
     */
    public record AaView(boolean enabled, String status, int attempts, int maxAttempts, int attemptsLeft,
                         boolean fallbackAvailable, boolean completed, Map<String, Object> summary,
                         List<Object> pulls, String salaryBank, String salaryAccountLast4, List<?> templates) {
    }

    /** One bank account the customer connected through the Account Aggregator (AA numbers are masked). */
    public record VerifiedAccount(String bank, String maskedAccount, String last4, String ifsc, String holderName) {
    }

    public record AaLink(String url) {
    }

    // ------------------------------------------------------------------ journey hooks

    public boolean enabled() {
        return bre.isOn(BreRuleCatalog.AA_ENABLED);
    }

    /** Intake gate: the step is done once the consent is connected or the borrower fell back to a statement. */
    public boolean intakeSatisfied(Long appId) {
        return row(appId).filter(v -> v.getReopenedAt() == null)
                .filter(v -> PASS.equals(v.getStatus()) || REVIEW.equals(v.getStatus())).isPresent();
    }

    /** Whether the offer journey carries the AA step: on, and consent not already connected at intake. */
    public boolean offerApplicable(Long appId) {
        if (!enabled()) {
            return false;
        }
        ApplicationVerification v = row(appId).orElse(null);
        return v == null || !PASS.equals(v.getStatus()) || "OFFER".equals(read(v).get("phase"));
    }

    /** Whether the offer journey must still hold the borrower on AA (not connected, attempts left). */
    public boolean offerPending(Long appId) {
        if (!offerApplicable(appId)) {
            return false;
        }
        ApplicationVerification v = row(appId).orElse(null);
        if (v == null) {
            return true;
        }
        return !PASS.equals(v.getStatus()) && attempts(read(v), "OFFER") < bre.threshold(BreRuleCatalog.T_AA_MAX_ATTEMPTS);
    }

    // ------------------------------------------------------------------ borrower / staff reads

    public AaView view(Long appId) {
        return build(appId, row(appId).orElse(null));
    }

    /** Polls the provider (throttled to once per 10 s) and advances the main consent and any open pull. */
    public AaView status(Long appId) {
        ApplicationVerification v = row(appId).orElse(null);
        if (v != null && enabled()) {
            v = refresh(appId, v);
        }
        return build(appId, v);
    }

    // ------------------------------------------------------------------ borrower writes

    public AaLink init(Long appId, String returnUrl) {
        requireEnabled();
        requireReturnUrl(returnUrl);
        ApplicationVerification v = row(appId).orElse(null);
        if (v != null) {
            v = refresh(appId, v);
            if (PASS.equals(v.getStatus())) {
                throw new BusinessException("AA_ALREADY_CONNECTED", "Your bank is already connected");
            }
        }
        LoanApplication app = apps.findById(appId)
                .orElseThrow(() -> new ResourceNotFoundException("LoanApplication", String.valueOf(appId)));
        String phase = app.getStatus() == ApplicationStatus.SANCTIONED ? "OFFER" : "INTAKE";
        Map<String, Object> d = v == null ? new LinkedHashMap<>() : read(v);
        int attempt = attempts(d, phase) + 1;
        CustomerProfile p = profiles.findByApplicationId(appId)
                .orElseThrow(() -> new BusinessException("PROFILE_REQUIRED", "Complete your profile first"));
        LocalDate today = LocalDate.now();
        List<Map<String, Object>> consents = consentRequests(
                bre.isOn(BreRuleCatalog.AA_CT001), bre.isOn(BreRuleCatalog.AA_CT003), bre.isOn(BreRuleCatalog.AA_CT035),
                bre.threshold(BreRuleCatalog.T_AA_CT001_MONTHS), bre.threshold(BreRuleCatalog.T_AA_CT003_MONTHS),
                bre.threshold(BreRuleCatalog.T_AA_CT035_MONTHS), today);
        if (consents.isEmpty()) {
            throw new BusinessException("AA_MISCONFIGURED", "No Account Aggregator consent template is enabled");
        }
        String ref = "navix-" + appId + "-" + BANK_AA + "-" + attempt;
        Map<String, Object> body = generateUrlBody(ref, p.getMobile(), p.getPan(), p.getDob(),
                bre.isOn(BreRuleCatalog.AA_MULTI), callbackUrl, returnUrl, consents);
        ProviderCallContext.setApplicationId(appId);
        ProviderCallContext.setCheckType(BANK_AA);
        AccountAggregatorPort.Link link;
        try {
            link = aa.generateUrl(body);
        } catch (RuntimeException providerFailure) {
            log.warn("AA generateurl failed application={} {}", appId, providerFailure.toString());
            throw new BusinessException("AA_UNAVAILABLE", "Bank connection is unavailable right now. Please try again.");
        }
        Map<String, Object> next = new LinkedHashMap<>();
        if (v != null) {
            next.putAll(d);          // carry pulls etc. forward — upsert replaces derived wholesale
        }
        next.remove("mainTxnId");
        next.remove("lastCode");
        next.remove("summary");
        next.put("phase", phase);
        next.put("attempts", attempt);
        next.put("requestId", link.requestId());
        next.put("clientRef", ref);
        next.put("templates", consents.stream().map(c -> c.get("template_id")).toList());
        next.put("consentEnd", consentEnd(consents));
        save(appId, v, PENDING, "DIGITAP_AA", next, "Account Aggregator consent link issued");
        return new AaLink(link.url());
    }

    public AaView statementFallback(Long appId) {
        requireEnabled();
        ApplicationVerification v = row(appId).orElse(null);
        AaView view = build(appId, v);
        if (PASS.equals(view.status())) {
            return view;
        }
        if (!view.fallbackAvailable()) {
            throw new BusinessException("AA_FALLBACK_NOT_AVAILABLE", "Please try connecting your bank again");
        }
        if (docs.findFirstByApplicationIdAndDocTypeOrderByIdDesc(appId, "BANK_STATEMENT").isEmpty()) {
            throw new BusinessException("BANK_STATEMENT_REQUIRED", "Upload your bank statement to continue");
        }
        Map<String, Object> d = read(v);
        d.put("phase", phaseOf(appId));
        save(appId, v, REVIEW, "MANUAL_STATEMENT", d, "Bank statement uploaded instead of Account Aggregator");
        return build(appId, row(appId).orElse(null));
    }

    // ------------------------------------------------------------------ staff pull

    /** On-demand periodic CT003 pull against the borrower's existing consent. Credit, Collections, ADMIN. */
    public AaView pull(Long appId) {
        return pull(appId, "CT003");
    }

    /**
     * On-demand periodic pull: {@code CT003} (loan monitoring, a fresh statement) or {@code CT035} (loan
     * collection, the balance; Digitap allows one a day). Same pull, status, retrieve cycle; only the
     * template differs (integration guide section 8). The consent must carry that template.
     */
    public AaView pull(Long appId, String template) {
        String tpl = template == null || template.isBlank() ? "CT003" : template.trim().toUpperCase();
        if (!tpl.equals("CT003") && !tpl.equals("CT035")) {
            throw new BusinessException("AA_BAD_TEMPLATE", "Only CT003 or CT035 can be pulled");
        }
        CurrentActor actor = ActorContext.get();
        if (actor == null || !STAFF_ROLES.contains(actor.role())) {
            throw new BusinessException("FORBIDDEN_ROLE", "Pulling a bank statement requires a credit or collections role");
        }
        requireEnabled();
        ApplicationVerification v = row(appId).orElse(null);
        if (v != null) {
            v = refresh(appId, v);
        }
        Map<String, Object> d = v == null ? Map.of() : read(v);
        if (v == null || !PASS.equals(v.getStatus()) || !templates(d).contains(tpl)
                || text(d.get("mainTxnId")) == null) {
            throw new BusinessException("AA_NO_CONSENT", "This customer's consent does not include " + tpl
                    + (tpl.equals("CT035") ? " (the balance check). Only consents given while the CT035 template was on carry it." : ""));
        }
        List<Map<String, Object>> pulls = pulls(d);
        if (pulls.stream().anyMatch(x -> PENDING.equals(x.get("status")))) {
            throw new BusinessException("AA_PULL_IN_PROGRESS", "A pull is already in progress for this customer");
        }
        if (tpl.equals("CT035") && pulledToday(pulls, "CT035")) {
            throw new BusinessException("AA_PULL_LIMIT", "The balance (CT035) can be checked once a day. Try again tomorrow.");
        }
        ProviderCallContext.setApplicationId(appId);
        ProviderCallContext.setCheckType(BANK_AA);
        AccountAggregatorPort.Pull r;
        try {
            r = aa.initiatePeriodicFetch(text(d.get("mainTxnId")), tpl);
        } catch (RuntimeException providerFailure) {
            log.warn("AA periodic fetch failed application={} {}", appId, providerFailure.toString());
            throw new BusinessException("AA_PULL_FAILED", "The pull could not be started. Please try again.");
        }
        if (!r.ok()) {
            throw new BusinessException("AA_PULL_FAILED", r.code() + (r.message() == null ? "" : ": " + r.message()));
        }
        Map<String, Object> pull = new LinkedHashMap<>();
        pull.put("txnId", r.txnId());
        pull.put("template", tpl);
        pull.put("status", PENDING);
        pull.put("code", r.code());
        pull.put("at", Instant.now().toString());
        pull.put("byName", actor.name());
        pull.put("byRole", actor.role());
        pulls.add(pull);
        d = new LinkedHashMap<>(d);
        d.put("pulls", pulls);
        save(appId, v, PASS, v.getProvider(), d, v.getMessage());
        return build(appId, row(appId).orElse(null));
    }

    /** One row of the staff Account Aggregator register: every consent attempt, newest first. */
    public record AaConnection(Long applicationId, Long customerId, String customerName, String mobile,
                               String applicationStatus, String status, String provider, String phase, int attempts,
                               Object templates, Object summary, int pulls, String lastCode, String message,
                               Instant createdAt, Instant updatedAt) {
    }

    /** Plain read (no provider call) of the newest 500 AA rows. Heads and ADMIN only. */
    public List<AaConnection> connections() {
        CurrentActor actor = ActorContext.get();
        if (actor == null || !REGISTER_ROLES.contains(actor.role())) {
            throw new BusinessException("FORBIDDEN_ROLE", "The Account Aggregator register is for the Credit Head, Collection Head and ADMIN");
        }
        List<ApplicationVerification> found = rows.findTop500ByCheckTypeOrderByUpdatedAtDesc(BANK_AA);
        List<Long> ids = found.stream().map(ApplicationVerification::getApplicationId).distinct().toList();
        Map<Long, LoanApplication> byApp = new LinkedHashMap<>();
        apps.findAllById(ids).forEach(a -> byApp.put(a.getId(), a));
        Map<Long, CustomerProfile> byProfile = new LinkedHashMap<>();
        profiles.findByApplicationIdIn(ids).forEach(p -> byProfile.putIfAbsent(p.getApplicationId(), p));
        List<AaConnection> out = new ArrayList<>();
        for (ApplicationVerification v : found) {
            Map<String, Object> d = read(v);
            LoanApplication a = byApp.get(v.getApplicationId());
            CustomerProfile p = byProfile.get(v.getApplicationId());
            out.add(new AaConnection(v.getApplicationId(), a == null ? null : a.getCustomerId(),
                    p == null ? null : p.getFullName(), p == null ? null : p.getMobile(),
                    a == null || a.getStatus() == null ? null : a.getStatus().name(), v.getStatus(), v.getProvider(),
                    text(d.get("phase")), d.get("attempts") instanceof Number n ? n.intValue() : 0,
                    d.get("templates"), d.get("summary"), pulls(d).size(), text(d.get("lastCode")), v.getMessage(),
                    v.getCreatedAt(), v.getUpdatedAt()));
        }
        return out;
    }

    /**
     * The stored report for {@code txnId} (the main CT001 transaction or one recorded pull), for the Customer 360
     * Account Aggregator tab. Staff roles only — the borrower never reads the fraud flags. Read server-side and
     * trimmed (the expiring Digitap S3 links and the duplicate raw/daily-balance arrays are dropped), which is
     * why this uses {@link DocumentStoragePort#fetch} rather than a presigned download.
     */
    public JsonNode report(Long appId, String txnId) {
        CurrentActor actor = ActorContext.get();
        if (actor == null || !STAFF_ROLES.contains(actor.role())) {
            throw new BusinessException("FORBIDDEN_ROLE", "The Account Aggregator report requires a credit or collections role");
        }
        Map<String, Object> d = row(appId).map(this::read).orElse(Map.of());
        boolean known = txnId != null && (txnId.equals(text(d.get("mainTxnId")))
                || pulls(d).stream().anyMatch(p -> txnId.equals(text(p.get("txnId")))));
        ApplicationDocument doc = known ? reportDoc(appId, txnId) : null;
        if (doc == null || doc.getS3ObjectKey() == null) {
            throw new ResourceNotFoundException("AaReport", txnId);
        }
        try {
            JsonNode root = json.readTree(storage.fetch(doc.getS3ObjectKey()));
            if (root instanceof com.fasterxml.jackson.databind.node.ObjectNode o) {
                o.remove(List.of("source_report", "aa_pdf_report_url"));
            }
            CustomerProfile profile = profiles.findByApplicationId(appId).orElse(null);
            String panFromCheck = rows.findByApplicationIdAndCheckType(appId, ApplicationVerificationService.PAN)
                    .map(this::read).map(m -> text(m.get("fullName"))).orElse(null);
            String panName = panFromCheck != null ? panFromCheck : profile == null ? null : text(profile.getFullName());
            String salaryLast4 = profile == null ? null : last4(profile.getSalaryAccountNumber());
            String salaryIfsc = profile == null ? null : profile.getSalaryIfsc();
            for (JsonNode bank : root.path("banks")) {
                for (JsonNode acct : bank.path("accounts")) {
                    if (acct instanceof com.fasterxml.jackson.databind.node.ObjectNode o) {
                        o.remove(List.of("raw_data", "daily_open_close_balances"));
                        annotate(o, panName, salaryLast4, salaryIfsc);
                    }
                }
            }
            if (root instanceof com.fasterxml.jackson.databind.node.ObjectNode o) {
                o.put("navix_pan_name", panName);
                o.put("navix_pan_name_source", panFromCheck != null ? "PAN" : panName != null ? "PROFILE" : null);
                o.put("navix_salary_bank", profile == null ? null : profile.getSalaryBank());
                o.put("navix_salary_account_last4", salaryLast4);
                o.put("navix_name_match_threshold", ApplicationVerificationService.NAME_MATCH_THRESHOLD);
            }
            return root;
        } catch (java.io.IOException unreadable) {
            throw new BusinessException("AA_REPORT_UNREADABLE", "The stored report could not be read");
        }
    }

    /**
     * Staff-only annotations on one AA account (our keys, prefixed {@code navix_}):
     * per holder and for the account, how well the holder name matches the PAN-verified name (the
     * penny-drop matcher, {@link ApplicationVerificationService#nameSimilarity}); and whether the account
     * is the salary account on file (last 4 digits, plus the IFSC bank code when both sides have one).
     */
    static void annotate(com.fasterxml.jackson.databind.node.ObjectNode acct, String panName,
                         String salaryLast4, String salaryIfsc) {
        Double best = null;
        for (JsonNode h : acct.path("customer_info").path("holders")) {
            String name = h.path("name").asText("");
            if (panName != null && !name.isBlank() && h instanceof com.fasterxml.jackson.databind.node.ObjectNode ho) {
                double score = Math.round(ApplicationVerificationService.nameSimilarity(name, panName) * 100.0) / 100.0;
                ho.put("navix_name_match", score);
                best = best == null ? score : Math.max(best, score);
            }
        }
        if (best != null) {
            acct.put("navix_name_match", best);
            acct.put("navix_name_matched", best >= ApplicationVerificationService.NAME_MATCH_THRESHOLD);
        }
        String aaLast4 = last4(acct.path("account_number").asText(null));
        if (salaryLast4 != null && aaLast4 != null) {
            String aaIfsc = acct.path("ifsc_code").asText("");
            boolean sameBank = salaryIfsc == null || salaryIfsc.length() < 4 || aaIfsc.length() < 4
                    || salaryIfsc.substring(0, 4).equalsIgnoreCase(aaIfsc.substring(0, 4));
            acct.put("navix_salary_account_match", sameBank && salaryLast4.equals(aaLast4));
        }
    }

    private ApplicationDocument reportDoc(Long appId, String txnId) {
        String name = "aa-report-" + txnId + ".json";
        return docs.findByApplicationIdOrderByIdAsc(appId).stream()
                .filter(x -> AA_REPORT.equals(x.getDocType()) && name.equals(x.getFileName()))
                .reduce((a, b) -> b).orElse(null);
    }

    private static final java.time.ZoneId IST = java.time.ZoneId.of("Asia/Kolkata");

    /** Whether a pull of {@code template} that did not fail was started today (IST). */
    static boolean pulledToday(List<Map<String, Object>> pulls, String template) {
        java.time.LocalDate today = java.time.LocalDate.now(IST);
        return pulls.stream().anyMatch(x -> template.equals(x.get("template")) && !FAIL.equals(x.get("status"))
                && x.get("at") != null
                && Instant.parse(String.valueOf(x.get("at"))).atZone(IST).toLocalDate().equals(today));
    }

    // ------------------------------------------------------------------ payout lock

    /**
     * BRE {@code aa-payout-lock}: the loan is paid only into an account the customer connected through AA.
     * Only while the AA step itself is on: with AA off nobody can connect, and the lock would stop every payout.
     */
    public boolean payoutLockOn() {
        return enabled() && bre.isOn(BreRuleCatalog.AA_PAYOUT_LOCK);
    }

    /**
     * The accounts of the customer's newest connected (PASS) AA consent on any of their files; a reborrow
     * reuses the last connection. Read from the stored main report. Empty when nothing is connected.
     * A stored report that cannot be read is {@code AA_REPORT_UNREADABLE} (retry), never "not connected".
     */
    public List<VerifiedAccount> verifiedAccounts(Long customerId) {
        List<LoanApplication> files = new ArrayList<>(apps.findByCustomerId(customerId));
        files.sort(java.util.Comparator.comparing(LoanApplication::getId).reversed());
        for (LoanApplication f : files) {
            ApplicationVerification v = row(f.getId()).orElse(null);
            String mainTxn = v == null ? null : text(read(v).get("mainTxnId"));
            if (v == null || !PASS.equals(v.getStatus()) || mainTxn == null) {
                continue;
            }
            ApplicationDocument doc = reportDoc(f.getId(), mainTxn);
            if (doc == null || doc.getS3ObjectKey() == null) {
                continue;
            }
            List<VerifiedAccount> out;
            try {
                out = accountsOf(json.readTree(storage.fetch(doc.getS3ObjectKey())));
            } catch (java.io.IOException | RuntimeException unreadable) {
                log.warn("AA report unreadable application={} txn={} {}", f.getId(), mainTxn, unreadable.toString());
                throw new BusinessException("AA_REPORT_UNREADABLE",
                        "We could not read your connected bank account just now. Please try again in a minute.");
            }
            if (!out.isEmpty()) {
                return out;
            }
        }
        return List.of();
    }

    static List<VerifiedAccount> accountsOf(JsonNode root) {
        List<VerifiedAccount> out = new ArrayList<>();
        for (JsonNode bank : root.path("banks")) {
            for (JsonNode acct : bank.path("accounts")) {
                String masked = acct.path("account_number").asText(null);
                String l4 = last4(masked);
                if (l4 == null) {
                    continue;
                }
                String holder = acct.path("customer_info").path("holders").path(0).path("name").asText(null);
                String ifsc = acct.path("ifsc_code").asText("");
                out.add(new VerifiedAccount(bank.path("bank").asText(null), masked, l4,
                        ifsc.isBlank() ? null : ifsc.trim().toUpperCase(), holder));
            }
        }
        return out;
    }

    /** Same account as an AA one: last 4 digits, and the IFSC bank code (first 4) when both sides have it. */
    public static boolean sameAccount(VerifiedAccount a, String account, String ifsc) {
        String l4 = last4(account);
        if (l4 == null || !l4.equals(a.last4())) {
            return false;
        }
        if (a.ifsc() == null || a.ifsc().length() < 4 || ifsc == null || ifsc.trim().length() < 4) {
            return true;
        }
        return a.ifsc().substring(0, 4).equalsIgnoreCase(ifsc.trim().substring(0, 4));
    }

    /** Last four digits of an account number, masked ("XXXX5165") or not; null when it has fewer. */
    static String last4(String account) {
        if (account == null) {
            return null;
        }
        String digits = account.replaceAll("\\D", "");
        return digits.length() < 4 ? null : digits.substring(digits.length() - 4);
    }

    // ------------------------------------------------------------------ polling

    /** Throttled provider poll. Never throws: a provider hiccup leaves the row as it was. */
    private ApplicationVerification refresh(Long appId, ApplicationVerification v) {
        Map<String, Object> d = read(v);
        boolean mainOpen = PENDING.equals(v.getStatus()) && text(d.get("requestId")) != null;
        boolean pullOpen = pulls(d).stream().anyMatch(x -> PENDING.equals(x.get("status")));
        if (!mainOpen && !pullOpen) {
            return v;
        }
        Instant last = d.get("lastPolledAt") == null ? null : Instant.parse(String.valueOf(d.get("lastPolledAt")));
        if (last != null && Duration.between(last, Instant.now()).compareTo(POLL_GAP) < 0) {
            return v;
        }
        d.put("lastPolledAt", Instant.now().toString());
        v = save(appId, v, v.getStatus(), v.getProvider(), d, v.getMessage());   // claim the slot first
        ProviderCallContext.setApplicationId(appId);
        ProviderCallContext.setCheckType(BANK_AA);
        String status = v.getStatus();
        String message = v.getMessage();
        try {
            String requestId = text(d.get("requestId"));
            if (mainOpen) {
                AccountAggregatorPort.Status st = aa.statusCheck(requestId, null);
                d.put("lastCode", st.code());
                if ("ReportGenerated".equals(st.code())) {
                    String report = aa.retrieveReport(st.txnId());
                    storeReport(appId, st.txnId(), report);
                    d.put("mainTxnId", st.txnId());
                    d.put("summary", summarise(report, st.txnId()));
                    status = PASS;
                } else if (isFailureCode(st.code())) {
                    // Final (e.g. AAFIDataStatusError: the bank never sent the data). End the attempt so the
                    // borrower can retry or fall back instead of waiting on a spinner (seen live 2026-11-30).
                    status = FAIL;
                    message = "Account Aggregator attempt failed: " + st.code();
                }
            }
            if (pullOpen) {
                List<Map<String, Object>> pulls = pulls(d);
                for (Map<String, Object> pull : pulls) {
                    if (PENDING.equals(pull.get("status"))) {
                        advancePull(appId, requestId, pull);
                    }
                }
                d.put("pulls", pulls);
            }
        } catch (RuntimeException providerFailure) {
            log.warn("AA poll failed application={} {}", appId, providerFailure.toString());
            d.put("lastCode", "POLL_FAILED");
        }
        return save(appId, v, status, v.getProvider(), d, message);
    }

    /** Digitap failure codes (AAFIRequestError, AAFIDataStatusError, AAConsent*Error…) are final. */
    static boolean isFailureCode(String code) {
        return code != null && code.endsWith("Error");
    }

    private void advancePull(Long appId, String requestId, Map<String, Object> pull) {
        String txnId = text(pull.get("txnId"));
        AccountAggregatorPort.Status st = aa.statusCheck(requestId, txnId);
        pull.put("code", st.code());
        if ("ReportGenerated".equals(st.code())) {
            pull.put("documentId", storeReport(appId, txnId, aa.retrieveReport(txnId)));
            pull.put("status", "REPORT_READY");
        } else if (isFailureCode(st.code())) {
            // Free the slot so staff can pull again instead of waiting out the timeout.
            pull.put("status", "FAILED");
        } else if (Duration.between(Instant.parse(String.valueOf(pull.get("at"))), Instant.now())
                .compareTo(PULL_TIMEOUT) > 0) {
            pull.put("status", "FAILED");
        }
    }

    private Long storeReport(Long appId, String txnId, String report) {
        String key = storage.buildApplicationKey(appId, AA_REPORT, "json");
        byte[] bytes = report.getBytes(StandardCharsets.UTF_8);
        storage.store(key, bytes, "application/json");
        ApplicationDocument doc = new ApplicationDocument();
        doc.setApplicationId(appId);
        doc.setDocType(AA_REPORT);
        doc.setFileName("aa-report-" + txnId + ".json");
        doc.setContentType("application/json");
        doc.setSizeBytes((long) bytes.length);
        doc.setS3ObjectKey(key);
        return docs.save(doc).getId();
    }

    /** Best-effort digest of the type3 report; field names beyond the documented top level are probed. */
    Map<String, Object> summarise(String report, String txnId) {
        Map<String, Object> s = new LinkedHashMap<>();
        s.put("txnId", txnId);
        try {
            JsonNode root = json.readTree(report);
            s.put("statementStart", text(root.path("statement_start_date")));
            s.put("statementEnd", text(root.path("statement_end_date")));
            s.put("fetchType", text(root.path("report_fetch_type")));
            JsonNode bank = root.path("banks").path(0);
            s.put("holderName", first(bank, "account_holder_name", "holder_name", "name", "customer_name"));
            s.put("accountType", first(bank, "account_type", "accountType", "type"));
            s.put("maskedAccount", first(bank, "masked_account_number", "account_number", "maskedAccNumber"));
            s.put("bankName", first(bank, "bank_name", "bank", "fip_name"));
        } catch (Exception unparseable) {
            log.warn("AA report summary failed txn={}", txnId);
        }
        return s;
    }

    private static String first(JsonNode node, String... keys) {
        for (String k : keys) {
            JsonNode v = node.findValue(k);
            if (v != null && v.isValueNode() && !v.asText("").isBlank()) {
                return v.asText();
            }
        }
        return null;
    }

    // ------------------------------------------------------------------ request body

    /** One consent item per enabled template: CT001 is a one-time look back, CT003/CT035 periodic going forward. */
    static List<Map<String, Object>> consentRequests(boolean ct001, boolean ct003, boolean ct035,
                                                     int ct001Months, int ct003Months, int ct035Months,
                                                     LocalDate today) {
        List<Map<String, Object>> out = new ArrayList<>();
        if (ct001) {
            out.add(consent("CT001", "ONETIME", today.minusMonths(ct001Months), today));
        }
        if (ct003) {
            // Starts 179 days back (Digitap's max look-back): a range starting today asks the bank for an
            // empty window and the initial fetch fails AAFIRequestError (seen live 2026-11-27).
            out.add(consent("CT003", "PERIODIC", today.minusDays(179), today.plusMonths(ct003Months)));
        }
        if (ct035) {
            out.add(consent("CT035", "PERIODIC", today, today.plusMonths(ct035Months)));
        }
        return out;
    }

    private static Map<String, Object> consent(String template, String fetchType, LocalDate from, LocalDate to) {
        Map<String, Object> c = new LinkedHashMap<>();
        c.put("template_id", template);
        c.put("fetch_type", fetchType);
        c.put("fi_types", List.of("DEPOSIT"));
        c.put("fi_date_range", Map.of("start_date", from.toString(), "end_date", to.toString()));
        return c;
    }

    /** Digitap wants a bare 10-digit mobile (a 91 prefix is refused) and fills the %s placeholders itself. */
    static Map<String, Object> generateUrlBody(String clientRef, String mobile, String pan, LocalDate dob,
                                               boolean multiAa, String callbackUrl, String returnUrl,
                                               List<Map<String, Object>> consents) {
        String digits = mobile == null ? "" : mobile.replaceAll("\\D", "");
        Map<String, Object> b = new LinkedHashMap<>();
        b.put("client_ref_num", clientRef);
        b.put("destination", "accountaggregator");
        b.put("mobile_num", digits.length() > 10 ? digits.substring(digits.length() - 10) : digits);
        b.put("pan", pan);
        b.put("date_of_birth", dob == null ? null : dob.toString());
        if (multiAa) {
            b.put("multi_aa", "1");
        } else {
            b.put("aa_vendor", "anumati");
        }
        b.put("txn_completed_cburl", callbackUrl);
        b.put("return_url", returnUrl + (returnUrl.contains("?") ? "&" : "?") + "returned=1&transID=%s&reqID=%s");
        b.put("consent_request", consents);
        return b;
    }

    private static String consentEnd(List<Map<String, Object>> consents) {
        String end = null;
        for (Map<String, Object> c : consents) {
            if ("PERIODIC".equals(c.get("fetch_type"))) {
                String e = String.valueOf(((Map<?, ?>) c.get("fi_date_range")).get("end_date"));
                if (end == null || e.compareTo(end) > 0) {
                    end = e;
                }
            }
        }
        return end;
    }

    // ------------------------------------------------------------------ helpers

    private AaView build(Long appId, ApplicationVerification v) {
        boolean on = enabled();
        int max = bre.threshold(BreRuleCatalog.T_AA_MAX_ATTEMPTS);
        String phase = phaseOf(appId);
        Map<String, Object> d = v == null ? Map.of() : read(v);
        int attempts = attempts(d, phase);
        String status = v == null ? "NONE" : v.getStatus();
        boolean fallback = on && !PASS.equals(status) && attempts >= max;
        boolean completed = PASS.equals(status) || (REVIEW.equals(status) && phase.equals(d.getOrDefault("phase", "INTAKE")));
        CurrentActor actor = ActorContext.get();
        boolean staff = actor != null && !"BORROWER".equals(actor.role());
        CustomerProfile p = profiles.findByApplicationId(appId).orElse(null);
        return new AaView(on, status, attempts, max, Math.max(0, max - attempts), fallback, completed,
                staff ? (Map<String, Object>) d.get("summary") : null,
                staff ? new ArrayList<Object>(pulls(d)) : List.of(),
                p == null ? null : p.getSalaryBank(), p == null ? null : last4(p.getSalaryAccountNumber()),
                staff ? templates(d) : List.of());
    }

    private String phaseOf(Long appId) {
        return apps.findById(appId).map(a -> a.getStatus() == ApplicationStatus.SANCTIONED ? "OFFER" : "INTAKE")
                .orElse("INTAKE");
    }

    /** Attempts recorded in {@code phase}; a row from the other phase (e.g. carried from intake) starts at 0. */
    private static int attempts(Map<String, Object> d, String phase) {
        if (!phase.equals(d.getOrDefault("phase", "INTAKE"))) {
            return 0;
        }
        return d.get("attempts") instanceof Number n ? n.intValue() : 0;
    }

    private java.util.Optional<ApplicationVerification> row(Long appId) {
        return rows.findByApplicationIdAndCheckType(appId, BANK_AA);
    }

    private ApplicationVerification save(Long appId, ApplicationVerification v, String status, String provider,
                                         Map<String, Object> derived, String message) {
        ApplicationVerification row = v == null ? new ApplicationVerification() : v;
        row.setApplicationId(appId);
        row.setCheckType(BANK_AA);
        row.setStatus(status);
        row.setProvider(provider);
        row.setClientRefNum(text(derived.get("clientRef")));
        row.setProviderTxnId(text(derived.get("mainTxnId")) != null ? text(derived.get("mainTxnId"))
                : text(derived.get("requestId")));
        row.setMessage(message);
        row.setReopenedAt(null);
        row.setReopenedBy(null);
        try {
            row.setDerived(json.writeValueAsString(derived));
            row.setRawResponse(json.writeValueAsString(Map.of("provider", String.valueOf(provider), "status", status)));
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
        return rows.save(row);
    }

    private Map<String, Object> read(ApplicationVerification v) {
        if (v == null || v.getDerived() == null || v.getDerived().isBlank()) {
            return new LinkedHashMap<>();
        }
        try {
            return json.readValue(v.getDerived(), MAP);
        } catch (Exception e) {
            return new LinkedHashMap<>();
        }
    }

    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> pulls(Map<String, Object> d) {
        List<Map<String, Object>> out = new ArrayList<>();
        if (d.get("pulls") instanceof List<?> l) {
            for (Object o : l) {
                out.add(new LinkedHashMap<>((Map<String, Object>) o));
            }
        }
        return out;
    }

    private static List<?> templates(Map<String, Object> d) {
        return d.get("templates") instanceof List<?> l ? l : List.of();
    }

    private static String text(Object o) {
        return o == null || String.valueOf(o).isBlank() ? null : String.valueOf(o);
    }

    private static String text(JsonNode n) {
        return n == null || n.isMissingNode() || n.isNull() ? null : n.asText();
    }

    private void requireEnabled() {
        if (!enabled()) {
            throw new BusinessException("AA_DISABLED", "Account Aggregator is not enabled");
        }
    }

    /** http(s) only, and the host must be ours (or localhost) so the consent flow cannot bounce elsewhere. */
    private void requireReturnUrl(String returnUrl) {
        try {
            URI u = URI.create(returnUrl == null ? "" : returnUrl.trim());
            String host = u.getHost();
            URI ours = URI.create(frontendBaseUrl);
            boolean schemeOk = "https".equals(u.getScheme()) || "http".equals(u.getScheme());
            boolean hostOk = host != null && u.getUserInfo() == null
                    && (host.equals(ours.getHost()) || host.equals("localhost") || host.endsWith(".dhanboost.com") || host.equals("dhanboost.com"));
            if (schemeOk && hostOk) {
                return;
            }
        } catch (IllegalArgumentException malformed) {
            // fall through
        }
        throw new BusinessException("AA_INVALID_RETURN_URL", "Invalid return address");
    }
}
