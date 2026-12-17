plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("com.chaquo.python")
}

// CI supplies one persistent keystore for every installable APK.
// Local development can still use Gradle's normal debug keystore.
val stableKeystorePath = System.getenv("PTOS_KEYSTORE_PATH")
val stableKeystorePassword = System.getenv("PTOS_KEYSTORE_PASSWORD")
val stableKeyAlias = System.getenv("PTOS_KEY_ALIAS")
val stableKeyPassword = System.getenv("PTOS_KEY_PASSWORD")
val hasStableSigning = listOf(
    stableKeystorePath,
    stableKeystorePassword,
    stableKeyAlias,
    stableKeyPassword
).all { !it.isNullOrBlank() }

android {
    namespace = "com.godwinburby.ptosandroid"
    compileSdk = 35
    defaultConfig {
        applicationId = "com.godwinburby.ptosandroid"
        minSdk = 24
        targetSdk = 35
        versionCode = 15
        versionName = "0.4.2"
        ndk { abiFilters += listOf("arm64-v8a", "x86_64") }
    }
    signingConfigs {
        if (hasStableSigning) {
            create("stable") {
                storeFile = file(stableKeystorePath!!)
                storePassword = stableKeystorePassword
                keyAlias = stableKeyAlias
                keyPassword = stableKeyPassword
            }
        }
    }
    buildTypes {
        getByName("debug") {
            if (hasStableSigning) {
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
}
