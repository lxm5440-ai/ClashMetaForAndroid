import java.net.HttpURLConnection
import java.net.URL
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption

plugins {
    kotlin("android")
    kotlin("kapt")
    id("com.android.application")
}

dependencies {
    compileOnly(project(":hideapi"))

    implementation(project(":core"))
    implementation(project(":service"))
    implementation(project(":design"))
    implementation(project(":common"))

    implementation(libs.kotlin.coroutine)
    implementation(libs.androidx.core)
    implementation(libs.androidx.activity)
    implementation(libs.androidx.fragment)
    implementation(libs.androidx.appcompat)
    implementation(libs.androidx.coordinator)
    implementation(libs.androidx.recyclerview)
    implementation(libs.google.material)
    implementation(libs.quickie.bundled)
    implementation(libs.androidx.activity.ktx)
    implementation(libs.androidx.webkit)
}

tasks.getByName("clean", type = Delete::class) {
    delete(file("release"))
}

val geoFilesDownloadDir = "src/main/assets"

tasks.register("downloadGeoFiles") {
    val geoFilesUrls = mapOf(
        "https://github.com/MetaCubeX/meta-rules-dat/releases/download/latest/geoip.metadb" to "geoip.metadb",
        "https://github.com/MetaCubeX/meta-rules-dat/releases/download/latest/geosite.dat" to "geosite.dat",
        // "https://github.com/MetaCubeX/meta-rules-dat/releases/download/latest/country.mmdb" to "country.mmdb",
        "https://github.com/MetaCubeX/meta-rules-dat/releases/download/latest/GeoLite2-ASN.mmdb" to "ASN.mmdb",
        "https://github.com/MetaCubeX/meta-rules-dat/releases/download/latest/BundleMRS.7z" to "BundleMRS.7z",
    )

    doLast {
        geoFilesUrls.forEach { (downloadUrl, outputFileName) ->
            val outputPath = file("$geoFilesDownloadDir/$outputFileName")
            outputPath.parentFile.mkdirs()
            val tempPath = outputPath.resolveSibling("${outputPath.name}.download")
            var downloaded = false
            var lastError: Exception? = null

            for (attempt in 1..3) {
                var connection: HttpURLConnection? = null
                try {
                    connection = URL(downloadUrl).openConnection() as HttpURLConnection
                    connection.connectTimeout = 15_000
                    connection.readTimeout = 60_000
                    connection.instanceFollowRedirects = true
                    connection.connect()

                    val responseCode = connection.responseCode
                    check(responseCode in 200..299) {
                        "HTTP $responseCode while downloading $outputFileName"
                    }

                    val expectedLength = connection.contentLengthLong
                    val downloadedLength = connection.inputStream.use { input ->
                        tempPath.outputStream().use { output -> input.copyTo(output) }
                    }
                    check(downloadedLength > 0L) {
                        "Downloaded file is empty: $outputFileName"
                    }
                    check(expectedLength <= 0L || downloadedLength == expectedLength) {
                        "Incomplete download for $outputFileName: $downloadedLength/$expectedLength bytes"
                    }

                    try {
                        Files.move(
                            tempPath.toPath(),
                            outputPath.toPath(),
                            StandardCopyOption.REPLACE_EXISTING,
                            StandardCopyOption.ATOMIC_MOVE
                        )
                    } catch (_: AtomicMoveNotSupportedException) {
                        Files.move(
                            tempPath.toPath(),
                            outputPath.toPath(),
                            StandardCopyOption.REPLACE_EXISTING
                        )
                    }

                    println("$outputFileName downloaded successfully")
                    downloaded = true
                    break
                } catch (e: Exception) {
                    lastError = e
                    tempPath.delete()
                    if (attempt < 3) {
                        logger.warn("Download of $outputFileName failed (attempt $attempt/3): ${e.message}; retrying")
                        Thread.sleep(1_000L * attempt)
                    }
                } finally {
                    connection?.disconnect()
                }
            }

            check(downloaded) {
                "Failed to download $outputFileName after 3 attempts: ${lastError?.message}"
            }
        }
    }
}

afterEvaluate {
    val downloadGeoFilesTask = tasks["downloadGeoFiles"]

    tasks.forEach {
        if (it.name.startsWith("assemble")) {
            it.dependsOn(downloadGeoFilesTask)
        }
    }
}

tasks.getByName("clean", type = Delete::class) {
    delete(file(geoFilesDownloadDir))
}
