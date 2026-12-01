package com.navix.config;

import static org.assertj.core.api.Assertions.assertThat;

import com.navix.common.security.ActorContext;
import com.navix.common.security.CurrentActor;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

/** The external recovery agency's API allowlist. */
class RecoveryAgencyFirewallTest {

    @AfterEach
    void tearDown() {
        ActorContext.clear();
    }

    @Test
    void theAgencyReachesItsWorkingAreas() {
        for (String path : new String[] {"/api/collections/worklist/page", "/api/collections", "/api/dashboard/recovery",
                "/api/customers/42", "/api/customers/page", "/api/applications/7/documents", "/api/applications",
                "/api/loan/9/outstanding", "/api/staff/me", "/api/staff", "/api/staff/16", "/api/staff/invites",
                "/api/staff/search", "/api/staff/skip-trace/customers/42", "/api/auth/staff/logout",
                "/api/notifications", "/api/storage/presign-download", "/api/feature-flags"}) {
            assertThat(RecoveryAgencyFirewall.allowed(path)).as(path).isTrue();
        }
    }

    @Test
    void everythingElseIsOutsideTheAgency() {
        for (String path : new String[] {"/api/loans", "/api/loans/page", "/api/mandates", "/api/reports/x",
                "/api/admin/blocklist", "/api/leads", "/api/staff/decisions", "/api/staff/bank-analysis/1",
                "/api/staff/onboarding-waitlist", "/api/customer-messages", "/api/dashboard/snapshot",
                "/api/dashboard/team", "/api/applications/credit-queue", "/api/applications/stats",
                "/api/applications/credit-executives", "/api/customers/export", "/api/customers/collection-handover",
                "/api/loan/payu-review", "/api/staff/abc", "/api/staffing", "/api/dsa/leads", "/api/referral/x"}) {
            assertThat(RecoveryAgencyFirewall.allowed(path)).as(path).isFalse();
        }
    }

    @Test
    void refusesTheAgencyWith403AndLetsEveryoneElseThrough() throws Exception {
        ActorContext.set(new CurrentActor("16", "Isha", "RECOVERY_EXECUTIVE"));
        MockHttpServletResponse res = run("/api/loans/page");
        assertThat(res.getStatus()).isEqualTo(403);
        assertThat(res.getContentAsString()).contains("AGENCY_FORBIDDEN");

        ActorContext.set(new CurrentActor("15", "Ravi", "RECOVERY_HEAD", "RECOVERY_EXECUTIVE"));
        assertThat(run("/api/mandates").getStatus()).isEqualTo(403);
        assertThat(run("/api/collections/worklist/page").getStatus()).isEqualTo(200);

        // The firewall keys off the REAL role: an ADMIN working as Recovery Head is not the agency.
        ActorContext.set(new CurrentActor("1", "Admin", "ADMIN", "RECOVERY_HEAD"));
        assertThat(run("/api/loans/page").getStatus()).isEqualTo(200);
        ActorContext.set(new CurrentActor("8", "Arjun", "COLLECTION_HEAD"));
        assertThat(run("/api/mandates").getStatus()).isEqualTo(200);
    }

    @Test
    void customer360IsReadOnlyForTheAgencyExceptRemarksAndCallLogs() {
        assertThat(RecoveryAgencyFirewall.allowed("POST", "/api/customers/42/remarks")).isTrue();
        assertThat(RecoveryAgencyFirewall.allowed("POST", "/api/customers/42/call-logs")).isTrue();
        assertThat(RecoveryAgencyFirewall.allowed("GET", "/api/customers/42")).isTrue();
        assertThat(RecoveryAgencyFirewall.allowed("GET", "/api/applications/7/mandate/history")).isTrue();
        for (String[] w : new String[][] {{"PUT", "/api/customers/42/profile"}, {"POST", "/api/customers/42/sanctioned-amount"},
                {"POST", "/api/customers/42/block"}, {"DELETE", "/api/customers/42"}, {"POST", "/api/customers/42/owner"},
                {"POST", "/api/customers/42/mobile/request-otp"}, {"POST", "/api/applications/7/mandate/7/cancel-active"},
                {"POST", "/api/applications/7/mandate/change-account"}, {"POST", "/api/applications/7/mandate/invite"},
                {"POST", "/api/applications/7/sanction"}, {"POST", "/api/applications/7/documents"},
                {"DELETE", "/api/applications/7/documents/3"}, {"POST", "/api/loan/9/repayments"},
                // V114: adding an Aadhaar number / address is a write the agency never gets.
                {"POST", "/api/customers/42/aadhaar"}, {"PUT", "/api/customers/42/comm-address"},
                {"POST", "/api/applications/profile-completion/aadhaar"},
                {"PUT", "/api/applications/profile-completion/address"}}) {
            assertThat(RecoveryAgencyFirewall.allowed(w[0], w[1])).as(w[0] + " " + w[1]).isFalse();
        }
        // The agency's own work areas keep their writes (scoped by the services).
        assertThat(RecoveryAgencyFirewall.allowed("POST", "/api/collections/cases/x/interactions")).isTrue();
        assertThat(RecoveryAgencyFirewall.allowed("POST", "/api/staff")).isTrue();
    }

    @Test
    void theAgencyMayLogComplaintsAndSendPayLinksButNotRaiseBorrowerComplaints() {
        // Staff side lives under /api/collections (the services scope it to the agency's own book).
        assertThat(RecoveryAgencyFirewall.allowed("POST", "/api/collections/cases/x/pay-link")).isTrue();
        assertThat(RecoveryAgencyFirewall.allowed("GET", "/api/collections/complaints")).isTrue();
        assertThat(RecoveryAgencyFirewall.allowed("POST", "/api/collections/complaints")).isTrue();
        // The borrower endpoint shares /api/applications, a read-only area for the agency: no writes.
        assertThat(RecoveryAgencyFirewall.allowed("POST", "/api/applications/complaints")).isFalse();
    }

    @Test
    void encodedOrMatrixPathsCannotDodgeTheRules() throws Exception {
        ActorContext.set(new CurrentActor("15", "Ravi", "RECOVERY_HEAD"));
        // "%65" decodes to "e": Spring would route this to /api/customers/export.
        assertThat(run("/api/customers/%65xport").getStatus()).isEqualTo(403);
        assertThat(run("/api/customers/export;x=1").getStatus()).isEqualTo(403);
        assertThat(run("/api/collections;jsessionid=1/worklist").getStatus()).isEqualTo(403);
        assertThat(run("/api/customers/42").getStatus()).isEqualTo(200);
    }

    private static MockHttpServletResponse run(String path) throws Exception {
        MockHttpServletRequest req = new MockHttpServletRequest("GET", path);
        MockHttpServletResponse res = new MockHttpServletResponse();
        new RecoveryAgencyFirewall().doFilter(req, res, new MockFilterChain());
        return res;
    }
}
