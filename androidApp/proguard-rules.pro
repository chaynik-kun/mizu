-keepattributes *Annotation*

-keep class * extends androidx.glance.appwidget.GlanceAppWidget { *; }

-keepclasseswithmembernames class chaynik.mizu.androidApp.discord.DiscordRpcNative {
    native <methods>;
}
