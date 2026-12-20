-- AICC defense rehearsal data for MySQL 8 and AICC migrations through V50.
-- Run with the dedicated defense database account and with outbound email disabled.
-- This script uses aicc_defense explicitly and contains fictional records only.
-- Run once before rehearsal. A repeat does not rewind already played scenarios.
-- Use mysql without --force so an error aborts the seed and rolls back the transaction.

USE aicc_defense;

-- Use the existing role accounts and names that identify sample records.
SET @demo_client = (SELECT id FROM users WHERE username = 'test_client1');
SET @demo_coordinator = (SELECT id FROM users WHERE username = 'test_coordinator');
SET @demo_vendor = (SELECT v.id FROM vendors v JOIN users u ON u.id = v.user_id
                    WHERE u.username = 'test_vendor1' ORDER BY v.id LIMIT 1);
SET @demo_venue = (SELECT id FROM venues WHERE name = 'Meeting Room 03' ORDER BY id LIMIT 1);


-- Fail before fixture writes if the migrated defense accounts and room are missing.
DROP TEMPORARY TABLE IF EXISTS demo_seed_preflight;
CREATE TEMPORARY TABLE demo_seed_preflight (fixtures_available INT NOT NULL);
INSERT INTO demo_seed_preflight SELECT IF(DATABASE() = 'aicc_defense' AND @demo_client IS NOT NULL
    AND @demo_coordinator IS NOT NULL AND @demo_vendor IS NOT NULL AND @demo_venue IS NOT NULL, 1, NULL);
DROP TEMPORARY TABLE demo_seed_preflight;

START TRANSACTION;

INSERT INTO inquiries (client_id, client_name, coordinator_id, event_name, event_type,
                       event_date, end_date, expected_attendees, table_setup, requirements,
                       requested_categories, categories, status, proposal_version)
SELECT @demo_client, 'Test Client One', @demo_coordinator, scenario.event_name, 'wedding',
       DATE_ADD(CURRENT_DATE, INTERVAL scenario.days_ahead DAY),
       DATE_ADD(CURRENT_DATE, INTERVAL scenario.days_ahead DAY),
       60, 'BANQUET', scenario.instructions, '["catering"]', '["catering"]',
       scenario.inquiry_status, scenario.proposal_version
FROM (
    SELECT '[Defense] Meron and Dawit wedding reception' AS event_name, 21 AS days_ahead,
           'Round dinner tables for sixty guests, a two-microphone speech setup, and vegetarian meals for eight guests.' AS instructions,
           'INQUIRY_SUBMITTED' AS inquiry_status, 0 AS proposal_version
    UNION ALL SELECT '[Defense] Selam and Samuel wedding dinner', 28,
                     'Banquet dinner for family and guests with a dessert table and separate vegetarian meal service.', 'PROPOSAL_SENT', 1
    UNION ALL SELECT '[Defense] Liya and Henok wedding reception', 35,
                     'Family reception with an accessible route to the room and a separate space for evening photographs.', 'PROPOSAL_ACCEPTED', 1
    UNION ALL SELECT '[Defense] Saron and Nathan wedding reception', 42,
                     'Sixty-person wedding banquet. Provide speech microphones, an audio technician, and buffet service with vegetarian options.', 'EVENT_CREATED', 1
    UNION ALL SELECT '[Defense] Hiwot and Elias wedding banquet', 49,
                     'Evening buffet with room access for the setup crew before the reception.', 'PROPOSAL_ACCEPTED', 1
) scenario
WHERE NOT EXISTS (SELECT 1 FROM inquiries i WHERE i.client_id = @demo_client
                  AND i.event_name = scenario.event_name)
  AND @demo_venue IS NOT NULL AND @demo_vendor IS NOT NULL
  AND (scenario.inquiry_status <> 'EVENT_CREATED' OR NOT EXISTS (
      SELECT 1 FROM venue_bookings vb WHERE vb.venue_id = @demo_venue
      AND vb.booking_date BETWEEN DATE_ADD(CURRENT_DATE, INTERVAL 41 DAY)
                              AND DATE_ADD(CURRENT_DATE, INTERVAL 43 DAY)
  ));

