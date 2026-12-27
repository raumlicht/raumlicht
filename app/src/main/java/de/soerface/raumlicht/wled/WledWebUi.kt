package de.soerface.raumlicht.wled

/** The address of a WLED's own web interface, to open in the browser. */
object WledWebUi {
    /**
     * `http://<host>/` for a host as the app keeps it: `192.168.1.50`, `wled.local`, with a port
     * (`wled.local:8080`, `[fd00::5]:8080`), a bare IPv6 address (`fd00::5`, put in brackets) or
     * a URL (`http://10.0.0.2/json`: its scheme and host, without the path). Null if there is no
     * host, or for an IPv6 address with a zone (`fe80::1%wlan0`): browsers do not open those.
     */
    fun url(host: String): String? {
        var t = host.trim()
        var scheme = "http"
        t.indexOf("://").takeIf { it > 0 }?.let { i ->
            scheme = t.substring(0, i).lowercase()
            t = t.substring(i + 3)
        }
        t = t.substringBefore('/').substringBefore('?').substringBefore('#')
        if (t.isEmpty()) return null
        // two or more colons without brackets: a bare IPv6 address (with a port it needs brackets already)
        if ('%' in t) return null
        if (!t.startsWith("[") && t.count { it == ':' } >= 2) t = "[$t]"
        return "$scheme://$t/"
    }
}
