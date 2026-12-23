import useApiResource from '../hooks/useApiResource';
import { SEATING } from '../utils/proposalBuilder';

// Match the existing API blockers so this also works with the deployed backend.
const inactiveReason = 'Venue is inactive and cannot be booked.';
const capacityReason = setup => `Capacity for ${setup} setup needs confirmation.`;
const bookingReasons = {
  'Another confirmed venue booking overlaps the setup, event, or teardown window.': 'Another booking overlaps your event, setup, or takedown dates.',
  'A live venue hold protects dates within the required booking window.': 'This room is temporarily held for another booking.',
  'An administrator-blocked date overlaps the setup, event, or teardown window.': 'The venue is blocked on one of the required dates.',
  [inactiveReason]: 'This room is currently closed for bookings.',
};

export function hasNoRecordedSetupCapacity(venues, setup) {
  if (!SEATING.some(([key]) => key === setup) || !venues?.length) return false;
  const active = venues.filter(venue => !venue.reasons?.includes(inactiveReason));
  return active.length > 0 && active.every(venue =>
    !venue.available && venue.reasons?.includes(capacityReason(setup)));
}

export function SelectedVenueAvailability({ venue, dateLabel, tableSetup, seatingInputId }) {
  if (!venue) return <p role="status" className="text-sm text-slate-600">Availability for your selected room is unknown.</p>;

  const missingCapacity = hasNoRecordedSetupCapacity([venue], tableSetup);
  const setupLabel = SEATING.find(([key]) => key === tableSetup)?.[1];
  const status = venue.available ? 'available' : venue.held ? 'held' : 'unavailable';
  return <section aria-label="Selected room availability" className="rounded-xl border border-slate-200 bg-white px-4 py-3 text-sm">
    <p className="text-xs text-slate-600">{dateLabel}</p>
    <p role="status" className="mt-1 font-semibold">{venue.name} is {status}</p>
    {venue.reasons?.length > 0 && <ul className="mt-2 list-disc space-y-1 pl-5 text-slate-700">
      {venue.reasons.map(reason => <li key={reason}>{reason === capacityReason(tableSetup)
        ? `The seating limit for ${setupLabel} still needs to be confirmed.` : bookingReasons[reason] || reason}</li>)}
    </ul>}
    {missingCapacity && seatingInputId && <button type="button" className="mt-2 font-semibold text-indigo-800 underline"
      onClick={() => document.getElementById(seatingInputId)?.focus()}>Change seating setup</button>}
  </section>;
}

export function VenueAvailabilityReasons({ venues, dateLabel, tableSetup, seatingInputId }) {
  const available = venues.filter(venue => venue.available);
  const unavailable = venues.filter(venue => !venue.available);
  const hasMatches = available.length > 0;
  const missingCapacity = hasNoRecordedSetupCapacity(venues, tableSetup);
  const setupLabel = SEATING.find(([key]) => key === tableSetup)?.[1];
  const title = missingCapacity ? `No ${setupLabel} capacities on file`
    : venues.length === 0 ? 'No venues are configured'
    : hasMatches ? `${available.length} suitable ${available.length === 1 ? 'venue' : 'venues'} available`
    : 'No suitable venue for this selection';
  const exclusions = unavailable.map(venue => ({
    ...venue,
    reasons: missingCapacity
      ? venue.reasons.filter(reason => reason !== capacityReason(tableSetup))
      : venue.reasons.map(reason => reason === capacityReason(tableSetup)
        ? `No ${setupLabel} seat limit is recorded for this venue.` : reason),
  })).filter(venue => venue.reasons.length > 0 || !missingCapacity);

  return (
    <div className="overflow-hidden rounded-xl border border-slate-200 bg-white text-sm">
      <div className={`border-b border-slate-200 px-4 py-3 ${hasMatches ? 'bg-indigo-50' : 'bg-slate-50'}`}>
        {dateLabel && <p className="text-xs font-medium text-slate-600">{dateLabel}</p>}
        <p role="status" className={`font-semibold ${hasMatches ? 'text-indigo-900' : 'text-slate-900'}`}>{title}</p>
        {missingCapacity ? <>
          <p className="mt-1 text-slate-700">None of the active venues has a recorded seat limit for this layout.
            Choose another setup to check the same dates, or keep this setup in your inquiry and ask your coordinator to review it.</p>
          {seatingInputId && <button type="button" className="mt-2 font-semibold text-indigo-800 underline"
            onClick={() => document.getElementById(seatingInputId)?.focus()}>Change seating setup</button>}
        </> : venues.length > 0 && <p className="mt-1 text-xs text-slate-600">
          {available.length} available · {unavailable.length} excluded · {venues.length} checked
        </p>}
      </div>
      {hasMatches && <div className="px-4 py-3">
        <p className="mb-2 text-xs font-semibold text-slate-600">Available venues</p>
        <ul className="flex flex-wrap gap-2" aria-label="Available venues">
          {available.map(venue => <li key={venue.venueId}
            className="rounded-lg bg-indigo-50 px-2.5 py-1 font-medium text-indigo-900">{venue.name}</li>)}
        </ul>
      </div>}
      {exclusions.length > 0 && (
        <details open={!hasMatches && !missingCapacity} className={`px-4 py-3 ${hasMatches ? 'border-t border-slate-200' : ''}`}>
          <summary className="cursor-pointer font-medium text-slate-800">{missingCapacity ? 'Other venue exclusions'
            : `Why ${exclusions.length} ${exclusions.length === 1 ? 'venue was' : 'venues were'} excluded`}</summary>
          <ul className="mt-2 divide-y divide-slate-100">
            {exclusions.map(venue => (
              <li key={venue.venueId} className="py-2">
                <p className="font-medium text-slate-800">{venue.name}</p>
                <ul className="mt-1 space-y-1 text-xs leading-relaxed text-slate-600">
                  {venue.reasons.map(reason => <li key={reason}>{reason}</li>)}
                </ul>
              </li>
            ))}
          </ul>
        </details>
      )}
    </div>
  );
}

export function VenueDayExplanation({ date, attendees, eventType, tableSetup, seatingInputId, onClose }) {
  const params = new URLSearchParams({ date });
  if (attendees) params.set('attendees', attendees);
  if (tableSetup) params.set('tableSetup', tableSetup);
  if (eventType) params.set('eventType', eventType);
  const { data, loading, error, reload } = useApiResource(`/venues/availability/reasons?${params}`);

  return (
    <section className="space-y-2" aria-label={`Venue availability on ${date}`}>
      <div className="flex items-center justify-between gap-2 text-sm">
        <h3 className="font-semibold">Availability check</h3>
        <button type="button" onClick={onClose} className="text-indigo-700 underline">Close</button>
      </div>
      {loading && <p role="status" className="text-sm text-slate-600">Checking venues…</p>}
      {error && <p role="alert" className="text-sm text-rose-800">{error} <button type="button" onClick={reload} className="underline">Retry</button></p>}
      {!loading && !error && <VenueAvailabilityReasons venues={data} tableSetup={tableSetup} seatingInputId={seatingInputId}
        dateLabel={attendees ? `${date} · ${attendees} attendees` : date} />}
    </section>
  );
}
