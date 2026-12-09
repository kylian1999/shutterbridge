package io.github.kylian1999.shutterbridge.qr

/** A camera's Wi-Fi network from its QR code. */
data class WifiDetails(val ssid: String, val password: String, val model: String? = null)

/**
 * Reads the Wi-Fi details from a QR code. Understands the standard Wi-Fi QR code
 * (`WIFI:T:WPA;S:name;P:password;;`) and the `key:value;` style Sony cameras show on their
 * "Send to Smartphone" screen (`W01:S:8vE1;P:…;C:ZV-E10;M:…;`). Sony's code holds only the
 * middle of the network name: the camera's network is `DIRECT-<S>:<C>` (seen on a ZV-E10).
 */
object WifiQr {
    fun parse(text: String): WifiDetails? {
        val body = text.trim()
        val fields = fields(
            when {
                body.startsWith("WIFI:", ignoreCase = true) -> body.substring(5)
                Regex("^[A-Z]\\d{2}:").containsMatchIn(body) -> body.substringAfter(':')
                else -> return null
            }
        )
        val ssid = fields["S"]?.takeIf { it.isNotBlank() } ?: return null
        val password = fields["P"] ?: return null
        val sony = !body.startsWith("WIFI:", ignoreCase = true)
        val model = fields["C"]?.takeIf { it.isNotBlank() }
        val name = when {
            !sony || ssid.startsWith("DIRECT-") -> ssid
            model != null && !ssid.contains(':') -> "DIRECT-$ssid:$model"
            else -> "DIRECT-$ssid"
        }
        return WifiDetails(name, password, model)
    }

    /** Splits `K:value;K:value;` with `\` escapes (standard Wi-Fi QR codes escape ; , : and \). */
    private fun fields(text: String): Map<String, String> {
        val out = LinkedHashMap<String, String>()
        val part = StringBuilder()
        fun flush() {
            val p = part.toString()
            part.clear()
            val i = p.indexOf(':')
            if (i > 0) out.putIfAbsent(p.substring(0, i).uppercase(), p.substring(i + 1))
        }
        var escaped = false
        for (c in text) {
            when {
                escaped -> { part.append(c); escaped = false }
                c == '\\' -> escaped = true
                c == ';' -> flush()
                else -> part.append(c)
            }
        }
        flush()
        return out
    }

    /** What the code looked like, without its secrets: for the log and the camera report. */
    fun shape(text: String): String =
        text.replace(Regex("(P:)[^;]*"), "$1…").replace(Regex("(M:)[^;]*"), "$1…")
}
