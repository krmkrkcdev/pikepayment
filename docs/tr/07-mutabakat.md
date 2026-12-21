# 7. Mutabakat ve Spring Batch

## Mutabakat nedir?
Akşam kasayı sayıp defterle karşılaştırmak. Sağlayıcı her gün "dün şu işlemleri yaptım" diye bir dosya gönderir, biz de kendi defterimizle satır satır karşılaştırırız.

```mermaid
flowchart LR
    F["Sağlayıcının dosyası<br/>1 milyon satır"] --> K{Karşılaştır}
    D[("Defterimiz")] --> K
    K --> E[Aynı: sorun yok]
    K --> A[Dosyada var, defterde yok]
    K --> B[Defterde var, dosyada yok]
    K --> C[Tutar ya da para birimi farklı]
    K --> G[Dosyada iki kez var]
```

Önceki bölümlerdeki bütün önlemler sağlayıcının sözünü tutmasına dayanıyor. Mutabakat, sözünü **tutmadığında** bunu yakalayan bağımsız kontroldür.

## Spring Batch ne işe yarıyor?
900 bininci satırda elektrik kesilirse baştan mı başlayacağız? Spring Batch dosyayı **parça parça (chunk)** okur ve nerede kaldığını yazar.

```mermaid
sequenceDiagram
    participant J as İş
    participant D as Dosya
    participant V as Veritabanı
    J->>D: 5.000 satır oku
    J->>V: tek transaction: 5.000 satır + "5.000'deyim"
    J->>D: 5.000 satır oku
    J->>V: tek transaction: 5.000 satır + "10.000'deyim"
    Note over J: kill -9
    Note over J: yeniden başladı
    J->>V: nerede kalmıştım?
    V-->>J: 10.000
    J->>D: 10.001. satırdan devam
```

Püf noktası: satırlar ile "neredeyim" bilgisi **aynı transaction'da**. Ayrı yazılsalardı arada kesinti olduğunda satırlar ya iki kez yüklenir ya da atlanırdı.

| Kavram | Anlamı |
|---|---|
| Job | İşin tamamı: "19 Aralık mutabakatı" |
| Step | İşin bir adımı: kontrol, yükleme, karşılaştırma |
| Chunk | Bir seferde kaydedilen satır grubu |
| JobRepository | Hangi işin nerede kaldığını tutan tablolar |

## Üç adım

```mermaid
flowchart LR
    A["1. Kontrol<br/>dosya tam mı, doğru günün mü?"] --> B["2. Yükle<br/>5.000'erli parçalar"] --> C["3. Karşılaştır<br/>tek SQL"]
```

**Neden önce kontrol?** Yarım inmiş bir dosya, binlerce kayıp ödeme gibi görünür. Dosyanın son satırında toplam satır sayısı yazıyor, tutmuyorsa hiç başlamıyoruz.

**Neden satır satır sormuyoruz?** Bir milyon satır için veritabanına bir milyon kez gitmek gerekirdi. İki büyük listeyi birleştirmek veritabanının en iyi yaptığı iştir.

**Bozuk satırı neden atlamıyoruz?** Atlanan satır, kimsenin bakmadığı paradır.

## Gece yarısı tuzağı
Sağlayıcı parayı 23:59:59'da çekti, biz deftere 00:00:01'de yazdık. Kendi saatimize bakarsak bu ödeme bizde yarının, onda bugünün işlemidir ve her gece sahte fark çıkar. Bu yüzden sağlayıcının saatini mesajla deftere taşıyor, günü ona göre ayırıyoruz.

## "Çalışıyor" yazıyor ama gerçekten çalışıyor mu?
`kill -9` yiyen işin durumu tabloda hâlâ "çalışıyor" görünür. Bunu anlamak için PostgreSQL'in **advisory lock** özelliğini kullanıyoruz: iş çalışırken elinde bir anahtar tutar, süreç ölünce PostgreSQL anahtarı kendisi geri alır. Anahtarı alabilen, eski işin öldüğünden emindir.

## Kanıt
[SettlementIT](../../system-tests/src/test/java/io/pikepayment/system/SettlementIT.java), 1 milyon satır, 256 MB bellek sınırı, 20 Aralık 2026 tarihli tek çalıştırma:

| | Kontrol | Yükleme | Karşılaştırma |
|---|---|---|---|
| Kesintisiz | 0,3 sn | 8,4 sn | 5,9 sn |
| 215 bininci satırda `kill -9` | 0,3 sn | kalan 784.999 satır 6,0 sn | 17,4 sn |

Bilerek eklenen 5 türde 21 farkın tamamı iki durumda da bulundu, fazladan hiçbir şey raporlanmadı. İkinci karşılaştırma daha yavaş; o sırada defterde iki kat kayıt vardı, nedenini ayrıca araştırmadım.
