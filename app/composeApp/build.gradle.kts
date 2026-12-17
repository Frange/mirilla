import org.jetbrains.compose.desktop.application.dsl.TargetFormat
import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    kotlin("multiplatform")
    id("org.jetbrains.kotlin.plugin.compose")
    id("org.jetbrains.compose")
    id("com.android.application")
}

// Firebase (avisos push): el fichero google-services.json es de cada instalación y no está en el repositorio
if (file("google-services.json").exists()) apply(plugin = "com.google.gms.google-services")

// Única fuente de la versión: la usan el APK, la app de Mac y la pantalla
val appVersion = "1.10.13"

val generateVersion by tasks.registering {
    val out = layout.buildDirectory.dir("generated/version")
    inputs.property("version", appVersion)
    outputs.dir(out)
    doLast {
        out.get().file("app/mirilla/Version.kt").asFile.apply {
            parentFile.mkdirs()
            writeText("package app.mirilla\n\nconst val APP_VERSION = \"${inputs.properties["version"]}\"\n")
        }
    }
}

kotlin {
    androidTarget {
        compilerOptions { jvmTarget.set(JvmTarget.JVM_17) }
    }
    jvm("desktop") {
        compilerOptions { jvmTarget.set(JvmTarget.JVM_17) }
    }

    sourceSets {
        commonMain.configure { kotlin.srcDir(generateVersion) }
        commonMain.dependencies {
            implementation(compose.materialIconsExtended)
            implementation(compose.runtime)
            implementation(compose.foundation)
            implementation(compose.material3)
            implementation(compose.ui)
            implementation("com.russhwolf:multiplatform-settings-no-arg:1.3.0")
            implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.7.3")
        }
        // Código de red y cifrado común a Android y escritorio (ambos son JVM)
        val jvmShared by creating { dependsOn(commonMain.get()) }
        androidMain.get().dependsOn(jvmShared)
        androidMain.dependencies {
            implementation("androidx.activity:activity-compose:1.9.3")
            implementation("androidx.media3:media3-exoplayer:1.5.1")
            implementation("androidx.media3:media3-exoplayer-rtsp:1.5.1")
            implementation("androidx.media3:media3-ui:1.5.1")
            implementation("com.google.firebase:firebase-messaging:24.1.0")
            implementation("com.wireguard.android:tunnel:1.0.20230706")
        }
        val desktopMain by getting {
            dependsOn(jvmShared)
            dependencies {
                implementation(compose.desktop.currentOs)
                implementation("org.jetbrains.kotlinx:kotlinx-coroutines-swing:1.9.0")
                implementation("uk.co.caprica:vlcj:4.8.3")
            }
        }
    }
}

android {
    namespace = "app.mirilla"
    compileSdk = 35
    defaultConfig {
        applicationId = "app.mirilla"
        minSdk = 26
        targetSdk = 35
        versionCode = 65
        versionName = appVersion
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}

compose.desktop {
    application {
        mainClass = "app.mirilla.MainKt"
        nativeDistributions {
            targetFormats(TargetFormat.Dmg, TargetFormat.Msi)
            packageName = "Mirilla"
            packageVersion = appVersion
            // las preferencias (java.prefs) y vlcj necesitan módulos que jlink no detecta solo
            includeAllModules = true
            windows {
                iconFile.set(project.file("icons/mirilla.ico"))
                menu = true
                shortcut = true
                perUserInstall = true // se instala sin permisos de administrador
                // fijo: así una versión nueva sustituye a la anterior
                upgradeUuid = "6f1c9a52-3d0e-4b7a-9c55-2a8e4d1b7f30"
            }
            macOS {
                bundleID = "app.mirilla"
                iconFile.set(project.file("icons/mirilla.icns"))
                infoPlist {
                    extraKeysRawXml = """
                        <key>NSLocalNetworkUsageDescription</key>
                        <string>Mirilla se conecta a la cámara de tu red local para mostrar el vídeo.</string>
                    """
                }
            }
        }
    }
}
