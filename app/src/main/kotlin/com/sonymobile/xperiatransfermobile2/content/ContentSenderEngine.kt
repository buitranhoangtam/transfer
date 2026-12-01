package com.sonymobile.xperiatransfermobile2.content

import android.content.ContentUris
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
import com.sonymobile.xperiatransfermobile2.communication.TransferPacketType
import com.sonymobile.xperiatransfermobile2.communication.TransferSocketSession
import com.sonymobile.xperiatransfermobile2.model.CategorySummary
import com.sonymobile.xperiatransfermobile2.model.ContentCategory
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileInputStream

class ContentSenderEngine(private val context: Context) {

    fun sendSelectedCategories(
        session: TransferSocketSession,
        selected: List<CategorySummary>,
        isCancelled: () -> Boolean,
        onProgress: (category: ContentCategory, itemName: String, deltaBytes: Long, itemIncrement: Int) -> Unit
    ) {
        val manifestArray = JSONArray()
        var grandTotal = 0L
        selected.forEach { cat ->
            grandTotal += cat.totalBytes
            manifestArray.put(JSONObject().apply {
                put("id", cat.category.id)
                put("count", cat.itemCount)
                put("bytes", cat.totalBytes)
            })
        }
        session.sendJsonPacket(
            TransferPacketType.MANIFEST,
            JSONObject().apply {
                put("totalBytes", grandTotal)
                put("categories", manifestArray)
            }
        )

        for (summary in selected) {
            if (isCancelled()) break
            when (summary.category) {
                ContentCategory.CONTACTS -> sendContacts(session, isCancelled, onProgress)
                ContentCategory.CALL_LOG -> sendCallLog(session, isCancelled, onProgress)
                ContentCategory.SMS -> sendSms(session, isCancelled, onProgress)
                ContentCategory.CALENDAR -> sendCalendar(session, isCancelled, onProgress)
                ContentCategory.PHOTOS -> sendMedia(session, ContentCategory.PHOTOS, MediaStore.Images.Media.EXTERNAL_CONTENT_URI, isCancelled, onProgress)
                ContentCategory.VIDEOS -> sendMedia(session, ContentCategory.VIDEOS, MediaStore.Video.Media.EXTERNAL_CONTENT_URI, isCancelled, onProgress)
                ContentCategory.MUSIC -> sendMedia(session, ContentCategory.MUSIC, MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, isCancelled, onProgress)
                ContentCategory.DOCUMENTS -> if (Build.VERSION.SDK_INT >= 29) {
                    sendMedia(session, ContentCategory.DOCUMENTS, MediaStore.Downloads.EXTERNAL_CONTENT_URI, isCancelled, onProgress)
                }
                ContentCategory.APPS -> sendApps(session, isCancelled, onProgress)
            }
            session.sendJsonPacket(
                TransferPacketType.CATEGORY_DONE,
                JSONObject().put("category", summary.category.id)
            )
        }

        if (!isCancelled()) {
            session.sendJsonPacket(TransferPacketType.ALL_DONE, JSONObject())
        }
    }

    private fun sendContacts(
        session: TransferSocketSession,
        isCancelled: () -> Boolean,
        onProgress: (ContentCategory, String, Long, Int) -> Unit
    ) {
        val cr = context.contentResolver
        runCatching {
            cr.query(
                ContactsContract.Contacts.CONTENT_URI,
                arrayOf(ContactsContract.Contacts._ID, ContactsContract.Contacts.DISPLAY_NAME_PRIMARY),
                null, null, null
            )?.use { c ->
                val idIdx = c.getColumnIndexOrThrow(ContactsContract.Contacts._ID)
                val nameIdx = c.getColumnIndexOrThrow(ContactsContract.Contacts.DISPLAY_NAME_PRIMARY)
                while (c.moveToNext() && !isCancelled()) {
                    val contactId = c.getString(idIdx)
                    val displayName = c.getString(nameIdx).orEmpty()
                    val phones = JSONArray()
                    cr.query(
                        ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
                        arrayOf(ContactsContract.CommonDataKinds.Phone.NUMBER, ContactsContract.CommonDataKinds.Phone.TYPE),
                        "${ContactsContract.CommonDataKinds.Phone.CONTACT_ID} = ?",
                        arrayOf(contactId), null
                    )?.use { pc ->
                        val numIdx = pc.getColumnIndexOrThrow(ContactsContract.CommonDataKinds.Phone.NUMBER)
                        val typeIdx = pc.getColumnIndexOrThrow(ContactsContract.CommonDataKinds.Phone.TYPE)
                        while (pc.moveToNext()) {
                            phones.put(JSONObject().apply {
                                put("number", pc.getString(numIdx).orEmpty())
                                put("type", pc.getInt(typeIdx))
                            })
                        }
                    }

                    val emails = JSONArray()
                    cr.query(
                        ContactsContract.CommonDataKinds.Email.CONTENT_URI,
                        arrayOf(ContactsContract.CommonDataKinds.Email.ADDRESS, ContactsContract.CommonDataKinds.Email.TYPE),
                        "${ContactsContract.CommonDataKinds.Email.CONTACT_ID} = ?",
                        arrayOf(contactId), null
                    )?.use { ec ->
                        val addrIdx = ec.getColumnIndexOrThrow(ContactsContract.CommonDataKinds.Email.ADDRESS)
                        val typeIdx = ec.getColumnIndexOrThrow(ContactsContract.CommonDataKinds.Email.TYPE)
                        while (ec.moveToNext()) {
                            emails.put(JSONObject().apply {
                                put("address", ec.getString(addrIdx).orEmpty())
                                put("type", ec.getInt(typeIdx))
                            })
                        }
                    }

                    val meta = JSONObject().apply {
                        put("category", ContentCategory.CONTACTS.id)
                        put("name", displayName)
                        put("phones", phones)
                        put("emails", emails)
                    }
                    session.sendJsonPacket(TransferPacketType.ITEM_JSON, meta)
                    onProgress(ContentCategory.CONTACTS, displayName.ifBlank { "Contact" }, 512L, 1)
                }
            }
        }
    }

