package com.navix.loan.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.navix.common.exception.BusinessException;
import com.navix.common.security.ActorContext;
import com.navix.common.security.CurrentActor;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.core.namedparam.SqlParameterSource;

class MandateDashboardServiceTest {

    private final NamedParameterJdbcTemplate jdbc = mock(NamedParameterJdbcTemplate.class);
    private final MandateDashboardService service = new MandateDashboardService(jdbc);

    @AfterEach
    void clear() {
        ActorContext.clear();
    }

    @Test
    void activeButLastDebitFailedFiltersOnTheNewestDebitOfAnActiveUncancelledMandate() {
        ActorContext.set(new CurrentActor("5", "x", "COLLECTION_HEAD"));
        when(jdbc.queryForObject(anyString(), any(SqlParameterSource.class), eq(Long.class))).thenReturn(0L);
        service.mandates(null, "active_last_debit_failed", 0, 25);
        ArgumentCaptor<String> sql = ArgumentCaptor.forClass(String.class);
        org.mockito.Mockito.verify(jdbc).queryForObject(sql.capture(), any(SqlParameterSource.class), eq(Long.class));
        assertThat(sql.getValue()).contains("m.status = 'ACTIVE'", "m.cancelled_at is null",
                "from mandate_debit d where d.mandate_id = m.id order by d.id desc", "in ('FAILED', 'FAILED_TECHNICAL')");
    }

    @Test
    void anExecutiveSeesOnlyTheCustomersOnTheirOwnCases() {
        ActorContext.set(new CurrentActor("42", "x", "COLLECTION_EXECUTIVE"));
        when(jdbc.queryForObject(anyString(), any(SqlParameterSource.class), eq(Long.class))).thenReturn(0L);
        service.mandates(null, "ALL", 0, 25);
        ArgumentCaptor<String> sql = ArgumentCaptor.forClass(String.class);
        ArgumentCaptor<SqlParameterSource> params = ArgumentCaptor.forClass(SqlParameterSource.class);
        org.mockito.Mockito.verify(jdbc).queryForObject(sql.capture(), params.capture(), eq(Long.class));
        assertThat(sql.getValue()).contains("cc.assigned_officer_id = :me");
        assertThat(params.getValue().getValue("me")).isEqualTo(42L);
    }

    @Test
    void aHeadSeesTheWholeBook() {
        ActorContext.set(new CurrentActor("5", "x", "COLLECTION_HEAD"));
        when(jdbc.queryForObject(anyString(), any(SqlParameterSource.class), eq(Long.class))).thenReturn(0L);
        service.mandates(null, "ALL", 0, 25);
        ArgumentCaptor<String> sql = ArgumentCaptor.forClass(String.class);
        org.mockito.Mockito.verify(jdbc).queryForObject(sql.capture(), any(SqlParameterSource.class), eq(Long.class));
        assertThat(sql.getValue()).doesNotContain(":me");
    }

    @Test
    void theConsoleIsClosedToEveryoneWithoutMandateDebit() {
        for (String role : new String[] {"RECOVERY_HEAD", "RECOVERY_EXECUTIVE", "DSA", "BORROWER", "ACCOUNTANT"}) {
            ActorContext.set(new CurrentActor("5", "x", role));
            assertThatThrownBy(() -> service.mandates(null, "ALL", 0, 25)).isInstanceOf(BusinessException.class);
        }
    }
}
