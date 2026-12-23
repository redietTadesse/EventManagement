#!/usr/bin/env node
// End to end test of the full booking lifecycle against a running backend.
//
//   client submits inquiry -> coordinator sends proposal -> client accepts
//   -> both sign the contract -> client uploads receipt -> coordinator verifies and books
//   -> vendor accepts the AV offer -> event is CONFIRMED
//
// It also checks that the wrong roles are refused at the points where that matters.
//
// Setup (once, or whenever you want to reset the fixtures):
//   mysql -u root -p < ~/EventManagement/scripts/e2e-seed.sql
// Run (backend must be up):
//   node ~/EventManagement/scripts/e2e-lifecycle.mjs
// Other backend:
//   API_URL=http://localhost:18081 node ~/EventManagement/scripts/e2e-lifecycle.mjs
//
// Needs Node 18 or newer. No npm packages.

const BASE = (process.env.API_URL || 'http://localhost:8080').replace(/\/$/, '');
const API = `${BASE}/api/v1`;
const PASSWORD = 'Test@1234';
const VENUE_NAME = 'E2E Test Hall';
const VENDOR_NAME = 'E2E AV Services';
const ATTENDEES = 120;
const EVENT_TYPE = 'conference';
const TABLE_SETUP = 'THEATRE';

const color = process.stdout.isTTY
  ? { green: s => `\x1b[32m${s}\x1b[0m`, red: s => `\x1b[31m${s}\x1b[0m`, dim: s => `\x1b[2m${s}\x1b[0m`, bold: s => `\x1b[1m${s}\x1b[0m` }
  : { green: s => s, red: s => s, dim: s => s, bold: s => s };

let passed = 0;
const startedAt = Date.now();

class StepFailure extends Error {}

function fail(message, detail) {
  const error = new StepFailure(message);
  error.detail = detail;
  throw error;
}

function expect(condition, message, detail) {
  if (!condition) fail(message, detail);
}

async function step(name, fn) {
  const t0 = Date.now();
  try {
    const result = await fn();
    passed++;
    console.log(`${color.green('PASS')} ${name} ${color.dim(`(${Date.now() - t0} ms)`)}`);
    return result;
  } catch (error) {
    console.log(`${color.red('FAIL')} ${name}`);
    console.log(`     ${error.message}`);
    if (error.detail !== undefined) {
      const text = typeof error.detail === 'string' ? error.detail : JSON.stringify(error.detail, null, 2);
      console.log(color.dim(text.split('\n').slice(0, 30).map(line => '     ' + line).join('\n')));
    }
    console.log(`\n${color.red(color.bold(`Stopped after ${passed} passing steps.`))}`);
    process.exit(1);
  }
}

async function call(method, path, { token, body, form, raw } = {}) {
  const headers = {};
  if (token) headers.Authorization = `Bearer ${token}`;
  let payload;
  if (form) payload = form;
  else if (body !== undefined) {
    headers['Content-Type'] = 'application/json';
    payload = JSON.stringify(body);
  }
  let response;
  try {
    response = await fetch(path.startsWith('http') ? path : `${API}${path}`, { method, headers, body: payload });
  } catch (error) {
    fail(`Could not reach ${BASE}. Is the backend running?`, error.cause?.message || error.message);
  }
  if (raw) return { status: response.status, bytes: new Uint8Array(await response.arrayBuffer()), headers: response.headers };
  const text = await response.text();
  let data = text;
  try { data = text ? JSON.parse(text) : null; } catch { /* plain text body */ }
  return { status: response.status, data };
}

function expectStatus(res, expected, what) {
  const allowed = Array.isArray(expected) ? expected : [expected];
  expect(allowed.includes(res.status), `${what}: expected HTTP ${allowed.join(' or ')}, got ${res.status}`, res.data);
  return res.data;
}

async function login(username) {
  const res = await call('POST', `${BASE}/api/auth/login`, { body: { username, password: PASSWORD } });
  const data = expectStatus(res, 200, `Login as ${username}`);
  expect(data?.accessToken, `Login as ${username} returned no token`, data);
  expect(data?.user?.id, `Login as ${username} returned no user id`, data);
  return { token: data.accessToken, id: data.user.id, role: data.role, name: data.user.fullName || username };
}

const isoDate = date => date.toISOString().slice(0, 10);
const sleep = ms => new Promise(resolve => setTimeout(resolve, ms));

// A minimal valid PDF. The backend checks the %PDF- magic bytes.
const RECEIPT_PDF = new TextEncoder().encode(
  '%PDF-1.4\n1 0 obj<</Type/Catalog/Pages 2 0 R>>endobj\n2 0 obj<</Type/Pages/Kids[]/Count 0>>endobj\n' +
  'trailer<</Root 1 0 R>>\n%%EOF\n');

