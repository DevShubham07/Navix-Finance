package com.navix.loan.kft;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.navix.common.exception.BusinessException;
import com.navix.common.featureflag.FeatureFlagService;
import com.navix.common.security.BorrowerIdentityPort;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

@ExtendWith(MockitoExtension.class)
class KftReferralServiceTest {

    @Mock private FeatureFlagService flags;
    @Mock private KftClient client;
    @Mock private KftReferralRepository repository;
    @Mock private BorrowerIdentityPort identity;

    private KftReferralService service(String secret, String allowed) {
        return new KftReferralService(flags, new KftProperties("https://h", secret, "NX", "NX", "v3", allowed),
                client, repository, identity);
    }

    @BeforeEach
    void defaults() {
        org.mockito.Mockito.lenient().when(flags.isEnabled("kft-referral", false)).thenReturn(true);
        org.mockito.Mockito.lenient().when(identity.loginMobile(10234L)).thenReturn(Optional.of("9561362974"));
    }

    @Test
    void availabilityGates() {
        assertThat(service("s", "").availability(10234L)).isTrue();                  // blank allowlist = everyone
        assertThat(service("s", "9561362974, 9000000000").availability(10234L)).isTrue();
        assertThat(service("s", "9000000000").availability(10234L)).isFalse();        // allowlist miss
        assertThat(service("", "").availability(10234L)).isFalse();                   // blank secret
        when(flags.isEnabled("kft-referral", false)).thenReturn(false);
        assertThat(service("s", "").availability(10234L)).isFalse();                  // flag off
    }

    @Test
    void unavailableRefusesHandover() {
        assertThatThrownBy(() -> service("s", "9000000000").handover(10234L, "BUSINESS", "SIGNUP", "v1", true))
                .isInstanceOf(BusinessException.class).hasFieldOrPropertyWithValue("code", "PARTNER_NOT_AVAILABLE");
        verify(repository, never()).save(any());
    }

    @Test
    void consentIsRequired() {
        assertThatThrownBy(() -> service("s", "").handover(10234L, "BUSINESS", "SIGNUP", "v1", false))
                .hasFieldOrPropertyWithValue("code", "CONSENT_REQUIRED");
    }

    @Test
    void successEncodesTokenAndStoresSentRow() {
        when(client.token("DB10234", "9561362974")).thenReturn("a+b/c=");
        when(client.utm("DB10234", "9561362974", "personal_loan")).thenReturn("https://nx-web/?utm_code=UTM-9");

        String url = service("s", "").handover(10234L, "personal", "dashboard", "kft-1", true);

        assertThat(url).isEqualTo("https://nx-web/?utm_code=UTM-9&AuthToken=a%2Bb%2Fc%3D");
        ArgumentCaptor<KftReferral> row = ArgumentCaptor.forClass(KftReferral.class);
        verify(repository).save(row.capture());
        assertThat(row.getValue().getStatus()).isEqualTo("SENT");
        assertThat(row.getValue().getUtmCode()).isEqualTo("UTM-9");
        assertThat(row.getValue().getProduct()).isEqualTo("PERSONAL");
        assertThat(row.getValue().getPartnerCustomerId()).isEqualTo("DB10234");
    }

    @Test
    void consentRejectionDoesNotBlockTheHandover() {
        when(client.token(anyString(), anyString())).thenReturn("t");
        org.mockito.Mockito.doThrow(new KftException("KFT_400", "x")).when(client).consent(anyString(), anyString(),
                anyString(), anyString(), any());
        when(client.utm(anyString(), anyString(), anyString())).thenReturn("https://nx-web/?utm_code=U");

        assertThat(service("s", "").handover(10234L, "BUSINESS", "SIGNUP", "v1", true)).contains("AuthToken=t");
        ArgumentCaptor<KftReferral> row = ArgumentCaptor.forClass(KftReferral.class);
        verify(repository).save(row.capture());
        assertThat(row.getValue().getStatus()).isEqualTo("SENT");
        assertThat(row.getValue().getErrorCode()).isEqualTo("CONSENT_KFT_400");
    }

    @Test
    void clientFailureSavesFailedRowThenThrows() {
        when(client.token(anyString(), anyString())).thenThrow(new KftException("KFT_UNREACHABLE", "x"));

        assertThatThrownBy(() -> service("s", "").handover(10234L, "BUSINESS", "SIGNUP", "v1", true))
                .isInstanceOf(BusinessException.class).hasFieldOrPropertyWithValue("code", "PARTNER_UNAVAILABLE");
        ArgumentCaptor<KftReferral> row = ArgumentCaptor.forClass(KftReferral.class);
        verify(repository).save(row.capture());
        assertThat(row.getValue().getStatus()).isEqualTo("FAILED");
        assertThat(row.getValue().getErrorCode()).isEqualTo("KFT_UNREACHABLE");
    }
}
