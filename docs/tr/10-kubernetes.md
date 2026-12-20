# 10. Kubernetes ve kesintisiz güncelleme

> Bu bölümdeki dosyalar yazıldı, ama gerçek bir kümede **henüz denenmedi**.

## Kubernetes ne yapıyor?
Sen "payment-service'ten 2 tane çalışsın" dersin, o da sürekli bunu sağlar. Biri çökerse yenisini açar.

| Kavram | Benzetme |
|---|---|
| Pod | Çalışan tek bir kopya |
| Deployment | "Şu sürümden 2 kopya olsun" talimatı |
| Service | Kopyaların önündeki sabit telefon numarası |
| Helm | Bütün bu dosyaları tek ayar dosyasından üreten kalıp |
| kind | Bilgisayarında, Docker içinde çalışan küçük bir Kubernetes |

## Çalışırken sürüm değiştirmek

```mermaid
sequenceDiagram
    participant K as Kubernetes
    participant E as Eski pod
    participant Y as Yeni pod
    K->>Y: başlat
    Y-->>K: hazırım (readiness)
    Note over Y: artık istek alıyor
    K->>E: listeden çıkar ve durdur (aynı anda)
    Note over E: 8 sn bekle: hâlâ yolda olan istekler var
    Note over E: 20 sn: elindeki işleri bitir
    E-->>K: kapandım
```

**8 saniyelik bekleme neden var?** "Listeden çık" ve "dur" emirleri aynı anda verilir. Liste güncellenene kadar istekler eski pod'a gelmeye devam eder. Hemen kapansaydı o istekler kaybolurdu.

**Ya yine de yarıda kesilirse?** O zaman bu bir çökmedir ve [2. bölümden](02-bilinmeyen-odeme.md) beri çökmeye hazırlıklıyız.

## İki anahtarlı kasa
Tabloları değiştirebilen şifre yalnızca açılıştaki `migrate` adımında kullanılır. Asıl servis bu şifreyi hiç görmez. Servis ele geçirilse bile defterin kurallarını silemez.

## Denemek için
```bash
./deploy/kind/up.sh
```
```bash
./deploy/kind/rolling-update.sh
```
İkincisi, ödemeler gelirken bütün pod'ları değiştirir ve tek bir istek bile başarısız olursa hata verir.
