package io.github.mouse233.localsendkotlin.security

import android.content.Context
import android.annotation.SuppressLint
import android.util.Base64
import android.util.Log
import org.bouncycastle.asn1.x500.X500Name
import org.bouncycastle.cert.jcajce.JcaX509CertificateConverter
import org.bouncycastle.cert.jcajce.JcaX509v3CertificateBuilder
import org.bouncycastle.operator.jcajce.JcaContentSignerBuilder
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.math.BigInteger
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.MessageDigest
import java.security.PrivateKey
import java.security.SecureRandom
import java.security.cert.X509Certificate
import java.security.cert.CertificateException
import java.util.Date
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.KeyManager
import javax.net.ssl.SSLContext
import javax.net.ssl.TrustManager
import javax.net.ssl.X509TrustManager
import javax.net.ssl.X509KeyManager

/** A self-signed TLS identity generated once and retained across application launches. */
class TlsIdentity(context: Context) {

    private val appContext = context.applicationContext
    private val password: CharArray = password().toCharArray()
    private val keyStore: KeyStore = loadOrCreateKeyStore()
    private val certificate: X509Certificate = keyStore.getCertificate(ALIAS) as X509Certificate

    val fingerprint: String = certificateFingerprint(certificate)
    val trustManager: X509TrustManager = AcceptAnyTrustManager

    fun trustManagerFor(expectedPeerFingerprint: String?): X509TrustManager =
        expectedPeerFingerprint?.let(::PinnedTrustManager) ?: AcceptAnyTrustManager

