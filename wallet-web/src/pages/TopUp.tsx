import { useEffect, useState, type FormEvent } from 'react';
import { api, type Card } from '../api';
import { useI18n, type Key } from '../i18n';
import { formatMoney } from '../money';
import { Notice, PageTitle, useErrorText } from '../ui';
import { useMoneySubmit } from '../useMoneySubmit';
import { AmountField, checkAmount } from './AmountField';

export function TopUpPage() {
  const { t, locale } = useI18n();
  const errorText = useErrorText();
  const [cards, setCards] = useState<Card[]>([]);
  const [card, setCard] = useState('tok_test_card');
  const [text, setText] = useState('100');
  const [touched, setTouched] = useState(false);
  const { submit, busy, error, lostConnection } = useMoneySubmit();
  const { amount, error: amountError } = checkAmount(text, t);

  useEffect(() => {
    api.cards().then(setCards).catch(() => setCards([]));
  }, []);

  function onSubmit(e: FormEvent) {
    e.preventDefault();
    setTouched(true);
    if (amount !== null) {
      submit(`${amount}|${card}`, (key) => api.topUp(key, amount, card));
    }
  }

  return (
    <main className="page">
      <PageTitle title={t('topUp.title')} lead={t('topUp.lead')} />
      <form className="panel" onSubmit={onSubmit}>
        <AmountField value={text} onChange={setText} error={touched ? amountError : null} />
        <fieldset className="cards">
          <legend>{t('topUp.card')}</legend>
          {cards.map((c) => (
            <label key={c.token} className={`card-option${card === c.token ? ' selected' : ''}`}>
              <input type="radio" name="card" value={c.token} checked={card === c.token} onChange={() => setCard(c.token)} />
              <span>
                <span className="card-name">{t(`card.${c.label}` as Key)}</span>
                <span className="card-about">{t(`card.${c.label}.about` as Key)}</span>
              </span>
            </label>
          ))}
        </fieldset>
        {lostConnection && <Notice tone="warning">{t('form.retrySafe')}</Notice>}
        {error != null && !lostConnection && <Notice tone="error">{errorText(error)}</Notice>}
        <button className="button primary wide" type="submit" disabled={busy}>
          {t('topUp.submit', { amount: amount === null ? '' : formatMoney(amount, locale) })}
        </button>
      </form>
    </main>
  );
}
