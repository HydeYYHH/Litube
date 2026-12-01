# Preserve the shared test runtime and verification entry points.
-keep class kotlin.** { *; }
-keep class com.hhst.youtubelite.player.sponsor.SponsorBlockManager$Companion { public *; }
-keep class com.hhst.youtubelite.player.sponsor.SponsorBlockManager$Segment { *; }
-keep class com.hhst.youtubelite.player.sponsor.SponsorSkipController { *; }
-keep class com.hhst.youtubelite.extension.SettingsBackup { public *; }
-keepclassmembers class com.hhst.youtubelite.extension.SettingsBackupData { public <methods>; }
-keepclassmembers class com.hhst.youtubelite.extension.DownloadBackupData { public <methods>; }
-keep class com.hhst.youtubelite.diagnostics.PlaybackStartupProbe { *; }
-keep,includedescriptorclasses class com.hhst.youtubelite.cast.LocalStreamProxy {
    public <init>(...);
    public void configure(...);
    public java.lang.String proxyUrl(java.lang.String);
    public long currentConfigId();
}
-keep class com.hhst.youtubelite.cast.LocalStreamProxy$StreamRanges {
    public <init>(long, long, long);
}
-keep class fi.iki.elonen.NanoHTTPD {
    public void start();
    public void stop();
}
-keepclassmembers class okhttp3.OkHttpClient {
    public <init>();
}
