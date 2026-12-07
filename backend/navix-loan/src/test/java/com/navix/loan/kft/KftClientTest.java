package com.navix.loan.kft;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;

class KftClientTest {

    private static final String OK = "{\"Data\":{\"UTM\":\"https://x/?utm_code=UTM-1\"},"
            + "\"Meta\":{\"Success\":true,\"StatusCode\":\"200\",\"Message\":\"ok\"}}";

    @Test
    void successEnvelopeYieldsData() {
        assertThat(KftClient.data("utm_generation", 200, OK).path("UTM").asText()).isEqualTo("https://x/?utm_code=UTM-1");
    }

    @Test
    void resultWrappedEnvelopeIsUnwrapped() {
        String wrapped = "{\"Result\":" + OK + ",\"Id\":1,\"Status\":5,\"IsCompleted\":true}";
        assertThat(KftClient.data("utm_generation", 200, wrapped).path("UTM").asText()).startsWith("https://x/");
    }

    @Test
    void failureMetaBecomesKftExceptionWithStatusCode() {
        String bad = "{\"Data\":null,\"Meta\":{\"Success\":false,\"StatusCode\":\"400\",\"Message\":\"Invalid Partner ID.\"}}";
        assertThatThrownBy(() -> KftClient.data("consent", 400, bad)).isInstanceOf(KftException.class)
                .hasFieldOrPropertyWithValue("code", "KFT_400");
    }

    @Test
    void unreadableBodyIsBadResponse() {
        assertThatThrownBy(() -> KftClient.data("consent", 502, "<html>")).isInstanceOf(KftException.class)
                .hasFieldOrPropertyWithValue("code", "KFT_BAD_RESPONSE");
        assertThatThrownBy(() -> KftClient.data("consent", 502, null)).isInstanceOf(KftException.class);
    }

    @Test
    void trustContextLoadsTheBundledIntermediate() {
        assertThat(KftClient.sslContext()).isNotNull();
    }
}
