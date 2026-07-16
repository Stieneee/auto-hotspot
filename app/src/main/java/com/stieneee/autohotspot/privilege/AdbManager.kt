package com.stieneee.autohotspot.privilege

import android.content.Context
import android.os.Build
import io.github.muntashirakon.adb.AbsAdbConnectionManager
import io.github.muntashirakon.adb.AdbAuthenticationFailedException
import io.github.muntashirakon.adb.AdbPairingRequiredException
import io.github.muntashirakon.adb.AdbStream
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.bouncycastle.asn1.x500.X500Name
import org.bouncycastle.asn1.x509.SubjectPublicKeyInfo
import org.bouncycastle.cert.jcajce.JcaX509CertificateConverter
import org.bouncycastle.cert.jcajce.JcaX509v3CertificateBuilder
import org.bouncycastle.jce.provider.BouncyCastleProvider
import org.bouncycastle.operator.jcajce.JcaContentSignerBuilder
import java.io.File
import java.math.BigInteger
import java.security.KeyFactory
import java.security.KeyPairGenerator
import java.security.PrivateKey
import java.security.Security
import java.security.cert.Certificate
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.security.spec.PKCS8EncodedKeySpec
import java.util.Date

/**
 * Generates + persists an RSA-2048 keypair and a matching self-signed X.509
 * certificate in app-private storage. libadb-android's [AbsAdbConnectionManager]
 * requires a [PrivateKey] and a [Certificate] (not a raw KeyPair) — the public key
 * used during ADB auth is derived from the certificate.
 */
object KeyStoreHelper {
    private const val KEY_FILE = "adb_private.pk8"   // PKCS#8 DER
    private const val CERT_FILE = "adb_cert.der"     // X.509 DER

    data class KeyCert(val privateKey: PrivateKey, val certificate: Certificate)

    @Synchronized
    fun getOrCreate(context: Context): KeyCert {
        val keyFile = File(context.filesDir, KEY_FILE)
        val certFile = File(context.filesDir, CERT_FILE)
        if (keyFile.exists() && certFile.exists()) {
            runCatching { load(keyFile, certFile) }.getOrNull()?.let { return it }
        }
        return generateAndStore(keyFile, certFile)
    }

    private fun load(keyFile: File, certFile: File): KeyCert {
        val priv = KeyFactory.getInstance("RSA")
            .generatePrivate(PKCS8EncodedKeySpec(keyFile.readBytes()))
        val cert = certFile.inputStream().use {
            CertificateFactory.getInstance("X.509").generateCertificate(it)
        }
        return KeyCert(priv, cert)
    }

    private fun generateAndStore(keyFile: File, certFile: File): KeyCert {
        // Pass our BouncyCastle provider INSTANCE to the builders rather than looking it up by
        // name. Android registers its own stripped-down provider under the name "BC", so
        // setProvider("BC") would resolve to Android's version (which lacks SHA256withRSA signing)
        // and fail with "no such algorithm: SHA256WITHRSA for provider BC". Using the instance
        // sidesteps the name collision entirely — no global provider registration needed.
        val bc = BouncyCastleProvider()

        val keyPair = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }
            .generateKeyPair()

        val now = System.currentTimeMillis()
        val notBefore = Date(now)
        // ~10 years; ADB only checks the key, but keep the cert valid long-term.
        val notAfter = Date(now + 10L * 365 * 24 * 60 * 60 * 1000)
        val subject = X500Name("CN=AutoHotspot")
        val serial = BigInteger.valueOf(now)

        val builder = JcaX509v3CertificateBuilder(subject, serial, notBefore, notAfter, subject, keyPair.public)
        val signer = JcaContentSignerBuilder("SHA256withRSA")
            .setProvider(bc)
            .build(keyPair.private)
        val holder = builder.build(signer)
        val cert: X509Certificate = JcaX509CertificateConverter()
            .setProvider(bc)
            .getCertificate(holder)

        keyFile.writeBytes(keyPair.private.encoded)          // PKCS#8 DER
        certFile.writeBytes(cert.encoded)                    // X.509 DER
        return KeyCert(keyPair.private, cert)
    }
}

/**
 * Concrete libadb-android manager. v3.1.1 abstract surface (confirmed against the
 * resolved AAR): [getPrivateKey], [getCertificate], [getDeviceName]. The API level
 * is supplied via [setApi].
 */
class AutoHotspotAdbManager private constructor(context: Context) : AbsAdbConnectionManager() {
    private val keyCert = KeyStoreHelper.getOrCreate(context.applicationContext)

    init {
        api = Build.VERSION.SDK_INT
    }

    override fun getPrivateKey(): PrivateKey = keyCert.privateKey
    override fun getCertificate(): Certificate = keyCert.certificate
    override fun getDeviceName(): String = "AutoHotspot"

    companion object {
        @Volatile
        private var instance: AutoHotspotAdbManager? = null

        fun get(context: Context): AutoHotspotAdbManager =
            instance ?: synchronized(this) {
                instance ?: AutoHotspotAdbManager(context).also { instance = it }
            }
    }
}

/**
 * Thin coroutine-friendly façade the rest of the app depends on. All blocking ADB IO
 * runs on [Dispatchers.IO] and is surfaced as [Result] so callers can react to failures
 * (including [io.github.muntashirakon.adb.AdbPairingRequiredException]).
 */
