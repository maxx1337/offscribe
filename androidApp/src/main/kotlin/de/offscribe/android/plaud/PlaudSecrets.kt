package de.offscribe.android.plaud

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import de.offscribe.core.crypto.JcaRsaPkcs1Decryptor
import de.offscribe.core.crypto.RsaPkcs1Decryptor
import de.offscribe.core.plaud.PlaudAccount
import de.offscribe.core.plaud.PlaudAccountCodec
import java.io.File
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * What the one-time Plaud setup leaves on the phone (E-016): `plaud/konto.txt` (bind token, public key,
 * signatures per recorder) and the account's RSA private key. The private key file is encrypted with an
 * AES-256-GCM key that lives in the Android Keystore and never leaves it; the PEM is only decrypted in memory
 * while a recorder is unlocked or a recording is opened. Backups are off for the whole app.
 *
 * Android's Keystore cannot import a bare RSA key without a certificate chain, so the key itself is wrapped
 * rather than imported (decision E-016).
 */
class PlaudSecrets(context: Context) {
    private val dir = File(context.applicationContext.noBackupFilesDir, "plaud")
    private val accountFile = File(dir, "konto.txt")
    private val keyFile = File(dir, "schluessel.bin")

    /** The `user-safe-key` answer as JSON (E-035), sealed like the RSA key; format unconfirmed. */
    private val eccFile = File(dir, "ecc.bin")

    @Synchronized
    fun account(): PlaudAccount? =
        accountFile.takeIf { it.exists() }?.let { runCatching { PlaudAccountCodec.decode(it.readText()) }.getOrNull() }

    val hasPrivateKey: Boolean get() = keyFile.exists()

    /** Saves the account; [privateKeyPem] only on the first setup (the key pair is fetched once). */
    @Synchronized
    fun save(account: PlaudAccount, privateKeyPem: String?) {
        dir.mkdirs()
        // Both files first as ".neu", then renamed: a failed write never pairs a key with another account.
        val newKey = privateKeyPem?.let { stage(keyFile, seal(it.encodeToByteArray())) }
        val newAccount = stage(accountFile, PlaudAccountCodec.encode(account).encodeToByteArray())
        if (newKey != null) check(newKey.renameTo(keyFile)) { "Schlüssel konnte nicht gespeichert werden" }
        check(newAccount.renameTo(accountFile)) { "Plaud-Konto konnte nicht gespeichert werden" }
    }

    /** RSA PKCS#1 v1.5 with the account key, or null before the setup. */
    fun decryptor(): RsaPkcs1Decryptor? {
        if (!keyFile.exists()) return null
        val pem = open(keyFile.readBytes())
        return try {
            JcaRsaPkcs1Decryptor.fromPem(pem.decodeToString())
        } finally {
            pem.fill(0)
        }
    }

    @Synchronized
    fun saveEccKey(json: String) {
        dir.mkdirs()
        check(stage(eccFile, seal(json.encodeToByteArray())).renameTo(eccFile)) { "ECC-Schlüssel konnte nicht gespeichert werden" }
    }

    @Synchronized
    fun clearEccKey() {
        eccFile.delete()
    }

    fun eccKeyJson(): String? = eccFile.takeIf { it.exists() }?.let { open(it.readBytes()).decodeToString() }

    /** Removes account, keys and the Keystore entry (setup again from scratch). */
    @Synchronized
    fun clear() {
        eccFile.delete()
        keyFile.delete()
        accountFile.delete()
        runCatching { keyStore().deleteEntry(ALIAS) }
    }

    private fun seal(plain: ByteArray): ByteArray {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, wrappingKey())
        val iv = cipher.iv
        check(iv.size == IV_SIZE) { "Unexpected IV size" }
        return iv + cipher.doFinal(plain)
    }

    private fun open(sealed: ByteArray): ByteArray {
        require(sealed.size > IV_SIZE) { "Schlüsseldatei beschädigt" }
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.DECRYPT_MODE, wrappingKey(), GCMParameterSpec(128, sealed, 0, IV_SIZE))
        return cipher.doFinal(sealed, IV_SIZE, sealed.size - IV_SIZE)
    }

    private fun keyStore(): KeyStore = KeyStore.getInstance(KEYSTORE).apply { load(null) }

    private fun wrappingKey(): SecretKey {
        (keyStore().getKey(ALIAS, null) as? SecretKey)?.let { return it }
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, KEYSTORE)
        generator.init(
            KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build(),
        )
        return generator.generateKey()
    }

    private fun stage(target: File, bytes: ByteArray): File {
        val part = File(target.path + ".neu")
        part.outputStream().use { it.write(bytes); it.fd.sync() }
        return part
    }

    private companion object {
        const val KEYSTORE = "AndroidKeyStore"
        const val ALIAS = "offscribe-plaud-schluessel"
        const val TRANSFORMATION = "AES/GCM/NoPadding"
        const val IV_SIZE = 12
    }
}
