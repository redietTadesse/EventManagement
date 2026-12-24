import test, { afterEach } from 'node:test';
import assert from 'node:assert/strict';
import { mkdir, writeFile, rm } from 'node:fs/promises';
import { resolve } from 'node:path';
import { pathToFileURL } from 'node:url';
import { build } from 'esbuild';
import { JSDOM } from 'jsdom';
import { faydaAuthorizationUrl } from '../src/utils/faydaRedirect.js';

// Real components, a DOM and a fake HTTP transport. No test writes to AICC's server.
const dom = new JSDOM('<!doctype html><html><body></body></html>', { url: 'http://localhost:5174', pretendToBeVisual: true });
for (const key of ['window', 'document', 'navigator', 'FormData', 'HTMLElement', 'HTMLIFrameElement', 'HTMLButtonElement', 'HTMLFieldSetElement', 'HTMLLegendElement', 'HTMLInputElement', 'SVGElement', 'Element', 'Node', 'NodeFilter', 'MutationObserver', 'getComputedStyle', 'localStorage', 'sessionStorage']) {
  Object.defineProperty(globalThis, key, { configurable: true, value: key === 'getComputedStyle' ? dom.window.getComputedStyle.bind(dom.window) : dom.window[key] });
}
globalThis.requestAnimationFrame = dom.window.requestAnimationFrame.bind(dom.window);
globalThis.cancelAnimationFrame = dom.window.cancelAnimationFrame.bind(dom.window);
globalThis.addEventListener = dom.window.addEventListener.bind(dom.window);
globalThis.removeEventListener = dom.window.removeEventListener.bind(dom.window);
// jsdom has no layout engine; resize observations are outside these interaction checks.
globalThis.ResizeObserver = class { observe() {} unobserve() {} disconnect() {} };
// Decorative canvas drawing is outside the scope of these workflow checks.
dom.window.HTMLCanvasElement.prototype.getContext = () => null;
globalThis.IS_REACT_ACT_ENVIRONMENT = true;
dom.window.HTMLElement.prototype.scrollIntoView = () => {};
dom.window.scrollTo = () => {};
dom.window.matchMedia = query => ({ media: query, matches: false, addEventListener() {}, removeEventListener() {} });
const React = await import('react');
const { render, screen, cleanup, within, waitFor, fireEvent } = await import('@testing-library/react');
const { default: userEvent } = await import('@testing-library/user-event');
const directory = resolve('output/verification/tests');
const bundle = resolve(directory, 'decision-components-' + process.pid + '.mjs');
await mkdir(directory, { recursive: true });
const result = await build({ stdin: { contents: `
 export { default as Composer } from './src/components/ProposalComposer.jsx';
 export { default as Recovery } from './src/components/VendorRecoveryDesk.jsx';
 export { default as ClientVenues } from './src/client/ClientVenues.jsx';
 export { default as InquiryDetail } from './src/coordinator/InquiryDetail.jsx';
 export { default as ClientInquiryDetail } from './src/client/ClientInquiryDetail.jsx';
 export { default as BookingChecks } from './src/components/ConversionPreviewModal.jsx';
 export { default as BookingAgreement } from './src/components/BookingAgreement.jsx';
 export { default as App } from './src/App.jsx';
 export { AppProvider } from './src/context/AppContext.jsx';
 export { ToastProvider } from './src/context/ToastContext.jsx';
 export { default as api, authApi } from './src/api/axios.js';
`, resolveDir: process.cwd() }, bundle: true, write: false, format: 'esm', platform: 'node', packages: 'external', jsx: 'automatic', loader: { '.css': 'empty' }, define: { 'import.meta.env': '{}' } });
await writeFile(bundle, result.outputFiles[0].text);
const { Composer, Recovery, ClientVenues, InquiryDetail, ClientInquiryDetail, BookingChecks, BookingAgreement, AppProvider, ToastProvider, App, api, authApi } = await import(pathToFileURL(bundle));
const { BrowserRouter, MemoryRouter, Routes, Route, useLocation } = await import('react-router-dom');
const h = React.createElement;
const nextYear = new Date().getFullYear() + 1;
const date = nextYear + '-06-15';
const venues = [
  { id: 12, name: 'Room A', capacity: 300, layoutCapacities: '{"THEATRE":300,"CLASSROOM":132}', setupBufferDays: 1, teardownBufferDays: 1 },
  { id: 14, name: 'Room B', capacity: 450, layoutCapacities: '{"THEATRE":450,"CLASSROOM":200}', setupBufferDays: 1, teardownBufferDays: 1 },
];
const proposal = { venueId: 12, venue: 'Room A', eventName: 'Forum', eventDate: date, expectedAttendees: 100, tableSetup: 'CLASSROOM', price: 6000, terms: 'Agreed test terms.', categories: [], vendorShortlist: {} };
const inquiry = { id: 17, clientName: 'Test client', eventName: 'Forum', eventDate: date, eventType: 'meeting', tableSetup: 'CLASSROOM', expectedAttendees: 100, requestedCategories: ['av'], proposalVersion: 3, proposal: JSON.stringify(proposal) };
let sent = [];
let failAvailability = false;
api.defaults.adapter = async config => {
  let data = [];
  if (config.url === '/inquiries/17') data = { ...inquiry, proposal: null, status: 'INQUIRY_SUBMITTED' };
  if (config.url === '/vendors/service-categories') data = ['av', 'security'];
  if (config.url.startsWith('/venues/available')) {
    if (failAvailability) throw new Error('Test connection failure');
    const query = new URLSearchParams(config.url.split('?')[1]);
    const setup = config.params?.tableSetup || query.get('tableSetup');
    const attendees = config.params?.attendees || query.get('attendees');
    data = venues.map(venue => ({ ...venue, active: true })).filter(venue => JSON.parse(venue.layoutCapacities)[setup] >= Number(attendees));
  }
  if (config.url.includes('/vendor-suggestions/')) data = [];
  if (config.url.endsWith('/proposal')) { sent.push(JSON.parse(config.data)); data = { id: 17, status: 'PROPOSAL_SENT' }; }
  return { data, status: 200, statusText: 'OK', headers: {}, config };
};
const mountComposer = (record = inquiry) => render(h(BrowserRouter, null, h(ToastProvider, null, h(AppProvider, null, h(Composer, { inquiry: record, editMode: true, onCancel() {}, onSuccess() {} })))));
const componentAdapter = api.defaults.adapter;
afterEach(() => { cleanup(); sent = []; failAvailability = false; api.defaults.adapter = componentAdapter; localStorage.clear(); });
test.after(async () => { await rm(bundle, { force: true }); dom.window.close(); });

test('proposal builder compares actual seating capacities and sends the reviewed, intentionally empty package', async () => {
  const user = userEvent.setup();
  mountComposer();
  await screen.findAllByRole('heading', { name: 'Room A', level: 4 });
  const cards = ['Room A', 'Room B'].map(name => screen.getAllByRole('heading', { name, level: 4 }).map(node => node.closest('article')).find(Boolean));
  await user.click(within(cards[0]).getByRole('checkbox', { name: 'Compare' }));
  await user.click(within(cards[1]).getByRole('checkbox', { name: 'Compare' }));
  await user.click(screen.getByRole('button', { name: /Compare selected rooms/ }));
  const dialog = screen.getByRole('dialog');
  assert.ok(within(dialog).getByText('132'));
  assert.ok(within(dialog).getByText('200'));
  await user.click(within(dialog).getAllByRole('button', { name: 'Use this room' })[1]);
  await user.click(screen.getByRole('button', { name: 'Continue' }));
  assert.equal(screen.getByRole('checkbox', { name: 'Audiovisual' }).checked, false);
  assert.ok(screen.getByRole('heading', { name: 'Venue-only proposal' }));
  await user.click(screen.getByRole('button', { name: 'Continue' }));
  assert.equal(sent.length, 0);
  await user.click(screen.getByRole('button', { name: 'Send revised proposal' }));
  await waitFor(() => assert.equal(sent.length, 1));
  assert.equal(sent[0].venueId, 14);
  assert.deepEqual(sent[0].categories, []);
  assert.equal(sent[0].expectedVersion, 3);
  assert.equal(JSON.parse(sent[0].venueDetails).capacity, 200);
});

test('drafting an accepted proposal revision waits for explicit confirmation before sending', async () => {
  const user = userEvent.setup();
  mountComposer({ ...inquiry, status: 'PROPOSAL_ACCEPTED' });
  await screen.findAllByRole('heading', { name: 'Room A', level: 4 });
  await user.click(screen.getByRole('button', { name: 'Continue' }));
  await user.click(screen.getByRole('button', { name: 'Continue' }));
  assert.ok(screen.getByText('Sending this revision releases any active venue hold.'));
  const send = screen.getByRole('button', { name: 'Send revised proposal' });
  assert.equal(send.disabled, true);
  assert.equal(sent.length, 0);
  await user.click(screen.getByRole('checkbox', { name: /I understand and want to send/ }));
  await user.click(send);
  await waitFor(() => assert.equal(sent.length, 1));
  assert.equal(sent[0].confirmAgreementReset, true);
});

test('the proposal editor excludes the current inquiry from tentative venue warnings', async () => {
  const requests = [];
  api.defaults.adapter = async config => {
    if (config.url === '/venues/tentative') requests.push(config.params);
    return componentAdapter(config);
  };
  mountComposer();
  await waitFor(() => assert.equal(requests[0]?.excludeInquiryId, inquiry.id));
  assert.equal(screen.queryByText('Other proposals in progress for these dates'), null);
});

test('editing attendance invalidates the old room selection and blocks sending after a failed availability refresh', async () => {
  const user = userEvent.setup();
  mountComposer();
  await screen.findAllByRole('heading', { name: 'Room A', level: 4 });
  failAvailability = true;
  await user.clear(screen.getByRole('spinbutton', { name: 'Expected guests' }));
  await user.type(screen.getByRole('spinbutton', { name: 'Expected guests' }), '180');
  await user.click(screen.getByRole('button', { name: /Review & send/ }));
  await screen.findByText('Check venue availability before sending.');
  assert.equal(screen.getByRole('button', { name: 'Send revised proposal' }).disabled, true);
  assert.equal(sent.length, 0);
});

