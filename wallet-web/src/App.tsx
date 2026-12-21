import { useEffect, useMemo, useState } from 'react';
import { api, type User } from './api';
import { AuthContext } from './auth';
import { I18nContext, initialLanguage, translate, useI18n, type I18n, type Language } from './i18n';
import { AuthPage } from './pages/Auth';
import { HomePage } from './pages/Home';
import { RequestPage } from './pages/RequestDetail';
import { SendPage } from './pages/Send';
import { TopUpPage } from './pages/TopUp';
import { WithdrawPage } from './pages/Withdraw';
import { navigate, usePath } from './router';
import { Link, PageTitle } from './ui';

function Routes({ path }: { path: string }) {
  const request = /^\/requests\/([0-9a-f-]{36})$/.exec(path);
  if (request) {
    return <RequestPage key={request[1]} id={request[1]} />;
  }
  switch (path) {
    case '/':
      return <HomePage />;
    case '/top-up':
      return <TopUpPage />;
    case '/send':
      return <SendPage />;
    case '/withdraw':
      return <WithdrawPage />;
    default:
      return <NotFound />;
  }
}

function NotFound() {
  const { t } = useI18n();
  return <main className="page"><PageTitle title={t('notFound.title')} /></main>;
}

export function App() {
  const path = usePath();
  const [language, setLanguage] = useState<Language>(initialLanguage);
  const [user, setUser] = useState<User | null>(null);
  const [checked, setChecked] = useState(false);

  useEffect(() => {
    api.me().then(setUser).catch(() => setUser(null)).finally(() => setChecked(true));
  }, []);

  useEffect(() => {
    document.documentElement.lang = language;
    document.title = translate(language, 'app.name');
    window.localStorage.setItem('pp-lang', language);
  }, [language]);

  const i18n = useMemo<I18n>(() => ({
    language,
    locale: language === 'tr' ? 'tr-TR' : 'en-GB',
    t: (key, values) => translate(language, key, values),
    setLanguage,
  }), [language]);

  async function logOut() {
    await api.logOut().catch(() => undefined);
    setUser(null);
    navigate('/login', true);
  }

  return (
    <I18nContext.Provider value={i18n}>
      <AuthContext.Provider value={{ user, setUser }}>
        <a href="#main" className="skip">{i18n.t('nav.home')}</a>
        <header className="top">
          <div className="top-inner">
            <Link to="/" className="brand">
              <span className="brand-mark" aria-hidden="true">P</span>
              <span>{i18n.t('app.name')}</span>
            </Link>
            <div className="top-end">
              <button className="link-button" type="button" onClick={() => setLanguage(language === 'tr' ? 'en' : 'tr')}
                      lang={language === 'tr' ? 'en' : 'tr'}>
                {i18n.t('nav.language')}
              </button>
              {user && (
                <>
                  <span className="who">{user.name}</span>
                  <button className="link-button" type="button" onClick={logOut}>{i18n.t('nav.logout')}</button>
                </>
              )}
            </div>
          </div>
        </header>
        <div id="main">
          {!checked ? null : user ? <Routes path={path} /> : <AuthPage mode={path === '/signup' ? 'signup' : 'login'} />}
        </div>
        <footer className="demo-note">{i18n.t('app.demo')}</footer>
      </AuthContext.Provider>
    </I18nContext.Provider>
  );
}
