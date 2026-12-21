import { createContext, useContext } from 'react';
import type { User } from './api';

export interface Auth {
  user: User | null;
  setUser: (user: User | null) => void;
}

export const AuthContext = createContext<Auth | null>(null);

export function useAuth(): Auth {
  const auth = useContext(AuthContext);
  if (!auth) {
    throw new Error('useAuth needs an AuthContext');
  }
  return auth;
}
