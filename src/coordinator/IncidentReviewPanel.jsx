import { useEffect, useState } from 'react';
import Layout from '../components/Layout';
import PageHeader from '../components/PageHeader';
import ConfirmDialog from '../components/ConfirmDialog';
import ViewTabs from '../components/ViewTabs';
import { Link } from 'react-router-dom';
import api from '../api/axios';

const INCIDENT_LABELS = {
  NO_SHOW: { label: 'No-Show', className: 'bg-red-100 text-red-800' },
  LATE: { label: 'Late Arrival', className: 'bg-amber-100 text-amber-800' },
  DAMAGE: { label: 'Property Damage', className: 'bg-orange-100 text-orange-800' },
};

const SOURCE_LABELS = {
  CLIENT_REPORT: { label: 'Client report', className: 'bg-rose-100 text-rose-800' },
  COORDINATOR_REPORT: { label: 'Coordinator report', className: 'bg-indigo-100 text-indigo-800' },
  COMMENT_FLAG: { label: 'Suggested by review text', className: 'bg-amber-100 text-amber-900' },
};

const STATUS_LABELS = {
  PENDING: { label: 'Pending review', className: 'bg-amber-100 text-amber-800' },
  CONFIRMED: { label: 'Confirmed', className: 'bg-indigo-100 text-indigo-800' },
  REJECTED: { label: 'Rejected', className: 'bg-slate-100 text-slate-700' },
};

function formatDate(iso) {
  if (!iso) return '-';
  try { return new Date(iso).toLocaleString(); } catch { return iso; }
}

