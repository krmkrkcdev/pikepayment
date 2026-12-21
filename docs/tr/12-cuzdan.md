# 12. Cüzdan: kullanıcının gördüğü taraf

## Soru
Bu altyapının üstünde gerçek bir uygulama nasıl durur? Bir kişi kayıt olup kartla para yüklediğinde, arkadaşına
gönderdiğinde ve bankaya çektiğinde, para nasıl kaybolmaz ve nasıl iki kez hareket etmez?

## Kısa cevap
Dördüncü bir servis eklendi: **wallet-service**. Kişinin gördüğü her şey burada: kayıt, giriş, bakiye, para yükleme,
gönderme, çekme ve her işlemin sade dilde anlatıldığı bir sayfa. Ama cüzdan **parayı kendisi tutmaz**. Para yalnızca
muhasebe defterinde durur; cüzdan sadece "ne istendi ve ne oldu" kaydını tutar.

```mermaid
flowchart LR
    K([Kişi]) -->|tarayıcı, oturum çerezi| W
    subgraph W[wallet-service :18084]
        E[ekranlar<br/>React] --- R[(cüzdan DB<br/>kullanıcılar, istekler)]
    end
    W -->|"gRPC: transfer, çekme,<br/>yüklemeyi cüzdana yaz, bakiye"| L[ledger-service<br/>tek para kaydı]
    W -->|"HTTP: kartla ödeme<br/>(cüzdan bir mağaza gibi)"| P[payment-service]
    P -.->|imzalı webhook| W
    P --> S[provider-simulator<br/>sahte banka]
    P --> L
```

Cüzdan, ödeme servisinin gözünde sıradan bir **mağaza**dır. Kartla para yüklemek, o mağazaya kartla ödeme yapmaktır.
Böylece önceki bölümlerde anlatılan her koruma (bilinmeyen sonuç, idempotency anahtarı, outbox, mutabakat) para
yüklemeyi de korur.

## Nasıl açılır

```bash
./demo.sh --wallet
```

Docker, JDK 21 ve Node.js gerekir. Servisler ayağa kalkınca:

| Adres | Ne var |
|---|---|
| http://localhost:18084 | Cüzdan ekranları |
| http://localhost:18081/demo | Ödeme yolculuğu ekranı ([bölüm 11](11-odeme-yolculugu.md)) |

