# Called from native code by name (JNI)
-keep class io.github.jqssun.airplay.bridge.** { *; }
-keep class * implements io.github.jqssun.airplay.bridge.RaopCallbackHandler { *; }
-keep class * implements io.github.jqssun.airplay.bridge.LogListener { *; }
