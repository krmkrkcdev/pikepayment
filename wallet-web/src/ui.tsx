import { useId, type ReactNode } from 'react';
import { ApiError, type Status } from './api';
import { has, useI18n } from './i18n';
import { CheckIcon, ClockIcon, CrossIcon } from './icons';
import { navigate } from './router';

export function Link({ to, className, children }: { to: string; className?: string; children: ReactNode }) {
  return (
    <a href={to} className={className} onClick={(e) => {
      if (e.metaKey || e.ctrlKey || e.shiftKey || e.button !== 0) {
        return;
      }
      e.preventDefault();
      navigate(to);
    }}>
      {children}
    </a>
  );
}

export function Field({ label, hint, error, children }: {
  label: string;
  hint?: string;
  error?: string | null;
  children: (props: { id: string; 'aria-describedby'?: string; 'aria-invalid'?: boolean }) => ReactNode;
}) {
  const id = useId();
  const hintId = hint ? `${id}-hint` : undefined;
  const errorId = error ? `${id}-error` : undefined;
  const describedBy = [hintId, errorId].filter(Boolean).join(' ') || undefined;
  return (
    <div className="field">
      <label htmlFor={id}>{label}</label>
      {children({ id, 'aria-describedby': describedBy, 'aria-invalid': error ? true : undefined })}
      {hint && <p id={hintId} className="hint">{hint}</p>}
      {error && <p id={errorId} className="field-error" role="alert">{error}</p>}
    </div>
  );
}

export function StatusBadge({ status }: { status: Status }) {
  const { t } = useI18n();
  const icon = status === 'COMPLETED' ? <CheckIcon size={16} /> : status === 'FAILED' ? <CrossIcon size={16} /> : <ClockIcon size={16} />;
  return <span className={`badge badge-${status.toLowerCase()}`}>{icon}{t(`status.${status}`)}</span>;
}

/** The message of an error from the API, in the reader's language. */
export function useErrorText(): (error: unknown) => string {
  const { t } = useI18n();
  return (error) => {
    const code = error instanceof ApiError ? `error.${error.code}` : 'error.unknown';
    return has(code) ? t(code) : error instanceof ApiError && error.message ? error.message : t('error.unknown');
  };
}

export function Notice({ tone, children }: { tone: 'info' | 'warning' | 'error'; children: ReactNode }) {
  return <div className={`notice notice-${tone}`} role={tone === 'error' ? 'alert' : 'status'}>{children}</div>;
}

export function PageTitle({ title, lead, back = true }: { title: string; lead?: string; back?: boolean }) {
  const { t } = useI18n();
  return (
    <header className="page-title">
      {back && <Link to="/" className="back">← {t('form.back')}</Link>}
      <h1>{title}</h1>
      {lead && <p className="lead">{lead}</p>}
    </header>
  );
}
