package com.navix.loan.kft;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

/** One partner-loan handover attempt (V117). Append-only. */
@Entity
@Table(name = "kft_referral")
@Getter
@Setter
@NoArgsConstructor
public class KftReferral {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "customer_id", nullable = false)
    private Long customerId;

    @Column(name = "partner_customer_id", nullable = false, length = 40)
    private String partnerCustomerId;

    @Column(name = "mobile", nullable = false, length = 10)
    private String mobile;

    /** BUSINESS | PERSONAL. */
    @Column(name = "product", nullable = false, length = 20)
    private String product;

    /** SIGNUP | DASHBOARD. */
    @Column(name = "source", nullable = false, length = 20)
    private String source;

    @Column(name = "consent_version", nullable = false, length = 40)
    private String consentVersion;

    @Column(name = "consent_at", nullable = false)
    private Instant consentAt;

    @Column(name = "utm_code", length = 80)
    private String utmCode;

    /** SENT | FAILED. */
    @Column(name = "status", nullable = false, length = 10)
    private String status;

    @Column(name = "error_code", length = 80)
    private String errorCode;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt = Instant.now();
}
