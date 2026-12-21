import { useEffect, useRef, useState } from 'react';
import { authApi } from '../api/axios';

// The Google script is shared across mounts so remounts (StrictMode, tab switches)
// don't race duplicate loads or lose the initialized library.
let googleScriptPromise = null;
function loadGoogleScript() {
  if (window.google?.accounts?.id) return Promise.resolve();
  if (!googleScriptPromise) {
    googleScriptPromise = new Promise((resolve, reject) => {
      const script = document.createElement('script');
      script.src = 'https://accounts.google.com/gsi/client';
      script.async = true;
      script.onload = () => resolve();
      script.onerror = () => { googleScriptPromise = null; reject(new Error('Google script failed to load')); };
      document.head.appendChild(script);
    });
  }
  return googleScriptPromise;
}

function waitForGoogle(timeoutMs = 3000) {
  return new Promise((resolve, reject) => {
    const deadline = Date.now() + timeoutMs;
    const check = () => {
      if (window.google?.accounts?.id) return resolve();
      if (Date.now() > deadline) return reject(new Error('Google library not ready'));
      setTimeout(check, 50);
    };
    check();
  });
}

function newNonce() {
  return window.crypto?.randomUUID?.()
    || Array.from(window.crypto?.getRandomValues?.(new Uint8Array(16)) || [])
      .map(byte => byte.toString(16).padStart(2, '0')).join('');
}

export default function GoogleClientSignIn({ onSignedIn }) {
  const button = useRef(null);
  const callback = useRef(onSignedIn);
  callback.current = onSignedIn;
  const [status, setStatus] = useState('loading');
  const [error, setError] = useState('');

  useEffect(() => {
    const controller = new AbortController();
    let attempts = 0;

    async function initialize() {
      try {
        const { data } = await authApi.get('/auth/google/config', { signal: controller.signal });
        if (controller.signal.aborted) return;
        if (!data.clientId?.trim()) {
          setStatus('unavailable');
          return;
        }
        await loadGoogleScript();
        await waitForGoogle();
        if (controller.signal.aborted || !button.current) return;

        const nonce = newNonce();
        const google = window.google.accounts.id;
        google.initialize({
          client_id: data.clientId, nonce, auto_select: false,
          callback: async ({ credential }) => {
            if (controller.signal.aborted) return;
            setError('');
            try {
              const result = await authApi.post('/auth/google', { credential, nonce }, { signal: controller.signal });
              if (!controller.signal.aborted) await callback.current(result.data.accessToken);
            } catch (failure) {
              if (!controller.signal.aborted) setError(failure.response?.data?.message || 'Google sign-in did not finish. Try again or use your password.');
            }
          },
        });
        google.renderButton(button.current, { theme:'outline', size:'large', text:'continue_with', width:250 });
        setStatus('ready');
      } catch (failure) {
        if (controller.signal.aborted) return;
        // Give a transient script or configuration failure one retry.
        if (attempts++ < 1) {
          setTimeout(() => { if (!controller.signal.aborted) initialize(); }, 800);
        } else {
          setStatus('unavailable');
        }
      }
    }
    initialize();
    return () => controller.abort();
  }, []);

  return <div className="mb-4" aria-label="Google sign-in">
    <div ref={button} />
    {status === 'loading' && <p className="text-sm text-slate-600" role="status">Loading Google sign-in…</p>}
    {status === 'unavailable' && <p className="text-sm text-slate-600">Google sign-in is unavailable. You can continue with your password.</p>}
    {error && <p className="mt-2 text-sm text-rose-700" role="alert">{error}</p>}
  </div>;
}
