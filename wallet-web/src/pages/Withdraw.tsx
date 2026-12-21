import { useEffect, useState, type FormEvent } from 'react';
import { api } from '../api';
import { useI18n } from '../i18n';
import { formatMoney } from '../money';
import { Notice, PageTitle, useErrorText } from '../ui';
import { useMoneySubmit } from '../useMoneySubmit';
import { AmountField, checkAmount } from './AmountField';

export function WithdrawPage() {
  const { t, locale } = useI18n();
  const errorText = useErrorText();
  const [available, setAvailable] = useState<number | null>(null);
  const [text, setText] = useState('');
  const [touched, setTouched] = useState(false);
  const { submit, busy, error, lostConnection } = useMoneySubmit();
  const { amount, error: amountError } = checkAmount(text, t);

  useEffect(() => {
    api.balance().then((b) => setAvailable(b.balance)).catch(() => setAvailable(null));
  }, []);

  function onSubmit(e: FormEvent) {
    e.preventDefault();
    setTouched(true);
    if (amount !== null) {
      submit(String(amount), (key) => api.withdraw(key, amount));
    }
  }

  return (
    <main className="page">
      <PageTitle title={t('withdraw.title')} lead={t('withdraw.lead')} />
      <form className="panel" onSubmit={onSubmit}>
        {available !== null && <p className="muted">{t('withdraw.available', { amount: formatMoney(available, locale) })}</p>}
        <AmountField value={text} onChange={setText} error={touched ? amountError : null} />
        {lostConnection && <Notice tone="warning">{t('form.retrySafe')}</Notice>}
        {error != null && !lostConnection && <Notice tone="error">{errorText(error)}</Notice>}
        <button className="button primary wide" type="submit" disabled={busy}>
          {t('withdraw.submit', { amount: amount === null ? '' : formatMoney(amount, locale) })}
        </button>
      </form>
    </main>
  );
}
