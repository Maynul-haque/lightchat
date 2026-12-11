# Keep what Android reaches by name: manifest components are kept by R8
# automatically, but be explicit for the entry points and the provider.
-keep public class bd.desertfox.lightchat.MainActivity
-keep public class bd.desertfox.lightchat.*Activity
-keep public class bd.desertfox.lightchat.FilesProvider

# org.json uses reflection for bean mapping; OkHttp/Okio ship their own
# rules, but keep their public API surface in the first pass.
-keep class org.json.** { *; }
-keep class okhttp3.** { *; }
-keep class okio.** { *; }
-dontwarn okhttp3.**
-dontwarn okio.**

# Kotlin: keep metadata so stack traces stay readable-ish with mapping.txt.
-keep class kotlin.Metadata { *; }
-keepattributes *Annotation*, Signature, Exceptions, InnerClasses,
    EnclosingMethod, SourceFile, LineNumberTable

# AndroidKeyStore (KeyVault) and the network security config are reached
# through framework APIs, not reflection on app classes — no keep needed.
# No -keep for the whole bd.desertfox.lightchat package: that would defeat
# the shrink. Add narrow keeps only per the ladder in the task doc.

# Compile-time-only annotations used by okhttp/okio/stdlib; never loaded at runtime.
-dontwarn org.jetbrains.annotations.**
