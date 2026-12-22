plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

val ksFile = file(System.getenv("KEYSTORE_PATH") ?: "release.keystore")
val ksPassword = System.getenv("KEYSTORE_PASSWORD") ?: ""
val ksAlias = System.getenv("KEY_ALIAS") ?: ""
val ksKeyPassword = System.getenv("KEY_PASSWORD") ?: ""
val hasKeystore = ksFile.exists()

android {
    namespace = "com.mdkdw1.splayer"
    compileSdk = 34
    ndkVersion = "26.1.10909125"

    defaultConfig {
        applicationId = "com.mdkdw1.splayer"
        minSdk = 24
        targetSdk = 34
        versionCode = 28
        versionName = "0.9.10"

        // Groq API 키 (GitHub Secret 에서 주입)
        buildConfigField(
            "String",
            "GROQ_API_KEY",
            "\"${System.getenv("GROQ_API_KEY") ?: ""}\""
        )

        // NICT TexTra API 키 (GitHub Secret 에서 주입)
        buildConfigField(
            "String",
            "TEXTA_CLIENT_ID",
            "\"${System.getenv("TEXTA_CLIENT_ID") ?: ""}\""
        )
        buildConfigField(
            "String",
            "TEXTA_CLIENT_SECRET",
            "\"${System.getenv("TEXTA_CLIENT_SECRET") ?: ""}\""
        )

        ndk {
            abiFilters += listOf("arm64-v8a", "armeabi-v7a")
        }

        externalNativeBuild {
            cmake {
                cppFlags += listOf("-O3", "-DNDEBUG")
                arguments += listOf(
                    "-DWHISPER_BUILD_TESTS=OFF",
                    "-DWHISPER_BUILD_EXAMPLES=OFF",
                    "-DWHISPER_BUILD_SERVER=OFF",
                    "-DGGML_OPENMP=OFF",
                    "-DANDROID_STL=c++_shared"
                )
            }
        }
    }

    signingConfigs {
        if (hasKeystore) {
            create("release") {
                storeFile = ksFile
                storePassword = ksPassword
                storeType = "PKCS12"
                keyAlias = ksAlias
                keyPassword = ksKeyPassword
            }
        }
    }

    buildTypes {
        debug { if (hasKeystore) signingConfig = signingConfigs.getByName("release") }
        release {
            isMinifyEnabled = false
            if (hasKeystore) signingConfig = signingConfigs.getByName("release")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }

    buildFeatures {
        compose = true
        buildConfig = true
    }
    composeOptions { kotlinCompilerExtensionVersion = "1.5.14" }

    externalNativeBuild {
        cmake {
            path = file("src/main/cpp/CMakeLists.txt")
            version = "3.22.1"
        }
    }

    packaging {
        resources.excludes += "/META-INF/{AL2.0,LGPL2.1}"
        resources.excludes += "META-INF/DEPENDENCIES"
        resources.excludes += "META-INF/LICENSE*"
        resources.excludes += "META-INF/NOTICE*"
        jniLibs.useLegacyPackaging = true
        // v0.9.5: sherpa-onnx AAR 은 x86/x86_64 도 포함하지만, 현재 abiFilters(arm64-v8a, armeabi-v7a)와
        // 맞춰 APK 에는 두 ARM ABI 만 패키징한다(APK 용량 절감).
        jniLibs.excludes += listOf("lib/x86/**", "lib/x86_64/**")
    }

    testOptions {
        unitTests.isReturnDefaultValues = true
        // 테스트 실행 JVM 도 스레드/메모리를 적게 쓰도록 제한(CI·저메모리 로컬 환경 모두 안정)
        unitTests.all { test ->
            test.maxParallelForks = 1
            test.jvmArgs("-XX:ActiveProcessorCount=1", "-XX:+UseSerialGC", "-Xmx768m", "-XX:MaxMetaspaceSize=320m")
        }
    }
}

dependencies {
    val composeBom = platform("androidx.compose:compose-bom:2024.06.00")
    implementation(composeBom)
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")

    implementation("androidx.activity:activity-compose:1.9.0")
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.documentfile:documentfile:1.0.1")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.8.0")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.8.0")

    implementation("androidx.media3:media3-exoplayer:1.3.1")
    implementation("androidx.media3:media3-exoplayer-hls:1.3.1")
    // v0.9.2: DASH(.mpd) 매니페스트 재생 지원 — DefaultMediaSourceFactory 가 리플렉션으로 DashMediaSource.Factory 를 찾는다.
    implementation("androidx.media3:media3-exoplayer-dash:1.3.1")
    implementation("androidx.media3:media3-ui:1.3.1")
    implementation("androidx.media3:media3-common:1.3.1")

    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.8.1")
    implementation("com.squareup.okhttp3:okhttp:4.12.0")

    // v0.9.10: WorkManager — SenseVoice 모델 다운로드를 앱 백그라운드/네트워크 끊김에도 지속
    // (CoroutineWorker + NetworkType.CONNECTED 제약 + Exponential Backoff + 고유 작업 KEEP)
    implementation("androidx.work:work-runtime-ktx:2.9.1")

    // v0.9.5: sherpa-onnx (SenseVoice 오프라인 STT + Silero VAD) — k2-fsa/sherpa-onnx v2.0.4 공식 Android AAR (JitPack)
    implementation("com.github.k2-fsa.sherpa-onnx:sherpa-onnx:v2.0.4")
    // v0.9.5: SenseVoice tar.bz2(BZip2+Tar) 스트리밍 압축 해제
    implementation("org.apache.commons:commons-compress:1.27.1")

    // v0.9.9: ML Kit 온디바이스 번역 — 하이브리드 로컬 1차 표시용 (test02 와 동일 버전)
    implementation("com.google.mlkit:translate:17.0.3")

    // NewPipe Extractor
    implementation("com.github.TeamNewPipe:NewPipeExtractor:v0.26.5")

    debugImplementation("androidx.compose.ui:ui-tooling")

    testImplementation("junit:junit:4.13.2")
}
