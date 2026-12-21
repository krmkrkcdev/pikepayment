import { createContext, useContext } from 'react';

/** Turkish first: the dictionary everything else must match. */
const tr = {
  'app.name': 'PikePayment Cüzdan',
  'app.demo': 'Gösterim projesi: gerçek para yok, kartlar sahte, banka bir simülatör.',
  'nav.home': 'Ana sayfa',
  'nav.logout': 'Çıkış',
  'nav.language': 'English',

  'auth.login.title': 'Giriş yap',
  'auth.login.lead': 'Cüzdanına gir, para yükle ve arkadaşlarına gönder.',
  'auth.login.submit': 'Giriş yap',
  'auth.login.switch': 'Hesabın yok mu? Kayıt ol',
  'auth.signup.title': 'Kayıt ol',
  'auth.signup.lead': 'Bir dakikada cüzdan aç. Para yalnızca sahte test kartlarıyla yüklenir.',
  'auth.signup.submit': 'Hesabı aç',
  'auth.signup.switch': 'Hesabın var mı? Giriş yap',
  'auth.email': 'E-posta',
  'auth.name': 'Adın',
  'auth.password': 'Şifre',
  'auth.password.hint': 'En az 10 karakter.',

  'home.balance': 'Bakiyen',
  'home.balance.source': 'Bakiye her seferinde muhasebe defterinden okunur; cüzdan kendi kopyasını tutmaz.',
  'home.balance.unavailable': 'Bakiye şu an okunamıyor: defter cevap vermedi. Bu sıfır demek değil; birazdan yeniden dene.',
  'home.action.topUp': 'Para yükle',
  'home.action.send': 'Gönder',
  'home.action.withdraw': 'Bankaya çek',
  'home.open': 'Sonuçlanmayı bekleyenler',
  'home.open.lead': 'Bunlar henüz kesinleşmedi. Sistem kendiliğinden yeniden soruyor; senin bir şey yapman gerekmiyor.',
  'home.failed': 'Son başarısız işlemler',
  'home.movements': 'Hesap hareketleri',
  'home.movements.empty': 'Henüz hareket yok. İlk parayı test kartıyla yükleyebilirsin.',
  'home.movements.after': 'Sonrasında {balance}',

  'kind.TOP_UP': 'Kartla yükleme',
  'kind.WITHDRAWAL': 'Bankaya çekim',
  'kind.TRANSFER.in': '{name} gönderdi',
  'kind.TRANSFER.out': '{name} kişisine gönderildi',
  'type.TOP_UP': 'Kartla yükleme',
  'type.TRANSFER.out': 'Gönderme',
  'type.TRANSFER.in': 'Gelen para',
  'type.WITHDRAWAL': 'Bankaya çekim',

  'status.PENDING': 'İşleniyor',
  'status.COMPLETED': 'Tamamlandı',
  'status.FAILED': 'Başarısız',

  'form.amount': 'Tutar (₺)',
  'form.amount.hint': 'Örnek: 100 ya da 100,50',
  'form.amount.invalid': 'Geçerli bir tutar yaz, örneğin 100 ya da 100,50.',
  'form.amount.tooMuch': 'Tek seferde en fazla 50.000 ₺.',
  'form.back': 'Geri',
  'form.retrySafe': 'Bağlantı koptu. Aynı düğmeye yeniden basabilirsin: aynı istek olarak gider, para iki kez hareket etmez.',

  'topUp.title': 'Para yükle',
  'topUp.lead': 'Bir test kartı seç. Her kart bankanın başka bir davranışını taklit eder; böylece işler ters gittiğinde sistemin ne yaptığını görebilirsin.',
  'topUp.card': 'Test kartı',
  'topUp.submit': '{amount} yükle',
  'card.works': 'Sorunsuz kart',
  'card.works.about': 'Banka hemen onaylar, para birkaç saniyede cüzdanına geçer.',
  'card.answer_lost': 'Bankanın cevabı kayboluyor',
  'card.answer_lost.about': 'Banka parayı ayırır ama cevabı yolda kaybolur. Sistem tahmin etmez, bankaya sorar; para bir kez çekilir.',
  'card.capture_answer_lost': 'Çekim cevabı kayboluyor',
  'card.capture_answer_lost.about': 'Para karttan çekilir ama cevap gelmez. Sistem sorar ve öğrenir; ikinci bir çekim olmaz.',
  'card.request_lost': 'İstek bankaya ulaşmıyor',
  'card.request_lost.about': 'Banka isteği hiç görmez. Sistem bundan emin olunca yüklemeyi iptal eder; karttan para çekilmez.',
  'card.declined': 'Reddedilen kart',
  'card.declined.about': 'Banka reddeder. Karttan para çekilmez, cüzdana bir şey yazılmaz.',
  'card.capture_declined': 'Çekimi reddedilen kart',
  'card.capture_declined.about': 'Para önce kartta ayrılır, çekim reddedilince ayrılan para serbest bırakılır.',

  'send.title': 'Para gönder',
  'send.lead': 'Alıcı bu cüzdanda kayıtlı biri olmalı. Göndermeden önce adını gösteririz.',
  'send.email': 'Alıcının e-postası',
  'send.check': 'Alıcıyı bul',
  'send.found': 'Alıcı: {name}',
  'send.notFound': 'Bu e-postayla kayıtlı kimse yok.',
  'send.self': 'Kendine para gönderemezsin.',
  'send.note': 'Not (isteğe bağlı)',
  'send.submit': '{name} kişisine {amount} gönder',

  'withdraw.title': 'Bankaya çek',
  'withdraw.lead': 'Para, cüzdanına bağlı demo banka hesabına gönderilir. Gerçek bir banka hesabı yoktur.',
  'withdraw.available': 'Çekilebilir: {amount}',
  'withdraw.submit': '{amount} çek',

  'request.title.TOP_UP': 'Kartla yükleme',
  'request.title.TRANSFER': 'Para gönderme',
  'request.title.WITHDRAWAL': 'Bankaya çekim',
  'request.amount': 'Tutar',
  'request.counterparty.OUT': 'Alıcı',
  'request.counterparty.IN': 'Gönderen',
  'request.note': 'Not',
  'request.card': 'Kart',
  'request.created': 'Oluşturuldu',
  'request.id': 'İşlem numarası',
  'request.what': 'Ne oldu?',
  'request.why': 'Neden bekliyor?',
  'request.journey': 'Bu ödemenin teknik yolculuğunu gör',
  'request.journey.about': 'Banka çağrıları, muhasebe kayıtları ve dört tutarlılık kontrolü tek sayfada.',
  'request.notFound': 'Bu işlem bulunamadı.',
  'request.again': 'Yeni işlem',

  'step.saved': 'İsteğin kaydedildi ve bir işlem numarası aldı.',
  'step.card': 'Karttan ödeme alındı.',
  'step.card.now': 'Karttan ödeme alınıyor.',
  'step.card.failed': 'Kart ödemesi tamamlanmadı; karttan para çekilmedi.',
  'step.ledger': 'Muhasebe defteri parayı cüzdanına yazdı.',
  'step.ledger.now': 'Muhasebe defteri parayı yazacak.',
  'step.move': 'Defter parayı bir cüzdandan ötekine taşıdı.',
  'step.move.now': 'Defter parayı taşıyacak.',
  'step.move.failed': 'Defter işlemi kabul etmedi; para yerinden oynamadı.',
  'step.out': 'Defter parayı cüzdanından bankaya çıkardı.',
  'step.out.now': 'Defter parayı bankaya çıkaracak.',

  'reason.payment_in_progress': 'Ödeme servisi kart ödemesini tamamlıyor. Genelde birkaç saniye sürer.',
  'reason.payment_no_answer': 'Ödeme servisi cevap vermedi. Aynı anahtarla yeniden soruyoruz; ikinci bir ödeme oluşmaz.',
  'reason.ledger_no_answer': 'Muhasebe defteri cevap vermedi. Aynı işlem numarasıyla yeniden soruyoruz; para iki kez yazılmaz.',
  'reason.capture_not_booked': 'Ödeme tamamlandı ama defterde henüz görünmüyor. Defter, arkasında çekilmiş bir ödeme görmeden cüzdana para yazmaz.',
  'reason.payment_in_review': 'Otomatik kontrol bir karar veremedi; ödeme bir kişinin incelemesini bekliyor.',
  'reason.insufficient_balance': 'Cüzdanda yeterli para yoktu. Hiçbir şey hareket etmedi.',
  'reason.card_declined': 'Banka kartı reddetti. Karttan para çekilmedi.',
  'reason.payment_failed': 'Banka isteği hiç işlemedi. Karttan para çekilmedi.',
  'reason.payment_voided': 'Çekim reddedildi ve kartta ayrılan para serbest bırakıldı. Karttan para çekilmedi.',
  'reason.payment_refused': 'Ödeme servisi isteği kabul etmedi.',

  'error.bad_credentials': 'E-posta ya da şifre yanlış.',
  'error.too_many_attempts': 'Çok fazla hatalı deneme. Biraz bekleyip yeniden dene.',
  'error.email_taken': 'Bu e-postayla zaten bir hesap var.',
  'error.invalid': 'Bazı alanlar eksik ya da hatalı.',
  'error.ledger_unavailable': 'Muhasebe defteri şu an cevap vermiyor. Birazdan yeniden dene.',
  'error.network': 'Sunucuya ulaşılamadı. Bağlantını kontrol et.',
  'error.unknown': 'Beklenmeyen bir hata oldu.',

  'notFound.title': 'Sayfa bulunamadı',
};

