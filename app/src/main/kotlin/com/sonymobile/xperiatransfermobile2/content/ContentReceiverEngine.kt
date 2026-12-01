package com.sonymobile.xperiatransfermobile2.content

import android.content.ContentProviderOperation
import android.content.ContentValues
import android.content.Context
import android.os.Build
import android.os.Environment
import android.provider.CalendarContract
import android.provider.CallLog
import android.provider.ContactsContract
import android.provider.MediaStore
import android.provider.Telephony
import com.sonymobile.xperiatransfermobile2.communication.TransferFrame
import com.sonymobile.xperiatransfermobile2.communication.TransferPacketType
import com.sonymobile.xperiatransfermobile2.communication.TransferSocketSession
import com.sonymobile.xperiatransfermobile2.model.CategorySummary
import com.sonymobile.xperiatransfermobile2.model.ContentCategory
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.util.TimeZone

class ContentReceiverEngine(private val context: Context) {

    fun receiveAll(
        session: TransferSocketSession,
        isCancelled: () -> Boolean,
        onManifest: (totalBytes: Long, categories: List<CategorySummary>) -> Unit,
        onProgress: (category: ContentCategory, itemName: String, deltaBytes: Long, itemIncrement: Int) -> Unit,
        onCategoryDone: (ContentCategory) -> Unit
    ) {
        val defaultCalendarId = findWritableCalendarId()
        val isDefaultSms = Telephony.Sms.getDefaultSmsPackage(context) == context.packageName

        loop@ while (!isCancelled()) {
            val frame: TransferFrame = session.readFrameHeader()
            when (frame.type) {
                TransferPacketType.MANIFEST -> {
                    val total = frame.meta.optLong("totalBytes", 0L)
                    val arr = frame.meta.optJSONArray("categories")
                    val list = mutableListOf<CategorySummary>()
                    if (arr != null) {
                        for (i in 0 until arr.length()) {
                            val obj = arr.getJSONObject(i)
                            val cat = ContentCategory.fromId(obj.optString("id")) ?: continue
                            list.add(
                                CategorySummary(
                                    category = cat,
                                    itemCount = obj.optInt("count", 0),
                                    totalBytes = obj.optLong("bytes", 0L),
                                    selected = true
                                )
                            )
                        }
                    }
                    onManifest(total, list)
                }

                TransferPacketType.ITEM_JSON -> {
                    val cat = ContentCategory.fromId(frame.meta.optString("category")) ?: continue@loop
                    when (cat) {
                        ContentCategory.CONTACTS -> {
                            val name = frame.meta.optString("name")
                            restoreContact(frame.meta)
                            onProgress(cat, name.ifBlank { "Contact" }, 512L, 1)
                        }
                        ContentCategory.CALL_LOG -> {
                            val num = frame.meta.optString("number")
                            restoreCallLog(frame.meta)
                            onProgress(cat, num, 256L, 1)
                        }
                        ContentCategory.SMS -> {
                            val addr = frame.meta.optString("address")
                            if (isDefaultSms) restoreSms(frame.meta)
                            onProgress(cat, addr, 384L, 1)
                        }
                        ContentCategory.CALENDAR -> {
                            val title = frame.meta.optString("title")
                            if (defaultCalendarId != null) restoreCalendarEvent(defaultCalendarId, frame.meta)
                            onProgress(cat, title.ifBlank { "Event" }, 384L, 1)
                        }
                        else -> Unit
                    }
                }

                TransferPacketType.ITEM_FILE -> {
                    val cat = ContentCategory.fromId(frame.meta.optString("category"))
                    val name = frame.meta.optString("displayName", "file")
                    val mime = frame.meta.optString("mimeType", "application/octet-stream")
                    if (cat == null) {
                        session.skipPayload(frame.payloadSize)
                    } else {
                        restoreFile(session, cat, name, mime, frame.payloadSize) { delta ->
                            onProgress(cat, name, delta, 0)
                        }
                        onProgress(cat, name, 0L, 1)
                    }
                }

                TransferPacketType.CATEGORY_DONE -> {
                    ContentCategory.fromId(frame.meta.optString("category"))?.let { onCategoryDone(it) }
                }

                TransferPacketType.ALL_DONE, TransferPacketType.CANCEL -> break@loop
            }
        }
    }

