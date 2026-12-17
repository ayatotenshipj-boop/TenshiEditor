# Minimal audited R8 keep rules for TenshiEditor.
# Media3, Compose, and AndroidX ship their own consumer keep rules.

# JNA / UniFFI native bridge structures accessed via reflection from libtenshi_core.so
-keep class com.sun.jna.Native { *; }
-keep class com.sun.jna.Pointer { *; }
-keep class com.sun.jna.Library { *; }
-keep class com.sun.jna.Callback { *; }
-keep class * extends com.sun.jna.Structure { *; }
-keep class * implements com.sun.jna.Library { *; }
-keep class * implements com.sun.jna.Callback { *; }
-keep interface com.tenshieditor.core.UniffiLib { *; }
-keep interface com.tenshieditor.core.IntegrityCheckingUniffiLib { *; }
-keep interface com.tenshieditor.core.UniffiForeignFuture* { *; }
-dontwarn java.awt.**
-dontwarn javax.swing.**
-dontwarn java.beans.**
-dontwarn java.lang.management.**
