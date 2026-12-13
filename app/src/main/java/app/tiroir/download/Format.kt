package app.tiroir.download

import java.util.Locale

fun formatMb(bytes: Long): String = String.format(Locale.getDefault(), "%.1f", bytes / 1_048_576.0)

fun formatSize(bytes: Long): String = when {
    bytes >= 1_048_576 -> formatMb(bytes) + " Mo"
    bytes >= 1024 -> String.format(Locale.getDefault(), "%.0f Ko", bytes / 1024.0)
    else -> "$bytes o"
}

/** « 3.2 / 12.0 Mo · 1.4 Mo/s » (total omis s'il est inconnu). */
fun progressText(a: ActiveDownload): String {
    val sizes = if (a.totalBytes > 0) "${formatMb(a.doneBytes)} / ${formatMb(a.totalBytes)} Mo" else "${formatMb(a.doneBytes)} Mo"
    val speed = if (a.speedBytesPerSec > 0) " · ${formatMb(a.speedBytesPerSec)} Mo/s" else ""
    return sizes + speed
}