console.log(color.bold(`\nAICC end to end lifecycle test against ${BASE}\n`));

// 1. Backend and fixtures ------------------------------------------------------

await step('Backend is up (public service categories endpoint)', async () => {
  const data = expectStatus(await call('GET', '/vendors/service-categories'), 200, 'Service categories');
  expect(Array.isArray(data) && data.includes('av'), 'Service categories do not include av', data);
});

await step('Wrong password is refused', async () => {
  const res = await call('POST', `${BASE}/api/auth/login`, { body: { username: 'e2e_client', password: 'wrong-password' } });
  expectStatus(res, 400, 'Login with a wrong password');
});

const client = await step('Client signs in (e2e_client)', () => login('e2e_client'));
const coordinator = await step('Coordinator signs in (e2e_coordinator)', () => login('e2e_coordinator'));
const vendor = await step('Vendor signs in (e2e_vendor)', () => login('e2e_vendor'));

const venue = await step(`Seeded venue "${VENUE_NAME}" exists`, async () => {
  const venues = expectStatus(await call('GET', '/venues', { token: client.token }), 200, 'List venues');
  const found = venues.find(v => v.name === VENUE_NAME);
  expect(found, `"${VENUE_NAME}" not found. Run scripts/e2e-seed.sql first.`);
  expect(found.active, `"${VENUE_NAME}" is inactive. Run scripts/e2e-seed.sql again.`);
  return found;
});

const vendorProfile = await step(`Vendor account is linked to "${VENDOR_NAME}"`, async () => {
  const profile = expectStatus(await call('GET', '/vendors/me', { token: vendor.token }), 200, 'Vendor profile');
  expect(profile.companyName === VENDOR_NAME, `e2e_vendor is linked to "${profile.companyName}". Run scripts/e2e-seed.sql again.`);
  return profile;
});

// 2. Access rules --------------------------------------------------------------

await step('Request without a token is refused', async () => {
  expectStatus(await call('GET', '/inquiries'), [401, 403], 'Inquiry list without a token');
});

await step('Client cannot list every inquiry', async () => {
  expectStatus(await call('GET', '/inquiries', { token: client.token }), 403, 'Inquiry list as client');
});

await step('Vendor cannot submit an inquiry', async () => {
  const res = await call('POST', '/inquiries', {
    token: vendor.token,
    body: { clientId: client.id, clientName: 'x', eventType: EVENT_TYPE, eventDate: isoDate(new Date(Date.now() + 40 * 864e5)), expectedAttendees: 10 },
  });
  expectStatus(res, 403, 'Inquiry as vendor');
});

// 3. Pick a date the seeded venue is free ---------------------------------------

const eventDate = await step(`Find a free date for "${VENUE_NAME}"`, async () => {
  const day = new Date();
  day.setUTCDate(day.getUTCDate() + 30);
  for (let attempt = 0; attempt < 60; attempt++) {
    const date = isoDate(day);
    const query = `date=${date}&attendees=${ATTENDEES}&eventType=${EVENT_TYPE}&tableSetup=${TABLE_SETUP}`;
    const reasons = expectStatus(await call('GET', `/venues/availability/reasons?${query}`, { token: client.token }), 200, 'Venue availability');
    if (reasons.find(r => r.venueId === venue.id)?.available) return date;
    day.setUTCDate(day.getUTCDate() + 5);
  }
  fail(`"${VENUE_NAME}" has no free date in the next 330 days. Old test events are filling it up.`);
});
console.log(color.dim(`     event date: ${eventDate}`));

// 4. Inquiry and proposal --------------------------------------------------------

const eventName = `E2E Conference ${new Date().toISOString().slice(0, 16).replace('T', ' ')}`;

let inquiry = await step('Client submits a conference inquiry with AV', async () => {
  const res = await call('POST', '/inquiries', {
    token: client.token,
    body: {
      clientId: client.id,
      clientName: client.name,
      eventName,
      eventType: EVENT_TYPE,
      eventDate,
      endDate: eventDate,
      expectedAttendees: ATTENDEES,
      tableSetup: TABLE_SETUP,
      requirements: 'Created by scripts/e2e-lifecycle.mjs',
      preferredVenueId: venue.id,
      requestedCategories: ['av'],
    },
  });
  const data = expectStatus(res, 201, 'Create inquiry');
  expect(data.status === 'INQUIRY_SUBMITTED', `Status is ${data.status}`, data);
  return data;
});
console.log(color.dim(`     inquiry id: ${inquiry.id}`));

await step('Client can open their own inquiry', async () => {
  const data = expectStatus(await call('GET', `/inquiries/${inquiry.id}`, { token: client.token }), 200, 'Get inquiry as client');
  expect(data.clientId === client.id, 'Inquiry belongs to someone else', data);
});