UPDATE inquiries
SET proposal = JSON_OBJECT(
    'proposalNumber', CONCAT('DEFENSE-', id),
    'eventName', event_name,
    'clientName', client_name,
    'eventType', event_type,
    'eventDate', DATE_FORMAT(event_date, '%Y-%m-%d'),
    'expectedAttendees', expected_attendees,
    'tableSetup', table_setup,
    'endDate', DATE_FORMAT(end_date, '%Y-%m-%d'),
    'sentDate', DATE_FORMAT(NOW(), '%Y-%m-%dT%H:%i:%s'),
    'expiryDate', DATE_FORMAT(DATE_ADD(NOW(), INTERVAL 7 DAY), '%Y-%m-%dT%H:%i:%s'),
    'venue', 'Meeting Room 03',
    'venueId', CAST(@demo_venue AS UNSIGNED),
    'venueDetails', 'Defense demo venue',
    'price', 24000,
    'terms', 'Demo quote in ETB. Includes room hire and the listed services. Submit the agreed payment receipt after both signatures.',
    'categories', JSON_ARRAY('catering'),
    'pricingTier', 'standard',
    'vendorShortlist', JSON_ARRAY()
)
WHERE client_id = @demo_client AND proposal IS NULL AND proposal_version = 1
  AND event_name IN ('[Defense] Selam and Samuel wedding dinner', '[Defense] Liya and Henok wedding reception',
                     '[Defense] Saron and Nathan wedding reception', '[Defense] Hiwot and Elias wedding banquet');

SET @demo_booked_inquiry = (SELECT id FROM inquiries WHERE client_id = @demo_client
                           AND event_name = '[Defense] Saron and Nathan wedding reception' LIMIT 1);

INSERT INTO events (inquiry_id, name, status, venue, venue_id, unfilled_categories, required_categories)
SELECT id, event_name, 'AWAITING_VENDORS', 'Meeting Room 03', @demo_venue,
       'catering', '["catering"]'
FROM inquiries i WHERE id = @demo_booked_inquiry
  AND NOT EXISTS (SELECT 1 FROM events e WHERE e.inquiry_id = i.id);

SET @demo_event = (SELECT id FROM events WHERE inquiry_id = @demo_booked_inquiry LIMIT 1);

INSERT INTO venue_bookings (venue_id, event_id, booking_date, status)
SELECT @demo_venue, @demo_event, DATE_ADD(i.event_date, INTERVAL days.day_offset DAY), 'CONFIRMED'
FROM inquiries i CROSS JOIN (SELECT -1 AS day_offset UNION ALL SELECT 0 UNION ALL SELECT 1) days
WHERE i.id = @demo_booked_inquiry
  AND NOT EXISTS (SELECT 1 FROM venue_bookings vb WHERE vb.venue_id = @demo_venue
                  AND vb.booking_date = DATE_ADD(i.event_date, INTERVAL days.day_offset DAY));

