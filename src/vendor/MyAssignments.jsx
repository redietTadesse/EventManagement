import { useEffect, useState } from 'react';
import { Link, useSearchParams } from 'react-router-dom';
import Layout from '../components/Layout';
import StatusBadge from '../components/StatusBadge';
import PageHeader from '../components/PageHeader';
import EmptyState from '../components/EmptyState';
import { statusLabel } from '../utils/status';
import { proposalLabel } from '../utils/proposalReview';
import Skeleton from '../components/Skeleton';
import { TableSkeleton } from '../components/Skeleton';
import { useApp } from '../context/AppContext';

const FILTERS = ['ALL', 'PENDING', 'ACCEPTED', 'DECLINED', 'EXPIRED', 'COMPLETED', 'CANCELLED'];
const deadlineFormatter = new Intl.DateTimeFormat(undefined, { dateStyle: 'medium', timeStyle: 'short' });

function responseDeadline(assignment) {
  if (assignment.status !== 'PENDING' || !assignment.expiresAt) return null;
  const date = new Date(assignment.expiresAt);
  return Number.isNaN(date.getTime()) ? null : date;
}

function AssignmentStatus({ assignment }) {
  const deadline = responseDeadline(assignment);
  return <div className="grid justify-items-start gap-1">
    <StatusBadge status={assignment.status} />
    {deadline && <span className="text-xs text-slate-600">Reply by <time dateTime={assignment.expiresAt}>{deadlineFormatter.format(deadline)}</time></span>}
  </div>;
}

