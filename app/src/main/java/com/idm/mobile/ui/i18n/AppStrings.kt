package com.idm.mobile.ui.i18n

import android.content.Context
import androidx.compose.runtime.staticCompositionLocalOf
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

enum class AppLanguage(val code: String, val label: String) {
    TR("tr", "Türkçe"),
    EN("en", "English");

    companion object {
        fun fromCode(code: String?): AppLanguage =
            entries.firstOrNull { it.code.equals(code, ignoreCase = true) } ?: TR
    }
}

data class AppStrings(
    val langCode: String,
    // First-launch / language picker
    val chooseLanguageTitle: String,
    val chooseLanguageSubtitle: String,
    // Browser top bar
    val home: String,
    val back: String,
    val forward: String,
    val urlPlaceholder: String,
    val clear: String,
    val stop: String,
    val reload: String,
    val downloads: String,
    // Floating IDM button & Captured Media BottomSheet
    val download: String,
    val capturedMediaTitle: String,
    val streamsFound: (Int) -> String,
    val clearAll: String,
    val ytDlpBannerDesc: String,
    val ytDlpSelectQualityBtn: String,
    val selectQualityAndDownload: String,
    val downloadHls: String,
    val dashComingSoon: String,
    val dashToastSoon: String,
    val details: String,
    val none: String,
    val unknown: String,
    val bytesUnit: String,
    val cookieCaptured: (Int, String) -> String,
    // HLS dialogs
    val hlsInspectingTitle: String,
    val hlsInspectingDesc: String,
    val hlsErrorTitle: String,
    val selectQualityTitle: String,
    val cancel: String,
    val ok: String,
    val close: String,
    // yt-dlp Quick Picker & Format Sheet
    val quickDownloadSuffix: String,
    val quickPickerHint: String,
    val bestQualityMp4: String,
    val audioMp3: String,
    val audioM4a: String,
    val audioOnlyMp3: String,
    val audioOnlyM4a: String,
    val analyzingInBackground: String,
    val analyzeAllQualitiesBtn: String,
    val analyzingTitleSuffix: String,
    val fetchingFormatsDesc: String,
    val dontWait1080p: String,
    val resolveFailedTitle: String,
    val retry: String,
    // Downloads Screen
    val noDownloadsTitle: String,
    val noDownloadsDesc: String,
    val statusQueued: String,
    val statusDownloading: String,
    val statusPaused: String,
    val statusCompleted: String,
    val statusFailed: String,
    val statusCancelled: String,
    val fastMp4Threads: (Int) -> String,
    val hlsThreads: (Int) -> String,
    val rangeThreads: (Int) -> String,
    val singleThread: String,
    val segmentProgress: (Int, Int) -> String,
    val pause: String,
    val resume: String,
    val delete: String,
    val open: String,
    val savedInDownloadsToast: String,
    // yt-dlp Updater Dialog
    val ytDlpEngineTitle: String,
    val currentVersionLabel: (String) -> String,
    val preparing: String,
    val ytDlpUpdateInfoDesc: String,
    val updatingYtDlp: String,
    val updateYtDlpBtn: String,
    // Toasts & Service Notifications
    val downloadStarted: (String) -> String,
    val hlsDownloadStarted: (String) -> String,
    val backgroundDownloadStarted: String,
    val noValidVideoLink: String,
    val notifPreparing: String,
    val notifConnecting: String,
    val notifDoneTitle: String,
    val notifDoneBody: (String, String) -> String,
    val notifActiveChannel: String,
    val notifActiveChannelDesc: String,
    val notifDoneChannel: String,
    val notifDoneChannelDesc: String,
    val phaseParsingPlaylist: String,
    val phaseFindingVideo: String,
    val phaseDownloadingVideo: String,
    val phaseDownloadingAudio: String,
    val phaseDownloading: String,
    val phaseMergingMp4: String,
    val phaseMergingMp4Pct: (Int) -> String,
    val phaseMergingVideoAudio: String,
    val phaseConvertingAudio: String,
    val phaseRateLimit429: String,
    val phaseTsFallbackSaved: String,
    val hlsQualitiesSummary: (Int, String) -> String,
    val hlsSegmentsCount: (Int) -> String,
    val hlsVideoStream: String,
    val dashStream: String,
    val sizeUnknown: String,
    val ytDlpUpdatedMsg: (String) -> String,
    val ytDlpUpToDateMsg: (String) -> String,
    val ytDlpCheckDoneMsg: (String) -> String,
    val ytDlpUpdateErrMsg: (String) -> String,
    val threadsParen: (Int) -> String,
    val unknownDownloadError: String,
    val mediaFallbackName: String,
    // Cookie / Sessions UI & Auth fallback
    val sessionsTitle: String,
    val sessionsSubtitle: String,
    val signedIn: String,
    val notSignedIn: String,
    val tapToSignIn: String,
    val logoutClear: String,
    val sessionClearedToast: (String) -> String,
    val authRequiredError: String,
    val openPlatformLogin: (String) -> String,
    val retryingWithCookies: String,
    val sessionsButtonTooltip: String,
    val botBlockedHint: String,
    val openInBrowser: String
)

