#!/usr/bin/env node
// Baseline security checks for the AICC backend (and optionally the frontend).
//
// Run it only against your own local stack or your own deployment:
//   node scripts/security-check.mjs
//   AICC_API_BASE=https://your-api.onrender.com AICC_FRONTEND=https://your-site.vercel.app node scripts/security-check.mjs
//
// Optional settings:
//   AICC_API_BASE          backend origin, default http://localhost:8080
//   AICC_FRONTEND          frontend origin; its response headers are checked when set
//   AICC_CLIENT_USER       existing client account, default test_client1
//   AICC_CLIENT_PASSWORD   its password, default Test@1234 (the V46 local test account)
//   AICC_CLIENT_B_USER / AICC_CLIENT_B_PASSWORD
//                          a second client to use when self-registration is closed (defense profile)
//
// Against a local stack the script registers one throwaway client account per run.
// Exit code is 1 when any check fails.

import { createHmac, randomBytes } from 'node:crypto';

const BASE = (process.env.AICC_API_BASE || 'http://localhost:8080').replace(/\/$/, '');
const API = `${BASE}/api/v1`;
const FRONTEND = (process.env.AICC_FRONTEND || '').replace(/\/$/, '');
const CLIENT_USER = process.env.AICC_CLIENT_USER || 'test_client1';
const CLIENT_PASSWORD = process.env.AICC_CLIENT_PASSWORD || 'Test@1234';
const HOST = new URL(BASE).hostname;
const DEPLOYED = !['localhost', '127.0.0.1', '::1', '[::1]'].includes(HOST);
const HTTPS = BASE.startsWith('https://');

// The fallback signing key in application.properties. A deployment must never accept tokens signed with it.
const DEFAULT_JWT_SECRET = 'MySuperSecretKeyForJWTThatIsLongEnoughForHS256Algorithm';

// Accounts that Flyway migrations create with passwords written in the repository.
const SEEDED_ACCOUNTS = [
  ['admin', 'Admin@123'], ['coordinator', 'Admin@123'], ['vendor_1', 'Admin@123'],
  ['test_admin', 'Test@1234'], ['test_coordinator', 'Test@1234'], ['test_client1', 'Test@1234'],
];

const tty = process.stdout.isTTY;
const paint = (code) => (s) => (tty ? `\x1b[${code}m${s}\x1b[0m` : s);
const color = { red: paint(31), green: paint(32), yellow: paint(33), cyan: paint(36), dim: paint(2), bold: paint(1) };
const MARK = { PASS: color.green('PASS'), WARN: color.yellow('WARN'), FAIL: color.red('FAIL'), SKIP: color.dim('SKIP'), INFO: color.cyan('INFO') };
const tally = { PASS: 0, WARN: 0, FAIL: 0, SKIP: 0, INFO: 0 };

function report(level, name, detail = '') {
  tally[level]++;
  console.log(`  ${MARK[level]}  ${name}${detail ? color.dim(`  ${detail}`) : ''}`);
}
function section(title) { console.log(`\n${color.bold(title)}`); }

async function request(method, url, { token, body, raw, headers = {} } = {}) {
  const h = { ...headers };
  if (token) h.Authorization = `Bearer ${token}`;
  let payload;
  if (raw !== undefined) { payload = raw; h['Content-Type'] ??= 'application/json'; }
  else if (body !== undefined) { payload = JSON.stringify(body); h['Content-Type'] = 'application/json'; }
  try {
    const res = await fetch(url.startsWith('http') ? url : `${API}${url}`, { method, headers: h, body: payload, redirect: 'manual' });
    const text = await res.text();
    let data = text;
    try { data = JSON.parse(text); } catch { /* plain text body */ }
    return { status: res.status, headers: res.headers, data, text };
  } catch (err) {
    return { status: 0, headers: new Headers(), data: null, text: String(err.cause?.code || err.message) };
  }
}

const b64url = (value) => Buffer.from(typeof value === 'string' ? value : JSON.stringify(value)).toString('base64url');
function sign(alg, payload, secret) {
  const unsigned = `${b64url({ alg })}.${b64url(payload)}`;
  const hash = { HS256: 'sha256', HS384: 'sha384', HS512: 'sha512' }[alg];
  return `${unsigned}.${createHmac(hash, Buffer.from(secret, 'utf8')).update(unsigned).digest('base64url')}`;
}
function claims(token) {
  try { return JSON.parse(Buffer.from(token.split('.')[1], 'base64url').toString()); } catch { return null; }
}
const denied = (status) => status === 401 || status === 403;

