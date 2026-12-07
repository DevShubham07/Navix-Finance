package com.navix.loan.kft;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.InputStream;
import java.net.http.HttpClient;
import java.security.KeyStore;
import java.security.cert.Certificate;
import java.security.cert.CertificateFactory;
import java.security.cert.X509Certificate;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.time.format.DateTimeFormatter;
import java.util.Map;
import javax.net.ssl.SSLContext;
import javax.net.ssl.TrustManagerFactory;
import javax.net.ssl.X509TrustManager;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.MediaType;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

/**
 * Knight Fintech (Aurix) auth host: generate_token, consent, utm_generation. Every failure is a
 * {@link KftException}. The token and the audience secret are never logged; only the call, HTTP status and
 * {@code Meta.Message} are.
 *
 * <p>KFT serves an incomplete TLS chain (the SSL2BUY/Sectigo intermediate is missing), which Java rejects, so this
 * client alone trusts the JDK defaults plus the bundled intermediate. Verification is never disabled.
 */
@Slf4j
@Component
public class KftClient {

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final String INTERMEDIATE = "/kft/sectigo-ssl2buy-intermediate.pem";

    private final KftProperties props;
    private final RestClient http;

    public KftClient(KftProperties props) {
        this.props = props;
        HttpClient jdk = HttpClient.newBuilder().sslContext(sslContext())
                .connectTimeout(Duration.ofSeconds(5)).build();
        JdkClientHttpRequestFactory f = new JdkClientHttpRequestFactory(jdk);
        f.setReadTimeout(Duration.ofSeconds(15));
        this.http = RestClient.builder().requestFactory(f).build();
    }

    /** A fresh per-customer token. */
    public String token(String partnerCustomerId, String mobile) {
        JsonNode data = post("generate_token", partnerCustomerId, true, null,
                Map.of("PartnerCustomerID", partnerCustomerId, "MobileNumber", mobile));
        String token = data.path("Token").asText("");
        if (token.isEmpty()) {
            throw new KftException("KFT_NO_TOKEN", "generate_token returned no token");
        }
        return token;
    }

    /** Records the borrower's consent at KFT. The token travels as {@code X-Aurix-Token} (K-Aurix-Token is 401). */
    public void consent(String token, String partnerCustomerId, String mobile, String description, OffsetDateTime at) {
        post("consent", partnerCustomerId, false, token, Map.of(
                "MobileNumber", mobile, "IsConsentGiven", true, "ConsentDescription", description,
                "ConsentTimestamp", at.format(DateTimeFormatter.ISO_OFFSET_DATE_TIME),
                "PartnerCode", props.partnerCode(), "PartnerCustID", partnerCustomerId));
    }

    /** KFT's journey URL for this (mobile, id) pair, e.g. {@code https://…/?utm_code=UTM-…}. */
    public String utm(String partnerCustomerId, String mobile, String campaign) {
        String url = post("utm_generation", partnerCustomerId, false, null, Map.of(
                "UTMSource", props.utmSource(), "UTMMedium", "Sms", "UTMCampaign", campaign,
                "MobileNumber", mobile)).path("UTM").asText("");
        if (url.isEmpty()) {
            throw new KftException("KFT_NO_UTM", "utm_generation returned no link");
        }
        return url;
    }

    private JsonNode post(String path, String partnerCustomerId, boolean withSecret, String token, Object body) {
        try {
            RestClient.RequestBodySpec req = http.post().uri(props.authBaseUrl() + "/api/" + path)
                    .contentType(MediaType.APPLICATION_JSON)
                    .header("K-Aurix-Version", props.apiVersion())
                    .header("X-Aurix-PartnerCustomerId", partnerCustomerId);
            if (withSecret) {
                req.header("K-Aurix-AudienceSecretCode", props.audienceSecret());
            }
            if (token != null) {
                req.header("X-Aurix-Token", token);
            }
            var res = req.body(body).retrieve().onStatus(HttpStatusCode::isError, (r, s) -> { })
                    .toEntity(String.class);
            return data(path, res.getStatusCode().value(), res.getBody());
        } catch (KftException e) {
            throw e;
        } catch (RuntimeException e) {
            log.warn("KFT {} unreachable exception={}", path, e.getClass().getSimpleName());
            throw new KftException("KFT_UNREACHABLE", "KFT " + path + " unreachable");
        }
    }

    /** Parses the {@code {Data, Meta}} envelope (tolerating a .NET {@code Result} wrapper); throws unless Meta.Success. */
    static JsonNode data(String path, int httpStatus, String body) {
        JsonNode root;
        try {
            root = JSON.readTree(body == null ? "" : body);
        } catch (Exception e) {
            root = null;
        }
        if (root == null || root.isMissingNode()) {
            log.warn("KFT {} http={} unparseable body", path, httpStatus);
            throw new KftException("KFT_BAD_RESPONSE", "KFT " + path + " returned an unreadable response");
        }
        JsonNode env = root.hasNonNull("Result") ? root.get("Result") : root;
        JsonNode meta = env.path("Meta");
        if (!meta.path("Success").asBoolean(false)) {
            String status = meta.path("StatusCode").asText(String.valueOf(httpStatus));
            log.warn("KFT {} failed http={} status={} message={}", path, httpStatus, status,
                    meta.path("Message").asText(""));
            throw new KftException("KFT_" + status.replaceAll("[^0-9A-Za-z]", ""), "KFT " + path + " failed");
        }
        return env.path("Data");
    }

    /** JDK default trust plus the Sectigo intermediate KFT forgets to serve. */
    static SSLContext sslContext() {
        try {
            TrustManagerFactory defaults = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
            defaults.init((KeyStore) null);
            KeyStore ks = KeyStore.getInstance(KeyStore.getDefaultType());
            ks.load(null, null);
            int i = 0;
            for (var tm : defaults.getTrustManagers()) {
                if (tm instanceof X509TrustManager x) {
                    for (X509Certificate c : x.getAcceptedIssuers()) {
                        ks.setCertificateEntry("jdk" + i++, c);
                    }
                }
            }
            try (InputStream in = KftClient.class.getResourceAsStream(INTERMEDIATE)) {
                Certificate c = CertificateFactory.getInstance("X.509").generateCertificate(in);
                ks.setCertificateEntry("sectigo-ssl2buy", c);
            }
            TrustManagerFactory tmf = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
            tmf.init(ks);
            SSLContext ctx = SSLContext.getInstance("TLS");
            ctx.init(null, tmf.getTrustManagers(), null);
            return ctx;
        } catch (Exception e) {
            throw new IllegalStateException("Cannot build the KFT TLS trust store", e);
        }
    }
}