val TurkishStrings = AppStrings(
    langCode = "tr",
    chooseLanguageTitle = "Dil Seçin / Choose Language",
    chooseLanguageSubtitle = "Uygulama dilini seçin. İstediğiniz zaman İndirmeler ekranından değiştirebilirsiniz.",
    home = "Ana Sayfa",
    back = "Geri",
    forward = "İleri",
    urlPlaceholder = "URL girin veya arama yapın",
    clear = "Temizle",
    stop = "Durdur",
    reload = "Yenile",
    downloads = "İndirmeler",
    download = "İndir",
    capturedMediaTitle = "Yakalanan Medyalar",
    streamsFound = { n -> "$n medya akışı bulundu" },
    clearAll = "Temizle",
    ytDlpBannerDesc = "Bu sayfadaki videoyu MP4 (1080p/720p/480p) veya sadece ses (MP3/M4A) olarak çözümle.",
    ytDlpSelectQualityBtn = "Kalite & Format Seç (yt-dlp)",
    selectQualityAndDownload = "Kalite Seç & İndir",
    downloadHls = "İndir (HLS)",
    dashComingSoon = "DASH (Yakında)",
    dashToastSoon = "DASH (.mpd) birleştirme sonraki adımda eklenecek",
    details = "Detay",
    none = "Yok",
    unknown = "Bilinmiyor",
    bytesUnit = "bayt",
    cookieCaptured = { len, preview -> "Yakalandı ($len karakter): $preview" },
    hlsInspectingTitle = "HLS Akışı İnceleniyor",
    hlsInspectingDesc = "Çalma listesi ve kalite seçenekleri alınıyor...",
    hlsErrorTitle = "HLS Okunamadı",
    selectQualityTitle = "Kalite Seçin",
    cancel = "İptal",
    ok = "Tamam",
    close = "Kapat",
    quickDownloadSuffix = "Hızlı İndir",
    quickPickerHint = "Kaliteyi seçip kaydırmaya devam edin; seçtiğiniz kalite yoksa mevcut en yüksek kalite iner.",
    bestQualityMp4 = "En İyi Kalite (MP4)",
    audioMp3 = "Ses (MP3)",
    audioM4a = "Ses (M4A)",
    audioOnlyMp3 = "Sadece Ses (MP3)",
    audioOnlyM4a = "Sadece Ses (M4A)",
    analyzingInBackground = "Gerçek kaliteler ve boyutlar arka planda hazırlanıyor...",
    analyzeAllQualitiesBtn = "Dosya boyutlarını ve tüm kaliteleri gör (Analiz Et)",
    analyzingTitleSuffix = "Analiz Ediliyor",
    fetchingFormatsDesc = "Tüm kaliteler ve dosya boyutları alınıyor...",
    dontWait1080p = "Bekleme: 1080p İndir",
    resolveFailedTitle = "Video Çözümlenemedi",
    retry = "Tekrar Dene",
    noDownloadsTitle = "Henüz indirme yok",
    noDownloadsDesc = "Tarayıcıda bir video yakalandığında İndir butonuna basarak indirme başlatabilirsiniz.",
    statusQueued = "Sırada",
    statusDownloading = "İndiriliyor",
    statusPaused = "Duraklatıldı",
    statusCompleted = "Tamamlandı",
    statusFailed = "Hata",
    statusCancelled = "İptal Edildi",
    fastMp4Threads = { t -> "Hızlı MP4 • $t parça" },
    hlsThreads = { t -> "HLS • $t parça" },
    rangeThreads = { t -> "$t parça • Range" },
    singleThread = "Tek parça",
    segmentProgress = { d, t -> "$d/$t segment" },
    pause = "Duraklat",
    resume = "Devam Et",
    delete = "Sil",
    open = "Aç",
    savedInDownloadsToast = "Dosya Downloads klasöründe kayıtlı",
    ytDlpEngineTitle = "yt-dlp Motoru",
    currentVersionLabel = { v -> "Mevcut sürüm: $v" },
    preparing = "Hazırlanıyor...",
    ytDlpUpdateInfoDesc = "YouTube veya sosyal medya siteleri algoritma değiştirdiğinde yeni APK kurmadan motoru buradan tek tıkla güncelleyebilirsiniz.",
    updatingYtDlp = "yt-dlp güncelleniyor...",
    updateYtDlpBtn = "yt-dlp Motorunu Güncelle",
    downloadStarted = { name -> "İndirme başlatıldı: $name" },
    hlsDownloadStarted = { name -> "HLS indirme başlatıldı: $name" },
    backgroundDownloadStarted = "Arka planda indirme başlatıldı",
    noValidVideoLink = "Geçerli bir video linki bulunamadı",
    notifPreparing = "İndirme hazırlanıyor...",
    notifConnecting = "Bağlanıyor...",
    notifDoneTitle = "İndirme tamamlandı",
    notifDoneBody = { name, size -> "$name ($size) • Açmak için dokunun" },
    notifActiveChannel = "Aktif İndirmeler",
    notifActiveChannelDesc = "Devam eden medya indirmelerinin ilerleme durumu",
    notifDoneChannel = "Tamamlanan İndirmeler",
    notifDoneChannelDesc = "Tamamlanan medya indirme bildirimleri",
    phaseParsingPlaylist = "Playlist ayrıştırılıyor...",
    phaseFindingVideo = "Video bulunuyor...",
    phaseDownloadingVideo = "Video indiriliyor",
    phaseDownloadingAudio = "Ses indiriliyor",
    phaseDownloading = "İndiriliyor",
    phaseMergingMp4 = "MP4 olarak birleştiriliyor...",
    phaseMergingMp4Pct = { pct -> "MP4 olarak birleştiriliyor... %$pct" },
    phaseMergingVideoAudio = "Video ve ses birleştiriliyor...",
    phaseConvertingAudio = "Ses dönüştürülüyor (FFmpeg)...",
    phaseRateLimit429 = "Sunucu limiti (429), bekleniyor...",
    phaseTsFallbackSaved = "TS yedeği olarak kaydedildi",
    hlsQualitiesSummary = { count, top -> "$count kalite • Maks $top" },
    hlsSegmentsCount = { count -> "$count parça" },
    hlsVideoStream = "HLS Video Akışı",
    dashStream = "DASH Akışı",
    sizeUnknown = "Boyut bilinmiyor",
    ytDlpUpdatedMsg = { ver -> "yt-dlp motoru güncellendi$ver" },
    ytDlpUpToDateMsg = { ver -> "yt-dlp zaten en güncel sürümde$ver" },
    ytDlpCheckDoneMsg = { ver -> "Güncelleme kontrolü tamamlandı$ver" },
    ytDlpUpdateErrMsg = { err -> "Güncelleme hatası: $err" },
    threadsParen = { n -> "($n parça)" },
    unknownDownloadError = "Bilinmeyen indirme hatası",
    mediaFallbackName = "Medya",
    sessionsTitle = "Oturumlar (Kurabiye)",
    sessionsSubtitle = "Girişler yalnızca cihazındaki GeckoView içinde kalır. İndirmeler önce anonim denenir; sadece yaş/giriş engeli çıkarsa çerezler geçici olarak kullanılır.",
    signedIn = "Giriş Yapıldı",
    notSignedIn = "Giriş Yapılmadı",
    tapToSignIn = "Giriş yapmak için dokun",
    logoutClear = "Çıkış Yap",
    sessionClearedToast = { name -> "$name oturumu ve çerezleri temizlendi" },
    authRequiredError = "Bu gönderi giriş/yaş doğrulaması gerektiriyor",
    openPlatformLogin = { name -> "$name Giriş / Oturumlar" },
    retryingWithCookies = "Oturum çerezleriyle deneniyor...",
    sessionsButtonTooltip = "Oturumlar",
    botBlockedHint = "Platform bot koruması yt-dlp isteğini engelledi. Videoyu SwiftDM tarayıcısında açarak doğrudan yakalayabilirsiniz.",
    openInBrowser = "Tarayıcıda Aç"
)

