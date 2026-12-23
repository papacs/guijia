package app.guijia

import java.security.KeyStore
import java.security.MessageDigest
import java.security.cert.CertificateException
import javax.net.ssl.TrustManagerFactory
import javax.net.ssl.X509TrustManager
import org.junit.Assert.assertThrows
import org.junit.Test

class PinTest {
    @Test
    fun exactLeafRequiredEvenForLocallyTrustedCertificates() {
        val factory = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm())
        factory.init(null as KeyStore?)
        val certificates =
            factory.trustManagers
                .filterIsInstance<X509TrustManager>()
                .flatMap { it.acceptedIssuers.toList() }
                .filter { runCatching { it.checkValidity() }.isSuccess }
                .distinctBy { it.serialNumber }
        val pin = MessageDigest.getInstance("SHA-256").digest(certificates[0].encoded).hex()
        val checker = Pinned(pin)
        checker.checkServerTrusted(arrayOf(certificates[0]), "UNKNOWN")
        assertThrows(CertificateException::class.java) {
            checker.checkServerTrusted(arrayOf(certificates[1], certificates[0]), "UNKNOWN")
        }
        assertThrows(CertificateException::class.java) {
            checker.checkServerTrusted(emptyArray(), "UNKNOWN")
        }
    }
}
