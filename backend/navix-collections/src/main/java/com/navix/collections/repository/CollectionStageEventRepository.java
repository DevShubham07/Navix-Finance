package com.navix.collections.repository;

import com.navix.collections.entity.CollectionStageEvent;
import java.util.List;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;

public interface CollectionStageEventRepository extends JpaRepository<CollectionStageEvent, Long> {

    List<CollectionStageEvent> findByCaseIdOrderByCreatedAtDesc(UUID caseId);
}