-- A tiny valid PDF marked synthetic, without customer or payment account details.
SET @demo_receipt = UNHEX('255044462d312e340a312030206f626a0a3c3c202f54797065202f436174616c6f67202f5061676573203220302052203e3e0a656e646f626a0a322030206f626a0a3c3c202f54797065202f5061676573202f4b696473205b33203020525d202f436f756e742031203e3e0a656e646f626a0a332030206f626a0a3c3c202f54797065202f50616765202f506172656e74203220302052202f4d65646961426f78205b30203020363132203739325d202f5265736f7572636573203c3c202f466f6e74203c3c202f4631203420302052203e3e203e3e202f436f6e74656e7473203520302052203e3e0a656e646f626a0a342030206f626a0a3c3c202f54797065202f466f6e74202f53756274797065202f5479706531202f42617365466f6e74202f48656c766574696361203e3e0a656e646f626a0a352030206f626a0a3c3c202f4c656e67746820323330203e3e0a73747265616d0a4254202f46312031382054662034352037333020546420284149434320444546454e5345202d2053414d504c4520524543454950542920546a2030202d3237205464202f4631203132205466202853796e7468657469632070726f6f66206f66207061796d656e742e204e6f206d6f6e6579207472616e736665727265642e2920546a2030202d32302054642028446566656e7365203034202d205072657061726174696f6e20616e642076656e646f72206f666665722920546a2030202d3230205464202853616d706c6520616d6f756e743a204554422032343030302920546a2045540a656e6473747265616d0a656e646f626a0a787265660a3020360a303030303030303030302036353533352066200a30303030303030303039203030303030206e200a30303030303030303538203030303030206e200a30303030303030313135203030303030206e200a30303030303030323431203030303030206e200a30303030303030333131203030303030206e200a747261696c65720a3c3c202f53697a652036202f526f6f74203120302052203e3e0a7374617274787265660a3539310a2525454f460a');
INSERT INTO booking_agreements (inquiry_id, terms_snapshot, client_signature, client_signed_at,
                                coordinator_signature, coordinator_signed_at, coordinator_signed_by,
                                receipt, receipt_type, receipt_uploaded_at, verified_by, verified_at)
SELECT id, JSON_OBJECT(
       'proposalNumber', CONCAT('DEFENSE-', id), 'client', client_name, 'eventType', event_type,
       'eventDate', DATE_FORMAT(event_date, '%Y-%m-%d'), 'endDate', DATE_FORMAT(end_date, '%Y-%m-%d'),
       'attendees', expected_attendees, 'venueId', CAST(@demo_venue AS UNSIGNED), 'venue', 'Meeting Room 03',
       'venueDetails', 'Defense demo venue', 'bookedFrom', DATE_FORMAT(DATE_SUB(event_date, INTERVAL 1 DAY), '%Y-%m-%d'),
       'bookedThrough', DATE_FORMAT(DATE_ADD(end_date, INTERVAL 1 DAY), '%Y-%m-%d'),
       'totalEtb', 24000, 'services', JSON_ARRAY('catering'), 'proposalTerms', 'Demo quote in ETB. Includes room hire and the listed services. Submit the agreed payment receipt after both signatures.',
       'eventName', event_name, 'tableSetup', table_setup),
       'Test Client One', NOW(), 'Test Coordinator', NOW(), @demo_coordinator,
       @demo_receipt, 'application/pdf', NOW(), @demo_coordinator, NOW()
FROM inquiries i WHERE id = @demo_booked_inquiry
  AND NOT EXISTS (SELECT 1 FROM booking_agreements ba WHERE ba.inquiry_id = i.id);

INSERT INTO vendor_assignments (event_id, vendor_id, vendor_name, service_category, status, assigned_at, expires_at)
SELECT @demo_event, id, company_name, 'catering', 'PENDING', NOW(), DATE_ADD(NOW(), INTERVAL 7 DAY)
FROM vendors v WHERE id = @demo_vendor AND @demo_event IS NOT NULL
  AND NOT EXISTS (SELECT 1 FROM vendor_assignments va WHERE va.event_id = @demo_event
                  AND va.vendor_id = v.id AND va.service_category = 'catering');

INSERT INTO checklists (event_id, item_name, is_complete, due_date, owner_role)
SELECT @demo_event, tasks.title, tasks.done, DATE_SUB(i.event_date, INTERVAL tasks.days_before DAY), 'COORDINATOR'
FROM inquiries i CROSS JOIN (
    SELECT 'Verify arrival and setup times' AS title, TRUE AS done, 14 AS days_before
    UNION ALL SELECT 'Confirm final table layout', FALSE, 7
) tasks
WHERE i.id = @demo_booked_inquiry AND @demo_event IS NOT NULL
  AND NOT EXISTS (SELECT 1 FROM checklists c WHERE c.event_id = @demo_event AND c.item_name = tasks.title);

