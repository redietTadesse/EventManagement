import React from 'react';
import { CheckBadgeIcon } from '@heroicons/react/24/outline';

const Badge = ({ children, variant = 'gray', className = '' }) => {
  const variantClasses = {
    gray: 'bg-slate-100 text-slate-700',
    green: 'bg-indigo-100 text-indigo-700',
    emerald: 'bg-indigo-100 text-indigo-700',
    amber: 'bg-amber-100 text-amber-700',
    rose: 'bg-rose-100 text-rose-700',
    sky: 'bg-indigo-50 text-indigo-700',
    indigo: 'bg-indigo-100 text-indigo-800',
    blue: 'bg-indigo-50 text-indigo-700',
    peach: 'bg-brand-peach text-brand-ink',
  };

  return (
    <span
      className={`inline-flex items-center gap-1.5 px-2.5 py-1 rounded-full text-xs font-medium ${variantClasses[variant] || variantClasses.gray} ${className}`}
    >
      {children}
    </span>
  );
};

export function FaydaVerifiedBadge({ verifiedAt, className = '' }) {
  if (!verifiedAt) return null;
  const dateLabel = new Date(verifiedAt).toLocaleDateString();
  return (
    <span
      title={`Fayda verified on ${dateLabel}`}
      className={`inline-flex items-center gap-2 rounded-full border border-emerald-300 bg-emerald-100 px-3.5 py-1.5 text-sm font-semibold text-emerald-900 ${className}`}
    >
      <CheckBadgeIcon className="h-5 w-5 shrink-0" aria-hidden="true" />
      <span>Fayda verified</span>
    </span>
  );
}

export default Badge;
