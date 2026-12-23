package com.aicc.eventmanagement.repositories;

import com.aicc.eventmanagement.entities.VendorAssignment;
import com.aicc.eventmanagement.enums.EventStatus;
import com.aicc.eventmanagement.enums.VendorAssignmentStatus;
import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

/**
 * Finds vendor offers and date conflicts, and tracks responses and workload. Offer claiming is guarded so only one vendor can claim an open offer.
 */
@Repository
public interface VendorAssignmentRepository extends JpaRepository<VendorAssignment, Long> {

    // Override findById to load the relationships needed by the single assignment view.
    @EntityGraph(attributePaths = {"event", "event.inquiry", "event.inquiry.coordinator", "vendor"})
    Optional<VendorAssignment> findById(Long id);

    @EntityGraph(attributePaths = {"event", "event.inquiry", "event.inquiry.coordinator", "vendor"})
    List<VendorAssignment> findByEventId(Long eventId);

    @Query("select va.event.id from VendorAssignment va where va.id = :id")
    Optional<Long> findEventIdForAssignment(@Param("id") Long id);

    @Query("SELECT va FROM VendorAssignment va " +
            "JOIN FETCH va.event event " +
            "JOIN FETCH event.inquiry inquiry " +
            "LEFT JOIN FETCH va.vendor " +
            "WHERE va.id = :assignmentId")
    Optional<VendorAssignment> findDetailedById(@Param("assignmentId") Long assignmentId);

    @Query("SELECT va FROM VendorAssignment va " +
            "JOIN FETCH va.event event " +
            "JOIN FETCH event.inquiry inquiry " +
            "LEFT JOIN FETCH va.vendor " +
            "WHERE event.id = :eventId")
    List<VendorAssignment> findDetailedByEventId(@Param("eventId") Long eventId);

    @EntityGraph(attributePaths = {"event", "event.inquiry", "event.inquiry.coordinator", "vendor"})
    List<VendorAssignment> findByVendorId(Long vendorId);

    @EntityGraph(attributePaths = {"event", "event.inquiry", "event.inquiry.coordinator", "vendor"})
    @Query("select va from VendorAssignment va where va.vendor.id = :vendorId")
    List<VendorAssignment> findDetailedByVendorId(@Param("vendorId") Long vendorId);

    @EntityGraph(attributePaths = {"event", "event.inquiry", "event.inquiry.coordinator", "vendor"})
    List<VendorAssignment> findByStatus(VendorAssignmentStatus status);

    @EntityGraph(attributePaths = {"event", "event.inquiry", "event.inquiry.coordinator", "vendor"})
    @Query("SELECT va FROM VendorAssignment va WHERE va.event.id = :eventId AND va.serviceCategory = :category")
    List<VendorAssignment> findByEventIdAndServiceCategory(
            @Param("eventId") Long eventId,
            @Param("category") String category
    );

    @EntityGraph(attributePaths = {"event", "event.inquiry", "event.inquiry.coordinator", "vendor"})
    @Query("SELECT va FROM VendorAssignment va WHERE va.vendor.id = :vendorId AND va.status = :status")
    List<VendorAssignment> findByVendorIdAndStatus(
            @Param("vendorId") Long vendorId,
            @Param("status") VendorAssignmentStatus status
    );

    @Query("SELECT va FROM VendorAssignment va WHERE va.status = 'PENDING' AND va.assignedAt < :cutoffDate")
    List<VendorAssignment> findPendingAssignmentsOlderThan(
            @Param("cutoffDate") LocalDateTime cutoffDate
    );

    /**
     * Offers that have passed their own deadline without an answer.
     *
     * Uses expires_at rather than an age cutoff computed by the caller, so the
     * deadline shown to the vendor and the deadline enforced by the scheduler are
     * the same stored value and cannot drift apart if the configured window changes.
     */
    @Query("SELECT va.id AS id, va.event.id AS eventId FROM VendorAssignment va " +
            "WHERE va.status = 'PENDING' AND va.expiresAt <= :now ORDER BY va.event.id, va.id")
    List<DueOffer> findExpiredPendingOffers(@Param("now") LocalDateTime now);

    interface DueOffer {
        Long getId();
        Long getEventId();
    }

    @Query("SELECT va FROM VendorAssignment va WHERE va.status = :status AND va.serviceCategory = :category")
    List<VendorAssignment> findByStatusAndServiceCategory(
            @Param("status") VendorAssignmentStatus status,
            @Param("category") String category
    );

    @Query("SELECT va FROM VendorAssignment va " +
            "WHERE va.status = 'OPEN' AND va.serviceCategory = :category " +
            "AND va.event.status NOT IN :deadStatuses")
    List<VendorAssignment> findOpenAssignmentsForCategory(
            @Param("category") String category,
            @Param("deadStatuses") List<EventStatus> deadStatuses
    );

