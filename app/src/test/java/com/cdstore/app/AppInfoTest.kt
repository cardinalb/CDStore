// Copyright 2026 Paul Shaw
// SPDX-License-Identifier: Apache-2.0

package com.cdstore.app

import com.cdstore.app.util.AppInfo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AppInfoTest {

    @Test
    fun shortVersionLabel_formatsReleaseAndDebug() {
        assertEquals("v1.1.0", AppInfo.shortVersionLabel(version = "1.1.0", debug = false))
        assertEquals("v1.1.0-debug", AppInfo.shortVersionLabel(version = "1.1.0", debug = true))
        assertEquals("v1.0.0", AppInfo.shortVersionLabel(version = "   ", debug = false))
    }

    @Test
    fun fullVersionLabel_includesBuildCodeAndDebugTag() {
        assertEquals(
            "Version 1.1.0 (Build 2)",
            AppInfo.fullVersionLabel(version = "1.1.0", code = 2, debug = false)
        )
        assertEquals(
            "Version 1.1.0 (Build 2 • Debug)",
            AppInfo.fullVersionLabel(version = "1.1.0", code = 2, debug = true)
        )
    }

    @Test
    fun buildDiagnosticsSummary_containsVersionSchemaAndDevice() {
        val summary = AppInfo.buildDiagnosticsSummary(
            version = "1.1.0",
            code = 2,
            variant = "release",
            appId = "com.cdstore.app",
            androidRelease = "15",
            apiLevel = 35,
            deviceModel = "Google Pixel 8 Pro"
        )
        assertTrue(summary.contains("CDStore 1.1.0 (Build 2, release)"))
        assertTrue(summary.contains("Package: com.cdstore.app"))
        assertTrue(summary.contains("Database: Room v8 (FTS4) • Backup v5"))
        assertTrue(summary.contains("Device: Google Pixel 8 Pro • Android 15 (API 35)"))
    }

    @Test
    fun buildConfigVersion_matchesBumpedReleaseMetadata() {
        assertEquals("1.2.0", AppInfo.versionName)
        assertEquals(4, AppInfo.versionCode)
        assertEquals("com.cdstore.app", AppInfo.applicationId)
    }
}
