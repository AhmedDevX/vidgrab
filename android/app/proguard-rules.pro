# R8 is on for release builds. These rules keep what is reached by name at run time.
# Keep line numbers so a crash report can still be read.
-keepattributes SourceFile,LineNumberTable,Signature,*Annotation*,InnerClasses,EnclosingMethod
-renamesourcefileattribute SourceFile

# Download engine (yt-dlp + ffmpeg wrapper): reads JSON into its own classes and starts native code by name.
-keep class com.yausername.** { *; }
# The zip library the engine unpacks its Python with (Apache Commons Compress, reached from ZipUtils). R8 was allowed
# to rename and merge it because only a -dontwarn covered it, and the merged class came out "not a concrete class", so
# the first unpack on a fresh install threw NoClassDefFoundError inside YoutubeDL.init and killed the process 1.8 s
# after the first frame. Kept whole: the unpack is the first thing a new install does.
-keep class org.apache.commons.compress.** { *; }
-dontwarn org.apache.commons.compress.**
-keep class org.apache.commons.io.** { *; }
-dontwarn org.apache.commons.io.**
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

# WebRTC loads its native library and then looks its own Java classes up by name from C++ (JNI_OnLoad calls
# GetStaticMethodID on org.webrtc.*). Renaming or removing those classes makes that lookup return null and the process
# aborts with "JNI DETECTED ERROR IN APPLICATION: java_class == null". The whole package therefore keeps its names.
-keep class org.webrtc.** { *; }
-keepclassmembers class org.webrtc.** { *; }
-dontwarn org.webrtc.**

# Keeping the names was not enough: the release build still aborted inside JNI_OnLoad with java_class == null, while the
# unshrunk debug build of the same commit did not. That points at the optimizer's class merging rather than at renaming, so
# the release build runs without optimization until the transfer works with it back on.
-dontoptimize