INSERT INTO event_issues (event_id, title, description, priority, status, reported_by,
                          responsible_user_id, due_date, created_at)
SELECT @demo_event, 'Confirm catering delivery entrance',
       'Confirm which loading entrance the catering crew can use before room setup begins.',
       'MEDIUM', 'OPEN', @demo_coordinator, @demo_coordinator, DATE_SUB(i.event_date, INTERVAL 5 DAY), NOW()
FROM inquiries i WHERE i.id = @demo_booked_inquiry AND @demo_event IS NOT NULL
  AND NOT EXISTS (SELECT 1 FROM event_issues ei WHERE ei.event_id = @demo_event
                  AND ei.title = 'Confirm catering delivery entrance');


-- Vendor catalog. Reviews and workload below feed the existing ranking service.
DROP TEMPORARY TABLE IF EXISTS demo_vendor_catalog;
CREATE TEMPORARY TABLE demo_vendor_catalog (
    vendor_key VARCHAR(25) PRIMARY KEY,
    name VARCHAR(100) NOT NULL,
    category VARCHAR(30) NOT NULL,
    bio VARCHAR(250) NOT NULL,
    insurance_days INT NOT NULL
);
INSERT INTO demo_vendor_catalog VALUES
    ('cedar_av', 'Cedarline Event Audio', 'av', 'Conference microphones, PA, interpretation feeds and on-site audio technicians.', 365),
    ('ripple_av', 'Rippleframe Technical', 'av', 'Projection, presentation playback and hybrid-event streaming.', 365),
    ('atlas_av', 'Atlas Loom AV', 'av', 'Multi-room AV production, LED walls and stage monitoring.', 365),
    ('luma_av', 'Luma Bridge Media', 'av', 'Small-room AV and basic recording for exhibitions and workshops.', 365),
    ('signal_av', 'Signal Grove Systems', 'av', 'Conference AV with an expired insurance record for the demo.', -15),
    ('horizon_av', 'Horizon Relay AV', 'av', 'Stage audio and projection. One date is blocked for the demo.', 365),
    ('woven_photo', 'Woven Light Studio', 'photography', 'Conference portraits, event photography and a same-day highlight gallery.', 365),
    ('terrace_food', 'Terrace & Thyme Catering', 'catering', 'Wedding banquets, buffet service and dietary menu options.', 365);

SET @demo_vendor_password_hash = (SELECT password_hash FROM users WHERE username = 'test_vendor1' AND role = 'VENDOR');

INSERT INTO users (username, password_hash, email, full_name, role, is_active, fayda_sandbox_verified_at)
SELECT CONCAT('defense_', c.vendor_key), @demo_vendor_password_hash,
       CONCAT(c.vendor_key, '@aicc-defense.example.invalid'), c.name, 'VENDOR', TRUE, NOW()
FROM demo_vendor_catalog c
WHERE DATABASE() = 'aicc_defense' AND @demo_vendor_password_hash IS NOT NULL
  AND NOT EXISTS (SELECT 1 FROM users u WHERE u.username = CONCAT('defense_', c.vendor_key)
                 OR u.email = CONCAT(c.vendor_key, '@aicc-defense.example.invalid'));

INSERT INTO vendors (user_id, company_name, service_category, description, email, rating, is_active)
SELECT u.id, c.name, c.category,
       CONCAT(c.bio, CHAR(10), '[insurance-expiry:', DATE_ADD(CURRENT_DATE, INTERVAL c.insurance_days DAY), ']'),
       u.email, 0, TRUE
FROM demo_vendor_catalog c
JOIN users u ON u.username = CONCAT('defense_', c.vendor_key)
            AND u.email = CONCAT(c.vendor_key, '@aicc-defense.example.invalid') AND u.role = 'VENDOR'
WHERE DATABASE() = 'aicc_defense'
  AND NOT EXISTS (SELECT 1 FROM vendors v WHERE v.user_id = u.id);

