package com.stieneee.autohotspot.core

data class SoftApConfig(val ssid: String, val password: String, val band: String)

object SoftApCommand {
    fun start(cfg: SoftApConfig): List<String> {
        val base = mutableListOf("cmd", "wifi", "start-softap", cfg.ssid)
        if (cfg.password.isBlank()) base += "open"
        else { base += "wpa2"; base += cfg.password }
        base += "-b"; base += cfg.band
        return base
    }
    fun stop(): List<String> = listOf("cmd", "wifi", "stop-softap")
}
