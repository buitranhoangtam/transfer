package com.sonymobile.xperiatransfermobile2.model

import androidx.annotation.DrawableRes
import com.sonymobile.xperiatransfermobile2.R

enum class TransferRole {
    SENDER,
    RECEIVER
}

enum class ContentCategory(
    val id: String,
    val displayName: String,
    @DrawableRes val iconRes: Int
) {
    CONTACTS("contacts", "Contacts", R.drawable.ic_contacts),
    CALL_LOG("call_log", "Call log", R.drawable.ic_calllog),
    SMS("sms", "Messages (SMS)", R.drawable.ic_documents),
    CALENDAR("calendar", "Calendar", R.drawable.ic_calendar),
    PHOTOS("photos", "Photos", R.drawable.ic_photos),
    VIDEOS("videos", "Videos", R.drawable.ic_photos),
    MUSIC("music", "Music", R.drawable.ic_music),
    DOCUMENTS("documents", "Documents", R.drawable.ic_documents),
    APPS("apps", "Apps (APK)", R.drawable.ill_app_icon);

    companion object {
        fun fromId(id: String): ContentCategory? = entries.firstOrNull { it.id == id }
    }
}

data class CategorySummary(
    val category: ContentCategory,
    val itemCount: Int,
    val totalBytes: Long,
    var selected: Boolean = itemCount > 0,
    var processedCount: Int = 0,
    var processedBytes: Long = 0L,
    var statusText: String = ""
)

data class PeerDevice(
    val id: String,
    val name: String,
    val address: String,
    val isWifiDirect: Boolean,
    val port: Int = 49152
)

enum class TransferPhase {
    IDLE,
    WAITING_CONNECTION,
    CONNECTED,
    EXTRACTING,
    TRANSFERRING,
    RESTORING,
    COMPLETED,
    FAILED,
    CANCELLED
}

data class TransferProgressState(
    val phase: TransferPhase = TransferPhase.IDLE,
    val peerName: String = "",
    val currentCategory: ContentCategory? = null,
    val currentItemName: String = "",
    val bytesTransferred: Long = 0L,
    val totalBytes: Long = 0L,
    val speedBytesPerSec: Long = 0L,
    val categories: List<CategorySummary> = emptyList(),
    val errorMessage: String? = null
) {
    val percent: Int
        get() = if (totalBytes > 0L) ((bytesTransferred * 100L) / totalBytes).toInt().coerceIn(0, 100) else 0
}

fun formatBytes(bytes: Long): String {
    if (bytes < 1024L) return "$bytes B"
    val kb = bytes / 1024.0
    if (kb < 1024.0) return String.format("%.1f KB", kb)
    val mb = kb / 1024.0
    if (mb < 1024.0) return String.format("%.1f MB", mb)
    val gb = mb / 1024.0
    return String.format("%.2f GB", gb)
}
