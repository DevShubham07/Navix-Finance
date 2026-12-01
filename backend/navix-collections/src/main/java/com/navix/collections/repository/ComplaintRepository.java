package com.navix.collections.repository;

import com.navix.collections.entity.Complaint;
import java.time.Instant;
import java.util.Collection;
import java.util.List;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface ComplaintRepository extends JpaRepository<Complaint, Long> {

    List<Complaint> findByCustomerIdAndSourceOrderByCreatedAtDesc(Long customerId, String source);

    long countByCustomerIdAndSourceAndCreatedAtGreaterThanEqual(Long customerId, String source, Instant since);

    /** Filtered register. {@code scoped} false = whole book (loanIds ignored); true = only {@code loanIds} (never empty). */
    @Query("select c from Complaint c where (:status is null or c.status = :status)"
            + " and (:category is null or c.category = :category)"
            + " and (:customerId is null or c.customerId = :customerId)"
            + " and (:scoped = false or c.loanId in :loanIds)")
    Page<Complaint> search(@Param("status") String status, @Param("category") String category,
                           @Param("customerId") Long customerId, @Param("scoped") boolean scoped,
                           @Param("loanIds") Collection<Long> loanIds, Pageable pageable);
}
