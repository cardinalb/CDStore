// Copyright 2026 Paul Shaw
// SPDX-License-Identifier: Apache-2.0

package com.cdstore.app.util

import android.os.Build
import com.cdstore.app.BuildConfig
import com.cdstore.app.data.backup.CollectionBackupEnvelope
import com.cdstore.app.data.local.CdDatabase

object AppInfo {
    val versionName: String
        get() = BuildConfig.VERSION_NAME

    val versionCode: Int
        get() = BuildConfig.VERSION_CODE

    val applicationId: String
        get() = BuildConfig.APPLICATION_ID

    val buildType: String
        get() = BuildConfig.BUILD_TYPE

    val isDebug: Boolean
        get() = BuildConfig.DEBUG

    const val databaseSchemaVersion: Int = CdDatabase.DATABASE_VERSION
    const val backupSchemaVersion: Int = CollectionBackupEnvelope.CURRENT_SCHEMA_VERSION

    fun shortVersionLabel(
        version: String = versionName,
        debug: Boolean = isDebug
    ): String {
        val clean = version.trim().ifEmpty { "1.0.0" }
        return if (debug) "v$clean-debug" else "v$clean"
    }

    fun fullVersionLabel(
        version: String = versionName,
        code: Int = versionCode,
        debug: Boolean = isDebug
    ): String {
        val clean = version.trim().ifEmpty { "1.0.0" }
        return if (debug) {
            "Version $clean (Build $code • Debug)"
        } else {
            "Version $clean (Build $code)"
        }
    }

    fun buildDiagnosticsSummary(
        version: String = versionName,
        code: Int = versionCode,
        variant: String = buildType,
        appId: String = applicationId,
        androidRelease: String = Build.VERSION.RELEASE ?: "Unknown",
        apiLevel: Int = Build.VERSION.SDK_INT,
        deviceModel: String = listOfNotNull(
            Build.MANUFACTURER?.trim()?.takeIf { it.isNotEmpty() },
            Build.MODEL?.trim()?.takeIf { it.isNotEmpty() }
        ).joinToString(" ").ifEmpty { "Unknown" }
    ): String {
        return buildString {
            appendLine("CDStore $version (Build $code, $variant)")
            appendLine("Package: $appId")
            appendLine("Database: Room v$databaseSchemaVersion (FTS4) • Backup v$backupSchemaVersion")
            append("Device: $deviceModel • Android $androidRelease (API $apiLevel)")
        }
    }
}
