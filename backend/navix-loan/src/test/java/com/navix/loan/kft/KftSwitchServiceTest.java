package com.navix.loan.kft;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.navix.common.exception.BusinessException;
import com.navix.common.featureflag.FeatureFlag;
import com.navix.common.featureflag.FeatureFlagRepository;
import com.navix.common.security.ActorContext;
import com.navix.common.security.CurrentActor;
import java.util.Optional;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

@ExtendWith(MockitoExtension.class)
class KftSwitchServiceTest {

    @Mock private FeatureFlagRepository repository;

    private final KftProperties props = new KftProperties("https://h", "s", "NX", "NX", "v3", "9561362974,9000000000");

    @AfterEach
    void clear() {
        ActorContext.clear();
    }

    @Test
    void nonAdminIsRefused() {
        KftSwitchService service = new KftSwitchService(repository, props);
        ActorContext.set(new CurrentActor("9", "9", "CREDIT_HEAD"));
        assertThatThrownBy(() -> service.setEnabled(false)).isInstanceOf(BusinessException.class)
                .hasFieldOrPropertyWithValue("code", "FORBIDDEN_ROLE");
        assertThatThrownBy(service::status).isInstanceOf(BusinessException.class);
        verify(repository, never()).save(any());
    }

    @Test
    void adminFlipsTheFlagAndSeesConfig() {
        KftSwitchService service = new KftSwitchService(repository, props);
        ActorContext.set(new CurrentActor("1", "1", "ADMIN"));
        FeatureFlag row = new FeatureFlag();
        row.setFlagKey("kft-referral");
        row.setEnabled(true);
        when(repository.findByFlagKey("kft-referral")).thenReturn(Optional.of(row));
        when(repository.save(any(FeatureFlag.class))).thenAnswer(i -> i.getArgument(0));

        KftSwitchService.Status off = service.setEnabled(false);
        assertThat(off.enabled()).isFalse();
        assertThat(off.configured()).isTrue();
        assertThat(off.allowlistSize()).isEqualTo(2);
        assertThat(row.isEnabled()).isFalse();
    }
}
