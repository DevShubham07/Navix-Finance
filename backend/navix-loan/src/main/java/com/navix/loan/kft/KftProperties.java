package com.navix.loan.kft;

import java.util.Arrays;
import java.util.Set;
import java.util.stream.Collectors;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Knight Fintech (Aurix) partner-loan settings ({@code navix.kft.*}).
 *
 * @param audienceSecret SECRET sent as {@code K-Aurix-AudienceSecretCode}; never logged. Blank = feature unavailable
 * @param allowedMobiles comma-separated 10-digit mobiles that may use partner loans; blank = everyone
 */
@ConfigurationProperties(prefix = "navix.kft")
public record KftProperties(
        String authBaseUrl,
        String audienceSecret,
        String utmSource,
        String partnerCode,
        String apiVersion,
        String allowedMobiles
) {
    public boolean configured() {
        return audienceSecret != null && !audienceSecret.isBlank();
    }

    /** The allowlist; empty = no restriction. */
    public Set<String> allowlist() {
        if (allowedMobiles == null || allowedMobiles.isBlank()) {
            return Set.of();
        }
        return Arrays.stream(allowedMobiles.split(",")).map(String::trim).filter(s -> !s.isEmpty())
                .collect(Collectors.toUnmodifiableSet());
    }

    public boolean mobileAllowed(String mobile) {
        Set<String> list = allowlist();
        return list.isEmpty() || list.contains(mobile);
    }
}
