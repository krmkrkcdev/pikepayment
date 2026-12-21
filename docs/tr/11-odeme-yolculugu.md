# 11. Ödeme yolculuğu ekranı

## Soru
Bir ödemenin başına ne geldiğini, kod okumadan ve terminale bakmadan nasıl görürüz?

## Kısa cevap
Tek sayfalık bir ekran. Neyin bozulacağını seçip bir ödeme başlatıyorsunuz. Ekran o ödemeyi canlı izliyor ve **birbirinden ayrı üç defteri** yan yana koyuyor:

```mermaid
flowchart LR
    E["Ödeme yolculuğu ekranı<br/>/demo"] -->|her 0,4 sn| D["payment-service<br/>/demo/payments/{id}"]
    D -->|kendi veritabanı| P[("Bizim kaydımız<br/>durum geçişleri, sağlayıcı çağrıları")]
    D -->|gRPC ListEntries| L[("Muhasebe defteri<br/>ledger-service")]
    D -->|HTTP /admin/transactions| S[("Sağlayıcının defteri<br/>provider-simulator")]
    D --> K{{"4 kontrol"}}
```

Üç defter üç ayrı servisin üç ayrı veritabanında durur. Biri yanlış olursa ötekilerle tutmaz. Ekranın asıl işi bu karşılaştırmadır.

## Nasıl açılır

```bash
./demo.sh --journey
```

Servisler ayağa kalkınca tarayıcıda `http://localhost:18081/demo` adresini açın. `Ctrl+C` her şeyi durdurur. Sağ üstteki **EN / TR** düğmesi dili değiştirir. Adrese `?lang=en` ya da `?lang=tr` eklemek de olur. Ekrandaki ödemenin numarası adresin `#` sonrasında durur; bağlantıyı paylaşmak ya da sayfayı yenilemek aynı ödemeyi açar.

## Ekranın bölümleri

```
┌─────────────────────────────────────────────────────────────────┐
│ 1 · Neyin bozulacağını seçin   [8 senaryo]     [Ödeme başlat]   │
│                                                 [40 TL iade et] │
├─────────────────────────────────────────────────────────────────┤
│ COMPLETED   tutar · komisyon · kart jetonu · geçen süre · durdu │
│ "Burada neye bakmalı" açıklaması                                │
├────────────────┬────────────────┬───────────────┬───────────────┤
│ en fazla bir   │ her kayıt      │ bizim kaydımız│ defter        │
│ kez çekildi    │ dengede        │ = sağlayıcı   │ = sağlayıcı   │
├────────────────┼────────────────┴───────────────┴───────────────┤
│ 2 · Servisin   │ Sağlayıcıya    │ Muhasebe       │ Sağlayıcının  │
│ kararları      │ çağrılarımız   │ defteri        │ kendi defteri │
│ (zaman çizgisi)│                │ (borç/alacak)  │               │
└────────────────┴────────────────┴────────────────┴───────────────┘
```

- **Zaman çizgisi:** `payment_transition` tablosundaki her durum değişikliği. Ödemenin başından beri geçen milisaniye, nedeni (örneğin `capture_declined:do_not_honor`) ve bir cümlelik açıklama yanında yazar. Bilinmeyen durumlar sarı, iyi biten durumlar yeşildir. İade yapıldıysa iadeler de burada listelenir.
- **Sağlayıcıya çağrılarımız:** `provider_operation` tablosu. Her adımın kaçıncı deneme olduğunu ve sonucu öğrenmek için sağlayıcıya kaç kez **soru sorulduğunu** gösterir.
- **Muhasebe defteri:** ledger-service'teki çift taraflı kayıtlar. Her satır bir hesap, bir borç ya da alacak tutarıdır.
- **Sağlayıcının kendi defteri:** simülatörün kendi tablosu, yani sağlayıcının gerçekte ne yaptığı.

## Dört kontrol

| Kontrol | Neyi karşılaştırır | Projenin hangi sözü |
|---|---|---|
| En fazla bir kez çekildi | Sağlayıcının onayladığı çekim sayısı ≤ 1 | Para iki kez çekilmez |
| Her kayıt dengede | Defterdeki her kayıtta borç toplamı = alacak toplamı | Para yoktan var olmaz, yok olmaz |
| Bizim kaydımız sağlayıcıyla aynı | Bizce çekildi mi, ne kadar iade edildi ↔ sağlayıcıya göre | Para kaybolmaz |
| Defter sağlayıcıyla aynı | Defterin sağlayıcıdan beklediği net tutar ↔ sağlayıcıda net hareket | Para kaybolmaz |

Bir kontrolün dört sonucu olabilir:

