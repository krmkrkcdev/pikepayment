import { useCallback, useEffect, useRef, useState } from 'react';

/**
 * Loads something and loads it again every `everyMs` while `again(value)` says so. Stops when the page is left.
 * Keeps the last value while a reload is running, so the page does not flicker.
 */
export function usePolling<T>(load: () => Promise<T>, everyMs: number, again: (value: T) => boolean) {
  const [value, setValue] = useState<T | null>(null);
  const [error, setError] = useState<unknown>(null);
  const loadRef = useRef(load);
  const againRef = useRef(again);
  loadRef.current = load;
  againRef.current = again;
  const [round, setRound] = useState(0);

  const reload = useCallback(() => setRound((r) => r + 1), []);

  useEffect(() => {
    let stopped = false;
    let timer: ReturnType<typeof setTimeout> | undefined;
    const tick = async () => {
      try {
        const next = await loadRef.current();
        if (stopped) {
          return;
        }
        setValue(next);
        setError(null);
        if (againRef.current(next)) {
          timer = setTimeout(tick, everyMs);
        }
      } catch (err) {
        if (!stopped) {
          setError(err);
          timer = setTimeout(tick, everyMs * 3);
        }
      }
    };
    tick();
    return () => {
      stopped = true;
      clearTimeout(timer);
    };
  }, [everyMs, round]);

  return { value, error, reload };
}
