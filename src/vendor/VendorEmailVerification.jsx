import { useEffect, useState } from 'react';
import { Link } from 'react-router-dom';
import api from '../api/axios';

export default function VendorEmailVerification() {
  const [token, setToken] = useState(() => new URLSearchParams(window.location.hash.slice(1)).get('token') || '');
  const [busy, setBusy] = useState(false);
  const [message, setMessage] = useState('');
  const [error, setError] = useState('');
  const [showPassword, setShowPassword] = useState(false);

  useEffect(() => {
    if (window.location.hash) window.history.replaceState(window.history.state, '', window.location.pathname);
  }, []);

  async function submit(event) {
    event.preventDefault();
    const form = new FormData(event.currentTarget);
    const password = form.get('password');
    if (token && (!/^[ -~]{8,72}$/.test(password) || !password.trim())) {
      setError('Use 8–72 characters. English letters, numbers, spaces, and standard keyboard symbols are allowed.');
      return;
    }
    if (token && password !== form.get('confirmation')) {
      setError('Enter the same password in both fields.');
      return;
    }

    setBusy(true);
    setError('');
    try {
      const { data } = token
        ? await api.post('/vendor-applications/verify-email', { token, password })
        : await api.post('/vendor-applications/resend-verification', { email: form.get('email') });
      setMessage(data.message);
    } catch (err) {
      const response = err.response?.data;
      setError(response?.details?.password || response?.details?.token || response?.message || 'Could not complete the request. Try again.');
    } finally {
      setBusy(false);
    }
  }

  return <main className="flex min-h-screen items-center justify-center bg-brand-paper p-5">
    <section className="w-full max-w-md rounded-2xl border border-slate-200 bg-white p-7 shadow-sm">
      <h1 className="text-2xl font-semibold">{token ? 'Verify your vendor email' : 'Resend vendor verification email'}</h1>
      {message ? <p role="status" className="mt-4 rounded-lg bg-indigo-50 p-4 text-indigo-950">{message}</p> : (
        <form onSubmit={submit} className="mt-5 space-y-4">
          {token ? <>
            <label className="grid gap-2 text-sm font-medium">
              Choose a password
              <input name="password" type={showPassword ? 'text' : 'password'} required maxLength={72}
                autoComplete="new-password" aria-describedby="vendor-password-help" className="rounded-lg border p-3" />
            </label>
            <p id="vendor-password-help" className="text-sm text-slate-600">Use 8–72 characters. A phrase with spaces works. Numbers and symbols are optional.</p>
            <label className="grid gap-2 text-sm font-medium">
              Confirm password
              <input name="confirmation" type={showPassword ? 'text' : 'password'} required maxLength={72} autoComplete="new-password" className="rounded-lg border p-3" />
            </label>
            <label className="flex items-center gap-2 text-sm text-slate-700">
              <input type="checkbox" checked={showPassword} onChange={event => setShowPassword(event.target.checked)} />
              Show passwords
            </label>
          </> : <label className="grid gap-2 text-sm font-medium">
            Application email
            <input name="email" type="email" required maxLength={100} autoComplete="email" className="rounded-lg border p-3" />
          </label>}
          {error && <p role="alert" className="text-sm text-rose-700">{error}</p>}
          <button type="submit" disabled={busy} className="btn-primary w-full">
            {busy ? 'Please wait…' : token ? 'Verify email and save password' : 'Email verification link'}
          </button>
        </form>
      )}
      <div className="mt-6 flex flex-wrap justify-between gap-3 text-sm font-semibold text-indigo-800">
        <Link to="/vendor-application">Back to vendor application</Link>
        {token && !message && <button type="button" disabled={busy} onClick={() => { setToken(''); setError(''); }}>
          Request a new link
        </button>}
      </div>
    </section>
  </main>;
}