test('a visitor carries venue search criteria through client sign-in', async () => {
  const user = userEvent.setup();
  const oldAuth = authApi.defaults.adapter;
  authApi.defaults.adapter = async config => ({ status:200, headers:{}, config,
    data:config.url === '/auth/login' ? {accessToken:'local-ui-fixture', role:'CLIENT'} : {} });
  api.defaults.adapter = async config => ({status:200, headers:{}, config,
    data:config.url === '/users/me' ? {id:4, role:'CLIENT'} : config.url === '/notifications' ? {items:[], unreadCount:0} : [] });
  try {
    window.history.replaceState({}, '', '/');
    render(h(App));
    await user.type(screen.getByLabelText('Expected attendees'), '140');
    await user.selectOptions(screen.getByLabelText('Explore a room'), '4');
    await user.click(screen.getByRole('button', {name:'Classroom'}));
    await user.click(screen.getByRole('link', {name:/Plan with this layout/}));
    assert.equal(screen.getByLabelText('Seating setup').value, 'CLASSROOM');
    await user.click(screen.getByRole('button', {name:'Find venues'}));
    assert.equal(window.location.pathname, '/login/client');
    await user.type(await screen.findByLabelText('Username or email'), 'democlient@example.test');
    await user.type(screen.getByLabelText('Password'), 'fixture-only');
    await user.click(screen.getByRole('button', {name:/^sign in$/i}));
    await waitFor(() => assert.equal(window.location.pathname, '/client/venues'));
    const query = new URLSearchParams(window.location.search);
    assert.equal(query.get('exploredRoom'), 'Meeting Room 03');
    assert.equal(query.get('attendees'), '140');
    assert.equal(query.get('tableSetup'), 'CLASSROOM');
  } finally { authApi.defaults.adapter = oldAuth; }
});

test('a chosen portal rejects an account from another role without signing in', async () => {
  const user = userEvent.setup();
  const oldAuth = authApi.defaults.adapter;
  authApi.defaults.adapter = async config => ({
    status: 200, headers: {}, config,
    data: config.url === '/auth/login'
      ? { accessToken: 'local-ui-fixture', role: 'COORDINATOR' }
      : { clientId: '' },
  });
  api.defaults.adapter = async config => ({ status: 200, headers: {}, config, data: [] });
  try {
    window.history.replaceState({}, '', '/login/client');
    render(h(App));
    await user.type(await screen.findByLabelText('Username or email'), 'coord');
    await user.type(screen.getByLabelText('Password'), 'fixture-only');
    await user.click(screen.getByRole('button', { name: /^sign in$/i }));
    await screen.findByText(/belongs to the Coordinator portal/);
    assert.equal(window.location.pathname, '/login/client');
    assert.equal(localStorage.getItem('token'), null);
  } finally { authApi.defaults.adapter = oldAuth; }
});

test('an authenticated visitor is redirected from sign-in to their dashboard', async () => {
  openWorkspace('CLIENT', {}, '/login');
  await waitFor(() => assert.equal(window.location.pathname, '/client/dashboard'));
});

test('an expired session returns the user to the right portal with the current URL', async () => {
  localStorage.setItem('token', 'expired');
  window.history.replaceState({}, '', '/coordinator/inquiries/17?section=proposal');
  api.defaults.adapter = async config => {
    if (config.url === '/users/me') {
      return { status: 200, headers: {}, config, data: { id: 4, role: 'COORDINATOR' } };
    }
    if (config.url === '/notifications') {
      return { status: 200, headers: {}, config, data: { items: [], unreadCount: 0 } };
    }
    if (config.url === '/inquiries/17') {
      throw Object.assign(new Error('Unauthorized'), { response: { status: 401 }, config });
    }
    return { status: 200, headers: {}, config, data: [] };
  };
  render(h(App));
  await waitFor(() => assert.equal(window.location.pathname, '/login/coordinator'));
  assert.equal(window.history.state?.usr?.returnTo, '/coordinator/inquiries/17?section=proposal');
  assert.equal(localStorage.getItem('token'), null);
});

test('the sign-in page shows all four portals and loads Google only on the client portal', async () => {
  const oldAuth = authApi.defaults.adapter;
  const requests = [];
  authApi.defaults.adapter = async config => {
    requests.push(config.url);
    return { status:200, headers:{}, config, data:{ clientId:'' } };
  };
  try {
    window.history.replaceState({}, '', '/login/vendor');
    render(h(App));
    const portals = screen.getByRole('navigation', { name:'Sign-in portals' });
    assert.equal(within(portals).getAllByRole('link').length, 4);
    assert.equal(within(portals).getByRole('link', {name:'Vendor'}).getAttribute('aria-current'), 'page');
    assert.equal(requests.length, 0);
    const clientRoute = within(portals).getByRole('link', {name:'Client'}).getAttribute('href');
    const adminRoute = within(portals).getByRole('link', {name:'Administrator'}).getAttribute('href');
    cleanup();
    window.history.replaceState({}, '', clientRoute);
    render(h(App));
    await screen.findByText(/Google sign-in is unavailable/);
    assert.deepEqual(requests, ['/auth/google/config']);
    cleanup();
    window.history.replaceState({}, '', adminRoute);
    render(h(App));
    assert.equal(screen.queryByLabelText('Google sign-in'), null);
  } finally { authApi.defaults.adapter = oldAuth; }
});

function openWorkspace(role, data, path = '/' + role.toLowerCase() + '/dashboard', onWrite) {
  const currentUser = { id: 4, role, fullName: 'Demo user' };
  const fixtures = { '/users/me': currentUser, '/notifications': { items: [], unreadCount: 0 }, ...data };
  api.defaults.adapter = async config => {
    if (config.method !== 'get') {
      assert.ok(onWrite, 'unexpected write');
      return { data: onWrite(config), status:200, headers:{}, config };
    }
    const result = fixtures[config.url];
    if (result instanceof Error) throw result;
    const data = typeof result === 'function' ? result(config) : result;
    return { data: structuredClone(data ?? []), status: 200, statusText: 'OK', headers: {}, config };
  };
  localStorage.setItem('token', 'local-ui-fixture');
  window.history.replaceState({}, '', path);
  render(h(App));
}

test('the vendor overview shows Fayda verification before the assignment inbox', async () => {
  openWorkspace('VENDOR', {
    '/vendors/me/fayda': { enabled: true, verifiedAt: null },
  });
  const verification = await screen.findByRole('region', { name: 'Vendor identity verification' });
  const inbox = screen.getByRole('heading', { name: 'Assignment inbox' });
  assert.ok(verification.compareDocumentPosition(inbox) & Node.DOCUMENT_POSITION_FOLLOWING);
  assert.ok(await within(verification).findByRole('button', { name: 'Verify with Fayda sandbox' }));
});

test('vendors can open the Fayda verification page from workspace navigation', async () => {
  const user = userEvent.setup();
  openWorkspace('VENDOR', {
    '/vendors/me/fayda': { enabled: true, verifiedAt: null },
  });
  const navigation = await screen.findByRole('navigation', { name: 'Workspace navigation' });
  await user.click(within(navigation).getByRole('link', { name: 'Fayda verification' }));

  assert.equal(window.location.pathname, '/vendor/fayda');
  assert.ok(await screen.findByRole('heading', { name: 'Fayda sandbox verification', level: 1 }));
  assert.ok(await screen.findByRole('button', { name: 'Verify with Fayda sandbox' }));
});

test('vendor Fayda callback consumes the matching attempt even with an older application in the tab', async () => {
  sessionStorage.setItem('aicc.fayda.sandbox', JSON.stringify({state:'matched', ticket:'signed-ticket'}));
  sessionStorage.setItem('aicc.fayda.application.attempt', JSON.stringify({state:'older', ticket:'older-ticket'}));
  const writes = [];
  openWorkspace('VENDOR', {}, '/vendor/fayda/callback?state=matched&code=example-code', config => {
    writes.push([config.url, JSON.parse(config.data)]);
    return { verifiedAt:'2026-11-19T13:00:00Z' };
  });
  await screen.findByText('Your sandbox check is recorded.');
  assert.ok(screen.getByText('Fayda sandbox verified'));
  assert.deepEqual(writes, [['/vendors/me/fayda/complete', {state:'matched',ticket:'signed-ticket',code:'example-code'}]]);
  assert.equal(sessionStorage.getItem('aicc.fayda.sandbox'), null);
  assert.equal(JSON.parse(sessionStorage.getItem('aicc.fayda.application.attempt')).state, 'older');
  assert.equal(window.location.search, '');
});

test('Fayda starts only when the registered callback returns to the current frontend', () => {
  const authorization = new URL('https://fayda.example.test/authorize');
  const origin = 'http://localhost:3000';
  for (const route of ['/callback', '/vendor/fayda/callback']) {
    authorization.searchParams.set('redirect_uri', origin + route);
    assert.equal(faydaAuthorizationUrl(authorization.href, origin), authorization.href);
    assert.throws(() => faydaAuthorizationUrl(authorization.href, 'http://localhost:5173'), /configured to return to http:\/\/localhost:3000/);
  }
  authorization.searchParams.set('redirect_uri', origin + '/login');
  assert.throws(() => faydaAuthorizationUrl(authorization.href, origin), /invalid callback URL/);
});

test('vendor Fayda callback rejects a mismatched state with no provider exchange', async () => {
  sessionStorage.setItem('aicc.fayda.sandbox', JSON.stringify({state:'expected', ticket:'signed-ticket'}));
  let writes = 0;
  openWorkspace('VENDOR', {}, '/vendor/fayda/callback?state=wrong&code=example-code', () => { writes++; return {}; });
  await screen.findByText(/The check did not finish/);
  assert.equal(writes, 0);
});

test('application Fayda callback returns to the form without retaining its password', async () => {
  sessionStorage.setItem('aicc.fayda.application.attempt', JSON.stringify({
    state: 'matched',
    ticket: 'signed-ticket',
    email: 'applicant@example.test',
  }));
  sessionStorage.setItem('aicc.fayda.application.draft', JSON.stringify({
    companyName: 'Example Services',
    email: 'applicant@example.test',
    password: 'must-not-survive-redirect',
  }));
  let writes = 0;
  openWorkspace('VENDOR', {}, '/vendor/fayda/callback?state=matched&code=example-code', () => { writes++; return {}; });
  await screen.findAllByText('Fayda returned successfully. Submit to finish verification.');
  assert.equal(document.querySelector('input[name="companyName"]').value, 'Example Services');
  assert.equal(document.querySelector('input[name="password"]'), null);
  assert.equal(JSON.parse(sessionStorage.getItem('aicc.fayda.application.completion')).code, 'example-code');
  assert.equal(writes, 0);
});

