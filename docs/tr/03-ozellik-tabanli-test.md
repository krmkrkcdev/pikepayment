# 3. Özellik tabanlı test

## Fark ne?

```mermaid
flowchart TB
    subgraph Örnek tabanlı
        A[Ben bir girdi seçerim] --> B[Beklenen sonucu yazarım]
    end
    subgraph Özellik tabanlı
        C[Bilgisayar binlerce girdi seçer] --> D["Her zaman doğru olması<br/>gereken kuralı yazarım"]
    end
```

Örnek tabanlı test yalnızca aklıma gelen durumu dener. Özellik tabanlı test aklıma gelmeyeni de dener.

## Projedeki iki özellik

**Komisyon.** Bir ödeme kaç parçada iade edilirse edilsin, geri verilen komisyonların toplamı alınan komisyona eşittir. 100,00 TL ve 1,00 TL komisyon için:

| İade | Tek tek yuvarlasak | Bizim yöntem |
|---|---|---|
| 33,33 | 0,33 | 0,33 |
| 33,33 | 0,33 | 0,34 |
| 33,34 | 0,33 | 0,33 |
| **Toplam** | **0,99** (1 kuruş kayıp) | **1,00** |

Yöntem, o ana kadarki toplam için olması gerekeni hesaplayıp verilmiş olanı çıkarır. Böylece hata birikemez. Test bunu her çalıştırmada 20.000 rastgele ödemede dener.

**Defter.** 8 iş parçacığı aynı mağazada rastgele çekim, para çıkışı, iade ayırma, geri bırakma ve tekrar gelen mesaj üretir. Sonunda borç alacağa eşit, hiçbir bakiye eksi değil ve sonuç ayrıca tutulan hesapla aynı olmalıdır.

## Hata çıkarsa nasıl tekrarlarım?
Rastgelelik bir tohumdan (seed) üretilir; aynı tohum aynı girdileri verir. Tohum test adında ya da hata mesajında yazar:

```bash
./mvnw -pl payment-service test -Dtest=CommissionTest -DargLine="-Dproperty.seed=42"
```

Çok iş parçacıklı defter testinde tohum girdileri aynı yapar, iş parçacıklarının sırasını değil.

## Neden jqwik değil?
Bakım modunda, JUnit 6 üzerine kurulu değil ve geliştiricisi yapay zekâ araçlarıyla kullanılmamasını istiyor. Ayrıntı: [ADR 0006](../adr/0006-property-tests-without-jqwik.md).
