# Minimal audited R8 keep rules for TenshiEditor.
# Media3, Compose, and AndroidX ship their own consumer keep rules.

# JNA / UniFFI native bridge structures accessed via reflection from libtenshi_core.so
-keep class com.sun.jna.** { *; }
-keep class * implements com.sun.jna.Structure { *; }
-keep class * implements com.sun.jna.Library { *; }
-keep class * implements com.sun.jna.Callback { *; }
-keep class com.tenshieditor.core.UniffiLib { *; }
-keep class com.tenshieditor.core.RustBuffer** { *; }
-keep class com.tenshieditor.core.ForeignBytes** { *; }
-keep class com.tenshieditor.core.UniffiRustCallStatus** { *; }
-dontwarn java.awt.**
