# R8 is on for release builds. These rules keep what is reached by name at run time.
# Keep line numbers so a crash report can still be read.
-keepattributes SourceFile,LineNumberTable,Signature,*Annotation*,InnerClasses,EnclosingMethod
-renamesourcefileattribute SourceFile

# Download engine (yt-dlp + ffmpeg wrapper): reads JSON into its own classes and starts native code by name.
-keep class com.yausername.** { *; }
-keep class com.fasterxml.jackson.** { *; }
-dontwarn com.fasterxml.jackson.**

# Embedded HTTP server for sharing.
-keep class fi.iki.elonen.** { *; }

# Bouncy Castle builds the device TLS certificate through providers looked up by name.
-keep class org.bouncycastle.** { *; }
-dontwarn org.bouncycastle.**

# Kotlin enums used as saved settings keep their constant names.
-keepclassmembers enum * { public static **[] values(); public static ** valueOf(java.lang.String); }

# Optional classes some libraries mention but the app does not ship.
-dontwarn javax.naming.**
-dontwarn org.slf4j.**
-dontwarn javax.annotation.**
-dontwarn org.apache.commons.**
-dontwarn org.ietf.jgss.**
-dontwarn java.lang.management.**
