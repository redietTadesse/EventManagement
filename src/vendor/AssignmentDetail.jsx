import { useEffect, useState } from 'react';
import { useParams, useNavigate, Link } from 'react-router-dom';
import Layout from '../components/Layout';
import { createPortal, flushSync } from 'react-dom';
import { proposalDateRange, proposalLabel } from '../utils/proposalReview';
import StatusBadge from '../components/StatusBadge';
import EventIssues from '../components/EventIssues';
import { useApp } from '../context/AppContext';
import FaydaVerification, { useFaydaStatus } from './FaydaVerification';

function CrewBrief({ assignment }) {
  const dates = proposalDateRange({ eventDate: assignment.eventDate, endDate: assignment.eventEndDate });
  return <article className="crew-brief"><header><small>AICC · Vendor work order</small><h2>{assignment.eventName}</h2><p>{assignment.vendorName} · {proposalLabel(assignment.serviceCategory)}</p></header>
    <dl>{[['Event dates', dates], ['Venue', assignment.eventVenue], ['Expected guests', assignment.expectedAttendees], ['Seating', proposalLabel(assignment.tableSetup)], ['Coordinator', assignment.coordinator?.name]].map(([label,value]) =>
      <div key={label}><dt>{label}</dt><dd>{value ?? 'To be confirmed'}</dd></div>)}</dl>
    <h3>Service instructions</h3><p className="whitespace-pre-wrap">{assignment.serviceOrder || 'Contact the handling coordinator for service instructions.'}</p>
  </article>;
}

