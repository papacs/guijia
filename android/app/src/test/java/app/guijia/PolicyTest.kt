package app.guijia

import java.time.LocalDate
import java.time.ZoneOffset
import org.junit.Assert.*
import org.junit.Test

class PolicyTest {
    @Test
    fun restoredFilesStayAndAuditIgnoresCache() {
        val archived = Stamp(1, 100, false)
        val restored = Stamp(1, 100, true)
        assertTrue(shouldProcess(null, false, false, false))
        assertFalse(shouldProcess(archived, false, false, true))
        assertFalse(shouldProcess(archived, false, true, false))
        assertTrue(shouldProcess(archived, false, true, true))
        assertFalse(shouldProcess(restored, false, true, true))
        assertTrue(shouldProcess(restored, true, true, true))
    }

    private val zone = ZoneOffset.ofHours(8)
    private val limit = LocalDate.of(2026, 5, 1).atStartOfDay(zone).toInstant().toEpochMilli()

    private fun allowed(name: String, modified: Long = limit - 1, size: Long = 128) =
        eligible(name, size, modified, limit, zone)

    @Test
    fun privateAddressOnly() {
        listOf("192.168.1.3", "10.0.0.11", "172.16.0.1", "172.31.255.254").forEach {
            assertTrue(it, localIP(it))
        }
        listOf(
                "127.0.0.1",
                "8.8.8.8",
                "172.32.0.1",
                "192.168.1.300",
                "10.1.2.0/24",
                "10.1.2.03",
                "10.1.2.-1",
                "10.0",
                "test",
            )
            .forEach { assertFalse(it, localIP(it)) }
    }

    @Test
    fun conservativeDates() {
        assertTrue(allowed("IMG_20260430_235959.JPEG"))
        assertFalse(allowed("a.mp4", limit))
        assertFalse(allowed("IMG_20260501_000000.jpg"))
        assertFalse(allowed("Screen_2026-05-02.png"))
        assertFalse(allowed("VID_2026_05_02.MP4"))
        assertFalse(allowed("a.jpg", 0))
    }

    @Test
    fun rejectHiddenAndNonMedia() {
        listOf(
                ".x.jpg",
                "abc.txt",
                "a/b.jpg",
                "x.jpg.exe",
                "x\\a.png",
                "ab\u202ejpg.mp4",
                "a:secret.png",
                "ab\u007f.jpg",
            )
            .forEach { assertFalse(it, allowed(it)) }
        assertFalse(allowed("a.jpg", size = 0))
        assertFalse(allowed("a.mp4", size = (128L shl 30) + 1))
        assertTrue(allowed("回家.MOV"))
    }

    @Test
    fun lowSpaceRule() {
        assertEquals(30, keepDays("智能", 30, 20, 100))
        assertEquals(7, keepDays("智能", 30, 19, 100))
        assertEquals(-1, keepDays("低空间", 30, 20, 100))
        assertEquals(7, keepDays("低空间", 30, 19, 100))
        assertEquals(90, keepDays("按时间", 90, 1, 100))
        assertEquals(-1, keepDays("低空间", 30, 0, 0))
    }
}
