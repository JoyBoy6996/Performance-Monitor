package com.framescope.monitor.adb

import android.content.Context
import android.sun.security.x509.AlgorithmId
import android.sun.security.x509.CertificateAlgorithmId
import android.sun.security.x509.CertificateExtensions
import android.sun.security.x509.CertificateIssuerName
import android.sun.security.x509.CertificateSerialNumber
import android.sun.security.x509.CertificateSubjectName
import android.sun.security.x509.CertificateValidity
import android.sun.security.x509.CertificateVersion
import android.sun.security.x509.CertificateX509Key
import android.sun.security.x509.KeyIdentifier
import android.sun.security.x509.PrivateKeyUsageExtension
import android.sun.security.x509.SubjectKeyIdentifierExtension
import android.sun.security.x509.X500Name
import android.sun.security.x509.X509CertImpl
import android.sun.security.x509.X509CertInfo
import java.io.File
import java.security.KeyFactory
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.PrivateKey
import java.security.SecureRandom
import java.security.cert.Certificate
import java.security.cert.CertificateFactory
import java.security.spec.PKCS8EncodedKeySpec
import java.util.Date

/**
 * The app-owned ADB identity.
 *
 * ADB remembers the public key it accepted during pairing. Keeping the same
 * RSA-2048 key in `filesDir` is what makes pairing one-time only: after a
 * reboot Qstats can authenticate silently with this key.
 */
internal class AdbIdentity(context: Context) {
    private val keyFile = File(context.applicationContext.filesDir, "adb_key")
    private val certFile = File(context.applicationContext.filesDir, "adb_cert")

    private data class Identity(val pair: KeyPair, val cert: Certificate)

    @Volatile
    private var cached: Identity? = null

    private fun identity(): Identity = cached ?: loadOrCreate().also { cached = it }

    fun privateKey(): PrivateKey = identity().pair.private

    fun certificate(): Certificate = identity().cert

    private fun loadOrCreate(): Identity {
        if (keyFile.exists() && certFile.exists()) {
            runCatching {
                val private = KeyFactory.getInstance("RSA")
                    .generatePrivate(PKCS8EncodedKeySpec(keyFile.readBytes()))
                val cert = CertificateFactory.getInstance("X.509")
                    .let { factory -> certFile.inputStream().use(factory::generateCertificate) }
                return Identity(KeyPair(cert.publicKey, private), cert)
            }
        }

        val generated = KeyPairGenerator.getInstance("RSA").apply {
            initialize(2048, SecureRandom())
        }.generateKeyPair()
        val algorithm = "SHA512withRSA"
        val name = X500Name("CN=Qstats ADB")
        val notBefore = Date()
        val notAfter = Date(System.currentTimeMillis() + TEN_YEARS_MS)
        val extensions = CertificateExtensions().apply {
            set(
                "SubjectKeyIdentifier",
                SubjectKeyIdentifierExtension(KeyIdentifier(generated.public).identifier)
            )
            set("PrivateKeyUsage", PrivateKeyUsageExtension(notBefore, notAfter))
        }
        val info = X509CertInfo().apply {
            set("version", CertificateVersion(2))
            set("serialNumber", CertificateSerialNumber(SecureRandom().nextInt() and Int.MAX_VALUE))
            set("algorithmID", CertificateAlgorithmId(AlgorithmId.get(algorithm)))
            set("subject", CertificateSubjectName(name))
            set("key", CertificateX509Key(generated.public))
            set("validity", CertificateValidity(notBefore, notAfter))
            set("issuer", CertificateIssuerName(name))
            set("extensions", extensions)
        }
        val cert = X509CertImpl(info).apply { sign(generated.private, algorithm) }

        keyFile.writeBytes(generated.private.encoded)
        certFile.writeBytes(cert.encoded)
        return Identity(KeyPair(generated.public, generated.private), cert)
    }

    private companion object {
        const val TEN_YEARS_MS = 10L * 365L * 24L * 60L * 60L * 1_000L
    }
}
