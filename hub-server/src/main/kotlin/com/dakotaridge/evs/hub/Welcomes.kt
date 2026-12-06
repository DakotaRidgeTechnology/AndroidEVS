package com.dakotaridge.evs.hub

import com.dakotaridge.evs.protocol.EvsJson
import com.dakotaridge.evs.protocol.Message
import com.dakotaridge.evs.protocol.Welcome
import kotlinx.serialization.builtins.ListSerializer
import java.io.File
import java.security.SecureRandom

/**
 * Welcomes on screens ("Welcome, the Johnson family"), now or at an appointment's time,
 * until a set time. Kept in [file] so a restart doesn't lose one that's coming up; [tick]
 * (every few seconds) puts each on its screens and takes it down when its time is up.
 * Never holds its own lock while calling [fleet].
 */
class Welcomes(private val file: File?, private val fleet: Fleet, private val wallMs: () -> Long = System::currentTimeMillis) {
    private val random = SecureRandom()
    private var list: List<Welcome> = file?.takeIf { it.exists() }?.let {
        runCatching { EvsJson.decodeFromString(ListSerializer(Welcome.serializer()), it.readText()) }.getOrNull()
    } ?: emptyList()

    @Synchronized fun list(): List<Welcome> = list

    /** Add, or change one with the same id. Returns it, or throws [IllegalArgumentException]. */
    fun save(w: Welcome): Welcome {
        val text = w.text.trim().take(120)
        require(text.isNotEmpty()) { "Type the welcome first" }
        val now = wallMs()
        require(w.endAtMs > (w.startAtMs ?: now)) { "It has to end after it starts" }
        require(w.endAtMs > now) { "That time has already passed" }
        require(w.endAtMs - (w.startAtMs ?: now) <= MAX_MS) { "A welcome can stay up 24 hours at most" }
        val saved = w.copy(
            id = w.id.ifBlank { ByteArray(6).also(random::nextBytes).joinToString("") { "%02x".format(it) } },
            text = text,
            subtitle = w.subtitle?.trim()?.take(160)?.ifEmpty { null },
            // "Now": from the moment it's saved, so a later change doesn't move it.
            startAtMs = w.startAtMs ?: now,
        )
        change { l -> if (l.any { it.id == saved.id }) l.map { if (it.id == saved.id) saved else it } else l + saved }
        tick()
        return saved
    }

    fun delete(id: String) {
        change { l -> l.filterNot { it.id == id } }
        tick()
    }

    /** Put up what's due, take down what's over, forget what's past. */
    fun tick() {
        val now = wallMs()
        val current = synchronized(this) { list }
        val over = current.filter { it.endAtMs <= now }
        if (over.isNotEmpty()) change { l -> l - over.toSet() }
        // A screen shows the welcome that started last, of those on now.
        val on = current.filter { (it.startAtMs ?: 0) <= now && it.endAtMs > now }.sortedBy { it.startAtMs ?: 0 }
        val shown = HashMap<String, Message.ShowWelcome>()
        for (w in on) fleet.resolve(w.target).forEach { shown[it] = Message.ShowWelcome(w.text, w.subtitle) }
        fleet.showWelcomes(shown)
    }

    /** The tablets' list follows every change. */
    fun announce() { fleet.welcomes = list() }

    private fun change(f: (List<Welcome>) -> List<Welcome>) {
        synchronized(this) {
            val next = f(list).sortedBy { it.startAtMs ?: 0 }
            if (next == list) return
            list = next
            file?.let { writeAtomically(it, EvsJson.encodeToString(ListSerializer(Welcome.serializer()), next)) }
        }
        announce()
    }

    private fun writeAtomically(f: File, text: String) {
        f.parentFile?.mkdirs()
        val t = File(f.path + ".tmp")
        t.writeText(text)
        t.renameTo(f)
    }

    companion object { const val MAX_MS = 24 * 3_600_000L }
}
