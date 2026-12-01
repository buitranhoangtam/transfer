package com.sonymobile.xperiatransfermobile2.quickshare

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInstaller
import android.content.pm.PackageManager
import android.graphics.drawable.Drawable
import android.os.Build
import android.provider.Settings
import android.widget.Toast
import androidx.core.content.FileProvider
import java.io.File
import java.io.FileInputStream

data class InstalledAppItem(
    val packageName: String,
    val label: String,
    val icon: Drawable?,
    val apkPaths: List<String>,
    val totalBytes: Long,
    var selected: Boolean = false
) {
    val isSplit: Boolean get() = apkPaths.size > 1
}

object ApkInstallHelper {

    private const val ACTION_INSTALL_COMMIT = "com.sonymobile.xperiatransfermobile2.INSTALL_COMMIT"

    fun loadInstalledUserApps(context: Context): List<InstalledAppItem> {
        val pm = context.packageManager
        val apps = if (Build.VERSION.SDK_INT >= 33) {
            pm.getInstalledApplications(PackageManager.ApplicationInfoFlags.of(0L))
        } else {
            @Suppress("DEPRECATION")
            pm.getInstalledApplications(0)
        }
        val result = ArrayList<InstalledAppItem>()
        for (app in apps) {
            if ((app.flags and ApplicationInfo.FLAG_SYSTEM) != 0) continue
            val paths = ArrayList<String>()
            if (!app.sourceDir.isNullOrBlank()) paths.add(app.sourceDir)
            app.splitSourceDirs?.forEach { if (!it.isNullOrBlank()) paths.add(it) }
            val existing = paths.filter { File(it).let { f -> f.exists() && f.canRead() } }
            if (existing.isEmpty()) continue
            val size = existing.sumOf { File(it).length() }
            val label = runCatching { pm.getApplicationLabel(app).toString() }.getOrDefault(app.packageName)
            val icon = runCatching { pm.getApplicationIcon(app) }.getOrNull()
            result.add(InstalledAppItem(app.packageName, label, icon, existing, size))
        }
        return result.sortedBy { it.label.lowercase() }
    }

    fun installApkFiles(context: Context, apkFiles: List<File>) {
        if (apkFiles.isEmpty()) return
        if (Build.VERSION.SDK_INT >= 26 && !context.packageManager.canRequestPackageInstalls()) {
            Toast.makeText(context, "Please allow installing unknown apps for Xperia Transfer 2", Toast.LENGTH_LONG).show()
            val intent = Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES).apply {
                data = android.net.Uri.parse("package:${context.packageName}")
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(intent)
            return
        }

        if (apkFiles.size == 1) {
            val file = apkFiles.first()
            val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
            val intent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, "application/vnd.android.package-archive")
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(intent)
            return
        }

        // Multi-APK (Split APK bundle) installation via PackageInstaller.Session
        installSplitApks(context, apkFiles)
    }

    private fun installSplitApks(context: Context, apkFiles: List<File>) {
        val appCtx = context.applicationContext
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(ctx: Context, intent: Intent) {
                val status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)
                when (status) {
                    PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                        val confirmIntent = if (Build.VERSION.SDK_INT >= 33) {
                            intent.getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java)
                        } else {
                            @Suppress("DEPRECATION")
                            intent.getParcelableExtra(Intent.EXTRA_INTENT)
                        }
                        if (confirmIntent != null) {
                            confirmIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                            appCtx.startActivity(confirmIntent)
                        }
                    }
                    PackageInstaller.STATUS_SUCCESS -> {
                        Toast.makeText(appCtx, "App installed successfully", Toast.LENGTH_SHORT).show()
                        runCatching { appCtx.unregisterReceiver(this) }
                    }
                    else -> {
                        val msg = intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE) ?: "Install failed ($status)"
                        Toast.makeText(appCtx, msg, Toast.LENGTH_LONG).show()
                        runCatching { appCtx.unregisterReceiver(this) }
                    }
                }
            }
        }

        val filter = IntentFilter(ACTION_INSTALL_COMMIT)
        if (Build.VERSION.SDK_INT >= 33) {
            appCtx.registerReceiver(receiver, filter, Context.RECEIVER_NOT_EXPORTED)
        } else {
            @Suppress("DEPRECATION")
            appCtx.registerReceiver(receiver, filter)
        }

        runCatching {
            val installer = appCtx.packageManager.packageInstaller
            val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL)
            val sessionId = installer.createSession(params)
            val session = installer.openSession(sessionId)
            apkFiles.forEachIndexed { idx, file ->
                session.openWrite("split_$idx.apk", 0, file.length()).use { out ->
                    FileInputStream(file).use { input ->
                        input.copyTo(out, 65536)
                    }
                    session.fsync(out)
                }
            }
            val callbackIntent = Intent(ACTION_INSTALL_COMMIT).setPackage(appCtx.packageName)
            val flags = PendingIntent.FLAG_UPDATE_CURRENT or if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0
            val pending = PendingIntent.getBroadcast(appCtx, sessionId, callbackIntent, flags)
            session.commit(pending.intentSender)
            session.close()
        }.onFailure { err ->
            Toast.makeText(appCtx, "Split APK install error: ${err.message}", Toast.LENGTH_LONG).show()
            runCatching { appCtx.unregisterReceiver(receiver) }
        }
    }
}
