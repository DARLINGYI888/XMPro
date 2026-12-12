package teikengstudio.xmpro.desktop

import org.json.JSONObject
import teikengstudio.xmpro.model.Credentials
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.SecureRandom
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * Local encrypted credential store for desktop.
 *
 * Keeps account tokens out of `state.json` (matching Android's SecureCredentials)
 * using AES-256-GCM with a per-user random key stored alongside the data dir.
 */
class DesktopCredentials(private val directory: File) {
    private val lock = Any()
    private val keyFile = File(directory, ".cred.key")
    private val storeFile = File(directory, "credentials.enc")
    private val random = SecureRandom()

    private fun secretKey(): SecretKeySpec {
        directory.mkdirs()
        val keyBytes = if (keyFile.isFile && keyFile.length() == 32L) {
            keyFile.readBytes()
        } else {
            ByteArray(32).also {
                random.nextBytes(it)
                keyFile.writeBytes(it)
            }
        }
        return SecretKeySpec(keyBytes, "AES")
    }

    private fun readAll(): JSONObject {
        if (!storeFile.isFile) return JSONObject()
        return runCatching {
            val raw = Base64.getDecoder().decode(storeFile.readText(Charsets.UTF_8).trim())
            if (raw.size < 13) return JSONObject()
            val iv = raw.copyOfRange(0, 12)
            val cipherText = raw.copyOfRange(12, raw.size)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, secretKey(), GCMParameterSpec(128, iv))
            val plain = cipher.doFinal(cipherText).toString(Charsets.UTF_8)
            JSONObject(plain)
        }.getOrElse { JSONObject() }
    }

    private fun writeAll(root: JSONObject) {
        directory.mkdirs()
        val iv = ByteArray(12).also { random.nextBytes(it) }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, secretKey(), GCMParameterSpec(128, iv))
        val encrypted = cipher.doFinal(root.toString().toByteArray(Charsets.UTF_8))
        val combined = ByteArray(iv.size + encrypted.size)
        System.arraycopy(iv, 0, combined, 0, iv.size)
        System.arraycopy(encrypted, 0, combined, iv.size, encrypted.size)
        val tmp = File(directory, "credentials.enc.tmp")
        tmp.writeText(Base64.getEncoder().encodeToString(combined), Charsets.UTF_8)
        Files.move(
            tmp.toPath(),
            storeFile.toPath(),
            StandardCopyOption.REPLACE_EXISTING,
            StandardCopyOption.ATOMIC_MOVE,
        )
    }

    fun save(credentials: Credentials) = synchronized(lock) {
        val root = readAll()
        root.put(
            credentials.identity,
            JSONObject().apply {
                put("token", credentials.token)
                put("deviceId", credentials.deviceId)
            },
        )
        writeAll(root)
    }

    fun load(identity: String): Credentials? = synchronized(lock) {
        val item = readAll().optJSONObject(identity) ?: return null
        val token = item.optString("token")
        val deviceId = item.optString("deviceId")
        if (token.isEmpty() || deviceId.isEmpty()) return null
        runCatching { Credentials(token, deviceId) }.getOrNull()
    }

    fun remove(identity: String) = synchronized(lock) {
        val root = readAll()
        if (root.has(identity)) {
            root.remove(identity)
            writeAll(root)
        }
    }

    fun identities(): List<String> = synchronized(lock) {
        readAll().keys().asSequence().toList()
    }
}