```mermaid
stateDiagram-v2
    direction LR
    [*] --> BEKLİYOR: defterler tutmuyor, ödeme hâlâ ilerliyor
    [*] --> TAMAM: defterler tutuyor
    BEKLİYOR --> TAMAM: ödeme durdu, defterler tuttu
    BEKLİYOR --> BOZUK: ödeme durdu, defterler hâlâ tutmuyor
    [*] --> BİLİNMİYOR: bir servis cevap vermedi
```

**Neden "bekliyor" var?** Çekim sağlayıcıda onaylandıktan sonra deftere yazılması outbox ve RabbitMQ üzerinden birkaç milisaniye sürer. Bu arada defterler bir an tutmaz. Bu bir hata değildir, saga'nın doğal halidir. Bu yüzden ödeme hâlâ ilerlerken uyuşmazlık **BEKLİYOR** olarak gösterilir. Ödeme durduğunda hâlâ uyuşmazlık varsa sonuç **BOZUK** olur.

**Neden "bilinmiyor" var?** Muhasebe servisi kapalıysa "defter boş" demek yalan olurdu. Ekran bilmediğini söyler ve yeniden sorar. Bu, projenin genel kuralının küçük bir örneğidir: bilinmeyen sonuç ne başarıdır ne başarısızlık.

## Sekiz senaryo

Kart jetonu, simülatörden tek bir adımda tek bir arıza ister. Aşağıdaki tablo 21 Aralık 2026'da gerçek servislerle bir kez çalıştırılan sonuçlardır. Sekizinde de dört kontrol TAMAM çıktı.

| Senaryo | Kart jetonu | Durum yolu | Sonuç |
|---|---|---|---|
| Her şey yolunda | `tok_demo_card` | AUTHORIZING → AUTHORIZED → CAPTURING → CAPTURED → COMPLETED | 1 çekim, 1 kayıt |
| Cevap kayboluyor | `tok_authorize_lost_response` | AUTHORIZING → **AUTHORIZATION_UNKNOWN** → AUTHORIZED → … → COMPLETED | 1 soru, tekrar gönderim yok |
| İstek kayboluyor | `tok_authorize_lost_request` | AUTHORIZING → AUTHORIZATION_UNKNOWN → **FAILED** | 4 soru; sağlayıcıda kayıt yok |
| Geç işleme | `tok_authorize_late_processing` | AUTHORIZING → AUTHORIZATION_UNKNOWN → AUTHORIZED → … → COMPLETED | geç onay soruyla yakalandı |
| Kart reddediliyor | `tok_authorize_decline` | AUTHORIZING → **DECLINED** | defter boş |
| Çekim cevabı kayboluyor | `tok_capture_lost_response` | … CAPTURING → **CAPTURE_UNKNOWN** → CAPTURED → COMPLETED | 1 çekim, ikincisi yok |
| Cevap iki kez geliyor | `tok_capture_duplicate_response` | … CAPTURED → COMPLETED | 1 çekim, 1 kayıt |
| Çekim reddediliyor | `tok_capture_decline` | … CAPTURING → **VOIDING** → VOIDED | telafi: bloke kaldırıldı, defter boş |

İade düğmesi, ödeme COMPLETED olunca açılır ve gerçek iade kurallarını kullanır. Önce defterde para ayrılır (`REFUND_RESERVATION`), sonra sağlayıcıya iade gönderilir, en sonda iade kaydı yazılır (`REFUND`). 40 TL'lik iadede komisyonun orantılı kısmı olan 1,10 TL de geri verilir.

## Güvenlik: neden üretimde kapalı?

Ekranın arkasındaki `/demo/**` uçları giriş istemez. Bu yüzden:

- Uçlar yalnızca `payment.demo.enabled=true` iken (`DEMO_ENABLED=true` ortam değişkeni) vardır. Varsayılan değer kapalıdır.
- `prod` profiliyle bu ayar açıksa servis **başlamayı reddeder** (`ProductionGuard`). Bunu bir test doğrular.
- Ekran yalnızca kendi demo iş yerinin ödemelerini gösterir. Başka bir iş yerinin ödeme numarası girilirse 404 döner.
- Sağlayıcının defterini okuyan uç yalnızca simülatörde vardır. Gerçek bir sağlayıcıda bunun yerini sağlayıcının raporları alırdı.

Ödemeler, normal API'nin kullandığı **aynı** sınıflardan (`Payments`, `Refunds`) geçer. Ekranda görülen akış, bir iş yerinin ödemesinin akışıyla aynıdır.

## Sınırlar
- Demo iş yeri bellekte tutulur. payment-service yeniden başlarsa eski demo ödemeleri ekranda açılmaz.
- Ekran izlemek içindir, yük testi değildir. Her ödeme 100 TL'dir ve tek tek başlatılır.
