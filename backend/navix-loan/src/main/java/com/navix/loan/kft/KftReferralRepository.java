package com.navix.loan.kft;

import java.time.Instant;
import java.util.List;
import org.springframework.data.jpa.repository.JpaRepository;

public interface KftReferralRepository extends JpaRepository<KftReferral, Long> {

    List<KftReferral> findByCustomerIdOrderByIdDesc(Long customerId);

    List<KftReferral> findByCreatedAtGreaterThanEqualAndCreatedAtLessThanOrderByIdDesc(Instant from, Instant to);
}