export default function AssignmentDetail() {
  const { id } = useParams();
  const navigate = useNavigate();
  const { fetchMyAssignment, respondToAssignment } = useApp();

  const [printCopy, setPrintCopy] = useState(null);
  useEffect(() => {
    const finish = () => setPrintCopy(null);
    window.addEventListener('afterprint', finish);
    return () => window.removeEventListener('afterprint', finish);
  }, []);
  const [assignment, setAssignment] = useState(null);
  const isPending = assignment?.status === 'PENDING';
  const needsIdentityCheck = isPending && !assignment.reconfirmation;
  const faydaStatus = useFaydaStatus(needsIdentityCheck);
  const restricted = needsIdentityCheck && faydaStatus.data.required && !faydaStatus.data.verifiedAt;
  const [loading, setLoading] = useState(true);
  const [error, setError] = useState('');
  const [submitting, setSubmitting] = useState(false);
  const [declineMode, setDeclineMode] = useState(false);
  const [declineReason, setDeclineReason] = useState('');

  const load = async () => {
    setLoading(true);
    setAssignment(null);
    try {
      const data = await fetchMyAssignment(id);
      setAssignment(data);
      setError('');
    } catch (err) {
      setError(err.response?.data?.message || 'Failed to load assignment');
    } finally {
      setLoading(false);
    }
  };

  useEffect(() => { load(); /* eslint-disable-next-line */ }, [id]);

  const handleAccept = async () => {
    setSubmitting(true);
    setError('');
    try {
      await respondToAssignment(id, 'ACCEPTED', null);
      await load();
    } catch (err) {
      const raw = err.response?.data;
      setError((raw && (raw.message || raw.code)) || 'Failed to accept assignment');
    } finally {
      setSubmitting(false);
    }
  };

  const handleDecline = async () => {
    if (!declineReason.trim()) {
      setError('Please provide a reason for declining.');
      return;
    }
    setSubmitting(true);
    setError('');
    try {
      await respondToAssignment(id, 'DECLINED', declineReason);
      await load();
      setDeclineMode(false);
    } catch (err) {
      const raw = err.response?.data;
      setError((raw && (raw.message || raw.code)) || 'Failed to decline assignment');
    } finally {
      setSubmitting(false);
    }
  };

  if (loading) {
    return (
      <Layout title="Assignment">
        <div className="text-center py-10 text-gray-500">Loading…</div>
      </Layout>
    );
  }

  if (error && !assignment) {
    return (
      <Layout title="Assignment">
        <div className="bg-red-100 text-red-700 p-4 rounded-lg">{error}</div>
        <button onClick={() => navigate('/vendor/assignments')} className="mt-4 text-indigo-600 text-sm">
          ← Back to assignments
        </button>
      </Layout>
    );
  }

  const crewReady = assignment?.status === 'ACCEPTED' && !['CANCELLED','CLOSED','COMPLETED'].includes(assignment.eventStatus);

  return (
    <Layout title="Assignment">
      <div className="max-w-3xl mx-auto space-y-6">
        <div className="flex flex-wrap items-center gap-3 sm:gap-4">
          <Link to="/vendor/assignments" className="text-gray-500 hover:text-gray-700">
            ← Back
          </Link>
          <h1 className="min-w-0 flex-1 text-2xl font-bold text-gray-800">{assignment?.eventName}</h1>
          <StatusBadge status={assignment.status} />
        </div>

        {isPending && <section className="preference-summary"><h2>Review your offer</h2>
          {assignment.selectionReason === 'CLIENT_PREFERRED' && <p>The client asked AICC to approach your company for this service.</p>}
          {assignment.expiresAt && <p>Respond by <strong>{new Date(assignment.expiresAt).toLocaleString()}</strong>.</p>}
        </section>}
        {crewReady && <section className="crew-action"><div><h2>Prepare your crew</h2><p>Take the confirmed dates, venue and service instructions to your team.</p></div><button type="button" className="btn-outline" onClick={() => { flushSync(() => setPrintCopy(assignment)); window.print(); }}>Print crew brief</button>
          {printCopy && createPortal(<div className="crew-print"><CrewBrief assignment={printCopy} /></div>, document.body)}
        </section>}
        {error && <div className="bg-red-100 text-red-700 p-3 rounded-lg">{error}</div>}
        {assignment?.eventId && ['ACCEPTED', 'COMPLETED'].includes(assignment.status) && (
          <EventIssues key={assignment.id} eventId={assignment.eventId} assignmentId={assignment.id}
            canReport={assignment.status === 'ACCEPTED' && !['CANCELLED', 'CLOSED', 'COMPLETED'].includes(assignment.eventStatus)} />
        )}

        <div className="bg-white rounded-xl shadow p-6 space-y-4">
          <h3 className="font-semibold text-gray-800">Event details</h3>
          <p className="text-sm text-gray-600">Handled by {assignment.coordinator?.name || 'Coordinator assignment pending'}</p>
          <div className="grid grid-cols-1 gap-4 text-sm sm:grid-cols-2">
            <div>
              <p className="text-gray-500">Date</p>
              <p className="font-medium">{proposalDateRange({ eventDate: assignment.eventDate, endDate: assignment.eventEndDate })}</p>
            </div>
            <div>
              <p className="text-gray-500">Venue</p>
              <p className="font-medium">{assignment?.eventVenue || '—'}</p>
            </div>
            <div>
              <p className="text-gray-500">Client</p>
              <p className="font-medium">{assignment?.eventClientName || '—'}</p>
            </div>
            <div>
              <p className="text-gray-500">Expected attendees</p>
              <p className="font-medium">{assignment?.expectedAttendees ?? '—'}</p>
            </div>
          </div>
        </div>

        <div className="bg-white rounded-xl shadow p-6 space-y-4">
          <h3 className="font-semibold text-gray-800">Your service</h3>
          <div className="grid grid-cols-1 gap-4 text-sm sm:grid-cols-2">
            <div>
              <p className="text-gray-500">Category</p>
              <p className="font-medium">{assignment?.serviceCategory?.toUpperCase()}</p>
            </div>
            <div>
              <p className="text-gray-500">Assigned at</p>
              <p className="font-medium">
                {assignment?.assignedAt ? new Date(assignment.assignedAt).toLocaleString() : '—'}
              </p>
            </div>
            {assignment?.serviceOrder && (
              <div className="col-span-2">
                <p className="text-gray-500">Service instructions</p>
                <p className="font-medium whitespace-pre-wrap">{assignment.serviceOrder}</p>
              </div>
            )}
            {assignment?.respondedAt && (
              <div>
                <p className="text-gray-500">Responded at</p>
                <p className="font-medium">{new Date(assignment.respondedAt).toLocaleString()}</p>
              </div>
            )}
            {assignment?.declineReason && (
              <div className="col-span-2">
                <p className="text-gray-500">Decline reason</p>
                <p className="font-medium">{assignment.declineReason}</p>
              </div>
            )}
          </div>
        </div>

        {restricted && <FaydaVerification status={faydaStatus}/>}
        {isPending && !declineMode && (
          <div className="bg-white rounded-xl shadow p-6 flex flex-col gap-3 sm:flex-row">
            <button
              onClick={handleAccept}
              disabled={submitting || restricted || (needsIdentityCheck && faydaStatus.loading)}
              className="flex-1 bg-indigo-600 hover:bg-indigo-700 text-white font-medium py-2.5 rounded-lg transition disabled:opacity-50"
            >
              {submitting ? 'Processing…' : 'Accept assignment'}
            </button>
            <button
              onClick={() => setDeclineMode(true)}
              disabled={submitting}
              className="flex-1 bg-red-100 text-red-700 hover:bg-red-200 font-medium py-2.5 rounded-lg transition disabled:opacity-50"
            >
              Decline
            </button>
          </div>
        )}

        {isPending && declineMode && (
          <div className="bg-white rounded-xl shadow p-6 space-y-3">
            <label className="block text-sm font-medium text-gray-700">
              Reason for declining
            </label>
            <textarea
              rows="3"
              value={declineReason}
              onChange={(e) => setDeclineReason(e.target.value)}
              className="w-full px-4 py-2 border border-gray-300 rounded-lg focus:ring-indigo-500 focus:border-indigo-500"
              placeholder="Fully booked on this date, equipment unavailable, etc."
            />
            <div className="flex flex-col gap-3 sm:flex-row">
              <button
                onClick={() => { setDeclineMode(false); setDeclineReason(''); }}
                disabled={submitting}
                className="flex-1 border border-gray-300 text-gray-700 font-medium py-2.5 rounded-lg hover:bg-gray-50"
              >
                Cancel
              </button>
              <button
                onClick={handleDecline}
                disabled={submitting}
                className="flex-1 bg-red-600 hover:bg-red-700 text-white font-medium py-2.5 rounded-lg transition disabled:opacity-50"
              >
                {submitting ? 'Declining…' : 'Confirm decline'}
              </button>
            </div>
          </div>
        )}

        {!isPending && (
          <div className="bg-white rounded-xl shadow p-6 text-center text-gray-500 text-sm">
            This assignment is <strong>{assignment?.status?.toLowerCase()}</strong>. {crewReady ? 'Your crew brief is ready above.' : ''}
            <div className="mt-3">
              <Link to="/vendor/assignments" className="text-indigo-600 hover:underline">
                Back to all assignments →
              </Link>
            </div>
          </div>
        )}
      </div>
    </Layout>
  );
}
