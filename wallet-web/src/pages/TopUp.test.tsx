import { act, render, screen } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { I18nContext, translate, type I18n } from '../i18n';
import { TopUpPage } from './TopUp';

const i18n: I18n = { language: 'en', locale: 'en-GB', t: (k, v) => translate('en', k, v), setLanguage: () => undefined };

function renderPage() {
  return render(<I18nContext.Provider value={i18n}><TopUpPage /></I18nContext.Provider>);
}

describe('the top-up form', () => {
  const sent: { key: string | null; body: string }[] = [];

  beforeEach(() => {
    sent.length = 0;
    let topUps = 0;
    vi.stubGlobal('fetch', vi.fn(async (path: string, init: RequestInit) => {
      if (path === '/api/cards') {
        return new Response(JSON.stringify([{ token: 'tok_test_card', label: 'works' }, { token: 'tok_authorize_decline', label: 'declined' }]));
      }
      sent.push({ key: (init.headers as Record<string, string>)['Idempotency-Key'] ?? null, body: String(init.body) });
      topUps++;
      if (topUps === 1) {
        // The first answer never comes back.
        throw new TypeError('Failed to fetch');
      }
      return new Response(JSON.stringify({ id: '00000000-0000-0000-0000-000000000001', status: 'PENDING' }), { status: 202 });
    }));
  });

  afterEach(() => vi.unstubAllGlobals());

  it('sends the same request again with the same key after a lost answer', async () => {
    renderPage();
    const button = await screen.findByRole('button', { name: /Top up/ });
    await userEvent.click(button);
    expect(await screen.findByText(/You can press the same button again/)).toBeTruthy();
    await act(() => userEvent.click(button));
    expect(sent).toHaveLength(2);
    expect(sent[0].key).toBeTruthy();
    expect(sent[1].key).toBe(sent[0].key);
    expect(window.location.pathname).toBe('/requests/00000000-0000-0000-0000-000000000001');
  });

  it('asks with a new key when the request changes', async () => {
    renderPage();
    await userEvent.click(await screen.findByRole('button', { name: /Top up/ }));
    await screen.findByText(/You can press the same button again/);
    await userEvent.click(screen.getByLabelText(/A declined card/));
    await act(() => userEvent.click(screen.getByRole('button', { name: /Top up/ })));
    expect(sent).toHaveLength(2);
    expect(sent[1].key).not.toBe(sent[0].key);
    expect(sent[1].body).toContain('tok_authorize_decline');
  });

  it('does not send an amount that is not money', async () => {
    renderPage();
    const amount = await screen.findByLabelText(/Amount/);
    await userEvent.clear(amount);
    await userEvent.type(amount, '1.000');
    await userEvent.click(screen.getByRole('button', { name: /Top up/ }));
    expect(await screen.findByText(/Enter a valid amount/)).toBeTruthy();
    expect(sent).toHaveLength(0);
  });
});
