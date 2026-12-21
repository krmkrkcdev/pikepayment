import { useState, type FormEvent } from 'react';
import { api } from '../api';
import { useAuth } from '../auth';
import { useI18n } from '../i18n';
import { navigate } from '../router';
import { Field, Link, Notice, useErrorText } from '../ui';

/** Login and sign-up share one form; sign-up only adds the name. */
export function AuthPage({ mode }: { mode: 'login' | 'signup' }) {
  const { t } = useI18n();
  const { setUser } = useAuth();
  const errorText = useErrorText();
  const [email, setEmail] = useState('');
  const [name, setName] = useState('');
  const [password, setPassword] = useState('');
  const [error, setError] = useState<string | null>(null);
  const [busy, setBusy] = useState(false);
  const signUp = mode === 'signup';

  async function submit(e: FormEvent) {
    e.preventDefault();
    setBusy(true);
    setError(null);
    try {
      const user = signUp ? await api.signUp(email, name, password) : await api.logIn(email, password);
      setUser(user);
      navigate(window.location.pathname === '/login' || window.location.pathname === '/signup' ? '/' : window.location.pathname, true);
    } catch (err) {
      setError(errorText(err));
    } finally {
      setBusy(false);
    }
  }

  return (
    <main className="auth">
      <div className="auth-card">
        <h1>{t(signUp ? 'auth.signup.title' : 'auth.login.title')}</h1>
        <p className="lead">{t(signUp ? 'auth.signup.lead' : 'auth.login.lead')}</p>
        <form onSubmit={submit} noValidate={false}>
          <Field label={t('auth.email')}>
            {(p) => <input {...p} type="email" autoComplete="email" required maxLength={254} value={email}
                           onChange={(e) => setEmail(e.target.value)} />}
          </Field>
          {signUp && (
            <Field label={t('auth.name')}>
              {(p) => <input {...p} type="text" autoComplete="name" required maxLength={60} value={name}
                             onChange={(e) => setName(e.target.value)} />}
            </Field>
          )}
          <Field label={t('auth.password')} hint={signUp ? t('auth.password.hint') : undefined}>
            {(p) => <input {...p} type="password" autoComplete={signUp ? 'new-password' : 'current-password'} required
                           minLength={signUp ? 10 : undefined} maxLength={64} value={password}
                           onChange={(e) => setPassword(e.target.value)} />}
          </Field>
          {error && <Notice tone="error">{error}</Notice>}
          <button className="button primary wide" type="submit" disabled={busy}>
            {t(signUp ? 'auth.signup.submit' : 'auth.login.submit')}
          </button>
        </form>
        <p className="switch">
          <Link to={signUp ? '/login' : '/signup'}>{t(signUp ? 'auth.signup.switch' : 'auth.login.switch')}</Link>
        </p>
      </div>
    </main>
  );
}
