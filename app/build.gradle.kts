plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("com.chaquo.python")
}

android {
    namespace = "com.godwinburby.ptosandroid"
    compileSdk = 35
    defaultConfig {
        applicationId = "com.godwinburby.ptosandroid"
        minSdk = 30
        targetSdk = 35
        versionCode = providers.gradleProperty("ptosVersionCode").orElse("17").get().toInt()
        versionName = providers.gradleProperty("ptosVersionName").orElse("0.4.4").get()
        ndk { abiFilters += listOf("arm64-v8a", "x86_64") }
    }
    signingConfigs {
        val stablePath = System.getenv("PTOS_KEYSTORE_PATH")
        val stableStorePassword = System.getenv("PTOS_KEYSTORE_PASSWORD")
        val stableAlias = System.getenv("PTOS_KEY_ALIAS")
        val stableKeyPassword = System.getenv("PTOS_KEY_PASSWORD")
        if (listOf(stablePath, stableStorePassword, stableAlias, stableKeyPassword).all { !it.isNullOrBlank() }) {
            create("stable") {
                storeFile = file(stablePath!!)
                storePassword = stableStorePassword
                keyAlias = stableAlias
                keyPassword = stableKeyPassword
            }
        }
    }
    buildTypes {
        getByName("debug") {
            if (System.getenv("PTOS_KEYSTORE_PATH").isNullOrBlank().not() &&
                System.getenv("PTOS_KEYSTORE_PASSWORD").isNullOrBlank().not() &&
                System.getenv("PTOS_KEY_ALIAS").isNullOrBlank().not() &&
                System.getenv("PTOS_KEY_PASSWORD").isNullOrBlank().not()) {
                signingConfig = signingConfigs.getByName("stable")
            }
        }
        getByName("release") {
            // Keep release behaviour conservative until real-device testing justifies shrinking.
            isMinifyEnabled = false
            isShrinkResources = false
            if (signingConfigs.findByName("stable") != null) {
                signingConfig = signingConfigs.getByName("stable")
            }
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}
kotlin {
    compilerOptions { jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17) }
}
chaquopy {
    defaultConfig {
        version = "3.13"
        pip {
            install("flask>=3.0,<4")
            install("tomli-w>=1.0,<2")
        }
    }
}

// Stage the pinned PTOS source and web assets; the original repository is untouched.
val stagePtOSRuntime by tasks.registering(Copy::class) {
    from(rootProject.file("vendor/ptos")) {
        include("ptos.py", "ptos_service.py", "ptos_todo.py", "ptos_widgets.py", "ptos_web.py")
        include("starters/**", "web_templates/**", "web_static/**")
    }
    into(layout.projectDirectory.dir("src/main/python/ptos_runtime"))
}
tasks.named("preBuild") { dependsOn(stagePtOSRuntime) }

// Chaquopy merges Python sources in a separate task; it must wait for staging.
tasks.matching { it.name.endsWith("PythonSources") }.configureEach {
    dependsOn(stagePtOSRuntime)
}

dependencies {
    implementation("androidx.documentfile:documentfile:1.0.1")
    implementation("androidx.work:work-runtime-ktx:2.10.1")
}
