package com.navix.scheduler;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.navix.common.featureflag.FeatureFlagService;
import com.navix.loan.service.NocService;
import java.time.LocalDate;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

@ExtendWith(MockitoExtension.class)
class NocDispatchSchedulerTest {

    private static final LocalDate TODAY = LocalDate.of(2026, 12, 3);

    @Mock private NocService nocService;
    @Mock private FeatureFlagService featureFlags;
    @InjectMocks private NocDispatchScheduler scheduler;

    @Test
    void oneFailingLoanDoesNotStopThePass() {
        when(nocService.dueLoanIds(TODAY)).thenReturn(List.of(1L, 2L));
        when(nocService.dispatch(1L, TODAY)).thenThrow(new IllegalStateException("boom"));
        when(nocService.dispatch(2L, TODAY)).thenReturn(NocService.Outcome.SENT);

        scheduler.run(TODAY);

        verify(nocService).dispatch(2L, TODAY);
    }

    @Test
    void theKillSwitchStopsTheSweep() {
        when(featureFlags.isEnabled(NocDispatchScheduler.FLAG, true)).thenReturn(false);

        scheduler.sweep();

        verify(nocService, never()).dueLoanIds(any());
    }
}
