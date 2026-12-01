package com.sonymobile.xperiatransfermobile2.content

import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.CalendarContract
import android.provider.CallLog
import android.provider.ContactsContract
import android.provider.MediaStore
import android.provider.Telephony
import com.sonymobile.xperiatransfermobile2.model.CategorySummary
import com.sonymobile.xperiatransfermobile2.model.ContentCategory
import java.io.File

object ContentScanner {

    fun scanAll(context: Context): List<CategorySummary> {
        return listOf(
            scanCursorCount(context, ContentCategory.CONTACTS, ContactsContract.Contacts.CONTENT_URI, 512L),
            scanCursorCount(context, ContentCategory.CALL_LOG, CallLog.Calls.CONTENT_URI, 256L),
            scanCursorCount(context, ContentCategory.SMS, Telephony.Sms.CONTENT_URI, 384L),
            scanCursorCount(context, ContentCategory.CALENDAR, CalendarContract.Events.CONTENT_URI, 384L),
            scanMedia(context, ContentCategory.PHOTOS, MediaStore.Images.Media.EXTERNAL_CONTENT_URI),
            scanMedia(context, ContentCategory.VIDEOS, MediaStore.Video.Media.EXTERNAL_CONTENT_URI),
            scanMedia(context, ContentCategory.MUSIC, MediaStore.Audio.Media.EXTERNAL_CONTENT_URI),
            scanDocuments(context),
            scanApps(context)
        )
    }

    private fun scanCursorCount(
        context: Context,
        category: ContentCategory,
        uri: Uri,
        avgBytesPerItem: Long
    ): CategorySummary {
        val count = runCatching {
            context.contentResolver.query(uri, arrayOf("_id"), null, null, null)?.use { it.count } ?: 0
        }.getOrDefault(0)
        return CategorySummary(
            category = category,
            itemCount = count,
            totalBytes = count * avgBytesPerItem,
            selected = count > 0
        )
    }

    private fun scanMedia(
        context: Context,
        category: ContentCategory,
        uri: Uri
    ): CategorySummary {
        var count = 0
        var total = 0L
        runCatching {
            val proj = arrayOf(MediaStore.MediaColumns._ID, MediaStore.MediaColumns.SIZE)
            context.contentResolver.query(uri, proj, null, null, null)?.use { c ->
                val sizeIdx = c.getColumnIndex(MediaStore.MediaColumns.SIZE)
                while (c.moveToNext()) {
                    count++
                    if (sizeIdx >= 0) total += c.getLong(sizeIdx).coerceAtLeast(0L)
                }
            }
        }
        return CategorySummary(category, count, total, selected = count > 0)
    }

    private fun scanDocuments(context: Context): CategorySummary {
        if (Build.VERSION.SDK_INT < 29) {
            return CategorySummary(ContentCategory.DOCUMENTS, 0, 0L, selected = false)
        }
        var count = 0
        var total = 0L
        runCatching {
            val uri = MediaStore.Downloads.EXTERNAL_CONTENT_URI
            val proj = arrayOf(MediaStore.MediaColumns._ID, MediaStore.MediaColumns.SIZE)
            context.contentResolver.query(uri, proj, null, null, null)?.use { c ->
                val sizeIdx = c.getColumnIndex(MediaStore.MediaColumns.SIZE)
                while (c.moveToNext()) {
                    count++
                    if (sizeIdx >= 0) total += c.getLong(sizeIdx).coerceAtLeast(0L)
                }
            }
        }
        return CategorySummary(ContentCategory.DOCUMENTS, count, total, selected = count > 0)
    }

    private fun scanApps(context: Context): CategorySummary {
        var count = 0
        var total = 0L
        runCatching {
            val pm = context.packageManager
            val apps = if (Build.VERSION.SDK_INT >= 33) {
                pm.getInstalledApplications(PackageManager.ApplicationInfoFlags.of(0L))
            } else {
                @Suppress("DEPRECATION")
                pm.getInstalledApplications(0)
            }
            apps.forEach { app ->
                if ((app.flags and ApplicationInfo.FLAG_SYSTEM) == 0 && app.packageName != context.packageName) {
                    val file = File(app.sourceDir)
                    if (file.exists() && file.canRead()) {
                        count++
                        total += file.length()
                    }
                }
            }
        }
        return CategorySummary(ContentCategory.APPS, count, total, selected = count > 0)
    }
}
