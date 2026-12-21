/** The wallet service's API. Every call sends the session cookie; none of them can read it. */

export interface User {
  id: string;
  email: string;
  name: string;
}

export interface Person {
  name: string;
  email: string;
}

export type Status = 'PENDING' | 'COMPLETED' | 'FAILED';
export type RequestType = 'TOP_UP' | 'TRANSFER' | 'WITHDRAWAL';

export interface MoneyRequest {
  id: string;
  type: RequestType;
  direction: 'IN' | 'OUT';
  status: Status;
  reason: string | null;
  amount: number;
  currency: string;
  counterparty: Person | null;
  note: string | null;
  createdAt: string;
  updatedAt: string;
  cardToken: string | null;
  paymentId: string | null;
}

export interface Movement {
  kind: RequestType;
  amount: number;
  balanceAfter: number;
  at: string;
  requestId: string | null;
  counterparty: Person | null;
  note: string | null;
}

export interface Card {
  token: string;
  label: string;
}

export class ApiError extends Error {
  constructor(
    readonly status: number,
    readonly code: string,
    detail?: string,
    readonly fields: string[] = [],
  ) {
    super(detail ?? code);
  }
}

async function call<T>(method: string, path: string, body?: unknown, idempotencyKey?: string): Promise<T> {
  const headers: Record<string, string> = {};
  if (body !== undefined) {
    headers['Content-Type'] = 'application/json';
  }
  if (idempotencyKey) {
    headers['Idempotency-Key'] = idempotencyKey;
  }
  let response: Response;
  try {
    response = await fetch(path, {
      method,
      headers,
      credentials: 'same-origin',
      body: body === undefined ? undefined : JSON.stringify(body),
    });
  } catch {
    // No answer at all. For a request that moves money this is the case the Idempotency-Key exists for.
    throw new ApiError(0, 'network');
  }
  if (!response.ok) {
    const problem = await response.json().catch(() => ({}));
    throw new ApiError(response.status, problem.code ?? 'unknown', problem.detail, problem.fields ?? []);
  }
  return response.status === 204 ? (undefined as T) : ((await response.json()) as T);
}

export const api = {
  me: () => call<User>('GET', '/api/me'),
  signUp: (email: string, name: string, password: string) => call<User>('POST', '/api/auth/signup', { email, name, password }),
  logIn: (email: string, password: string) => call<User>('POST', '/api/auth/login', { email, password }),
  logOut: () => call<void>('POST', '/api/auth/logout', {}),
  balance: () => call<{ balance: number; currency: string }>('GET', '/api/wallet'),
  movements: () => call<Movement[]>('GET', '/api/wallet/movements?limit=50'),
  requests: () => call<MoneyRequest[]>('GET', '/api/requests?limit=20'),
  request: (id: string) => call<MoneyRequest>('GET', `/api/requests/${encodeURIComponent(id)}`),
  person: (email: string) => call<Person>('GET', `/api/people?email=${encodeURIComponent(email)}`),
  cards: () => call<Card[]>('GET', '/api/cards'),
  settings: () => call<{ journeyUrl: string | null }>('GET', '/api/settings'),
  topUp: (key: string, amount: number, cardToken: string) => call<MoneyRequest>('POST', '/api/top-ups', { amount, cardToken }, key),
  transfer: (key: string, toEmail: string, amount: number, note: string) =>
    call<MoneyRequest>('POST', '/api/transfers', { toEmail, amount, note }, key),
  withdraw: (key: string, amount: number) => call<MoneyRequest>('POST', '/api/withdrawals', { amount }, key),
};

/** A new key for a new request. A retry of the same request must reuse the key it got the first time. */
export function newKey(): string {
  return crypto.randomUUID();
}
