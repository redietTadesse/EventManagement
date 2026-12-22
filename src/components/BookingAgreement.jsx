import { Link } from 'react-router-dom';
import { useEffect, useId, useRef, useState } from 'react';
import { createPortal, flushSync } from 'react-dom';
import AgreementRecord from './AgreementRecord';
import api from '../api/axios';
import { extractSignature } from '../utils/signatureImage';
import { CheckIcon } from '@heroicons/react/24/solid';

const receiptSources = [
  'Commercial Bank of Ethiopia (CBE)', 'Awash Bank', 'Dashen Bank',
  'Bank of Abyssinia', 'Hibret Bank', 'telebirr', 'M-PESA', 'Chapa', 'Other',
];

const stateLabels = {
  AWAITING_SIGNATURES: 'Waiting for both signatures',
  AWAITING_RECEIPT: 'Waiting for payment receipt',
  AWAITING_REVIEW: 'Receipt awaiting review',
  RECEIPT_REJECTED: 'Receipt needs replacement',
  TERMS_CHANGED: 'The booking terms changed. Contact the assigned coordinator.',
  BOOKED: 'Payment verified and venue booking recorded',
};

function nextBookingStep(contract, canSign) {
  if (contract.availabilityWarning) return 'Resolve the venue conflict before booking or making another payment.';
  switch (contract.state) {
    case 'AWAITING_SIGNATURES':
      return canSign ? 'Review the terms and sign below.'
        : contract.client ? 'Your coordinator still needs to sign.' : 'The client still needs to sign.';
    case 'AWAITING_RECEIPT':
      return contract.client ? 'Follow the payment terms and upload your receipt.' : 'The client needs to upload proof of payment.';
    case 'RECEIPT_REJECTED':
      return contract.client ? 'Check the reason below and upload a replacement receipt.' : 'The client needs to send a replacement receipt.';
    case 'AWAITING_REVIEW':
      return contract.client ? 'Your coordinator will review your receipt before booking the venue.' : 'Download the receipt and match it to the agreed total before booking.';
    case 'BOOKED':
      return 'Open the event details to follow vendor confirmation and preparation.';
    default:
      return null;
  }
}

function ContractSignatureForm({ savedName, savedImage, busy, onSign }) {
  const fileInput = useRef(null);
  const uploadHelpId = useId();
  const [name, setName] = useState('');
  const [consent, setConsent] = useState(false);
  const [rememberName, setRememberName] = useState(false);
  const [image, setImage] = useState(null);
  const [rememberImage, setRememberImage] = useState(false);
  const [extracting, setExtracting] = useState(false);
  const [imageError, setImageError] = useState('');
  const validName = name.trim().length >= 2 && name.trim().length <= 120;
  const canSubmit = consent && validName && !busy && !extracting;

  function changeName(value) {
    setName(value);
    setConsent(false);
  }

  function changeImage(value) {
    setImage(value);
    setImageError('');
    setRememberImage(false);
    setConsent(false);
  }

  async function uploadImage(event) {
    const file = event.target.files[0];
    event.target.value = '';
    if (!file) return;
    setExtracting(true);
    setConsent(false);
    setImageError('');
    try {
      changeImage(await extractSignature(file));
    } catch (error) {
      setImageError(error.message || 'Could not extract the signature. Try another image.');
    } finally {
      setExtracting(false);
    }
  }

  return <form className="space-y-3" onSubmit={event => {
    event.preventDefault();
    if (canSubmit) {
      onSign({
        name: name.trim(), consent, rememberName: rememberName && name.trim() !== savedName,
        ...(image && { image, rememberImage: rememberImage && image !== savedImage }),
      });
    }
  }}>
    {savedName && <button type="button" className="btn-outline" disabled={busy} onClick={() => changeName(savedName)}>
      Use saved signing name
    </button>}
    <label className="block">Full name to sign
      <input className="block rounded border p-2" required minLength={2} maxLength={120}
        autoComplete="name" value={name} disabled={busy} onChange={event => changeName(event.target.value)} />
    </label>
    {name.trim() !== savedName && <label className="flex gap-2">
      <input type="checkbox" checked={rememberName} disabled={busy} onChange={event => setRememberName(event.target.checked)} />
      Save this signing name to my account for future agreements.
    </label>}
    <div className="space-y-2 rounded-lg border border-slate-200 p-3">
      <input ref={fileInput} type="file" accept="image/png,image/jpeg" hidden
        aria-label="Signature image" disabled={busy || extracting} onChange={uploadImage} />
      <div className="flex flex-wrap gap-2">
        {savedImage && savedImage !== image && <button type="button" className="btn-outline" disabled={busy || extracting}
          onClick={() => changeImage(savedImage)}>Use saved signature</button>}
        <button type="button" className="btn-outline" aria-describedby={uploadHelpId} disabled={busy || extracting}
          onClick={() => fileInput.current.click()}>{image ? 'Replace signature image' : 'Upload signature image'}</button>
        {image && <button type="button" className="btn-outline" disabled={busy || extracting} onClick={() => changeImage(null)}>
          Remove image
        </button>}
      </div>
      <p id={uploadHelpId} className="text-sm text-slate-600">
        Optional. Use a close-up of your signature on plain paper (PNG or JPG, up to 10 MB).
      </p>
      {extracting && <p role="status" className="text-sm">Extracting signature…</p>}
      {imageError && <p role="alert" className="text-sm text-rose-700">{imageError}</p>}
      {image && <div className="w-fit max-w-full rounded border border-slate-200 bg-white p-2">
        <img className="max-h-24 max-w-full object-contain" src={`data:image/png;base64,${image}`} alt="Extracted signature preview" />
      </div>}
      {image && image !== savedImage && <label className="flex gap-2">
        <input type="checkbox" checked={rememberImage} disabled={busy || extracting} onChange={event => setRememberImage(event.target.checked)} />
        {savedImage ? 'Replace my saved signature for future agreements.' : 'Save this signature for future agreements.'}
      </label>}
    </div>
    <label className="flex gap-2">
      <input type="checkbox" required checked={consent} disabled={busy || extracting} onChange={event => setConsent(event.target.checked)} />
      {image ? 'I agree to these terms and intend this image to be my signature.'
        : 'I agree to these terms and intend this typed name to be my signature.'}
    </label>
    <button className="btn-primary" disabled={!canSubmit}>Sign contract</button>
  </form>;
}