test('vendor email verification confirms the password before sending the token', async () => {
  const user = userEvent.setup();
  const token = 'a'.repeat(43);
  const writes = [];
  openWorkspace('VENDOR', {}, `/vendor-application/verify-email#token=${token}`, config => {
    writes.push([config.url, JSON.parse(config.data)]);
    return { message: 'Email verified. AICC can now review your application.' };
  });
  const password = await screen.findByLabelText('Choose a password');
  await user.type(password, 'red room');
  const confirmation = screen.getByLabelText('Confirm password');
  await user.click(screen.getByRole('checkbox', { name: 'Show passwords' }));
  assert.equal(password.type, 'text');
  assert.equal(confirmation.type, 'text');
  await user.click(screen.getByRole('checkbox', { name: 'Show passwords' }));
  assert.equal(password.type, 'password');
  await user.type(confirmation, 'A different password');
  await user.click(screen.getByRole('button', { name: 'Verify email and save password' }));
  assert.match(screen.getByRole('alert').textContent, /same password/);
  assert.deepEqual(writes, []);
  await user.clear(confirmation);
  await user.type(confirmation, 'red room');
  await user.click(screen.getByRole('button', { name: 'Verify email and save password' }));
  await screen.findByText('Email verified. AICC can now review your application.');
  assert.deepEqual(writes, [['/vendor-applications/verify-email', { token, password: 'red room' }]]);
  assert.equal(window.location.hash, '');
});

test('vendor application submits returned Fayda proof only when the email still matches', async () => {
  const user = userEvent.setup();
  sessionStorage.setItem('aicc.fayda.application.draft', JSON.stringify({
    companyName: 'Example Services',
    contactPerson: 'Applicant',
    email: 'applicant@example.test',
    phone: '0911000000',
    serviceCategory: 'av',
    description: 'Audio and video services',
    password: '',
  }));
  sessionStorage.setItem('aicc.fayda.application.completion', JSON.stringify({
    code: 'signed-code',
    state: 'matched',
    ticket: 'signed-ticket',
    email: 'applicant@example.test',
  }));
  let applicationPayload;
  openWorkspace('VENDOR', { '/vendors/service-categories': ['av'] }, '/vendor-application', config => {
    applicationPayload = JSON.parse(config.data);
    return { message: 'Application received.', companyName: 'Example Services', username: 'applicant' };
  });
  await screen.findAllByText('Fayda returned successfully. Submit to finish verification.');
  await user.click(screen.getByRole('button', { name: 'Submit Application' }));
  await screen.findByText('Application Submitted!');
  assert.ok(screen.getByText('Fayda sandbox verified'));
  assert.deepEqual(applicationPayload.fayda, {
    code: 'signed-code',
    state: 'matched',
    ticket: 'signed-ticket',
  });
  for (const key of [
    'aicc.fayda.application.attempt',
    'aicc.fayda.application.draft',
    'aicc.fayda.application.completion',
    'aicc.fayda.application.message',
  ]) sessionStorage.removeItem(key);
});

test('vendor application does not attach Fayda proof after the applicant changes email', async () => {
  const user = userEvent.setup();
  sessionStorage.setItem('aicc.fayda.application.draft', JSON.stringify({
    companyName: 'Example Services',
    contactPerson: 'Applicant',
    email: 'applicant@example.test',
    phone: '0911000000',
    serviceCategory: 'av',
    description: 'Audio and video services',
    password: '',
  }));
  sessionStorage.setItem('aicc.fayda.application.completion', JSON.stringify({
    code: 'signed-code',
    state: 'matched',
    ticket: 'signed-ticket',
    email: 'applicant@example.test',
  }));
  let applicationPayload;
  openWorkspace('VENDOR', { '/vendors/service-categories': ['av'] }, '/vendor-application', config => {
    applicationPayload = JSON.parse(config.data);
    return { message: 'Application received.', companyName: 'Example Services', username: 'applicant' };
  });
  await screen.findAllByText('Fayda returned successfully. Submit to finish verification.');
  const email = document.querySelector('input[name="email"]');
  await user.clear(email);
  await user.type(email, 'another@example.test');
  await user.click(screen.getByRole('button', { name: 'Submit Application' }));
  await screen.findByText('Application Submitted!');
  assert.equal(applicationPayload.fayda, undefined);
  for (const key of [
    'aicc.fayda.application.attempt',
    'aicc.fayda.application.draft',
    'aicc.fayda.application.completion',
    'aicc.fayda.application.message',
  ]) sessionStorage.removeItem(key);
});

test('a pending vendor offer shows the sandbox restriction and keeps the decline action available', async () => {
  openWorkspace('VENDOR', {
    '/assignments/me/12': { id: 12, status: 'PENDING', eventName: 'Forum', serviceCategory: 'av' },
    '/vendors/me/fayda': { enabled: true, required: true, verifiedAt: null },
  }, '/vendor/assignments/12');
  await screen.findByRole('heading', { name: 'Complete your identity verification' });
  assert.ok(screen.getByRole('button', { name: 'Verify with Fayda sandbox' }));
  assert.equal(screen.getByRole('button', { name: 'Accept assignment' }).disabled, true);
  assert.equal(screen.getByRole('button', { name: 'Decline' }).disabled, false);
});

test('the admin can filter vendor accounts by Fayda sandbox verification', async () => {
  const user = userEvent.setup();
  openWorkspace('ADMIN', { '/vendors/management': [
    { vendor: { id: 5, companyName: 'Verified AV', serviceCategory: 'av', active: true }, applicationStatus: 'APPROVED', faydaSandboxVerifiedAt: '2026-11-19T13:00:00Z', identityRestricted: false },
    { vendor: { id: 6, companyName: 'Pending AV', email: 'applicant@example.test', serviceCategory: 'av', active: true }, applicationStatus: 'APPROVED', faydaSandboxVerifiedAt: null, identityRestricted: true },
  ] }, '/admin/vendors');
  const filter = await screen.findByRole('combobox', { name: 'Fayda sandbox verification' });
  await screen.findAllByText('Verified AV');
  await user.selectOptions(filter, 'unverified');
  assert.equal(screen.queryByText('Verified AV'), null);
  assert.ok(screen.getAllByText('Pending AV').length > 0);
  assert.ok(screen.getAllByText('Restricted').length > 0);
  await user.selectOptions(filter, '');
  await user.type(screen.getByPlaceholderText('Search by company or email…'), 'APPLICANT@example.test');
  assert.equal(screen.queryByText('Verified AV'), null);
  assert.ok(screen.getAllByText('Pending AV').length > 0);
});

test('the coordinator follows two overlapping proposals to their room and sees the actual hold on the shared day', async () => {
  const user = userEvent.setup();
  const later = nextYear + '-06-17';
  const shared = nextYear + '-06-16';
  const requests = [
    { ...inquiry, eventName: 'Forum', proposal: { venueId: 12 }, status: 'PROPOSAL_SENT' },
    { ...inquiry, id: 18, eventName: 'Assembly', proposal: { venueId: 12 }, eventDate: later, status: 'PROPOSAL_ACCEPTED' },
  ];
  openWorkspace('COORDINATOR', { '/inquiries': requests, '/venues': venues.map(v => ({ ...v, active: true })),
    '/venues/12/bookings': [{ bookingDate: shared, status: 'HELD', expiresAt: nextYear + '-12-30T00:00:00Z' }] });
  assert.ok(await screen.findByRole('link', { name: /Forum/ }));
  await user.click(screen.getByRole('tab', { name: 'Competing requests' }));
  await user.click(await screen.findByRole('link', { name: /Check schedule/ }));
  const comparison = await screen.findByRole('region', { name: 'Proposals being compared' });
  assert.ok(within(comparison).getByRole('link', { name:'Assembly' }));
  await user.click(await screen.findByRole('button', { name:'Room A, ' + shared + ', Held, two proposals' }));
  assert.equal(screen.getByLabelText('Start date').value, shared);
  assert.equal(screen.queryByRole('link', {name:'Room B'}), null);
});

