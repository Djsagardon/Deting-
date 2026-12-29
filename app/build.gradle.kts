import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.google.services)
    alias(libs.plugins.google.devtools.ksp)
}

val versionPropsFile = rootProject.file("version.properties")
if (!versionPropsFile.exists()) {
    throw GradleException("Missing version.properties at project root: ${versionPropsFile.absolutePath}")
}
val versionProps = Properties().apply {
    versionPropsFile.inputStream().use { load(it) }
}
val appVersionCode = versionProps.getProperty("VERSION_CODE")?.trim()?.toIntOrNull()
    ?: throw GradleException("Invalid or missing VERSION_CODE in version.properties")
val appVersionName = versionProps.getProperty("VERSION_NAME")?.trim()
    ?: throw GradleException("Invalid or missing VERSION_NAME in version.properties")
if (appVersionCode <= 0) {
    throw GradleException("VERSION_CODE in version.properties must be a positive integer (found $appVersionCode)")
}
if (!Regex("""^\d+\.\d+\.\d+$""").matches(appVersionName)) {
    throw GradleException("VERSION_NAME in version.properties must follow MAJOR.MINOR.PATCH (found '$appVersionName')")
}

android {
    namespace = "com.example"
    compileSdk = 36

    defaultConfig {
        applicationId = "com.dating.bondly.app"
        minSdk = 24
        targetSdk = 36
        versionCode = appVersionCode
        versionName = appVersionName

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"

        fun sanitizeImgbbKey(raw: String?): String? {
            if (raw == null) return null
            var v = raw.trim().replace("\r", "").replace("\n", "")
            while (v.length >= 2 && ((v.startsWith("\"") && v.endsWith("\"")) || (v.startsWith("'") && v.endsWith("'")))) {
                v = v.substring(1, v.length - 1).trim()
            }
            return v.takeIf { it.isNotBlank() && it != "PLACEHOLDER" }
        }

        val (imgbbKey, imgbbSource) = run {
            val propKeys = listOf("imgbbApiKey", "IMGBB_API_KEY", "imgbb_api_key", "imgbbKey")
            for (k in propKeys) {
                val p = sanitizeImgbbKey(project.findProperty(k) as? String)
                if (p != null) return@run p to "gradle property"
            }
            val envKeys = listOf("IMGBB_API_KEY", "imgbbApiKey", "imgbb_api_key", "IMGBB_KEY")
            for (k in envKeys) {
                val e = sanitizeImgbbKey(System.getenv(k))
                if (e != null) return@run e to "environment/secret"
            }
            val sysKeys = listOf("IMGBB_API_KEY", "imgbbApiKey")
            for (k in sysKeys) {
                val s = sanitizeImgbbKey(System.getProperty(k))
                if (s != null) return@run s to "system property"
            }
            val envFiles = listOf(rootProject.file(".env"), rootProject.file(".env.local"), file(".env"))
            for (f in envFiles) {
                if (f.exists()) {
                    val found = f.readLines().firstNotNullOfOrNull { line ->
                        val trimmed = line.trim()
                        if (trimmed.startsWith("IMGBB_API_KEY=") || trimmed.startsWith("imgbb_api_key=") || trimmed.startsWith("IMGBB_KEY=")) {
                            sanitizeImgbbKey(trimmed.substringAfter("="))
                        } else null
                    }
                    if (found != null) return@run found to ".env file"
                }
            }
            "" to "none"
        }
        val escapedImgbbKey = imgbbKey.replace("\\", "\\\\").replace("\"", "\\\"")
        if (imgbbKey.isNotEmpty()) {
            logger.lifecycle("ImgBB config [IMGBB_API_KEY]: configured from $imgbbSource (value hidden).")
        } else {
            logger.warn("ImgBB config [IMGBB_API_KEY]: not set in this build environment.")
        }
        buildConfigField("String", "IMGBB_API_KEY", "\"$escapedImgbbKey\"")

        fun readDotEnv(keys: List<String>): String? {
            val envFiles = listOf(rootProject.file(".env"), rootProject.file(".env.local"), file(".env"))
            return envFiles.firstNotNullOfOrNull { f ->
                if (f.exists()) {
                    f.readLines().firstNotNullOfOrNull { line ->
                        val trimmed = line.trim()
                        val matchedKey = keys.firstOrNull { trimmed.startsWith("$it=") }
                        if (matchedKey != null) {
                            trimmed.substringAfter("=").trim().removeSurrounding("\"").removeSurrounding("'")
                                .takeIf { it.isNotBlank() }
                        } else null
                    }
                } else null
            }
        }

        val officialTestAppId = "ca-app-pub-3940256099942544~3347511713"
        val officialTestAppOpenId = "ca-app-pub-3940256099942544/9257395921"
        val officialTestInterstitialId = "ca-app-pub-3940256099942544/1033173712"
        val officialTestRewardedId = "ca-app-pub-3940256099942544/5224354917"
        val appIdRegex = Regex("""^ca-app-pub-\d+~\d+$""")
        val adUnitIdRegex = Regex("""^ca-app-pub-\d+/\d+$""")

        fun sanitizeSecret(raw: String?): String? {
            if (raw == null) return null
            var v = raw.trim()
            while (v.length >= 2 && ((v.startsWith("\"") && v.endsWith("\"")) || (v.startsWith("'") && v.endsWith("'")))) {
                v = v.substring(1, v.length - 1).trim()
            }
            return v.takeIf { it.isNotBlank() }
        }

        fun resolveAdMobId(
            label: String,
            keys: List<String>,
            formatRegex: Regex,
            expectedFormatHint: String,
            officialTestId: String
        ): String {
            var candidate: String? = null
            var source = "none"
            for (k in keys) {
                val prop = sanitizeSecret(project.findProperty(k) as? String)
                if (prop != null) { candidate = prop; source = "gradle property"; break }
            }
            if (candidate == null) {
                for (k in keys) {
                    val env = sanitizeSecret(System.getenv(k))
                    if (env != null) { candidate = env; source = "environment/secret"; break }
                }
            }
            if (candidate == null) {
                for (k in keys) {
                    val sys = sanitizeSecret(System.getProperty(k))
                    if (sys != null) { candidate = sys; source = "system property"; break }
                }
            }
            if (candidate == null) {
                val fromDotEnv = sanitizeSecret(readDotEnv(keys))
                if (fromDotEnv != null) { candidate = fromDotEnv; source = ".env file" }
            }

            if (candidate == null) {
                logger.lifecycle("AdMob config [$label]: not set, using official Google test fallback.")
                return officialTestId
            }
            if (!formatRegex.matches(candidate)) {
                logger.warn(
                    "AdMob config [$label]: value from $source does not match expected format ($expectedFormatHint). Falling back safely to official Google test ID."
                )
                return officialTestId
            }
            val mode = if (candidate == officialTestId) "official Google test ID" else "configured ID"
            logger.lifecycle("AdMob config [$label]: valid $mode loaded from $source.")
            return candidate
        }

        val admobAppId = resolveAdMobId(
            label = "ADMOB_APP_ID",
            keys = listOf("ADMOB_APP_ID", "admobAppId"),
            formatRegex = appIdRegex,
            expectedFormatHint = "ca-app-pub-XXXXXXXXXXXXXXXX~YYYYYYYYYY",
            officialTestId = officialTestAppId
        )
        val admobAppOpenId = resolveAdMobId(
            label = "ADMOB_APP_OPEN_AD_UNIT_ID",
            keys = listOf("ADMOB_APP_OPEN_AD_UNIT_ID", "admobAppOpenAdUnitId"),
            formatRegex = adUnitIdRegex,
            expectedFormatHint = "ca-app-pub-XXXXXXXXXXXXXXXX/YYYYYYYYYY",
            officialTestId = officialTestAppOpenId
        )
        val admobInterstitialId = resolveAdMobId(
            label = "ADMOB_INTERSTITIAL_AD_UNIT_ID",
            keys = listOf("ADMOB_INTERSTITIAL_AD_UNIT_ID", "admobInterstitialAdUnitId"),
            formatRegex = adUnitIdRegex,
            expectedFormatHint = "ca-app-pub-XXXXXXXXXXXXXXXX/YYYYYYYYYY",
            officialTestId = officialTestInterstitialId
        )
        val admobRewardedId = resolveAdMobId(
            label = "ADMOB_REWARDED_AD_UNIT_ID",
            keys = listOf("ADMOB_REWARDED_AD_UNIT_ID", "admobRewardedAdUnitId"),
            formatRegex = adUnitIdRegex,
            expectedFormatHint = "ca-app-pub-XXXXXXXXXXXXXXXX/YYYYYYYYYY",
            officialTestId = officialTestRewardedId
        )
        val isAdMobTestMode = admobAppId == officialTestAppId ||
            admobAppOpenId == officialTestAppOpenId ||
            admobInterstitialId == officialTestInterstitialId ||
            admobRewardedId == officialTestRewardedId

        manifestPlaceholders["ADMOB_APP_ID"] = admobAppId
        buildConfigField("String", "ADMOB_APP_ID", "\"$admobAppId\"")
        buildConfigField("String", "ADMOB_APP_OPEN_AD_UNIT_ID", "\"$admobAppOpenId\"")
        buildConfigField("String", "ADMOB_INTERSTITIAL_AD_UNIT_ID", "\"$admobInterstitialId\"")
        buildConfigField("String", "ADMOB_REWARDED_AD_UNIT_ID", "\"$admobRewardedId\"")
        buildConfigField("boolean", "ADMOB_TEST_MODE", isAdMobTestMode.toString())

        fun resolveOptionalConfig(keys: List<String>): String {
            for (k in keys) {
                val p = sanitizeSecret(project.findProperty(k) as? String)
                if (p != null) return p
            }
            for (k in keys) {
                val e = sanitizeSecret(System.getenv(k))
                if (e != null) return e
            }
            return sanitizeSecret(readDotEnv(keys)) ?: ""
        }
        val webrtcTurnUrl = resolveOptionalConfig(listOf("WEBRTC_TURN_URL", "webrtcTurnUrl")).replace("\"", "")
        val webrtcTurnUser = resolveOptionalConfig(listOf("WEBRTC_TURN_USERNAME", "webrtcTurnUsername")).replace("\"", "")
        val webrtcTurnCred = resolveOptionalConfig(listOf("WEBRTC_TURN_CREDENTIAL", "webrtcTurnCredential")).replace("\"", "")
        buildConfigField("String", "WEBRTC_TURN_URL", "\"$webrtcTurnUrl\"")
        buildConfigField("String", "WEBRTC_TURN_USERNAME", "\"$webrtcTurnUser\"")
        buildConfigField("String", "WEBRTC_TURN_CREDENTIAL", "\"$webrtcTurnCred\"")
    }

    signingConfigs {
        create("release") {
            storeFile = file("${rootProject.projectDir}/debug.keystore")
            storePassword = "android"
            keyAlias = "androiddebugkey"
            keyPassword = "android"
        }
        create("debugConfig") {
            storeFile = file("${rootProject.projectDir}/debug.keystore")
            storePassword = "android"
            keyAlias = "androiddebugkey"
            keyPassword = "android"
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            signingConfig = signingConfigs.getByName("release")
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
        debug {
            signingConfig = signingConfigs.getByName("debugConfig")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_21
        targetCompatibility = JavaVersion.VERSION_21
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    testOptions {
        unitTests {
            isReturnDefaultValues = true
        }
    }
}

dependencies {
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.graphics)
    implementation(libs.androidx.compose.ui.tooling.preview)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.compose.material.icons.extended)

    // Navigation
    implementation(libs.androidx.navigation.compose)

    // Firebase
    implementation(platform(libs.firebase.bom))
    implementation(libs.firebase.auth)
    implementation(libs.firebase.firestore)
    implementation(libs.firebase.functions)
    implementation(libs.firebase.ai)
    implementation(libs.firebase.appcheck.debug)
    implementation(libs.firebase.appcheck.recaptcha)
    implementation(libs.firebase.messaging)

    // Google Sign-In & Credentials
    implementation(libs.androidx.credentials)
    implementation(libs.androidx.credentials.play.services)
    implementation(libs.googleid)

    // Coroutines
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.kotlinx.coroutines.core)

    // Coil Image Loading
    implementation(libs.coil.compose)

    // Preferences DataStore
    implementation(libs.androidx.datastore.preferences)

    // Lifecycle
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.lifecycle.runtime.compose)

    // Permissions
    implementation(libs.accompanist.permissions)

    // CameraX
    implementation(libs.androidx.camera.camera2)
    implementation(libs.androidx.camera.lifecycle)
    implementation(libs.androidx.camera.view)

    // Free on-device ML Kit Face Detection (Spark-compatible, zero API key / billing)
    implementation(libs.mlkit.face.detection)

    // Native WebRTC SDK
    implementation(libs.webrtc.sdk)

    // HTTP Client for Secure Backend Uploader
    implementation(libs.okhttp)

    // Google Mobile Ads (AdMob) & User Messaging Platform (UMP Consent)
    implementation(libs.play.services.ads)
    implementation(libs.user.messaging.platform)

    // Testing
    testImplementation(libs.junit)
    testImplementation(libs.robolectric)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.androidx.core)
    testImplementation(libs.androidx.junit)
    debugImplementation(libs.androidx.compose.ui.tooling)
    debugImplementation(libs.androidx.compose.ui.test.manifest)
}