DROP TEMPORARY TABLE IF EXISTS demo_vendor_ids;
CREATE TEMPORARY TABLE demo_vendor_ids AS
SELECT c.vendor_key, v.id, v.company_name, v.service_category, v.user_id
FROM demo_vendor_catalog c
JOIN users u ON u.username = CONCAT('defense_', c.vendor_key)
            AND u.email = CONCAT(c.vendor_key, '@aicc-defense.example.invalid')
JOIN vendors v ON v.user_id = u.id AND v.company_name = c.name;

-- Historical reviews and active commitments are linked to real fixture events.
DROP TEMPORARY TABLE IF EXISTS demo_reference_events;
CREATE TEMPORARY TABLE demo_reference_events (
    event_name VARCHAR(120) PRIMARY KEY,
    event_type VARCHAR(25) NOT NULL,
    offset_days INT NOT NULL,
    attendees INT NOT NULL,
    completed BOOLEAN NOT NULL
);
INSERT INTO demo_reference_events VALUES
    ('[Defense] Rift Valley Learning Forum', 'conference', -94, 110, TRUE),
    ('[Defense] Highlands Design Conference', 'conference', -61, 126, TRUE),
    ('[Defense] Addis Youth Innovation Showcase', 'conference', -32, 93, TRUE),
    ('[Defense] Coffee Exporters Roundtable', 'conference', -76, 85, TRUE),
    ('[Defense] Sustainable Cities Briefing', 'conference', -52, 73, TRUE),
    ('[Defense] Green Logistics Expo', 'conference', -39, 164, TRUE),
    ('[Defense] Digital Health Partners Day', 'conference', -25, 118, TRUE),
    ('[Defense] Kora and Mikael wedding reception', 'wedding', -21, 84, TRUE),
    ('[Defense] East Africa Transit Workshop', 'conference', 12, 78, FALSE),
    ('[Defense] Blue Nile Research Forum', 'conference', 16, 104, FALSE);

INSERT INTO inquiries (client_id, client_name, coordinator_id, event_name, event_type,
                       event_date, end_date, expected_attendees, table_setup, requirements,
                       requested_categories, categories, status)
SELECT @demo_client, 'Test Client One', @demo_coordinator, d.event_name, d.event_type,
       DATE_ADD(CURRENT_DATE, INTERVAL d.offset_days DAY), DATE_ADD(CURRENT_DATE, INTERVAL d.offset_days DAY),
       d.attendees, 'BANQUET', 'Fictional AICC defense fixture for vendor service history.',
       IF(d.event_type = 'wedding', '["catering"]', '["av","photography"]'),
       IF(d.event_type = 'wedding', '["catering"]', '["av","photography"]'), 'EVENT_CREATED'
FROM demo_reference_events d
WHERE DATABASE() = 'aicc_defense' AND @demo_client IS NOT NULL AND @demo_coordinator IS NOT NULL
  AND NOT EXISTS (SELECT 1 FROM inquiries i WHERE i.client_id = @demo_client AND i.event_name = d.event_name);

INSERT INTO events (inquiry_id, name, status, required_categories)
SELECT i.id, i.event_name, IF(d.completed, 'COMPLETED', 'NEEDS_COORDINATOR'), i.categories
FROM demo_reference_events d
JOIN inquiries i ON i.client_id = @demo_client AND i.event_name = d.event_name
WHERE NOT EXISTS (SELECT 1 FROM events e WHERE e.inquiry_id = i.id);

