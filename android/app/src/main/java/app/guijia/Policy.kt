package app.guijia

import java.time.LocalDate
import java.time.ZoneId
import java.util.Locale

internal val albums =
    linkedMapOf(
        "相机" to "Camera",
        "截屏" to "Screenshots",
        "微信图片" to "WeiXin",
        "视频" to "Movies",
        "其他图片" to "Pictures",
        "下载图片" to "Download",
    )

internal data class Stamp(val modified: Long, val size: Long, val removed: Boolean)

internal fun shouldProcess(
    previous: Stamp?,
    audit: Boolean,
    move: Boolean,
    deletable: Boolean,
): Boolean = audit || previous == null || (!previous.removed && move && deletable)

private val formats =
    setOf(
        "jpg",
        "jpeg",
        "png",
        "heic",
        "heif",
        "webp",
        "gif",
        "avif",
        "dng",
        "mp4",
        "mov",
        "m4v",
        "3gp",
        "mkv",
        "webm",
        "avi",
    )
private val datePattern = Regex("""(?<!\d)(20\d{2})[-_]?([01]\d)[-_]?([0-3]\d)""")

internal fun eligible(
    name: String,
    size: Long,
    modified: Long,
    before: Long,
    zone: ZoneId = ZoneId.systemDefault(),
): Boolean {
    if (size !in 1L..(128L shl 30) || modified !in 1L until before) return false
    if (
        name.startsWith('.') ||
            name.any {
                it < ' ' ||
                    it == '\u007f' ||
                    it in "<>:\"/\\|?*" ||
                    it in '\u202a'..'\u202e' ||
                    it in '\u2066'..'\u2069'
            }
    )
        return false
    if (name.substringAfterLast('.', "").lowercase(Locale.ROOT) !in formats) return false
    for (m in datePattern.findAll(name)) {
        val (year, month, day) = m.destructured
        val stamp =
            runCatching {
                    LocalDate.of(year.toInt(), month.toInt(), day.toInt())
                        .atStartOfDay(zone)
                        .toInstant()
                        .toEpochMilli()
                }
                .getOrNull()
        if (stamp != null && stamp >= before) return false
    }
    return true
}

internal fun keepDays(mode: String, days: Int, free: Long, total: Long): Int {
    val low = total > 0 && free.toDouble() / total < 0.20
    return when (mode) {
        "低空间" -> if (low) 7 else -1
        "智能" -> if (low) minOf(7, days) else days
        else -> days
    }
}

internal fun localIP(host: String): Boolean {
    val p = host.split(".")
    if (
        p.size != 4 ||
            p.any {
                it.isEmpty() ||
                    it.length > 3 ||
                    it.toIntOrNull() !in 0..255 ||
                    it.toInt().toString() != it
            }
    )
        return false
    return p[0] == "10" || p[0] == "192" && p[1] == "168" || p[0] == "172" && p[1].toInt() in 16..31
}

internal fun Long.human(): String {
    var unit = 0
    var v = toDouble()
    while (v >= 1024 && unit < 4) {
        v /= 1024
        unit++
    }
    return if (unit == 0) "$this B"
    else String.format(Locale.ROOT, "%.1f %s", v, listOf("B", "KB", "MB", "GB", "TB")[unit])
}
