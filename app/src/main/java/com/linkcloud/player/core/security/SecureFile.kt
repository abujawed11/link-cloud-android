package com.linkcloud.player.core.security

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import com.linkcloud.player.core.log.AppLog
import java.io.File
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * A small file encrypted with an AES key kept in the Android Keystore (the
 * key never leaves it), like the Windows app's DPAPI `CredentialStore`.
 *
 * Format: 12-byte IV, then the AES-GCM ciphertext + tag. Writes go to a
 * temporary file first and are then renamed, so a crash never leaves half a
 * file. A file that can't be decrypted (key gone after a restore from backup,
 * corruption) reads as null.
 */
class SecureFile(private val file: File) {

    @Synchronized
    fun read(): ByteArray? {
        if (!file.exists()) return null
        return try {
            val data = file.readBytes()
            if (data.size <= IV_SIZE) return null
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(TAG_BITS, data, 0, IV_SIZE))
            cipher.doFinal(data, IV_SIZE, data.size - IV_SIZE)
        } catch (e: Exception) {
            AppLog.write("app.log", "secure file ${file.name} unreadable, ignored: ${e.javaClass.simpleName}")
            null
        }
    }

    @Synchronized
    fun write(plain: ByteArray) {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, key())
        val iv = cipher.iv
        check(iv.size == IV_SIZE) { "unexpected IV size ${iv.size}" }
        val sealed = cipher.doFinal(plain)
        file.parentFile?.mkdirs()
        val temp = File(file.parentFile, file.name + ".tmp")
        temp.outputStream().use {
            it.write(iv)
            it.write(sealed)
            it.fd.sync()
        }
        if (!temp.renameTo(file)) {
            file.delete()
            if (!temp.renameTo(file)) throw java.io.IOException("could not replace ${file.name}")
        }
    }

    @Synchronized
    fun delete() {
        file.delete()
    }

    private companion object {
        const val KEY_ALIAS = "link-cloud-secure-files"
        const val TRANSFORMATION = "AES/GCM/NoPadding"
        const val IV_SIZE = 12
        const val TAG_BITS = 128

        @Synchronized
        fun key(): SecretKey {
            val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
            (store.getKey(KEY_ALIAS, null) as? SecretKey)?.let { return it }
            val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
            generator.init(
                KeyGenParameterSpec.Builder(KEY_ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                    .setKeySize(256)
                    .build(),
            )
            return generator.generateKey()
        }
    }
}