tasks.register("bumpReleaseVersion") {
    group = "versioning"
    description = "Manually increments VERSION_CODE (+1) and VERSION_NAME (minor by default) in version.properties for a new production release."
    doLast {
        val propsFile = rootProject.file("version.properties")
        val props = Properties().apply {
            propsFile.inputStream().use { load(it) }
        }
        val oldCode = props.getProperty("VERSION_CODE")?.trim()?.toIntOrNull()
            ?: throw GradleException("Invalid VERSION_CODE in version.properties")
        val oldName = props.getProperty("VERSION_NAME")?.trim()
            ?: throw GradleException("Invalid VERSION_NAME in version.properties")
        val match = Regex("""^(\d+)\.(\d+)\.(\d+)$""").matchEntire(oldName)
            ?: throw GradleException("VERSION_NAME must match MAJOR.MINOR.PATCH (found '$oldName')")

        val (majorStr, minorStr, patchStr) = match.destructured
        var major = majorStr.toInt()
        var minor = minorStr.toInt()
        var patch = patchStr.toInt()
        val bumpPart = (project.findProperty("bumpPart") as? String)?.trim()?.lowercase() ?: "minor"
        when (bumpPart) {
            "major" -> {
                major += 1
                minor = 0
                patch = 0
            }
            "minor" -> {
                minor += 1
                patch = 0
            }
            "patch" -> {
                patch += 1
            }
            else -> throw GradleException("Invalid -PbumpPart='$bumpPart'. Use major, minor, or patch.")
        }

        val newCode = oldCode + 1
        val newName = "$major.$minor.$patch"

        val updatedLines = propsFile.readLines().map { line ->
            when {
                line.startsWith("VERSION_CODE=") -> "VERSION_CODE=$newCode"
                line.startsWith("VERSION_NAME=") -> "VERSION_NAME=$newName"
                else -> line
            }
        }
        propsFile.writeText(updatedLines.joinToString("\n") + "\n")
        logger.lifecycle("Bumped Mini Match release version: $oldName ($oldCode) -> $newName ($newCode)")
    }
}

