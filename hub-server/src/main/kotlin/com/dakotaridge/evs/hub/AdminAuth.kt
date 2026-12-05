package com.dakotaridge.evs.hub

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File
import java.security.SecureRandom
import java.util.Base64
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.PBEKeySpec

/**
 * The admin page's password. Until one is set, setting it needs the one-time setup code
 * in [dir]/admin-setup-code, which only someone with access to the hub can read
 * (install-hub.sh prints it). Sessions last 12 hours and end when the hub restarts.
 */
class AdminAuth(private val dir: File?, private val clock: () -> Long = System::currentTimeMillis) {
    @Serializable private data class Stored(val salt: String, val hash: String, val iterations: Int)

    private val random = SecureRandom()
    private val file = dir?.let { File(it, "admin.json") }
    private var stored: Stored? = file?.takeIf { it.exists() }?.let { runCatching { Json.decodeFromString(Stored.serializer(), it.readText()) }.getOrNull() }
    private var memoryCode: String? = null
    private val sessions = HashMap<String, Long>()
    private val failures = ArrayList<Long>()

    val hasPassword: Boolean @Synchronized get() = stored != null

    /** The setup code, made when first needed. */
    @Synchronized
    fun setupCode(): String {
        val f = dir?.let { File(it, "admin-setup-code") }
        f?.takeIf { it.exists() }?.readText()?.trim()?.takeIf { it.length >= 6 }?.let { return it }
        memoryCode?.let { return it }
        val code = (1..8).map { "ABCDEFGHJKLMNPQRSTUVWXYZ23456789"[random.nextInt(32)] }.joinToString("")
        if (f != null) { f.parentFile.mkdirs(); f.writeText(code + "\n"); f.setReadable(false, false); f.setReadable(true, true) }
        else memoryCode = code
        return code
    }

    sealed interface Result {
        data class Ok(val session: String) : Result
        data class Refused(val message: String) : Result
    }

    /** First-time setup, or a change of password (which needs the old one, or the setup code). */
    @Synchronized
    fun setPassword(new: String, proof: String): Result {
        if (tooMany()) return Result.Refused("Too many tries: wait a few minutes")
        val ok = proof.trim().equals(setupCode(), ignoreCase = true) || (stored != null && matches(proof))
        if (!ok) { failures += clock(); return Result.Refused(if (stored == null) "That's not the setup code" else "Wrong password") }
        if (new.length < 8) return Result.Refused("Use at least 8 characters")
        val salt = ByteArray(16).also(random::nextBytes)
        stored = Stored(b64(salt), b64(hash(new, salt, ITERATIONS)), ITERATIONS)
        file?.let { it.parentFile.mkdirs(); it.writeText(Json.encodeToString(Stored.serializer(), stored!!)); it.setReadable(false, false); it.setReadable(true, true) }
        sessions.clear()
        return Result.Ok(newSession())
    }

    @Synchronized
    fun login(password: String): Result {
        if (stored == null) return Result.Refused("Set a password first")
        if (tooMany()) return Result.Refused("Too many tries: wait a few minutes")
        if (!matches(password)) { failures += clock(); return Result.Refused("Wrong password") }
        return Result.Ok(newSession())
    }

    @Synchronized
    fun isValid(session: String?): Boolean {
        val exp = sessions[session ?: return false] ?: return false
        if (clock() > exp) { sessions -= session; return false }
        return true
    }

    @Synchronized
    fun logout(session: String?) { sessions -= session ?: return }

    private fun matches(password: String): Boolean {
        val s = stored ?: return false
        return java.security.MessageDigest.isEqual(hash(password, unb64(s.salt), s.iterations), unb64(s.hash))
    }

    private fun tooMany(): Boolean {
        val now = clock()
        failures.removeAll { now - it > 5 * 60_000 }
        return failures.size >= 10
    }

    private fun newSession(): String {
        val t = ByteArray(24).also(random::nextBytes).joinToString("") { "%02x".format(it) }
        sessions[t] = clock() + 12 * 3600_000L
        return t
    }

    private fun hash(p: String, salt: ByteArray, iterations: Int): ByteArray =
        SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(PBEKeySpec(p.toCharArray(), salt, iterations, 256)).encoded

    private fun b64(b: ByteArray) = Base64.getEncoder().encodeToString(b)
    private fun unb64(s: String) = Base64.getDecoder().decode(s)

    companion object { const val ITERATIONS = 210_000 }
}
