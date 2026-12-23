package com.aicc.eventmanagement.repositories;

import com.aicc.eventmanagement.entities.VendorApplication;
import com.aicc.eventmanagement.enums.VendorApplicationStatus;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;
import java.util.Optional;

/**
 * Finds vendor applications and locks one during review; duplicate checks only match applications in the requested state.
 */
public interface VendorApplicationRepository extends JpaRepository<VendorApplication, Long> {

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select application from VendorApplication application where application.id = :id")
    Optional<VendorApplication> findByIdForUpdate(@Param("id") Long id);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    Optional<VendorApplication> findByEmailVerificationTokenHash(String tokenHash);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    Optional<VendorApplication> findFirstByEmailIgnoreCaseAndStatusOrderByIdDesc(String email, VendorApplicationStatus status);

    Optional<VendorApplication> findTopByEmailIgnoreCaseAndStatusOrderByIdDesc(String email, VendorApplicationStatus status);

    List<VendorApplication> findByStatusOrderByCreatedAtAsc(VendorApplicationStatus status);

    List<VendorApplication> findAllByOrderByCreatedAtDesc();

    List<VendorApplication> findByVendorIdInOrderByCreatedAtDesc(List<Long> vendorIds);

    boolean existsByEmailIgnoreCaseAndStatus(String email, VendorApplicationStatus status);

    boolean existsByUsernameAndStatus(String username, VendorApplicationStatus status);

    Optional<VendorApplication> findFirstByUsernameAndStatus(String username, VendorApplicationStatus status);
}