val EnglishStrings = AppStrings(
    langCode = "en",
    chooseLanguageTitle = "Choose Language / Dil Seçin",
    chooseLanguageSubtitle = "Select your preferred language. You can switch it anytime from the Downloads screen.",
    home = "Home",
    back = "Back",
    forward = "Forward",
    urlPlaceholder = "Enter URL or search",
    clear = "Clear",
    stop = "Stop",
    reload = "Reload",
    downloads = "Downloads",
    download = "Download",
    capturedMediaTitle = "Captured Media",
    streamsFound = { n -> "$n media stream${if (n == 1) "" else "s"} detected" },
    clearAll = "Clear",
    ytDlpBannerDesc = "Extract this video as MP4 (1080p/720p/480p) or audio-only (MP3/M4A).",
    ytDlpSelectQualityBtn = "Select Quality & Format (yt-dlp)",
    selectQualityAndDownload = "Select Quality & Download",
    downloadHls = "Download (HLS)",
    dashComingSoon = "DASH (Soon)",
    dashToastSoon = "DASH (.mpd) merging will be added in a future update",
    details = "Details",
    none = "None",
    unknown = "Unknown",
    bytesUnit = "bytes",
    cookieCaptured = { len, preview -> "Captured ($len chars): $preview" },
    hlsInspectingTitle = "Inspecting HLS Stream",
    hlsInspectingDesc = "Fetching playlist and quality options...",
    hlsErrorTitle = "Unable to Read HLS",
    selectQualityTitle = "Select Quality",
    cancel = "Cancel",
    ok = "OK",
    close = "Close",
    quickDownloadSuffix = "Quick Download",
    quickPickerHint = "Pick a quality and keep scrolling; if unavailable, the highest available quality will be downloaded.",
    bestQualityMp4 = "Best Quality (MP4)",
    audioMp3 = "Audio (MP3)",
    audioM4a = "Audio (M4A)",
    audioOnlyMp3 = "Audio Only (MP3)",
    audioOnlyM4a = "Audio Only (M4A)",
    analyzingInBackground = "Loading exact qualities and file sizes in background...",
    analyzeAllQualitiesBtn = "Inspect all qualities & file sizes (Analyze)",
    analyzingTitleSuffix = "Analyzing",
    fetchingFormatsDesc = "Fetching all qualities and file sizes...",
    dontWait1080p = "Skip Wait: Download 1080p",
    resolveFailedTitle = "Extraction Failed",
    retry = "Retry",
    noDownloadsTitle = "No downloads yet",
    noDownloadsDesc = "When a video is detected in the browser, tap Download to start saving it.",
    statusQueued = "Queued",
    statusDownloading = "Downloading",
    statusPaused = "Paused",
    statusCompleted = "Completed",
    statusFailed = "Failed",
    statusCancelled = "Cancelled",
    fastMp4Threads = { t -> "Fast MP4 • $t threads" },
    hlsThreads = { t -> "HLS • $t threads" },
    rangeThreads = { t -> "$t threads • Range" },
    singleThread = "Single thread",
    segmentProgress = { d, t -> "$d/$t segments" },
    pause = "Pause",
    resume = "Resume",
    delete = "Delete",
    open = "Open",
    savedInDownloadsToast = "File is saved in your Downloads folder",
    ytDlpEngineTitle = "yt-dlp Engine",
    currentVersionLabel = { v -> "Current version: $v" },
    preparing = "Preparing...",
    ytDlpUpdateInfoDesc = "Update yt-dlp with one tap whenever YouTube or social sites change their format extraction—no new APK needed.",
    updatingYtDlp = "Updating yt-dlp...",
    updateYtDlpBtn = "Update yt-dlp Engine",
    downloadStarted = { name -> "Download started: $name" },
    hlsDownloadStarted = { name -> "HLS download started: $name" },
    backgroundDownloadStarted = "Download started in background",
    noValidVideoLink = "No valid video link found",
    notifPreparing = "Preparing download...",
    notifConnecting = "Connecting...",
    notifDoneTitle = "Download complete",
    notifDoneBody = { name, size -> "$name ($size) • Tap to open" },
    notifActiveChannel = "Active Downloads",
    notifActiveChannelDesc = "Progress notifications for active media downloads",
    notifDoneChannel = "Completed Downloads",
    notifDoneChannelDesc = "Notifications for completed media downloads",
    phaseParsingPlaylist = "Parsing playlist...",
    phaseFindingVideo = "Finding video...",
    phaseDownloadingVideo = "Downloading video",
    phaseDownloadingAudio = "Downloading audio",
    phaseDownloading = "Downloading",
    phaseMergingMp4 = "Merging to MP4...",
    phaseMergingMp4Pct = { pct -> "Merging to MP4... $pct%" },
    phaseMergingVideoAudio = "Merging video & audio...",
    phaseConvertingAudio = "Converting audio (FFmpeg)...",
    phaseRateLimit429 = "Server rate-limit (429), waiting...",
    phaseTsFallbackSaved = "Saved as TS fallback",
    hlsQualitiesSummary = { count, top -> "$count qualities • Max $top" },
    hlsSegmentsCount = { count -> "$count parts" },
    hlsVideoStream = "HLS Video Stream",
    dashStream = "DASH Stream",
    sizeUnknown = "Unknown size",
    ytDlpUpdatedMsg = { ver -> "yt-dlp engine updated$ver" },
    ytDlpUpToDateMsg = { ver -> "yt-dlp is already up to date$ver" },
    ytDlpCheckDoneMsg = { ver -> "Update check finished$ver" },
    ytDlpUpdateErrMsg = { err -> "Update error: $err" },
    threadsParen = { n -> "($n threads)" },
    unknownDownloadError = "Unknown download error",
    mediaFallbackName = "Media",
    sessionsTitle = "Sessions (Cookies)",
    sessionsSubtitle = "Logins stay locally inside GeckoView. Downloads always try anonymous first and only use a temporary cookie snapshot when sign-in or age verification is required.",
    signedIn = "Signed In",
    notSignedIn = "Not Signed In",
    tapToSignIn = "Tap to sign in",
    logoutClear = "Clear",
    sessionClearedToast = { name -> "$name cookies cleared" },
    authRequiredError = "This post requires sign-in or age verification",
    openPlatformLogin = { name -> "Sign in to $name" },
    retryingWithCookies = "Retrying with session cookies...",
    sessionsButtonTooltip = "Sessions",
    botBlockedHint = "Platform anti-bot blocked yt-dlp. Open the video in SwiftDM's browser to capture and download it directly.",
    openInBrowser = "Open in Browser"
)