    private fun restoreContact(meta: JSONObject) {
        runCatching {
            val ops = ArrayList<ContentProviderOperation>()
            ops.add(
                ContentProviderOperation.newInsert(ContactsContract.RawContacts.CONTENT_URI)
                    .withValue(ContactsContract.RawContacts.ACCOUNT_TYPE, null)
                    .withValue(ContactsContract.RawContacts.ACCOUNT_NAME, null)
                    .build()
            )
            val name = meta.optString("name")
            if (name.isNotBlank()) {
                ops.add(
                    ContentProviderOperation.newInsert(ContactsContract.Data.CONTENT_URI)
                        .withValueBackReference(ContactsContract.Data.RAW_CONTACT_ID, 0)
                        .withValue(ContactsContract.Data.MIMETYPE, ContactsContract.CommonDataKinds.StructuredName.CONTENT_ITEM_TYPE)
                        .withValue(ContactsContract.CommonDataKinds.StructuredName.DISPLAY_NAME, name)
                        .build()
                )
            }
            val phones = meta.optJSONArray("phones")
            if (phones != null) {
                for (i in 0 until phones.length()) {
                    val p = phones.getJSONObject(i)
                    ops.add(
                        ContentProviderOperation.newInsert(ContactsContract.Data.CONTENT_URI)
                            .withValueBackReference(ContactsContract.Data.RAW_CONTACT_ID, 0)
                            .withValue(ContactsContract.Data.MIMETYPE, ContactsContract.CommonDataKinds.Phone.CONTENT_ITEM_TYPE)
                            .withValue(ContactsContract.CommonDataKinds.Phone.NUMBER, p.optString("number"))
                            .withValue(ContactsContract.CommonDataKinds.Phone.TYPE, p.optInt("type", ContactsContract.CommonDataKinds.Phone.TYPE_MOBILE))
                            .build()
                    )
                }
            }
            val emails = meta.optJSONArray("emails")
            if (emails != null) {
                for (i in 0 until emails.length()) {
                    val e = emails.getJSONObject(i)
                    ops.add(
                        ContentProviderOperation.newInsert(ContactsContract.Data.CONTENT_URI)
                            .withValueBackReference(ContactsContract.Data.RAW_CONTACT_ID, 0)
                            .withValue(ContactsContract.Data.MIMETYPE, ContactsContract.CommonDataKinds.Email.CONTENT_ITEM_TYPE)
                            .withValue(ContactsContract.CommonDataKinds.Email.ADDRESS, e.optString("address"))
                            .withValue(ContactsContract.CommonDataKinds.Email.TYPE, e.optInt("type", ContactsContract.CommonDataKinds.Email.TYPE_HOME))
                            .build()
                    )
                }
            }
            context.contentResolver.applyBatch(ContactsContract.AUTHORITY, ops)
        }
    }

    private fun restoreCallLog(meta: JSONObject) {
        runCatching {
            val values = ContentValues().apply {
                put(CallLog.Calls.NUMBER, meta.optString("number"))
                put(CallLog.Calls.DATE, meta.optLong("date"))
                put(CallLog.Calls.DURATION, meta.optLong("duration"))
                put(CallLog.Calls.TYPE, meta.optInt("type"))
                put(CallLog.Calls.CACHED_NAME, meta.optString("cachedName"))
            }
            context.contentResolver.insert(CallLog.Calls.CONTENT_URI, values)
        }
    }

    private fun restoreSms(meta: JSONObject) {
        runCatching {
            val values = ContentValues().apply {
                put(Telephony.Sms.ADDRESS, meta.optString("address"))
                put(Telephony.Sms.BODY, meta.optString("body"))
                put(Telephony.Sms.DATE, meta.optLong("date"))
                put(Telephony.Sms.TYPE, meta.optInt("type"))
                put(Telephony.Sms.READ, meta.optInt("read", 1))
            }
            context.contentResolver.insert(Telephony.Sms.CONTENT_URI, values)
        }
    }

