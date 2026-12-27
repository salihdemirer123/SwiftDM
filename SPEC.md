# Proje Şartnamesi: Açık Kaynak Android Tarayıcılı İndirme Yöneticisi (IDM Benzeri)

## 1. Proje Amacı
Android için, içine gerçek bir tarayıcı motoru (**Mozilla GeckoView**) gömülmüş, standart web sitelerindeki medya akışlarını (`.mp4`, `.m3u8` vb.) yakalayıp IDM benzeri yarı saydam bir butonla indirme seçeneği sunan açık kaynaklı indirme yöneticisi geliştirmek.

## 2. Temel Kurallar ve Kısıtlamalar
- **Asla Android `WebView` kullanılmayacak.** Sitelerin bot/uygulama içi tarayıcı tespitine (Cloudflare vb.) yakalanmamak için yalnızca **Mozilla GeckoView** kullanılacak.
- **DRM Korumalı İçerik Yok:** Widevine/DRM şifreli platformları (Netflix, Prime Video vb.) kırmaya yönelik kod yazılmayacak.
- **Oturum Aktarımı:** Tarayıcıda yakalanan her medya bağlantısı, indirme motoruna mutlaka o anki `Cookie`, `User-Agent` ve `Referer` başlıklarıyla birlikte aktarılacak.
- **İzin Sadeliği:** IDM tarzı saydam indirme butonu uygulama içi tarayıcının üzerinde (Overlay) çalışacak; `SYSTEM_ALERT_WINDOW` gibi ek sistem izinleri istenmeyecek.

## 3. Teknoloji Yığını
- **Dil:** Kotlin
- **Arayüz:** Jetpack Compose (Material 3)
- **Tarayıcı Motoru:** Mozilla GeckoView (Stable kanal, `https://maven.mozilla.org/maven2/`)
- **Medya Yakalama:** GeckoView içine gömülü dahili Firefox WebExtension (`webRequest.onHeadersReceived` + Native Messaging)
- **İndirme Motoru:** OkHttp + Kotlin Coroutines (`Range` header destekli çok parçacıklı / multi-thread indirme)
- **Arka Plan İşlemleri:** Android Foreground Service (bildirim çubuğunda ilerleme durumu)
- **Veritabanı:** Room (indirme geçmişi, duraklatma/devam ettirme durumu)
- **İleri Faz Medya İşleme:** `youtubedl-android` (YouTube vb. siteler için) ve FFmpeg (HLS `.m3u8` birleştirme için)

## 4. Geliştirme Fazları

### Faz 1: Minimal GeckoView Tarayıcı (MVP Temeli)
- Jetpack Compose ile temel tarayıcı arayüzü: Üstte adres/arama çubuğu, geri/ileri/yenile butonları, altında tam ekran GeckoView.
- Adres çubuğuna URL veya arama kelimesi yazılıp girilebilmesi.
- Temel GeckoView yaşam döngüsü (lifecycle) yönetimi ve geri tuşu desteği.
- İndirme motoru veya eklenti bu fazda EKLEME. Sadece temiz derlenen, gerçek bir siteyi sorunsuz açan tarayıcı.

### Faz 2: Dahili WebExtension + IDM Tarzı Saydam Buton
- `assets/extension` içine gömülü bir WebExtension eklenmesi.
- Eklentinin `video/mp4`, `.m3u8`, `.mpd` akışlarını ve ilgili `Cookie` / `User-Agent` / `Referer` bilgilerini yakalayıp Kotlin tarafına göndermesi.
- Video yakalandığında tarayıcı üzerinde beliren yarı saydam, sürüklenebilir IDM tarzı "İndir" butonu.
- Butona tıklandığında yakalanan akışları listeleyen bir BottomSheet açılması.

### Faz 3: Çok Parçacıklı İndirme Motoru ve Foreground Service
- Seçilen `.mp4` linkini `Range` başlığı kullanarak birden fazla parçaya bölüp (örn. 4–8 parça) paralel indiren motor.
- Uygulama arka plana atıldığında indirmeyi sürdüren Foreground Service ve bildirim çubuğu ilerleme göstergesi.
- Room veritabanı ile indirmeleri listeleme, duraklatma ve devam ettirme.

### Faz 4: HLS (`.m3u8`) ve Platform Desteği
- Parçalı `.m3u8` akışlarını indirip tek `.mp4` dosyasına birleştirme.
- YouTube gibi desteklenen sitelerde URL'yi `youtubedl-android` (veya NewPipeExtractor) üzerinden çözüp kalite seçenekleri sunma.
