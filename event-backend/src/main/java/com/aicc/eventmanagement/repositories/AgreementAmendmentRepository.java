package com.aicc.eventmanagement.repositories;

import com.aicc.eventmanagement.entities.AgreementAmendment;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

/** Reads the updated agreements recorded for a booked inquiry, oldest first. */
public interface AgreementAmendmentRepository extends JpaRepository<AgreementAmendment, Long> {
    List<AgreementAmendment> findByInquiryIdOrderByAmendmentNumberAsc(Long inquiryId);
    Optional<AgreementAmendment> findByIdAndInquiryId(Long id, Long inquiryId);
}
