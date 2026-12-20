-- Run manually against the dedicated defense database, using the defense database user.
USE aicc_defense;

-- Use the existing role accounts and names that identify sample records.
SET @demo_client = (SELECT id FROM users WHERE username = 'test_client1');
SET @demo_coordinator = (SELECT id FROM users WHERE username = 'test_coordinator');
SET @demo_vendor = (SELECT v.id FROM vendors v JOIN users u ON u.id = v.user_id
                    WHERE u.username = 'test_vendor1' ORDER BY v.id LIMIT 1);
SET @demo_venue = (SELECT id FROM venues WHERE name = 'Meeting Room 03' ORDER BY id LIMIT 1);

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
    SELECT 'Defense 01 - New inquiry' AS event_name, 21 AS days_ahead,
           'Open as coordinator and prepare a proposal.' AS instructions,
           'INQUIRY_SUBMITTED' AS inquiry_status, 0 AS proposal_version
    UNION ALL SELECT 'Defense 02 - Proposal ready', 28,
                     'Open as client and review the quoted venue and terms.', 'PROPOSAL_SENT', 1
    UNION ALL SELECT 'Defense 03 - Agreement to sign', 35,
                     'Sign as both parties, then upload a fictional receipt.', 'PROPOSAL_ACCEPTED', 1
    UNION ALL SELECT 'Defense 04 - Preparation and vendor offer', 42,
                     'Synthetic booked event with a vendor offer, checklist and issue.', 'EVENT_CREATED', 1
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
    'tableSetup', table_setup,
    'endDate', DATE_FORMAT(end_date, '%Y-%m-%d'),
    'sentDate', DATE_FORMAT(NOW(), '%Y-%m-%dT%H:%i:%s'),
    'expiryDate', DATE_FORMAT(DATE_ADD(NOW(), INTERVAL 7 DAY), '%Y-%m-%dT%H:%i:%s'),
    'venue', 'Meeting Room 03',
    'venueId', CAST(@demo_venue AS UNSIGNED),
    'venueDetails', 'Defense demo venue',
    'price', 24000,
    'terms', 'Fictional quotation for the defense demonstration.',
    'categories', JSON_ARRAY('catering'),
    'pricingTier', 'standard',
    'vendorShortlist', JSON_ARRAY()
)
WHERE client_id = @demo_client AND proposal IS NULL AND proposal_version = 1
  AND event_name IN ('Defense 02 - Proposal ready', 'Defense 03 - Agreement to sign',
                     'Defense 04 - Preparation and vendor offer');

SET @demo_booked_inquiry = (SELECT id FROM inquiries WHERE client_id = @demo_client
                           AND event_name = 'Defense 04 - Preparation and vendor offer' LIMIT 1);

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
       'totalEtb', 24000, 'services', JSON_ARRAY('catering'), 'proposalTerms', 'Fictional quotation for the defense demonstration.',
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
SELECT @demo_event, 'Defense example: Confirm delivery route',
       'Sample issue: confirm which door the catering team can use for setup.',
       'MEDIUM', 'OPEN', @demo_coordinator, @demo_coordinator, DATE_SUB(i.event_date, INTERVAL 5 DAY), NOW()
FROM inquiries i WHERE i.id = @demo_booked_inquiry AND @demo_event IS NOT NULL
  AND NOT EXISTS (SELECT 1 FROM event_issues ei WHERE ei.event_id = @demo_event
                  AND ei.title = 'Defense example: Confirm delivery route');

COMMIT;

SELECT event_name, event_date, status
FROM inquiries
WHERE client_id = @demo_client AND event_name LIKE 'Defense 0%'
ORDER BY event_name;
