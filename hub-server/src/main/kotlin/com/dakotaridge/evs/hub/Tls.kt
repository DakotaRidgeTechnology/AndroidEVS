package com.dakotaridge.evs.hub

import java.io.File
import java.security.KeyFactory
import java.security.KeyStore
import java.security.PrivateKey
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.security.spec.PKCS8EncodedKeySpec
import java.util.Base64

/**
 * Loads the guest page's certificate from PEM files, as tools/hub-cert.sh installs them:
 * the certificate chain (leaf first) and a PKCS#8 private key ("BEGIN PRIVATE KEY").
 */
object Tls {
    const val ALIAS = "evs"
    val PASSWORD = "evs".toCharArray() // in-memory store only; the key file's permissions protect it

    class Unusable(message: String) : Exception(message)

    fun keyStore(certFile: File, keyFile: File): KeyStore {
        val chain = certFile.inputStream().use { CertificateFactory.getInstance("X.509").generateCertificates(it) }
            .filterIsInstance<X509Certificate>()
        if (chain.isEmpty()) throw Unusable("$certFile holds no certificate")
        val key = privateKey(keyFile.readText(), keyFile)
        return KeyStore.getInstance("PKCS12").apply {
            load(null, null)
            setKeyEntry(ALIAS, key, PASSWORD, chain.toTypedArray())
        }
    }

    /** Names the certificate is valid for, and when it expires; for the startup log. */
    fun describe(store: KeyStore): String {
        val cert = store.getCertificate(ALIAS) as X509Certificate
        val names = cert.subjectAlternativeNames?.mapNotNull { it.getOrNull(1) as? String }.orEmpty()
        return "${names.joinToString().ifEmpty { cert.subjectX500Principal.name }}, valid until ${cert.notAfter}"
    }

    private fun privateKey(pem: String, file: File): PrivateKey {
        val m = Regex("-----BEGIN ([A-Z ]+)-----([^-]+)-----END").find(pem) ?: throw Unusable("$file is not a PEM key")
        val kind = m.groupValues[1]
        if (kind != "PRIVATE KEY") {
            throw Unusable("$file is a \"$kind\"; convert it with: openssl pkey -in $file -out $file.pk8")
        }
        val der = Base64.getMimeDecoder().decode(m.groupValues[2])
        for (alg in listOf("EC", "RSA", "Ed25519")) {
            runCatching { return KeyFactory.getInstance(alg).generatePrivate(PKCS8EncodedKeySpec(der)) }
        }
        throw Unusable("$file: unsupported key type")
    }
}