async function login(username, password) {
  const res = await request('POST', `${BASE}/api/auth/login`, { body: { username, password } });
  if (res.status !== 200 || !res.data?.accessToken) return null;
  return { token: res.data.accessToken, id: res.data.user?.id, username };
}

console.log(color.bold(`AICC security baseline: ${BASE}`) + color.dim(DEPLOYED ? '  (deployed target)' : '  (local target)'));

const probe = await request('GET', '/vendors/service-categories');
if (probe.status === 0) {
  console.log(color.red(`\nCannot reach ${BASE} (${probe.text}). Start the backend or set AICC_API_BASE.`));
  process.exit(1);
}

// 1. Public surface ---------------------------------------------------------------
section('1. Public surface');

{
  const health = await request('GET', `${BASE}/actuator/health`);
  if (health.status === 200 && /"(components|details)"/.test(health.text)) {
    report(DEPLOYED ? 'WARN' : 'INFO', 'Health endpoint shows component details', 'set management.endpoint.health.show-details=never outside local');
  } else report('PASS', 'Health endpoint shows no internal details', `status ${health.status}`);
}

{
  const docs = await request('GET', `${BASE}/v3/api-docs`);
  if (docs.status === 200) report(DEPLOYED ? 'WARN' : 'INFO', 'API documentation is public', 'the defense profile closes /v3/api-docs and /swagger-ui');
  else report('PASS', 'API documentation is not public', `status ${docs.status}`);
}

{
  const broken = await request('POST', `${BASE}/api/auth/login`, { raw: '{"username": "x", "password": ' });
  const leak = /exception|\bat (com|org|java)\.|sqlstate|hibernate|org\.springframework|stack ?trace/i.test(broken.text);
  if (leak) report('FAIL', 'Malformed JSON response leaks internals', broken.text.slice(0, 120));
  else report('PASS', 'Malformed JSON gets a plain error', `status ${broken.status}`);
}

{
  const evil = 'https://evil.example';
  const preflight = await request('OPTIONS', '/users/me', {
    headers: { Origin: evil, 'Access-Control-Request-Method': 'GET', 'Access-Control-Request-Headers': 'authorization' },
  });
  const simple = await request('GET', '/vendors/service-categories', { headers: { Origin: evil } });
  const allowed = [preflight, simple].map((r) => r.headers.get('access-control-allow-origin')).filter(Boolean);
  if (allowed.some((value) => value === evil || value === '*')) report('FAIL', 'CORS allows an unknown origin', allowed.join(', '));
  else report('PASS', 'CORS rejects an unknown origin');
}

{
  const h = probe.headers;
  const missing = [];
  if (h.get('x-content-type-options') !== 'nosniff') missing.push('X-Content-Type-Options');
  if (!h.get('x-frame-options')) missing.push('X-Frame-Options');
  if (HTTPS && !h.get('strict-transport-security')) missing.push('Strict-Transport-Security');
  if (missing.length) report('WARN', 'API response is missing security headers', missing.join(', '));
  else report('PASS', 'API sends the basic security headers');
}

{
  const working = [];
  for (const [username, password] of SEEDED_ACCOUNTS) {
    if (await login(username, password)) working.push(username);
  }
  if (!working.length) report('PASS', 'No seeded account accepts its repository password');
  else if (DEPLOYED) report('FAIL', 'Seeded accounts accept the passwords written in the repository', working.join(', '));
  else report('INFO', 'Seeded demo accounts work locally (expected; the defense profile replaces their passwords)', working.join(', '));
}

// 2. Authentication ---------------------------------------------------------------
section('2. Authentication');

const clientA = await login(CLIENT_USER, CLIENT_PASSWORD);
if (!clientA) report('SKIP', `Sign in as ${CLIENT_USER}`, 'set AICC_CLIENT_USER and AICC_CLIENT_PASSWORD to an existing client account');
else report('PASS', `Signed in as ${CLIENT_USER}`);

{
  const res = await request('GET', '/users/me');
  report(denied(res.status) ? 'PASS' : 'FAIL', 'Request without a token is refused', `status ${res.status}`);
}

