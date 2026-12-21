# 9. Ölçümler: sıcak hesap, sanal thread, mutasyon testi

Bütün ölçümler 20 Aralık 2026'da, tek bir MacBook Pro M1 Pro üzerinde yapıldı. Yük üreten program da aynı makinedeydi ve arka planda başka bir projenin neredeyse boşta duran 7 container'ı açıktı. Sayılar sunucu performansı değil, **aynı koşullarda iki seçeneğin farkı** olarak okunmalı.

## Sıcak hesap
Her ödeme "komisyon gelirimiz" ve "sağlayıcıdan alacağımız" hesaplarını artırır. Bakiye tek satırdaysa herkes aynı kasada sıraya girer:

```mermaid
flowchart LR
    subgraph once["1 satır"]
        A1[ödeme] --> K[(tek kasa)]
        A2[ödeme] --> K
        A3[ödeme] --> K
    end
    subgraph sonra["16 satır"]
        B1[ödeme] --> K1[(kasa 1)]
        B2[ödeme] --> K2[(kasa 2)]
        B3[ödeme] --> K3[(kasa 3)]
    end
```

Bakiye, bütün kasaların toplamıdır. Para **eklerken** rastgele bir kasa yeter. Para **çıkarken** hepsini kilitleyip toplarız, yoksa olmayan para harcanabilir.

| Satır sayısı | Saniyede çekim | p99 süre |
|---|---|---|
| 1 | 733 | 214 ms |
| 4 | 1.927 | 108 ms |
| **16 (seçilen)** | **2.786** | **45 ms** |
| 64 | 3.155 | 26 ms |

64 neden seçilmedi? Yalnızca %13 daha hızlı, ama her para çıkışı 4 kat satır kilitler.

> **p99 nedir?** İsteklerin %99'u bu süreden kısa sürdü demek. Ortalama, 100 kişiden birinin 10 saniye beklediğini gizler; p99 göstermez.

## Sanal thread
Klasik modelde her istek bir garson tutar ve garson, mutfaktan (sağlayıcıdan) yemek gelene kadar masanın başında bekler. 200 garson varsa 201. müşteri kapıda kalır. Sanal thread'de garson siparişi bırakıp başka masaya gider.

```mermaid
flowchart TB
    subgraph klasik["Klasik: 200 garson"]
        K1["bekliyor"] ~~~ K2["bekliyor"] ~~~ K3["bekliyor"]
        K4["201. istek kapıda"]
    end
    subgraph sanal["Sanal thread"]
        S1["bir avuç gerçek thread,<br/>bekleyen isteği bırakıp<br/>başkasına bakar"]
    end
```

Sağlayıcı 1 saniyede cevap verirken, iki turun sonucu:

| Saniyede istek | Thread | Medyan | p99 |
|---|---|---|---|
| 150 | klasik | 1,01 / 1,01 sn | 1,31 / 1,19 sn |
| 150 | sanal | 1,02 / 1,01 sn | 1,60 / 1,08 sn |
| 400 | klasik | **11,5 / 11,5 sn** | 23,6 / 22,3 sn |
| 400 | sanal | **1,04 / 1,05 sn** | 2,1 / 4,1 sn |

Hesap basit: 200 thread, her biri 1 saniye bekliyorsa saniyede en çok 200 istek. Altında fark yok, üstünde kuyruk büyüyor. **Sanal thread işi hızlandırmaz, beklemeyi ucuzlatır.**

**JFR** (Java Flight Recorder), JVM'in uçuş kayıt cihazıdır. Kayıtlara göre klasik serviste en çok 278, sanal thread'li serviste en çok 84 gerçek thread vardı.

## Ağ kesintisi
Sağlayıcıya giden bağlantı, araya konan küçük bir vekil programla kesilir. Kesinti sırasında bağlantı açık kalır ama baytlar kaybolur. Gerçek bir ağ arızası da böyledir: gönderen, isteğinin ulaşıp ulaşmadığını bilemez. Bağlantıyı doğrudan reddetmek daha kolay bir hata olurdu.

```mermaid
flowchart LR
    P[payment-service] --> X{{"vekil<br/>kesildi: baytlar kaybolur"}} --> S[sağlayıcı]
```

400 ödeme gelirken ağ üç kez kesildi, bir keresinde servis de öldürüldü:

| | Sonuç |
|---|---|
| Provizyon alan ödeme | 270 (sağlayıcıda da 270) |
| Sağlayıcıya hiç ulaşmayan, `FAILED` | 130 |
| Sonucu sorularak öğrenilen | 140 |
| İki kez provizyon | **0** |

## Mutasyon testi: testleri kim test ediyor?
PIT kodu bilerek bozar: `>` yerine `>=` yazar, toplamayı çıkarmaya çevirir. Sonra testleri koşar.

```mermaid
flowchart LR
    K[Kod] --> M["Küçük bozulma<br/>a - b → a + b"] --> T{Testler}
    T -->|kaldı| O["Öldü: test işini yapıyor"]
    T -->|geçti| Y["Yaşadı: bu satırı<br/>kimse kontrol etmiyor"]
```

| Paket | İlk koşu | Eksikler kapatılınca |
|---|---|---|
| Ödeme durum makinesi ve komisyon | 27 / 29 | 29 / 29 |
| Defter kuralları | 42 / 51 | 49 / 51 |

Defterde kalan ikisinden biri eşdeğer mutasyon: borç ile alacağın işaretini birlikte ters çevirmek "toplam 0 mı?" sonucunu değiştirmez. Diğeri birim testlerinde değil, entegrasyon testlerinde çalışan bir satır.

```bash
./mvnw -Pmutation -pl contracts,ledger-service,payment-service test-compile org.pitest:pitest-maven:mutationCoverage
```
