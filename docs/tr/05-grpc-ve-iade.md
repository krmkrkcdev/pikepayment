# 5. gRPC ve iade

## gRPC nedir?
Başka bir sunucudaki metodu, kendi metodunmuş gibi çağırma yolu. Önce ortak bir sözleşme yazılır, iki tarafın kodu ondan üretilir.

```mermaid
flowchart TB
    P["ledger.proto<br/>sözleşme"] -->|üretir| C[İstemci sınıfı<br/>payment-service]
    P -->|üretir| S[Sunucu sınıfı<br/>ledger-service]
    C -->|"HTTP/2, ikili veri"| S
```

| | REST | gRPC |
|---|---|---|
| Veri | Okunabilir JSON | Küçük ikili veri |
| Sözleşme | Ayrı belge, unutulabilir | Derlenir, uymayan kod derlenmez |
| Süre sınırı | İstemcinin kendi işi | Protokolün parçası (deadline) |
| Dış dünyaya açmak | Kolay | Zor |

Bu yüzden mağazalar bize REST ile, servisler birbirine gRPC ile konuşuyor.

## Ne zaman mesaj, ne zaman gRPC?

```mermaid
flowchart TD
    Q{Cevap gelmeden<br/>sonraki adım atılabilir mi?}
    Q -->|Evet| M["RabbitMQ<br/>örnek: çekimi deftere yaz"]
    Q -->|Hayır| G["gRPC<br/>örnek: iade için para ayır"]
```

## İade nasıl ilerliyor?

```mermaid
sequenceDiagram
    participant M as Mağaza
    participant P as payment-service
    participant L as ledger-service
    participant S as Sağlayıcı
    M->>P: 40 TL iade et
    P->>P: ödemeyi kilitle: 40 TL iade edilebilir mi?
    P->>L: gRPC: bu iade için parayı ayır (en çok 1 sn)
    L-->>P: ayırdım
    P-->>M: 202, REFUNDING
    P->>S: iade et
    S-->>P: onay
    P->>L: mesaj: iadeyi deftere yaz
    L->>P: mesaj: yazdım, COMPLETED
```

### Neden "bakiye yeter mi?" diye sormuyoruz?
Soru ile iade arasında bakiye değişebilir. 100 TL'si olan mağaza için aynı anda iki 80 TL'lik iade gelse ikisi de "yeter" cevabını alırdı. Biz sormuyoruz, **ayırtıyoruz**: para o anda ayrı bir hesaba geçiyor, ikinci iade reddediliyor.

### Bir şey ters giderse?

| Ne oldu? | Ne yapıyoruz? |
|---|---|
| Defter 1 saniyede cevap vermedi | Aynı iade numarasıyla **yeniden sorarız** |
| Bakiye yetmedi | `REJECTED`, sağlayıcıya hiç gidilmez |
| Sağlayıcı reddetti | Telafi: ayrılan para mağazaya döner, `FAILED` |
| Sağlayıcı cevap vermedi | `REFUND_UNKNOWN`, [2. bölümdeki](02-bilinmeyen-odeme.md) yol |

### Deftere yeniden sorabiliyoruz da sağlayıcıya neden gönderemiyoruz?
Çünkü defter aynı numarayı tanır ve ikinci kez işlemez. Sağlayıcımız tanımaz. **Güvenle tekrar denemek, karşı tarafın idempotent olmasına bağlıdır.**

### Komisyon kuruşu kuruşuna
100 TL'lik ödemede 2,75 TL komisyon aldık. Üç parçada iade edilirse kuruşlar bölünmez. Her iadede payı ayrı yuvarlamak yerine "bugüne kadar toplam ne kadar dönmüş olmalıydı" hesaplanıp farkı veriliyor. Üç iadenin toplamı tam 2,75 TL ediyor.

## Kanıt
[RefundIT](../../payment-service/src/test/java/io/pikepayment/payment/RefundIT.java): aynı ödemeye aynı anda gelen 8 adet 60 TL'lik iadeden yalnızca biri kabul ediliyor. [GrpcLedgerClientTest](../../payment-service/src/test/java/io/pikepayment/payment/ledger/GrpcLedgerClientTest.java): hiç cevap vermeyen bir defter bizi süre sınırından uzun bekletmiyor.
