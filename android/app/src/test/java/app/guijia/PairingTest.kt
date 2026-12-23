package app.guijia

import android.content.SharedPreferences
import java.lang.reflect.Proxy
import org.junit.Assert.*
import org.junit.Test

class PairingTest {
    @Test fun installerIsOneFixedReadOnlyResource() {
        val app = "app.guijia.preview"
        val uri = installerUri(app)
        assertTrue(isInstallerRequest(app, uri, "r"))
        for (bad in listOf(uri + "/../history.db", uri + "?f=home1.xml", uri + ".json", installerUri("other"))) {
            assertFalse(isInstallerRequest(app, bad, "r"))
        }
        for (mode in listOf("rw", "wa", "w", "rt")) assertFalse(isInstallerRequest(app, uri, mode))
    }

    private val state = mutableMapOf<String, Any?>(
        "peer" to "old", "trees" to setOf("DCIM/Camera"), "move" to true,
        "freed" to 1024L, "copied" to 8L, "time" to 1L, "last" to "done", "days" to 30
    )
    private val editor = Proxy.newProxyInstance(
        javaClass.classLoader, arrayOf(SharedPreferences.Editor::class.java)
    ) { proxy, method, args ->
        when (method.name) {
            "remove" -> state.remove(args[0])
            "putString", "putBoolean" -> state[args[0] as String] = args[1]
            else -> error(method.name)
        }
        proxy
    } as SharedPreferences.Editor

    @Test fun unpairDropsAlbumsAndCounters() {
        editor.changePairing(null)
        assertEquals(mapOf("move" to false, "days" to 30), state)
    }

    @Test fun pairingOverOldPreferencesDoesNotInheritAlbums() {
        state.remove("peer")
        editor.changePairing("new")
        assertEquals(mapOf("peer" to "new", "move" to false, "days" to 30), state)
    }
}