export default function IncidentReviewPanel() {
  const [reports, setReports] = useState([]);
  const [loading, setLoading] = useState(true);
  const [error, setError] = useState('');
  const [submitting, setSubmitting] = useState(null);
  const [feedback, setFeedback] = useState(null);
  const [confirmReport, setConfirmReport] = useState(null);
  const [rejectingId, setRejectingId] = useState(null);
  const [rejectReason, setRejectReason] = useState('');
  const [tab, setTab] = useState('PENDING');

  const load = async () => {
    setLoading(true);
    setError('');
    try {
      const { data } = await api.get('/incidents');
      setReports(Array.isArray(data) ? data : []);
    } catch (err) {
      setError(err.response?.data?.message || 'Failed to load incident reports');
    } finally {
      setLoading(false);
    }
  };

  useEffect(() => { load(); }, []);

  const handleConfirm = async (report) => {
    setConfirmReport(null);
    setSubmitting(report.id);
    setFeedback(null);
    try {
      await api.post(`/incidents/${report.id}/confirm`);
      setFeedback({ type: 'success', message: `Report confirmed for ${report.vendorName}. It is now saved in Confirmed reports.` });
      await load();
    } catch (err) {
      setFeedback({ type: 'error', message: err.response?.data?.message || 'Failed to confirm report' });
    } finally {
      setSubmitting(null);
    }
  };

  const handleReject = async (report) => {
    setSubmitting(report.id);
    setFeedback(null);
    try {
      await api.post(`/incidents/${report.id}/reject`, { reason: rejectReason || null });
      setFeedback({ type: 'success', message: `Rejected. No strike recorded for ${report.vendorName}.` });
      setRejectingId(null);
      setRejectReason('');
      await load();
    } catch (err) {
      setFeedback({ type: 'error', message: err.response?.data?.message || 'Failed to reject report' });
    } finally {
      setSubmitting(null);
    }
  };

  const counts = {
    PENDING: reports.filter(report => report.status === 'PENDING').length,
    CONFIRMED: reports.filter(report => report.status === 'CONFIRMED').length,
    REJECTED: reports.filter(report => report.status === 'REJECTED').length,
  };
  const visibleReports = reports
    .filter(report => report.status === tab)
    .sort((first, second) => {
      const firstTime = new Date(first.createdAt || 0).getTime() || 0;
      const secondTime = new Date(second.createdAt || 0).getTime() || 0;
      return tab === 'PENDING' ? firstTime - secondTime : secondTime - firstTime;
    });

  return (
    <Layout title="Incident Reviews">
      <div className="mx-auto max-w-5xl space-y-6">
        <PageHeader eyebrow="After the event" title="Incident reviews" subtitle="Review client reports and retrieve every confirmed or rejected incident. Confirmed reports become part of the vendor's performance record." />

        {feedback && (
          <div role={feedback.type === 'error' ? 'alert' : 'status'}
            className={`rounded-lg border p-3 text-sm ${feedback.type === 'error'
              ? 'border-rose-200 bg-rose-50 text-rose-700'
              : 'border-indigo-200 bg-indigo-50 text-indigo-700'}`}>
            {feedback.message}
          </div>
        )}

        <ViewTabs
          id="incident-review"
          label="Incident report status"
          value={tab}
          onChange={setTab}
          items={[
            ['PENDING', 'Pending', counts.PENDING],
            ['CONFIRMED', 'Confirmed', counts.CONFIRMED],
            ['REJECTED', 'Rejected', counts.REJECTED],
          ]}
        />

        <div className="flex items-center justify-between">
          <p className="text-sm text-slate-500">
            {loading ? 'Loading.' : `${visibleReports.length} ${tab.toLowerCase()} report${visibleReports.length === 1 ? '' : 's'}`}
          </p>
          <button
            type="button"
            onClick={load}
            disabled={loading}
            className="rounded-lg border border-slate-300 px-3 py-2 text-sm text-slate-700 hover:bg-slate-50 disabled:opacity-50"
          >
            {loading ? 'Refreshing.' : 'Refresh'}
          </button>
        </div>

        {error && <div role="alert" className="rounded-lg bg-rose-50 p-4 text-sm text-rose-700">{error}</div>}

        <div role="tabpanel" id={`incident-review-panel-${tab}`} aria-labelledby={`incident-review-tab-${tab}`} className="space-y-3">
          {!loading && !error && visibleReports.length === 0 && (
            <div className="rounded-xl border border-slate-200 bg-white p-8 text-center">
              <p className="text-sm text-slate-600">
                {tab === 'PENDING' ? 'No pending reports. All caught up.'
                  : tab === 'CONFIRMED' ? 'No confirmed reports yet.'
                    : 'No rejected reports yet.'}
              </p>
            </div>
          )}

          <ul className="space-y-3">
            {visibleReports.map(report => {
              const meta = INCIDENT_LABELS[report.incidentType]
                || { label: report.incidentType || 'Incident', className: 'bg-slate-100 text-slate-700' };
              const sourceMeta = SOURCE_LABELS[report.source]
                || { label: report.source || 'Report', className: 'bg-slate-100 text-slate-700' };
              const statusMeta = STATUS_LABELS[report.status]
                || { label: report.status || 'Unknown', className: 'bg-slate-100 text-slate-700' };
              const isPending = report.status === 'PENDING';
              const isRejecting = rejectingId === report.id;
              const busy = submitting === report.id;
              const isCommentFlag = report.source === 'COMMENT_FLAG';

              return (
                <li key={report.id} className="rounded-xl border border-slate-200 bg-white p-4 shadow-sm">
                  <div className="flex flex-wrap items-start justify-between gap-3">
                    <div className="min-w-0">
                      <div className="flex flex-wrap items-center gap-2">
                        <span className={`rounded-full px-2 py-0.5 text-xs font-medium ${meta.className}`}>
                          {meta.label}
                        </span>
                        <h2 className="text-sm font-semibold text-slate-900">
                          {report.vendorName || 'Vendor name unavailable'}
                        </h2>
                        <span className="text-xs text-slate-500">
                          - Event: <span className="font-medium text-slate-700">
                            <Link className="underline underline-offset-4" to={`/coordinator/events/${report.eventId}`}>
                              {report.eventName || 'View event'}
                            </Link>
                          </span>
                        </span>
                        <span className={`rounded-full px-2 py-0.5 text-xs font-medium ${sourceMeta.className}`}>
                          {sourceMeta.label}
                        </span>
                        {!isPending && (
                          <span className={`rounded-full px-2 py-0.5 text-xs font-medium ${statusMeta.className}`}>
                            {statusMeta.label}
                          </span>
                        )}
                      </div>
                      <p className="mt-1 text-xs text-slate-500">Filed {formatDate(report.createdAt)}</p>
                      {report.notes && (
                        <p className="mt-2 rounded-lg bg-slate-50 p-2 text-sm text-slate-700">
                          <span className="text-xs font-medium uppercase tracking-wide text-slate-500">
                            {isCommentFlag ? 'Auto-flag details: '
                              : report.source === 'COORDINATOR_REPORT' ? 'Coordinator notes: ' : 'Client notes: '}
                          </span>
                          {report.notes}
                        </p>
                      )}
                      {isCommentFlag && isPending && (
                        <p className="mt-1 text-xs italic text-amber-700">
                          The client's review text suggested a missed event.
                          Check the facts with the client and vendor before confirming.
                        </p>
                      )}
                      {!isPending && (
                        <div className="mt-2 rounded-lg border border-slate-200 bg-slate-50 p-2 text-xs text-slate-600">
                          <p>
                            {report.status === 'CONFIRMED' ? 'Confirmed' : 'Rejected'}
                            {report.reviewedAt ? ` on ${formatDate(report.reviewedAt)}` : ''}
                          </p>
                          {report.reviewNotes && (
                            <p className="mt-1">
                              <span className="font-medium text-slate-700">Review notes:</span> {report.reviewNotes}
                            </p>
                          )}
                        </div>
                      )}
                    </div>
                    {isPending && (
                      <div className="flex shrink-0 gap-2">
                        <button
                          type="button"
                          onClick={() => setConfirmReport(report)}
                          disabled={busy || isRejecting}
                          className="rounded-lg bg-indigo-600 px-3 py-2 text-sm font-medium text-white hover:bg-indigo-700 disabled:opacity-50"
                        >
                          {busy && !isRejecting ? 'Saving.' : 'Confirm report'}
                        </button>
                        <button
                          type="button"
                          onClick={() => {
                            setRejectingId(isRejecting ? null : report.id);
                            setRejectReason('');
                          }}
                          disabled={busy}
                          className="rounded-lg border border-rose-300 px-3 py-2 text-sm font-medium text-rose-700 hover:bg-rose-50 disabled:opacity-50"
                        >
                          {isRejecting ? 'Cancel' : 'Reject'}
                        </button>
                      </div>
                    )}
                  </div>

                  {isPending && isRejecting && (
                    <div className="mt-3 space-y-2 rounded-lg border border-rose-200 bg-rose-50/40 p-3">
                      <label htmlFor={`reject-reason-${report.id}`} className="block text-xs font-medium text-slate-700">
                        Reason for rejection (optional)
                      </label>
                      <textarea
                        id={`reject-reason-${report.id}`}
                        rows={2}
                        value={rejectReason}
                        onChange={(e) => setRejectReason(e.target.value)}
                        className="w-full rounded-lg border border-slate-300 px-3 py-2 text-sm"
                        placeholder="e.g. Vendor showed proof of attendance; client mistaken"
                      />
                      <button
                        type="button"
                        onClick={() => handleReject(report)}
                        disabled={busy}
                        className="rounded-lg bg-rose-600 px-3 py-2 text-sm font-medium text-white hover:bg-rose-700 disabled:opacity-50"
                      >
                        {busy ? 'Rejecting.' : 'Confirm Rejection'}
                      </button>
                    </div>
                  )}
                </li>
              );
            })}
          </ul>
        </div>

        <ConfirmDialog
          open={Boolean(confirmReport)}
          title={`Confirm this report for ${confirmReport?.vendorName || 'this vendor'}?`}
          confirmLabel="Confirm report"
          tone="primary"
          onCancel={() => setConfirmReport(null)}
          onConfirm={() => handleConfirm(confirmReport)}
        >
          {confirmReport?.incidentType === 'NO_SHOW'
            ? 'This records a confirmed missed event.'
            : 'This confirms the reported incident.'}
        </ConfirmDialog>
      </div>
    </Layout>
  );
}
