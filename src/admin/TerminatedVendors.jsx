import { useEffect, useState } from 'react';
import Layout from '../components/Layout';
import api from '../api/axios';

const formatDate = (iso) => {
  if (!iso) return '—';
  try {
    return new Date(iso).toLocaleString(undefined, {
      year: 'numeric', month: 'short', day: 'numeric',
      hour: '2-digit', minute: '2-digit',
    });
  } catch {
    return iso;
  }
};

export default function TerminatedVendors() {
  const [vendors, setVendors] = useState([]);
  const [strikesByVendor, setStrikesByVendor] = useState({});
  const [loading, setLoading] = useState(true);
  const [error, setError] = useState('');
  const [busy, setBusy] = useState(null);
  const [feedback, setFeedback] = useState(null);
  const [reloadKey, setReloadKey] = useState(0);

  useEffect(() => {
    let cancelled = false;
    (async () => {
      setLoading(true);
      setError('');
      try {
        const { data } = await api.get('/vendors/terminated');
        if (cancelled) return;
        const list = Array.isArray(data) ? data : [];
        setVendors(list);

        const strikeResults = await Promise.all(
          list.map(v =>
            api.get(`/vendors/${v.id}/strikes`)
              .then(r => ({ id: v.id, strikes: Array.isArray(r.data) ? r.data : [] }))
              .catch(() => ({ id: v.id, strikes: [] }))
          )
        );
        if (cancelled) return;
        const map = {};
        strikeResults.forEach(r => { map[r.id] = r.strikes; });
        setStrikesByVendor(map);
      } catch (err) {
        if (!cancelled) setError(err.response?.data?.message || 'Failed to load terminated vendors');
      } finally {
        if (!cancelled) setLoading(false);
      }
    })();
    return () => { cancelled = true; };
  }, [reloadKey]);

  const reload = () => setReloadKey(k => k + 1);

  const revokeStrike = async (vendor, strike) => {
    if (!window.confirm(
      `Revoke this strike for ${vendor.companyName}?\n\nEvent: ${strike.eventName || '#' + strike.eventId}\nFiled: ${formatDate(strike.createdAt)}\n\nThe report will be marked as rejected and will no longer count toward termination.`
    )) return;

    setBusy(`revoke-${strike.id}`);
    setFeedback(null);
    try {
      await api.post(`/vendors/${vendor.id}/strikes/${strike.id}/revoke`);
      setFeedback({ type: 'success', message: `Strike revoked for ${vendor.companyName}.` });
      reload();
    } catch (err) {
      setFeedback({ type: 'error', message: err.response?.data?.message || 'Failed to revoke strike' });
    } finally {
      setBusy(null);
    }
  };

  const reactivate = async (vendor) => {
    const strikes = strikesByVendor[vendor.id] || [];
    if (strikes.length >= 3) {
      setFeedback({
        type: 'error',
        message: `Cannot reactivate ${vendor.companyName}: ${strikes.length} confirmed strike(s) remain. Revoke at least ${strikes.length - 2} strike(s) first.`,
      });
      return;
    }

    if (!window.confirm(
      `Reactivate ${vendor.companyName}?\n\n${strikes.length} confirmed strike(s) remain on record. Their account will be restored and they will appear as available for new assignments again.`
    )) return;

    setBusy(`reactivate-${vendor.id}`);
    setFeedback(null);
    try {
      await api.post(`/vendors/${vendor.id}/reactivate`);
      setFeedback({ type: 'success', message: `${vendor.companyName} reactivated.` });
      reload();
    } catch (err) {
      setFeedback({ type: 'error', message: err.response?.data?.message || 'Failed to reactivate' });
    } finally {
      setBusy(null);
    }
  };

  return (
    <Layout title="Terminated Vendors">
      <div className="mx-auto max-w-5xl space-y-6">
        <header className="flex flex-wrap items-start justify-between gap-3">
          <div>
            <h1 className="text-2xl font-bold text-slate-900">Terminated Vendors</h1>
            <p className="mt-1 text-sm text-slate-600">
              Vendors terminated for accumulating 3 or more confirmed no-show reports.
              Revoke individual strikes to reduce the count, then reactivate the vendor.
            </p>
          </div>
          <button
            type="button"
            onClick={reload}
            disabled={loading}
            className="rounded-lg border border-slate-300 px-3 py-2 text-sm text-slate-700 hover:bg-slate-50 disabled:opacity-50"
          >
            {loading ? 'Refreshing…' : 'Refresh'}
          </button>
        </header>

        {feedback && (
          <div
            role={feedback.type === 'error' ? 'alert' : 'status'}
            className={`rounded-lg border p-3 text-sm ${
              feedback.type === 'error'
                ? 'border-rose-200 bg-rose-50 text-rose-700'
                : 'border-emerald-200 bg-emerald-50 text-emerald-700'
            }`}
          >
            {feedback.message}
          </div>
        )}

        {error && (
          <div role="alert" className="rounded-lg bg-rose-50 p-3 text-sm text-rose-700">
            {error}
          </div>
        )}

        {!loading && vendors.length === 0 && !error && (
          <div className="rounded-xl border border-slate-200 bg-white p-8 text-center">
            <p className="text-sm text-slate-600">No terminated vendors.</p>
          </div>
        )}

        {loading && !vendors.length && (
          <p className="text-sm text-slate-500">Loading…</p>
        )}

        <ul className="space-y-3">
          {vendors.map(vendor => {
            const strikes = strikesByVendor[vendor.id] || [];
            const canReactivate = strikes.length < 3;
            return (
              <li key={vendor.id} className="rounded-xl border border-slate-200 bg-white shadow-sm">
                <div className="flex flex-wrap items-start justify-between gap-3 p-4">
                  <div className="min-w-0">
                    <div className="flex flex-wrap items-center gap-2">
                      <span className="rounded-full bg-rose-100 px-2 py-0.5 text-xs font-medium text-rose-800">
                        Terminated
                      </span>
                      <h2 className="text-base font-semibold text-slate-900">
                        {vendor.companyName}
                      </h2>
                      <span className="text-xs text-slate-500">Vendor #{vendor.id}</span>
                    </div>
                    <p className="mt-1 text-xs text-slate-500 capitalize">
                      {vendor.serviceCategory?.replaceAll('_', ' ')} · {vendor.email || 'no email'}
                    </p>
                    <p className="mt-1 text-xs font-medium text-rose-700">
                      {strikes.length} confirmed no-show strike{strikes.length === 1 ? '' : 's'} on record
                    </p>
                  </div>
                  <button
                    type="button"
                    onClick={() => reactivate(vendor)}
                    disabled={busy === `reactivate-${vendor.id}` || !canReactivate}
                    className="rounded-lg bg-emerald-600 px-4 py-2 text-sm font-medium text-white hover:bg-emerald-700 disabled:cursor-not-allowed disabled:opacity-50"
                    title={!canReactivate ? 'Revoke at least one strike first' : ''}
                  >
                    {busy === `reactivate-${vendor.id}` ? 'Reactivating…' : 'Reactivate'}
                  </button>
                </div>

                <div className="border-t border-slate-100 px-4 py-3">
                  <p className="text-xs font-medium uppercase tracking-wide text-slate-500">
                    Confirmed strikes
                  </p>
                  {strikes.length === 0 ? (
                    <p className="mt-2 text-sm text-slate-500">
                      No confirmed strikes — this vendor can be reactivated.
                    </p>
                  ) : (
                    <ul className="mt-2 space-y-2">
                      {strikes.map(strike => (
                        <li
                          key={strike.id}
                          className="flex flex-wrap items-start justify-between gap-2 rounded-lg border border-slate-200 p-3"
                        >
                          <div className="min-w-0">
                            <p className="text-sm font-medium text-slate-800">
                              {strike.eventName || `Event #${strike.eventId}`}
                            </p>
                            <p className="mt-0.5 text-xs text-slate-500">
                              Filed {formatDate(strike.createdAt)} ·{' '}
                              {strike.source === 'COMMENT_FLAG'
                                ? 'auto-flagged from rating comment'
                                : 'client report'}
                            </p>
                            {strike.notes && (
                              <p className="mt-1 text-xs italic text-slate-600">{strike.notes}</p>
                            )}
                          </div>
                          <button
                            type="button"
                            onClick={() => revokeStrike(vendor, strike)}
                            disabled={busy === `revoke-${strike.id}`}
                            className="shrink-0 rounded-lg border border-rose-300 px-3 py-1.5 text-xs font-medium text-rose-700 hover:bg-rose-50 disabled:opacity-50"
                          >
                            {busy === `revoke-${strike.id}` ? 'Revoking…' : 'Revoke strike'}
                          </button>
                        </li>
                      ))}
                    </ul>
                  )}
                </div>
              </li>
            );
          })}
        </ul>
      </div>
    </Layout>
  );
}