import { test } from 'node:test';
import assert from 'node:assert/strict';
import { collectCalls, checkCalls } from './check-api-contract.mjs';

const spec = { paths: { '/api/v1/vendors/{id}/performance': { get: {} }, '/api/auth/login': { post: {} } } };
test('checks templates, local paths, branches, query strings and auth prefix', () => {
  const calls = collectCalls("const path = `/vendors/${id}/performance`; api.get(path + '?days=' + days); authApi.post('/auth/login');");
  assert.equal(checkCalls(calls, spec).failures.length, 0);
});
test('rejects a missing route and the wrong HTTP verb', () => {
  const calls = collectCalls("api.get(`/vendors/${id}/missing`); api.patch(`/vendors/${id}/performance`);");
  assert.equal(checkCalls(calls, spec).failures.length, 2);
});
test('fails unresolved URLs rather than silently skipping them', () => {
  assert.equal(checkCalls(collectCalls('api.get(dynamicUrl);'), spec).failures.length, 1);
});
test('does not match a literal route to an arbitrary dynamic suffix', () => {
  assert.equal(checkCalls(collectCalls('api.get(`/vendors/${id}/${action}`);'), spec).failures.length, 1);
});
test('resolves local transport wrappers at each call site without double counting', () => {
  const wrapperSpec = { paths: {
    '/api/v1/venues/{id}/bookings': { get: {} },
    '/api/v1/events/{id}/readiness': { get: {} },
  } };
  const calls = collectCalls("const load = () => { const request = path => api.get(path, options).then(r => r.data).catch(() => null); request(`/venues/${venueId}/bookings`); request('/events/' + id + '/readiness'); };");
  assert.equal(calls.length, 2);
  assert.deepEqual(checkCalls(calls, wrapperSpec), { checked: 2, failures: [] });
});
test('a local wrapper call with a missing route fails at the call site', () => {
  const calls = collectCalls("const request = path => api.get(path, options).then(r => r.data); request('/venues/1/missing');");
  const result = checkCalls(calls, spec);
  assert.equal(result.failures.length, 1);
  assert.match(result.failures[0], /^:1 missing GET \/api\/v1\/venues\/1\/missing$/);
});
