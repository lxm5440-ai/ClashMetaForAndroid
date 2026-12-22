@file:Suppress("UNUSED_VARIABLE")

import com.android.build.gradle.AppExtension
import com.android.build.gradle.BaseExtension
import java.net.URL
import java.util.*

buildscript {
    repositories {
        mavenCentral()
        google()
        maven("https://raw.githubusercontent.com/MetaCubeX/maven-backup/main/releases")
    }
    dependencies {
        classpath(libs.build.android)
        classpath(libs.build.kotlin.common)
        classpath(libs.build.kotlin.serialization)
        classpath(libs.build.ksp)
        classpath(libs.build.golang)
    }
}

subprojects {
    repositories {
        mavenCentral()
        google()
        maven("https://raw.githubusercontent.com/MetaCubeX/maven-backup/main/releases")
    }

    val isApp = name == "app"

    apply(plugin = if (isApp) "com.android.application" else "com.android.library")

    fun queryConfigProperty(key: String): Any? {
        val localProperties = Properties()
        val localPropertiesFile = rootProject.file("local.properties")
        if (localPropertiesFile.exists()) {
            localProperties.load(localPropertiesFile.inputStream())
        } else {
            return null
        }
        return localProperties.getProperty(key)
    }

    extensions.configure<BaseExtension> {
        buildFeatures.buildConfig = true
        defaultConfig {
            if (isApp) {
                val customApplicationId = queryConfigProperty("custom.application.id") as? String?
                applicationId = customApplicationId.takeIf { it?.isNotBlank() == true } ?: "com.github.metacubex.clash"
            }

            project.name.let { name ->
                namespace = if (name == "app") "com.github.kr328.clash"
                else "com.github.kr328.clash.$name"
            }

            minSdk = 21
            targetSdk = 35

            versionName = "2.11.51"
            versionCode = 211051

            resValue("string", "release_name", "v$versionName")
            resValue("integer", "release_code", "$versionCode")

            ndk {
            }

            externalNativeBuild {
                cmake {
                    abiFilters("arm64-v8a")
                }
            }

            if (!isApp) {
                consumerProguardFiles("consumer-rules.pro")
            } else {
                setProperty("archivesBaseName", "cmfa-$versionName")
            }
        }

        ndkVersion = "29.0.14206865"

        compileSdkVersion(defaultConfig.targetSdk!!)

        if (isApp) {
            packagingOptions {
                resources {
                    excludes.add("DebugProbesKt.bin")
                }
            }
        }

        productFlavors {
            flavorDimensions("feature")

            val removeSuffix = (queryConfigProperty("remove.suffix") as? String)?.toBoolean() == true

            create("alpha") {
                isDefault = true
                dimension = flavorDimensionList[0]
                if (!removeSuffix) {
                    versionNameSuffix = ".Alpha"
                }


                buildConfigField("boolean", "PREMIUM", "Boolean.parseBoolean(\"false\")")

                resValue("string", "launch_name", "@string/launch_name_alpha")
                resValue("string", "application_name", "@string/application_name_alpha")

                if (isApp && !removeSuffix) {
                    applicationIdSuffix = ".alpha"
                }
            }

            create("meta") {

                dimension = flavorDimensionList[0]
                if (!removeSuffix) {
                    versionNameSuffix = ".Meta"
                }

                buildConfigField("boolean", "PREMIUM", "Boolean.parseBoolean(\"false\")")

                resValue("string", "launch_name", "@string/launch_name_meta")
                resValue("string", "application_name", "@string/application_name_meta")

                if (isApp && !removeSuffix) {
                    applicationIdSuffix = ".meta"
                }
            }
        }

        sourceSets {
            getByName("meta") {
                java.srcDirs("src/foss/java")
            }
            getByName("alpha") {
                java.srcDirs("src/foss/java")
            }
        }

        signingConfigs {
            val debugKeystore = rootProject.file("debug.keystore")
            if (debugKeystore.exists()) {
                getByName("debug") {
                    storeFile = debugKeystore
                    storePassword = "android"
                    keyAlias = "androiddebugkey"
                    keyPassword = "android"
                }
            }

            val keystore = rootProject.file("signing.properties")
            if (keystore.exists()) {
                create("release") {
                    val prop = Properties().apply {
                        keystore.inputStream().use(this::load)
                    }

                    storeFile = rootProject.file("release.keystore")
                    storePassword = prop.getProperty("keystore.password")!!
                    keyAlias = prop.getProperty("key.alias")!!
                    keyPassword = prop.getProperty("key.password")!!
                }
            }
        }

        buildTypes {
            named("release") {
                isMinifyEnabled = isApp
                isShrinkResources = isApp
                signingConfig = signingConfigs.findByName("release") ?: signingConfigs["debug"]
                proguardFiles(
                    getDefaultProguardFile("proguard-android-optimize.txt"),
                    "proguard-rules.pro"
                )
            }
            named("debug") {
                versionNameSuffix = ".debug"
            }
        }

        buildFeatures.apply {
            dataBinding {
                isEnabled = name != "hideapi"
            }
        }

        if (isApp) {
            this as AppExtension

            splits {
                abi {
                    isEnable = true
                    isUniversalApk = false
                    reset()
                    include("arm64-v8a")
                }
            }
        }

        compileOptions {
            sourceCompatibility = JavaVersion.VERSION_21
            targetCompatibility = JavaVersion.VERSION_21
        }
    }

    // v2.11.51 cat icon: the PNGs are stored as base64 text next to each
    // module (icon-*.png.b64) and decoded into generated resources here,
    // so the exact user-supplied picture ships as launcher/in-app icon.
    val iconSpec = when (name) {
        "app" -> "icon-foreground.png.b64" to "ic_launcher_foreground_img.png"
        "design" -> "icon-clash.png.b64" to "ic_clash_img.png"
        else -> null
    }
    if (iconSpec != null) {
        val iconGenDir = File(buildDir, "generated/iconRes")
        val decodeIcon = tasks.register("decodeCatIcon") {
            val src = file(iconSpec.first)
            val dst = File(iconGenDir, "drawable-nodpi/${iconSpec.second}")
            inputs.file(src)
            outputs.file(dst)
            doLast {
                dst.parentFile.mkdirs()
                dst.writeBytes(Base64.getMimeDecoder().decode(src.readText()))
            }
        }
        extensions.configure<BaseExtension> {
            sourceSets.getByName("main") {
                res.srcDir(iconGenDir)
            }
        }
        tasks.matching { it.name.contains("merge") && it.name.contains("Resource") }
            .configureEach { dependsOn(decodeIcon) }
    }
}

