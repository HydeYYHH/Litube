# Explicit DI factories do not require reflective construction.
-dontwarn org.koin.**

-keepclassmembers class * {
    @android.webkit.JavascriptInterface <methods>;
}

-keepattributes Signature
-keepattributes InnerClasses,EnclosingMethod
-keepattributes *Annotation*

-keep class com.hhst.youtubelite.player.QueueItem { <init>(...); <fields>; }
-keep class com.hhst.youtubelite.player.engine.ResumePoint { <init>(...); <fields>; }
-keep class com.hhst.youtubelite.player.sponsor.SponsorBlockParser$Response { <init>(...); <fields>; }
-keep class com.hhst.youtubelite.player.sponsor.SponsorBlockParser$SegmentData { <init>(...); <fields>; }
-keep class com.hhst.youtubelite.extractor.Format { <init>(...); <fields>; }
-keep class com.hhst.youtubelite.extractor.PoIntegrity { <init>(...); <fields>; }
-keep class com.hhst.youtubelite.extractor.Metadata { <init>(...); <fields>; }
-keep class com.hhst.youtubelite.extractor.Subtitle { <init>(...); <fields>; }
-keep class com.hhst.youtubelite.extractor.Chapter { <init>(...); <fields>; }
-keep class com.hhst.youtubelite.extractor.Stream { <init>(...); <fields>; }
-keep class com.hhst.youtubelite.extractor.ChapterList { <init>(...); <fields>; }
-keep class com.hhst.youtubelite.extension.SettingsBackupData { <init>(...); <fields>; }
-keep class com.hhst.youtubelite.extension.DownloadBackupData { <init>(...); <fields>; }
-keep class com.hhst.youtubelite.diagnostics.DiagnosticEvent { <init>(...); <fields>; }
-keep class com.hhst.youtubelite.diagnostics.DiagnosticContext { <init>(...); <fields>; }
-keep class com.hhst.youtubelite.diagnostics.DiagnosticCause { <init>(...); <fields>; }
-keep class com.hhst.youtubelite.diagnostics.DiagnosticFailure { <init>(...); <fields>; }
-keepclassmembers enum com.hhst.youtubelite.diagnostics.** { *; }
-keep class com.hhst.youtubelite.downloader.core.DownloadConfig { <init>(...); <fields>; }
-keep class com.hhst.youtubelite.downloader.core.EnqueueResult { <init>(...); <fields>; }
-keep class com.hhst.youtubelite.downloader.core.TaskRef { <init>(...); <fields>; }
-keep class com.hhst.youtubelite.home.domain.FeedItem$Video { <init>(...); <fields>; }
-keep class com.hhst.youtubelite.playlist.domain.PlaylistSummary { <init>(...); <fields>; }
-keep class com.hhst.youtubelite.subscriptions.domain.SubscribedChannel { <init>(...); <fields>; }
-keep class com.hhst.youtubelite.library.domain.AccountProfile { <init>(...); <fields>; }
-keep class com.hhst.youtubelite.library.domain.HistoryEntry { <init>(...); <fields>; }
-keep class com.hhst.youtubelite.library.domain.YouPageSnapshot { <init>(...); <fields>; }
-keep class com.hhst.youtubelite.explore.domain.ExploreSectionSnapshot { <init>(...); <fields>; }
-keep class com.hhst.youtubelite.explore.domain.ExplorePageSnapshot { <init>(...); <fields>; }
-keep class com.hhst.youtubelite.music.domain.MusicEntry { <init>(...); <fields>; }
-keep class com.hhst.youtubelite.music.domain.MusicMetadata { <init>(...); <fields>; }
-keep class com.hhst.youtubelite.music.domain.MusicArtist { <init>(...); <fields>; }
-keep class com.hhst.youtubelite.music.domain.MusicSectionSnapshot { <init>(...); <fields>; }
-keep class com.hhst.youtubelite.music.domain.MusicTabSnapshot { <init>(...); <fields>; }

-keep class com.hhst.youtubelite.downloader.engine.DownloadTransferWorker { *; }
-keep class com.hhst.youtubelite.downloader.engine.DownloadFinalizeWorker { *; }
-keep class com.hhst.youtubelite.downloader.engine.DownloadUidtJobService { *; }
-keep class com.hhst.youtubelite.downloader.engine.KoinDownloadWorkerFactory { *; }

# HEAD responses copy NanoHTTPD metadata through LocalStreamProxy.nanoField.
-keepclassmembers class fi.iki.elonen.NanoHTTPD$Response {
    long contentLength;
    java.util.Map header;
}

# LazySubtitleSourceFactory invokes Media3's package-private single-track caption setup.
-keepclassmembers class androidx.media3.exoplayer.source.ProgressiveMediaSource$Factory {
    *** enableLazyLoadingWithSingleTrack(int, androidx.media3.common.Format);
}

# Optional jsoup paths unused on Android.
-dontwarn java.beans.**
-dontwarn com.google.re2j.**
