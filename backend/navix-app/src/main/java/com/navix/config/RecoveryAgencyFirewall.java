package com.navix.config;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import com.navix.common.collections.CollectionStage;
import com.navix.common.security.ActorContext;
import com.navix.common.security.CurrentActor;
import com.navix.common.web.ApiError;
import com.navix.common.web.ApiResponse;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.List;
import java.util.regex.Pattern;
import org.springframework.http.MediaType;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * The recovery agency is an EXTERNAL organisation (one agency: its Recovery Head and the Recovery
 * Executives that Head creates). Its staff log in to the same console, so a deny-list of internal
 * surfaces would be open-by-default for every new endpoint — the trap {@code DSA} keeps falling into.
 * This filter is the opposite: a token whose REAL role is {@code RECOVERY_HEAD} / {@code RECOVERY_EXECUTIVE}
 * may call only the API areas the agency's work needs, and every other {@code /api/**} path is refused
 * here with {@code 403 AGENCY_FORBIDDEN} before any controller runs.
 *
 * <p>Inside the allowed areas the services scope the data to the agency's book — LIVE loans more than
 * 6 days past due ({@code CollectionStage}); a Recovery Executive only the cases they hold. Closed loans
 * drop out of reach. Allowed areas:
 * <ul>
 *   <li>auth, own profile, notifications, preferences, feature flags, document downloads;</li>
 *   <li>{@code /api/collections/**} (pinned to the recovery stage), {@code /api/dashboard/recovery};</li>
 *   <li>{@code /api/customers/**}, {@code /api/applications/**}, {@code /api/loan/**} — Customer 360, each
 *       read checked against the recovery book;</li>
 *   <li>global search (customer + collections groups only) and skip trace (scoped by customer);</li>
 *   <li>{@code /api/staff}, {@code /api/staff/{id}}, {@code /api/staff/invites} — the Recovery Head
 *       managing Recovery Executives (the services allow that role and nothing else).</li>
 * </ul>
 * Runs right after {@link JwtAuthFilter} (which sets {@link ActorContext}); unauthenticated requests are
 * left to Spring Security.
 */
public class RecoveryAgencyFirewall extends OncePerRequestFilter {

    private static final List<String> ALLOWED_PREFIXES = List.of(
            "/api/auth/",
            "/api/staff/me",
            "/api/staff/invites",
            "/api/staff/search",
            "/api/staff/skip-trace",
            "/api/collections",
            "/api/dashboard/recovery",
            "/api/customers",
            "/api/applications",
            "/api/loan/",
            "/api/storage",
            "/api/notifications",
            "/api/preferences",
            "/api/feature-flags");

    /** {@code /api/staff} (team list / create) and {@code /api/staff/{id}} (one team member). */
    private static final Pattern STAFF_TEAM = Pattern.compile("^/api/staff(/\\d+)?/?$");

    /** Allowed areas that still hold whole-book or internal-only reads; refused for the agency. */
    private static final List<String> DENIED_WITHIN = List.of(
            "/api/applications/credit-queue",
            "/api/applications/credit-executives",
            "/api/applications/stats",
            "/api/applications/partner-loans",
            "/api/customers/collection-handover",
            "/api/customers/export",
            "/api/loan/payu-review");

    private static final org.springframework.web.util.UrlPathHelper PATHS = new org.springframework.web.util.UrlPathHelper();

    private static final ObjectMapper JSON = new ObjectMapper().registerModule(new JavaTimeModule());

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        CurrentActor actor = ActorContext.get();
        if (actor == null || !CollectionStage.isRecoveryRole(actor.role())) {
            chain.doFilter(request, response);
            return;
        }
        // Match on the path Spring MVC will actually route — DECODED, normalised, ';' parameters removed —
        // never the raw URI, where "/api/customers/%65xport" would slip past the "/api/customers/export"
        // refusal and still be dispatched to it. The agency's paths never need percent-encoding or matrix
        // parameters, so a raw URI carrying either is refused outright.
        String raw = request.getRequestURI();
        String path = PATHS.getPathWithinApplication(request);
        if (raw.indexOf('%') < 0 && raw.indexOf(';') < 0
                && (!path.startsWith("/api/") || allowed(request.getMethod(), path))) {
            chain.doFilter(request, response);
            return;
        }
        ApiError error = ApiError.builder()
                .code("AGENCY_FORBIDDEN")
                .message("The recovery agency can only reach its recovery customers")
                .path(path)
                .build();
        response.setStatus(HttpServletResponse.SC_FORBIDDEN);
        response.setContentType(MediaType.APPLICATION_JSON_VALUE);
        JSON.writeValue(response.getOutputStream(), ApiResponse.failure(error));
    }

    /**
     * Writes in the Customer 360 / application / loan areas are deny-by-default for the agency: those
     * controllers hold credit, disbursement, profile, mandate and correction actions guarded per service,
     * and the agency needs none of them — only a remark or a call log on its own customers. Anything
     * else that changes data there is refused here, whatever the service would have said.
     */
    private static final Pattern CUSTOMER_WRITES = Pattern.compile("^/api/customers/\\d+/(remarks|call-logs)/?$");
    private static final List<String> READ_ONLY_AREAS = List.of("/api/customers", "/api/applications", "/api/loan");

    /** Whether a recovery-agency token may call {@code method path}. Package-private for the unit test. */
    static boolean allowed(String method, String path) {
        boolean read = "GET".equalsIgnoreCase(method) || "HEAD".equalsIgnoreCase(method)
                || "OPTIONS".equalsIgnoreCase(method);
        if (!read && !CUSTOMER_WRITES.matcher(path).matches()) {
            for (String area : READ_ONLY_AREAS) {
                if (path.equals(area) || path.startsWith(area + "/")) {
                    return false;
                }
            }
        }
        return allowed(path);
    }

    /** Whether a recovery-agency token may reach {@code path} at all (any method). */
    static boolean allowed(String path) {
        for (String denied : DENIED_WITHIN) {
            if (path.equals(denied) || path.startsWith(denied + "/")) {
                return false;
            }
        }
        if (STAFF_TEAM.matcher(path).matches()) {
            return true;
        }
        for (String prefix : ALLOWED_PREFIXES) {
            if (prefix.endsWith("/") ? path.startsWith(prefix)
                    : path.equals(prefix) || path.startsWith(prefix + "/") || path.startsWith(prefix + "?")) {
                return true;
            }
        }
        return false;
    }
}