DROP TEMPORARY TABLE IF EXISTS demo_assignment_details;
CREATE TEMPORARY TABLE demo_assignment_details (
    event_name VARCHAR(120) NOT NULL,
    vendor_key VARCHAR(25) NOT NULL,
    rating DOUBLE NULL,
    review VARCHAR(250),
    PRIMARY KEY (event_name, vendor_key)
);
INSERT INTO demo_assignment_details VALUES
    ('[Defense] Rift Valley Learning Forum', 'cedar_av', 5, 'Clear audio in all sessions. The crew arrived before rehearsal and handled a late microphone change.'),
    ('[Defense] Highlands Design Conference', 'cedar_av', 4, 'Reliable sound. The team recovered quickly when the first presentation laptop lost its output.'),
    ('[Defense] Addis Youth Innovation Showcase', 'cedar_av', 5, 'Panel microphones and the stream feed stayed clear throughout the showcase.'),
    ('[Defense] Coffee Exporters Roundtable', 'ripple_av', 4, 'Smooth hybrid stream. Remote audience questions were easy to follow.'),
    ('[Defense] Sustainable Cities Briefing', 'ripple_av', 5, 'Excellent overflow-room video and speaker support.'),
    ('[Defense] Green Logistics Expo', 'atlas_av', 5, 'Sharp projection in both breakout rooms and thorough rehearsal support.'),
    ('[Defense] Digital Health Partners Day', 'atlas_av', 5, 'The LED wall, playback and stage cues ran smoothly.'),
    ('[Defense] Rift Valley Learning Forum', 'woven_photo', 5, 'Delivered captioned highlights on the event day and a well-organized full gallery.'),
    ('[Defense] Addis Youth Innovation Showcase', 'woven_photo', 4, 'Good stage coverage and excellent sponsor portraits.'),
    ('[Defense] Kora and Mikael wedding reception', 'terrace_food', 5, 'Buffet replenishment was prompt and the dietary options were clearly marked.'),
    ('[Defense] East Africa Transit Workshop', 'atlas_av', NULL, NULL),
    ('[Defense] Blue Nile Research Forum', 'atlas_av', NULL, NULL);

INSERT INTO vendor_assignments (event_id, vendor_id, vendor_name, service_category, status,
                                assigned_at, responded_at, vendor_rating, vendor_rating_comment, selection_reason)
SELECT e.id, v.id, v.company_name, v.service_category, IF(d.completed, 'COMPLETED', 'ACCEPTED'),
       LEAST(DATE_SUB(i.event_date, INTERVAL 7 DAY), NOW()),
       LEAST(DATE_SUB(i.event_date, INTERVAL 6 DAY), NOW()), a.rating, a.review, 'COORDINATOR_MANUAL'
FROM demo_assignment_details a
JOIN demo_reference_events d ON d.event_name = a.event_name
JOIN demo_vendor_ids v ON v.vendor_key = a.vendor_key
JOIN inquiries i ON i.client_id = @demo_client AND i.event_name = a.event_name
JOIN events e ON e.inquiry_id = i.id
WHERE NOT EXISTS (SELECT 1 FROM vendor_assignments va WHERE va.event_id = e.id AND va.vendor_id = v.id);

-- Keep the cached rating in sync for screens that show the saved vendor profile.
UPDATE vendors v
JOIN demo_vendor_ids s ON s.id = v.id
LEFT JOIN (
    SELECT vendor_id, ROUND(AVG(vendor_rating), 1) AS average_rating
    FROM vendor_assignments WHERE status = 'COMPLETED' AND vendor_rating IS NOT NULL GROUP BY vendor_id
) ratings ON ratings.vendor_id = v.id
SET v.rating = COALESCE(ratings.average_rating, 0);

-- Add a vendor decision to the booked fixture. The existing catering offer shows an accepted
-- commitment and the AV offer can be declined live to demonstrate automatic backup selection.
SET @demo_event_date = (SELECT event_date FROM inquiries WHERE id = @demo_booked_inquiry);
SET @demo_av_vendor = (SELECT id FROM demo_vendor_ids WHERE vendor_key = 'cedar_av');

UPDATE inquiries i JOIN events e ON e.inquiry_id = i.id
SET i.categories = '["catering","av"]', i.requested_categories = '["catering","av"]',
    i.proposal = JSON_SET(i.proposal, '$.categories', JSON_ARRAY('catering', 'av')),
    e.required_categories = '["catering","av"]', e.unfilled_categories = 'av'
