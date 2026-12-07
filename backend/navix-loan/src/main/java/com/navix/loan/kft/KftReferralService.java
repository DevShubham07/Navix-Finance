package com.navix.loan.kft;

import com.navix.common.exception.BusinessException;
import com.navix.common.featureflag.FeatureFlagService;
import com.navix.common.security.BorrowerIdentityPort;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.util.Optional;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.web.util.UriComponentsBuilder;

/**
 * Sends a borrower to Knight Fintech's UTM journey for a Business or Personal loan: token, consent, UTM, redirect.
 * The mobile is always the OTP-verified login mobile read server-side. Not transactional on purpose: the FAILED row
 * must survive the {@code PARTNER_UNAVAILABLE} that follows it, and no DB transaction should span a network call.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class KftReferralService {

    public static final String FLAG = "kft-referral";
    private static final ZoneId IST = ZoneId.of("Asia/Kolkata");

    private final FeatureFlagService flags;
    private final KftProperties props;
    private final KftClient client;
    private final KftReferralRepository repository;
    private final BorrowerIdentityPort identity;

    /** Flag on, secret set, and the borrower's login mobile is on the allowlist (blank list = everyone). */
    public boolean availability(Long customerId) {
        return mobileIfAvailable(customerId).isPresent();
    }

    public String handover(Long customerId, String product, String source, String consentVersion,
                           boolean consentGiven) {
        if (!consentGiven || consentVersion == null || consentVersion.isBlank()) {
            throw new BusinessException("CONSENT_REQUIRED", "Please accept the consent to continue");
        }
        String prod = product == null ? "" : product.trim().toUpperCase();
        String src = source == null ? "" : source.trim().toUpperCase();
        if (!prod.equals("BUSINESS") && !prod.equals("PERSONAL")) {
            throw new BusinessException("INVALID_PRODUCT", "Unknown loan product");
        }
        if (!src.equals("SIGNUP") && !src.equals("DASHBOARD")) {
            throw new BusinessException("INVALID_SOURCE", "Unknown source");
        }
        String mobile = mobileIfAvailable(customerId).orElseThrow(() -> new BusinessException(
                "PARTNER_NOT_AVAILABLE", "Partner loans are not available for your account yet"));

        String pcid = "DB" + customerId;
        Instant now = Instant.now();
        KftReferral row = new KftReferral();
        row.setCustomerId(customerId);
        row.setPartnerCustomerId(pcid);
        row.setMobile(mobile);
        row.setProduct(prod);
        row.setSource(src);
        row.setConsentVersion(consentVersion.trim());
        row.setConsentAt(now);
        try {
            String token = client.token(pcid, mobile);
            // KFT's consent record is best-effort: our own consent (version + time) is on the row, and a KFT-side
            // rejection must not strand the borrower (KFT shows its own pop-up if it holds no consent).
            try {
                client.consent(token, pcid, mobile, "Customer consented on DhanBoost (NAVIX Finance Private Limited) to "
                        + "share details with Aurix / Knight Fintech for a " + prod.toLowerCase() + " loan; consent "
                        + row.getConsentVersion(), OffsetDateTime.ofInstant(now, IST));
            } catch (KftException e) {
                row.setErrorCode("CONSENT_" + e.code());
            }
            String utm = client.utm(pcid, mobile, prod.toLowerCase() + "_loan");
            row.setUtmCode(UriComponentsBuilder.fromUriString(utm).build().getQueryParams().getFirst("utm_code"));
            row.setStatus("SENT");
            repository.save(row);
            return withAuthToken(utm, token);
        } catch (KftException e) {
            row.setUtmCode(null);
            row.setStatus("FAILED");
            row.setErrorCode(e.code());
            repository.save(row);
            throw new BusinessException("PARTNER_UNAVAILABLE", "Our partner is not reachable right now");
        }
    }

    static String withAuthToken(String utm, String token) {
        return utm + (utm.contains("?") ? "&" : "?") + "AuthToken=" + URLEncoder.encode(token, StandardCharsets.UTF_8);
    }

    private Optional<String> mobileIfAvailable(Long customerId) {
        if (!flags.isEnabled(FLAG, false) || !props.configured()) {
            return Optional.empty();
        }
        return identity.loginMobile(customerId).filter(props::mobileAllowed);
    }
}
