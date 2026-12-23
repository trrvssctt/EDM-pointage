package app.pointage.borne.stockage

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Chiffrement AES-GCM par une clé de l'Android Keystore, générée sur l'appareil et non exportable
 * (section 8 du brief). Format : IV (12 octets) suivi du texte chiffré et de l'étiquette.
 */
class Chiffreur(private val alias: String) {
    fun chiffrer(donnees: ByteArray): ByteArray {
        val c = Cipher.getInstance(TRANSFORMATION).apply { init(Cipher.ENCRYPT_MODE, cle()) }
        return c.iv + c.doFinal(donnees)
    }

    fun dechiffrer(donnees: ByteArray): ByteArray {
        val c = Cipher.getInstance(TRANSFORMATION)
        c.init(Cipher.DECRYPT_MODE, cle(), GCMParameterSpec(128, donnees, 0, TAILLE_IV))
        return c.doFinal(donnees, TAILLE_IV, donnees.size - TAILLE_IV)
    }

    fun detruireCle() {
        KeyStore.getInstance(MAGASIN).apply { load(null) }.deleteEntry(alias)
    }

    private fun cle(): SecretKey {
        val magasin = KeyStore.getInstance(MAGASIN).apply { load(null) }
        (magasin.getKey(alias, null) as? SecretKey)?.let { return it }
        val generateur = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, MAGASIN)
        generateur.init(
            KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build()
        )
        return generateur.generateKey()
    }

    private companion object {
        const val MAGASIN = "AndroidKeyStore"
        const val TRANSFORMATION = "AES/GCM/NoPadding"
        const val TAILLE_IV = 12
    }
}
