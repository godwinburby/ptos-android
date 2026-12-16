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
        minSdk = 24
        targetSdk = 35
        versionCode = 14
        versionName = "0.4.1"
        ndk { abiFilters += listOf("arm64-v8a", "x86_64") }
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