await step('Coordinator sees the inquiry in the queue', async () => {
  const list = expectStatus(await call('GET', '/inquiries/status/INQUIRY_SUBMITTED', { token: coordinator.token }), 200, 'Submitted inquiries');
  expect(list.some(i => i.id === inquiry.id), `Inquiry ${inquiry.id} is not in the submitted list`);
});

await step('Client cannot send a proposal', async () => {
  const res = await call('POST', `/inquiries/${inquiry.id}/proposal`, {
    token: client.token,
    body: { venue: venue.name, venueId: venue.id, price: 1, terms: 'x' },
  });
  expectStatus(res, 403, 'Proposal as client');
});

inquiry = await step('Coordinator sends a proposal with the E2E vendor shortlisted', async () => {
  const res = await call('POST', `/inquiries/${inquiry.id}/proposal`, {
    token: coordinator.token,
    body: {
      venue: venue.name,
      venueId: venue.id,
      // The proposal screen sends venue facts as JSON, which is what the events.venue_details column stores.
      venueDetails: JSON.stringify({ notes: 'Theatre seating, stage, projector screen' }),
      price: 120000,
      terms: '50 percent deposit on signing. Balance due 7 days before the event.',
      categories: ['av'],
      vendorShortlist: { av: [vendorProfile.id] },
      pricingTier: 'STANDARD',
    },
  });
  const data = expectStatus(res, 200, 'Send proposal');
  expect(data.status === 'PROPOSAL_SENT', `Status is ${data.status}`, data);
  expect(data.proposalVersion >= 1, `Proposal version is ${data.proposalVersion}`, data);
  return data;
});

inquiry = await step('Client accepts the proposal', async () => {
  const res = await call('PATCH', `/inquiries/${inquiry.id}/accept`, {
    token: client.token,
    body: { proposalVersion: inquiry.proposalVersion, categories: ['av'] },
  });
  const data = expectStatus(res, 200, 'Accept proposal');
  expect(data.status === 'PROPOSAL_ACCEPTED', `Status is ${data.status}`, data);
  return data;
});

// 5. Contract, receipt and booking ---------------------------------------------

const agreementPath = `/inquiries/${inquiry.id}/booking-agreement`;

let agreement = await step('Contract is ready for both signatures', async () => {
  const data = expectStatus(await call('GET', agreementPath, { token: client.token }), 200, 'Contract as client');
  expect(data.state === 'AWAITING_SIGNATURES', `Contract state is ${data.state}`, data);
  expect(data.revision, 'Contract has no revision to sign against', data);
  expect(data.terms?.venueId === venue.id, 'Contract venue does not match the proposal', data.terms);
  return data;
});

await step('Signing without consent is refused', async () => {
  const res = await call('POST', `${agreementPath}/signature`, {
    token: client.token,
    body: { name: client.name, revision: agreement.revision, consent: false, rememberName: false },
  });
  expectStatus(res, 400, 'Sign without consent');
});

await step('Client signs the contract', async () => {
  const res = await call('POST', `${agreementPath}/signature`, {
    token: client.token,
    body: { name: client.name, revision: agreement.revision, consent: true, rememberName: false },
  });
  const data = expectStatus(res, 200, 'Client signature');
  expect(data.clientSignedAt, 'Client signature was not recorded', data);
});

agreement = await step('Coordinator signs the contract', async () => {
  const res = await call('POST', `${agreementPath}/signature`, {
    token: coordinator.token,
    body: { name: coordinator.name, revision: agreement.revision, consent: true, rememberName: false },
  });
  const data = expectStatus(res, 200, 'Coordinator signature');
  expect(data.state === 'AWAITING_RECEIPT', `Contract state is ${data.state}`, data);
  expect(data.paymentHoldActive, 'Venue payment hold did not start', data);
  return data;
});

await step('Receipt that is not a PDF or image is refused', async () => {
  const form = new FormData();
  form.append('receipt', new Blob([new TextEncoder().encode('not a receipt at all')], { type: 'text/plain' }), 'receipt.txt');
  expectStatus(await call('POST', `${agreementPath}/receipt`, { token: client.token, form }), 400, 'Upload a text file');
});

agreement = await step('Client uploads a PDF receipt and its source is saved', async () => {
  const form = new FormData();
  form.append('receipt', new Blob([RECEIPT_PDF], { type: 'application/pdf' }), 'receipt.pdf');
  form.append('receiptSource', 'telebirr');
  const data = expectStatus(await call('POST', `${agreementPath}/receipt`, { token: client.token, form }), 200, 'Upload receipt');
  expect(data.state === 'AWAITING_REVIEW', `Contract state is ${data.state}`, data);
  expect(data.receiptSource === 'telebirr', `Receipt source was saved as ${data.receiptSource}`, data);
  expect(data.receiptUploadedAt, 'No receipt timestamp returned', data);
  return data;
});

