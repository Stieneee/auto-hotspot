package com.stieneee.autohotspot.privilege

import android.content.Context
import java.io.File
import java.security.SecureRandom

/**
 * Shared secret used to authenticate the app to the shell-UID daemon over the loopback TCP
 * channel. The daemon can't read the peer UID (SO_PEERCRED is unix-socket only), so both the
 * launcher (which passes the token to the daemon as args[0]) and the client (which sends it on
 * every request) read the same value from here.
 *
 * The token is a 32-char hex string from [SecureRandom], persisted in `filesDir/daemon_token`.
 * Hex contains no whitespace/tab/newline, so it never collides with the `\t`/`\n` protocol framing.
 */
object DaemonToken {
    private const val FILE_NAME = "daemon_token"
    private const val BYTES = 16 // 16 bytes -> 32 hex chars

    /** Read the persisted token, creating it on first use. Same value across calls. */
    @Synchronized
    fun get(context: Context): String = readOrCreate(tokenFile(context))

    /**
     * Replace the token with a fresh one and return it. Called before each helper launch so a
     * fake adb peer that captured an earlier launch command holds a worthless token.
     */
    @Synchronized
    fun rotate(context: Context): String = rotateIn(tokenFile(context))

    private fun tokenFile(context: Context) = File(context.applicationContext.filesDir, FILE_NAME)

    internal fun readOrCreate(file: File): String {
        val existing = runCatching { file.readText().trim() }.getOrNull()
        return if (!existing.isNullOrEmpty()) existing else rotateIn(file)
    }

    internal fun rotateIn(file: File): String {
        val bytes = ByteArray(BYTES)
        SecureRandom().nextBytes(bytes)
        val token = bytes.joinToString("") { "%02x".format(it) }
        file.writeText(token)
        return token
    }
}