task("clean", type = Delete::class) {
    delete(rootProject.buildDir)
}

tasks.wrapper {
    distributionType = Wrapper.DistributionType.ALL

    doLast {
        val sha256 = URL("$distributionUrl.sha256").openStream()
            .use { it.reader().readText().trim() }

        file("gradle/wrapper/gradle-wrapper.properties")
            .appendText("distributionSha256Sum=$sha256")
    }
}
// Surface build failure reason as a GitHub annotation (logs need admin rights).
gradle.buildFinished {
    val f = failure
    if (f != null) {
        var e: Throwable? = f
        val sb = StringBuilder()
        while (e != null) {
            sb.append(e.message ?: e.javaClass.name).append(" | ")
            e = e.cause
        }
        println("::error::BUILDFAIL " + sb.toString().replace("\n", " ").take(1500))
    }
}

// Capture Kotlin compiler error lines into a GitHub annotation (CI logs need admin).
val kotlinErrors = mutableListOf<String>()
try {
    val logging = (gradle as org.gradle.api.internal.GradleInternal).services
        .get(org.gradle.internal.logging.LoggingManagerInternal::class.java)
    logging.addOutputEventListener(object : org.gradle.internal.logging.events.OutputEventListener {
        override fun onOutput(event: org.gradle.internal.logging.events.OutputEvent) {
            val m = event.toString()
            if (m.contains("e: ") && kotlinErrors.size < 20) kotlinErrors.add(m.replace("\n", " ").take(400))
        }
    })
} catch (e: Exception) {
    println("::warning::log capture unavailable: " + e.message)
}
gradle.buildFinished {
    if (failure != null && kotlinErrors.isNotEmpty()) {
        println("::error::KOTLINERRORS " + kotlinErrors.joinToString(" | ").take(3500))
    }
}
