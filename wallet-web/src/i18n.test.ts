import { dictionaries, translate } from './i18n';

describe('the dictionaries', () => {
  it('have the same keys and the same placeholders in both languages', () => {
    const placeholders = (text: string) => [...text.matchAll(/\{(\w+)\}/g)].map((m) => m[1]).sort();
    expect(Object.keys(dictionaries.en).sort()).toEqual(Object.keys(dictionaries.tr).sort());
    for (const key of Object.keys(dictionaries.tr) as (keyof typeof dictionaries.tr)[]) {
      expect(placeholders(dictionaries.en[key]), key).toEqual(placeholders(dictionaries.tr[key]));
    }
  });

  it('explain every reason the wallet service can give', () => {
    const reasons = ['payment_in_progress', 'payment_no_answer', 'ledger_no_answer', 'capture_not_booked', 'payment_in_review',
      'insufficient_balance', 'card_declined', 'payment_failed', 'payment_voided', 'payment_refused'];
    for (const reason of reasons) {
      expect(Object.keys(dictionaries.tr)).toContain(`reason.${reason}`);
    }
  });

  it('fill in values', () => {
    expect(translate('tr', 'send.found', { name: 'Ayşe' })).toBe('Alıcı: Ayşe');
  });
});
