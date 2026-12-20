import { useEffect, useRef, useState } from 'react';
import { Link, useLocation, useNavigate } from 'react-router-dom';
import api from '../api/axios';
import useApiResource from '../hooks/useApiResource';
import Layout from '../components/Layout';

const path = '/vendors/me/fayda';
const attemptKey = 'aicc.fayda.sandbox';
const applicationAttemptKey = 'aicc.fayda.application.attempt';
const applicationCompletionKey = 'aicc.fayda.application.completion';
const applicationMessageKey = 'aicc.fayda.application.message';

export default function FaydaVerification() {
  const status = useApiResource(path);
  const [starting, setStarting] = useState(false);
  const [error, setError] = useState('');

  async function start() {
    setStarting(true);
    setError('');
    try {
      const { data } = await api.post(path + '/start');
      sessionStorage.setItem(attemptKey, JSON.stringify({ state: data.state, ticket: data.ticket }));
      window.location.assign(data.authorizationUrl);
    } catch {
      setError('Could not open the Fayda sandbox. Please try again.');
      setStarting(false);
    }
  }

  if (status.loading) return null;
  return <section className="surface p-5" aria-label="Vendor identity verification">
    <h2 className="font-semibold">Fayda sandbox verification</h2>
    {status.error ? <p role="alert" className="mt-2 text-sm">Verification status is unavailable. <button className="underline" onClick={status.reload}>Try again</button></p>
      : status.data.verifiedAt ? <p className="mt-2 text-sm">Sandbox check completed on {new Date(status.data.verifiedAt).toLocaleDateString()}.</p>
      : status.data.enabled ? <>
      <p className="mt-2 text-sm">Optional identity check for vendors. Continue to the Fayda sandbox to verify; AICC does not ask you to enter your Fayda number here.</p>
        <button type="button" disabled={starting} className="btn-outline mt-4" onClick={start}>{starting ? 'Opening Fayda…' : 'Verify with Fayda sandbox'}</button>
    </> : <p className="mt-2 text-sm">The optional sandbox check is unavailable until Fayda is configured on this server.</p>}
    {error && <p role="alert" className="mt-2 text-sm text-rose-800">{error}</p>}
  </section>;
}

export function FaydaCallback() {
  const { search } = useLocation();
  const navigate = useNavigate();
  const request = useRef(null);
  const [outcome, setOutcome] = useState('');

  useEffect(() => {
    if (!request.current) {
      request.current = Promise.resolve().then(async () => {
        let applicationAttempt = null;
        try {
          applicationAttempt = JSON.parse(sessionStorage.getItem(applicationAttemptKey) || 'null');
        } catch {
          sessionStorage.removeItem(applicationAttemptKey);
        }
        if (applicationAttempt) {
          sessionStorage.removeItem(applicationAttemptKey);
          const response = new URLSearchParams(search);
          if (!response.has('error') && response.get('code') && response.get('state') === applicationAttempt.state) {
            sessionStorage.setItem(applicationCompletionKey, JSON.stringify({
              code: response.get('code'),
              state: applicationAttempt.state,
              ticket: applicationAttempt.ticket,
              email: applicationAttempt.email,
            }));
            sessionStorage.setItem(applicationMessageKey, 'Fayda returned successfully. Submit to finish verification.');
          } else {
            sessionStorage.removeItem(applicationCompletionKey);
            sessionStorage.setItem(applicationMessageKey, 'Fayda verification was cancelled or could not be completed. You can try again or submit without it.');
          }
          window.history.replaceState(window.history.state, '', window.location.pathname);
          navigate('/vendor-application', { replace: true });
          return 'application';
        }

        const attempt = JSON.parse(sessionStorage.getItem(attemptKey) || 'null');
        sessionStorage.removeItem(attemptKey);
        window.history.replaceState(window.history.state, '', window.location.pathname);
        const response = new URLSearchParams(search);
        if (!attempt || response.has('error') || !response.get('code') || response.get('state') !== attempt.state) {
          throw new Error('Invalid Fayda callback');
        }
        const { data } = await api.post(path + '/complete', { ...attempt, code: response.get('code') });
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
    <p role={outcome === 'failed' ? 'alert' : 'status'} className="my-3">
      {outcome === 'success' ? 'Your sandbox check is recorded.' : outcome === 'failed' ? 'The check did not finish. Return to your vendor workspace to start again.' : 'Checking the response from Fayda…'}
    </p>
    <Link to="/vendor/dashboard" className="btn-outline">Back to vendor workspace</Link>
  </section></Layout>;
}
