import { useRef, useState } from 'react';
import { ApiError, newKey, type MoneyRequest } from './api';
import { navigate } from './router';

/**
 * Sends a request that moves money and opens its page.
 *
 * The Idempotency-Key belongs to what is being asked: sending the same thing again, after a dropped connection or a
 * second click, reuses the key, so the server sees one request. Asking for something else gets a new key.
 */
export function useMoneySubmit() {
  const last = useRef<{ content: string; key: string } | null>(null);
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<unknown>(null);

  async function submit(content: string, send: (key: string) => Promise<MoneyRequest>) {
    if (busy) {
      return;
    }
    if (last.current?.content !== content) {
      last.current = { content, key: newKey() };
    }
    setBusy(true);
    setError(null);
    try {
      const request = await send(last.current.key);
      navigate(`/requests/${request.id}`);
    } catch (err) {
      setError(err);
    } finally {
      setBusy(false);
    }
  }

  const lostConnection = error instanceof ApiError && error.status === 0;
  return { submit, busy, error, lostConnection };
}