export type Key = keyof typeof tr;

const en: Record<Key, string> = {
  'app.name': 'PikePayment Wallet',
  'app.demo': 'A demonstration project: no real money, fake cards, a simulated bank.',
  'nav.home': 'Home',
  'nav.logout': 'Log out',
  'nav.language': 'Türkçe',

  'auth.login.title': 'Log in',
  'auth.login.lead': 'Open your wallet, top it up and send money to friends.',
  'auth.login.submit': 'Log in',
  'auth.login.switch': 'No account yet? Sign up',
  'auth.signup.title': 'Sign up',
  'auth.signup.lead': 'Open a wallet in a minute. Money comes in only from fake test cards.',
  'auth.signup.submit': 'Open the account',
  'auth.signup.switch': 'Have an account? Log in',
  'auth.email': 'Email',
  'auth.name': 'Your name',
  'auth.password': 'Password',
  'auth.password.hint': 'At least 10 characters.',

  'home.balance': 'Your balance',
  'home.balance.source': 'The balance is read from the ledger every time; the wallet keeps no copy of its own.',
  'home.balance.unavailable': 'The balance cannot be read right now: the ledger did not answer. This does not mean zero; try again shortly.',
  'home.action.topUp': 'Top up',
  'home.action.send': 'Send',
  'home.action.withdraw': 'Withdraw',
  'home.open': 'Waiting for a result',
  'home.open.lead': 'These are not decided yet. The system keeps asking by itself; you need to do nothing.',
  'home.failed': 'Recent failures',
  'home.movements': 'Account movements',
  'home.movements.empty': 'No movements yet. Top up with a test card to start.',
  'home.movements.after': 'Then {balance}',

  'kind.TOP_UP': 'Card top-up',
  'kind.WITHDRAWAL': 'Withdrawal to the bank',
  'kind.TRANSFER.in': 'From {name}',
  'kind.TRANSFER.out': 'To {name}',
  'type.TOP_UP': 'Card top-up',
  'type.TRANSFER.out': 'Sent',
  'type.TRANSFER.in': 'Received',
  'type.WITHDRAWAL': 'Withdrawal',

  'status.PENDING': 'In progress',
  'status.COMPLETED': 'Completed',
  'status.FAILED': 'Failed',

  'form.amount': 'Amount (₺)',
  'form.amount.hint': 'For example 100 or 100.50',
  'form.amount.invalid': 'Enter a valid amount, for example 100 or 100.50.',
  'form.amount.tooMuch': 'At most 50,000 ₺ at a time.',
  'form.back': 'Back',
  'form.retrySafe': 'The connection dropped. You can press the same button again: it goes as the same request, and no money moves twice.',

  'topUp.title': 'Top up',
  'topUp.lead': 'Pick a test card. Each card plays a different bank behaviour, so you can see what the system does when things go wrong.',
  'topUp.card': 'Test card',
  'topUp.submit': 'Top up {amount}',
  'card.works': 'A card that works',
  'card.works.about': 'The bank approves at once; the money is in your wallet in a few seconds.',
  'card.answer_lost': 'The bank’s answer is lost',
  'card.answer_lost.about': 'The bank holds the money but its answer is lost on the way. The system does not guess, it asks; the card is charged once.',
  'card.capture_answer_lost': 'The capture answer is lost',
  'card.capture_answer_lost.about': 'The card is charged but no answer comes. The system asks and finds out; there is no second charge.',
  'card.request_lost': 'The request never reaches the bank',
  'card.request_lost.about': 'The bank never sees the request. Once the system is sure of that, it cancels the top-up; the card is not charged.',
  'card.declined': 'A declined card',
  'card.declined.about': 'The bank says no. The card is not charged and nothing reaches the wallet.',
  'card.capture_declined': 'A card whose capture is declined',
  'card.capture_declined.about': 'The money is held first; when the capture is declined, the hold is released.',

  'send.title': 'Send money',
  'send.lead': 'The receiver must have a wallet here. We show their name before you send.',
  'send.email': 'Receiver’s email',
  'send.check': 'Find the receiver',
  'send.found': 'Receiver: {name}',
  'send.notFound': 'Nobody has this email.',
  'send.self': 'You cannot send money to yourself.',
  'send.note': 'Note (optional)',
  'send.submit': 'Send {amount} to {name}',

  'withdraw.title': 'Withdraw to the bank',
  'withdraw.lead': 'The money goes to the demo bank account linked to your wallet. There is no real bank account.',
  'withdraw.available': 'Available: {amount}',
  'withdraw.submit': 'Withdraw {amount}',

  'request.title.TOP_UP': 'Card top-up',
  'request.title.TRANSFER': 'Transfer',
  'request.title.WITHDRAWAL': 'Withdrawal',
  'request.amount': 'Amount',
  'request.counterparty.OUT': 'To',
  'request.counterparty.IN': 'From',
  'request.note': 'Note',
  'request.card': 'Card',
  'request.created': 'Created',
  'request.id': 'Request number',
  'request.what': 'What happened?',
  'request.why': 'Why is it waiting?',
  'request.journey': 'See the technical journey of this payment',
  'request.journey.about': 'Bank calls, ledger entries and four consistency checks on one page.',
  'request.notFound': 'This request was not found.',
  'request.again': 'New request',

  'step.saved': 'Your request was saved and got a number.',
  'step.card': 'The card payment went through.',
  'step.card.now': 'The card is being charged.',
  'step.card.failed': 'The card payment did not go through; the card was not charged.',
  'step.ledger': 'The ledger wrote the money into your wallet.',
  'step.ledger.now': 'The ledger will write the money down.',
  'step.move': 'The ledger moved the money from one wallet to the other.',
  'step.move.now': 'The ledger will move the money.',
  'step.move.failed': 'The ledger did not accept it; no money moved.',
  'step.out': 'The ledger took the money out of your wallet to the bank.',
  'step.out.now': 'The ledger will take the money out to the bank.',

  'reason.payment_in_progress': 'The payment service is finishing the card payment. This usually takes a few seconds.',
  'reason.payment_no_answer': 'The payment service did not answer. We ask again with the same key, so no second payment is made.',
  'reason.ledger_no_answer': 'The ledger did not answer. We ask again with the same request number, so the money is not written twice.',
  'reason.capture_not_booked': 'The payment is complete but not in the ledger yet. The ledger puts no money in a wallet without a captured payment behind it.',
  'reason.payment_in_review': 'Automation could not decide; the payment is waiting for a person.',
  'reason.insufficient_balance': 'The wallet did not have enough money. Nothing moved.',
  'reason.card_declined': 'The bank declined the card. The card was not charged.',
  'reason.payment_failed': 'The bank never processed the request. The card was not charged.',
  'reason.payment_voided': 'The capture was declined and the hold on the card was released. The card was not charged.',
  'reason.payment_refused': 'The payment service did not accept the request.',

  'error.bad_credentials': 'The email or the password is wrong.',
  'error.too_many_attempts': 'Too many failed attempts. Wait a little and try again.',
  'error.email_taken': 'An account with this email exists.',
  'error.invalid': 'Some fields are missing or wrong.',
  'error.ledger_unavailable': 'The ledger is not answering right now. Try again shortly.',
  'error.network': 'The server could not be reached. Check your connection.',
  'error.unknown': 'Something unexpected went wrong.',

  'notFound.title': 'Page not found',
};

export type Language = 'tr' | 'en';
export const dictionaries: Record<Language, Record<Key, string>> = { tr, en };

export function translate(language: Language, key: Key, values: Record<string, string> = {}): string {
  return dictionaries[language][key].replace(/\{(\w+)\}/g, (all, name: string) => values[name] ?? all);
}

/** Keys built at run time, such as "status." + a status from the server, fall back to the key itself. */
export function has(key: string): key is Key {
  return key in tr;
}

export function initialLanguage(): Language {
  const asked = new URLSearchParams(window.location.search).get('lang');
  if (asked === 'tr' || asked === 'en') {
    return asked;
  }
  const saved = window.localStorage.getItem('pp-lang');
  if (saved === 'tr' || saved === 'en') {
    return saved;
  }
  return navigator.language.toLowerCase().startsWith('tr') ? 'tr' : 'en';
}

export interface I18n {
  language: Language;
  locale: string;
  t: (key: Key, values?: Record<string, string>) => string;
  setLanguage: (language: Language) => void;
}

export const I18nContext = createContext<I18n | null>(null);

export function useI18n(): I18n {
  const i18n = useContext(I18nContext);
  if (!i18n) {
    throw new Error('useI18n needs an I18nContext');
  }
  return i18n;
}
