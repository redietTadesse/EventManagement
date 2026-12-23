-- Venue-only bookings made before this version stayed at EVENT_CREATED, with no normal way to finish.
-- Record the change in the history first, then confirm the ones whose venue is really reserved.
INSERT INTO transition_history
    (reference_id, reference_type, from_status, to_status, triggered_by, performed_by_username, reason, occurred_at)
SELECT CONCAT('EVENT-', e.id), 'EVENT', 'EVENT_CREATED', 'CONFIRMED', 'COORDINATOR', 'SYSTEM',
       'No external services were required and the venue was already reserved.', NOW(6)
FROM events e
WHERE e.status = 'EVENT_CREATED' AND e.required_categories = '[]' AND e.venue_id IS NOT NULL
  AND EXISTS (SELECT 1 FROM venue_bookings b WHERE b.event_id = e.id AND b.status = 'CONFIRMED');

UPDATE events e
SET e.status = 'CONFIRMED'
WHERE e.status = 'EVENT_CREATED' AND e.required_categories = '[]' AND e.venue_id IS NOT NULL
  AND EXISTS (SELECT 1 FROM venue_bookings b WHERE b.event_id = e.id AND b.status = 'CONFIRMED');
