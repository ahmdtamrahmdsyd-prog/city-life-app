package com.mohmed.citylife

import java.security.MessageDigest

/**
 * The AES key is never stored as one literal. It is assembled at run time from
 * four masked shards and hashed, so the bytes that decrypt the packaged game
 * files only exist in memory while they are being used.
 */
internal object Vault {

    private val MASK = intArrayOf(0x5D, 0x2B, 0x91, 0xE4, 0x17, 0x6C, 0xA3, 0x38)

    private fun unmask(encoded: String, salt: Int): ByteArray {
        val raw = android.util.Base64.decode(encoded, android.util.Base64.NO_WRAP)
        val out = ByteArray(raw.size)
        for (i in raw.indices) {
            out[i] = (raw[i].toInt() xor MASK[(i + salt) % MASK.size] xor (salt * 7 + i * 31)).toByte()
        }
        return out
    }

    fun key(): ByteArray {
        val digest = MessageDigest.getInstance("SHA-256")
        digest.update(unmask(SHARD_A, 1))
        digest.update(unmask(SHARD_B, 2))
        digest.update(unmask(SHARD_C, 3))
        digest.update(unmask(SHARD_D, 4))
        return digest.digest()
    }


    fun decrypt(assets: android.content.res.AssetManager, name: String): ByteArray {
        val raw = assets.open("enc/" + name).use { it.readBytes() }
        if (raw.size < 32) throw java.io.IOException("bad payload " + name)
        val iv = raw.copyOfRange(0, 12)
        val body = raw.copyOfRange(12, raw.size)
        val cipher = javax.crypto.Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(javax.crypto.Cipher.DECRYPT_MODE,
            javax.crypto.spec.SecretKeySpec(key(), "AES"),
            javax.crypto.spec.GCMParameterSpec(128, iv))
        return cipher.doFinal(body)
    }

    private const val SHARD_A = "r1OljPP4n1A="
    private const val SHARD_B = "wyc30dkgIw0="
    private const val SHARD_C = "vpzQ97JAkb8="
    private const val SHARD_D = "/AStedJz/2c="
}
