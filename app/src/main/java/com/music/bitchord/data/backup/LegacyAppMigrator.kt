package com.music.bitchord.data.backup

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.util.Log
import com.music.bitchord.data.stats.Backup
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.ByteArrayInputStream

/**
 * Automatically pulls settings, Replay history, and session data from the
 * legacy `com.dev.bitchord` package (v1.16.2+) through its signature-protected
 * [LegacyMigrationProvider], then exposes a helper intent so the user can
 * uninstall the obsolete app in one tap.
 */
object LegacyAppMigrator {

    private const val TAG = "LegacyAppMigrator"
    const val LEGACY_PACKAGE = "com.dev.bitchord"
    private const val PREFS_NAME = "bitguapito_legacy_migration"
    private const val KEY_ATTEMPTED = "migration_attempted"
    private const val KEY_SUCCEEDED = "migration_succeeded"

    enum class Outcome {
        ALREADY_DONE,
        LEGACY_NOT_INSTALLED,
        MIGRATED,
        NO_DATA,
        FAILED,
    }

    fun isLegacyInstalled(context: Context): Boolean {
        if (context.packageName == LEGACY_PACKAGE) return false
        return try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                context.packageManager.getPackageInfo(
                    LEGACY_PACKAGE,
                    PackageManager.PackageInfoFlags.of(0),
                )
            } else {
                @Suppress("DEPRECATION")
                context.packageManager.getPackageInfo(LEGACY_PACKAGE, 0)
            }
            true
        } catch (_: PackageManager.NameNotFoundException) {
            false
        }
    }

    fun hasMigrationSucceeded(context: Context): Boolean =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getBoolean(KEY_SUCCEEDED, false)

    fun uninstallLegacyIntent(): Intent =
        Intent(Intent.ACTION_DELETE, Uri.parse("package:$LEGACY_PACKAGE"))

    fun legacyAppSettingsIntent(): Intent =
        Intent(
            android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
            Uri.parse("package:$LEGACY_PACKAGE"),
        )

    fun launchLegacyUninstall(context: Context) {
        val addNewTask = context !is android.app.Activity
        val deleteIntent = uninstallLegacyIntent().apply {
            if (addNewTask) addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        val launched = runCatching {
            context.startActivity(deleteIntent)
            true
        }.getOrDefault(false)
        if (!launched) {
            runCatching {
                context.startActivity(
                    legacyAppSettingsIntent().apply {
                        if (addNewTask) addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    },
                )
            }.onFailure { Log.w(TAG, "Failed to open legacy uninstall or app settings", it) }
        }
    }

    /**
     * Runs once on the new package (`com.camellitos.bitguapito`). Stores its
     * completion flag in a separate SharedPreferences file so [Backup.readFrom]
     * restoring `AppSettings` cannot overwrite or re-trigger the migration.
     */
    suspend fun migrateIfNeeded(context: Context): Outcome = withContext(Dispatchers.IO) {
        if (context.packageName == LEGACY_PACKAGE) return@withContext Outcome.ALREADY_DONE
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        if (prefs.getBoolean(KEY_ATTEMPTED, false)) {
            return@withContext Outcome.ALREADY_DONE
        }
        if (!isLegacyInstalled(context)) {
            prefs.edit().putBoolean(KEY_ATTEMPTED, true).apply()
            return@withContext Outcome.LEGACY_NOT_INSTALLED
        }

        val authorityUri = Uri.parse("content://${LegacyMigrationProvider.AUTHORITY}")
        val json = try {
            val bundle = context.contentResolver.call(
                authorityUri,
                LegacyMigrationProvider.METHOD_EXPORT,
                null,
                null,
            )
            bundle?.getString(LegacyMigrationProvider.COL_JSON)
                ?: queryBackupJson(context)
        } catch (t: Throwable) {
            Log.w(TAG, "Failed calling legacy migration provider", t)
            return@withContext Outcome.FAILED
        }

        if (json.isNullOrBlank()) {
            prefs.edit().putBoolean(KEY_ATTEMPTED, true).apply()
            return@withContext Outcome.NO_DATA
        }

        return@withContext try {
            val bytes = json.toByteArray(Charsets.UTF_8)
            Backup.readFrom(ByteArrayInputStream(bytes))
            com.music.bitchord.data.settings.AppSettings.setOnboardingComplete()
            prefs.edit()
                .putBoolean(KEY_ATTEMPTED, true)
                .putBoolean(KEY_SUCCEEDED, true)
                .apply()
            Log.i(TAG, "Migrated legacy data from $LEGACY_PACKAGE (${bytes.size} bytes)")
            Outcome.MIGRATED
        } catch (t: Throwable) {
            Log.w(TAG, "Failed importing legacy backup JSON", t)
            Outcome.FAILED
        }
    }

    private fun queryBackupJson(context: Context): String? {
        val uri = Uri.parse("content://${LegacyMigrationProvider.AUTHORITY}/${LegacyMigrationProvider.PATH_BACKUP}")
        return context.contentResolver.query(uri, null, null, null, null)?.use { cursor ->
            val idx = cursor.getColumnIndex(LegacyMigrationProvider.COL_JSON)
            if (idx >= 0 && cursor.moveToFirst()) cursor.getString(idx) else null
        }
    }
}
