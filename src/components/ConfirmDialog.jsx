import { Dialog } from '@headlessui/react';

export default function ConfirmDialog({
  open,
  title,
  children,
  confirmLabel = 'Confirm',
  cancelLabel = 'Cancel',
  tone = 'danger',
  confirmDisabled = false,
  cancelDisabled = false,
  onConfirm,
  onCancel,
}) {
  return <Dialog open={open} onClose={onCancel} className="relative z-[80]">
    <div className="fixed inset-0 bg-slate-950/50" aria-hidden="true" />
    <div className="fixed inset-0 flex items-center justify-center p-4">
      <Dialog.Panel className="w-full max-w-md rounded-2xl bg-white p-6 shadow-xl">
        <Dialog.Title className="text-lg font-semibold text-slate-900">{title}</Dialog.Title>
        <div className="mt-2 text-sm leading-relaxed text-slate-600">{children}</div>
        <div className="mt-6 flex justify-end gap-3">
          <button type="button" className="btn-outline" disabled={cancelDisabled} onClick={onCancel}>{cancelLabel}</button>
          <button type="button" className={tone === 'danger' ? 'btn-danger' : 'btn-primary'} disabled={confirmDisabled} onClick={onConfirm}>{confirmLabel}</button>
        </div>
      </Dialog.Panel>
    </div>
  </Dialog>;
}
