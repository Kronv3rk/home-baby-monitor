package com.homebabymonitor.core

/** Keep room for commands; periodic reports can be replaced by the next observation. */
internal object ControlTraffic {
    private val periodic = setOf("RX_HEALTH", "RX_CAPS", "RX_CODECS", "RX_PROFILES",
        "BATTERY", "QUALITY_STATUS", "MUSIC_STATE", "MIC_CAPTURE", "NIGHT_EFFECT", "PING")

    fun isFeedback(message: String): Boolean = ReceptionHealth.parse(message) != null

    fun canSend(message: String, buffered: Long, bytes: Int): Boolean {
        if (buffered < 0 || bytes !in 1..2048) return false
        val limit = if (message.substringBefore(':') in periodic) 1024L else 8192L
        return buffered <= limit - bytes
    }
}