    private fun sendCallLog(
        session: TransferSocketSession,
        isCancelled: () -> Boolean,
        onProgress: (ContentCategory, String, Long, Int) -> Unit
    ) {
        runCatching {
            val proj = arrayOf(
                CallLog.Calls.NUMBER,
                CallLog.Calls.DATE,
                CallLog.Calls.DURATION,
                CallLog.Calls.TYPE,
                CallLog.Calls.CACHED_NAME
            )
            context.contentResolver.query(CallLog.Calls.CONTENT_URI, proj, null, null, null)?.use { c ->
                val numIdx = c.getColumnIndexOrThrow(CallLog.Calls.NUMBER)
                val dateIdx = c.getColumnIndexOrThrow(CallLog.Calls.DATE)
                val durIdx = c.getColumnIndexOrThrow(CallLog.Calls.DURATION)
                val typeIdx = c.getColumnIndexOrThrow(CallLog.Calls.TYPE)
                val nameIdx = c.getColumnIndexOrThrow(CallLog.Calls.CACHED_NAME)
                while (c.moveToNext() && !isCancelled()) {
                    val number = c.getString(numIdx).orEmpty()
                    val meta = JSONObject().apply {
                        put("category", ContentCategory.CALL_LOG.id)
                        put("number", number)
                        put("date", c.getLong(dateIdx))
                        put("duration", c.getLong(durIdx))
                        put("type", c.getInt(typeIdx))
                        put("cachedName", c.getString(nameIdx).orEmpty())
                    }
                    session.sendJsonPacket(TransferPacketType.ITEM_JSON, meta)
                    onProgress(ContentCategory.CALL_LOG, number, 256L, 1)
                }
            }
        }
    }

    private fun sendSms(
        session: TransferSocketSession,
        isCancelled: () -> Boolean,
        onProgress: (ContentCategory, String, Long, Int) -> Unit
    ) {
        runCatching {
            val proj = arrayOf(
                Telephony.Sms.ADDRESS,
                Telephony.Sms.BODY,
                Telephony.Sms.DATE,
                Telephony.Sms.TYPE,
                Telephony.Sms.READ
            )
            context.contentResolver.query(Telephony.Sms.CONTENT_URI, proj, null, null, null)?.use { c ->
                val addrIdx = c.getColumnIndexOrThrow(Telephony.Sms.ADDRESS)
                val bodyIdx = c.getColumnIndexOrThrow(Telephony.Sms.BODY)
                val dateIdx = c.getColumnIndexOrThrow(Telephony.Sms.DATE)
                val typeIdx = c.getColumnIndexOrThrow(Telephony.Sms.TYPE)
                val readIdx = c.getColumnIndexOrThrow(Telephony.Sms.READ)
                while (c.moveToNext() && !isCancelled()) {
                    val addr = c.getString(addrIdx).orEmpty()
                    val meta = JSONObject().apply {
                        put("category", ContentCategory.SMS.id)
                        put("address", addr)
                        put("body", c.getString(bodyIdx).orEmpty())
                        put("date", c.getLong(dateIdx))
                        put("type", c.getInt(typeIdx))
                        put("read", c.getInt(readIdx))
                    }
                    session.sendJsonPacket(TransferPacketType.ITEM_JSON, meta)
                    onProgress(ContentCategory.SMS, addr, 384L, 1)
                }
            }
        }
    }

