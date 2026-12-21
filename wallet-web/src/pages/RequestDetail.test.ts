import type { MoneyRequest } from '../api';
import { stepsOf } from './RequestDetail';

const base: MoneyRequest = {
  id: 'r', type: 'TOP_UP', direction: 'OUT', status: 'PENDING', reason: null, amount: 100, currency: 'TRY', counterparty: null,
  note: null, createdAt: '', updatedAt: '', cardToken: 'tok_test_card', paymentId: null,
};

describe('the steps of a top-up', () => {
  it('wait for the card first, then for the ledger', () => {
    expect(stepsOf({ ...base, reason: 'payment_in_progress' }).map((s) => s.state)).toEqual(['done', 'now', 'later']);
    expect(stepsOf({ ...base, reason: 'ledger_no_answer' }).map((s) => s.state)).toEqual(['done', 'done', 'now']);
    expect(stepsOf({ ...base, status: 'COMPLETED' }).map((s) => s.state)).toEqual(['done', 'done', 'done']);
  });

  it('say that the card was not charged when the payment failed', () => {
    expect(stepsOf({ ...base, status: 'FAILED', reason: 'card_declined' }).map((s) => s.key)).toEqual(['step.saved', 'step.card.failed']);
  });

  it('of a transfer have no card', () => {
    expect(stepsOf({ ...base, type: 'TRANSFER', cardToken: null, status: 'COMPLETED' }).map((s) => s.key)).toEqual(['step.saved', 'step.move']);
  });
});