export default function MyAssignments() {
  const { fetchMyAssignments } = useApp();
  const [assignments, setAssignments] = useState([]);
  const [loading, setLoading] = useState(true);
  const [error, setError] = useState('');
  const [params, setParams] = useSearchParams();
  const [categoryFilter, setCategoryFilter] = useState('');
  const [sortBy, setSortBy] = useState('deadline');
  const [reloadKey, setReloadKey] = useState(0);

  const requestedStatus = params.get('status') || 'ALL';
  const status = FILTERS.includes(requestedStatus) ? requestedStatus : 'ALL';
  const [search, setSearch] = useState('');

  useEffect(() => {
    let cancelled = false;
    (async () => {
      setLoading(true);
      setError('');
      try {
        const list = await fetchMyAssignments();
        if (!cancelled) setAssignments(list || []);
      } catch (err) {
        if (!cancelled) setError(err.response?.data?.message || 'Failed to load assignments');
      } finally {
        if (!cancelled) setLoading(false);
      }
    })();
    return () => { cancelled = true; };
  }, [fetchMyAssignments, reloadKey]);

  const categories = [...new Set(assignments.map(a => a.serviceCategory).filter(Boolean))];

  const filtered = status === 'ALL'
    ? assignments
    : assignments.filter(a => a.status === status);

  const query = search.trim().toLowerCase();
  const visible = filtered.filter(a => (!categoryFilter || a.serviceCategory === categoryFilter)
    && [a.eventName, a.eventVenue, a.id].some(value => String(value ?? '').toLowerCase().includes(query)));
  visible.sort((a, b) => {
    if (sortBy === 'deadline') {
      const first = responseDeadline(a)?.getTime() ?? Number.MAX_SAFE_INTEGER;
      const second = responseDeadline(b)?.getTime() ?? Number.MAX_SAFE_INTEGER;
      if (first !== second) return first - second;
    }
    return (a.eventDate || '9999').localeCompare(b.eventDate || '9999');
  });

  function clearFilters() {
    setParams({});
    setCategoryFilter('');
    setSearch('');
  }

  if (loading) {
    return (
      <Layout title="My Assignments">
        <div className="space-y-4">
          <div className="flex flex-wrap gap-2">
            <Skeleton className="h-9 w-20" />
            <Skeleton className="h-9 w-20" />
            <Skeleton className="h-9 w-20" />
          </div>
          <TableSkeleton rows={5} columns={6} />
        </div>
      </Layout>
    );
  }

  if (error) {
    return (
      <Layout title="My Assignments">
        <div role="alert" className="rounded-lg border border-red-200 bg-red-50 p-4 text-red-800">
          <p>{error}</p>
          <button
            type="button"
            onClick={() => setReloadKey((key) => key + 1)}
            className="mt-3 rounded-md bg-white px-3 py-2 text-sm font-medium text-red-700 shadow-sm hover:bg-red-100"
          >
            Try again
          </button>
        </div>
      </Layout>
    );
  }

  return (
    <Layout title="My Assignments">
      <div className="space-y-4">
        <PageHeader title="My assignments" action={<button type="button" className="btn-outline" onClick={() => setReloadKey(key => key + 1)}>Refresh</button>} />
        <div className="flex flex-wrap items-center gap-2">
          <label><span className="sr-only">Find an event, venue or assignment ID</span>
            <input type="search" value={search} onChange={e => setSearch(e.target.value)} placeholder="Find an event, venue or ID" />
          </label>
          {FILTERS.map(f => (
            <button
              key={f}
              type="button"
              aria-pressed={status === f}
              onClick={() => setParams(f === 'ALL' ? {} : { status: f })}
              className={`px-3 py-1.5 rounded-lg text-sm font-medium transition ${
                status === f
                  ? 'bg-indigo-600 text-white'
                  : 'bg-white text-gray-600 border border-gray-200 hover:bg-gray-50'
              }`}
            >
              {f === 'ALL' ? 'All offers' : statusLabel(f)}<span className="ml-2 opacity-75">{f === 'ALL' ? assignments.length : assignments.filter(a => a.status === f).length}</span>
            </button>
          ))}
        </div>

        <div className="flex flex-wrap gap-2">
          <select
            aria-label="Filter by service"
            value={categoryFilter}
            onChange={(e) => setCategoryFilter(e.target.value)}
            className="px-3 py-1.5 rounded-lg text-sm font-medium bg-white border border-gray-200"
          >
            <option value="">All services</option>
            {categories.map(cat => (
              <option key={cat} value={cat}>{proposalLabel(cat)}</option>
            ))}
          </select>
          <select aria-label="Sort assignments" value={sortBy} onChange={event => setSortBy(event.target.value)}>
            <option value="deadline">Reply deadline first</option>
            <option value="date">Event date first</option>
          </select>
          {(categoryFilter || status !== 'ALL' || search) && (
            <button
              type="button" onClick={clearFilters}
              className="px-3 py-1.5 rounded-lg text-sm font-medium text-gray-500 hover:text-gray-700"
            >
              Clear filters
            </button>
          )}
        </div>

        {visible.length === 0 ? (
          <section className="surface"><EmptyState title={assignments.length ? 'No assignments match this view' : 'No assignments yet'} actionText={assignments.length ? 'Clear filters' : 'Explore open requests'} actionLink={assignments.length ? undefined : '/vendor/open'} actionOnClick={clearFilters} /></section>
        ) : (
          <>
            <div className="hidden overflow-hidden rounded-xl bg-white shadow md:block">
              <table className="record-table w-full text-sm">
              <thead className="bg-gray-50 border-b border-gray-100">
                <tr>
                  <th className="px-4 py-3 text-left text-xs font-medium text-gray-500">Event</th>
                  <th className="px-4 py-3 text-left text-xs font-medium text-gray-500">Date</th>
                  <th className="px-4 py-3 text-left text-xs font-medium text-gray-500">Service</th>
                  <th className="px-4 py-3 text-left text-xs font-medium text-gray-500">Venue</th>
                  <th className="px-4 py-3 text-left text-xs font-medium text-gray-500">Status</th>
                  <th className="px-4 py-3 text-left text-xs font-medium text-gray-500">Action</th>
                </tr>
              </thead>
              <tbody className="divide-y divide-gray-100">
                {visible.map(a => (
                  <tr key={a.id} className="hover:bg-gray-50">
                    <td className="px-4 py-3 font-medium text-gray-800">{a.eventName}</td>
                    <td className="px-4 py-3 text-gray-600">{a.eventDate || '—'}</td>
                    <td className="px-4 py-3 text-gray-600">{proposalLabel(a.serviceCategory)}</td>
                    <td className="px-4 py-3 text-gray-600">{a.eventVenue || '—'}</td>
                    <td className="px-4 py-3"><AssignmentStatus assignment={a} /></td>
                    <td className="px-4 py-3">
                      <Link
                        to={`/vendor/assignments/${a.id}`}
                        className="text-indigo-600 hover:text-indigo-700 font-medium"
                      >
                        {a.status === 'PENDING' ? 'Review offer' : 'Open assignment'}
                      </Link>
                    </td>
                  </tr>
                ))}
              </tbody>
              </table>
            </div>
            <ul className="space-y-3 md:hidden">
              {visible.map(a => (
                <li key={a.id} className="rounded-xl bg-white p-4 shadow-sm ring-1 ring-gray-100">
                  <div className="flex items-start justify-between gap-3">
                    <div className="min-w-0">
                      <p className="truncate font-semibold text-gray-800">{a.eventName || 'Untitled event'}</p>
                      <p className="mt-1 text-sm text-gray-600">{a.eventDate || 'Date not set'}</p>
                    </div>
                    <AssignmentStatus assignment={a} />
                  </div>
                  <dl className="mt-3 grid grid-cols-2 gap-x-4 gap-y-2 text-sm">
                    <div>
                      <dt className="text-xs font-medium uppercase tracking-wide text-gray-400">Service</dt>
                      <dd className="mt-0.5 text-gray-700">{a.serviceCategory?.replace(/_/g, ' ').toUpperCase() || '—'}</dd>
                    </div>
                    <div className="min-w-0">
                      <dt className="text-xs font-medium uppercase tracking-wide text-gray-400">Venue</dt>
                      <dd className="mt-0.5 truncate text-gray-700">{a.eventVenue || '—'}</dd>
                    </div>
                  </dl>
                  <Link
                    to={`/vendor/assignments/${a.id}`}
                    className="mt-4 inline-flex min-h-11 w-full items-center justify-center rounded-lg bg-indigo-50 px-4 text-sm font-semibold text-indigo-700 hover:bg-indigo-100"
                  >
                    {a.status === 'PENDING' ? 'Review offer' : 'Open assignment'}
                  </Link>
                </li>
              ))}
            </ul>
          </>
        )}
      </div>
    </Layout>
  );
}