    private fun sendCalendar(
        session: TransferSocketSession,
        isCancelled: () -> Boolean,
        onProgress: (ContentCategory, String, Long, Int) -> Unit
    ) {
        runCatching {
            val proj = arrayOf(
                CalendarContract.Events.TITLE,
                CalendarContract.Events.DESCRIPTION,
                CalendarContract.Events.EVENT_LOCATION,
                CalendarContract.Events.DTSTART,
                CalendarContract.Events.DTEND,
                CalendarContract.Events.EVENT_TIMEZONE,
                CalendarContract.Events.ALL_DAY
            )
            context.contentResolver.query(CalendarContract.Events.CONTENT_URI, proj, null, null, null)?.use { c ->
                val titleIdx = c.getColumnIndexOrThrow(CalendarContract.Events.TITLE)
                val descIdx = c.getColumnIndexOrThrow(CalendarContract.Events.DESCRIPTION)
                val locIdx = c.getColumnIndexOrThrow(CalendarContract.Events.EVENT_LOCATION)
                val startIdx = c.getColumnIndexOrThrow(CalendarContract.Events.DTSTART)
                val endIdx = c.getColumnIndexOrThrow(CalendarContract.Events.DTEND)
                val tzIdx = c.getColumnIndexOrThrow(CalendarContract.Events.EVENT_TIMEZONE)
                val allDayIdx = c.getColumnIndexOrThrow(CalendarContract.Events.ALL_DAY)
                while (c.moveToNext() && !isCancelled()) {
                    val title = c.getString(titleIdx).orEmpty()
                    val meta = JSONObject().apply {
                        put("category", ContentCategory.CALENDAR.id)
                        put("title", title)
                        put("description", c.getString(descIdx).orEmpty())
                        put("location", c.getString(locIdx).orEmpty())
                        put("dtstart", c.getLong(startIdx))
                        put("dtend", c.getLong(endIdx))
                        put("timezone", c.getString(tzIdx).orEmpty())
                        put("allDay", c.getInt(allDayIdx))
                    }
                    session.sendJsonPacket(TransferPacketType.ITEM_JSON, meta)
                    onProgress(ContentCategory.CALENDAR, title.ifBlank { "Event" }, 384L, 1)
                }
            }
        }
    }

    private fun sendMedia(
        session: TransferSocketSession,
        category: ContentCategory,
        uri: Uri,
        isCancelled: () -> Boolean,
        onProgress: (ContentCategory, String, Long, Int) -> Unit
    ) {
        runCatching {
            val proj = arrayOf(
                MediaStore.MediaColumns._ID,
                MediaStore.MediaColumns.DISPLAY_NAME,
                MediaStore.MediaColumns.MIME_TYPE,
                MediaStore.MediaColumns.SIZE
            )
            context.contentResolver.query(uri, proj, null, null, null)?.use { c ->
                val idIdx = c.getColumnIndexOrThrow(MediaStore.MediaColumns._ID)
                val nameIdx = c.getColumnIndexOrThrow(MediaStore.MediaColumns.DISPLAY_NAME)
                val mimeIdx = c.getColumnIndexOrThrow(MediaStore.MediaColumns.MIME_TYPE)
                val sizeIdx = c.getColumnIndexOrThrow(MediaStore.MediaColumns.SIZE)
                while (c.moveToNext() && !isCancelled()) {
                    val id = c.getLong(idIdx)
                    val name = c.getString(nameIdx) ?: "file_$id"
                    val mime = c.getString(mimeIdx) ?: "application/octet-stream"
                    val size = c.getLong(sizeIdx).coerceAtLeast(0L)
                    if (size <= 0L) continue
                    val itemUri = ContentUris.withAppendedId(uri, id)
                    runCatching {
                        context.contentResolver.openInputStream(itemUri)?.use { stream ->
                            val meta = JSONObject().apply {
                                put("category", category.id)
                                put("displayName", name)
                                put("mimeType", mime)
                            }
                            session.sendStreamPacket(
                                TransferPacketType.ITEM_FILE,
                                meta,
                                size,
                                stream
                            ) { delta ->
                                onProgress(category, name, delta, 0)
                            }
                            onProgress(category, name, 0L, 1)
                        }
                    }
                }
            }
        }
    }

    private fun sendApps(
        session: TransferSocketSession,
        isCancelled: () -> Boolean,
        onProgress: (ContentCategory, String, Long, Int) -> Unit
    ) {
        runCatching {
            val pm = context.packageManager
            val apps = if (Build.VERSION.SDK_INT >= 33) {
                pm.getInstalledApplications(PackageManager.ApplicationInfoFlags.of(0L))
            } else {
                @Suppress("DEPRECATION")
                pm.getInstalledApplications(0)
            }
            for (app in apps) {
                if (isCancelled()) break
                if ((app.flags and ApplicationInfo.FLAG_SYSTEM) != 0) continue
                if (app.packageName == context.packageName) continue
                val file = File(app.sourceDir)
                if (!file.exists() || !file.canRead()) continue
                val label = pm.getApplicationLabel(app).toString()
                val fileName = "${label.replace(Regex("[^a-zA-Z0-9._-]"), "_")}_${app.packageName}.apk"
                FileInputStream(file).use { stream ->
                    val meta = JSONObject().apply {
                        put("category", ContentCategory.APPS.id)
                        put("displayName", fileName)
                        put("mimeType", "application/vnd.android.package-archive")
                    }
                    session.sendStreamPacket(
                        TransferPacketType.ITEM_FILE,
                        meta,
                        file.length(),
                        stream
                    ) { delta ->
                        onProgress(ContentCategory.APPS, label, delta, 0)
                    }
                    onProgress(ContentCategory.APPS, label, 0L, 1)
                }
            }
        }
    }
}