export default function BookingAgreement({ inquiryId, onBooked, onStatusChange, onRevise }) {
  const path = `/inquiries/${inquiryId}/booking-agreement`;
  const revisionNoteId = useId();
  const [contract, setContract] = useState(null);
  const [refresh, setRefresh] = useState(0);
  const [printCopy, setPrintCopy] = useState(null);
  const [receipt, setReceipt] = useState(null);
  const [receiptSource, setReceiptSource] = useState('');
  const [reviewed, setReviewed] = useState(false);
  const [reason, setReason] = useState('');
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState('');
  useEffect(() => { onStatusChange?.(contract); }, [contract, onStatusChange]);
  useEffect(() => {
    const finished = () => setPrintCopy(null);
    window.addEventListener('afterprint', finished);
    return () => window.removeEventListener('afterprint', finished);
  }, []);

  function printAgreement() {
    flushSync(() => setPrintCopy(contract));
    window.print();
  }

  function messageFromError(err, fallback) {
    const data = err.response?.data;
    if (typeof data === 'string' && data.trim()) return data;
    return data?.message || data?.error || err.message || fallback;
  }

  useEffect(() => {
    const controller = new AbortController();
    api.get(path, { signal: controller.signal })
      .then(({ data }) => { if (!controller.signal.aborted) setContract(data); })
      .catch(err => {
        if (!controller.signal.aborted) setError(err.response?.status === 403
          ? 'The client and assigned coordinator can access this contract.'
          : messageFromError(err, 'Could not load the booking contract.'));
      });
    return () => controller.abort();
  }, [path, refresh]);

  async function perform(action) {
    setBusy(true);
    setError('');
    try { await action(); }
    catch (err) {
      const response = err.response?.data;
      if (response?.code === 'VENUE_HELD') {
        setReviewed(false);
        setError('Another signed contract currently protects these dates. Your request is saved. Ask your coordinator about another venue or date.');
        setRefresh(value => value + 1);
      } else if (['VENUE_CONFLICT', 'VENUE_UNAVAILABLE'].includes(response?.code)) {
        setReviewed(false);
        setError('The venue could not be booked. The receipt is still on file. Review availability and contact the client before trying again.');
        setRefresh(value => value + 1);
      } else {
        setError(response?.message || response?.error || messageFromError(err, 'Could not complete this step. Please try again.'));
      }
    }
    finally { setBusy(false); }
  }

  async function update(suffix, data, config) {
    setContract((await api.post(path + suffix, data, config)).data);
  }

  async function download() {
    const { data } = await api.get(path + '/receipt', { responseType: 'blob' });
    const extension = { 'image/jpeg': 'jpg', 'image/png': 'png', 'application/pdf': 'pdf' }[data.type] || 'pdf';
    const url = URL.createObjectURL(data);
    const link = document.createElement('a');
    link.href = url;
    link.download = `payment-receipt.${extension}`;
    link.click();
    setTimeout(() => URL.revokeObjectURL(url), 1000);
    setReviewed(true);
  }

  if (contract?.state === 'NOT_AVAILABLE') return null;
  const terms = contract?.terms;
  const canSign = contract?.state === 'AWAITING_SIGNATURES'
    && !(contract.client ? contract.clientSignedAt : contract.coordinatorSignedAt);
  const awaitingReview = contract?.state === 'AWAITING_REVIEW' && contract.canManage;
  const canUpload = contract?.client && ['AWAITING_RECEIPT', 'RECEIPT_REJECTED'].includes(contract.state);
  const booked = contract?.state === 'BOOKED';
  const canRevise = onRevise && contract?.canManage && !booked;
  const milestones = [
    ['Client signed', Boolean(contract?.clientSignedAt)],
    ['Coordinator signed', Boolean(contract?.coordinatorSignedAt)],
    ['Receipt on file', Boolean(contract?.receiptUploadedAt) && !contract?.rejectionReason],
    ['Payment verified and booking recorded', booked],
  ];

  return (
    <section className="surface space-y-5 p-5 sm:p-7" aria-label="Booking contract">
      <div className="flex flex-wrap items-center justify-between gap-2">
        <div><p className="eyebrow mb-1">Booking agreement</p><h2 className="text-xl font-semibold">Contract and payment</h2></div>
        <div className="flex flex-wrap gap-2">{terms && <button type="button" className="btn-outline" onClick={printAgreement}>Print agreement</button>}
        <button type="button" className="btn-outline" disabled={busy} onClick={() => {
          setError(''); setReviewed(false); setRefresh(value => value + 1);
        }}>Refresh status</button></div>
      </div>
      {error && <p role="alert" className="text-rose-700">{error}</p>}
      {!terms && !error && <p role="status">Loading contract…</p>}
      {terms && <>
        <div role="status" className={`rounded-xl px-4 py-3 text-sm ${contract.availabilityWarning ? 'bg-amber-50 text-amber-900' : 'bg-indigo-50 text-indigo-900'}`}>
          <p className="font-semibold">{contract.availabilityWarning ? 'Booking blocked by venue availability' : stateLabels[contract.state]}</p>
          {nextBookingStep(contract, canSign) && <p className="mt-1">{nextBookingStep(contract, canSign)}</p>}
        </div>
        <ol className="grid grid-cols-2 gap-2 sm:grid-cols-4" aria-label="Contract milestones">
          {milestones.map(([label, done]) => <li key={label}
            className={`flex items-start gap-2 rounded-lg border px-3 py-2.5 text-xs font-medium ${done ? 'border-indigo-100 bg-indigo-50 text-indigo-900' : 'border-slate-200 text-slate-600'}`}>
            {done ? <CheckIcon className="h-4 w-4 shrink-0" aria-hidden="true" /> : <span className="mt-1 h-2 w-2 shrink-0 rounded-full bg-slate-300" aria-hidden="true" />}
            <span>{label}<span className="sr-only">{done ? ', complete' : ', pending'}</span></span>
          </li>)}
        </ol>
        {contract.paymentDueAt && !booked && <p className="rounded-lg bg-amber-50 p-4 text-sm text-amber-950">
          {contract.paymentHoldActive ? 'Venue held for you until ' : new Date(contract.paymentDueAt) > new Date() ? 'Payment deadline: ' : 'The payment hold ended on '}
          <strong>{new Date(contract.paymentDueAt).toLocaleString()}</strong>.
          {' '}{contract.paymentHoldActive ? 'The hold covers setup, event days, and takedown.' : 'There is no active payment hold. Venue availability must be checked.'} Upload payment and allow time for receipt review before this deadline. After it ends, availability must be checked again.
        </p>}
        {canRevise && <div className="flex flex-wrap items-center gap-3 rounded-lg border border-slate-200 p-4">
          <button type="button" className="btn-outline" disabled={busy} aria-describedby={revisionNoteId} onClick={onRevise}>Draft revision</button>
          <p id={revisionNoteId} className="flex-1 basis-64 text-sm text-slate-600">
            The current proposal is locked while you draft. Any active venue hold continues until it expires or you send the revision. Sending releases any current venue hold. The client must accept the new proposal and both sides must sign again.
            {contract.receiptUploadedAt && ' The uploaded receipt stays with the previous agreement.'}
            {' '}
            If the client already paid, agree how to handle that payment before sending the revision.
          </p>
        </div>}
        <AgreementRecord contract={contract}/>
        {printCopy && createPortal(<div className="aicc-contract-copy"><AgreementRecord contract={printCopy}/></div>, document.body)}
        {contract.state !== 'BOOKED' && <p className="text-sm text-slate-600">
          Accepting the proposal does not book the venue yet. Once you and AICC have signed and your payment is confirmed, your venue is reserved.
        </p>}
        {contract.availabilityWarning && <p role="alert" className="rounded bg-amber-50 p-3 text-amber-900">
          {contract.availabilityWarning}{' '}
          {contract.client
            ? 'If you have not paid, contact your coordinator to agree on a different venue or date. If you already paid, ask them to resolve the payment before paying again.'
            : 'Contact the client to agree on a different venue or date and resolve any payment they already made.'}
          {contract.canManage && <Link className="mt-2 block font-semibold underline" to="/coordinator/calendar">Check the venue calendar</Link>}
        </p>}
        {canSign && contract.revision && <ContractSignatureForm
          key={`${inquiryId}/${contract.revision}/${contract.client}`} savedName={contract.savedSigningName}
          savedImage={contract.savedSignatureImage} busy={busy}
          onSign={signature => perform(() => update('/signature', { ...signature, revision: contract.revision }))} />}
        {contract.rejectionReason && <p className="text-rose-700">Receipt returned: {contract.rejectionReason}</p>}
        {contract.receiptUploadedAt && <p className="text-sm text-slate-600">Receipt source: <strong>{contract.receiptSource || 'Not specified'}</strong></p>}
        {contract.receiptUploadedAt && <button type="button" className="rounded border px-4 py-2" disabled={busy} onClick={() => perform(download)}>Download receipt</button>}
        {canUpload && <form className="space-y-3" onSubmit={e => {
          e.preventDefault();
          if (!receipt) return;
          if (!receiptSources.includes(receiptSource)) { setError('Select the bank or payment platform that issued the receipt.'); return; }
          if (receipt.size > 5 * 1024 * 1024) { setError('The receipt must be 5 MB or smaller.'); return; }
          const form = new FormData();
          form.append('receipt', receipt);
          form.append('receiptSource', receiptSource);
          perform(async () => {
            await update('/receipt', form, { headers: { 'Content-Type': 'multipart/form-data' } });
            setReceipt(null);
            setReceiptSource('');
          });
        }}>
          <label className="block text-sm">Bank or payment platform
            <select className="mt-1 block w-full rounded border p-2 sm:max-w-sm" required disabled={busy} value={receiptSource} onChange={e => setReceiptSource(e.target.value)}>
              <option value="">Select receipt source</option>
              {receiptSources.map(source => <option key={source} value={source}>{source}</option>)}
            </select>
          </label>
          <label className="block">Upload proof of payment (PDF, PNG or JPEG, up to 5 MB)
            <input className="block" type="file" accept=".pdf,.png,.jpeg,.jpg" required onChange={e => setReceipt(e.target.files[0])} />
          </label>
          <button className="btn-primary" disabled={busy || !receipt || !receiptSource}>Submit receipt</button>
        </form>}
        {awaitingReview && <div className="space-y-3">
          <button type="button" className="btn-primary" disabled={busy || !reviewed || Boolean(contract.availabilityWarning)} onClick={() => perform(async () => {
            const { data } = await api.post(path + '/receipt/verify', { receiptUploadedAt: contract.receiptUploadedAt });
            onBooked?.(data);
          }).finally(() => setReviewed(false))}>Verify payment and book venue</button>
          <form className="space-y-2" onSubmit={e => {
            e.preventDefault();
            perform(async () => { await update('/receipt/reject', { reason, receiptUploadedAt: contract.receiptUploadedAt }); setReviewed(false); setReason(''); });
          }}>
            <label className="block">Reason to return the receipt <textarea className="block w-full rounded border p-2" required maxLength={1000} value={reason} onChange={e => setReason(e.target.value)} /></label>
            <button className="rounded border px-4 py-2 disabled:opacity-50" disabled={busy || !reason.trim()}>Return receipt to client</button>
          </form>
        </div>}
      </>}
    </section>
  );
}
