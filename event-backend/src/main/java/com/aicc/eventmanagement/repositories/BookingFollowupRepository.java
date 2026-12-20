package com.aicc.eventmanagement.repositories;
import com.aicc.eventmanagement.entities.BookingFollowup;
import org.springframework.data.jpa.repository.JpaRepository;
/**
 * Persistence access for per-inquiry booking follow-up schedules.
 */
public interface BookingFollowupRepository extends JpaRepository<BookingFollowup, Long> {}
