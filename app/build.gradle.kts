plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    signingConfigs {
        getByName("debug") {
            storeFile = file("debug.keystore")
            storePassword = "android"
            keyAlias = "androiddebugkey"
            keyPassword = "android"
        }
        create("release") {
            // Ключ приходит только из CI (GitHub Secrets). Локальная сборка без
            // секретов не падает: конфиг остаётся пустым, а release подписывается debug-ключом.
            val ksPath = System.getenv("RELEASE_KEYSTORE_PATH")
            val ksStorePass = System.getenv("RELEASE_STORE_PASSWORD")
            val ksAlias = System.getenv("RELEASE_KEY_ALIAS")
            val ksKeyPass = System.getenv("RELEASE_KEY_PASSWORD")
            if (!ksPath.isNullOrBlank() &&
                !ksStorePass.isNullOrBlank() &&
                !ksAlias.isNullOrBlank() &&
                !ksKeyPass.isNullOrBlank() &&
                file(ksPath).exists()
            ) {
                storeFile = file(ksPath)
                storePassword = ksStorePass
                keyAlias = ksAlias
                keyPassword = ksKeyPass
            }
        }
    }

    namespace = "com.example.googleautotunnel"
    compileSdk = 34

    defaultConfig {
        applicationId = "com.example.googleautotunnel"
        minSdk = 26
        targetSdk = 34
        versionCode = (System.getenv("GITHUB_RUN_NUMBER")?.toIntOrNull() ?: 1)
        versionName = "1.0.${System.getenv("GITHUB_RUN_NUMBER") ?: "1"}"
        // libbox.aar собран gomobile только под android/arm64: другие ABI
        // тянули бы пустые jniLibs и ломали загрузку нативного кода.
        ndk {
            abiFilters += "arm64-v8a"
        }
    }

    buildTypes {
        release {
            // R8 вырезает неиспользуемый код и ресурсы; правила для JNI/рефлексии
            // libbox лежат в proguard-rules.pro.
            isMinifyEnabled = true
            isShrinkResources = true
            val releaseSigning = signingConfigs.getByName("release")
            signingConfig = if (releaseSigning.storeFile != null) {
                releaseSigning
            } else {
                signingConfigs.getByName("debug")
            }
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
    }

    buildFeatures {
        viewBinding = true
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
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.appcompat:appcompat:1.7.0")
    // enableEdgeToEdge() живёт в androidx.activity: через appcompat:1.7.0 приходит
    // старая activity без него, поэтому версия зафиксирована явно.
    implementation("androidx.activity:activity-ktx:1.9.2")
    implementation("com.google.android.material:material:1.12.0")
    // Экраны приложения — три вкладки BottomNavigationView вместо одной длинной ленты.
    // fragment-ktx даёт supportFragmentManager.commit { } и viewLifecycleOwner.lifecycleScope.
    implementation("androidx.fragment:fragment-ktx:1.8.2")
    // Список серверов — RecyclerView + ListAdapter/DiffUtil: 80 строк больше не пересоздаются.
    implementation("androidx.recyclerview:recyclerview:1.3.2")
    // Pull-to-Refresh списка серверов: свайп вниз запускает пинги всех узлов.
    implementation("androidx.swiperefreshlayout:swiperefreshlayout:1.1.0")
    // Живое состояние туннеля (TunnelState): плитка/виджет/ярлык Gemini подписаны на StateFlow,
    // а не опрашивают флаги сервиса по таймеру. lifecycle-runtime-ktx даёт lifecycleScope.
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.8.1")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.4")
    // Автоматически подключит libbox.aar, если положишь его в app/libs/
    implementation(fileTree(mapOf("dir" to "libs", "include" to listOf("*.aar", "*.jar"))))

    // JVM-тесты парсера подписок: настоящий org.json вместо заглушек android.jar
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20231013")
}
