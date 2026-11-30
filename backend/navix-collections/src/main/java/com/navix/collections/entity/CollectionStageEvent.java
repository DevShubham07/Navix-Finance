package com.navix.collections.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.UUID;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

/**
 * Append-only trail of a case moving between Collection and Recovery (V111): every "Send to Recovery"
 * and every recall, with who did it, the DPD at that moment and the reason given.
 */
@Entity
@Table(name = "collection_stage_event")
@Getter
@Setter
@NoArgsConstructor
public class CollectionStageEvent {

    public static final String SENT_TO_RECOVERY = "SENT_TO_RECOVERY";
    public static final String RECALLED = "RECALLED";

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "case_id", nullable = false)
    private UUID caseId;

    @Column(name = "loan_id", nullable = false)
    private Long loanId;

    @Column(name = "action", nullable = false)
    private String action;

    @Column(name = "dpd", nullable = false)
    private int dpd;

    @Column(name = "actor_id")
    private Long actorId;

    @Column(name = "actor_role")
    private String actorRole;

    @Column(name = "note")
    private String note;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt = Instant.now();
}