if (clientA) {
  const parts = clientA.token.split('.');
  const last = parts[2];
  parts[2] = (last[0] === 'A' ? 'B' : 'A') + last.slice(1);
  const tampered = await request('GET', '/users/me', { token: parts.join('.') });
  report(denied(tampered.status) ? 'PASS' : 'FAIL', 'Token with an altered signature is refused', `status ${tampered.status}`);

  const c = claims(clientA.token) || {};
  const now = Math.floor(Date.now() / 1000);
  const body = { sub: c.sub, role: c.role, ver: c.ver ?? 0, iat: now, exp: now + 600 };
  const none = await request('GET', '/users/me', { token: `${b64url({ alg: 'none' })}.${b64url(body)}.` });
  report(denied(none.status) ? 'PASS' : 'FAIL', 'Unsigned token (alg "none") is refused', `status ${none.status}`);

  // A 56-byte key makes JJWT sign with HS384, so try that first and HS256 as well.
  let forged;
  for (const alg of ['HS384', 'HS256']) {
    forged = await request('GET', '/users/me', { token: sign(alg, body, DEFAULT_JWT_SECRET) });
    if (!denied(forged.status)) break;
  }
  if (denied(forged.status)) report('PASS', 'Token signed with the fallback key in application.properties is refused');
  else if (DEPLOYED) report('FAIL', 'Server accepts tokens signed with the public fallback key; anyone can sign in as any user', 'set JWT_SECRET');
  else report('WARN', 'Local backend uses the fallback JWT key', 'fine locally, but make sure every deployment sets JWT_SECRET');
} else {
  report('SKIP', 'Token tampering checks', 'needs a client sign-in');
}

// 3. Access control ---------------------------------------------------------------
section('3. Access control');

if (clientA) {
  for (const [path, label] of [
    ['/admin/coordinators', 'admin coordinator list'],
    ['/admin/emails/log', 'admin email log'],
    ['/vendor-applications', 'vendor applications list'],
    ['/inquiries', 'coordinator inquiry list'],
  ]) {
    const res = await request('GET', path, { token: clientA.token });
    report(denied(res.status) ? 'PASS' : 'FAIL', `Client cannot open the ${label}`, `status ${res.status}`);
  }
} else report('SKIP', 'Role checks', 'needs a client sign-in');

let clientB = null;
if (process.env.AICC_CLIENT_B_USER) {
  clientB = await login(process.env.AICC_CLIENT_B_USER, process.env.AICC_CLIENT_B_PASSWORD || '');
}
const throwaway = { username: `sec_${randomBytes(4).toString('hex')}`, password: `Sec-${randomBytes(12).toString('base64url')}` };
let registered = false;
{
  const asAdmin = await request('POST', `${BASE}/api/auth/register`, {
    body: { username: `sec_${randomBytes(4).toString('hex')}`, email: `sec-${randomBytes(4).toString('hex')}@example.invalid`, password: throwaway.password, fullName: 'Security check', role: 'ADMIN' },
  });
  if (asAdmin.status === 403 || asAdmin.status === 404) report('PASS', 'Public registration is closed', `status ${asAdmin.status}`);
  else if (asAdmin.status >= 200 && asAdmin.status < 300) report('FAIL', 'Public registration created an ADMIN account', asAdmin.text.slice(0, 100));
  else report('PASS', 'Public registration refuses the ADMIN role', `status ${asAdmin.status}`);

  if (!clientB && !DEPLOYED) {
    const reg = await request('POST', `${BASE}/api/auth/register`, {
      body: { username: throwaway.username, email: `${throwaway.username}@example.invalid`, password: throwaway.password, fullName: 'Security check', role: 'CLIENT' },
    });
    if (reg.status >= 200 && reg.status < 300) {
      registered = true;
      clientB = await login(throwaway.username, throwaway.password);
    }
  }
}

