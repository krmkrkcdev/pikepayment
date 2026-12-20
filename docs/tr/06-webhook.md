# 6. Webhook: mağazaya haber vermek

Mağaza "ödeme bitti mi?" diye sürekli sormasın diye, sonucu biz onun adresine gönderiyoruz. Üç sorun çıkıyor.

## 1. Gönderen gerçekten biz miyiz?
Adresi bilen herkes sahte bir "ödeme tamam" gönderebilir. Bu yüzden her istek, yalnızca iki tarafın bildiği bir sırla imzalanır.

```mermaid
flowchart LR
    Z[Zaman] --> H["HMAC-SHA256"]
    G[Gövde] --> H
    S[Ortak sır] --> H
    H --> I["PikePayment-Signature:<br/>t=1766000000, v1=ab12…"]
```

Mağaza aynı hesabı yapar ve karşılaştırır. Zaman da imzanın içinde: eski bir isteği kaydedip haftalar sonra yeniden gönderen yakalanır.

## 2. Mağaza kapalıysa?

```mermaid
flowchart LR
    A1[1. deneme] -->|10 sn| A2[2] -->|1 dk| A3[3] -->|5 dk| A4[4] -->|30 dk| A5[5] -->|2 sa| A6[6] -->|6 sa| A7[7] -->|12 sa| A8[8] --> X[EXHAUSTED<br/>elle yeniden gönder]
```

Aralıklar büyüyor, çünkü 1 dakikada düzelmeyen bir arıza muhtemelen 5 saniyede de düzelmez. Beklemeyi bizim kodumuz değil RabbitMQ yapıyor: mesajın üzerinde "şu saatte ver" yazıyor.

## 3. Adres tuzaksa? (SSRF)
Adresi mağaza seçiyor. Kötü niyetli biri kendi adresi yerine **bizim iç ağımızdaki** bir adresi yazarsa, isteği güvenlik duvarının içinden biz göndermiş oluruz.

```mermaid
flowchart LR
    K[Saldırgan] -->|"webhook adresim:<br/>http://169.254.169.254"| P[payment-service]
    P -->|korumasız olsaydı| I[(İç ağ:<br/>bulut şifreleri, veritabanı)]
    P -->|bizde| R[Reddedilir]
```

Yalnızca adresi baştan kontrol etmek yetmez:

```mermaid
sequenceDiagram
    participant P as payment-service
    participant D as Saldırganın DNS'i
    P->>D: shop.example nerede? (kontrol için)
    D-->>P: 8.8.8.8, genel adres, geçti
    P->>D: shop.example nerede? (bağlanmak için)
    D-->>P: 10.0.0.5, iç adres
```

Buna DNS rebinding denir. Bizde kontrol ile bağlantı **aynı cevabı** kullanıyor, ikinci bir soru yok. Yönlendirmeler (302) de izlenmiyor, yoksa aynı tuzak oradan kurulurdu.

## Kanıt
- [WebhookIT](../../payment-service/src/test/java/io/pikepayment/payment/WebhookIT.java): gerçek bir HTTP sunucusuna teslim, imza doğrulama, 8 deneme, iç adreslerin reddi.
- [PublicAddressesTest](../../payment-service/src/test/java/io/pikepayment/payment/webhook/PublicAddressesTest.java): iç adreslerin farklı yazılışları ve DNS rebinding.
