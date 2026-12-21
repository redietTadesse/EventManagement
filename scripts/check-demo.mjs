const apiRoot = new URL(process.env.AICC_API_ROOT || 'http://localhost:8080/api/v1');
if (!['localhost', '127.0.0.1'].includes(apiRoot.hostname)) {
  throw new Error('Run the demo check against a local AICC backend.');
}

const frontend = new URL(process.env.APP_FRONTEND_URL || 'http://localhost:3000');
const authRoot = apiRoot.href.replace(/\/v1\/?$/, '');
const password = process.env.AICC_DEMO_PASSWORD || 'Test@1234';
const recipient = process.env.AICC_DEMO_EMAIL?.trim();
const faydaTestApplication = process.env.AICC_DEMO_FAYDA_APPLICATION_EMAIL?.trim().toLowerCase();
let failures = 0;

async function request(path, { token, body, method = 'GET', root = apiRoot.href } = {}) {
  const headers = { Accept: 'application/json' };
  if (token) headers.Authorization = `Bearer ${token}`;
  if (body) headers['Content-Type'] = 'application/json';
  const response = await fetch(root + path, {
    method, headers, body: body ? JSON.stringify(body) : undefined, signal: AbortSignal.timeout(15000),
  });
  const data = await response.json().catch(() => null);
  if (!response.ok) throw new Error(`HTTP ${response.status}${data?.code ? ` (${data.code})` : ''}`);
  return data;
}

function requireCondition(condition, message) {
  if (!condition) throw new Error(message);
}

async function check(label, action) {
  try {
    const detail = await action();
    console.log(`PASS ${label}${detail ? ` — ${detail}` : ''}`);
  } catch (error) {
    failures++;
    console.error(`FAIL ${label} — ${error.message}`);
  }
}

const roles = [
  ['ADMIN', process.env.AICC_DEMO_ADMIN || 'test_admin', '/vendors/management'],
  ['COORDINATOR', process.env.AICC_DEMO_COORDINATOR || 'test_coordinator', '/inquiries'],
  ['CLIENT', process.env.AICC_DEMO_CLIENT || 'test_client1', '/venues'],
  ['VENDOR', process.env.AICC_DEMO_VENDOR || 'test_vendor1', '/vendors/me'],
];
const tokens = {};
for (const [role, username, workspacePath] of roles) {
  await check(`${role} sign-in and workspace data`, async () => {
    const session = await request('/auth/login', { root: authRoot, method: 'POST', body: { username, password } });
    requireCondition(session?.role === role && session.accessToken, 'Unexpected sign-in role or missing token');
    tokens[role] = session.accessToken;
    await request(workspacePath, { token: tokens[role] });
  });
}

function checkFaydaJourney(journey) {
  requireCondition(journey?.state && journey.ticket, 'Fayda start did not return an attempt');
  const authorization = new URL(journey.authorizationUrl);
  requireCondition(authorization.protocol === 'https:', 'Fayda authorization URL must use HTTPS');
  const callback = new URL(authorization.searchParams.get('redirect_uri'));
  requireCondition(callback.origin === frontend.origin && ['/callback', '/vendor/fayda/callback'].includes(callback.pathname),
    'The registered Fayda redirect does not match the demo frontend');
  requireCondition(authorization.searchParams.get('state') === journey.state, 'Fayda state does not match the attempt');
  return callback.origin + callback.pathname;
}

await check('Fayda application start', async () => checkFaydaJourney(await request('/vendor-applications/fayda/start', {
  method: 'POST', body: { email: 'demo-check@example.test' },
})));
await check('Fayda signed-in vendor start', async () => {
  const token = tokens.VENDOR;
  requireCondition(token, 'Vendor sign-in unavailable');
  const status = await request('/vendors/me/fayda', { token });
  requireCondition(status?.enabled, 'Fayda sandbox is disabled');
  const callback = checkFaydaJourney(await request('/vendors/me/fayda/start', { token, method: 'POST' }));
  return `${callback}; vendor verification ${status.verifiedAt ? 'recorded' : 'pending'}`;
});
await check('Fayda callback recorded in AICC', async () => {
  requireCondition(tokens.ADMIN, 'Admin sign-in unavailable');
  requireCondition(faydaTestApplication, 'Set AICC_DEMO_FAYDA_APPLICATION_EMAIL to the address used for a fresh sandbox application');
  const applications = await request('/vendor-applications', { token: tokens.ADMIN });
  const application = applications.find(row => row.email?.toLowerCase() === faydaTestApplication);
  const verifiedAt = Date.parse(application?.faydaSandboxVerifiedAt);
  requireCondition(verifiedAt > Date.now() - 60 * 60 * 1000, 'Complete and submit the test application through Fayda during this rehearsal');
  return 'AICC saved the live verification timestamp';
});

await check('Mail delivery', async () => {
  const token = tokens.ADMIN;
  requireCondition(token, 'Admin sign-in unavailable');
  const status = await request('/admin/emails/status', { token });
  requireCondition(status?.enabled, 'Email delivery is disabled');
  if (!recipient) {
    const log = await request('/admin/emails/log', { token });
    const latest = [...log].reverse().map(line => line.split('|')[1]?.trim()).find(value => value && value !== 'ATTEMPTING');
    throw new Error(`Set AICC_DEMO_EMAIL to send a fresh test to an active demo account${latest ? `; latest outcome ${latest}` : ''}`);
  }
  const test = await request('/email-test/status');
  requireCondition(test?.enabled, 'Enable APP_EMAIL_PUBLIC_TEST_ENABLED on the local demo backend');
  const before = await request('/admin/emails/log', { token });
  await request('/email-test', { method: 'POST', body: { recipient } });
  const after = await request('/admin/emails/log', { token });
  const outcome = [...after].reverse().find(line => !before.includes(line)
      && line.toLowerCase().includes(`| to: ${recipient.toLowerCase()} | subject: aicc email delivery test`)
      && !line.includes('| ATTEMPTING |'));
  requireCondition(outcome, 'No fresh delivery outcome. Check that the address belongs to an active demo account and the test cooldown has elapsed.');
  const result = outcome.split('|')[1]?.trim();
  requireCondition(result === 'ACCEPTED_BY_MAIL_SERVER', result || 'Mail provider did not accept the message');
  return 'provider accepted the test email';
});

process.exitCode = failures ? 1 : 0;
