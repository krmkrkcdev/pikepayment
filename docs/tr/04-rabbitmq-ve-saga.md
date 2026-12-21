# 4. RabbitMQ, outbox ve saga

## Sorun
Para sağlayıcıda çekildi, deftere de yazılmalı. Defter başka bir serviste ve o an kapalı olabilir. İki veritabanını tek bir transaction'a sokamayız. Öyleyse "ikisi de olsun" sözünü nasıl tutacağız?

## RabbitMQ nedir?
Servisler arasındaki **posta kutusu**. Gönderen mektubu bırakır ve işine döner, alan hazır olunca okur.

```mermaid
flowchart LR
    P[payment-service] -->|mektup| X{{Exchange<br/>dağıtım masası}}
    X -->|ledger.commands| Q1[(Kuyruk)]
    Q1 --> L[ledger-service]
    L -->|cevap| X
    X -->|payment.ledger-events| Q2[(Kuyruk)]
    Q2 --> P
    Q1 -.->|çok kez başarısız| D[(Dead letter<br/>sorunlu mektuplar)]
```

| Kavram | Benzetme | Burada ne işe yarıyor? |
|---|---|---|
| Exchange | Postanedeki dağıtım masası | Mektubu doğru kutuya koyar |
| Queue | Posta kutusu | Servis kapalıyken mektupları saklar |
| Ack | "Okudum, işledim" imzası | İmza gelmezse mektup yeniden verilir |
| Quorum queue | Mektubun birkaç binada kopyası | Küme kurulursa bir sunucunun kaybı mektubu kaybettirmez |
| Dead letter | Teslim edilemeyenler rafı | Bozuk mektup diğerlerini bekletmez |

## Asıl tuzak: "kaydet ve gönder"

```mermaid
sequenceDiagram
    participant S as Servis
    participant V as Veritabanı
    participant R as RabbitMQ
    S->>V: ödeme CAPTURED, commit
    Note over S: elektrik kesildi
    S--xR: mesaj hiç gitmedi
    Note over V,R: Para çekilmiş, defterin haberi yok
```

Sırayı çevirmek de çözmez: önce gönderip sonra commit edemezsek, hiç olmamış bir şeyi haber vermiş oluruz.

## Çözüm: outbox ve inbox

```mermaid
sequenceDiagram
    participant S as payment-service
    participant V as Kendi veritabanı
    participant R as RabbitMQ
    participant L as ledger-service
    participant D as Defter veritabanı
    S->>V: tek transaction: ödeme CAPTURED + outbox satırı
    loop sürekli
        S->>V: bekleyen outbox satırı var mı?
        S->>R: gönder
        R-->>S: diske yazdım (confirm)
        S->>V: satırı sil
    end
    R->>L: mesaj
    L->>D: tek transaction: inbox satırı + defter kaydı
    L-->>R: ack
```

- **Outbox (giden kutusu):** Mesaj, ödemeyle aynı transaction'da kendi tablomuza yazılır. Ya ikisi de var ya ikisi de yok.
- **Inbox (gelen kutusu):** Mesaj numarası deftere yazılan kayıtla aynı transaction'da saklanır. Aynı mesaj ikinci kez gelirse birincil anahtar onu durdurur.

Servis "gönder" ile "satırı sil" arasında çökerse mesaj **iki kez** gider. Bu bir hata değil, tasarımın parçası: en az bir kez teslim, tam bir kez **etki**. "Exactly once teslim" diye bir şey ağ üzerinde yoktur.

## Saga: transaction yerine adımlar ve telafi
Her adım kendi veritabanında kesinleşir. Bir adım başarısız olursa geri alma değil, **tersini yapan yeni bir adım** çalışır.

```mermaid
flowchart LR
    A[Provizyon] --> B[Çekim] --> C[Defter kaydı] --> T[COMPLETED]
    B -->|reddedildi| V[Telafi: provizyonu iptal et]
    C -->|başarısız| C
```

Çekimden sonra geri dönüş yok. Para hareket etmiştir, defter kaydı başarılı olana kadar denenir.

### Telafi de reddedilirse?
Sağlayıcı çekimi reddetti, iptali de reddetti. Müşterinin kartında bekleyen bir provizyon var ama para çekilmedi. Bunu tekrar tekrar denemek ya da görmezden gelmek doğru olmaz, çünkü sağlayıcının neden "hayır" dediğini bilmiyoruz. Ödeme `MANUAL_REVIEW` durumuna geçer ve bir insanın kararını bekler. `payments.unresolved` metriği bunu sayar.

```mermaid
flowchart LR
    A[Provizyon onaylandı] --> B{Çekim}
    B -->|reddedildi| V{İptal}
    V -->|onaylandı| VD[VOIDED]
    V -->|reddedildi| M["MANUAL_REVIEW<br/>para çekilmedi,<br/>bir insan bakar"]
```

Kaos testinde bu gerçekten oldu. Simülatör her işlemin %5'ini reddediyor. Çekim ve iptal üst üste reddedilince bir ödemenin buraya düşme olasılığı yaklaşık 400'de 1. Üç koşuda 1, 1 ve 0 ödeme buraya düştü. Test, böyle bir ödemenin sağlayıcıda hiç çekilmediğini ayrıca kontrol ediyor.

## Neden Kafka değil?
Kafka bir **günlük defteri** gibidir: yazılan kalır, herkes istediği yerden yeniden okur. RabbitMQ bir **iş listesi** gibidir: iş alınır, yapılır, silinir. Buradaki mesajların çoğu iş: "bunu gönder", "bunu deftere yaz".

| İhtiyaç | RabbitMQ | Kafka |
|---|---|---|
| Tek bir mesajı bekletip diğerlerine devam etmek | Hazır | Kendin yazarsın |
| "Bunu 30 dakika sonra ver" | Hazır | Kendin yazarsın |
| Bozuk mesajı ayırmak | Hazır | Kendin yazarsın |
| Geçmişi yeniden okumak | Yok | Çok iyi |
| Çok yüksek hacim | İyi | Çok iyi |

PikeRO'da olaylar birden çok okuyucuya gidiyor ve geçmişi önemli, bu yüzden orada Kafka doğru seçimdi. Ayrıntısı: [ADR 0007](../adr/0007-rabbitmq-not-kafka.md).
