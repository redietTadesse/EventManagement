import { useEffect, useState } from 'react';
import api from '../api/axios';

export function calendarDateKey(date) {
  return [date.getFullYear(), date.getMonth() + 1, date.getDate()]
    .map((part) => String(part).padStart(2, '0')).join('-');
}

export default function useVenueAvailabilityCalendar(start, end, attendees, revision, eventType, tableSetup, venueId) {
  const [result, setResult] = useState(null);
  const key = [start, end, attendees, revision, eventType, tableSetup, venueId].join('/');

  useEffect(() => {
    const controller = new AbortController();
    let retryTimer;

    async function load(retrying = false) {
      try {
        const { data } = await api.get('/venues/availability/calendar', {
          params: { start, end, attendees, eventType, tableSetup, venueId },
          signal: controller.signal,
        });
        if (!Array.isArray(data)) throw new Error('Invalid calendar response');
        if (!controller.signal.aborted) {
          setResult({
            key,
            dates: new Map(data.map((day) => [day.date, day.available])),
            heldDates: new Set(data.filter((day) => day.held).map((day) => day.date)),
          });
        }
      } catch (error) {
        if (controller.signal.aborted) return;
        const status = error.response?.status;
        const transient = error.code === 'ECONNABORTED' || error.code === 'ERR_NETWORK'
          || [502, 503, 504].includes(status);
        if (transient && !retrying) {
          setResult({ key, retrying: true });
          retryTimer = setTimeout(() => load(true), 750);
          return;
        }
        setResult({ key, error: true, authError: status === 401 || status === 403 });
      }
    }

    const timer = setTimeout(() => load(), 200);
    return () => { clearTimeout(timer); clearTimeout(retryTimer); controller.abort(); };
  }, [start, end, attendees, eventType, tableSetup, venueId, key]);

  return result?.key === key ? result : null;
}
