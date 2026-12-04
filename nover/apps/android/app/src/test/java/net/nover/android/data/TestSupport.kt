package net.nover.android.data

import net.nover.android.core.secure.SecretStore

/** In-memory stand-in for the Keystore-backed store. */
class MemorySecretStore : SecretStore {
    val values = mutableMapOf<String, String>()

    override fun get(name: String): String? = values[name]

    override fun put(name: String, value: String?) {
        if (value == null) values.remove(name) else values[name] = value
    }
}

const val TEST_PUBLIC_KEY = "AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA="
const val TEST_PUBLIC_KEY_2 = "AQEBAQEBAQEBAQEBAQEBAQEBAQEBAQEBAQEBAQEBAQE="

fun authJson(userId: String = "u-1", email: String = "user@example.com", token: String = "nvs_token_1") =
    """{"user":{"id":"$userId","email":"$email","email_verified":true,"role":"user","created_at":"2026-01-01T00:00:00Z"},""" +
        """"session":{"token":"$token","expires_at":"2026-12-31T00:00:00Z"}}"""

fun deviceJson(id: String, publicKey: String, name: String = "Pixel 8") =
    """{"id":"$id","name":"$name","platform":"android","public_key":"$publicKey","ipv4":"10.64.0.2","ipv6":"fd6e:6f76:6572::2","created_at":"2026-01-01T00:00:00Z"}"""
