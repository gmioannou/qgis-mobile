package org.qgisplatform.mobile.auth

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.AtomicFile
import java.io.File
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Versioned, authenticated ciphertext; key material is supplied by Android Keystore in production. */
class SessionCipher(private val key: () -> SecretKey) {
    fun seal(plaintext: ByteArray): ByteArray {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key())
        require(cipher.iv.size == 12)
        cipher.updateAAD(AAD)
        return byteArrayOf(1) + cipher.iv + cipher.doFinal(plaintext)
    }

    fun open(ciphertext: ByteArray): ByteArray {
        require(ciphertext.size >= 29 && ciphertext[0] == 1.toByte())
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, ciphertext.copyOfRange(1, 13)))
        cipher.updateAAD(AAD)
        return cipher.doFinal(ciphertext.copyOfRange(13, ciphertext.size))
    }

    private companion object {
        val AAD = "org.qgisplatform.mobile.auth.v1".toByteArray(Charsets.UTF_8)
    }
}

interface AuthStore {
    suspend fun read(): String?
    suspend fun write(value: String)
    suspend fun clear()
}

class SecureAuthStore(context: Context, namespace: String = "auth") : AuthStore {
    init { require(namespace.matches(Regex("[a-z-]+"))) }
    private val file = AtomicFile(File(context.noBackupFilesDir, "$namespace-session.enc"))
    private val alias = "${context.packageName}.$namespace.v1"
    private val cipher = SessionCipher(::key)

    private fun key(): SecretKey {
        val keystore = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (keystore.getKey(alias, null) as? SecretKey)?.let { return it }
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").apply {
            init(KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .setRandomizedEncryptionRequired(true)
                .build())
        }.generateKey()
    }

    override suspend fun read(): String? = withContext(Dispatchers.IO) {
        try {
            val bytes = file.openRead().use {
                val bytes = it.readBytesLimited()
                cipher.open(bytes)
            }
            bytes.toString(Charsets.UTF_8)
        } catch (_: java.io.FileNotFoundException) {
            null
        }
    }

    override suspend fun write(value: String) = withContext(Dispatchers.IO) {
        val encrypted = cipher.seal(value.toByteArray(Charsets.UTF_8))
        val output = file.startWrite()
        try {
            output.write(encrypted)
            file.finishWrite(output)
        } catch (e: Exception) {
            file.failWrite(output)
            throw e
        }
    }

    override suspend fun clear() = withContext(Dispatchers.IO) {
        // Invalidate any old ciphertext even if a filesystem deletion cannot be completed.
        KeyStore.getInstance("AndroidKeyStore").apply { load(null); deleteEntry(alias) }
        file.delete()
    }

    private fun java.io.InputStream.readBytesLimited(): ByteArray {
        val output = java.io.ByteArrayOutputStream()
        val buffer = ByteArray(4096)
        while (true) {
            val count = read(buffer)
            if (count < 0) break
            require(output.size() + count <= 1_048_576)
            output.write(buffer, 0, count)
        }
        return output.toByteArray()
    }
}
