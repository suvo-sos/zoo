package com.zoo.openclaw

import android.content.Context
import android.os.Build
import android.util.Base64
import java.security.KeyFactory
import java.security.KeyPairGenerator
import java.security.MessageDigest
import java.security.PrivateKey
import java.security.PublicKey
import java.security.Signature
import java.security.spec.PKCS8EncodedKeySpec

/**
 * Zoo's persistent Ed25519 device identity for OpenClaw gateway
 * pairing (see docs.openclaw.ai/gateway/protocol/auth):
 *
 * - `device.id` = hex SHA-256 of the raw 32-byte public key
 *   (`deriveDeviceIdFromPublicKey` in the gateway's device
 *   identity code — verified against the installed gateway).
 * - `device.publicKey` = base64url (no padding) raw public key.
 * - `device.signature` = Ed25519 signature (base64url) over the
 *   v3 auth payload
 *   `v3|deviceId|clientId|clientMode|role|scopes|signedAtMs|token|nonce|platform|deviceFamily`.
 *
 * The keypair is generated once (needs Android 13+ for the
 * Ed25519 provider) and kept in app-private preferences. The
 * signed payload binds the connect challenge nonce/ts, chosen
 * client id/mode, role, requested scopes, and the exact auth
 * token being presented.
 */
internal class DeviceIdentity private constructor(
    val deviceId: String,
    private val publicKeyRaw: ByteArray,
    private val privateKey: PrivateKey,
) {
    val publicKeyBase64Url: String
        get() = Base64.encodeToString(
            publicKeyRaw,
            Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING,
        )

    fun sign(payload: String): String {
        val signer = Signature.getInstance("Ed25519")
        signer.initSign(privateKey)
        signer.update(payload.toByteArray(Charsets.UTF_8))
        return Base64.encodeToString(
            signer.sign(),
            Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING,
        )
    }

    companion object {
        private const val PREFS = "zoo_openclaw_identity"
        private const val KEY_PRIVATE = "privateKeyPkcs8B64"
        private const val KEY_PUBLIC_RAW = "publicKeyRawB64"

        fun loadOrCreate(context: Context): DeviceIdentity {
            val prefs = context.applicationContext
                .getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            val storedPrivate = prefs.getString(KEY_PRIVATE, null)
            val storedPublic = prefs.getString(KEY_PUBLIC_RAW, null)
            if (storedPrivate != null && storedPublic != null) {
                val publicRaw = Base64.decode(storedPublic, Base64.NO_WRAP)
                val privateBytes = Base64.decode(storedPrivate, Base64.NO_WRAP)
                val privateKey = KeyFactory.getInstance("Ed25519")
                    .generatePrivate(PKCS8EncodedKeySpec(privateBytes))
                return DeviceIdentity(deriveDeviceId(publicRaw), publicRaw, privateKey)
            }

            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
                throw IllegalStateException(
                    "OpenClaw device pairing needs Android 13 or newer on this device."
                )
            }
            val keyPair = KeyPairGenerator.getInstance("Ed25519").generateKeyPair()
            val publicRaw = rawPublicKey(keyPair.public)
            prefs.edit()
                .putString(KEY_PRIVATE, Base64.encodeToString(keyPair.private.encoded, Base64.NO_WRAP))
                .putString(KEY_PUBLIC_RAW, Base64.encodeToString(publicRaw, Base64.NO_WRAP))
                .apply()
            return DeviceIdentity(deriveDeviceId(publicRaw), publicRaw, keyPair.private)
        }

        private fun deriveDeviceId(publicKeyRaw: ByteArray): String =
            MessageDigest.getInstance("SHA-256").digest(publicKeyRaw)
                .joinToString("") { "%02x".format(it) }

        /** Raw 32-byte key from the X.509 SubjectPublicKeyInfo encoding. */
        private fun rawPublicKey(publicKey: PublicKey): ByteArray {
            val encoded = publicKey.encoded
            require(encoded.size >= 32) { "Unexpected Ed25519 public key encoding" }
            return encoded.copyOfRange(encoded.size - 32, encoded.size)
        }
    }
}
