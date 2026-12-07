import type { ReactNode } from 'react';

export type BadgeTone = 'green' | 'amber' | 'rose' | 'slate' | 'blue';

const TONE_CLASSES: Record<BadgeTone, string> = {
  green: 'bg-emerald-50 text-emerald-800 border-emerald-200',
  amber: 'bg-amber-50 text-amber-800 border-amber-200',
  rose: 'bg-rose-50 text-rose-700 border-rose-200',
  slate: 'bg-slate-100 text-slate-700 border-slate-200',
  blue: 'bg-sky-50 text-sky-800 border-sky-200',
};

export function Badge({
  tone = 'slate',
  className = '',
  children,
}: {
  tone?: BadgeTone;
  className?: string;
  children: ReactNode;
}) {
  return (
    <span
      className={`inline-flex items-center gap-1 rounded-full border px-2.5 py-0.5 text-xs font-medium ${TONE_CLASSES[tone]} ${className}`}
    >
      {children}
    </span>
  );
}

// eslint-disable-next-line react-refresh/only-export-components
export function statusTone(status: string | undefined | null): BadgeTone {
  switch (status) {
    case 'ACTIVE':
    case 'ONLINE':
    case 'COMPLETED':
    case 'DONE':
    case 'SUCCESS':
    case 'AVAILABLE':
    case 'RESOLVED':
      return 'green';
    case 'MAINTENANCE':
    case 'WARNING':
    case 'IN_PROGRESS':
    case 'PENDING_PAYMENT':
    case 'PENDING_REVIEW':
    case 'PENDING':
    case 'ACKNOWLEDGED':
    case 'RESERVED':
    case 'NEEDS_RECONCILIATION':
    case 'IN_REVIEW':
      return 'amber';
    case 'OFFLINE':
    case 'CRITICAL':
    case 'FAILED':
    case 'DISPENSE_FAILED':
    case 'PAYMENT_FAILED':
    case 'EXPIRED':
    case 'REJECTED':
    case 'ERROR':
    case 'OPEN':
      return 'rose';
    case 'ASSIGNED':
    case 'DISPENSING':
    case 'PAID':
    case 'SENT':
    case 'ACCEPTED':
    case 'RECONCILED':
      return 'blue';
    default:
      return 'slate';
  }
}
