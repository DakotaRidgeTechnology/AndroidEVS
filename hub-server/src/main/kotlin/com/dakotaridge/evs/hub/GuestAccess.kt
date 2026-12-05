package com.dakotaridge.evs.hub

import java.security.SecureRandom
import java.time.LocalDate

/**
 * Who may share from the guest page. The screens guests can share to show a 4-digit code;
 * typing it on the page proves the guest is in the room and gives them a token (a cookie)
 * that is good until the code changes. The code changes every day, when asked to (tablet,
 * LAN API), and after too many wrong guesses.
 */
class GuestAccess(
    private val clock: () -> Long = System::currentTimeMillis,
    private val today: () -> LocalDate = LocalDate::now,
    private val random: SecureRandom = SecureRandom(),
    /** Told about every new code, to show it on the screens. */
    var onCodeChanged: (String) -> Unit = {},
) {
    var code: String = newCode(); private set
    private var day: LocalDate = today()
    private val tokens = HashSet<String>()
    private val failures = HashMap<String, MutableList<Long>>() // per address, times of wrong codes
    private val allFailures = ArrayList<Long>()

    sealed interface Join {
        data class Ok(val token: String) : Join
        data object WrongCode : Join
        /** Too many wrong codes from this address; try again after [seconds]. */
        data class Wait(val seconds: Long) : Join
    }

    @Synchronized
    fun join(typed: String, from: String): Join {
        rollIfNewDay()
        val now = clock()
        val mine = failures.getOrPut(from) { ArrayList() }.apply { removeAll { now - it > WINDOW_MS } }
        if (mine.size >= PER_ADDRESS) return Join.Wait(((mine.first() + WINDOW_MS - now) / 1000).coerceAtLeast(1))
        if (typed.filter(Char::isDigit) == code) {
            mine.clear()
            return Join.Ok(newToken().also { tokens += it })
        }
        mine += now
        allFailures.removeAll { now - it > WINDOW_MS }
        allFailures += now
        // Many wrong codes from anywhere: someone may be guessing from several devices.
        if (allFailures.size >= OVERALL) rotate()
        return Join.WrongCode
    }

    @Synchronized
    fun isValid(token: String?): Boolean {
        rollIfNewDay()
        return token != null && token in tokens
    }

    /** A new code now: everyone has to type the new one. */
    @Synchronized
    fun rotate() {
        code = generateSequence { newCode() }.first { it != code }
        tokens.clear()
        allFailures.clear()
        onCodeChanged(code)
    }

    private fun rollIfNewDay() {
        val d = today()
        if (d != day) { day = d; rotate() }
    }

    /** Called every minute or so, so the screens change code at midnight without a visitor. */
    @Synchronized
    fun tick() = rollIfNewDay()

    private fun newCode() = (random.nextInt(9000) + 1000).toString()
    private fun newToken() = ByteArray(24).also(random::nextBytes).joinToString("") { "%02x".format(it) }

    companion object {
        const val WINDOW_MS = 5 * 60_000L
        const val PER_ADDRESS = 5
        const val OVERALL = 30
    }
}