WHERE i.id = @demo_booked_inquiry AND e.status = 'AWAITING_VENDORS'
  AND e.required_categories = '["catering"]';

UPDATE booking_agreements b JOIN inquiries i ON i.id = b.inquiry_id
SET b.terms_snapshot = JSON_SET(b.terms_snapshot, '$.services', JSON_ARRAY('catering','av'))
WHERE b.inquiry_id = @demo_booked_inquiry
  AND JSON_LENGTH(JSON_EXTRACT(b.terms_snapshot, '$.services')) = 1;

UPDATE vendor_assignments
SET status = 'ACCEPTED', responded_at = NOW(), expires_at = NULL
WHERE event_id = @demo_event AND vendor_id = @demo_vendor AND service_category = 'catering' AND status = 'PENDING';

INSERT INTO vendor_assignments (event_id, vendor_id, vendor_name, service_category, status,
                                assigned_at, expires_at, selection_reason)
SELECT e.id, v.id, v.company_name, 'av', 'PENDING', NOW(), DATE_ADD(NOW(), INTERVAL 7 DAY), 'COORDINATOR_MANUAL'
FROM demo_vendor_ids v JOIN events e ON e.id = @demo_event AND e.status = 'AWAITING_VENDORS'
WHERE v.id = @demo_av_vendor
  AND NOT EXISTS (SELECT 1 FROM vendor_assignments a WHERE a.event_id = e.id AND a.service_category = 'av');

INSERT INTO vendor_booked_dates (vendor_id, booked_date)
SELECT v.id, @demo_event_date FROM demo_vendor_ids v
WHERE v.vendor_key = 'horizon_av' AND @demo_event_date IS NOT NULL
  AND NOT EXISTS (SELECT 1 FROM vendor_booked_dates b WHERE b.vendor_id = v.id AND b.booked_date = @demo_event_date);

-- The new inquiry is ready to demonstrate preference autofill with a usable room and AV choice.
UPDATE inquiries i
SET i.preferred_venue_id = @demo_venue, i.preferred_vendor_ids = JSON_ARRAY(@demo_av_vendor),
    i.categories = '["catering","av"]', i.requested_categories = '["catering","av"]',
    i.requested_table_layout = 'BANQUET', i.requested_guests_per_table = 8
WHERE i.client_id = @demo_client AND i.event_name = '[Defense] Meron and Dawit wedding reception'
  AND i.status = 'INQUIRY_SUBMITTED' AND i.preferred_venue_id IS NULL AND @demo_av_vendor IS NOT NULL;

INSERT INTO notifications (user_id, title, message, type, reference_id, created_at)
SELECT i.client_id, 'Your event proposal is ready', 'Review the room, terms, and quote in your inquiry.',
       'CLIENT_INQUIRY', i.id, NOW()
FROM inquiries i
WHERE i.client_id = @demo_client AND i.event_name = '[Defense] Selam and Samuel wedding dinner'
  AND i.status = 'PROPOSAL_SENT'
  AND NOT EXISTS (SELECT 1 FROM notifications n WHERE n.user_id = i.client_id
      AND n.type = 'CLIENT_INQUIRY' AND n.reference_id = i.id AND n.title = 'Your event proposal is ready');

INSERT INTO notifications (user_id, title, message, type, reference_id, created_at)
SELECT v.user_id, 'New vendor offer', 'Review the wedding AV requirements and respond to the offer.',
       'VENDOR_ASSIGNMENT', a.id, NOW()
FROM demo_vendor_ids v JOIN vendor_assignments a ON a.vendor_id = v.id AND a.event_id = @demo_event
WHERE a.status = 'PENDING'
  AND NOT EXISTS (SELECT 1 FROM notifications n WHERE n.user_id = v.user_id
      AND n.type = 'VENDOR_ASSIGNMENT' AND n.reference_id = a.id);

-- Leave a second signed proposal with a sample receipt ready for coordinator review.
SET @receipt_inquiry = (SELECT id FROM inquiries
    WHERE client_id = @demo_client AND event_name = '[Defense] Hiwot and Elias wedding banquet'
      AND status = 'PROPOSAL_ACCEPTED' LIMIT 1);
