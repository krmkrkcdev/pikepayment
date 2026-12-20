# 1. Çift taraflı defter

## Tek cümleyle
Para hiçbir zaman "artmaz" ya da "azalmaz"; bir hesaptan diğerine geçer. Bu yüzden her hareket en az iki satırdır ve iki tarafın toplamı eşittir.

## Bir ödemenin yolculuğu
Müşteri 100,00 TL ödedi, komisyonumuz 2,75 TL.

```mermaid
flowchart LR
    P["Sağlayıcıdan alacak<br/>BORÇ 100,00"] --> M["Mağazaya borcumuz<br/>ALACAK 97,25"]
    P --> K["Komisyon geliri<br/>ALACAK 2,75"]
```

Sol taraf 100,00, sağ taraf 97,25 + 2,75 = 100,00. Eşit değilse kayıt veritabanına giremez.

## İade nasıl işler?
İade sırasında mağaza aynı parayı başka yere çekebilir. Bu yüzden para önce ayrılır, sonra sağlayıcıya gidilir.

```mermaid
flowchart TD
    A[Mağaza bakiyesi] -->|1. tutarı ayır| B[İade için ayrılan]
    B -->|2a. sağlayıcı iade etti| C[Sağlayıcıdan alacak azalır]
    B -->|2b. sağlayıcı reddetti: ters kayıt| A
```

## Kuralları kim koruyor?

```mermaid
flowchart LR
    J["Java<br/>dengesiz kayıt oluşturulamaz"] --> T["Commit anı<br/>veritabanı yeniden toplar"] --> Y["Yetki<br/>uygulama UPDATE ve DELETE yapamaz"]
```

Üç kapı var, çünkü kod değişir. Yarın biri Java'daki kontrolü bozsa bile veritabanı kaydı geri çevirir.

**Kontrol neden commit anında?** Satırlar tek tek eklenir. İlk satırdan sonra kayıt doğal olarak dengesizdir, yani her satırda kontrol etsek hiçbir şey yazamazdık. `DEFERRABLE INITIALLY DEFERRED`, "soruyu en sona bırak" demektir.

## Aynı hesaba herkes aynı anda yazarsa?
Bakiye tek satırda durursa bütün ödemeler o satırın kilidini bekler. Çözüm, bakiyeyi birkaç göze bölmektir:

```mermaid
flowchart TD
    subgraph Tek satır
        O1[ödeme] --> S[(bakiye)]
        O2[ödeme] -. bekler .-> S
        O3[ödeme] -. bekler .-> S
    end
    subgraph Gözlere bölünmüş
        Q1[ödeme] --> G1[(göz 1)]
        Q2[ödeme] --> G2[(göz 2)]
        Q3[ödeme] --> G3[(göz 3)]
    end
```

Para eklerken rastgele bir göz yeter. Para çıkarırken bütün gözler kilitlenip toplanır, çünkü "yeterli para var mı?" sorusunun cevabı toplamdadır. Kaç göz gerektiğine yük testinin sonucu karar verecek.

## Geliştirirken yakalanan gerçek hata
İlk sürüm yeni hesabı ayrı bir işlemde (transaction) açıyordu. Yani her istek bir bağlantı tutarken ikincisini istiyordu. 16 istek 10 bağlantılık havuzu doldurunca hepsi birbirini bekledi. Eşzamanlılık testi bunu yakaladı; artık hesap aynı işlemin içinde açılıyor.

## Kodda nerede?
- Kurallar: [V1__ledger.sql](../../ledger-service/src/main/resources/db/migration/V1__ledger.sql)
- Hangi olay hangi hesaba yazar: [Entries.java](../../ledger-service/src/main/java/io/pikepayment/ledger/domain/Entries.java)
- Kilitler ve gözler: [Ledger.java](../../ledger-service/src/main/java/io/pikepayment/ledger/store/Ledger.java)
