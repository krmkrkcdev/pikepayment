# 8. İzleme: ödemem nerede kaldı?

## Sorun
Tek bir ödeme üç servisten ve iki kuyruktan geçiyor. Her servisin logu ayrı. "Bu ödeme neden 4 saniye sürdü?" sorusunu loglara tek tek bakarak cevaplamak çok zor.

## İz (trace) nedir?
Kargo takip numarası gibi: istek ilk girdiğinde bir numara alır, her durak kendi giriş ve çıkış saatini o numarayla kaydeder.

```mermaid
gantt
    title Tek ödemenin izi (örnek, ölçüm değil)
    dateFormat x
    axisFormat %L ms
    section payment-service
    POST /v1/payments       :0, 120
    sağlayıcıya provizyon   :20, 110
    çekim komutu            :220, 330
    section ledger-service
    deftere yaz             :430, 450
    section payment-service
    COMPLETED               :540, 550
```

Her kutu bir **span**, hepsi birlikte bir **trace**. **OpenTelemetry** bunun ortak standardıdır: hangi araca gönderirsen gönder, kod değişmez.

## Numara servisten servise nasıl geçiyor?

```mermaid
flowchart LR
    A[HTTP isteği] -->|"başlık: traceparent"| P[payment-service]
    P -->|"gRPC üstverisi: traceparent"| L[ledger-service]
    P -->|"outbox satırında traceparent"| V[(outbox)]
    V -->|"mesaj başlığı: traceparent"| L
```

HTTP ve gRPC'de bunu Spring kendisi yapıyor. Zor olan **outbox**: mesajı asıl gönderen, sonradan ve başka bir thread'de çalışan bir iş. O anda istek çoktan bitmiş oluyor. Bu yüzden takip numarasını mesajla birlikte tabloya yazıyoruz.

## Hangi sayılara bakıyoruz?

| Metrik | Ne söyler? |
|---|---|
| `payments.unresolved` | Sonucu bilinmeyen kaç ödeme var? Artıyorsa sağlayıcıda sorun var |
| `queue.depth` | Kuyrukta kaç mesaj bekliyor? `.dead` kuyruğu 0 değilse birinin bakması gerekir |
| `outbox.pending` | Gönderilmemiş mesaj. Artıyorsa RabbitMQ'ya ulaşılamıyor |
| `reconciliation.differences` | Sağlayıcıyla farkımız. 0 olmalı |

RabbitMQ'ya sorulamıyorsa kuyruk derinliği 0 değil **"bilinmiyor"** olarak raporlanır. "Boş" ile "göremiyorum" karıştırılırsa alarm tam da gerektiği anda susar.

## Denemek için
```bash
docker compose --profile observability up -d
```
Servisleri `OTLP_EXPORT=true` ile başlat, sonra http://localhost:13000 adresindeki Grafana'da Explore → Tempo'yu aç.

## Kanıt
[LedgerCallIT](../../system-tests/src/test/java/io/pikepayment/system/LedgerCallIT.java) iki gerçek servisi başlatır ve tek isteğin numarasını ikisinin de gönderdiği izlerde arar. [ObservabilityIT](../../payment-service/src/test/java/io/pikepayment/payment/ObservabilityIT.java) numaranın outbox'a yazıldığını gösterir. RabbitMQ'dan geçen kısım gerçek bir RabbitMQ ile henüz denenmedi.
