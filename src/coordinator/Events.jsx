import { useCallback, useEffect, useRef, useState } from 'react';
import { Link, useSearchParams } from 'react-router-dom';
import Layout from '../components/Layout';
import PageHeader from '../components/PageHeader';
import { MagnifyingGlassIcon, ArrowPathIcon, CalendarDaysIcon, BuildingOffice2Icon, ArrowUpRightIcon, UserCircleIcon } from '@heroicons/react/24/outline';
import StatusBadge from '../components/StatusBadge';
import ResponsiveTable from '../components/ResponsiveTable';
import EmptyState from '../components/EmptyState';
import api from '../api/axios';
import { eventPage } from '../utils/eventPages';
import EventPageControls from '../components/EventPageControls';
import { useApp } from '../context/AppContext';
import EventReadinessComparison, { MAX_COMPARED_EVENTS } from './EventReadinessComparison';

const EVENT_STATUS_OPTIONS = [
  { value: 'EVENT_CREATED', label: 'Event created' },
  { value: 'AWAITING_VENDORS', label: 'Waiting for vendors' },
  { value: 'NEEDS_COORDINATOR', label: 'Needs coordinator' },
  { value: 'CONFIRMED', label: 'Confirmed' },
  { value: 'COMPLETED', label: 'Completed' },
  { value: 'CANCELLED', label: 'Cancelled' },
  { value: 'CLOSED', label: 'Closed' },
];

const asDateOnly = (value) => (typeof value === 'string' ? value.slice(0, 10) : '');

const formatEventDate = (value) => {
  const dateOnly = asDateOnly(value);
  if (!dateOnly) return 'Date not set';

  const [year, month, day] = dateOnly.split('-').map(Number);
  if (!year || !month || !day) return dateOnly;
  return new Intl.DateTimeFormat(undefined, {
    year: 'numeric',
    month: 'short',
    day: 'numeric',
  }).format(new Date(year, month - 1, day));
};