if (clientA && clientB) {
  const list = await request('GET', `/inquiries/client/${clientA.id}`, { token: clientB.token });
  report(denied(list.status) ? 'PASS' : 'FAIL', "Client cannot list another client's inquiries", `status ${list.status}`);

  const date = new Date(Date.now() + 90 * 864e5).toISOString().slice(0, 10);
  const spoof = await request('POST', '/inquiries', {
    token: clientB.token,
    body: { clientId: clientA.id, clientName: 'Spoofed', eventType: 'conference', eventDate: date, endDate: date, expectedAttendees: 10 },
  });
  if (denied(spoof.status)) report('PASS', 'Client cannot create an inquiry in another client\'s name', `status ${spoof.status}`);
  else if (spoof.status >= 200 && spoof.status < 300) report('FAIL', 'Client created an inquiry in another client\'s name', `inquiry ${spoof.data?.id}`);
  else report('WARN', 'Inquiry spoofing check was inconclusive', `status ${spoof.status}: ${spoof.text.slice(0, 80)}`);

  const own = await request('GET', `/inquiries/client/${clientA.id}`, { token: clientA.token });
  const target = Array.isArray(own.data) ? own.data[0] : null;
  if (target) {
    const read = await request('GET', `/inquiries/${target.id}`, { token: clientB.token });
    report(denied(read.status) || read.status === 404 ? 'PASS' : 'FAIL', "Client cannot open another client's inquiry by ID", `inquiry ${target.id}, status ${read.status}`);
    const contract = await request('GET', `/inquiries/${target.id}/booking-agreement`, { token: clientB.token });
    report(denied(contract.status) || contract.status === 404 ? 'PASS' : 'FAIL', "Client cannot open another client's contract", `status ${contract.status}`);
  } else {
    report('SKIP', 'Open another client\'s inquiry by ID', `${CLIENT_USER} has no inquiries yet; run scripts/e2e-lifecycle.mjs first`);
  }
} else {
  report('SKIP', 'Cross-client checks', DEPLOYED ? 'set AICC_CLIENT_B_USER and AICC_CLIENT_B_PASSWORD' : 'could not create a second client');
}

// 4. Password guessing --------------------------------------------------------------
section('4. Password guessing');

if (registered) {
  let throttled = null;
  for (let i = 1; i <= 15; i++) {
    const res = await request('POST', `${BASE}/api/auth/login`, { body: { username: throwaway.username, password: `wrong-${i}` } });
    if (res.status === 429 || res.status === 423 || /too many|locked|try again later/i.test(res.text)) { throttled = i; break; }
  }
  const after = await login(throwaway.username, throwaway.password);
  if (throttled) report('PASS', `Login slows down or locks after ${throttled} wrong passwords`);
  else if (after) report('WARN', 'No limit on wrong passwords', '15 wrong attempts in a row, then the right one still worked instantly');
  else report('PASS', 'Account locked after 15 wrong passwords');
} else {
  report('SKIP', 'Password guessing limit', DEPLOYED ? 'not run against a deployment, to avoid locking real accounts' : 'needs the throwaway client');
}

// 5. Frontend -------------------------------------------------------------------------
section('5. Frontend headers');

if (FRONTEND) {
  const page = await request('GET', `${FRONTEND}/`);
  if (page.status === 0) report('SKIP', `Reach ${FRONTEND}`, page.text);
  else {
    const h = page.headers;
    const csp = h.get('content-security-policy') || '';
    const missing = [];
    if (!csp) missing.push('Content-Security-Policy');
    if (!h.get('x-frame-options') && !/frame-ancestors/.test(csp)) missing.push('X-Frame-Options or frame-ancestors');
    if (h.get('x-content-type-options') !== 'nosniff') missing.push('X-Content-Type-Options');
    if (!h.get('referrer-policy')) missing.push('Referrer-Policy');
    if (FRONTEND.startsWith('https://') && !h.get('strict-transport-security')) missing.push('Strict-Transport-Security');
    if (missing.length) report(FRONTEND.startsWith('https://') ? 'WARN' : 'INFO', 'Frontend is missing security headers', missing.join(', '));
    else report('PASS', 'Frontend sends the recommended security headers');
  }
} else report('SKIP', 'Frontend headers', 'set AICC_FRONTEND to check them');

// Summary -------------------------------------------------------------------------------
console.log(`\n${color.bold('Summary')}  ${color.green(`${tally.PASS} pass`)}  ${color.yellow(`${tally.WARN} warn`)}  ${color.red(`${tally.FAIL} fail`)}  ${color.dim(`${tally.SKIP} skipped`)}  ${color.cyan(`${tally.INFO} info`)}`);
if (registered) console.log(color.dim(`Throwaway client created for this run: ${throwaway.username}`));
process.exit(tally.FAIL ? 1 : 0);