SET @receipt_date = (SELECT event_date FROM inquiries WHERE id = @receipt_inquiry);
SET @receipt_has_conflict = EXISTS (
    SELECT 1 FROM venue_bookings v
    WHERE v.venue_id = @demo_venue AND v.booking_date BETWEEN DATE_SUB(@receipt_date, INTERVAL 1 DAY)
      AND DATE_ADD(@receipt_date, INTERVAL 1 DAY)
);

INSERT INTO booking_agreements (inquiry_id, terms_snapshot, client_signature, client_signed_at,
                                coordinator_signature, coordinator_signed_at, coordinator_signed_by,
                                receipt, receipt_type, receipt_uploaded_at)
SELECT i.id, JSON_OBJECT('proposalNumber', CONCAT('DEFENSE-', i.id), 'client', i.client_name,
       'eventType', i.event_type, 'eventDate', DATE_FORMAT(i.event_date, '%Y-%m-%d'),
       'endDate', DATE_FORMAT(i.end_date, '%Y-%m-%d'), 'attendees', i.expected_attendees,
       'venueId', CAST(@demo_venue AS UNSIGNED), 'venue', 'Meeting Room 03', 'venueDetails', 'Defense demo venue',
       'bookedFrom', DATE_FORMAT(DATE_SUB(i.event_date, INTERVAL 1 DAY), '%Y-%m-%d'),
       'bookedThrough', DATE_FORMAT(DATE_ADD(i.end_date, INTERVAL 1 DAY), '%Y-%m-%d'),
       'totalEtb', 24000, 'services', JSON_ARRAY('catering'),
       'proposalTerms', JSON_UNQUOTE(JSON_EXTRACT(i.proposal, '$.terms')), 'eventName', i.event_name,
       'tableSetup', i.table_setup),
       'Test Client One', NOW(), 'Test Coordinator', NOW(), @demo_coordinator,
       @demo_receipt, 'application/pdf', NOW()
FROM inquiries i
WHERE i.id = @receipt_inquiry AND NOT @receipt_has_conflict
  AND NOT EXISTS (SELECT 1 FROM booking_agreements b WHERE b.inquiry_id = i.id);

SET @receipt_fixture_created = ROW_COUNT();
INSERT INTO venue_bookings (venue_id, booking_date, status, held_by, expires_at)
SELECT @demo_venue, DATE_ADD(@receipt_date, INTERVAL offsets.day_offset DAY), 'HELD',
       CONCAT('contract:', @receipt_inquiry), DATE_ADD(NOW(), INTERVAL 7 DAY)
FROM (SELECT -1 AS day_offset UNION ALL SELECT 0 UNION ALL SELECT 1) offsets
WHERE @receipt_fixture_created = 1;

COMMIT;

-- Show the ready scenarios and current inputs that will feed AV ranking.
SELECT i.event_name, i.status, i.event_date, e.id AS event_id, i.id AS inquiry_id
FROM inquiries i LEFT JOIN events e ON e.inquiry_id = i.id
WHERE i.client_id = @demo_client AND i.event_name LIKE '[Defense] %'
  AND i.requirements <> 'Fictional AICC defense fixture for vendor service history.'
ORDER BY i.event_date;

SELECT s.company_name, s.service_category,
       ROUND(AVG(CASE WHEN a.status = 'COMPLETED' THEN a.vendor_rating END), 1) AS review_average,
       COUNT(CASE WHEN a.status = 'COMPLETED' AND a.vendor_rating IS NOT NULL THEN 1 END) AS reviews,
       COUNT(CASE WHEN a.status IN ('ACCEPTED', 'PENDING') THEN 1 END) AS current_workload
FROM demo_vendor_ids s LEFT JOIN vendor_assignments a ON a.vendor_id = s.id
GROUP BY s.id, s.company_name, s.service_category ORDER BY s.service_category, s.company_name;
