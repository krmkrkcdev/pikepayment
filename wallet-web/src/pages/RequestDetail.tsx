import { useEffect, useState } from 'react';
import { api, ApiError, type MoneyRequest } from '../api';
import { has, useI18n, type Key } from '../i18n';
import { ArrowIcon, CheckIcon, ClockIcon, CrossIcon } from '../icons';
import { formatMoney } from '../money';
import { Link, Notice, PageTitle, StatusBadge } from '../ui';
import { usePolling } from '../usePolling';

type StepState = 'done' | 'now' | 'later' | 'failed';
interface Step {
  key: Key;
  state: StepState;
}

/** Reasons that mean the card payment is behind us and only the ledger is left. */
const LEDGER_REASONS = new Set(['capture_not_booked', 'ledger_no_answer']);

/** What happened, in the order it happens, from what the server says now. */
export function stepsOf(r: MoneyRequest): Step[] {
  const done = r.status === 'COMPLETED';
  const failed = r.status === 'FAILED';
  if (r.type === 'TOP_UP') {
    const cardDone = done || (r.status === 'PENDING' && LEDGER_REASONS.has(r.reason ?? ''));
    return [
      { key: 'step.saved', state: 'done' },
      failed ? { key: 'step.card.failed', state: 'failed' } : { key: cardDone ? 'step.card' : 'step.card.now', state: cardDone ? 'done' : 'now' },
      ...(failed ? [] : [{ key: (done ? 'step.ledger' : 'step.ledger.now') as Key, state: (done ? 'done' : cardDone ? 'now' : 'later') as StepState }]),
    ];
  }
  const [doneKey, nowKey]: [Key, Key] = r.type === 'TRANSFER' ? ['step.move', 'step.move.now'] : ['step.out', 'step.out.now'];
  return [
    { key: 'step.saved', state: 'done' },
    failed ? { key: 'step.move.failed', state: 'failed' } : { key: done ? doneKey : nowKey, state: done ? 'done' : 'now' },
  ];
}

const STEP_ICON: Record<StepState, React.ReactNode> = {
  done: <CheckIcon size={16} />,
  now: <ClockIcon size={16} />,
  later: <ClockIcon size={16} />,
  failed: <CrossIcon size={16} />,
};

export function RequestPage({ id }: { id: string }) {
  const { t, locale } = useI18n();
  const [journeyUrl, setJourneyUrl] = useState<string | null>(null);
  // Every second while undecided: the system is retrying in the background, this page only watches.
  const { value: request, error } = usePolling(() => api.request(id), 1000, (r) => r.status === 'PENDING');

  useEffect(() => {
    api.settings().then((s) => setJourneyUrl(s.journeyUrl)).catch(() => setJourneyUrl(null));
  }, []);

  if (error instanceof ApiError && error.status === 404) {
    return (
      <main className="page">
        <PageTitle title={t('request.notFound')} />
      </main>
    );
  }
  if (!request) {
    return <main className="page" aria-busy="true" />;
  }

  const reasonKey = `reason.${request.reason}`;
  const reason = request.reason && has(reasonKey) ? t(reasonKey) : request.reason;
  const counterpartyLabel = request.direction === 'OUT' ? 'request.counterparty.OUT' : 'request.counterparty.IN';

  return (
    <main className="page">
      <PageTitle title={t(`request.title.${request.type}` as Key)} />
      <section className={`panel result result-${request.status.toLowerCase()}`} aria-live="polite">
        <div className="result-head">
          <p className="result-amount">{formatMoney(request.amount, locale)}</p>
          <StatusBadge status={request.status} />
        </div>
        {request.status === 'FAILED' && reason && <p className="result-reason">{reason}</p>}
        <dl className="facts">
          {request.counterparty && (<><dt>{t(counterpartyLabel)}</dt><dd>{request.counterparty.name} · {request.counterparty.email}</dd></>)}
          {request.note && (<><dt>{t('request.note')}</dt><dd>{request.note}</dd></>)}
          {request.cardToken && (<><dt>{t('request.card')}</dt><dd><code>{request.cardToken}</code></dd></>)}
          <dt>{t('request.created')}</dt>
          <dd>{new Date(request.createdAt).toLocaleString(locale, { dateStyle: 'medium', timeStyle: 'medium' })}</dd>
          <dt>{t('request.id')}</dt>
          <dd><code>{request.id}</code></dd>
        </dl>
      </section>

      <section className="panel" aria-labelledby="what-title">
        <h2 id="what-title">{t('request.what')}</h2>
        <ol className="steps">
          {stepsOf(request).map((s) => (
            <li key={s.key} className={`step step-${s.state}`}>
              <span className="step-icon">{STEP_ICON[s.state]}</span>
              <span>{t(s.key)}</span>
            </li>
          ))}
        </ol>
        {request.status === 'PENDING' && reason && (
          <Notice tone="warning"><strong>{t('request.why')}</strong> {reason}</Notice>
        )}
      </section>

      {request.type === 'TOP_UP' && request.paymentId && journeyUrl && (
        <a className="panel journey-link" href={`${journeyUrl}#${request.paymentId}`} target="_blank" rel="noopener">
          <span>
            <span className="row-title">{t('request.journey')}</span>
            <span className="row-sub">{t('request.journey.about')}</span>
          </span>
          <ArrowIcon />
        </a>
      )}

      {request.status !== 'PENDING' && <p><Link to="/" className="button">{t('nav.home')}</Link></p>}
    </main>
  );
}
