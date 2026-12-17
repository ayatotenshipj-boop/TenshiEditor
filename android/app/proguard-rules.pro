# Audited R8 keep rules for TenshiEditor (R8 full mode safe).
# Media3, Compose, and AndroidX ship their own consumer keep rules.

# JNA (net.java.dev.jna:jna@aar ships without consumer proguard rules).
# Keeping all com.sun.jna.** + reflection annotations prevents R8 from stripping
# NativeMapped, ByReference, Structure$FieldOrder, or Native.fromNative().
-keep class com.sun.jna.** { *; }
-keepclassmembers class * extends com.sun.jna.** { *; }
-keepclassmembers class * implements com.sun.jna.** { *; }
-keepattributes *Annotation*,Signature,InnerClasses,EnclosingMethod

# UniFFI generated Kotlin FFI bridge classes, structs, and callbacks
-keep class com.tenshieditor.core.** { *; }

-dontwarn java.awt.**
-dontwarn javax.swing.**
-dontwarn java.beans.**
-dontwarn java.lang.management.**
-dontwarn com.sun.jna.**
