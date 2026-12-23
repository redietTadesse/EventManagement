import { useId, useRef, useState } from 'react';
import { extractSignature } from '../utils/signatureImage';

/** Collects a typed name, an optional signature image and explicit consent before signing. */
export default function ContractSignatureForm({ savedName, savedImage, busy, onSign, submitLabel = 'Sign contract' }) {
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
    <button className="btn-primary" disabled={!canSubmit}>{submitLabel}</button>
  </form>;
}
