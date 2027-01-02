package com.music.bitchord.data.backup

import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.Bundle
import com.music.bitchord.BuildConfig
import com.music.bitchord.data.settings.AppSettings
import com.music.bitchord.data.stats.Backup
import kotlinx.coroutines.runBlocking
import java.io.ByteArrayOutputStream

/**
 * Signature-protected ContentProvider exposed by the legacy `com.dev.bitchord`
 * package so the upcoming new-package BitGuapito build (signed with the exact
 * same fixed keystore) can automatically migrate settings, Replay history, and
 * session cookies without forcing users to export/import a file by hand.
 *
 * Protected by `com.dev.bitchord.permission.MIGRATE_DATA`
 * (`android:protectionLevel="signature"`), so no other app can read it.
 */
class LegacyMigrationProvider : ContentProvider() {

    override fun onCreate(): Boolean = true

    override fun query(
        uri: Uri,
        projection: Array<out String>?,
        selection: String?,
        selectionArgs: Array<out String>?,
        sortOrder: String?,
    ): Cursor? {
        val ctx = context ?: return null
        if (uri.lastPathSegment != PATH_BACKUP && uri.lastPathSegment != PATH_INFO) return null
        val cursor = MatrixCursor(arrayOf(COL_PACKAGE, COL_VERSION_NAME, COL_VERSION_CODE, COL_JSON))
        val jsonPayload = if (uri.lastPathSegment == PATH_BACKUP) exportJson() else ""
        cursor.addRow(
            arrayOf<Any>(
                ctx.packageName,
                BuildConfig.VERSION_NAME,
                BuildConfig.VERSION_CODE,
                jsonPayload,
            ),
        )
        return cursor
    }

    override fun call(method: String, arg: String?, extras: Bundle?): Bundle? {
        val ctx = context ?: return null
        return when (method) {
            METHOD_INFO -> Bundle().apply {
                putString(COL_PACKAGE, ctx.packageName)
                putString(COL_VERSION_NAME, BuildConfig.VERSION_NAME)
                putInt(COL_VERSION_CODE, BuildConfig.VERSION_CODE)
            }
            METHOD_EXPORT -> Bundle().apply {
                putString(COL_PACKAGE, ctx.packageName)
                putString(COL_VERSION_NAME, BuildConfig.VERSION_NAME)
                putInt(COL_VERSION_CODE, BuildConfig.VERSION_CODE)
                putString(COL_JSON, exportJson())
            }
            else -> null
        }
    }

    private fun exportJson(): String {
        val out = ByteArrayOutputStream()
        runBlocking {
            // Ensure AppSettings includes Spotify cookie only for this
            // signature-gated app-to-app migration.
            val prev = AppSettings.backupIncludeSpotifyCookie.value
            try {
                if (!prev) AppSettings.setBackupIncludeSpotifyCookie(true)
                Backup.writeTo(out, pretty = false)
            } finally {
                if (!prev) AppSettings.setBackupIncludeSpotifyCookie(false)
            }
        }
        return out.toString(Charsets.UTF_8.name())
    }

    override fun getType(uri: Uri): String = "application/json"
    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0
    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int = 0

    companion object {
        const val AUTHORITY = "com.dev.bitchord.migration"
        const val PERMISSION = "com.dev.bitchord.permission.MIGRATE_DATA"
        const val PATH_INFO = "info"
        const val PATH_BACKUP = "backup"
        const val METHOD_INFO = "info"
        const val METHOD_EXPORT = "export_backup"
        const val COL_PACKAGE = "package_name"
        const val COL_VERSION_NAME = "version_name"
        const val COL_VERSION_CODE = "version_code"
        const val COL_JSON = "json"
    }
}
