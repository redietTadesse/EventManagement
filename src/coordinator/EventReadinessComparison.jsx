import { useEffect, useState } from 'react';
import { Link } from 'react-router-dom';
import { ArrowLeftIcon, ArrowPathIcon } from '@heroicons/react/24/outline';
import PageHeader from '../components/PageHeader';
import StatusBadge from '../components/StatusBadge';
import api from '../api/axios';
import { formatEventRange, venueReservation } from './eventDetailModel';
import './eventComparison.css';

export const MAX_COMPARED_EVENTS = 4;

const criteria = [
  { key: 'venue', title: 'Venue reservation', tab: 'overview' },
  { key: 'vendors', title: 'Vendor commitments', tab: 'vendors' },
  { key: 'tasks', title: 'Preparation tasks', tab: 'tasks' },
  { key: 'issues', title: 'Unresolved issues', tab: 'issues' },
];

function summarize(event, checks, loading) {
  const unavailable = () => ({ label: loading ? 'Checking…' : 'Could not verify', tone: 'unknown' });
  const reservation = Array.isArray(checks?.bookings)
    ? venueReservation(checks.bookings, event.id, event.eventDate, event.endDate) : null;
  const venue = !event.venueId ? { label: 'Venue unassigned', tone: 'attention' }
    : !reservation ? unavailable()
    : !reservation.requiredDays ? { label: 'Event dates unavailable', tone: 'unknown' }
    : { label: `${reservation.confirmedDates.length} of ${reservation.requiredDays} event days booked`,
      tone: reservation.complete ? 'ready' : 'attention' };
  const progress = checks?.progress;
  const vendors = progress ? {
    label: progress.totalRequiredVendors
      ? `${progress.confirmedVendors} of ${progress.totalRequiredVendors} confirmed` : 'No vendors required',
    detail: progress.pendingVendors ? `${progress.pendingVendors} awaiting reply` : '',
    tone: progress.confirmedVendors === progress.totalRequiredVendors ? 'ready' : 'attention',
  } : unavailable();
  const tasks = progress ? {
    label: progress.totalChecklistItems
      ? `${progress.completedChecklistItems} of ${progress.totalChecklistItems} complete` : 'No tasks recorded',
    tone: progress.totalChecklistItems === 0 ? 'unknown'
      : progress.completedChecklistItems === progress.totalChecklistItems ? 'ready' : 'attention',
  } : unavailable();
  const issues = Array.isArray(checks?.issues) ? {
    label: checks.issues.length ? `${checks.issues.length} unresolved` : 'No unresolved issues',
    detail: checks.issues.some(issue => issue.priority === 'URGENT') ? 'Includes urgent issues' : '',
    tone: checks.issues.length ? 'attention' : 'ready',
  } : unavailable();
  return { venue, vendors, tasks, issues };
}

export default function EventReadinessComparison({ events, missingCount, onBack }) {
  const [result, setResult] = useState({ loading: true, checks: {} });
  const [reload, setReload] = useState(0);
  const selection = events.map(event => `${event.id}:${event.venueId ?? ''}`).join(',');

  useEffect(() => {
    if (!selection) return;
    const controller = new AbortController();
    const options = { signal: controller.signal };
    const selectionPairs = selection.split(',').map(pair => pair.split(':'));
    const venueIds = [...new Set(selectionPairs.map(([, venueId]) => venueId).filter(Boolean))];
    const request = path => api.get(path, options).then(response => response.data).catch(() => null);

    setResult({ loading: true, checks: {} });
    const bookingRequests = new Map(venueIds.map(id => [id, request(`/venues/${id}/bookings`)]));
    const outstanding = request('/issues');
    Promise.all(selectionPairs.map(async ([id, venueId]) => {
      const [progress, bookings, issues] = await Promise.all([
        request(`/events/${id}/readiness`), bookingRequests.get(venueId), outstanding,
      ]);
      return [id, {
        progress: typeof progress?.totalRequiredVendors === 'number' ? progress : null,
        bookings,
        issues: Array.isArray(issues) ? issues.filter(issue => String(issue.eventId) === id && issue.status !== 'RESOLVED') : null,
      }];
    })).then(entries => {
      if (!controller.signal.aborted) setResult({ loading: false, checks: Object.fromEntries(entries) });
    });
    return () => controller.abort();
  }, [selection, reload]);

  const rows = events.map(event => ({ event, checks: summarize(event, result.checks[event.id], result.loading) }));
  const hasUnknown = rows.some(row => Object.values(row.checks).some(check => check.label === 'Could not verify'));

  return <div className="readiness-workspace space-y-4">
    <button type="button" className="readiness-back" onClick={onBack}><ArrowLeftIcon aria-hidden="true" />Back to events</button>
    <PageHeader title="Compare event readiness"
      subtitle="Compare confirmed venue days, vendor replies, preparation tasks, and issues before deciding where to follow up."
      action={events.length >= 2 && <button type="button" className="btn-outline" disabled={result.loading}
        onClick={() => setReload(value => value + 1)}><ArrowPathIcon className="h-4 w-4" aria-hidden="true" />Refresh checks</button>} />
    {missingCount > 0 && <p role="status" className="readiness-message">Some selected events are unavailable.</p>}
    {events.length < 2 ? <p className="readiness-message">Select at least two available events to compare.</p> : <>
      {result.loading && <p role="status" className="readiness-message">Checking current preparation records…</p>}
      {hasUnknown && <p role="status" className="readiness-message">Some checks couldn’t load. The available results are shown below.</p>}
      <div className="readiness-matrix" role="region" aria-label="Side-by-side event readiness" tabIndex={0}>
        <table>
          <thead><tr>
            <th scope="col">Check</th>
            {rows.map(({ event }) => <th scope="col" key={event.id}>
              <Link to={`/coordinator/events/${event.id}`} className="readiness-event-name">{event.name || `Event #${event.id}`}</Link>
              <span className="readiness-meta">{formatEventRange(event.eventDate, event.endDate)}</span>
              <span className="readiness-meta">{event.coordinator?.name || 'Unassigned'}</span>
              <StatusBadge status={event.status} />
            </th>)}
          </tr></thead>
          <tbody>{criteria.map(({ key, title, tab }) => <tr key={key}>
            <th scope="row">{title}</th>
            {rows.map(({ event, checks }) => <td key={event.id}>
              <Link className="readiness-check" data-tone={checks[key].tone}
                to={`/coordinator/events/${event.id}?tab=${tab}`}
                aria-label={`${event.name || `Event #${event.id}`}, ${title}: ${checks[key].label}`}>
                <span className="readiness-dot" aria-hidden="true" />
                <span>{checks[key].label}{checks[key].detail && <small>{checks[key].detail}</small>}</span>
              </Link>
            </td>)}
          </tr>)}</tbody>
        </table>
      </div>
    </>}
  </div>;
}
