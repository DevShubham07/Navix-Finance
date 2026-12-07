package com.navix.loan.kft;

import com.navix.common.exception.BusinessException;
import com.navix.common.featureflag.FeatureFlag;
import com.navix.common.featureflag.FeatureFlagRepository;
import com.navix.common.security.ActorContext;
import com.navix.common.security.CurrentActor;
import java.time.Instant;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** ADMIN switch for partner loans: upserts the {@code kft-referral} flag (Staff -> Settings). */
@Service
@RequiredArgsConstructor
public class KftSwitchService {

    private final FeatureFlagRepository featureFlagRepository;
    private final KftProperties props;

    /** {@code configured} = the audience secret is set; {@code allowlistSize} 0 = open to everyone. */
    public record Status(boolean enabled, boolean configured, int allowlistSize, String updatedBy, Instant updatedAt) {
    }

    @Transactional(readOnly = true)
    public Status status() {
        requireAdmin();
        return featureFlagRepository.findByFlagKey(KftReferralService.FLAG).map(this::statusOf)
                .orElseGet(() -> new Status(false, props.configured(), props.allowlist().size(), null, null));
    }

    @Transactional
    public Status setEnabled(boolean enabled) {
        requireAdmin();
        FeatureFlag flag = featureFlagRepository.findByFlagKey(KftReferralService.FLAG).orElseGet(() -> {
            FeatureFlag f = new FeatureFlag();
            f.setFlagKey(KftReferralService.FLAG);
            f.setDescription("Partner loans (KFT / Aurix). Flipped by ADMIN from Staff -> Settings.");
            return f;
        });
        flag.setEnabled(enabled);
        return statusOf(featureFlagRepository.save(flag));
    }

    private Status statusOf(FeatureFlag f) {
        return new Status(f.isEnabled(), props.configured(), props.allowlist().size(), f.getUpdatedBy(), f.getUpdatedAt());
    }

    private static void requireAdmin() {
        CurrentActor actor = ActorContext.get();
        if (actor == null || !"ADMIN".equals(actor.role())) {
            throw new BusinessException("FORBIDDEN_ROLE", "This action requires role ADMIN");
        }
    }
}
