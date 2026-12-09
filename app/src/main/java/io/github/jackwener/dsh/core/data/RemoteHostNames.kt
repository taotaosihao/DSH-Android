package io.github.jackwener.dsh.core.data

import java.util.UUID

/**
 * The display name and id the 添加主机 sheet suggests.
 *
 * A Host's name is what the drawer and the settings list show, so it defaults to the computer's own
 * name (the `user@host` part), and stays unique: two computers called "mac" read as "mac" and "mac 2".
 */
object RemoteHostNames {
    /** A fresh id for a Host the user is adding. */
    fun newId(): String = UUID.randomUUID().toString()

    /** The computer part of an ssh destination (`sihao@mac-studio.local` → `mac-studio.local`). */
    fun of(target: String): String {
        val host = target.trim().removePrefix("[").substringAfter('@').substringBefore(']').substringBefore(':')
        return host.ifBlank { "host" }
    }

    /** [base], made unique against [taken] (`mac`, then `mac 2`, `mac 3`, …). */
    fun unique(base: String, taken: Set<String>): String {
        if (base !in taken) return base
        var n = 2
        while ("$base $n" in taken) n++
        return "$base $n"
    }
}