İlk çalıştırmada betik ödeme servisinde **"PikePayment Wallet"** adlı bir mağaza açar ve anahtarlarını
`target/demo/wallet-merchant.env` dosyasında saklar (bu dosya git'e girmez). Sonraki çalıştırmalar aynı mağazayı kullanır.

![Cüzdanın ana sayfası](../images/wallet-home.jpg)

## Para nerede duruyor?

Defterde her kullanıcının bir **WALLET** hesabı var. Bir mağazaya olan borç gibi, cüzdan da "bizim o kişiye borcumuz"dur
ve **sıfırın altına inemez**. Bunu cüzdan servisi değil defter kontrol eder; aynı kilit sırası, aynı anda gelen 16
transferin bile cüzdanı eksiye düşürmesine izin vermez.

| Olay | Defter kaydı (borç = D, alacak = C) |
|---|---|
| Kartla 100 TL yükleme | Önce ödemenin kendi kaydı: `PROVIDER_RECEIVABLE D 100`, `MERCHANT_PAYABLE(cüzdan mağazası) C 100`. Sonra yükleme: `MERCHANT_PAYABLE D 100`, `WALLET(Ayşe) C 100` |
| Ayşe Mehmet'e 25 TL gönderir | `WALLET(Ayşe) D 25`, `WALLET(Mehmet) C 25` |
| Ayşe 10 TL çeker | `WALLET(Ayşe) D 10`, `PLATFORM_BANK C 10` |

Her kaydın borcu alacağına eşit; [bölüm 1](01-defter.md)'deki kurallar burada da geçerli.

**Neden cüzdanın kendi bakiye sütunu yok?** Aynı paranın iki kaydı er geç birbirini tutmaz: iki yazma arasında bir
çökme, iki kez güncellenen bir satır... Para tek yerde durunca karşılaştırılacak ikinci bir kayıt kalmaz. Bedeli şu:
defter cevap vermezse bakiye gösterilemez. Ekran o zaman "sıfır" demez, "şu an okunamıyor" der. Karar:
[ADR 0014](../adr/0014-wallet-balances-live-in-the-ledger.md).

## Para yükleme: bir sipariş telefonu benzetmesi

Telefonla sipariş verirken hat koptuğunu düşünün. Sipariş alındı mı, alınmadı mı? Yeniden arayıp "aynı siparişi"
verirseniz iki pizza gelebilir. Doğrusu, ilk aramada bir **sipariş numarası** söylemek ve yeniden aradığınızda "şu
numaralı sipariş ne oldu?" diye sormaktır.

Cüzdan tam bunu yapar. Bir yükleme isteği önce cüzdanın veritabanına yazılır ve bir numara alır. Ödeme servisine her
gidişte **aynı anahtar** (`wallet-top-up-<numara>`) kullanılır. Ödeme servisi aynı anahtarı görünce yeni ödeme açmaz,
ilkini gösterir.

```mermaid
sequenceDiagram
    autonumber
    actor K as Kişi
    participant W as wallet-service
    participant P as payment-service
    participant B as sahte banka
    participant L as ledger-service
    K->>W: 100 TL yükle (Idempotency-Key)
    W->>W: isteği kaydet, numara ver (BEKLİYOR)
    W->>P: ödeme başlat, anahtar = wallet-top-up-numara
    P->>B: kartı onayla
    B--xP: cevap kayboldu
    P-->>W: 202, durum AUTHORIZATION_UNKNOWN
    Note over P,B: ödeme servisi tahmin etmez, bankaya sorar (bölüm 2)
    P->>B: bu işlem ne oldu?
    B-->>P: onaylanmış
    P->>B: parayı çek
    P->>L: çekimi deftere yaz
    P-->>W: imzalı webhook: payment.captured
    W->>P: ödeme şu an ne durumda?
    P-->>W: COMPLETED
    W->>L: yüklemeyi cüzdana yaz (ödeme numarasıyla)
    L->>L: bu ödemenin çekimi cüzdan mağazasına en az 100 TL yazdı mı?
    L-->>W: tamam
    W->>W: istek TAMAMLANDI
```

Üç ince nokta:

1. **Webhook yalnızca bir ipucudur.** İmzası doğru olsa bile cüzdan "ödendi" demesine inanmaz, ödeme servisine sorar
   (11. ve 12. adım). Sırası karışmış ya da sahte bir webhook bu yüzden para yaratamaz.
2. **Webhook hiç gelmezse** cüzdanın arka planda çalışan yeniden deneme döngüsü açık kalan her yüklemeyi kendisi sorar.
   Kayıp bir webhook sadece biraz gecikme demektir.
3. **Defter de kontrol eder.** Cüzdan "şu ödeme için Ayşe'ye 100 TL yaz" dese bile defter, o ödemenin çekiminin cüzdan
   mağazasına gerçekten en az 100 TL yazdığını görmeden kabul etmez. Hatalı bir cüzdan servisi para yaratamaz, başka
   bir mağazanın parasını da cüzdana taşıyamaz.

## Gönderme ve çekme: aynı numara, tek hareket

Gönderme ve çekme kartla ilgili değildir. Doğrudan deftere gider ama aynı kural geçerlidir: istek önce bir numara alır,
deftere giden her çağrı o numarayı taşır (`transfer:<numara>`, `withdrawal:<numara>`). Defter aynı numarayı ikinci kez
görürse yeni kayıt açmaz.

```mermaid
stateDiagram-v2
    [*] --> BEKLİYOR: istek kaydedildi
    BEKLİYOR --> TAMAMLANDI: defter "tamam" dedi
    BEKLİYOR --> BAŞARISIZ: defter "para yetmiyor" dedi
    BEKLİYOR --> BEKLİYOR: cevap gelmedi, aynı numarayla yeniden sor<br/>(1 sn, 2 sn, 4 sn ... en çok 1 dk)
    TAMAMLANDI --> [*]
    BAŞARISIZ --> [*]
```

Bir istek yalnızca **bir kez** karara bağlanır: veritabanı güncellemesi `WHERE status = 'PENDING'` koşuluyla yapılır,
geç kalan bir yeniden deneme verilmiş kararı değiştiremez. Birden çok cüzdan servisi çalışıyorsa, bekleyen istekleri
`FOR UPDATE SKIP LOCKED` ile kısa bir süreliğine (kira) kendine ayırır; ikisi aynı anda sorsa bile defter aynı numarayı
bir kez yazar.

## Ekrandaki "aynı düğmeye yeniden bas" ne demek?

Ekran her form için bir **Idempotency-Key** üretir ve form aynı şeyi istediği sürece onu saklar. Bağlantı koparsa
ekran şunu söyler: "Aynı düğmeye yeniden basabilirsin; aynı istek olarak gider." İkinci basış sunucuya aynı anahtarla
gider, sunucu ilk isteği tanır. Tutarı ya da kartı değiştirirseniz bu yeni bir istektir ve yeni anahtar alır.

Bu davranış ön yüz testinde de denenir: ilk cevap kaybolur, ikinci basışın aynı anahtarı taşıdığı kontrol edilir
(`wallet-web/src/pages/TopUp.test.tsx`).

## Test kartları

Gerçek kart numarası girilemez: kart alanı yalnızca `tok_` ile başlayan ve rakam içermeyen bir değer kabul eder. Ekrandaki
her test kartı sahte bankada başka bir sorunu tetikler:

| Kart | Sahte bankada ne olur | Cüzdanda sonuç |
|---|---|---|
| Sorunsuz kart | Hemen onay | Tamamlandı |
| Bankanın cevabı kayboluyor | Para ayrılır, cevap kaybolur | Ödeme servisi sorar, tamamlandı; banka bir kez çekmiş |
| Çekim cevabı kayboluyor | Para çekilir, cevap kaybolur | Sorulur, tamamlandı; ikinci çekim yok |
| İstek bankaya ulaşmıyor | Banka isteği hiç görmez | Ödeme FAILED, yükleme başarısız; karttan para çekilmedi |
| Reddedilen kart | Banka reddeder | Yükleme başarısız |
| Çekimi reddedilen kart | Para ayrılır, çekim reddedilir, ayrılan para serbest bırakılır | Ödeme VOIDED, yükleme başarısız |

2026-12-21'de gerçek servislerle (`./demo.sh --wallet`) altı kartın hepsi denendi ve tablodaki sonuçlar alındı.
Ayrıca:
- Ekrandan bir gönderme ve bir çekme yapıldı.
- Bakiye kuruşu kuruşuna beklenen değerde çıktı.
- Her ödemenin yolculuk ekranındaki dört kontrolü de OK verdi.
- Sahte bankanın denetimi çift çekim sayısını 0 gösterdi.

![Cevabı kaybolan kartla yapılan yükleme](../images/wallet-top-up.jpg)

Yükleme sayfasındaki **"Bu ödemenin teknik yolculuğunu gör"** bağlantısı, aynı ödemeyi
[ödeme yolculuğu ekranında](11-odeme-yolculugu.md) açar. Orada ledger sütununda `CAPTURE` kaydının yanında bir de
`TOP_UP` kaydı görünür.

## Giriş ve oturum güvenliği

```mermaid
flowchart TD
    A[giriş isteği] --> T{bu e-postaya<br/>15 dk içinde 5 hatalı<br/>deneme var mı?}
    T -->|evet| X[429: bekle]
    T -->|hayır| B[BCrypt ile şifre karşılaştır<br/>e-posta yoksa da sahte bir özetle]
    B -->|yanlış| Y[401: e-posta ya da şifre yanlış]
    B -->|doğru| C[32 baytlık rastgele oturum anahtarı]
    C --> D[(veritabanına yalnızca<br/>SHA-256 özeti)]
    C --> E[çerez: HttpOnly, SameSite=Strict]
```

| Önlem | Neye karşı |
|---|---|
| Şifre BCrypt ile saklanır | Veritabanı çalınırsa şifreler hemen okunamasın |
| Bilinmeyen e-posta da aynı süre ve aynı cevapla reddedilir | Cevaptan ya da süreden hangi e-postaların kayıtlı olduğu anlaşılmasın |
| Aynı e-posta için 5 hatalı denemeden sonra bekleme | Şifre tahmini |
| Oturum anahtarının yalnızca özeti saklanır | Tablo kopyalansa bile kimse oturum açamasın |
| Çerez `HttpOnly` | Sayfaya sızan bir betik oturumu çalamasın |
| Çerez `SameSite=Strict` ve başka siteden gelen değiştirici isteklerin reddi (`Origin`, `Sec-Fetch-Site`) | Başka bir sitenin, kişinin adına para göndermesi (CSRF) |
| Üretim profili `secure-cookie=false` ile başlamaz | Çerezin şifresiz bağlantıdan gitmesi |

**Neden JWT değil?** Bir JWT'yi süresi dolmadan geri almak zordur. Sunucudaki oturum kaydını silmekse çıkışı anında
geçerli kılar. Ekranlar ve API aynı adresten sunulduğu için çerez en sade yoldur.

**Neden Spring Security'nin tamamı değil?** Gereken iki şey var: şifre özeti ve bir oturum kontrolü. Spring Security'nin
yalnızca şifre parçası (`spring-security-crypto`) kullanıldı; oturum kontrolü tek dosyadaki iki interceptor
(`WebSecurity.java`). Okuyan biri her kuralı tek dosyada görür.

## Ekranlar

React ve TypeScript ile, Vite ile derlenir. Yönlendirme ve veri kütüphanesi yok: altı sayfa adres çubuğunu kendisi
okuyor (`router.ts`, 22 satır). Derlenmiş ekranlar cüzdan servisinin içine konur, ayrı bir sunucu gerekmez.

| Sayfa | Ne yapar |
|---|---|
| Giriş / kayıt | Hesap açar, oturum çerezini alır |
| Ana sayfa | Defterden okunan bakiye, bekleyen ve başarısız istekler, hareketler (her hareketten sonraki bakiyeyle) |
| Para yükle | Tutar ve test kartı |
| Gönder | Önce alıcıyı bulur ve adını gösterir, sonra gönderir |
| Bankaya çek | Bağlı demo banka hesabına gönderir (gerçek banka hesabı yok) |
| İşlem sayfası | "Ne oldu?" adımları ve bekliyorsa nedeni, sade dille. Karar verilene kadar her saniye yenilenir |

Geliştirirken ekranlar `cd wallet-web && npm run dev` ile http://localhost:5173 adresinde açılır; API çağrıları cüzdan
servisine aktarılır.

## Testler

| Test | Ne dener |
|---|---|
| `LedgerConcurrencyTests` (defter) | 16 eşzamanlı transfer cüzdanı eksiye düşüremez; iki yönlü transferler kilitlenmez |
| `LedgerGrpcIT` (defter) | Yükleme, transfer, çekme; aynı numara iki kez tek kayıt; arkasında çekim olmayan yükleme reddedilir |
| `AuthIT` (cüzdan) | Kayıt, giriş, çıkış, oturum süresi, hatalı deneme sınırı, başka siteden gelen istek |
| `TransferIT` (cüzdan) | Aynı anahtar, aynı anda 16 kopya, kayıp cevap, kayıp istek, yetersiz bakiye, defter kapalıyken bakiye |
| `TopUpIT` (cüzdan) | Webhook'la ve webhook'suz tamamlanma, iki kez gelen webhook, imzasız webhook, deftere yazılmamış çekim, kayıp ödeme cevabı, red ve iptal, gerçek kart numarası |
| `WithdrawalIT` (cüzdan) | Çekme, yetersiz bakiye, kayıp cevap |
| `npm test` (ekranlar) | Tutar okuma, iki dilin aynı anahtarlara sahip olması, kayıp cevaptan sonra aynı anahtarın kullanılması |

Cüzdan testleri sahte bir defter ve sahte bir ödeme servisiyle çalışır; ikisi de cevabını bilerek kaybedebilir.
Uçtan uca deneme yukarıda anlatılan gerçek servis çalıştırmasıdır.

## Sınırlar

- Hatalı giriş sayacı her sunucunun belleğinde tutulur; birden çok cüzdan servisi çalışırsa her biri ayrı sayar.
- Kayıt ve alıcı arama, bir e-postanın kayıtlı olup olmadığını söyler. Gerçek bir üründe hız sınırı ve e-posta doğrulaması gerekir.
- E-posta doğrulaması, şifre sıfırlama ve iki adımlı giriş yok.
- Bankaya çekme yalnızca deftere yazılır. Sahte bankaya bir ödeme emri gönderilmez.
- Tek para birimi: TRY.
- Helm şeması ve kind betikleri cüzdan servisini henüz içermiyor.