object AdbManager {

    fun manager(context: Context): AbsAdbConnectionManager = AutoHotspotAdbManager.get(context)

    /** PAIR with a wireless-debugging pairing endpoint using the 6-digit code. */
    suspend fun pair(context: Context, host: String, port: Int, code: String): Result<Unit> =
        withContext(Dispatchers.IO) {
            runCatching {
                val ok = AutoHotspotAdbManager.get(context).pair(host, port, code)
                if (!ok) throw java.io.IOException("ADB pairing rejected")
                Unit
            }
        }

    /**
     * Connect (TLS) to a wireless-debugging connect endpoint and run [command] as a single
     * shell command line, returning its combined stdout/stderr. The [command] list is joined
     * with spaces to form the `shell:` service string; pass an already-quoted pipeline as one
     * element when shell metacharacters must survive.
     */
    suspend fun shell(context: Context, host: String, port: Int, command: List<String>): Result<String> =
        withContext(Dispatchers.IO) {
            runCatching {
                val mgr = AutoHotspotAdbManager.get(context)
                if (!mgr.isConnected) {
                    val ok = mgr.connect(host, port)
                    if (!ok) throw java.io.IOException("ADB connect failed to $host:$port")
                }
                val stream: AdbStream = mgr.openStream("shell:" + command.joinToString(" "))
                stream.use { s ->
                    s.openInputStream().bufferedReader().readText()
                }
            }
        }

    /** Sentinel prefix used to mark an [autoConnect] failure caused by the device never
     *  having been paired ([AdbPairingRequiredException]) or a revoked auth key
     *  ([AdbAuthenticationFailedException]) — in both cases re-pairing fixes it. Callers match
     *  on this to distinguish "needs pairing" from "wireless debugging off / endpoint not found". */
    const val PAIRING_REQUIRED = "PAIRING_REQUIRED"

    /** Sentinel prefix used to mark an [autoConnect] failure caused by adbd being unreachable:
     *  autoConnect returned false, the mDNS discovery timed out, or the connect itself failed with
     *  a plain connect/timeout IO error. This most likely means wireless debugging is off / not
     *  advertised. Only failures thrown by the autoConnect call itself are tagged with this —
     *  unrelated bugs (e.g. a missing dex asset) must NOT be misclassified as unreachable. */
    const val ADBD_UNREACHABLE = "ADBD_UNREACHABLE"

    /**
     * mDNS-discover the `_adb-tls-connect._tcp` endpoint and connect (TLS) to it — no host/port
     * required. On success the shared manager is left connected for subsequent [autoShell] calls.
     *
     * Failures are tagged with a distinguishable sentinel prefix so callers can react precisely:
     * - [AdbPairingRequiredException] / [AdbAuthenticationFailedException] -> [PAIRING_REQUIRED].
     * - autoConnect returned false, timed out, or surfaced a connect IO error -> [ADBD_UNREACHABLE].
     */
    suspend fun autoConnect(context: Context, timeoutMs: Long = 20_000): Result<Unit> =
        withContext(Dispatchers.IO) {
            runCatching {
                // Only exceptions from the autoConnect call itself are sentinel-tagged here.
                val ok = try {
                    AutoHotspotAdbManager.get(context).autoConnect(context, timeoutMs)
                } catch (e: AdbPairingRequiredException) {
                    throw java.io.IOException("$PAIRING_REQUIRED: ${e.message}", e)
                } catch (e: AdbAuthenticationFailedException) {
                    // Unchecked: a previously-authorized key was revoked; re-pairing fixes it.
                    throw java.io.IOException("$PAIRING_REQUIRED: ${e.message}", e)
                } catch (e: InterruptedException) {
                    // Discovery/connect timed out waiting for adbd.
                    throw java.io.IOException("$ADBD_UNREACHABLE: ${e.message}", e)
                } catch (e: java.util.concurrent.TimeoutException) {
                    throw java.io.IOException("$ADBD_UNREACHABLE: ${e.message}", e)
                } catch (e: java.io.IOException) {
                    // Connection refused / no route surfaced by autoConnect itself.
                    throw java.io.IOException("$ADBD_UNREACHABLE: ${e.message}", e)
                }
                // Returned-false (thrown outside the try so it is not re-wrapped).
                if (!ok) throw java.io.IOException("$ADBD_UNREACHABLE: autoConnect returned false")
                Unit
            }
        }

    /**
     * Ensure the shared manager is connected (running [autoConnect] first when it is not) and run
     * [command] as a single `shell:` command line, returning combined stdout/stderr. This is the
     * host/port-free counterpart to [shell]; a [PAIRING_REQUIRED] failure propagates unchanged.
     */
    suspend fun autoShell(
        context: Context,
        command: List<String>,
        connectTimeoutMs: Long = 20_000,
    ): Result<String> =
        withContext(Dispatchers.IO) {
            runCatching {
                val mgr = AutoHotspotAdbManager.get(context)
                if (!mgr.isConnected) {
                    autoConnect(context, connectTimeoutMs).getOrThrow()
                }
                val stream: AdbStream = mgr.openStream("shell:" + command.joinToString(" "))
                stream.use { s ->
                    s.openInputStream().bufferedReader().readText()
                }
            }
        }
}