    private fun findWritableCalendarId(): Long? {
        return runCatching {
            context.contentResolver.query(
                CalendarContract.Calendars.CONTENT_URI,
                arrayOf(CalendarContract.Calendars._ID),
                "${CalendarContract.Calendars.VISIBLE} = 1",
                null,
                null
            )?.use { c -> if (c.moveToFirst()) c.getLong(0) else null }
        }.getOrNull()
    }

    private fun restoreCalendarEvent(calendarId: Long, meta: JSONObject) {
        runCatching {
            val values = ContentValues().apply {
                put(CalendarContract.Events.CALENDAR_ID, calendarId)
                put(CalendarContract.Events.TITLE, meta.optString("title"))
                put(CalendarContract.Events.DESCRIPTION, meta.optString("description"))
                put(CalendarContract.Events.EVENT_LOCATION, meta.optString("location"))
                put(CalendarContract.Events.DTSTART, meta.optLong("dtstart"))
                put(CalendarContract.Events.DTEND, meta.optLong("dtend"))
                put(CalendarContract.Events.EVENT_TIMEZONE, meta.optString("timezone").ifBlank { TimeZone.getDefault().id })
                put(CalendarContract.Events.ALL_DAY, meta.optInt("allDay", 0))
            }
            context.contentResolver.insert(CalendarContract.Events.CONTENT_URI, values)
        }
    }

    private fun restoreFile(
        session: TransferSocketSession,
        category: ContentCategory,
        displayName: String,
        mimeType: String,
        payloadSize: Long,
        onChunk: (Long) -> Unit
    ) {
        if (Build.VERSION.SDK_INT >= 29) {
            val (collection, relPath) = when (category) {
                ContentCategory.PHOTOS -> MediaStore.Images.Media.EXTERNAL_CONTENT_URI to "${Environment.DIRECTORY_PICTURES}/XperiaTransfer"
                ContentCategory.VIDEOS -> MediaStore.Video.Media.EXTERNAL_CONTENT_URI to "${Environment.DIRECTORY_MOVIES}/XperiaTransfer"
                ContentCategory.MUSIC -> MediaStore.Audio.Media.EXTERNAL_CONTENT_URI to "${Environment.DIRECTORY_MUSIC}/XperiaTransfer"
                ContentCategory.DOCUMENTS -> MediaStore.Downloads.EXTERNAL_CONTENT_URI to "${Environment.DIRECTORY_DOWNLOADS}/XperiaTransfer_Docs"
                ContentCategory.APPS -> MediaStore.Downloads.EXTERNAL_CONTENT_URI to "${Environment.DIRECTORY_DOWNLOADS}/XperiaTransfer_Apps"
                else -> MediaStore.Downloads.EXTERNAL_CONTENT_URI to "${Environment.DIRECTORY_DOWNLOADS}/XperiaTransfer"
            }
            val values = ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, displayName)
                put(MediaStore.MediaColumns.MIME_TYPE, mimeType)
                put(MediaStore.MediaColumns.RELATIVE_PATH, relPath)
                put(MediaStore.MediaColumns.IS_PENDING, 1)
            }
            val uri = context.contentResolver.insert(collection, values)
            if (uri != null) {
                runCatching {
                    context.contentResolver.openOutputStream(uri)?.use { out ->
                        session.copyPayloadTo(payloadSize, out, onChunk)
                    } ?: session.skipPayload(payloadSize)
                }
                values.clear()
                values.put(MediaStore.MediaColumns.IS_PENDING, 0)
                runCatching { context.contentResolver.update(uri, values, null, null) }
                return
            }
        }

        val fallbackDir = File(context.getExternalFilesDir(null), "XperiaTransfer/${category.id}").apply { mkdirs() }
        val outFile = File(fallbackDir, displayName)
        FileOutputStream(outFile).use { out ->
            session.copyPayloadTo(payloadSize, out, onChunk)
        }
    }
}