    @Query("SELECT va FROM VendorAssignment va " +
            "WHERE va.status = 'OPEN' AND va.serviceCategory IN :categories " +
            "AND va.event.status NOT IN :deadStatuses " +
            "ORDER BY va.createdAt ASC")
    List<VendorAssignment> findOpenAssignmentsForCategories(
            @Param("categories") List<String> categories,
            @Param("deadStatuses") List<EventStatus> deadStatuses
    );

    /**
     * Atomic claim of an OPEN assignment.
     *
     * Native SQL because JPQL does not allow an association path (va.vendor.id) in an
     * UPDATE SET clause. The WHERE status = 'OPEN' guard makes the claim atomic, so
     * concurrent vendors cannot both win (the loser gets 0 rows).
     *
     * An OPEN row now carries no vendor at all, so this fills in a blank rather than
     * overwriting somebody. responded_at is explicitly nulled: claiming an offer is
     * not answering it, and the claimer still has to accept or decline. assigned_at
     * is stamped here because it means "when a vendor was attached", which for a pool
     * row is later than created_at ("when it was opened to the pool").
     *
     * clearAutomatically/flushAutomatically force the persistence context to be flushed
     * before and detached after the update, so the caller's re-read sees the new row
     * instead of the stale pre-claim state cached in the first-level cache.
     */
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query(
            value = "UPDATE vendor_assignments SET status = 'PENDING', vendor_id = :vendorId, " +
                    "vendor_name = (SELECT company_name FROM vendors WHERE id = :vendorId), " +
                    "responded_at = NULL, assigned_at = NOW(), expires_at = :expiresAt " +
                    "WHERE id = :assignmentId AND status = 'OPEN'",
            nativeQuery = true
    )
    int claimOpenAssignment(
            @Param("assignmentId") Long assignmentId,
            @Param("vendorId") Long vendorId,
            @Param("expiresAt") LocalDateTime expiresAt
    );

    @Query("SELECT COUNT(va) FROM VendorAssignment va WHERE va.vendor.id = :vendorId AND va.status = 'ACCEPTED'")
    long countActiveAssignmentsByVendor(Long vendorId);

    @Query("SELECT COUNT(va) FROM VendorAssignment va WHERE va.vendor.id = :vendorId AND va.status IN ('ACCEPTED', 'PENDING')")
    long countTotalAssignmentsByVendor(Long vendorId);

    boolean existsByEventIdAndVendorId(Long eventId, Long vendorId);

    @Query("SELECT COUNT(va) > 0 FROM VendorAssignment va " +
            "JOIN va.event e " +
            "JOIN e.inquiry i " +
            "WHERE va.vendor.id = :vendorId " +
            "AND va.status = 'ACCEPTED' " +
            "AND :date BETWEEN i.eventDate AND COALESCE(i.endDate, i.eventDate)")
    boolean hasActiveAssignmentOnDate(
            @Param("vendorId") Long vendorId,
            @Param("date") LocalDate date
    );

    @Query("SELECT COUNT(va) > 0 FROM VendorAssignment va " +
            "JOIN va.event e " +
            "JOIN e.inquiry i " +
            "WHERE va.vendor.id = :vendorId " +
            "AND va.status IN ('PENDING', 'ACCEPTED') " +
            "AND :date BETWEEN i.eventDate AND COALESCE(i.endDate, i.eventDate)")
    boolean hasConflictingAssignmentOnDate(
            @Param("vendorId") Long vendorId,
            @Param("date") LocalDate date
    );

    @Query("SELECT COUNT(va) > 0 FROM VendorAssignment va " +
            "JOIN va.event e JOIN e.inquiry i " +
            "WHERE va.vendor.id = :vendorId " +
            "AND va.status IN ('PENDING', 'ACCEPTED') " +
            "AND :date BETWEEN i.eventDate AND COALESCE(i.endDate, i.eventDate) " +
            "AND e.id <> :excludedEventId")
    boolean hasConflictingAssignmentOnDateExcludingEvent(
            @Param("vendorId") Long vendorId,
            @Param("date") LocalDate date,
            @Param("excludedEventId") Long excludedEventId
    );

    @Query("SELECT COUNT(va) > 0 FROM VendorAssignment va " +
            "JOIN va.event e JOIN e.inquiry i " +
            "WHERE va.vendor.id = :vendorId " +
            "AND va.status IN ('PENDING', 'ACCEPTED') " +
            "AND :date BETWEEN i.eventDate AND COALESCE(i.endDate, i.eventDate) " +
            "AND va.event.id != :eventId")
    boolean hasActiveAssignmentOnDateExcludingEvent(
            @Param("vendorId") Long vendorId,
            @Param("date") LocalDate date,
            @Param("eventId") Long eventId
    );

