package dev.kitsunemask.bridge

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.AtomicFile
import java.io.File
import java.math.BigInteger
import java.security.KeyFactory
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.cert.CertificateFactory
import java.nio.ByteBuffer
import java.security.spec.PKCS8EncodedKeySpec
import java.util.Date
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import javax.security.auth.x500.X500Principal
import org.bouncycastle.cert.jcajce.JcaX509CertificateConverter
import org.bouncycastle.cert.jcajce.JcaX509v3CertificateBuilder
import org.bouncycastle.operator.jcajce.JcaContentSignerBuilder

/** LibADB needs a software TLS client key. Persist only encrypted material in noBackupFilesDir. */
internal object PairingKey {
    private fun keyFile(context: Context) = AtomicFile(File(context.noBackupFilesDir, "local-debug-v2"))

    fun exists(context: Context) = keyFile(context).baseFile.exists()

    private const val ALIAS = "kitsune.adb.local.wrap.v1"
    private const val STORE = "AndroidKeyStore"
    private const val CIPHER = "AES/GCM/NoPadding"

    private fun wrappingKey(create: Boolean): SecretKey {
        val store = KeyStore.getInstance(STORE).apply { load(null) }
        (store.getKey(ALIAS, null) as? SecretKey)?.let { return it }
        check(create)
        val spec = KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .build()
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, STORE).apply {
            init(spec)
        }.generateKey()
    }

    @Synchronized
    fun load(context: Context, create: Boolean): KeyStore.PrivateKeyEntry {
        val file = keyFile(context)
        val factory = KeyFactory.getInstance("RSA")
        val key = wrappingKey(create)
        val cipher = Cipher.getInstance(CIPHER)
        if (file.baseFile.exists()) {
            val blob = file.readFully()
            require(blob.size in 33..8192)
            cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, blob, 0, 12))
            val bytes = cipher.doFinal(blob, 12, blob.size - 12)
            try {
                val certLength = ByteBuffer.wrap(bytes).int
                require(certLength in 1..bytes.size - 5)
                val certificate = CertificateFactory.getInstance("X.509")
                    .generateCertificate(bytes.inputStream(4, certLength))
                val raw = bytes.copyOfRange(4 + certLength, bytes.size)
                val privateKey = try {
                    factory.generatePrivate(PKCS8EncodedKeySpec(raw))
                } finally { raw.fill(0) }
                return KeyStore.PrivateKeyEntry(privateKey, arrayOf(certificate))
            } finally { bytes.fill(0) }
        }
        check(create)
        val pair = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair()
        val name = X500Principal("CN=Kitsune Mask")
        val now = System.currentTimeMillis()
        val signer = JcaContentSignerBuilder("SHA256withRSA").build(pair.private)
        val holder = JcaX509v3CertificateBuilder(name, BigInteger.valueOf(now), Date(now - 60_000),
            Date(now + 31_536_000_000L), name, pair.public).build(signer)
        val certificate = JcaX509CertificateConverter().getCertificate(holder)
        cipher.init(Cipher.ENCRYPT_MODE, key)
        check(cipher.iv.size == 12)
        val der = certificate.encoded
        val raw = pair.private.encoded
        val payload = ByteBuffer.allocate(4 + der.size + raw.size)
            .putInt(der.size).put(der).put(raw).array()
        raw.fill(0)
        val blob = try { cipher.doFinal(payload) } finally { payload.fill(0) }
        val stream = file.startWrite()
        try {
            stream.write(cipher.iv)
            stream.write(blob)
            file.finishWrite(stream)
        } catch (e: Exception) {
            file.failWrite(stream)
            throw e
        }
        return KeyStore.PrivateKeyEntry(pair.private, arrayOf(certificate))
    }
}
