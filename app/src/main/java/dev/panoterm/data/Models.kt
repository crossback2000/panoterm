package dev.panoterm.data

import android.util.AtomicFile
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.UUID

data class Host(
    val id: String = UUID.randomUUID().toString(),
    val name: String = "",
    val address: String = "",
    val port: Int = 22,
    val user: String = "",
    val keyId: String? = null,
    /** Log in with the saved password ([HostRepository.password]) instead of [keyId]. */
    val usePassword: Boolean = false,
    val useTailnet: Boolean = true,
    val tmux: Boolean = true,
    val tmuxSession: String = "main",
    val fontSize: Int = 14,
    val autoReconnect: Boolean = true,
    /** Also offer SHA-1 key exchange / MAC / ssh-rsa for servers too old for the default list. */
    val legacyAlgorithms: Boolean = false,
) {
    val title: String get() = name.ifBlank { address }

    /** Has a usable login method (the key or password must still exist; callers check that). */
    val hasAuth: Boolean get() = usePassword || keyId != null

    fun toJson(): JSONObject = JSONObject()
        .put("id", id)
        .put("name", name)
        .put("address", address)
        .put("port", port)
        .put("user", user)
        .put("keyId", keyId ?: "")
        .put("usePassword", usePassword)
        .put("useTailnet", useTailnet)
        .put("tmux", tmux)
        .put("tmuxSession", tmuxSession)
        .put("fontSize", fontSize)
        .put("autoReconnect", autoReconnect)
        .put("legacyAlgorithms", legacyAlgorithms)

    companion object {
        fun fromJson(o: JSONObject) = Host(
            autoReconnect = o.optBoolean("autoReconnect", true),
            id = o.getString("id"),
            name = o.optString("name"),
            address = o.optString("address"),
            port = o.optInt("port", 22),
            user = o.optString("user"),
            keyId = o.optString("keyId").ifBlank { null },
            usePassword = o.optBoolean("usePassword", false),
            useTailnet = o.optBoolean("useTailnet", true),
            tmux = o.optBoolean("tmux", true),
            tmuxSession = o.optString("tmuxSession", "main"),
            fontSize = o.optInt("fontSize", 14),
            legacyAlgorithms = o.optBoolean("legacyAlgorithms", false),
        )
    }
}

data class SshKeyInfo(
    val id: String,
    val name: String,
    val type: String,
    val publicKey: String,
    val fingerprint: String,
    val createdAt: Long,
    /** True for non-exportable Keystore/StrongBox keys (signing happens inside the chip). */
    val hardware: Boolean = false,
    /** Base64 X.509 SubjectPublicKeyInfo (hardware keys only). */
    val spki: String = "",
    /** Hardware key that only signs right after a fingerprint / screen-lock check (in the chip). */
    val userAuth: Boolean = false,
) {
    fun toJson(): JSONObject = JSONObject()
        .put("id", id).put("name", name).put("type", type)
        .put("publicKey", publicKey).put("fingerprint", fingerprint).put("createdAt", createdAt)
        .put("hardware", hardware).put("spki", spki).put("userAuth", userAuth)

    companion object {
        fun fromJson(o: JSONObject) = SshKeyInfo(
            id = o.getString("id"),
            name = o.optString("name"),
            type = o.optString("type"),
            publicKey = o.optString("publicKey"),
            fingerprint = o.optString("fingerprint"),
            createdAt = o.optLong("createdAt"),
            hardware = o.optBoolean("hardware", false),
            spki = o.optString("spki", ""),
            userAuth = o.optBoolean("userAuth", false),
        )
    }
}

internal fun readJsonArray(file: File): JSONArray? = try {
    if (!file.exists()) null else JSONArray(AtomicFile(file).readFully().decodeToString())
} catch (e: Exception) {
    null
}

internal fun writeAtomic(file: File, bytes: ByteArray) {
    file.parentFile?.mkdirs()
    val af = AtomicFile(file)
    val out = af.startWrite()
    try {
        out.write(bytes)
        af.finishWrite(out)
    } catch (e: Exception) {
        af.failWrite(out)
        throw e
    }
}