val LocalAppStrings = staticCompositionLocalOf { TurkishStrings }

object LanguageManager {
    private const val PREFS_NAME = "idm_mobile_prefs"
    private const val KEY_LANGUAGE = "app_language"
    private const val KEY_LANGUAGE_CHOSEN = "app_language_chosen"

    @Volatile
    private var loaded = false

    private val _language = MutableStateFlow(AppLanguage.TR)
    val language: StateFlow<AppLanguage> = _language.asStateFlow()

    private val _needsFirstLaunchChoice = MutableStateFlow(false)
    val needsFirstLaunchChoice: StateFlow<Boolean> = _needsFirstLaunchChoice.asStateFlow()

    fun init(context: Context) {
        if (loaded) return
        synchronized(this) {
            if (loaded) return
            val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            val chosen = prefs.getBoolean(KEY_LANGUAGE_CHOSEN, false)
            val savedCode = prefs.getString(KEY_LANGUAGE, null)
            _language.value = AppLanguage.fromCode(savedCode)
            _needsFirstLaunchChoice.value = !chosen
            loaded = true
        }
    }

    fun setLanguage(context: Context, lang: AppLanguage) {
        val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        prefs.edit()
            .putString(KEY_LANGUAGE, lang.code)
            .putBoolean(KEY_LANGUAGE_CHOSEN, true)
            .apply()
        _language.value = lang
        _needsFirstLaunchChoice.value = false
        loaded = true
    }

    fun strings(context: Context? = null): AppStrings {
        if (context != null && !loaded) {
            init(context)
        }
        return when (_language.value) {
            AppLanguage.TR -> TurkishStrings
            AppLanguage.EN -> EnglishStrings
        }
    }
}