await step('Coordinator downloads the same receipt', async () => {
  const res = await call('GET', `${agreementPath}/receipt`, { token: coordinator.token, raw: true });
  expect(res.status === 200, `Download returned HTTP ${res.status}`);
  expect(res.bytes.length === RECEIPT_PDF.length, `Downloaded ${res.bytes.length} bytes, uploaded ${RECEIPT_PDF.length}`);
});

await step('Client cannot verify their own payment', async () => {
  const res = await call('POST', `${agreementPath}/receipt/verify`, {
    token: client.token, body: { receiptUploadedAt: agreement.receiptUploadedAt },
  });
  expectStatus(res, 403, 'Verify as client');
});

await step('Verifying a stale receipt version is refused', async () => {
  const res = await call('POST', `${agreementPath}/receipt/verify`, {
    token: coordinator.token, body: { receiptUploadedAt: '2000-01-01T00:00:00Z' },
  });
  expectStatus(res, [400, 409], 'Verify with a stale receipt timestamp');
});

const event = await step('Coordinator verifies payment and books the venue', async () => {
  const res = await call('POST', `${agreementPath}/receipt/verify`, {
    token: coordinator.token, body: { receiptUploadedAt: agreement.receiptUploadedAt },
  });
  const data = expectStatus(res, 200, 'Verify receipt');
  expect(data.id, 'No event was returned', data);
  expect(data.venueId === venue.id, 'Event is not at the seeded venue', data);
  return data;
});
console.log(color.dim(`     event id: ${event.id}, status: ${event.status}`));

await step('Venue booking exists for the event', async () => {
  const bookings = expectStatus(await call('GET', `/venues/${venue.id}/bookings`, { token: coordinator.token }), 200, 'Venue bookings');
  expect(bookings.length > 0, 'The venue has no bookings', bookings);
});

await step('Contract now shows BOOKED', async () => {
  const data = expectStatus(await call('GET', agreementPath, { token: client.token }), 200, 'Contract after booking');
  expect(data.state === 'BOOKED', `Contract state is ${data.state}`, data);
});

// 6. Vendor offer and confirmation -----------------------------------------------

const offer = await step('E2E vendor received a PENDING AV offer', async () => {
  for (let attempt = 0; attempt < 10; attempt++) {
    const mine = expectStatus(await call('GET', '/assignments/me', { token: vendor.token }), 200, 'Vendor assignments');
    const found = mine.find(a => a.eventId === event.id && a.status === 'PENDING');
    if (found) return found;
    await sleep(500);
  }
  const all = (await call('GET', `/assignments/event/${event.id}`, { token: coordinator.token })).data;
  fail('No pending offer for e2e_vendor on this event. Assignments on the event:', all);
});

await step('Another vendor cannot answer this offer', async () => {
  // Uses the V46 vendor if it exists; skipped silently otherwise.
  const res = await call('POST', `${BASE}/api/auth/login`, { body: { username: 'test_vendor1', password: PASSWORD } });
  if (res.status !== 200) return;
  const other = await call('PATCH', `/assignments/${offer.id}/respond`, {
    token: res.data.accessToken, body: { response: 'ACCEPTED' },
  });
  expectStatus(other, [400, 403], 'Respond as a different vendor');
});

await step('Vendor accepts the offer', async () => {
  const res = await call('PATCH', `/assignments/${offer.id}/respond`, {
    token: vendor.token, body: { response: 'ACCEPTED' },
  });
  const data = expectStatus(res, 200, 'Accept offer');
  expect(data.status === 'ACCEPTED', `Offer status is ${data.status}`, data);
});

await step('Event is CONFIRMED', async () => {
  let data;
  for (let attempt = 0; attempt < 10; attempt++) {
    data = expectStatus(await call('GET', `/events/${event.id}`, { token: coordinator.token }), 200, 'Get event');
    if (data.status === 'CONFIRMED') return;
    await sleep(500);
  }
  fail(`Event status is ${data.status}, expected CONFIRMED`, data);
});

await step('Client sees the confirmed event and its timeline', async () => {
  const own = expectStatus(await call('GET', `/events/inquiry/${inquiry.id}`, { token: client.token }), 200, 'Event as client');
  expect(own.status === 'CONFIRMED', `Client sees status ${own.status}`, own);
  expectStatus(await call('GET', `/inquiries/${inquiry.id}/timeline`, { token: client.token }), 200, 'Timeline as client');
});

const seconds = ((Date.now() - startedAt) / 1000).toFixed(1);
console.log(`\n${color.green(color.bold(`All ${passed} steps passed in ${seconds} s.`))}`);
console.log(color.dim(`Inquiry ${inquiry.id} -> event ${event.id} on ${eventDate} at ${VENUE_NAME}. Sign in as e2e_client to see it in the app.\n`));
