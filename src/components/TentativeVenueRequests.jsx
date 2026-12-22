import { useEffect, useState } from 'react';
import api from '../api/axios';

export default function TentativeVenueRequests({ start, end, venueId, excludeInquiryId }) {
  const [result, setResult] = useState(null);
  const through = end || start;
  const key = [start, through, excludeInquiryId].join('/');

  useEffect(() => {
    if (!start) return;
    const controller = new AbortController();
    const { signal } = controller;
    Promise.all([
      api.get('/venues/tentative', { params: { start, end: through, excludeInquiryId }, signal }),
      api.get('/venues', { signal }),
    ]).then(([requests, venues]) => {
      if (signal.aborted) return;
      const rows = requests.data.map(row => ({
        ...row,
        name: venues.data.find(venue => venue.id === row.venueId)?.name || 'A venue',
      }));
      setResult({ key, rows });
    }).catch(() => {
      if (!signal.aborted) setResult({ key, error: true });
    });
    return () => controller.abort();
  }, [start, through, excludeInquiryId, key]);

  if (!start || result?.key !== key) return null;
  if (result.error) return <p role="alert" className="text-sm text-amber-800">Tentative requests could not be checked. Refresh before making a decision.</p>;
  const visibleRows = venueId == null ? result.rows : result.rows.filter(row => String(row.venueId) === String(venueId));
  if (!visibleRows.length) return null;

  return <aside className="my-3 rounded-lg bg-amber-50 p-3 text-sm text-amber-950">
    <p className="font-semibold">Other proposals in progress for these dates</p>
    <ul>{visibleRows.map((row, index) => <li key={index}>{row.name}: {row.from} to {row.through}</li>)}</ul>
    <p className="mt-2">You can still continue. These proposals do not reserve a venue.</p>
  </aside>;
}
