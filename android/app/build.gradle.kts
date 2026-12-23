plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

// Release signing comes from the environment (GitHub Actions decodes the
// keystore from a secret and exports these). With no keystore present the
// release build is signed with the debug key instead, so a build never
// fails just because the secrets are missing - it is only less upgradeable.
val releaseKeystore: String? = System.getenv("VIDGRAB_KEYSTORE_FILE")
val releaseStorePass: String? = System.getenv("VIDGRAB_KEYSTORE_PASSWORD")
val releaseAlias: String? = System.getenv("VIDGRAB_KEY_ALIAS")
val releaseKeyPass: String? = System.getenv("VIDGRAB_KEY_PASSWORD")
val hasReleaseKey = releaseKeystore != null && releaseStorePass != null &&
    releaseAlias != null && releaseKeyPass != null

android {
    namespace = "com.vidgrab.app"
    compileSdk = 34
    buildToolsVersion = "34.0.0"

    defaultConfig {
        applicationId = "com.vidgrab.app"
        minSdk = 29
        targetSdk = 34
        // Bumped per release; a tag build passes -PvidgrabVersionCode=11.
        val code = (project.findProperty("vidgrabVersionCode") as String?)
            ?.toIntOrNull() ?: 10651
        versionCode = code
        // A tag build (GitHub Actions) passes -PvidgrabVersionName=v11. The default is derived from the code instead of
        // being typed again: the two were bumped by hand and drifted, and a build shipped labelled with the previous
        // version, which also meant its What's new entry could never match.
        versionName = (project.findProperty("vidgrabVersionName") as String?)
            ?.removePrefix("v")
            // 1.6.x uses 10600 + x: 10636 is 1.6.36, not 1.6.636.
            ?: if (code in 10600..10699) "1.6." + (code - 10600) + "-test" else "1.6.51-test"
        // SHA-256 of the release signing certificate (colon or plain hex; several allowed, comma-separated).
        // Release CI passes -PvidgrabCertSha256=... With it empty (local and debug builds) the startup
        // certificate check is off, so nothing can lock a normal build out.
        val certSha = ((project.findProperty("vidgrabCertSha256") as String?) ?: "")
            .replace(":", "").replace(" ", "").lowercase()
        resValue("string", "release_cert_sha256", certSha)
    }

    // Per-architecture APKs so phones download a small APK instead of the
    // universal one (the engine bundles Python + ffmpeg native code).
    splits {
        abi {
            isEnable = true
            reset()
            // CI ships phone builds only: -PvidgrabAbis=arm64-v8a,armeabi-v7a
            val abis = (project.findProperty("vidgrabAbis") as String?)
                ?.split(",")?.map { it.trim() }?.filter { it.isNotEmpty() }
                ?: listOf("arm64-v8a", "armeabi-v7a", "x86_64")
            include(*abis.toTypedArray())
            // The universal APK is ~240 MB and is only needed for odd
            // devices; CI passes -PvidgrabUniversal=false to skip it and
            // keep packaging inside a normal runner's memory.
            isUniversalApk = (project.findProperty("vidgrabUniversal") as String?) != "false"
        }
    }

    // youtubedl-android ships its native libs compressed (lib*.zip.so) and
    // needs them extracted at install time (with extractNativeLibs=true).
    packaging {
        jniLibs.useLegacyPackaging = true
        resources {
            // Bouncy Castle jars are signed and multi-release: drop the
            // colliding signature/metadata files (they are not needed at
            // runtime on Android, which never verifies JAR signatures).
            excludes += setOf(
                "META-INF/versions/9/OSGI-INF/MANIFEST.MF",
                "META-INF/*.SF",
                "META-INF/*.RSA",
                "META-INF/*.DSA",
                "META-INF/INDEX.LIST"
            )
            // All three Bouncy Castle jars carry the same license text;
            // keep one copy inside the APK instead of dropping them all.
            pickFirsts += setOf("META-INF/LICENSE.md", "META-INF/NOTICE.md")
        }
    }

    testOptions {
        unitTests.isIncludeAndroidResources = true
        unitTests.isReturnDefaultValues = true
        unitTests.all { it.maxHeapSize = "700m"; it.maxParallelForks = 1; it.forkEvery = 1 }
    }

    // AGP signs v2-only when minSdk >= 24. Some OEM package installers and
    // third-party "APK installer" apps reject v2-only files with "There was
    // a problem parsing the package", so sign with v1 + v2 + v3 always.
    signingConfigs {
        getByName("debug") {
            enableV1Signing = true
            enableV2Signing = true
            enableV3Signing = true
        }
        if (hasReleaseKey) {
            create("releaseKey") {
                storeFile = file(releaseKeystore!!)
                storePassword = releaseStorePass
                keyAlias = releaseAlias
                keyPassword = releaseKeyPass
                enableV1Signing = true
                enableV2Signing = true
                enableV3Signing = true
            }
        }
    }

    buildTypes {
        release {
            // R8 shrink + rename (release only; debug builds stay unshrunk). Rules: proguard-rules.pro.
            // Turned off because the release build aborted inside WebRTC's JNI_OnLoad (java_class == null) while the
            // unshrunk debug build of the same commit ran the transfer. Keeping the class names and dropping the
            // optimizer did not stop it, so the shrinker itself is next. Re-enable once a run proves the transfer with
            // the shrinker on; the cost of this is APK size, which is measured on every run.
            isMinifyEnabled = false
            isShrinkResources = false
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
            // Signed with the project key when the secrets exist. Without them a local build still produces an
            // installable debug-signed APK, but a build that is going to be published must not: a debug-signed APK
            // installs over the real one as an update for anyone holding the debug key, which is public. CI passes
            // -PvidgrabRequireReleaseKey=true, so a missing secret stops the build instead of shipping one.
            signingConfig = if (hasReleaseKey) {
                signingConfigs.getByName("releaseKey")
            } else {
                if ((project.findProperty("vidgrabRequireReleaseKey") as String?)?.toBoolean() == true) {
                    throw GradleException(
                        "Release signing key missing: this build was asked for a release-signed APK " +
                        "(vidgrabRequireReleaseKey=true) but no keystore was provided. Refusing to fall back to the " +
                        "debug key, because such an APK installs over the real app as an update.")
                }
                signingConfigs.getByName("debug")
            }
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions {
        jvmTarget = "17"
    }
}

dependencies {
    implementation("androidx.core:core-ktx:1.12.0")
    implementation("androidx.appcompat:appcompat:1.6.1")
    implementation("androidx.biometric:biometric:1.1.0")
    implementation("com.google.android.material:material:1.11.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.7.3")

    // Download engine: yt-dlp + ffmpeg packaged for Android (GPL-3.0).
    // JunkFood02's maintained fork on Maven Central (used by Seal and YTDLnis):
    // bundles Python 3.12 + ffmpeg 7.1.1 + QuickJS, so yt-dlp can stay current.
    implementation("io.github.junkfood02.youtubedl-android:library:0.18.1")
    implementation("io.github.junkfood02.youtubedl-android:ffmpeg:0.18.1")

    // Embedded HTTP server for the file-sharing feature (BSD-3-Clause).
    // In-app player (Apache-2.0).
    implementation("androidx.media3:media3-exoplayer:1.3.1")
    implementation("androidx.media3:media3-ui:1.3.1")
    implementation("androidx.media:media:1.7.0")

    implementation("org.nanohttpd:nanohttpd:2.3.1")

    // Nearby Connections (Bluetooth discovery + Wi-Fi Direct/hotspot data).
    // Google Play services library; the transport itself is free and needs
    // no server. The same-Wi-Fi path does not depend on it.
    implementation("com.google.android.gms:play-services-nearby:19.3.0")

    // On-device translation of saved captions (Google ML Kit, free). The language data (about 30 MB each)
    // is downloaded once; translating then works offline.
    implementation("com.google.mlkit:translate:17.0.3")

    // QR code generation for the sharing link (Apache-2.0).
    implementation("com.google.zxing:core:3.5.4")

    // Self-signed device identity certificates for the direct-transfer
    // TLS server (Bouncy Castle License, MIT-style). javax.net.ssl handles
    // TLS itself; BC is only used to BUILD the X.509 certificate, which the
    // platform has no API for. Versions verified against repo1.maven.org.
    implementation("org.bouncycastle:bcprov-jdk18on:1.87")
    implementation("org.bouncycastle:bcpkix-jdk18on:1.87")

    // WebRTC for sharing over the internet: the DataChannel carries the file, DTLS-encrypted end to end, and the same
    // library uses the STUN and TURN servers the app reads from settings. Apache-2.0. This is the SDK that is published
    // and maintained; org.webrtc:google-webrtc stopped at 1.0.32006. Adds about 10-15 MB per ABI to the APK.
    implementation("io.github.webrtc-sdk:android:150.7871.10")
}

dependencies {
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.robolectric:robolectric:4.14.1")
    testImplementation("androidx.test:core:1.6.1")
    testImplementation("org.json:json:20231013")
}
