package com.veladrop.app.net

import android.content.Context
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.math.BigInteger
import java.net.InetSocketAddress
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.MessageDigest
import java.security.PrivateKey
import java.security.SecureRandom
import java.security.Signature
import java.security.cert.Certificate
import java.security.cert.CertificateException
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.security.spec.ECGenParameterSpec
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import javax.net.ssl.HostnameVerifier
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLPeerUnverifiedException
import javax.net.ssl.SSLServerSocket
import javax.net.ssl.SSLServerSocketFactory
import javax.net.ssl.X509TrustManager

data class VelaTlsIdentity(
    val privateKey: PrivateKey,
    val certificate: X509Certificate,
    val certDer: ByteArray,
    val certFingerprint: String,
)

/**
 * 100% offline ECDSA P-256 self-signed X.509 v3 TLS manager + strict leaf SHA-256 cert pinning.
 * Uses pure Kotlin ASN.1 DER encoding + standard JDK/Android crypto APIs (zero BouncyCastle/CLI).
 */
class VelaTlsManager private constructor(
    private val keyStore: KeyStore,
    private val keyPassword: CharArray,
    val identity: VelaTlsIdentity,
) {
    val certFingerprint: String get() = identity.certFingerprint

    private val serverSslContext: SSLContext by lazy {
        val kmf = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm())
        kmf.init(keyStore, keyPassword)
        SSLContext.getInstance("TLS").apply {
            init(kmf.keyManagers, null, SecureRandom())
        }
    }

    val serverSocketFactory: SSLServerSocketFactory
        get() = serverSslContext.serverSocketFactory

    fun createServerSocket(port: Int): SSLServerSocket {
        val ss = serverSocketFactory.createServerSocket() as SSLServerSocket
        ss.reuseAddress = true
        val supported = ss.supportedProtocols.toSet()
        val preferred = listOf("TLSv1.3", "TLSv1.2").filter { supported.contains(it) }
        if (preferred.isNotEmpty()) {
            ss.enabledProtocols = preferred.toTypedArray()
        }
        ss.needClientAuth = false
        ss.wantClientAuth = false
        ss.bind(InetSocketAddress("0.0.0.0", port))
        return ss
    }

    companion object {
        private const val KEYSTORE_FILENAME = "vela-tls.p12"
        private const val KEY_ALIAS = "vela-local"
        private const val STORE_PASSWORD = "vela-local-tls-p12"
        private const val CERT_VALIDITY_YEARS = 10
        private const val RENEW_MARGIN_MS = 30L * 24L * 3600L * 1000L

        fun create(context: Context, deviceId: String): VelaTlsManager =
            fromDirectory(context.filesDir, deviceId)

        fun fromDirectory(dir: File, deviceId: String): VelaTlsManager {
            dir.mkdirs()
            val file = File(dir, KEYSTORE_FILENAME)
            val pass = STORE_PASSWORD.toCharArray()
            loadExisting(file, pass)?.let { return it }

            val fresh = generateSelfSignedIdentity("Vela-${deviceId.take(24)}")
            val ks = KeyStore.getInstance("PKCS12").apply {
                load(null, null)
                setKeyEntry(KEY_ALIAS, fresh.privateKey, pass, arrayOf<Certificate>(fresh.certificate))
            }
            val tmp = File(dir, "$KEYSTORE_FILENAME.tmp")
            FileOutputStream(tmp).use { ks.store(it, pass) }
            runCatching {
                tmp.setReadable(false, false)
                tmp.setReadable(true, true)
                tmp.setWritable(false, false)
                tmp.setWritable(true, true)
            }
            if (!tmp.renameTo(file)) {
                tmp.copyTo(file, overwrite = true)
                tmp.delete()
            }
            return VelaTlsManager(ks, pass, fresh)
        }

        private fun loadExisting(file: File, pass: CharArray): VelaTlsManager? {
            if (!file.exists() || file.length() <= 0L) return null
            return runCatching {
                val ks = KeyStore.getInstance("PKCS12")
                FileInputStream(file).use { ks.load(it, pass) }
                val key = ks.getKey(KEY_ALIAS, pass) as? PrivateKey ?: return null
                val cert = ks.getCertificate(KEY_ALIAS) as? X509Certificate ?: return null
                val now = System.currentTimeMillis()
                if (cert.notAfter.time - now < RENEW_MARGIN_MS) return null
                val der = cert.encoded
                val fp = sha256Hex(der)
                VelaTlsManager(
                    keyStore = ks,
                    keyPassword = pass,
                    identity = VelaTlsIdentity(
                        privateKey = key,
                        certificate = cert,
                        certDer = der,
                        certFingerprint = fp,
                    ),
                )
            }.getOrNull()
        }

        fun normalizeFingerprint(fp: String?): String =
            fp?.trim()?.lowercase(Locale.US)?.replace(":", "").orEmpty()

        fun isValidFingerprint(fp: String?): Boolean {
            val n = normalizeFingerprint(fp)
            return n.length == 64 && n.all { it in '0'..'9' || it in 'a'..'f' }
        }

        fun sha256Hex(bytes: ByteArray): String {
            val digest = MessageDigest.getInstance("SHA-256").digest(bytes)
            return digest.joinToString("") { "%02x".format(it) }
        }

        fun certificateFingerprint(cert: X509Certificate): String = sha256Hex(cert.encoded)

        @Throws(SSLPeerUnverifiedException::class)
        fun verifyPinnedCertificate(cert: X509Certificate?, expectedFingerprint: String) {
            val expected = normalizeFingerprint(expectedFingerprint)
            if (!isValidFingerprint(expected)) {
                throw SSLPeerUnverifiedException("TLS_PIN_MISMATCH: invalid expected fingerprint")
            }
            if (cert == null) {
                throw SSLPeerUnverifiedException("TLS_PIN_MISMATCH: missing peer certificate")
            }
            val actual = certificateFingerprint(cert)
            if (!MessageDigest.isEqual(actual.toByteArray(Charsets.US_ASCII), expected.toByteArray(Charsets.US_ASCII))) {
                throw SSLPeerUnverifiedException("TLS_PIN_MISMATCH: expected=$expected actual=$actual")
            }
        }

        fun createPinnedTrustManager(expectedFingerprint: String): X509TrustManager {
            val expected = normalizeFingerprint(expectedFingerprint)
            return object : X509TrustManager {
                override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) = Unit

                override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) {
                    val leaf = chain?.firstOrNull()
                    try {
                        verifyPinnedCertificate(leaf, expected)
                    } catch (e: SSLPeerUnverifiedException) {
                        throw CertificateException(e.message, e)
                    }
                }

                override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
            }
        }

        /**
         * Creates an SSLContext + X509TrustManager strictly pinned to the peer leaf certificate's
         * SHA-256 DER fingerprint (ignores hostname/IP SAN changes across LAN/Tailscale).
         */
        fun createPinnedSslContext(expectedFingerprint: String): Pair<SSLContext, X509TrustManager> {
            val expected = normalizeFingerprint(expectedFingerprint)
            if (!isValidFingerprint(expected)) {
                throw SSLPeerUnverifiedException("TLS_PIN_MISMATCH: invalid expected fingerprint")
            }
            val tm = createPinnedTrustManager(expected)
            val ctx = SSLContext.getInstance("TLS").apply {
                init(null, arrayOf(tm), SecureRandom())
            }
            return ctx to tm
        }

        fun createPinnedHostnameVerifier(expectedFingerprint: String): HostnameVerifier {
            val expected = normalizeFingerprint(expectedFingerprint)
            return HostnameVerifier { _, session ->
                val leaf = runCatching { session.peerCertificates?.firstOrNull() as? X509Certificate }.getOrNull()
                    ?: return@HostnameVerifier false
                val actual = certificateFingerprint(leaf)
                isValidFingerprint(expected) &&
                    MessageDigest.isEqual(actual.toByteArray(Charsets.US_ASCII), expected.toByteArray(Charsets.US_ASCII))
            }
        }

        fun isPinMismatchError(err: Throwable?): Boolean {
            var cur = err
            var depth = 0
            while (cur != null && depth < 10) {
                if (cur is SSLPeerUnverifiedException) return true
                if (cur.message?.contains("TLS_PIN_MISMATCH", ignoreCase = true) == true) return true
                cur = cur.cause
                depth++
            }
            return false
        }

        fun generateSelfSignedIdentity(commonName: String = "Vela Local Peer"): VelaTlsIdentity {
            val kpg = KeyPairGenerator.getInstance("EC")
            kpg.initialize(ECGenParameterSpec("secp256r1"), SecureRandom())
            val keyPair: KeyPair = kpg.generateKeyPair()

            val now = System.currentTimeMillis()
            val notBefore = Date(now - 5L * 60L * 1000L)
            val cal = Calendar.getInstance(TimeZone.getTimeZone("UTC")).apply {
                timeInMillis = now
                add(Calendar.YEAR, CERT_VALIDITY_YEARS)
            }
            val notAfter = cal.time

            val serialBytes = ByteArray(16).also { SecureRandom().nextBytes(it) }
            serialBytes[0] = (serialBytes[0].toInt() and 0x7F).toByte()
            if (serialBytes[0].toInt() == 0) serialBytes[0] = 1
            val serial = BigInteger(1, serialBytes)

            val ecdsaSha256Alg = derSequence(derOid(intArrayOf(1, 2, 840, 10045, 4, 3, 2)))
            val dn = derSequence(
                derSet(
                    derSequence(
                        derOid(intArrayOf(2, 5, 4, 3)),
                        derUtf8String(commonName.ifBlank { "Vela Local Peer" }),
                    ),
                ),
            )
            val validity = derSequence(derTime(notBefore), derTime(notAfter))
            val spki = keyPair.public.encoded

            val extBasicConstraints = derSequence(
                derOid(intArrayOf(2, 5, 29, 19)),
                derBoolean(true),
                derOctetString(derSequence()),
            )
            val extKeyUsage = derSequence(
                derOid(intArrayOf(2, 5, 29, 15)),
                derBoolean(true),
                derOctetString(derBitString(byteArrayOf(0x80.toByte()), unusedBits = 7)),
            )
            val extEku = derSequence(
                derOid(intArrayOf(2, 5, 29, 37)),
                derOctetString(
                    derSequence(
                        derOid(intArrayOf(1, 3, 6, 1, 5, 5, 7, 3, 1)),
                        derOid(intArrayOf(1, 3, 6, 1, 5, 5, 7, 3, 2)),
                    ),
                ),
            )
            val extSan = derSequence(
                derOid(intArrayOf(2, 5, 29, 17)),
                derOctetString(
                    derSequence(
                        derTag(0x82, "vela.local".toByteArray(Charsets.US_ASCII)),
                        derTag(0x87, byteArrayOf(127, 0, 0, 1)),
                    ),
                ),
            )
            val extensions = derExplicit(
                3,
                derSequence(extBasicConstraints, extKeyUsage, extEku, extSan),
            )

            val tbsCert = derSequence(
                derExplicit(0, derInteger(BigInteger.valueOf(2))),
                derInteger(serial),
                ecdsaSha256Alg,
                dn,
                validity,
                dn,
                spki,
                extensions,
            )

            val sig = Signature.getInstance("SHA256withECDSA").apply {
                initSign(keyPair.private, SecureRandom())
                update(tbsCert)
            }.sign()

            val certDer = derSequence(
                tbsCert,
                ecdsaSha256Alg,
                derBitString(sig, unusedBits = 0),
            )

            val x509 = CertificateFactory.getInstance("X.509")
                .generateCertificate(ByteArrayInputStream(certDer)) as X509Certificate
            x509.verify(keyPair.public)
            val encoded = x509.encoded
            return VelaTlsIdentity(
                privateKey = keyPair.private,
                certificate = x509,
                certDer = encoded,
                certFingerprint = sha256Hex(encoded),
            )
        }

        private fun derLength(len: Int): ByteArray {
            if (len < 0x80) return byteArrayOf(len.toByte())
            val tmp = ByteArrayOutputStream()
            var rem = len
            val rev = mutableListOf<Byte>()
            while (rem > 0) {
                rev += (rem and 0xFF).toByte()
                rem = rem ushr 8
            }
            tmp.write(0x80 or rev.size)
            for (i in rev.lastIndex downTo 0) tmp.write(rev[i].toInt())
            return tmp.toByteArray()
        }

        private fun derTag(tag: Int, content: ByteArray): ByteArray {
            val out = ByteArrayOutputStream(content.size + 6)
            out.write(tag)
            out.write(derLength(content.size))
            out.write(content)
            return out.toByteArray()
        }

        private fun derSequence(vararg items: ByteArray): ByteArray {
            val body = ByteArrayOutputStream()
            for (item in items) body.write(item)
            return derTag(0x30, body.toByteArray())
        }

        private fun derSet(vararg items: ByteArray): ByteArray {
            val body = ByteArrayOutputStream()
            for (item in items) body.write(item)
            return derTag(0x31, body.toByteArray())
        }

        private fun derExplicit(tagNum: Int, inner: ByteArray): ByteArray =
            derTag(0xA0 or tagNum, inner)

        private fun derInteger(value: BigInteger): ByteArray =
            derTag(0x02, value.toByteArray())

        private fun derBoolean(value: Boolean): ByteArray =
            derTag(0x01, byteArrayOf(if (value) 0xFF.toByte() else 0x00))

        private fun derOctetString(bytes: ByteArray): ByteArray =
            derTag(0x04, bytes)

        private fun derBitString(bytes: ByteArray, unusedBits: Int = 0): ByteArray {
            val out = ByteArray(bytes.size + 1)
            out[0] = unusedBits.toByte()
            System.arraycopy(bytes, 0, out, 1, bytes.size)
            return derTag(0x03, out)
        }

        private fun derUtf8String(value: String): ByteArray =
            derTag(0x0C, value.toByteArray(Charsets.UTF_8))

        private fun derOid(nodes: IntArray): ByteArray {
            require(nodes.size >= 2)
            val body = ByteArrayOutputStream()
            body.write(nodes[0] * 40 + nodes[1])
            for (i in 2 until nodes.size) {
                var v = nodes[i]
                if (v == 0) {
                    body.write(0)
                    continue
                }
                val chunks = mutableListOf<Int>()
                while (v > 0) {
                    chunks += (v and 0x7F)
                    v = v ushr 7
                }
                for (c in chunks.lastIndex downTo 0) {
                    val b = if (c > 0) (chunks[c] or 0x80) else chunks[c]
                    body.write(b)
                }
            }
            return derTag(0x06, body.toByteArray())
        }

        private fun derTime(date: Date): ByteArray {
            val cal = Calendar.getInstance(TimeZone.getTimeZone("UTC")).apply { time = date }
            val year = cal.get(Calendar.YEAR)
            val month = cal.get(Calendar.MONTH) + 1
            val day = cal.get(Calendar.DAY_OF_MONTH)
            val hour = cal.get(Calendar.HOUR_OF_DAY)
            val min = cal.get(Calendar.MINUTE)
            val sec = cal.get(Calendar.SECOND)
            return if (year in 1950..2049) {
                val s = String.format(Locale.US, "%02d%02d%02d%02d%02d%02dZ", year % 100, month, day, hour, min, sec)
                derTag(0x17, s.toByteArray(Charsets.US_ASCII))
            } else {
                val s = String.format(Locale.US, "%04d%02d%02d%02d%02d%02dZ", year, month, day, hour, min, sec)
                derTag(0x18, s.toByteArray(Charsets.US_ASCII))
            }
        }
    }
}
