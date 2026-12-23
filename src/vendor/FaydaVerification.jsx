import { useEffect, useRef, useState } from 'react';
import { Link, useLocation, useNavigate } from 'react-router-dom';
import api from '../api/axios';
import useApiResource from '../hooks/useApiResource';
import Layout from '../components/Layout';
import FaydaVerifiedBadge from '../components/FaydaVerifiedBadge';
import { faydaAuthorizationUrl } from '../utils/faydaRedirect';

const path = '/vendors/me/fayda';
const attemptKey = 'aicc.fayda.sandbox';
const applicationAttemptKey = 'aicc.fayda.application.attempt';
const applicationCompletionKey = 'aicc.fayda.application.completion';
const applicationMessageKey = 'aicc.fayda.application.message';

export function useFaydaStatus(shouldLoad = true) {
  return useApiResource(shouldLoad ? path : null);
}

export default function FaydaVerification({ status, headingLevel = 'h2' }) {
  const [starting, setStarting] = useState(false);
  const [error, setError] = useState('');
  const Heading = headingLevel;

  async function start() {
    setStarting(true);
    setError('');
    try {
      const { data } = await api.post(path + '/start');
      const authorizationUrl = faydaAuthorizationUrl(data.authorizationUrl, window.location.origin);
      sessionStorage.setItem(attemptKey, JSON.stringify({ state: data.state, ticket: data.ticket }));
      window.location.assign(authorizationUrl);
    } catch (err) {
      setError(err.response?.data?.message || err.message || 'Could not open the Fayda sandbox. Please try again.');
      setStarting(false);
    }
  }

  const restricted = status.data.required && !status.data.verifiedAt;
  return <section className={restricted ? 'rounded-xl border border-amber-300 bg-amber-50 p-5 text-amber-950' : 'surface p-5'} aria-label="Vendor identity verification">
    <Heading className="font-semibold">{restricted ? 'Complete your identity verification' : 'Fayda sandbox verification'}</Heading>
    {status.loading ? <p role="status" className="mt-2 text-sm">Checking verification status…</p>
      : status.error ? <p role="alert" className="mt-2 text-sm">Verification status is unavailable. <button className="underline" onClick={status.reload}>Try again</button></p>
      : status.data.verifiedAt ? <div className="mt-2"><FaydaVerifiedBadge /><p className="mt-2 text-sm">Sandbox check completed on {new Date(status.data.verifiedAt).toLocaleDateString()}.</p></div>
      : <>
        <p className="mt-2 text-sm">{restricted
          ? 'Complete the Fayda sandbox check to receive, claim, and accept new assignments in this environment. You can still manage existing commitments.'
         : 'Optional identity check for vendors using a Fayda sandbox test identity. AICC does not ask you to enter your Fayda number here.'}</p>
        {status.data.enabled
          ? <button type="button" disabled={starting} className="btn-outline mt-4" onClick={start}>{starting ? 'Opening Fayda…' : 'Verify with Fayda sandbox'}</button>
         : <p className="mt-2 text-sm">{restricted
           ? 'The required sandbox check is unavailable until Fayda is configured on this server.'
           : 'The optional sandbox check is unavailable until Fayda is configured on this server.'}</p>}
      </>}
    {error && <p role="alert" className="mt-2 text-sm text-rose-800">{error}</p>}
  </section>;
}

export function VendorFaydaPage() {
  const status = useFaydaStatus();
  return <Layout title="Fayda verification">
    <FaydaVerification status={status} headingLevel="h1" />
  </Layout>;
}

function readAttempt(key) {
  try {
    return JSON.parse(sessionStorage.getItem(key) || 'null');
  } catch {
    sessionStorage.removeItem(key);
    return null;
  }
}

export function FaydaCallback() {
  const { search } = useLocation();
  const navigate = useNavigate();
  const request = useRef(null);
  const [outcome, setOutcome] = useState('');

  useEffect(() => {
    if (!request.current) {
      request.current = Promise.resolve().then(async () => {
        const response = new URLSearchParams(search);
        const state = response.get('state');
        const code = response.get('code');
        const applicationAttempt = readAttempt(applicationAttemptKey);
        const vendorAttempt = readAttempt(attemptKey);
        const matchesApplication = !!state && state === applicationAttempt?.state;
        const matchesVendor = !!state && state === vendorAttempt?.state;
        window.history.replaceState(window.history.state, '', window.location.pathname);

        if (matchesApplication || (applicationAttempt && !vendorAttempt)) {
          if (matchesApplication) sessionStorage.removeItem(applicationAttemptKey);
          if (matchesApplication && code && !response.has('error')) {
            sessionStorage.setItem(applicationCompletionKey, JSON.stringify({
              code,
              state: applicationAttempt.state,
              ticket: applicationAttempt.ticket,
              email: applicationAttempt.email,
            }));
            sessionStorage.setItem(applicationMessageKey, 'Fayda returned successfully. Submit to finish verification.');
          } else {
            sessionStorage.removeItem(applicationCompletionKey);
            sessionStorage.setItem(applicationMessageKey, 'Fayda verification was cancelled or could not be completed. You can try again or submit without it.');
          }
          navigate('/vendor-application', { replace: true });
          return 'application';
        }

        if (matchesVendor) sessionStorage.removeItem(attemptKey);
        if (!matchesVendor || response.has('error') || !code) {
          throw new Error('Invalid Fayda callback');
        }
        const { data } = await api.post(path + '/complete', { state, ticket: vendorAttempt.ticket, code });
        if (!data.verifiedAt) throw new Error('Missing Fayda verification record');
        return 'success';
      });
    }
    let active = true;
    request.current.then(
      result => { if (active && result !== 'application') setOutcome('success'); },
      () => { if (active) setOutcome('failed'); },
    );
    return () => { active = false; };
  }, [search, navigate]);

  return <Layout title="Fayda verification"><section className="surface p-6">
    <h1 className="text-xl font-semibold">Fayda sandbox verification</h1>
    {outcome === 'success' && <div className="mt-3"><FaydaVerifiedBadge /></div>}
    <p role={outcome === 'failed' ? 'alert' : 'status'} className="my-3">
      {outcome === 'success' ? 'Your sandbox check is recorded.' : outcome === 'failed' ? 'The check did not finish. Return to Fayda verification to try again.' : 'Checking the response from Fayda…'}
    </p>
    <div className="flex flex-wrap gap-3">
      <Link to="/vendor/fayda" className="btn-outline">Back to Fayda verification</Link>
      {outcome === 'failed' && <Link to="/vendor/dashboard" className="btn-outline">Return to vendor dashboard</Link>}
    </div>
  </section></Layout>;
}
