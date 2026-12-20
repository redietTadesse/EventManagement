package com.aicc.eventmanagement.repositories;

import com.aicc.eventmanagement.entities.VenueUnavailableDate;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.LocalDate;
import java.util.List;
import java.util.Optional;

/**
 * Checks dates when venues are unavailable and loads calendar entries with their venue details.
 */
public interface VenueUnavailableDateRepository extends JpaRepository<VenueUnavailableDate, Long> {

    boolean existsByVenueIdAndUnavailableDate(Long venueId, LocalDate unavailableDate);

    boolean existsByVenueId(Long venueId);

    boolean existsByVenueIdAndUnavailableDateBetween(Long venueId, LocalDate start, LocalDate end);

    @Query("""
            SELECT d FROM VenueUnavailableDate d JOIN FETCH d.venue
            WHERE d.unavailableDate BETWEEN :start AND :end
            """)
    List<VenueUnavailableDate> findCalendarBlackouts(@Param("start") LocalDate start, @Param("end") LocalDate end);

    List<VenueUnavailableDate> findByVenueIdOrderByUnavailableDateAsc(Long venueId);

    Optional<VenueUnavailableDate> findByIdAndVenueId(Long id, Long venueId);

}
