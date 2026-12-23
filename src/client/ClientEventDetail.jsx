import { useEffect, useState } from 'react';
import { useParams, useNavigate } from 'react-router-dom';
import Layout from '../components/Layout';
import StatusBadge from '../components/StatusBadge';
import { statusLabel } from '../utils/status';
import { proposalLabel } from '../utils/proposalReview';
import VendorRatingForm from '../components/VendorRatingForm';
import NoShowReportButton from '../components/NoShowReportButton';
import { useApp } from '../context/AppContext';
import api from '../api/axios';

export default function ClientEventDetail() {
  const { id } = useParams();
  const navigate = useNavigate();
  const { fetchAssignmentsForEvent } = useApp();

  const [event, setEvent] = useState(null);
  const [assignments, setAssignments] = useState([]);
  const [loading, setLoading] = useState(true);
  const [error, setError] = useState('');
  const [incidentReports, setIncidentReports] = useState([]);

  useEffect(() => {
    const loadEvent = async () => {
      setLoading(true);
      setEvent(null);
      setAssignments([]);
      setIncidentReports([]);
      try {
        const { data } = await api.get(`/events/${id}`);
        setEvent(data);
        const assignmentsData = await fetchAssignmentsForEvent(data.id);
        setAssignments(assignmentsData || []);
        try {
          const reportResponse = await api.get(`/events/${data.id}/reports`);
          setIncidentReports(Array.isArray(reportResponse.data) ? reportResponse.data : []);
        } catch {
          setIncidentReports([]);
        }

        setError('');
      } catch (err) {
        setError(err.response?.data?.message || 'Failed to load event details');
      } finally {
        setLoading(false);
      }
    };

    loadEvent();
  }, [id, fetchAssignmentsForEvent]);

  if (loading) {
    return (
      <Layout title="Event Detail">
        <div className="text-center py-10 text-gray-500">Loading…</div>
      </Layout>
    );
  }

  if (error && !event) {
    return (
      <Layout title="Event Detail">
        <div className="bg-red-100 text-red-700 p-4 rounded-lg">{error}</div>
        <button onClick={() => navigate('/client/events')} className="mt-4 text-indigo-600 text-sm">
          ← Back to events
        </button>
      </Layout>
    );
  }

  const eventData = event || {};
  const assignmentsByCategory = assignments.reduce((acc, assignment) => {
    const category = assignment.serviceCategory || 'Unknown';
    if (!acc[category]) {
      acc[category] = [];
    }
    acc[category].push(assignment);
    return acc;
  }, {});

  const eventIsCompleted = eventData.status === 'COMPLETED';

  const acceptedAssignments = assignments.filter(a => a.status === 'ACCEPTED');
  const completedAssignments = assignments.filter(a => a.status === 'COMPLETED');
  const pendingAssignments = assignments.filter(a => a.status === 'PENDING');

  // Rateable only when the EVENT itself is completed (advisor requirement).
  // Still requires the assignment to be COMPLETED to match the backend guard.
  const reviewableAssignments = eventIsCompleted
    ? completedAssignments.filter(a => a.vendorId)
    : [];

  // Reportable: any vendor assigned to this completed event.
  const reportableAssignments = eventIsCompleted
    ? assignments.filter(a => a.vendorId && ['ACCEPTED', 'COMPLETED'].includes(a.status))
    : [];

  const latestNoShowByVendor = new Map();
  for (const report of incidentReports) {
    if (report.incidentType !== 'NO_SHOW') continue;
    if (!latestNoShowByVendor.has(report.vendorId)) latestNoShowByVendor.set(report.vendorId, report);
  }

  const refreshIncidentReports = async (eventId) => {
    try {
      const { data } = await api.get(`/events/${eventId}/reports`);
      setIncidentReports(Array.isArray(data) ? data : []);
    } catch {
      // The report submission succeeded; keep the last known status if refresh fails.
    }
  };

  return (
    <Layout title="Event Detail">
      <div className="max-w-6xl mx-auto space-y-6">
        <div className="flex items-center gap-4">
          <button onClick={() => navigate(-1)} className="text-gray-500 hover:text-gray-700">
            ← Back
          </button>
          <h1 className="text-2xl font-bold text-gray-800">
            {eventData.name || (event?.eventType ? proposalLabel(event.eventType) : 'Event details')}
          </h1>
          {eventData.status && <StatusBadge status={eventData.status} />}
        </div>

        {error && <div className="bg-red-100 text-red-700 p-3 rounded-lg">{error}</div>}

        {/* Event Details */}
        <div className="bg-white rounded-xl shadow p-6 space-y-4">
          <h3 className="font-semibold text-gray-800">Event Information</h3>
          <div className="grid grid-cols-2 md:grid-cols-4 gap-4 text-sm">
            <div>
              <p className="text-gray-500">Date</p>
              <p className="font-medium">{event?.eventDate}</p>
            </div>
            <div>
              <p className="text-gray-500">Venue</p>
              <p className="font-medium">{eventData.venue || event?.venue || '—'}</p>
            </div>
            <div>
              <p className="text-gray-500">Expected Attendees</p>
              <p className="font-medium">{event?.expectedAttendees ?? '—'}</p>
            </div>
            <div>
              <p className="text-gray-500">Handled by</p>
              <p className="font-medium">{event?.coordinator?.name || 'Coordinator assignment pending'}</p>
            </div>
            <div>
              <p className="text-gray-500">Status</p>
              <p className="font-medium">{eventData.status || event?.status || '—'}</p>
            </div>
          </div>
          {event?.requirements && (
            <div>
              <p className="text-gray-500">Requirements</p>
              <p className="font-medium mt-1">{event.requirements}</p>
            </div>
          )}
        </div>

        {/* Post-event: rating + no-show reports — only visible when the event is COMPLETED */}
        {eventIsCompleted && (reviewableAssignments.length > 0 || reportableAssignments.length > 0) && (
          <section className="surface space-y-4 p-5 sm:p-6" aria-labelledby="vendor-reviews-title">
            <div>
              <h2 id="vendor-reviews-title" className="font-semibold text-slate-900">
                Post-event: rate vendors &amp; report no-shows
              </h2>
              <p className="mt-1 text-sm text-slate-600">
                The event is complete. Rate the vendors who delivered services, and report any
                vendor who failed to show up. No-show reports are reviewed by a coordinator before
                any action is taken.
              </p>
            </div>

            {reviewableAssignments.length > 0 && (
              <div className="grid gap-3 lg:grid-cols-2">
                {reviewableAssignments.map(assignment => (
                  <VendorRatingForm
                    key={`rate-${assignment.id}`}
                    assignment={assignment}
                    onSaved={saved =>
                      setAssignments(items => items.map(item => (item.id === saved.id ? saved : item)))
                    }
                  />
                ))}
              </div>
            )}

            {reportableAssignments.length > 0 && (
              <div className="space-y-2 border-t border-slate-200 pt-4">
                <p className="text-xs font-medium uppercase tracking-wide text-slate-500">
                  Report a no-show
                </p>
                {reportableAssignments.map(assignment => {
                  const report = latestNoShowByVendor.get(assignment.vendorId);
                  const status = report?.status;
                  return (
                    <div key={assignment.id} className="space-y-2">
                      {status === 'PENDING' && (
                        <p className="rounded-lg border border-amber-200 bg-amber-50 p-3 text-xs text-amber-800">
                          No-show report for <strong>{assignment.vendorName}</strong> - awaiting coordinator review.
                        </p>
                      )}
                      {status === 'CONFIRMED' && (
                        <p className="rounded-lg border border-indigo-200 bg-indigo-50 p-3 text-xs text-indigo-800">
                          No-show report for <strong>{assignment.vendorName}</strong> - confirmed by a coordinator.
                        </p>
                      )}
                      {status === 'REJECTED' && (
                        <p className="rounded-lg border border-slate-200 bg-slate-50 p-3 text-xs text-slate-700">
                          Your earlier no-show report for <strong>{assignment.vendorName}</strong> was reviewed and dismissed
                          {report.reviewNotes ? `: ${report.reviewNotes}` : '.'}
                        </p>
                      )}
                      {(!report || status === 'REJECTED') && (
                        <NoShowReportButton
                          key={`ns-${assignment.id}`}
                          eventId={eventData.id}
                          assignment={assignment}
                          onReported={() => refreshIncidentReports(eventData.id)}
                        />
                      )}
                    </div>
                  );
                })}
              </div>
            )}
          </section>
        )}

        {/* Assignment Summary */}
        <div className="grid grid-cols-3 gap-4">
          <div className="bg-white rounded-xl shadow p-4">
            <p className="text-sm text-gray-500">Pending</p>
            <p className="text-2xl font-bold text-yellow-600">{pendingAssignments.length}</p>
          </div>
          <div className="bg-white rounded-xl shadow p-4">
            <p className="text-sm text-gray-500">Accepted</p>
            <p className="text-2xl font-bold text-indigo-600">{acceptedAssignments.length}</p>
          </div>
          <div className="bg-white rounded-xl shadow p-4">
            <p className="text-sm text-gray-500">Completed</p>
            <p className="text-2xl font-bold text-indigo-600">{completedAssignments.length}</p>
          </div>
        </div>

        {/* Vendor Assignments by Category */}
        {assignments.length > 0 && (
          <div className="bg-white rounded-xl shadow overflow-hidden">
            <div className="px-6 py-4 border-b border-gray-100">
              <h3 className="font-medium text-gray-800">Vendor Assignments</h3>
            </div>
            <div className="divide-y divide-gray-100">
              {Object.entries(assignmentsByCategory).map(([category, categoryAssignments]) => (
                <div key={category} className="p-4">
                  <div className="flex items-center justify-between mb-3">
                    <h4 className="font-medium text-gray-800">{category}</h4>
                    <span className="text-sm text-gray-500">
                      {categoryAssignments.length} assignment(s)
                    </span>
                  </div>
                  <div className="space-y-2">
                    {categoryAssignments.map(assignment => (
                      <div key={assignment.id} className="flex items-center justify-between bg-gray-50 rounded-lg p-3">
                        <div className="flex items-center gap-3">
                          <StatusBadge status={assignment.status} />
                          <div>
                            <p className="text-sm font-medium text-gray-800">
                              {assignment.vendorName || 'Unassigned'}
                            </p>
                            <p className="text-xs text-gray-500">
                              {statusLabel(assignment.status)}
                              {assignment.respondedAt && ` · ${new Date(assignment.respondedAt).toLocaleDateString()}`}
                            </p>
                          </div>
                        </div>
                      </div>
                    ))}
                  </div>
                </div>
              ))}
            </div>
          </div>
        )}

        {assignments.length === 0 && eventData.status === 'EVENT_CREATED' && (
          <div className="bg-indigo-50 border border-indigo-200 rounded-xl p-4">
            <p className="text-sm text-indigo-800">
              <strong>Note:</strong> Vendors are being assigned to this event. Check back later to see vendor assignments.
            </p>
          </div>
        )}

        {/* Proposal Information */}
        {event?.proposal && (
          <div className="bg-white rounded-xl shadow p-6 space-y-4">
            <h3 className="font-semibold text-gray-800">Proposal Details</h3>
            <div className="grid grid-cols-2 gap-4 text-sm">
              <div>
                <p className="text-gray-500">Venue</p>
                <p className="font-medium">{event.proposal.venue}</p>
              </div>
              <div>
                <p className="text-gray-500">Price</p>
                <p className="font-medium">ETB {event.proposal.price}</p>
              </div>
            </div>
            {event.proposal.terms && (
              <div>
                <p className="text-gray-500">Terms</p>
                <p className="font-medium mt-1">{event.proposal.terms}</p>
              </div>
            )}
          </div>
        )}
      </div>
    </Layout>
  );
}