export default function Events() {
  const { state } = useApp();
  const [params, setParams] = useSearchParams();
  const comparisonKey = params.get('compare') ?? '';
  const [selectedIds, setSelectedIds] = useState([]);
  const [previewId, setPreviewId] = useState(null);
  const [search, setSearch] = useState('');
  const [ownership, setOwnership] = useState('all');
  const [pageNumber, setPageNumber] = useState(1);
  const [events, setEvents] = useState([]);
  const [loading, setLoading] = useState(true);
  const [loadError, setLoadError] = useState('');
  const [dateFrom, setDateFrom] = useState('');
  const [dateTo, setDateTo] = useState('');
  const [statusFilter, setStatusFilter] = useState('');
  const requestController = useRef(null);
  useEffect(() => { setPageNumber(1); }, [ownership, dateFrom, dateTo, statusFilter, search]);

  const loadEvents = useCallback(async () => {
    requestController.current?.abort();
    const controller = new AbortController();
    requestController.current = controller;
    setLoading(true);
    setLoadError('');

    try {
      const response = await api.get('/events', { signal: controller.signal });
      if (!Array.isArray(response.data)) {
        throw new Error('The events service returned an unexpected response.');
      }
      if (!controller.signal.aborted) setEvents(response.data);
    } catch (error) {
      if (!controller.signal.aborted) {
        setLoadError(error.response?.data?.message || error.message || 'Could not load events.');
      }
    } finally {
      if (!controller.signal.aborted) setLoading(false);
    }
  }, []);

  useEffect(() => {
    loadEvents();
    return () => requestController.current?.abort();
  }, [loadEvents]);

  const filteredEvents = events.filter(event => {
    if (!`${event.name || ''} ${event.clientName || ''} ${event.venue || ''} ${event.id}`.toLowerCase().includes(search.trim().toLowerCase())) return false;
    const eventStart = asDateOnly(event.eventDate);
    const eventEnd = asDateOnly(event.endDate) || eventStart;

    // Date filters match events whose date range overlaps the selected range.
    if ((dateFrom || dateTo) && !eventStart) return false;
    if (dateFrom && eventEnd < dateFrom) return false;
    if (dateTo && eventStart > dateTo) return false;
    if (statusFilter && event.status !== statusFilter) return false;
    if (ownership === 'mine' && String(event.coordinator?.id) !== String(state.currentUser?.id)) return false;
    if (ownership === 'unassigned' && event.coordinator) return false;
    return true;
  });

  const invalidDateRange = dateFrom && dateTo && dateFrom > dateTo;
  const page = eventPage(filteredEvents, pageNumber);
  const preview = !invalidDateRange && !loading && !loadError
    ? page.rows.find(event => event.id === previewId) || page.rows[0] : null;
  const comparedIds = [...new Set(comparisonKey.split(',').filter(id => /^\d+$/.test(id)))].slice(0, MAX_COMPARED_EVENTS);
  const comparedEvents = comparedIds.map(id => events.find(event => String(event.id) === id)).filter(Boolean);

  function toggleSelection(eventId) {
    const id = String(eventId);
    setSelectedIds(previous => previous.includes(id) ? previous.filter(value => value !== id)
      : previous.length < MAX_COMPARED_EVENTS ? [...previous, id] : previous);
  }

  if (comparisonKey && !loading && !loadError) {
    return <Layout title="Compare event readiness">
      <EventReadinessComparison key={comparisonKey} events={comparedEvents} missingCount={comparedIds.length - comparedEvents.length}
        onBack={() => {
          setSelectedIds(comparedEvents.map(event => String(event.id)));
          setParams({}, { replace: true });
        }} />
    </Layout>;
  }

  return (
    <Layout title="Events">
      <div className="event-register">
        <PageHeader title="Events" action={<button type="button" onClick={loadEvents} disabled={loading} className="btn-outline"><ArrowPathIcon className="h-4 w-4" />Refresh</button>} />
        <div className="event-filters">
          <div className="flex flex-wrap gap-3">
            <label className="flex min-w-48 flex-1 flex-col gap-1 text-xs font-medium text-slate-600">
              Search events
              <span className="relative">
                <MagnifyingGlassIcon aria-hidden="true" className="pointer-events-none absolute left-2.5 top-1/2 h-4 w-4 -translate-y-1/2" />
                <input type="search" className="w-full pl-8" value={search}
                  onChange={e => setSearch(e.target.value)} placeholder="Event, client, venue or ID" />
              </span>
            </label>
            <label className="flex flex-col gap-1 text-xs font-medium text-slate-600">
              Handling coordinator
              <select value={ownership} onChange={(event) => setOwnership(event.target.value)}
                className="rounded-lg border border-slate-200 px-3 py-2 text-sm">
                <option value="all">All events</option>
                <option value="mine">My events</option>
                <option value="unassigned">Unassigned events</option>
              </select>
            </label>
            <label className="flex flex-col gap-1 text-xs font-medium text-slate-600">
              From date
              <input
                type="date"
                value={dateFrom}
                onChange={(event) => setDateFrom(event.target.value)}
                className="px-3 py-2 border border-slate-200 rounded-lg text-sm font-normal text-slate-800"
              />
            </label>
            <label className="flex flex-col gap-1 text-xs font-medium text-slate-600">
              To date
              <input
                type="date"
                value={dateTo}
                onChange={(event) => setDateTo(event.target.value)}
                className="px-3 py-2 border border-slate-200 rounded-lg text-sm font-normal text-slate-800"
              />
            </label>
            <label className="flex flex-col gap-1 text-xs font-medium text-slate-600">
              Status
              <select value={statusFilter} onChange={(event) => setStatusFilter(event.target.value)}>
                <option value="">All stages</option>
                {EVENT_STATUS_OPTIONS.map(({ value, label }) => <option key={value} value={value}>{label}</option>)}
              </select>
            </label>
            <button
              type="button"
              onClick={() => { setDateFrom(''); setDateTo(''); setStatusFilter(''); setOwnership('all'); setSearch(''); }}
              className="self-end px-3 py-2 text-sm text-slate-500 hover:text-slate-700"
            >
              Clear
            </button>
          </div>
          {invalidDateRange && (
            <p role="alert" className="mt-3 text-sm text-rose-700">From date must be on or before To date.</p>
          )}
        </div>

        <div className={`event-register-grid ${preview ? 'has-preview' : ''}`}>
        <section className="event-list" aria-label="Event records">
          {!loading && !loadError && events.length > 0 && (
            <div className="event-list-toolbar">
              <div>
                <h2>{filteredEvents.length} {filteredEvents.length === 1 ? 'event' : 'events'}</h2>
                <p aria-live="polite">{selectedIds.length ? `${selectedIds.length} of ${MAX_COMPARED_EVENTS} selected` : `Select 2–${MAX_COMPARED_EVENTS} to compare`}</p>
              </div>
              <div className="flex flex-wrap items-center gap-2">
                {selectedIds.length > 0 && <button type="button" className="event-clear-selection" onClick={() => setSelectedIds([])}>Clear selection</button>}
                <button type="button" className={selectedIds.length >= 2 ? 'btn-primary' : 'btn-outline'} disabled={selectedIds.length < 2}
                  onClick={() => setParams({ compare: selectedIds.join(',') })}>Compare readiness</button>
              </div>
            </div>
          )}
          {loading ? (
            <div role="status" className="py-12 text-center text-sm text-slate-500">Loading events…</div>
          ) : loadError ? (
            <div role="alert" className="flex flex-col items-center gap-3 px-4 py-12 text-center">
              <p className="text-sm text-rose-700">{loadError}</p>
              <button
                type="button"
                onClick={loadEvents}
                className="rounded-lg bg-indigo-600 px-4 py-2 text-sm font-medium text-white hover:bg-indigo-700"
              >
                Retry
              </button>
            </div>
          ) : invalidDateRange ? (
            <EmptyState icon="📅" title="Check the selected dates" description="Adjust the date range to see events." size="small" />
          ) : events.length === 0 ? (
            <EmptyState
              icon="📅"
              title="No events yet"
              description="Events appear here after the signed contract and payment receipt have been checked."
              size="small"
            />
          ) : filteredEvents.length === 0 ? (
            <EmptyState
              icon="📅"
              title="No events match these filters"
              description="Adjust the date range or status, or clear the filters."
              size="small"
            />
          ) : (
            <ResponsiveTable
              columns={[
                { key: 'compare', label: 'Compare', className: 'event-compare-column', render: event => {
                  const checked = selectedIds.includes(String(event.id));
                  return <input type="checkbox" aria-label={`Select ${event.name || 'event #' + event.id} to compare`}
                    checked={checked} disabled={!checked && selectedIds.length >= MAX_COMPARED_EVENTS}
                    onChange={() => toggleSelection(event.id)} />;
                }},
                { key: 'name', label: 'Event', render: event => (
                  <div className="event-table-identity">
                    <button type="button" aria-pressed={preview?.id === event.id} aria-controls="event-preview"
                      className="event-preview-trigger" onClick={() => setPreviewId(event.id)}>{event.name || 'Untitled event'}</button>
                    <Link to={`/coordinator/events/${event.id}`} className="event-name-link">{event.name || 'Untitled event'}</Link>
                    <span>{event.clientName || 'Client unavailable'}</span>
                  </div>
                )},
                { key: 'date', label: 'Date & venue', render: event => (
                  <div className="event-table-detail">
                    <strong>{formatEventDate(event.eventDate)}</strong>
                    {event.endDate && asDateOnly(event.endDate) !== asDateOnly(event.eventDate) &&
                      <span>Through {formatEventDate(event.endDate)}</span>}
                    <span>{event.venue || 'Venue unassigned'}</span>
                  </div>
                )},
                { key: 'status', label: 'Status', render: (event) => (
                  <StatusBadge status={event.status} />
                )},
                { key: 'action', label: 'Open', className: 'event-open-column', render: event => (
                  <Link to={`/coordinator/events/${event.id}`} aria-label={`Open ${event.name || 'event #' + event.id}`} className="event-row-open">
                    <ArrowUpRightIcon aria-hidden="true" />
                  </Link>
                )},
              ]}
              className="event-record-table"
              data={invalidDateRange ? [] : page.rows}
            />
          )}
          {!loading && !loadError && !invalidDateRange && (
            <div className="event-list-pagination"><EventPageControls page={page} onChange={setPageNumber} /></div>
          )}
        </section>
        {preview && <aside id="event-preview" className="event-preview" aria-label="Selected event" aria-live="polite">
          <div className="event-preview-heading">
            <StatusBadge status={preview.status} />
            <h2>{preview.name || 'Untitled event'}</h2>
            <p>{preview.clientName || 'Client unavailable'} · Event #{preview.id}</p>
          </div>
          <dl className="event-preview-facts">
            <div><dt><CalendarDaysIcon aria-hidden="true" />Event dates</dt><dd>{formatEventDate(preview.eventDate)}
              {preview.endDate && asDateOnly(preview.endDate) !== asDateOnly(preview.eventDate) ? ` – ${formatEventDate(preview.endDate)}` : ''}</dd></div>
            <div><dt><BuildingOffice2Icon aria-hidden="true" />Venue</dt><dd>{preview.venue || 'Unassigned'}</dd></div>
            <div><dt><UserCircleIcon aria-hidden="true" />Coordinator</dt><dd>{preview.coordinator?.name || 'Unassigned'}</dd></div>
          </dl>
          <div className="event-preview-actions">
            <Link className="btn-primary" to={`/coordinator/events/${preview.id}`}>Open event <ArrowUpRightIcon aria-hidden="true" /></Link>
            <Link to={`/coordinator/events/${preview.id}?tab=vendors`}>Vendors</Link>
            <Link to={`/coordinator/events/${preview.id}?tab=tasks`}>Tasks</Link>
            <Link to={`/coordinator/events/${preview.id}?tab=history`}>History</Link>
          </div>
        </aside>}
        </div>
      </div>
    </Layout>
  );
}
