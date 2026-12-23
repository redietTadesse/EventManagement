import { useEffect, useId, useState } from 'react';
import { ChevronDownIcon } from '@heroicons/react/24/outline';
import api from '../api/axios';
import { statusLabel } from '../utils/status';
import { readableActivity } from '../utils/helpers';

const actorLabels = { SYSTEM: 'System', CLIENT: 'Client', COORDINATOR: 'Coordinator', ADMIN: 'Administrator', VENDOR: 'Vendor' };
const dateTime = new Intl.DateTimeFormat(undefined, { dateStyle: 'medium', timeStyle: 'medium' });

function HistoryEntries({ referenceType, referenceId, refreshKey, showStaffDetails }) {
  const [result, setResult] = useState({ entries: [], loading: true, error: '' });
  const [retry, setRetry] = useState(0);
  const [search, setSearch] = useState('');
  const [actorFilter, setActorFilter] = useState('');

  useEffect(() => {
    const controller = new AbortController();
    setResult(current => ({ ...current, loading: true, error: '' }));
    api.get(`/history/${referenceType === 'EVENT' ? 'event' : 'inquiry'}/${referenceId}`, { signal: controller.signal })
      .then(({ data }) => {
        if (!controller.signal.aborted) setResult({ entries: Array.isArray(data) ? data : [], loading: false, error: '' });
      })
      .catch(() => {
        if (!controller.signal.aborted) setResult(current => ({ ...current, loading: false, error: 'Could not load status history.' }));
      });
    return () => controller.abort();
  }, [referenceType, referenceId, refreshKey, retry]);

  const rows = result.entries.map(entry => {
    const role = entry.performedByUsername === 'SYSTEM'
      ? 'SYSTEM'
      : (entry.triggeredBy || entry.actor || '').toUpperCase();
    const actor = actorLabels[role] || 'Name unavailable';
    const username = showStaffDetails && role !== 'SYSTEM' ? entry.performedByUsername : null;
    const reason = showStaffDetails ? entry.reason || readableActivity(entry.description) : null;
    return { entry, actor, username, reason, from: statusLabel(entry.fromStatus), to: statusLabel(entry.toStatus) };
  });
  const actors = [...new Set(rows.map(row => row.actor))];
  const query = search.trim().toLowerCase();
  const visible = rows.filter(row => (!actorFilter || row.actor === actorFilter)
    && [row.actor, row.username, row.reason, row.from, row.to].some(value => value?.toLowerCase().includes(query)));

  return <>
    {result.loading && <p role="status" className="px-4 py-3 text-sm text-slate-600">Loading status history…</p>}
    {result.error && <p role="alert" className="px-4 py-3 text-sm text-rose-700">
      {result.error} {rows.length > 0 && 'Showing the last loaded entries. '}
      <button type="button" className="font-semibold underline" onClick={() => setRetry(value => value + 1)}>Retry</button>
    </p>}
    {rows.length > 0 && <>
      <div className="flex flex-wrap items-center gap-2 border-b border-slate-200 bg-slate-50 px-4 py-2 text-sm">
        <label><span className="sr-only">Search status history</span>
          <input type="search" placeholder="Search status history" value={search} onChange={event => setSearch(event.target.value)} />
        </label>
        <label><span className="sr-only">Filter by who made the change</span>
          <select value={actorFilter} onChange={event => setActorFilter(event.target.value)}>
            <option value="">Everyone</option>
            {actors.map(actor => <option key={actor}>{actor}</option>)}
          </select>
        </label>
        <span className="text-xs text-slate-600" aria-live="polite">{visible.length} of {rows.length} changes</span>
      </div>
      <ol className="divide-y divide-slate-200">
        {visible.map(({ entry, actor, username, from, to, reason }, index) => {
          const timestamp = entry.occurredAt ? new Date(entry.occurredAt) : null;
          return <li key={entry.id ?? index} className="grid gap-x-4 gap-y-1 px-4 py-3 text-sm sm:grid-cols-[minmax(0,1fr)_auto]">
            <p className="font-semibold text-slate-900">{from} <span aria-hidden="true">→</span><span className="sr-only"> to </span> {to}</p>
            <p className="text-xs text-slate-600">{timestamp && Number.isFinite(timestamp.getTime())
              ? <time dateTime={entry.occurredAt}>{dateTime.format(timestamp)}</time> : 'Time unavailable'}</p>
            <p className="break-words text-xs text-slate-600">{actor}{username && ` · ${username}`}</p>
            {reason && <p className="break-words text-sm text-slate-700 sm:col-span-2">{reason}</p>}
          </li>;
        })}
      </ol>
      {!visible.length && <p className="px-4 py-3 text-sm text-slate-600">No changes match these filters.</p>}
    </>}
    {!result.loading && !result.error && !rows.length && <p className="px-4 py-3 text-sm text-slate-600">No status changes recorded.</p>}
  </>;
}

export default function AuditTimeline({ referenceType, referenceId, expandedByDefault = true, refreshKey = 0,
  title = 'Status history', showStaffDetails = false }) {
  const [expanded, setExpanded] = useState(expandedByDefault);
  const panel = useId();
  if (!referenceId) return null;

  return <section className="surface overflow-hidden">
    <h3>
      <button type="button" aria-expanded={expanded} aria-controls={panel} onClick={() => setExpanded(value => !value)}
        className="flex min-h-11 w-full items-center justify-between border-b border-slate-200 px-4 py-2 text-left text-sm font-semibold hover:bg-slate-50">
        {title}<ChevronDownIcon className={`h-4 w-4 ${expanded ? 'rotate-180' : ''}`} aria-hidden="true" />
      </button>
    </h3>
    <div id={panel} hidden={!expanded}>
      {expanded && <HistoryEntries key={`${referenceType}-${referenceId}`} referenceType={referenceType} referenceId={referenceId}
        refreshKey={refreshKey} showStaffDetails={showStaffDetails} />}
    </div>
  </section>;
}
