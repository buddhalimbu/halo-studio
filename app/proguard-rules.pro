# Native code calls these by name (JNI): keep the AirPlay bridge and its callback methods.
-keep class io.github.jqssun.airplay.bridge.** { *; }
-keep class * implements io.github.jqssun.airplay.bridge.RaopCallbackHandler { *; }
-keep class * implements io.github.jqssun.airplay.bridge.LogListener { *; }
-keep class com.serenegiant.** { *; }
-keep class com.herohan.** { *; }
