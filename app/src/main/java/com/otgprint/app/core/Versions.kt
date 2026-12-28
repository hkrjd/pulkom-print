package com.otgprint.app.core

/** Version names like "1.2.0", with or without a leading "v". */
object Versions {
    private fun parts(name: String): List<Int>? {
        val clean = name.trim().removePrefix("v").removePrefix("V")
        if (clean.isEmpty()) return null
        return clean.split('.').map { it.toIntOrNull() ?: return null }
    }

    /** True when [offered] is a later version than [installed]. Anything unreadable is never newer. */
    fun isNewer(offered: String, installed: String): Boolean {
        val a = parts(offered) ?: return false
        val b = parts(installed) ?: return false
        for (i in 0 until maxOf(a.size, b.size)) {
            val x = a.getOrElse(i) { 0 }
            val y = b.getOrElse(i) { 0 }
            if (x != y) return x > y
        }
        return false
    }
}
