package com.example

import com.example.util.AppVersionInfo
import com.example.util.InstalledVersionInfo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.Properties

class AppVersionInfoTest {

    @Test
    fun formatLabel_includesVersionNameAndBuildCode() {
        val label = AppVersionInfo.formatLabel(
            InstalledVersionInfo(versionName = "1.2.0", versionCode = 3L)
        )
        assertEquals("Mini Match v1.2.0 (Build 3)", label)
    }

    @Test
    fun versionProperties_matchesBuildConfigAndIsValidSemVer() {
        val rootDir = generateSequence(File(System.getProperty("user.dir") ?: ".")) { it.parentFile }
            .firstOrNull { File(it, "version.properties").exists() }
            ?: error("Could not locate version.properties from ${System.getProperty("user.dir")}")

        val props = Properties().apply {
            File(rootDir, "version.properties").inputStream().use { load(it) }
        }
        val expectedCode = props.getProperty("VERSION_CODE")?.trim()?.toInt()
        val expectedName = props.getProperty("VERSION_NAME")?.trim()

        assertEquals(expectedCode, BuildConfig.VERSION_CODE)
        assertEquals(expectedName, BuildConfig.VERSION_NAME)
        assertTrue(expectedCode != null && expectedCode >= 3)
        assertTrue(expectedName != null && Regex("""^\d+\.\d+\.\d+$""").matches(expectedName))
    }
}
