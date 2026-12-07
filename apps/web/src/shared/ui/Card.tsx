import type { HTMLAttributes, ReactNode } from 'react';

interface CardProps extends HTMLAttributes<HTMLDivElement> {
  children: ReactNode;
  variant?: 'default' | 'hero' | 'dark';
}

const CARD_VARIANTS = {
  default: 'bg-white border border-slate-200/70 text-slate-900 shadow-[0_1px_2px_rgba(15,23,42,0.03)]',
  hero: 'bg-gradient-to-br from-[#14532D] to-[#166534] text-white border border-emerald-800 shadow-sm',
  dark: 'bg-[#0b3b20] text-white border border-emerald-900 shadow-sm',
};

export function Card({ children, variant = 'default', className = '', ...props }: CardProps) {
  return (
    <div className={`rounded-2xl p-5 ${CARD_VARIANTS[variant]} ${className}`} {...props}>
      {children}
    </div>
  );
}

export function CardHeader({
  title,
  subtitle,
  action,
  className = '',
}: {
  title: string;
  subtitle?: string;
  action?: ReactNode;
  className?: string;
}) {
  return (
    <div className={`flex items-start justify-between gap-3 mb-4 ${className}`}>
      <div>
        <h3 className="text-base font-semibold tracking-tight">{title}</h3>
        {subtitle && <p className="text-xs text-slate-500 mt-0.5">{subtitle}</p>}
      </div>
      {action}
    </div>
  );
}