    fun createSslContext(expectedPeerFingerprint: String? = null): SSLContext {
        val keyManagerFactory = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm())
        keyManagerFactory.init(keyStore, password)
        return SSLContext.getInstance("TLS").apply {
            val peerTrustManager = trustManagerFor(expectedPeerFingerprint)
            init(forceLocalSendAlias(keyManagerFactory.keyManagers), arrayOf<TrustManager>(peerTrustManager), SecureRandom())
        }
    }

    /** Android's default key manager may decline a self-signed client certificate. */
    private fun forceLocalSendAlias(keyManagers: Array<KeyManager>): Array<KeyManager> = keyManagers.map { manager ->
        if (manager !is X509KeyManager) return@map manager
        object : X509KeyManager {
            override fun chooseClientAlias(keyType: Array<String>, issuers: Array<java.security.Principal>?, socket: java.net.Socket?): String = ALIAS
            override fun chooseServerAlias(keyType: String, issuers: Array<java.security.Principal>?, socket: java.net.Socket?): String = ALIAS
            override fun getClientAliases(keyType: String, issuers: Array<java.security.Principal>?): Array<String> = arrayOf(ALIAS)
            override fun getServerAliases(keyType: String, issuers: Array<java.security.Principal>?): Array<String> = arrayOf(ALIAS)
            override fun getCertificateChain(alias: String?): Array<X509Certificate>? = manager.getCertificateChain(ALIAS)
            override fun getPrivateKey(alias: String?) = manager.getPrivateKey(ALIAS)
        }
    }.toTypedArray()

    private fun loadOrCreateKeyStore(): KeyStore {
        val file = File(appContext.filesDir, KEY_STORE_FILE)
        if (file.exists()) {
            try {
                val existing = KeyStore.getInstance("PKCS12")
                FileInputStream(file).use { existing.load(it, password) }
                if (existing.getCertificate(ALIAS) is X509Certificate &&
                    existing.getKey(ALIAS, password) is PrivateKey
                ) return existing
                Log.w(TAG, "The TLS identity is incomplete; generating a new one")
            } catch (exception: Exception) {
                Log.w(TAG, "Unable to load the TLS identity; generating a new one", exception)
            }
            preserveUnreadableKeyStore(file)
        }

        // Some Android PKCS12 providers retain state from a failed load.
        val store = KeyStore.getInstance("PKCS12").apply { load(null, password) }
        val generator = KeyPairGenerator.getInstance("RSA")
        generator.initialize(KEY_SIZE_BITS)
        val keyPair = generator.generateKeyPair()
        val certificate = createCertificate(keyPair.private, keyPair.public)
        store.setEntry(
            ALIAS,
            KeyStore.PrivateKeyEntry(keyPair.private, arrayOf<java.security.cert.Certificate>(certificate)),
            KeyStore.PasswordProtection(password)
        )
        FileOutputStream(file).use { store.store(it, password) }
        return store
    }

    private fun preserveUnreadableKeyStore(file: File) {
        val preserved = File(appContext.noBackupFilesDir, UNREADABLE_KEY_STORE_FILE)
        if (preserved.exists()) preserved.delete()
        if (!file.renameTo(preserved)) Log.w(TAG, "Unable to keep a copy of the unreadable TLS identity")
    }

    private fun createCertificate(
        privateKey: PrivateKey,
        publicKey: java.security.PublicKey
    ): X509Certificate {
        val now = System.currentTimeMillis()
        val subject = X500Name("CN=LocalSend Kotlin")
        val builder = JcaX509v3CertificateBuilder(
            subject,
            BigInteger(160, SecureRandom()),
            Date(now - CLOCK_SKEW_MS),
            Date(now + CERTIFICATE_VALIDITY_MS),
            subject,
            publicKey
        )
        val signer = JcaContentSignerBuilder("SHA256withRSA").build(privateKey)
        return JcaX509CertificateConverter().getCertificate(builder.build(signer)).also {
            it.verify(publicKey)
        }
    }

    private fun password(): String {
        val preferences = appContext.getSharedPreferences(IDENTITY_PREFERENCES_NAME, Context.MODE_PRIVATE)
        preferences.getString(PASSWORD_KEY, null)?.let { return it }
        val bytes = ByteArray(32)
        SecureRandom().nextBytes(bytes)
        return Base64.encodeToString(bytes, Base64.NO_WRAP).also {
            preferences.edit().putString(PASSWORD_KEY, it).apply()
        }
    }

    companion object {
        fun certificateFingerprint(certificate: java.security.cert.Certificate): String =
            MessageDigest.getInstance("SHA-256").digest(certificate.encoded)
                .joinToString("") { byte -> "%02X".format(byte.toInt() and 0xff) }

        internal fun fingerprintsMatch(expected: String, actual: String): Boolean =
            expected.trim().equals(actual.trim(), ignoreCase = true)

        /**
         * Called after a backup restore, before the app runs. The identity is excluded from
         * backup and device transfer, but a restore from an older version's backup, or a
         * platform that does not filter restored files, could still bring the original
         * device's key back. Remove it so this device creates its own identity.
         */
        @SuppressLint("ApplySharedPref") // The restore agent's process may exit right after this.
        fun discardRestoredIdentity(context: Context) {
            val appContext = context.applicationContext ?: context
            File(appContext.filesDir, KEY_STORE_FILE).delete()
            appContext.getSharedPreferences(IDENTITY_PREFERENCES_NAME, Context.MODE_PRIVATE).edit().clear().commit()
        }

        private const val ALIAS = "localsend"
        private const val KEY_STORE_FILE = "localsend-identity.p12"
        private const val UNREADABLE_KEY_STORE_FILE = "localsend-identity.unreadable.p12"
        /**
         * Holds the key store password and the plain-HTTP fingerprint. Excluded from backup
         * and device transfer together with [KEY_STORE_FILE]; see data_extraction_rules.xml.
         */
        const val IDENTITY_PREFERENCES_NAME = "localsend_identity"
        private const val TAG = "TlsIdentity"
        private const val PASSWORD_KEY = "key_store_password"
        private const val KEY_SIZE_BITS = 2048
        private const val CLOCK_SKEW_MS = 60_000L
        private const val CERTIFICATE_VALIDITY_MS = 3650L * 24 * 60 * 60 * 1000
    }

    /**
     * Server-side trust manager only. LocalSend uses mutual TLS with self-signed
     * certificates, so the certificate must be accepted during the TLS handshake;
     * LocalSendServer then verifies the peer certificate fingerprint before serving
     * any request. This manager is never used for outbound client connections.
     */
    @SuppressLint("TrustAllX509TrustManager", "CustomX509TrustManager")
    private object AcceptAnyTrustManager : X509TrustManager {
        override fun checkClientTrusted(chain: Array<X509Certificate>, authType: String) = Unit
        override fun checkServerTrusted(chain: Array<X509Certificate>, authType: String) = Unit
        override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
    }

    /** Trusts only the self-signed certificate whose LocalSend fingerprint was advertised. */
    @SuppressLint("CustomX509TrustManager")
    private class PinnedTrustManager(private val expectedFingerprint: String) : X509TrustManager {
        override fun checkServerTrusted(chain: Array<X509Certificate>, authType: String) {
            val certificate = chain.firstOrNull()
                ?: throw CertificateException("Peer did not provide a certificate")
            if (chain.size != 1) {
                throw CertificateException("Unexpected peer certificate chain")
            }
            try {
                certificate.checkValidity()
            } catch (exception: Exception) {
                throw CertificateException("Peer certificate is not valid", exception)
            }
            if (!fingerprintsMatch(expectedFingerprint, certificateFingerprint(certificate))) {
                throw CertificateException("Peer certificate fingerprint does not match the discovered device")
            }
        }

        override fun checkClientTrusted(chain: Array<X509Certificate>, authType: String) {
            throw CertificateException("Client certificates are not accepted by this trust manager")
        }

        override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
    }
}