test('the inquiry directory distinguishes matching event names by client without showing record IDs', async () => {
  const user = userEvent.setup();
  openWorkspace('COORDINATOR', {
    '/inquiries': [{ ...inquiry, id: 7, clientName: 'First client' }, { ...inquiry, id: 1007, clientName: 'Second client' }],
  }, '/coordinator/inquiries');
  const results = await screen.findByRole('region', { name: 'Client inquiry results' });
  await within(results).findAllByText('First client');
  assert.ok(within(results).getAllByText('Second client').length);
  assert.doesNotMatch(results.textContent, /#\d+/);
  await user.type(screen.getByRole('searchbox', { name: 'Search by event name, client or date' }), 'First client');
  assert.ok(within(results).getAllByText('First client').length);
  assert.equal(within(results).queryByText('Second client'), null);
});

test('a coordinator sends a vendor offer by choosing a named event', async () => {
  const user = userEvent.setup();
  const writes = [];
  openWorkspace('COORDINATOR', {
    '/vendors/availability-grid?category=av&daysAhead=30': {
      vendors: [{ vendorId: 51, companyName: 'Forum Sound', days: [{ date, status: 'FREE' }] }],
    },
    '/events': [{ id: 14, name: 'Conference', clientName: 'Conference organizer', eventDate: date, status: 'NEEDS_COORDINATOR' }],
  }, '/coordinator/availability', config => { writes.push(config); return {}; });

  await user.click(await screen.findByRole('button', { name: /Forum Sound, .*Available/ }));
  const eventPicker = screen.getByRole('combobox', { name: 'Event' });
  const option = await within(eventPicker).findByRole('option', { name: /Conference · Conference organizer/ });
  await user.selectOptions(eventPicker, option);
  await user.type(screen.getByLabelText('Why are you choosing this vendor?'), 'Available for setup.');
  await user.click(screen.getByRole('button', { name: 'Send offer' }));
  await screen.findByText('Sent Forum Sound an offer for Conference.');
  assert.equal(writes[0].url, '/assignments/event/14/manual');
  assert.equal(JSON.parse(writes[0].data).vendorId, 51);
});

test('the client sees the receipt decision, opens the agreement, and finds the converted event once in history', async () => {
  const user = userEvent.setup();
  openWorkspace('CLIENT', {
    '/inquiries/client/4': [
      { ...inquiry, clientId:4, status:'PROPOSAL_ACCEPTED' },
      { id:18, clientId:4, status:'EVENT_CREATED', event:{ id:41, name:'Assembly', status:'COMPLETED' } },
    ],
    '/events': [{ id:41, inquiryId:18, name:'Assembly', status:'COMPLETED', eventDate:date }],
    '/inquiries/17': { ...inquiry, clientId:4, status:'PROPOSAL_ACCEPTED' },
    '/inquiries/17/booking-agreement': { state:'AWAITING_REVIEW', client:true, clientSignature:'Demo client', coordinatorSignature:'Demo coordinator',
      terms:{proposalNumber:'P-17', eventName:'Forum', totalEtb:6000, eventDate:date, endDate:date, venue:'Room A', services:['av']} },
    '/inquiries/17/timeline': {inquirySubmitted:true, proposalSent:true, venueHeld:false},
  });
  assert.ok(await screen.findByText('Your receipt is with AICC'));
  await user.click(screen.getByRole('button', { name: 'Past 1' }));
  assert.ok(screen.getByRole('heading', {name: 'Your event is complete'}));
  assert.equal(screen.getByRole('link', {name:'Open event'}).getAttribute('href'), '/client/events/41');
  await user.click(screen.getByRole('button', {name:'Active 1'}));
  await user.click(screen.getByRole('link', {name:'Open agreement'}));
  await waitFor(() => assert.equal(document.activeElement.id, 'client-agreement'));
  let printed = '';
  const originalPrint = window.print;
  window.print = () => {
    printed = document.querySelector('body > .aicc-contract-copy').textContent;
    window.dispatchEvent(new window.Event('afterprint'));
  };
  try { await user.click(await screen.findByRole('button', {name:'Print agreement'})); }
  finally { window.print = originalPrint; }
  assert.match(printed, /P-17/);
  assert.match(printed, /ETB 6,000/);
  assert.match(printed, /Demo client/);
  assert.match(printed, /Demo coordinator/);
  assert.equal(document.querySelector('.aicc-contract-copy'), null);
});

test('the vendor can switch from the earliest offer to a booked commitment and open its assignment', async () => {
  const user = userEvent.setup();
  const assignment = { id:77, eventName:'Service day', status:'ACCEPTED', eventDate:date, serviceCategory:'security' };
  openWorkspace('VENDOR', { '/vendors/me': {companyName:'Test services'},
    '/assignments/me': [assignment, {id:78, eventName:'Late deadline', status:'PENDING', expiresAt:nextYear+'-04-02'},
      {id:79, eventName:'First deadline', status:'PENDING', expiresAt:nextYear+'-04-01'}],
    '/assignments/me/77': assignment });
  assert.ok(await screen.findByRole('heading',{name:'First deadline'}));
  await user.click(screen.getByRole('button',{name:'Upcoming 1'}));
  await user.click(screen.getByRole('link',{name:'Open assignment'}));
  assert.ok(await screen.findByRole('heading',{name:'Service day'}));
  assert.equal(window.location.pathname, '/vendor/assignments/77');
  let printed = '';
  const originalPrint = window.print;
  window.print = () => {
    printed = document.querySelector('body > .crew-print').textContent;
    window.dispatchEvent(new window.Event('afterprint'));
  };
  try { await user.click(screen.getByRole('button', { name: 'Print crew brief' })); }
  finally { window.print = originalPrint; }
  assert.match(printed, /Service day/);
  assert.match(printed, /Security/);
  assert.equal(document.querySelector('.crew-print'), null);
});

test('a manager can change the revenue period and keep the same figures in the detailed report', async () => {
  const user = userEvent.setup();
  function report(months) {
    const monthly = Array.from({length:months}, (_,i) => ({month:'2026-' + String(i+1).padStart(2,'0'),totalEtb:1000,contracts:1}));
    return { monthly, fromMonth:monthly[0].month, throughMonth:monthly.at(-1).month, verified:{ totalEtb:months*1000, contracts:months },
      awaitingReceipt:{totalEtb:450,contracts:1}, awaitingReview:{totalEtb:600,contracts:1}, byVenue:[], byEventType:[] };
  }
  openWorkspace('ADMIN', { '/admin/dashboard/revenue?months=3':report(3), '/admin/dashboard/revenue?months=12':report(12) });
  await user.selectOptions(await screen.findByRole('combobox',{name:'Reporting period'}), '12');
  await screen.findByText(/12 verified contracts/);
  await user.click(screen.getByRole('button',{name:/View payment breakdown/}));
  assert.equal((await screen.findByLabelText('Revenue period')).value, '12');
  assert.ok(await screen.findByText(/12 contracts ·/));
});

test('vendor recovery requires an explicit choice and review, then addresses the chosen vendor', async () => {
  const user = userEvent.setup();
  const calls = [];
  render(h(Recovery, { isOpen: true, onClose() {}, onAssign: (...args) => calls.push(args), serviceCategory: 'av', eventName: 'Forum', availableVendors: [
    { id: 51, companyName: 'First candidate', score: 90, rank: 1, qualityScore: 90, workloadScore: 90, rotationScore: 90 },
    { id: 82, companyName: 'Chosen candidate', score: 80, rank: 2, qualityScore: 80, workloadScore: 80, rotationScore: 80 },
  ] }));
  assert.equal(screen.getByRole('button', { name: 'Review replacement offer' }).disabled, true);
  await user.click(screen.getByRole('button', { name: /Chosen candidate/ }));
  await user.type(screen.getByRole('textbox', { name: /Why are you choosing/ }), 'Equipment checked by phone.');
  await user.click(screen.getByRole('button', { name: 'Review replacement offer' }));
  assert.equal(calls.length, 0);
  assert.ok(screen.getByRole('heading', { name: 'Chosen candidate' }));
  await user.click(screen.getByRole('button', { name: 'Send pending offer' }));
  assert.deepEqual(calls, [['82', 'Equipment checked by phone.']]);
});

test('a client compares seating-specific capacity and carries the chosen venue and requirements into an inquiry', async () => {
  const user = userEvent.setup();
  function LocationProbe() { const location = useLocation(); return h('p', { 'data-testid': 'location' }, location.pathname + location.search); }
  render(h(MemoryRouter, { initialEntries: ['/client/venues?date=' + date + '&eventType=meeting&attendees=100&tableSetup=CLASSROOM'] }, h(ToastProvider, null, h(AppProvider, null, h(ClientVenues), h(LocationProbe)))));
  await screen.findByRole('heading', { name: 'Room A' });
  const selections = screen.getAllByRole('checkbox', { name: 'Compare this space' });
  await user.click(selections[0]);
  await user.click(selections[1]);
  await user.click(screen.getByRole('button', { name: 'Compare spaces' }));
  const dialog = screen.getByRole('dialog');
  assert.ok(within(dialog).getByText('132'));
  assert.ok(within(dialog).getByText('200'));
  await user.click(within(dialog).getAllByRole('button', { name: 'Continue with this space' })[1]);
  await waitFor(() => {
    const location = screen.getByTestId('location').textContent;
    assert.ok(location.startsWith('/client/new-inquiry?'));
    const query = new URLSearchParams(location.split('?')[1]);
    assert.equal(query.get('preferredVenue'), 'Room B');
    assert.equal(query.get('preferredVenueId'), '14');
    assert.equal(query.get('tableSetup'), 'CLASSROOM');
    assert.equal(query.get('date'), date);
    assert.equal(query.get('attendees'), '100');
  });
});

test('old links offer only documented layouts and retain dates and attendance', async () => {
  const user = userEvent.setup();
  const end = nextYear + '-06-16';
  const query = new URLSearchParams({ date, endDate: end, eventType: 'meeting', attendees: '200', tableSetup: 'BOARDROOM' });
  render(h(MemoryRouter, { initialEntries: ['/client/venues?' + query] },
    h(ToastProvider, null, h(AppProvider, null, h(ClientVenues)))));
  const setupField = screen.getByRole('combobox', { name: 'Seating setup' });
  assert.deepEqual([...setupField.options].map(option => option.value), ['UNDECIDED', 'THEATRE', 'CLASSROOM', 'BANQUET', 'CABARET']);
  assert.equal(setupField.value, 'UNDECIDED');
  await user.selectOptions(setupField, 'CLASSROOM');
  await user.click(screen.getByRole('button', { name: 'Check availability' }));
  assert.ok(await screen.findByRole('heading', { name: 'Room B' }));
  assert.equal(screen.getByLabelText('Start date').value, date);
  assert.equal(screen.getByLabelText('End date (optional)').value, end);
  assert.equal(screen.getByLabelText('Expected attendees').value, '200');
});

test('a client previews a layout, can inspect room availability and sends nonbinding preferences together', async () => {
  const user = userEvent.setup();
  const writes = [];
  openWorkspace('CLIENT', {
    '/venues': venues.map(v => ({ ...v, active: true })),
    '/venues/availability/reasons': [{ venueId:12, name:'Room A', available:false, reasons:['Room is held for another booking.'] }],
    '/vendors/service-categories':['av'],
    '/vendors/preference-options':[{ id:44, companyName:'Studio Light', serviceCategory:'av' }],
    '/inquiries/42':{id:42, status:'INQUIRY_SUBMITTED', requestedCategories:['av']},
  }, '/client/new-inquiry?preferredVenueId=12&date=' + date + '&attendees=160&eventType=meeting&tableSetup=CLASSROOM', config => {
    writes.push([config.url, JSON.parse(config.data)]); return {id:42};
  });
  await screen.findByText(/28 fewer than requested/);
  const availability = await screen.findByRole('region', { name: 'Selected room availability' });
  assert.ok(within(availability).getByText('Room A is unavailable'));
  assert.equal(screen.queryByText('Your preferred room does not match this request.'), null);
  assert.equal(screen.queryByText('You can keep this preference and ask your coordinator for alternatives.'), null);
  assert.ok(within(availability).getByText('Room is held for another booking.'));
  await user.click(screen.getByRole('button',{name:'View from above'}));
  assert.equal(screen.getByRole('button',{name:'View from above'}).getAttribute('aria-pressed'), 'true');
  await user.click(screen.getByText('Which setups fit 160 guests?'));
  await user.click(screen.getByRole('button',{name:'Use theatre'}));
  assert.equal(screen.getByRole('combobox',{name:/Table and seating setup/}).value,'THEATRE');
  assert.ok(screen.getByRole('img', { name:/Theatre seating/ }));
  assert.ok(screen.getByText(/fits your 160 guests/));
  await user.type(screen.getByRole('textbox',{name:'Event name'}),'Demo meeting');
  await user.click(screen.getByText(/Choose preferred vendors/));
  await user.click(await screen.findByRole('checkbox',{name:'Studio Light'}));
  await user.click(screen.getByRole('button',{name:'Send event request'}));
  await waitFor(() => assert.equal(writes.length,1));
  assert.equal(writes[0][0], '/inquiries');
  assert.equal(writes[0][1].preferredVenueId,12);
  assert.deepEqual(writes[0][1].preferredVendorIds,[44]);
  assert.equal(writes[0][1].tableSetup,'THEATRE');
});

test('the inquiry calendar highlights tentative dates for the selected venue', async () => {
  const user = userEvent.setup();
  const roomBDate = nextYear + '-06-16';
  openWorkspace('CLIENT', {
    '/venues': venues.map(room => ({ ...room, active: true })),
    '/venues/tentative': [
      { venueId: 12, from: date, through: date },
      { venueId: 14, from: roomBDate, through: roomBDate },
    ],
    '/venues/availability/calendar': [date, roomBDate].map(day => ({ date: day, available: true })),
    '/venues/availability/reasons': [{ venueId: 12, name: 'Room A', available: true }],
  }, `/client/new-inquiry?preferredVenueId=12&date=${date}&endDate=${roomBDate}`);

  assert.ok((await screen.findByRole('button', { name: `${date}, Tentative proposal` })).classList.contains('bg-amber-100'));
  assert.ok(screen.getByRole('button', { name: `${roomBDate}, Venue available` }));
  assert.ok(await screen.findByText(`Room A: ${date} to ${date}`));
  assert.equal(screen.queryByText(`Room B: ${roomBDate} to ${roomBDate}`), null);

  const venueChoice = screen.getByRole('combobox', { name: 'Preferred venue' });
  await user.selectOptions(venueChoice, '14');
  assert.ok(await screen.findByRole('button', { name: `${date}, Venue available` }));
  assert.ok(screen.getByRole('button', { name: `${roomBDate}, Tentative proposal` }));
  assert.equal(screen.queryByText(`Room A: ${date} to ${date}`), null);
  assert.ok(screen.getByText(`Room B: ${roomBDate} to ${roomBDate}`));

  await user.selectOptions(venueChoice, '');
  assert.ok(await screen.findByRole('button', { name: `${date}, Tentative proposal` }));
  assert.ok(screen.getByRole('button', { name: `${roomBDate}, Tentative proposal` }));
});

test('the inquiry calendar shows a booked preferred room as unavailable even when another room is open', async () => {
  const user = userEvent.setup();
  const nextDay = nextYear + '-06-16';
  openWorkspace('CLIENT', {
    '/venues': venues.map(room => ({ ...room, active: true })),
    '/venues/availability/calendar': ({ params }) => [date, nextDay].map(day => ({
      date: day, available: params.venueId !== 12,
    })),
    '/venues/availability/reasons': [
      { venueId: 12, name: 'Room A', available: false, reasons: ['Reserved.'] },
      { venueId: 14, name: 'Room B', available: true },
    ],
  }, `/client/new-inquiry?preferredVenueId=12&date=${date}`);

  const availability = await screen.findByRole('region', { name: 'Selected room availability' });
  assert.ok(within(availability).getByText('Room A is unavailable'));
  assert.equal(within(availability).queryByText(/Room B/), null);
  for (const day of [date, nextDay]) {
    assert.ok(await screen.findByRole('button', { name: `${day}, Preferred venue unavailable` }));
  }
  await user.selectOptions(screen.getByRole('combobox', { name: 'Preferred venue' }), '14');
  assert.ok(within(availability).getByText('Room B is available'));
  for (const day of [date, nextDay]) {
    assert.ok(await screen.findByRole('button', { name: `${day}, Venue available` }));
  }
});

test('a live venue hold appears yellow and blocks sending an inquiry for that room', async () => {
  const user = userEvent.setup();
  const nextDay = nextYear + '-06-16';
  openWorkspace('CLIENT', {
    '/venues': venues.map(room => ({ ...room, active: true })),
    '/venues/availability/calendar': ({ params }) => [date, nextDay].map(day => ({
      date: day, available: params.venueId !== 12, held: params.venueId === 12,
    })),
    '/venues/availability/reasons': [
      { venueId: 12, name: 'Room A', available: false, held: true, reasons: ['A live venue hold overlaps.'] },
      { venueId: 14, name: 'Room B', available: true },
    ],
  }, `/client/new-inquiry?preferredVenueId=12&date=${date}&endDate=${nextDay}`);

  assert.ok((await screen.findByRole('button', { name: `${date}, Venue held` })).classList.contains('bg-amber-200'));
  assert.ok(await screen.findByRole('button', { name: `${nextDay}, Venue held` }));
  const submit = screen.getByRole('button', { name: 'Send event request' });
  assert.equal(submit.disabled, true);
  assert.ok(screen.getByText("This room is held. Choose another room or select 'Ask AICC to suggest a venue'."));

  await user.selectOptions(screen.getByRole('combobox', { name: 'Preferred venue' }), '14');
  await screen.findByRole('button', { name: `${date}, Venue available` });
  assert.equal(submit.disabled, false);
});

test('a request without a chosen room can be sent when the remaining rooms are held', async () => {
  openWorkspace('CLIENT', {
    '/venues': venues.map(room => ({ ...room, active: true })),
    '/venues/availability/calendar': [{ date, available: false, held: true }],
    '/venues/availability/reasons': [
      { venueId: 12, name: 'Room A', available: false, held: true, reasons: ['A live venue hold overlaps.'] },
      { venueId: 14, name: 'Room B', available: false, held: false, reasons: ['Reserved.'] },
    ],
  }, `/client/new-inquiry?date=${date}`);

  assert.ok(await screen.findByText('Some rooms are held on these dates. You can still send your request, and a coordinator will suggest options.'));
  assert.equal(screen.getByRole('button', { name: 'Send event request' }).disabled, false);
});

test('a prefilled inquiry range can be changed on the calendar even when a date has no available venue', async () => {
  const user = userEvent.setup();
  const end = nextYear + '-06-16';
  const newStart = nextYear + '-06-18';
  const newEnd = nextYear + '-06-19';
  const writes = [];
  openWorkspace('CLIENT', {
    '/venues': venues.map(room => ({ ...room, active: true })),
    '/venues/availability/calendar': [newStart, newEnd].map(date => ({ date, available: false })),
    '/venues/availability/reasons': [{ venueId: 12, name: 'Room A', available: false, reasons: ['Reserved.'] }],
    '/vendors/service-categories': [],
    '/inquiries/42': { id: 42, status: 'INQUIRY_SUBMITTED' },
  }, `/client/new-inquiry?preferredVenueId=12&date=${date}&endDate=${end}&attendees=100&eventType=meeting&tableSetup=CLASSROOM`, config => {
    writes.push(JSON.parse(config.data));
    return { id: 42 };
  });
  const startInput = await screen.findByLabelText('Start date');
  const endInput = screen.getByLabelText('End date (optional)');
  assert.equal(startInput.value, date);
  assert.equal(endInput.value, end);
  await user.click(await screen.findByRole('button', { name: `${newStart}, Preferred venue unavailable` }));
  assert.equal(startInput.value, newStart);
  assert.equal(endInput.value, '');
  await user.click(screen.getByRole('button', { name: 'Choose end date' }));
  await user.click(screen.getByRole('button', { name: `${newEnd}, Preferred venue unavailable` }));
  assert.equal(endInput.value, newEnd);
  await user.type(screen.getByRole('textbox', { name: 'Event name' }), 'Demo meeting');
  await user.click(screen.getByRole('button', { name: 'Send event request' }));
  await waitFor(() => assert.equal(writes.length, 1));
  assert.equal(writes[0].eventDate, newStart);
  assert.equal(writes[0].endDate, newEnd);
  assert.equal(writes[0].preferredVenueId, 12);
});

test('client sees their preference against the offer and can clear both choices', async () => {
  const record = { ...inquiry, status:'PROPOSAL_SENT', preferredVenueId:14, preferredVenueName:'Room B', preferredVendorIds:[44], preferredVendorNames:{44:'Studio Light'} };
  const writes = [];
  const user = userEvent.setup();
  openWorkspace('CLIENT', {
    '/inquiries/17': record, '/inquiries/17/timeline':{},
    '/venues':venues.map(v => ({...v,active:true})),
    '/vendors/preference-options':[{id:44, serviceCategory:'av',companyName:'Studio Light'}],
  }, '/client/inquiries/17', config => { writes.push([config.url,JSON.parse(config.data)]); return {...record,preferredVenueId:null,preferredVendorIds:[]}; });
  assert.ok(await screen.findByText(/The proposal offers Room A/));
  await user.click(screen.getByText('Change venue and vendor preferences'));
  await user.selectOptions(await screen.findByRole('combobox',{name:'Preferred venue'}), '');
  await user.click(await screen.findByRole('checkbox',{name:'Studio Light'}));
  await user.click(screen.getByRole('button',{name:'Save preferences'}));
  assert.ok(await screen.findByText('Your preferences are saved.'));
  assert.deepEqual(writes,[['/inquiries/17/preferences',{preferredVenueId:null,preferredVendorIds:[]}]]);
});

test('a client can try another date for the same room and undo it without losing their event name', async () => {
  const user = userEvent.setup();
  const later = nextYear + '-06-18';
  const requests = [];
  openWorkspace('CLIENT', {
    '/venues':venues.map(v => ({...v,active:true})),
    '/venues/availability/reasons':[{venueId:12,name:'Room A',available:false,reasons:['Reserved.']}],
    '/vendors/service-categories':['av'],
  }, '/client/new-inquiry?preferredVenueId=12&date=' + date + '&attendees=100&eventType=meeting&tableSetup=THEATRE', config => {
    requests.push(JSON.parse(config.data));
    return {datesChecked:7,options:[{venueId:12,venueName:'Room A',eventDate:later,endDate:later,bookedFrom:nextYear+'-06-17',bookedThrough:nextYear+'-06-19',daysShift:3,capacity:300,tableSetup:'THEATRE'}]};
  });
  await user.type(await screen.findByRole('textbox',{name:'Event name'}),'Training week');
  await user.click(await screen.findByText('Find another room or nearby dates'));
  await user.click(screen.getByRole('checkbox',{name:'Only check Room A'}));
  await user.selectOptions(screen.getByRole('combobox',{name:/How flexible/}),'3');
  await user.click(screen.getByRole('button',{name:'Find booking options'}));
  await user.click(await screen.findByRole('button',{name:'Use this option in my request'}));
  assert.equal(requests[0].venueId,12);
  assert.equal(screen.getByLabelText('Start date').value,later);
  await user.click(screen.getByRole('button',{name:'Undo change'}));
  assert.equal(screen.getByLabelText('Start date').value,date);
  assert.equal(screen.getByRole('textbox',{name:'Event name'}).value,'Training week');
});

test('the coordinator prints a setup sheet with the requested table size and verified service status', async () => {
  const user = userEvent.setup();
  openWorkspace('COORDINATOR', {
    '/events/41':{id:41,name:'Forum dinner',status:'AWAITING_VENDORS',inquiryId:17,venue:'Room A',venueId:12,eventDate:date},
    '/events/41/categories':['av','security'],
    '/inquiries/17':{...inquiry,tableSetup:'BANQUET',requestedTableLayout:'BANQUET',requestedGuestsPerTable:8,expectedAttendees:98},
    '/assignments/event/41':[{id:65,serviceCategory:'av',status:'ACCEPTED',vendorName:'Forum sound'},{id:66,serviceCategory:'security',status:'PENDING'}],
    '/venues/12/bookings':[{eventId:41,status:'CONFIRMED',bookingDate:date}],
    '/checklists/event/41':[{id:91,itemName:'Set dining tables',ownerRole:'COORDINATOR',isComplete:false}],
  }, '/coordinator/events/41');
  await user.click(await screen.findByRole('button',{name:'Event setup sheet'}));
  const dialog = screen.getByRole('dialog',{name:'Event setup sheet'});
  assert.ok(within(dialog).getByText(/6 tables of 7 and 7 tables of 8/));
  assert.ok(within(dialog).getByText(/Forum sound · Accepted/));
  assert.ok(within(dialog).getByText('Awaiting vendor response'));
  let content;
  const originalPrint = window.print;
  window.print = () => {
    content = document.querySelector('body > .setup-print').textContent;
    window.dispatchEvent(new window.Event('afterprint'));
  };
  try { await user.click(within(dialog).getByRole('button',{name:'Print sheet'})); }
  finally { window.print = originalPrint; }
  assert.match(content,/Set dining tables/);
  assert.equal(document.querySelector('.setup-print'),null);
});

test('switching between inquiry sections preserves the unsent proposal edits', async () => {
  const user = userEvent.setup();
  render(h(MemoryRouter, { initialEntries: ['/coordinator/inquiries/17'] }, h(ToastProvider, null, h(AppProvider, null, h(Routes, null, h(Route, { path: '/coordinator/inquiries/:id', element: h(InquiryDetail) }))))));
  await user.click(await screen.findByRole('tab', { name: 'Proposal & versions' }));
  const input = screen.getByRole('textbox', { name: 'Event name' });
  await user.clear(input);
  await user.type(input, 'Updated event name');
  await user.click(screen.getByRole('tab', { name: 'Client requirements' }));
  await user.click(screen.getByRole('tab', { name: 'Proposal & versions' }));
  assert.equal(screen.getByRole('textbox', { name: 'Event name' }).value, 'Updated event name');
  assert.equal(sent.length, 0);
});

test('a coordinator resumes an autofilled draft after a send conflict and can discard it', async () => {
  const user = userEvent.setup();
  const request = { ...inquiry, proposal: null, status: 'INQUIRY_SUBMITTED', preferredVenueId: 12,
    preferredVendorIds: [51], preferredVendorNames: { 51: 'Forum Sound' } };
  const path = '/coordinator/inquiries/17?section=proposal';
  const fixtures = { '/inquiries/17': request, '/venues/available': venues,
    '/vendors/service-categories': ['av'], '/vendors/preference-options': [{ id: 51, companyName: 'Forum Sound', serviceCategory: 'av' }] };
  const conflict = 'Review the vendor shortlist before sending. Forum Sound has a booked date during the event.';
  let attempted;
  openWorkspace('COORDINATOR', fixtures, path, config => {
    attempted = JSON.parse(config.data);
    throw Object.assign(new Error(conflict), { response: { status: 409, data: { message: conflict } } });
  });
  await screen.findByRole('button', { name: 'Selected' });
  const preference = screen.getByText('Client’s preferred venue').parentElement;
  assert.ok(within(preference).getByText('Room A'));
  assert.ok(within(preference).getByText('Selected for this proposal.'));
  await user.type(screen.getByLabelText('Quoted total in ETB'), '7200');
  await user.type(screen.getByLabelText('Terms for the client'), 'Agreed revised terms');
  await user.click(screen.getByRole('button', { name: 'Continue' }));
  await screen.findByRole('button', { name: 'Remove Forum Sound' });
  await user.click(screen.getByRole('button', { name: 'Continue' }));
  await user.click(screen.getByRole('button', { name: 'Send proposal' }));
  await screen.findByText(conflict, { selector: '.composer-error' });
  assert.equal(attempted.venueId, 12);
  assert.deepEqual(attempted.vendorShortlist, { av: [51] });

  cleanup();
  openWorkspace('COORDINATOR', fixtures, path);
  await screen.findByText(/Draft saved/);
  assert.equal(screen.getByLabelText('Quoted total in ETB').value, '7200');
  assert.equal(screen.getByLabelText('Terms for the client').value, 'Agreed revised terms');
  await user.click(screen.getByRole('button', { name: 'Close', exact: true }));
  await user.click(within(await screen.findByRole('dialog')).getByRole('button', { name: 'Discard edits' }));
  await user.click(screen.getByRole('tab', { name: 'Proposal & versions' }));
  assert.equal(screen.getByLabelText('Quoted total in ETB').value, '');
});

test('the room picker keeps an unavailable client preference visible after choosing another room', async () => {
  const user = userEvent.setup();
  const request = { ...inquiry, proposal: null, status: 'INQUIRY_SUBMITTED', preferredVenueId: '12', preferredVenueName: 'Room A' };
  openWorkspace('COORDINATOR', { '/inquiries/17': request, '/venues/available': [venues[1]],
    '/vendors/service-categories': ['av'] }, '/coordinator/inquiries/17?section=proposal');
  await user.click(await screen.findByRole('button', { name: 'Use this room' }));
  const preference = screen.getByText('Client’s preferred venue').parentElement;
  assert.ok(within(preference).getByText('Room A'));
  assert.ok(within(preference).getByText(/Unavailable for this plan/));
  assert.equal(screen.queryByRole('button', { name: 'Use preferred venue' }), null);
  assert.ok(screen.getByRole('button', { name: 'Selected' }));
});

test('booking checks show conflicts and recorded rankings without promising a booking or a response time', async () => {
  const user = userEvent.setup();
  render(h(BookingChecks, { onCancel() {}, preview: {
    eventType: 'meeting', eventDate: date, expectedAttendees: 100,
    venue: { venueName: 'Room A', available: false, message: 'A live hold covers these dates.', capacity: 300 },
    categories: [{ category: 'av', candidates: [{ vendorId: 51, companyName: 'AV candidate', rank: 1, score: .85, qualityScore: .9, workloadScore: .8, rotationScore: .8, currentLoad: 2 }] }],
    timelineEstimate: 'Confirmed within 5 days',
  } }));
  assert.ok(screen.getByText(/Resolve the conflict and agree any revised terms/));
  assert.equal(screen.queryByText('Confirmed within 5 days'), null);
  await user.click(screen.getByText('Audiovisual', { selector: 'strong' }));
  assert.ok(screen.getByText('85%'));
  assert.ok(screen.getByText(/This is a/));
  assert.equal(sent.length, 0);
});

test('a coordinator claims a request at the booking desk and opens its proposal editor', async () => {
  const user = userEvent.setup();
  const request = { ...inquiry, proposal: null, status: 'INQUIRY_SUBMITTED' };
  const owner = { id: 4, name: 'Demo user', active: true };
  const writes = [];
  openWorkspace('COORDINATOR', { '/inquiries': [request], '/inquiries/17':request }, undefined, config => {
    writes.push(config.url);
    assert.equal(config.url, '/inquiries/17/coordinator/claim');
    request.coordinator = owner;
    return { coordinator: owner };
  });
  const selected = within(await screen.findByRole('article', { name:'Selected booking' }));
  await user.click(selected.getByRole('button', {name:'Claim this work'}));
  assert.deepEqual(writes, ['/inquiries/17/coordinator/claim']);
  await user.click(await screen.findByRole('link', {name:'Prepare proposal'}));
  await waitFor(() => assert.equal(screen.getByRole('tab', {name:'Proposal & versions'}).getAttribute('aria-selected'), 'true'));
});

test('the booking desk shows the actual receipt decision and keeps other coordinators’ work read-only', async () => {
  const user = userEvent.setup();
  const mine = { ...inquiry, status:'PROPOSAL_ACCEPTED', coordinator:{id:4,name:'Demo user'} };
  const other = { ...inquiry, id:21, eventName:'Expo', status:'INQUIRY_SUBMITTED', coordinator:{id:8,name:'Other lead'} };
  openWorkspace('COORDINATOR', { '/inquiries':[mine, other],
    '/inquiries/17/booking-agreement':{state:'AWAITING_REVIEW', terms:{venue:'Room A', totalEtb:6000, bookedFrom:date, bookedThrough:date}} });
  assert.ok(await screen.findByRole('heading', {name:'Payment receipt is ready for your review'}));
  assert.equal(screen.getByRole('link', {name:'Review payment receipt'}).getAttribute('href'), '/coordinator/inquiries/17?section=agreement');
  await user.selectOptions(screen.getByLabelText('Ownership'), 'all');
  await user.type(screen.getByLabelText('Search booking requests'), 'Expo');
  assert.ok(await screen.findByRole('heading', {name:'Other lead is handling this request'}));
  assert.equal(screen.queryByRole('button', {name:'Claim this work'}), null);
});

test('the handling coordinator can open the proposal editor from a signed contract', async () => {
  const user = userEvent.setup();
  openWorkspace('COORDINATOR', {
    '/inquiries/17': { ...inquiry, status: 'PROPOSAL_ACCEPTED', coordinator: { id: 4, name: 'Demo user' } },
    '/inquiries/17/booking-agreement': {
      state: 'AWAITING_REVIEW', canManage: true, coordinatorSignedAt: date, clientSignedAt: date,
      receiptUploadedAt: date, terms: { eventName: 'Forum', venue: 'Room A', totalEtb: 6000 },
    },
  }, '/coordinator/inquiries/17?section=agreement');

  const contract = await screen.findByRole('region', { name: 'Booking contract' });
  const revise = await within(contract).findByRole('button', { name: 'Draft revision' });
  const note = document.getElementById(revise.getAttribute('aria-describedby'));
  assert.match(note.textContent, /release.*venue hold/);
  assert.match(note.textContent, /receipt stays with the previous agreement/);
  await user.click(revise);
  assert.equal(window.location.search, '?section=proposal');
  const editor = screen.getByRole('tabpanel', { name: 'Proposal & versions' });
  assert.ok(within(editor).getByRole('heading', { name: 'Shape the next proposal.' }));
  assert.equal(within(editor).getByRole('textbox', { name: 'Event name' }).value, 'Forum');
});

test('a competing claim refreshes the desk with the winning owner', async () => {
  const user = userEvent.setup();
  const request = { ...inquiry, status:'INQUIRY_SUBMITTED', proposal:null };
  openWorkspace('COORDINATOR', { '/inquiries':[request] }, undefined, config => {
    assert.equal(config.url, '/inquiries/17/coordinator/claim');
    request.coordinator = {id:9, name:'Other lead'};
    throw Object.assign(new Error('Already claimed'), {response:{status:409}});
  });
  await user.click(await screen.findByRole('button', {name:'Claim this work'}));
  assert.ok(await screen.findByText(/assignment for Forum changed/));
  await user.selectOptions(screen.getByLabelText('Ownership'), 'all');
  assert.ok(await screen.findByRole('heading', {name:'Other lead is handling this request'}));
  assert.equal(screen.queryByRole('button', {name:'Claim this work'}), null);
});

test('visitors compare published room capacities and filter organizer resources before signing in', async () => {
  const user = userEvent.setup();
  window.history.replaceState({}, '', '/');
  render(h(App));
  await user.selectOptions(await screen.findByLabelText('Explore a room'), '4');
  await user.click(within(screen.getByRole('group', { name: 'Compare room layouts' })).getByRole('button', { name: 'Classroom' }));
  assert.ok(screen.getByText('132', { selector: '.atlas-drawing strong' }));
  await user.click(screen.getByText('Meeting room size and seat capacity'));
  const table = within(screen.getByRole('region', { name: 'Published room capacity table' }));
  assert.equal(table.getAllByRole('row').length, 12);
  const combined = within(table.getByRole('row', { name: /^Meeting Room 02 - 07/ }));
  assert.deepEqual(combined.getAllByRole('cell').map(cell => Number(cell.textContent.replace(/,/g, ''))),
    [2187, 123, 2200, 1000, 1500, 1050]);
  assert.equal(screen.queryByRole('option', { name: 'Meeting Room 02 - 07' }), null);
  await user.click(screen.getByRole('button', { name: 'Exhibitors' }));
  assert.ok(screen.getByRole('link', { name: /Read the exhibitor manual/ }));
  assert.equal(screen.queryByRole('link', { name: /Read the summit guide/ }), null);
});

test('a visitor applies a meeting brief and sees the three-day venue window', async () => {
  const user = userEvent.setup();
  window.history.replaceState({}, '', '/');
  render(h(App));
  await user.click(screen.getByRole('link',{name:/Use this event format/}));
  assert.equal(screen.getByLabelText('Event type').value,'meeting');
  await user.type(screen.getByLabelText('Start date (optional)'),date);
  await screen.findByText(/Estimated venue window:.*3 days/);
});

test('coordinator page search opens competing proposals from another workspace view', async () => {
  const user = userEvent.setup();
  openWorkspace('COORDINATOR', {});
  await user.type(await screen.findByRole('searchbox',{name:'Find a page'}),'competing');
  await user.click(screen.getByRole('link',{name:/Compare competing proposals/}));
  assert.equal(window.location.search,'?view=overlaps');
  assert.equal(screen.getByRole('tab',{name:'Competing requests'}).getAttribute('aria-selected'),'true');
});

test('the public planner recovers a room shortfall and transfers the fitting plan', async () => {
  const user = userEvent.setup();
  window.history.replaceState({}, '', '/');
  render(h(App));
  await user.selectOptions(await screen.findByLabelText('Explore a room'),'4');
  await user.click(screen.getByRole('button',{name:'Classroom'}));
  await user.type(screen.getByLabelText('How many guests are coming?'),'140');
  assert.ok(screen.getByText('8 seats short'));
  assert.ok(screen.getByRole('button',{name:'Try theatre'}));
  await user.click(screen.getByRole('button',{name:/View smallest fit · Meeting Room 05/}));
  assert.ok(screen.getByText('60 seats to spare'));
  await user.click(screen.getByRole('link',{name:/Plan with this layout/}));
  assert.equal(screen.getByLabelText('Expected attendees').value,'140');
  assert.equal(screen.getByLabelText('Seating setup').value,'CLASSROOM');
});

test('an unresolved vendor service surfaces ahead of the booking desk and opens the affected event', async () => {
  openWorkspace('COORDINATOR', {
    '/coordinator/action-required': {openAssignments:[{id:8,eventId:41,eventName:'Education Summit',serviceCategory:'Photography'}]},
    '/inquiries':[{...inquiry,status:'INQUIRY_SUBMITTED'}],
  });
  const decision = within(await screen.findByRole('region',{name:'Service needing coordinator action'}));
  assert.ok(decision.getByText('Education Summit'));
  assert.ok(decision.getByText('Photography offer unclaimed'));
  assert.equal(decision.getByRole('link',{name:'Review service offers'}).getAttribute('href'),'/coordinator/events/41?tab=vendors');
});

test('a failed follow-up source does not show a clear queue', async () => {
  openWorkspace('COORDINATOR', {
    '/coordinator/action-required': new Error('Unavailable'),
    '/assignments/open': new Error('Unavailable'),
  }, '/coordinator/dashboard?view=work');
  assert.ok(await screen.findByRole('heading',{name:'Work is temporarily unavailable'}));
  assert.equal(screen.queryByText('No work waiting in this queue'),null);
});

const receiptContract = {
  state:'AWAITING_RECEIPT', client:true, canManage:false,
  terms:{proposalNumber:'P-17', eventName:'Forum', totalEtb:6000, eventDate:date, endDate:date, venue:'Room A', services:[]},
};
const mountAgreement = () => render(h(MemoryRouter, null, h(BookingAgreement, { inquiryId:17 })));
const submitReceipt = () => {
  const button = screen.getByRole('button', {name:'Submit receipt'});
  assert.equal(button.disabled, false);
  assert.equal(screen.getByLabelText(/Upload proof of payment/).files.length, 1);
  assert.equal(screen.getByRole('combobox', {name:'Bank or payment platform'}).checkValidity(), true);
  // jsdom reports valueMissing for synthetic file lists even after userEvent.upload.
  fireEvent.submit(button.closest('form'));
};

test('reusing a signing name still requires consent, and a different name is saved only by choice', async () => {
  const user = userEvent.setup();
  const writes = [];
  let contract = { ...receiptContract, state: 'AWAITING_SIGNATURES', revision: 'current-terms', savedSigningName: 'Demo Signer' };
  api.defaults.adapter = async config => {
    if (config.method === 'post') {
      writes.push(JSON.parse(config.data));
      contract = { ...contract, clientSignedAt: '2027-01-01T09:30:00Z', clientSignature: writes[0].name };
    }
    return { data: contract, status: 200, headers: {}, config };
  };
  mountAgreement();
  await user.click(await screen.findByRole('button', { name: 'Use saved signing name' }));
  const name = screen.getByRole('textbox', { name: 'Full name to sign' });
  const consent = screen.getByRole('checkbox', { name: /I agree to these terms/ });
  const submit = screen.getByRole('button', { name: 'Sign contract' });
  assert.equal(name.value, 'Demo Signer');
  assert.equal(submit.disabled, true);
  assert.equal(writes.length, 0);
  await user.click(consent);
  await user.type(name, ' Jr');
  assert.equal(consent.checked, false);
  assert.equal(submit.disabled, true);
  const remember = screen.getByRole('checkbox', { name: /Save this signing name/ });
  assert.equal(remember.checked, false);
  await user.click(remember);
  await user.click(consent);
  await user.click(submit);
  await waitFor(() => assert.equal(writes.length, 1));
  assert.deepEqual(writes[0], { name: 'Demo Signer Jr', revision: 'current-terms', consent: true, rememberName: true });
});

test('a saved signature must be selected and consented to for a new agreement', async () => {
  const user = userEvent.setup();
  const savedImage = 'c2lnbmF0dXJl';
  const writes = [];
  let contract = { ...receiptContract, state: 'AWAITING_SIGNATURES', revision: 'new-terms', savedSignatureImage: savedImage };
  api.defaults.adapter = async config => {
    if (config.method === 'post') {
      const signature = JSON.parse(config.data);
      writes.push(signature);
      contract = { ...contract, clientSignedAt: '2027-01-01T09:30:00Z', clientSignature: signature.name, clientSignatureImage: signature.image };
    }
    return { data: contract, status: 200, headers: {}, config };
  };
  mountAgreement();
  const saved = await screen.findByRole('button', { name: 'Use saved signature' });
  await user.type(screen.getByRole('textbox', { name: 'Full name to sign' }), 'Demo Signer');
  await user.click(screen.getByRole('checkbox', { name: /I agree to these terms/ }));
  await user.click(saved);
  assert.ok(screen.getByAltText('Extracted signature preview'));
  const submit = screen.getByRole('button', { name: 'Sign contract' });
  assert.equal(submit.disabled, true);
  const consent = screen.getByRole('checkbox', { name: /intend this image to be my signature/ });
  assert.equal(consent.checked, false);
  await user.click(consent);
  await user.click(submit);
  assert.ok(await screen.findByAltText('Client handwritten signature'));
  assert.deepEqual(writes, [{
    name: 'Demo Signer', consent: true, rememberName: false, image: savedImage, rememberImage: false, revision: 'new-terms',
  }]);
});

test('a date change after booking shows what changed and needs consent before signing the update', async () => {
  const user = userEvent.setup();
  const writes = [];
  const booked = { ...receiptContract, state: 'BOOKED', clientSignedAt: '2027-01-01T09:30:00Z', clientSignature: 'Demo Signer' };
  const before = { ...receiptContract.terms, eventDate: '2027-01-21', endDate: '2027-01-21', bookedFrom: '2027-01-20', bookedThrough: '2027-01-22' };
  let update = {
    id: 5, number: 1, changeType: 'DATE', state: 'AWAITING_SIGNATURES', canSign: true, revision: 'updated-terms',
    previousTerms: before,
    terms: { ...before, eventDate: '2027-01-28', endDate: '2027-01-28', bookedFrom: '2027-01-27', bookedThrough: '2027-01-29' },
  };
  api.defaults.adapter = async config => {
    if (config.method === 'post') {
      writes.push([config.url, JSON.parse(config.data)]);
      update = { ...update, canSign: false, clientSignature: 'Demo Signer', clientSignedAt: '2027-01-10T09:30:00Z' };
      return { data: update, status: 200, headers: {}, config };
    }
    return { data: config.url.endsWith('/amendments') ? [update] : booked, status: 200, headers: {}, config };
  };
  mountAgreement();
  const change = within(await screen.findByRole('article', { name: 'Update 1' }));
  assert.ok(change.getByText('Event dates:'));
  assert.ok(change.getByText('Waiting for both signatures'));
  assert.equal(change.queryByText('Venue:'), null);
  await user.type(change.getByRole('textbox', { name: 'Full name to sign' }), 'Demo Signer');
  const submit = change.getByRole('button', { name: 'Sign updated agreement' });
  assert.equal(submit.disabled, true);
  await user.click(change.getByRole('checkbox', { name: /I agree to these terms/ }));
  await user.click(submit);
  assert.ok(await screen.findByText('You signed. Your coordinator still needs to sign.'));
  assert.deepEqual(writes, [['/inquiries/17/booking-agreement/amendments/5/signature',
    { name: 'Demo Signer', consent: true, rememberName: false, revision: 'updated-terms' }]]);
});

test('receipt upload requires a source and carries it into the saved client and coordinator views', async () => {
  const user = userEvent.setup();
  let saved = { ...receiptContract };
  const uploads = [];
  api.defaults.adapter = async config => {
    if (config.method === 'post') {
      uploads.push(config.data);
      saved = { ...saved, state:'AWAITING_REVIEW', receiptUploadedAt:'2027-01-01T09:30:00Z', receiptSource:config.data.get('receiptSource') };
    }
    return { data:saved, status:200, headers:{}, config };
  };
  mountAgreement();
  const source = await screen.findByRole('combobox', {name:'Bank or payment platform'});
  assert.equal(source.required, true);
  assert.equal(source.value, '');
  assert.ok(within(source).getByRole('option', {name:'Commercial Bank of Ethiopia (CBE)'}));
  assert.ok(within(source).getByRole('option', {name:'Other'}));
  await user.upload(screen.getByLabelText(/Upload proof of payment/), new window.File(['%PDF-1.4 fixture'], 'receipt.pdf', {type:'application/pdf'}));
  assert.equal(screen.getByRole('button', {name:'Submit receipt'}).disabled, true);
  await user.click(screen.getByRole('button', {name:'Submit receipt'}));
  assert.equal(uploads.length, 0);
  await user.selectOptions(source, 'telebirr');
  submitReceipt();
  await screen.findByText('telebirr', {selector:'strong'});
  assert.equal(uploads.length, 1);
  assert.equal(uploads[0].get('receiptSource'), 'telebirr');
  assert.equal(uploads[0].get('receipt').name, 'receipt.pdf');
  assert.equal(screen.queryByRole('combobox'), null);
  cleanup();
  saved = { ...saved, client:false, canManage:true };
  mountAgreement();
  assert.ok(await screen.findByText('telebirr', {selector:'strong'}));
  assert.ok(screen.getByRole('button', {name:'Download receipt'}));
  assert.equal(screen.getByRole('button', {name:'Verify payment and book venue'}).disabled, true);
});

test('receipt replacement keeps the selected source after failure and enforces the existing file size limit', async () => {
  const user = userEvent.setup();
  let saved = {...receiptContract, state:'RECEIPT_REJECTED', receiptUploadedAt:'2027-01-01T09:30:00Z', receiptSource:'Dashen Bank', rejectionReason:'Amount not visible'};
  let attempts = 0;
  api.defaults.adapter = async config => {
    if (config.method === 'post') {
      attempts++;
      if (attempts === 1) throw {response:{data:{message:'Upload failed. Try again.'}}};
      assert.equal(config.data.get('receiptSource'), 'Other');
      saved = {...saved, state:'AWAITING_REVIEW', receiptSource:'Other', rejectionReason:null};
    }
    return {data:saved, status:200, headers:{}, config};
  };
  mountAgreement();
  const source = await screen.findByRole('combobox', {name:'Bank or payment platform'});
  assert.ok(screen.getByText('Dashen Bank', {selector:'strong'}));
  await user.selectOptions(source, 'Other');
  const fileInput = screen.getByLabelText(/Upload proof of payment/);
  await user.upload(fileInput, new window.File([new Uint8Array(5 * 1024 * 1024 + 1)], 'large.pdf', {type:'application/pdf'}));
  submitReceipt();
  assert.match(screen.getByRole('alert').textContent, /5 MB or smaller/);
  assert.equal(attempts, 0);
  await user.upload(fileInput, new window.File(['%PDF-1.4 fixture'], 'replacement.pdf', {type:'application/pdf'}));
  submitReceipt();
  await screen.findByRole('alert');
  assert.match(screen.getByRole('alert').textContent, /Upload failed/);
  assert.equal(source.value, 'Other');
  submitReceipt();
  assert.ok(await screen.findByText('Other', {selector:'strong'}));
  assert.equal(attempts, 2);
  assert.equal(screen.queryByText(/Receipt returned/), null);
});

test('booked agreements display saved receipt sources and older receipts show Not specified', async () => {
  for (const receiptSource of ['M-PESA', null]) {
    api.defaults.adapter = async config => ({data:{...receiptContract, state:'BOOKED', client:false, canManage:true,
      receiptUploadedAt:'2027-01-01T09:30:00Z', receiptSource}, status:200, headers:{}, config});
    mountAgreement();
    assert.ok(await screen.findByText(receiptSource || 'Not specified', {selector:'strong'}));
    assert.equal(screen.queryByRole('combobox'), null);
    assert.ok(screen.getByRole('button', {name:'Download receipt'}));
    cleanup();
  }
});

test('a client can keep or close an unreplied inquiry and sees the terminal result', async () => {
  const user = userEvent.setup();
  const submitted = { ...inquiry, clientId: 4, status: 'INQUIRY_SUBMITTED', proposal: null };
  const writes = [];
  openWorkspace('CLIENT', {
    '/inquiries/17': submitted,
    '/inquiries/17/timeline': {},
    '/inquiries/17/availability-watch': { status: 'NOT_ELIGIBLE' },
    '/venues': venues.map(room => ({ ...room, active: true })),
    '/vendors/preference-options': [],
  }, '/client/inquiries/17', config => {
    writes.push([config.method, config.url, config.params]);
    return { ...submitted, status: 'CLOSED' };
  });
  await user.click(await screen.findByRole('button', { name: 'Close inquiry' }));
  let dialog = await screen.findByRole('dialog');
  await user.click(within(dialog).getByRole('button', { name: 'Keep inquiry' }));
  assert.equal(writes.length, 0);
  assert.ok(screen.getByRole('button', { name: 'Close inquiry' }));
  await user.click(screen.getByRole('button', { name: 'Close inquiry' }));
  dialog = await screen.findByRole('dialog');
  await user.click(within(dialog).getByRole('button', { name: 'Close inquiry' }));
  await waitFor(() => assert.equal(writes.length, 1));
  assert.deepEqual(writes[0], ['patch', '/inquiries/17/status', { status: 'CLOSED' }]);
  assert.ok(await screen.findByRole('heading', { name: 'Request closed' }));
  assert.ok(screen.getByText(/Your inquiry is closed/));
  assert.equal(screen.queryByRole('button', { name: 'Close inquiry' }), null);
  assert.equal(screen.queryByText('Change venue and vendor preferences'), null);
  assert.equal(screen.queryByRole('region', { name: 'Availability waiting list' }), null);
});

test('closing is not offered to a client after a proposal is sent or the inquiry is closed', async () => {
  for (const status of ['PROPOSAL_SENT', 'CLOSED']) {
    openWorkspace('CLIENT', {
      '/inquiries/17': { ...inquiry, clientId: 4, status },
      '/inquiries/17/timeline': {},
      '/inquiries/17/availability-watch': { status: 'CLOSED' },
      '/venues': venues.map(room => ({ ...room, active: true })),
      '/vendors/preference-options': [],
    }, '/client/inquiries/17');
    await screen.findByText(status === 'PROPOSAL_SENT' ? 'Your response is needed' : 'Request closed');
    assert.equal(screen.queryByRole('button', { name: 'Close inquiry' }), null);
    cleanup();
  }
});

test('the assigned coordinator can close an inquiry after confirming the terminal notice', async () => {
  const user = userEvent.setup();
  const request = { ...inquiry, proposal: null, status: 'INQUIRY_SUBMITTED', coordinator: { id: 4, name: 'Demo user', active: true } };
  const writes = [];
  openWorkspace('COORDINATOR', {
    '/inquiries/17': request,
    '/venues/available': [venues[1]],
    '/vendors/service-categories': ['av'],
    '/inquiries/17/coordinator': { version: 1, coordinator: request.coordinator, history: [] },
  }, '/coordinator/inquiries/17?section=request', config => {
    writes.push([config.method, config.url, config.params]);
    return { ...request, status: 'CLOSED' };
  });
  await user.click(await screen.findByRole('button', { name: 'Close inquiry' }));
  const dialog = await screen.findByRole('dialog');
  assert.match(dialog.textContent, /cannot be reopened/);
  await user.click(within(dialog).getByRole('button', { name: 'Close inquiry' }));
  await waitFor(() => assert.equal(writes.length, 1));
  assert.deepEqual(writes[0], ['patch', '/inquiries/17/status', { status: 'CLOSED' }]);
  assert.ok(await screen.findByRole('heading', { name: 'This request has ended' }));
  assert.equal(screen.queryByRole('button', { name: 'Close inquiry' }), null);
  assert.equal(screen.queryByRole('button', { name: 'Edit requirements' }), null);
  assert.equal(screen.queryByRole('button', { name: 'Prepare proposal' }), null);
});

test('another coordinator can review but not close someone else\'s inquiry', async () => {
  const request = { ...inquiry, proposal: null, status: 'INQUIRY_SUBMITTED', coordinator: { id: 8, name: 'Other lead', active: true } };
  openWorkspace('COORDINATOR', {
    '/inquiries/17': request,
    '/venues/available': [venues[1]],
    '/vendors/service-categories': ['av'],
    '/inquiries/17/coordinator': { version: 1, coordinator: request.coordinator, history: [] },
  }, '/coordinator/inquiries/17?section=request');
  assert.ok(await screen.findByText(/Other lead is handling this request/));
  assert.equal(screen.queryByRole('button', { name: 'Close inquiry' }), null);
});

test('a failed close keeps the inquiry open and shows the server message', async () => {
  const user = userEvent.setup();
  const request = { ...inquiry, proposal: null, status: 'INQUIRY_SUBMITTED', coordinator: { id: 4, name: 'Demo user', active: true } };
  const message = 'The inquiry changed before it could be closed.';
  openWorkspace('COORDINATOR', {
    '/inquiries/17': request,
    '/venues/available': [venues[1]],
    '/vendors/service-categories': ['av'],
    '/inquiries/17/coordinator': { version: 1, coordinator: request.coordinator, history: [] },
  }, '/coordinator/inquiries/17?section=request', () => {
    throw Object.assign(new Error(message), { response: { status: 409, data: { message } } });
  });
  await user.click(await screen.findByRole('button', { name: 'Close inquiry' }));
  await user.click(within(await screen.findByRole('dialog')).getByRole('button', { name: 'Close inquiry' }));
  assert.ok(await screen.findByRole('alert'));
  assert.match(screen.getByRole('alert').textContent, /changed before it could be closed/);
  assert.ok(screen.getByRole('button', { name: 'Close inquiry' }));
  assert.equal(screen.queryByRole('dialog'), null);
});
