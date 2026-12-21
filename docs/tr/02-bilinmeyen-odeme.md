# 2. Sonucu bilinmeyen ödeme

## Sorun
Sağlayıcıya "100 TL çek" dedik ve bağlantı koptu. Aşağıdaki iki durum bizim tarafımızdan **birebir aynı** görünür:

```mermaid
sequenceDiagram
    participant B as Biz
    participant S as Sağlayıcı
    Note over B,S: Durum 1: istek yolda kayboldu
    B--xS: 100 TL çek
    Note over B: cevap yok
    Note over B,S: Durum 2: cevap yolda kayboldu
    B->>S: 100 TL çek
    S->>S: para çekildi
    S--xB: tamam
    Note over B: cevap yok
```

- "Başarısız" dersek 2. durumda müşterinin parası çekilmiş, siparişi yok.
- Yeniden gönderirsek 2. durumda müşteriden iki kez çekeriz.

Doğru cevap ikisi de değil: **"bilmiyorum, soracağım"**.

## Çözüm

```mermaid
sequenceDiagram
    participant B as payment-service
    participant V as Veritabanı
    participant S as Sağlayıcı
    B->>V: 1. "bu isteği göndereceğim" yaz
    B->>S: 2. gönder
    S--xB: cevap yok
    B->>V: 3. durum = UNKNOWN
    loop artan aralıklarla
        B->>S: 4. bu işlem numarasına ne oldu?
    end
    S->>B: çekildi
    B->>V: 5. durum = CAPTURED
```

**1. adım neden önce?** Elektrik tam 2. adımdan sonra kesilirse, veritabanındaki satır "bir istek gitmiş olabilir" der. Böylece çökme ile zaman aşımı aynı duruma iner ve tek bir kurtarma kodu ikisine de yeter.

## En ince nokta: "bulamadım", "olmadı" demek değil
Sağlayıcı "böyle bir işlem yok" dediğinde istek hâlâ yolda olabilir. Bu yüzden her istek bir son kullanma tarihi taşır:

```mermaid
flowchart LR
    G[İstek gönderildi] --> P["10 sn geçerli<br/>bulamadım = henüz bilmiyorum"] --> M["+5 sn saat farkı payı<br/>bulamadım = hâlâ bilmiyorum"] --> K["Sonrası<br/>bulamadım = kesin olmadı"]
```

Kesin olmadığını öğrenince:

| İşlem | Ne yapıyoruz? | Neden? |
|---|---|---|
| Provizyon | Ödemeyi `FAILED` yap, **asla yeniden gönderme** | Müşteri gitmiş ya da başka yolla ödemiş olabilir |
| Çekim, iptal | Yeni numarayla yeniden gönder, en çok 3 kez | Mağaza bunu hâlâ istiyor, eskisi artık gerçekleşemez |

## Durum makinesi

```mermaid
stateDiagram-v2
    [*] --> AUTHORIZING
    AUTHORIZING --> AUTHORIZED: onay
    AUTHORIZING --> DECLINED: ret
    AUTHORIZING --> AUTHORIZATION_UNKNOWN: cevap yok
    AUTHORIZATION_UNKNOWN --> AUTHORIZED: sorduk, onaylanmış
    AUTHORIZATION_UNKNOWN --> FAILED: kesin işlenmemiş
    AUTHORIZED --> CAPTURING
    AUTHORIZED --> VOIDING
    CAPTURING --> CAPTURED
    CAPTURING --> CAPTURE_UNKNOWN: cevap yok
    CAPTURE_UNKNOWN --> CAPTURED
    CAPTURING --> VOIDING: ret, telafi
    VOIDING --> VOIDED
```

Okunaklı kalsın diye bazı oklar çizilmedi. Tam liste [PaymentStatus.java](../../payment-service/src/main/java/io/pikepayment/payment/domain/PaymentStatus.java) dosyasında; güvenli seçenek kalmazsa ödeme `MANUAL_REVIEW` olur ve karar insana kalır.

## Kanıt
[CrashIT](../../system-tests/src/test/java/io/pikepayment/system/CrashIT.java) servisleri ayrı süreçler olarak başlatır, 400 ödeme gönderirken `payment-service`i 3 kez `kill -9` ile öldürür. Sağlayıcı çağrıların yaklaşık %40'ında hata üretir. 20 Aralık 2026 tarihli çalıştırmanın sonucu (testin, RabbitMQ eklenmeden önceki sürümü):

| Ölçüm | Sonuç |
|---|---|
| İki kez ücretlendirilen müşteri | 0 |
| Açıkta kalan ödeme | 0 |
| Bizdeki çekim / sağlayıcıdaki çekim | 327 / 327 |

Simülatör tekrarı **bilerek engellemez**: aynı isteği iki kez göndersek iki kez çekerdi ve test kalırdı. Hatalar rastgele olduğu için durumların dağılımı her çalıştırmada değişir, ilk iki satır değişmez.

## Bu garantinin sınırı
Sağlayıcı durum sorgusu sunmuyorsa ya da süresi geçmiş isteği yine de işliyorsa hiçbir sistem çift çekimi kesin olarak önleyemez. O durumda son savunma gün sonu mutabakatıdır.
