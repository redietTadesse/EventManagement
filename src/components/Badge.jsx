import React from 'react';
import { CheckBadgeIcon } from '@heroicons/react/24/outline';

const Badge = ({ children, variant = 'gray', className = '' }) => {
  const variantClasses = {
    gray: 'bg-gray-100 text-gray-700',
    green: 'bg-emerald-100 text-emerald-700',
    amber: 'bg-amber-100 text-amber-700',
    rose: 'bg-rose-100 text-rose-700',
    sky: 'bg-sky-100 text-sky-700',
    indigo: 'bg-indigo-100 text-indigo-700',
    blue: 'bg-blue-100 text-blue-700',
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
      className={`inline-flex items-center gap-1 rounded-full border border-emerald-200 bg-emerald-50 px-2.5 py-0.5 text-xs font-medium text-emerald-700 ${className}`}
    >
      <CheckBadgeIcon className="h-3.5 w-3.5 shrink-0" aria-hidden="true" />
      <span>Fayda verified</span>
    </span>
  );
}

export default Badge;