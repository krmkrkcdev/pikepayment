# PikePayment

[English](README.md)

Java ile hataya dayanıklı ödeme altyapısı. Tek bir iddia var ve her şey ona hizmet ediyor:

> Servisler çökse, mesajlar iki kez gelse, ödeme sağlayıcısı cevap vermese bile para kaybolmaz ve kimseden iki kez çekilmez.

**Bu, sentetik veriyle çalışan bir gösterim projesidir.** Hiçbir bankaya ya da ödeme sağlayıcısına bağlı değildir, gerçek kart verisi verilmemelidir ve PCI DSS uyumu iddia etmez.

## Mimari

```mermaid
flowchart LR
    M([Mağaza]) -->|REST, idempotency anahtarı| P
    subgraph P[payment-service]
        SM[durum makinesi] --- PO[(ödeme veritabanı<br/>outbox, inbox)]
    end
    P -->|HTTP, istek 10 sn geçerli| S[provider-simulator<br/>bilerek hata yapar]
    S -.->|geç gelen sonuç| P
    P <-->|RabbitMQ: komut ve olaylar| L
    P -->|gRPC: iade ayırma, bakiye, ödeme| L
    subgraph L[ledger-service]
        DE[çift taraflı defter] --- LO[(defter veritabanı<br/>yalnızca INSERT ve SELECT)]
        RJ[mutabakat işi]
    end
    S -.->|günlük mutabakat dosyası| RJ
    P -->|imzalı webhook| M
```

| Servis | Sorumluluğu |
|---|---|
| `payment-service` | Dış API, ödeme ve iade durum makineleri, sağlayıcı çağrıları, webhook'lar |
| `ledger-service` | Paranın tek kaydı. Dengeli kayıtlar, PostgreSQL tarafından zorlanır. Mutabakat |
| `provider-simulator` | Dış dünyanın yerine geçer: isteği ve cevabı kaybeder, geç ya da iki kez cevap verir, kendi defterini tutar |
| `wallet-service` | Üstüne kurulan uygulama: kişiler kayıt olur, kartla para yükler, birbirine gönderir ve bankaya çeker. React ekranları var. Parayı kendisi tutmaz |

## Kanıtlar

Bütün sayılar tek bir MacBook Pro M1 Pro'da (16 GB) ölçüldü. PostgreSQL Docker'da, yük üreten program aynı makinedeydi ve başka bir projenin neredeyse boşta 7 container'ı açıktı. Sayılar sunucu kapasitesi değil, aynı koşullarda iki seçeneğin farkıdır.

| Ne | Sonuç |
|---|---|
| 400 ödeme gelirken sağlayıcıya giden ağ üç kez kesildi, bir keresinde servis de çöktü | Çift provizyon 0; bizim 270 provizyonumuz sağlayıcının 270'ine eşit; 140 ödeme sağlayıcıya sorularak çözüldü |
| 400 ödeme ve 100 iade sırasında servisler SIGKILL ile 6 kez öldürüldü, RabbitMQ yeniden başlatıldı, sağlayıcıya ve broker'a giden ağ kesildi; sağlayıcı da cevap kaybediyor ve çift cevap veriyordu | Çift çekim 0, çift iade 0, açıkta kalan ödeme 0; 242 çekimin ve 96 iadenin hepsinde sağlayıcı ile defter aynı, defter dengede. Bir koşuda 1 ödeme insan kararına kaldı: sağlayıcı hem çekimi hem de onu telafi eden iptali reddetti, para hiç çekilmedi. Test, böyle bir ödemenin çekilmediğini ayrıca kontrol ediyor |
| Sıcak hesap: tek bakiye satırı yerine 16 | Saniyede 733 → 2.786 çekim, p99 214 → 45 ms |
| Sanal thread ve 200 klasik thread, sağlayıcı 1 sn'de cevap veriyor, saniyede 400 istek | Medyan 11,5 sn → 1,05 sn, ikisinde de 0 hatalı istek |
| 1.000.000 satırlık mutabakat dosyası | 14,6 sn; 215.000. satırda öldürülünce yalnızca kalanı yükledi; gizlenen 21 farkın hepsi bulundu |
| Alan kurallarının mutasyon testi (PIT) | 29/29 ve 49/51 mutant öldürüldü |

### Henüz gösterilmeyenler
- **Kubernetes:** Helm chart'ı ve kind betikleri yazıldı ama bir kümede henüz çalıştırılmadı. Bu yüzden kaybolan istek sayısı yok.
- **Bütün akışın yük testi:** Gatling senaryosu var, tam saga ölçümü yok.

## Çalıştırma

Docker ve JDK 21 gerekir; cüzdan ekranları için Node.js de.

```bash
./mvnw verify
```

```bash
./demo.sh
```

### Bir ödemeyi izlemek

```bash
./demo.sh --journey
```

Ardından http://localhost:18081/demo adresini açın. Neyin bozulacağını seçin (kaybolan cevap, kaybolan istek, geç işleme, reddedilen çekim ve dört senaryo daha), ödemeyi başlatın ve canlı izleyin. Ekran birbirinden ayrı üç defteri yan yana koyar: bizim durum geçişlerimiz ve sağlayıcıya çağrılarımız, çift taraflı muhasebe defteri ve sağlayıcının kendi kayıtları. Dört kontrol bunları karşılaştırır. Gerçek servislerle çalıştırıldığında sekiz senaryonun sekizinde de bütün kontroller geçti. Ayrıntılar [rehberin 11. bölümünde](docs/tr/11-odeme-yolculugu.md).

![Kaybolan bir cevaptan ve iadeden sonra ödeme yolculuğu ekranı](docs/images/journey.png)

Ekran giriş istemediği için yalnızca `DEMO_ENABLED=true` ile açılır. `prod` profili bu ayarla başlamayı reddeder.

### Cüzdanı kullanmak

```bash
./demo.sh --wallet
```

Ardından http://localhost:18084 adresini açın, kayıt olun ve test kartlarından biriyle para yükleyin; her kart sahte bankayı başka bir şekilde bozar. Para yüklemek, ödeme servisinde bir mağaza olan cüzdana kartla ödeme yapmaktır; yukarıdaki her koruma onu da korur. Bakiye her seferinde defterden okunur, cüzdan servisi kopyasını tutmaz ([ADR 0014](docs/adr/0014-wallet-balances-live-in-the-ledger.md)). Her istek bir şey çağrılmadan önce kendi numarasını alır ve her yeniden deneme aynı numarayı taşır; kaybolan bir cevap ya da iki kez basılan düğme parayı bir kez hareket ettirir.

Gerçek servislerle denendiğinde altı test kartının hepsi rehberde anlatıldığı gibi sonuçlandı. Her ödemede yolculuk ekranının dört kontrolü geçti ve sahte banka hiç çift çekim saymadı. Bir yüklemedeki bağlantı aynı ödemeyi yolculuk ekranında açar. Ayrıntılar [rehberin 12. bölümünde](docs/tr/12-cuzdan.md).

| Ana sayfa | Bankanın cevabı kaybolan bir yükleme |
|---|---|
| ![Cüzdanın ana sayfası](docs/images/wallet-home.jpg) | ![Tamamlanmış bir yükleme](docs/images/wallet-top-up.jpg) |

## Dokümantasyon
- [Mimari kararlar](docs/adr) (İngilizce)
- [Görsellerle Türkçe rehber](docs/tr/README.md): kullanılan her teknoloji, nasıl çalıştığı ve neden seçildiği
