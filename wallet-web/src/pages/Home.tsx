import { api, ApiError, type MoneyRequest, type Movement } from '../api';
import { useI18n, type Key } from '../i18n';
import { BankIcon, CardIcon, InIcon, LedgerIcon, OutIcon, SendIcon } from '../icons';
import { formatMoney, formatSigned } from '../money';
import { Link, StatusBadge, useErrorText } from '../ui';
import { usePolling } from '../usePolling';

interface Overview {
  balance: number | null;
  balanceError: unknown;
  movements: Movement[] | null;
  requests: MoneyRequest[];
}

/** The balance and the movements come from the ledger, the open requests from the wallet. Each may fail alone. */
async function loadOverview(): Promise<Overview> {
  const [balance, movements, requests] = await Promise.allSettled([api.balance(), api.movements(), api.requests()]);
  if (requests.status === 'rejected' && requests.reason instanceof ApiError && requests.reason.status === 401) {
    throw requests.reason;
  }
  return {
    balance: balance.status === 'fulfilled' ? balance.value.balance : null,
    balanceError: balance.status === 'rejected' ? balance.reason : null,
    movements: movements.status === 'fulfilled' ? movements.value : null,
    requests: requests.status === 'fulfilled' ? requests.value : [],
  };
}

export function HomePage() {
  const { t, locale } = useI18n();
  const errorText = useErrorText();
  // While something is open, look again every two seconds; otherwise once is enough.
  const { value } = usePolling(loadOverview, 2000, (o) => o.balance === null || o.requests.some((r) => r.status === 'PENDING'));

  const open = value?.requests.filter((r) => r.status === 'PENDING' && r.direction === 'OUT') ?? [];
  const failed = value?.requests.filter((r) => r.status === 'FAILED' && r.direction === 'OUT').slice(0, 3) ?? [];

  return (
    <main className="page">
      <section className="balance-card" aria-labelledby="balance-title">
        <h1 id="balance-title" className="balance-label">{t('home.balance')}</h1>
        {value === null ? (
          <p className="balance skeleton" aria-busy="true">&nbsp;</p>
        ) : value.balance === null ? (
          <p className="balance-unavailable" role="status">{t('home.balance.unavailable')}</p>
        ) : (
          <p className="balance" aria-live="polite">{formatMoney(value.balance, locale)}</p>
        )}
        <p className="balance-source"><LedgerIcon size={16} />{t('home.balance.source')}</p>
        <nav className="actions" aria-label={t('home.balance')}>
          <Link to="/top-up" className="action"><CardIcon />{t('home.action.topUp')}</Link>
          <Link to="/send" className="action"><SendIcon />{t('home.action.send')}</Link>
          <Link to="/withdraw" className="action"><BankIcon />{t('home.action.withdraw')}</Link>
        </nav>
        {value?.balanceError != null && value.balance === null && <p className="sr-only">{errorText(value.balanceError)}</p>}
      </section>

      {open.length > 0 && (
        <section className="panel" aria-labelledby="open-title">
          <h2 id="open-title">{t('home.open')}</h2>
          <p className="muted">{t('home.open.lead')}</p>
          <RequestList requests={open} />
        </section>
      )}

      {failed.length > 0 && (
        <section className="panel" aria-labelledby="failed-title">
          <h2 id="failed-title">{t('home.failed')}</h2>
          <RequestList requests={failed} />
        </section>
      )}

      <section className="panel" aria-labelledby="movements-title">
        <h2 id="movements-title">{t('home.movements')}</h2>
        {value?.movements === null ? (
          <p className="muted">{t('error.ledger_unavailable')}</p>
        ) : value && value.movements.length === 0 ? (
          <p className="muted">{t('home.movements.empty')}</p>
        ) : (
          <ul className="rows">
            {value?.movements?.map((m, i) => <MovementRow key={`${m.at}-${i}`} movement={m} />)}
          </ul>
        )}
      </section>
    </main>
  );
}

function MovementRow({ movement: m }: { movement: Movement }) {
  const { t, locale } = useI18n();
  const incoming = m.amount > 0;
  const title = m.kind === 'TRANSFER'
    ? t(incoming ? 'kind.TRANSFER.in' : 'kind.TRANSFER.out', { name: m.counterparty?.name ?? '?' })
    : t(`kind.${m.kind}` as Key);
  const body = (
    <>
      <span className={`row-icon ${incoming ? 'in' : 'out'}`}>{incoming ? <InIcon size={18} /> : <OutIcon size={18} />}</span>
      <span className="row-main">
        <span className="row-title">{title}</span>
        <span className="row-sub">
          {new Date(m.at).toLocaleString(locale, { dateStyle: 'medium', timeStyle: 'short' })}
          {m.note && <> · {m.note}</>}
        </span>
      </span>
      <span className="row-end">
        <span className={`amount ${incoming ? 'in' : 'out'}`}>{formatSigned(m.amount, locale)}</span>
        <span className="row-sub">{t('home.movements.after', { balance: formatMoney(m.balanceAfter, locale) })}</span>
      </span>
    </>
  );
  return <li>{m.requestId ? <Link to={`/requests/${m.requestId}`} className="row">{body}</Link> : <div className="row">{body}</div>}</li>;
}

export function RequestList({ requests }: { requests: MoneyRequest[] }) {
  const { t, locale } = useI18n();
  return (
    <ul className="rows">
      {requests.map((r) => {
        const type = r.type === 'TRANSFER' ? t(r.direction === 'OUT' ? 'type.TRANSFER.out' : 'type.TRANSFER.in') : t(`type.${r.type}` as Key);
        return (
          <li key={r.id}>
            <Link to={`/requests/${r.id}`} className="row">
              <span className="row-main">
                <span className="row-title">{type}{r.counterparty && <> · {r.counterparty.name}</>}</span>
                <span className="row-sub">{new Date(r.createdAt).toLocaleString(locale, { dateStyle: 'medium', timeStyle: 'short' })}</span>
              </span>
              <span className="row-end">
                <span className="amount">{formatMoney(r.amount, locale)}</span>
                <StatusBadge status={r.status} />
              </span>
            </Link>
          </li>
        );
      })}
    </ul>
  );
}
