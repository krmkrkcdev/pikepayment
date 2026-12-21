import { useState, type FormEvent } from 'react';
import { api, ApiError, type Person } from '../api';
import { useAuth } from '../auth';
import { useI18n } from '../i18n';
import { formatMoney } from '../money';
import { Field, Notice, PageTitle, useErrorText } from '../ui';
import { useMoneySubmit } from '../useMoneySubmit';
import { AmountField, checkAmount } from './AmountField';

export function SendPage() {
  const { t, locale } = useI18n();
  const { user } = useAuth();
  const errorText = useErrorText();
  const [email, setEmail] = useState('');
  const [receiver, setReceiver] = useState<Person | null>(null);
  const [lookupError, setLookupError] = useState<string | null>(null);
  const [text, setText] = useState('');
  const [note, setNote] = useState('');
  const [touched, setTouched] = useState(false);
  const { submit, busy, error, lostConnection } = useMoneySubmit();
  const { amount, error: amountError } = checkAmount(text, t);

  async function find() {
    setLookupError(null);
    setReceiver(null);
    if (email.trim().toLowerCase() === user?.email) {
      setLookupError(t('send.self'));
      return;
    }
    try {
      setReceiver(await api.person(email.trim()));
    } catch (err) {
      setLookupError(err instanceof ApiError && err.status === 404 ? t('send.notFound') : errorText(err));
    }
  }

  function onSubmit(e: FormEvent) {
    e.preventDefault();
    if (!receiver) {
      find();
      return;
    }
    setTouched(true);
    if (amount !== null) {
      submit(`${receiver.email}|${amount}|${note}`, (key) => api.transfer(key, receiver.email, amount, note));
    }
  }

  return (
    <main className="page">
      <PageTitle title={t('send.title')} lead={t('send.lead')} />
      <form className="panel" onSubmit={onSubmit}>
        <Field label={t('send.email')} error={lookupError}>
          {(p) => (
            <div className="inline">
              <input {...p} type="email" autoComplete="off" required value={email}
                     onChange={(e) => { setEmail(e.target.value); setReceiver(null); }} />
              <button type="button" className="button" onClick={find} disabled={!email.trim()}>{t('send.check')}</button>
            </div>
          )}
        </Field>
        {receiver && <Notice tone="info">{t('send.found', { name: receiver.name })}</Notice>}
        {receiver && (
          <>
            <AmountField value={text} onChange={setText} error={touched ? amountError : null} />
            <Field label={t('send.note')}>
              {(p) => <input {...p} type="text" maxLength={140} value={note} onChange={(e) => setNote(e.target.value)} />}
            </Field>
            {lostConnection && <Notice tone="warning">{t('form.retrySafe')}</Notice>}
            {error != null && !lostConnection && <Notice tone="error">{errorText(error)}</Notice>}
            <button className="button primary wide" type="submit" disabled={busy}>
              {t('send.submit', { name: receiver.name, amount: amount === null ? '' : formatMoney(amount, locale) })}
            </button>
          </>
        )}
      </form>
    </main>
  );
}
