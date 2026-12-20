# R8 is on for release builds. These rules keep what is reached by name at run time.
# Keep line numbers so a crash report can still be read.
-keepattributes SourceFile,LineNumberTable,Signature,*Annotation*,InnerClasses,EnclosingMethod
-renamesourcefileattribute SourceFile

# Download engine (yt-dlp + ffmpeg wrapper): reads JSON into its own classes and starts native code by name.
-keep class com.yausername.** { *; }
# youtubedl-common's ZipUtils unzips the bundled Python through Apache Commons
# Compress, whose ArchiveStreamFactory registers archiver classes reflectively
# and checks they are concrete. Without this keep, R8 shrinks/renames those
# classes and init dies at startup with "class x8.a is not a concrete class"
# (NoClassDefFoundError in ZipUtils.unzip, seen on 1.6.17-twin).
-keep class org.apache.commons.compress.** { *; }
-keep class org.apache.commons.io.** { *; }
-keep class org.apache.commons.lang3.** { *; }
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
