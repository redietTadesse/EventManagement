import { useEffect, useState } from 'react';
import api from '../api/axios';
import { formatEventRange } from '../coordinator/eventDetailModel';
import ContractSignatureForm from './ContractSignatureForm';

const stateLabels = {
  AWAITING_SIGNATURES: 'Waiting for both signatures',
  SIGNED: 'Signed by both parties',
  SUPERSEDED: 'Replaced by a later change',
  CLOSED: 'Not signed before the event was closed',
};

const signedOn = value => new Intl.DateTimeFormat('en-GB', {
  dateStyle: 'medium', timeStyle: 'short', timeZone: 'Africa/Addis_Ababa',
}).format(new Date(value));

function changes({ previousTerms: before, terms: after }) {
  return [
    ['Event dates', formatEventRange(before.eventDate, before.endDate), formatEventRange(after.eventDate, after.endDate)],
    ['Days reserved', formatEventRange(before.bookedFrom, before.bookedThrough), formatEventRange(after.bookedFrom, after.bookedThrough)],
    ['Venue', before.venue, after.venue],
  ].filter(([, previous, updated]) => previous !== updated);
}

/** Shows the updates to a booked agreement and lets each party sign the current one. */
export default function AgreementAmendments({ inquiryId, client, refresh }) {
  const [updates, setUpdates] = useState([]);
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState('');

  useEffect(() => {
    const controller = new AbortController();
    api.get(`/inquiries/${inquiryId}/booking-agreement/amendments`, { signal: controller.signal })
      .then(({ data }) => { if (!controller.signal.aborted) { setUpdates(Array.isArray(data) ? data : []); setError(''); } })
      .catch(() => { if (!controller.signal.aborted) setError('Updated agreements could not be loaded. Refresh the status to try again.'); });
    return () => controller.abort();
  }, [inquiryId, refresh]);

  async function sign(update, signature) {
    setBusy(true);
    setError('');
    try {
      const { data } = await api.post(`/inquiries/${inquiryId}/booking-agreement/amendments/${update.id}/signature`, { ...signature, revision: update.revision });
      setUpdates(previous => previous.map(item => item.id === data.id ? data : item));
    } catch (failure) {
      setError(failure.response?.data?.message || 'Your signature could not be saved. Please try again.');
    } finally {
      setBusy(false);
    }
  }

  if (!updates.length && !error) return null;
  return <section className="space-y-4 rounded-xl border border-slate-200 p-4" aria-label="Updated agreements">
    <div>
      <h3 className="text-lg font-semibold">Changes after booking</h3>
      <p className="text-sm text-slate-600">The original agreement below stays unchanged. Each change is signed separately.</p>
    </div>
    {error && <p role="alert" className="text-sm text-rose-700">{error}</p>}
    {[...updates].reverse().map(update => {
      const waiting = update.state === 'AWAITING_SIGNATURES';
      return <article key={update.id} aria-label={`Update ${update.number}`}
        className={`space-y-3 rounded-lg border p-4 ${waiting ? 'border-amber-300 bg-amber-50' : 'border-slate-200'}`}>
        <div className="flex flex-wrap items-center justify-between gap-2">
          <h4 className="font-semibold">Update {update.number}: {update.changeType === 'VENUE' ? 'new venue' : 'new date'}</h4>
          <span className="text-sm font-medium">{stateLabels[update.state] || update.state}</span>
        </div>
        <dl className="space-y-1 text-sm">
          {changes(update).map(([label, previous, updated]) => <div key={label} className="flex flex-wrap gap-x-2">
            <dt className="text-slate-600">{label}:</dt>
            <dd><s className="text-slate-500">{previous}</s> <span aria-hidden="true">→</span> <strong>{updated}</strong></dd>
          </div>)}
        </dl>
        <ul className="text-sm text-slate-700">
          {[['Client', update.clientSignature, update.clientSignedAt], ['AICC coordinator', update.coordinatorSignature, update.coordinatorSignedAt]]
            .map(([role, name, time]) => <li key={role}>{role}: {time ? `${name}, ${signedOn(time)}` : 'not signed'}</li>)}
        </ul>
        {update.canSign && <ContractSignatureForm savedName={update.savedSigningName} savedImage={update.savedSignatureImage}
          busy={busy} submitLabel="Sign updated agreement" onSign={signature => sign(update, signature)} />}
        {waiting && !update.canSign && <p className="text-sm">{client ? 'You signed. Your coordinator still needs to sign.'
          : 'You signed. The client still needs to sign.'}</p>}
      </article>;
    })}
  </section>;
}