    @Query("SELECT va.vendor.id, COUNT(va) FROM VendorAssignment va " +
            "WHERE va.vendor.id IN :vendorIds " +
            "AND va.status IN ('ACCEPTED', 'PENDING') " +
            "GROUP BY va.vendor.id")
    List<Object[]> countActiveAssignmentsByVendors(@Param("vendorIds") List<Long> vendorIds);

    @Query("""
            SELECT COUNT(va) > 0 FROM VendorAssignment va
            JOIN va.event e JOIN e.inquiry i
            WHERE va.vendor.id = :vendorId AND va.status IN ('PENDING', 'ACCEPTED')
            AND i.eventDate <= :end AND COALESCE(i.endDate, i.eventDate) >= :start
            AND (:eventId IS NULL OR e.id <> :eventId)
            """)
    boolean hasConflictingAssignmentInWindow(@Param("vendorId") Long vendorId,
            @Param("start") LocalDate start, @Param("end") LocalDate end, @Param("eventId") Long eventId);

    @Query("SELECT va.vendor.id, COUNT(va) FROM VendorAssignment va " +
            "WHERE va.vendor.id IN :vendorIds " +
            "GROUP BY va.vendor.id")
    List<Object[]> countAllAssignmentsByVendors(@Param("vendorIds") List<Long> vendorIds);

    /** Most recent offer time per vendor, used to rotate equal-scoring vendors fairly. */
    @Query("SELECT va.vendor.id, MAX(va.assignedAt) FROM VendorAssignment va " +
            "WHERE va.vendor.id IN :vendorIds " +
            "GROUP BY va.vendor.id")
    List<Object[]> findLastOfferTimesByVendors(@Param("vendorIds") List<Long> vendorIds);

    @Query("SELECT COUNT(va) FROM VendorAssignment va " +
            "WHERE va.vendor.id = :vendorId " +
            "AND va.status IN ('ACCEPTED', 'PENDING')")
    long countActiveAndPendingByVendor(@Param("vendorId") Long vendorId);

    @Query("SELECT COUNT(va) > 0 FROM VendorAssignment va " +
            "WHERE va.event.id = :eventId " +
            "AND va.serviceCategory = :category")
    boolean existsByEventIdAndServiceCategory(
            @Param("eventId") Long eventId,
            @Param("category") String category
    );

    @Query("SELECT DISTINCT va.vendor.id FROM VendorAssignment va " +
            "WHERE va.event.id = :eventId " +
            "AND va.serviceCategory = :category " +
            "AND va.vendor.id IS NOT NULL")
    List<Long> findTriedVendorIds(
            @Param("eventId") Long eventId,
            @Param("category") String category
    );

    @Query("SELECT va.vendor.id, AVG(va.vendorRating) FROM VendorAssignment va " +
            "WHERE va.vendor.id IN :vendorIds " +
            "AND va.status = 'COMPLETED' " +
            "AND va.vendorRating IS NOT NULL " +
            "GROUP BY va.vendor.id")
    List<Object[]> averageCompletedRatingsByVendors(
            @Param("vendorIds") List<Long> vendorIds
    );

    @Query("SELECT COUNT(va) > 0 FROM VendorAssignment va " +
            "WHERE va.vendor.id = :vendorId " +
            "AND va.serviceCategory = :category " +
            "AND va.status = 'DECLINED' " +
            "AND va.respondedAt >= :cutoff")
    boolean existsRecentDeclineByVendorAndCategory(
            @Param("vendorId") Long vendorId,
            @Param("category") String category,
            @Param("cutoff") LocalDateTime cutoff
    );

    @Query("SELECT DISTINCT va.vendor.id FROM VendorAssignment va " +
            "WHERE va.event.id = :eventId AND va.serviceCategory = :category " +
            "AND va.status = 'DECLINED' AND va.vendor.id IS NOT NULL")
    List<Long> findDeclinedVendorIds(
            @Param("eventId") Long eventId,
            @Param("category") String category
    );

    @EntityGraph(attributePaths = {"event", "event.inquiry", "event.inquiry.coordinator", "vendor"})
    @Query("SELECT va FROM VendorAssignment va " +
            "JOIN va.event e " +
            "JOIN e.inquiry i " +
            "WHERE i.eventDate BETWEEN :startDate AND :endDate " +
            "AND va.status IN ('PENDING', 'ACCEPTED', 'COMPLETED')")
    List<VendorAssignment> findActiveAssignmentsInDateRange(
            @Param("startDate") LocalDate startDate,
            @Param("endDate") LocalDate endDate
    );
}