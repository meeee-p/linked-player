package com.linkedplayer.app.player

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.wifi.WifiManager
import com.linkedplayer.app.common.formatTime
import java.io.ByteArrayInputStream
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.HttpURLConnection
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.SocketTimeoutException
import java.net.URL
import javax.xml.parsers.DocumentBuilderFactory
import org.w3c.dom.Element

/** A DLNA (UPnP) speaker, player or TV on the Wi-Fi that can play music sent to it. */
data class DlnaDevice(
    /** The device's unique id (UDN). */
    val id: String,
    val name: String,
    val model: String,
    val avTransportUrl: String,
    val avTransportType: String,
    val renderingUrl: String?,
    val renderingType: String?,
)

/**
 * The small part of UPnP/DLNA needed to play music on another device: finding renderers on the
 * Wi-Fi (SSDP) and sending them commands (SOAP). Everything here blocks; call it off the main thread.
 */
object Dlna {
    private const val SSDP_HOST = "239.255.255.250"
    private const val SSDP_PORT = 1900

    /**
     * The Wi-Fi (or Ethernet) network. Sockets are tied to it so that a VPN such as Tailscale
     * can't swallow the local traffic.
     */
    fun localNetwork(context: Context): Network? {
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        return cm.allNetworks.firstOrNull { n ->
            val caps = cm.getNetworkCapabilities(n) ?: return@firstOrNull false
            (caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) || caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)) &&
                !caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)
        }
    }

    /** The phone's address on the Wi-Fi, which the player uses to fetch songs from us. */
    fun localAddress(context: Context): InetAddress? {
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val network = localNetwork(context) ?: return null
        return cm.getLinkProperties(network)?.linkAddresses?.map { it.address }?.firstOrNull { it is Inet4Address && !it.isLoopbackAddress }
    }

    /** Looks for players for [timeoutMs], calling [onFound] for each new one (on this thread). */
    fun discover(context: Context, timeoutMs: Long = 4000, onFound: (DlnaDevice) -> Unit) {
        val wifi = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
        val lock = wifi.createMulticastLock("linked-dlna").apply { setReferenceCounted(false) }
        val network = localNetwork(context)
        val seenLocations = HashSet<String>()
        val seenIds = HashSet<String>()
        lock.acquire()
        try {
            DatagramSocket(null).use { socket ->
                socket.reuseAddress = true
                socket.bind(InetSocketAddress(0))
                network?.bindSocket(socket)
                socket.soTimeout = 500
                val group = InetAddress.getByName(SSDP_HOST)
                val targets = listOf("urn:schemas-upnp-org:device:MediaRenderer:1", "urn:schemas-upnp-org:service:AVTransport:1")
                fun search() {
                    for (st in targets) {
                        val msg = "M-SEARCH * HTTP/1.1\r\nHOST: $SSDP_HOST:$SSDP_PORT\r\nMAN: \"ssdp:discover\"\r\nMX: 2\r\nST: $st\r\n\r\n"
                        val bytes = msg.toByteArray()
                        runCatching { socket.send(DatagramPacket(bytes, bytes.size, group, SSDP_PORT)) }
                    }
                }
                search()
                val end = System.currentTimeMillis() + timeoutMs
                var resent = false
                val buf = ByteArray(4096)
                while (System.currentTimeMillis() < end) {
                    // Some devices miss the first search; ask again halfway.
                    if (!resent && System.currentTimeMillis() > end - timeoutMs / 2) { search(); resent = true }
                    val packet = DatagramPacket(buf, buf.size)
                    try {
                        socket.receive(packet)
                    } catch (e: SocketTimeoutException) {
                        continue
                    }
                    val text = String(packet.data, 0, packet.length)
                    val location = header(text, "LOCATION") ?: continue
                    if (!seenLocations.add(location)) continue
                    val device = runCatching { describe(context, location) }.getOrNull() ?: continue
                    if (seenIds.add(device.id)) onFound(device)
                }
            }
        } finally {
            lock.release()
        }
    }

    private fun header(response: String, name: String): String? =
        response.lineSequence().firstOrNull { it.startsWith("$name:", ignoreCase = true) }
            ?.substringAfter(':')?.trim()?.takeIf { it.isNotEmpty() }

    private fun open(context: Context, url: URL): HttpURLConnection {
        val network = localNetwork(context)
        val conn = (network?.openConnection(url) ?: url.openConnection()) as HttpURLConnection
        conn.connectTimeout = 4000
        conn.readTimeout = 6000
        return conn
    }

    /** Reads a device's description and keeps it if it can play music (has AVTransport). */
    private fun describe(context: Context, location: String): DlnaDevice? {
        val url = URL(location)
        val conn = open(context, url)
        val xml = try {
            conn.inputStream.use { it.readBytes() }
        } finally {
            conn.disconnect()
        }
        val factory = DocumentBuilderFactory.newInstance().apply { isNamespaceAware = false }
        val doc = factory.newDocumentBuilder().parse(ByteArrayInputStream(xml))
        val root = doc.documentElement
        val base = text(root, "URLBase")?.let { runCatching { URL(it) }.getOrNull() } ?: url
        // The first device that has an AVTransport service (it may be nested in another device).
        val devices = root.getElementsByTagName("device")
        for (i in 0 until devices.length) {
            val dev = devices.item(i) as Element
            var avUrl: String? = null
            var avType: String? = null
            var rcUrl: String? = null
            var rcType: String? = null
            val services = dev.getElementsByTagName("service")
            for (j in 0 until services.length) {
                val s = services.item(j) as Element
                // Only this device's own services, not a nested device's.
                if (s.parentNode?.parentNode != dev) continue
                val type = text(s, "serviceType") ?: continue
                val control = text(s, "controlURL") ?: continue
                val full = URL(base, control).toString()
                when {
                    type.contains(":AVTransport:") -> { avUrl = full; avType = type }
                    type.contains(":RenderingControl:") -> { rcUrl = full; rcType = type }
                }
            }
            if (avUrl != null && avType != null) {
                return DlnaDevice(
                    id = text(dev, "UDN") ?: location,
                    name = text(dev, "friendlyName") ?: url.host,
                    model = listOfNotNull(text(dev, "manufacturer"), text(dev, "modelName")).joinToString(" "),
                    avTransportUrl = avUrl, avTransportType = avType,
                    renderingUrl = rcUrl, renderingType = rcType,
                )
            }
        }
        return null
    }

    /** The text of the first [tag] directly or deeply under [parent]. */
    private fun text(parent: Element, tag: String): String? {
        val list = parent.getElementsByTagName(tag)
        if (list.length == 0) return null
        return list.item(0).textContent?.trim()?.takeIf { it.isNotEmpty() }
    }

    // ---- Commands ----

    class UpnpException(message: String) : Exception(message)

    /** Sends one SOAP action and returns the response's fields by name. */
    fun call(
        context: Context,
        controlUrl: String,
        serviceType: String,
        action: String,
        args: List<Pair<String, String>>,
    ): Map<String, String> {
        val body = buildString {
            append("<?xml version=\"1.0\" encoding=\"utf-8\"?>")
            append("<s:Envelope xmlns:s=\"http://schemas.xmlsoap.org/soap/envelope/\" s:encodingStyle=\"http://schemas.xmlsoap.org/soap/encoding/\">")
            append("<s:Body><u:$action xmlns:u=\"$serviceType\">")
            for ((k, v) in args) append("<$k>").append(escape(v)).append("</$k>")
            append("</u:$action></s:Body></s:Envelope>")
        }.toByteArray(Charsets.UTF_8)
        val conn = open(context, URL(controlUrl))
        try {
            conn.requestMethod = "POST"
            conn.doOutput = true
            conn.setRequestProperty("Content-Type", "text/xml; charset=\"utf-8\"")
            conn.setRequestProperty("SOAPACTION", "\"$serviceType#$action\"")
            conn.setFixedLengthStreamingMode(body.size)
            conn.outputStream.use { it.write(body) }
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val text = stream?.use { String(it.readBytes(), Charsets.UTF_8) }.orEmpty()
            if (code !in 200..299) {
                val desc = Regex("<errorDescription>(.*?)</errorDescription>", RegexOption.DOT_MATCHES_ALL).find(text)?.groupValues?.get(1)
                val err = Regex("<errorCode>(.*?)</errorCode>").find(text)?.groupValues?.get(1)
                throw UpnpException("$action failed (${err ?: code}${desc?.let { ": $it" } ?: ""})")
            }
            // Flat responses: <Name>value</Name> inside the action response.
            val out = HashMap<String, String>()
            Regex("<([A-Za-z]+)>([^<]*)</\\1>").findAll(text).forEach { m -> out[m.groupValues[1]] = unescape(m.groupValues[2]) }
            return out
        } finally {
            conn.disconnect()
        }
    }

    fun setUri(context: Context, d: DlnaDevice, url: String, metadata: String) {
        call(context, d.avTransportUrl, d.avTransportType, "SetAVTransportURI",
            listOf("InstanceID" to "0", "CurrentURI" to url, "CurrentURIMetaData" to metadata))
    }

    fun play(context: Context, d: DlnaDevice) {
        call(context, d.avTransportUrl, d.avTransportType, "Play", listOf("InstanceID" to "0", "Speed" to "1"))
    }

    fun pause(context: Context, d: DlnaDevice) {
        call(context, d.avTransportUrl, d.avTransportType, "Pause", listOf("InstanceID" to "0"))
    }

    fun stop(context: Context, d: DlnaDevice) {
        call(context, d.avTransportUrl, d.avTransportType, "Stop", listOf("InstanceID" to "0"))
    }

    fun seek(context: Context, d: DlnaDevice, positionMs: Long) {
        call(context, d.avTransportUrl, d.avTransportType, "Seek",
            listOf("InstanceID" to "0", "Unit" to "REL_TIME", "Target" to formatTime(positionMs, millis = false)))
    }

    /** PLAYING, PAUSED_PLAYBACK, STOPPED, TRANSITIONING or NO_MEDIA_PRESENT. */
    fun transportState(context: Context, d: DlnaDevice): String =
        call(context, d.avTransportUrl, d.avTransportType, "GetTransportInfo", listOf("InstanceID" to "0"))["CurrentTransportState"] ?: "STOPPED"

    /** Position and length of the current song, in ms (null when the device doesn't say). */
    fun position(context: Context, d: DlnaDevice): Pair<Long?, Long?> {
        val r = call(context, d.avTransportUrl, d.avTransportType, "GetPositionInfo", listOf("InstanceID" to "0"))
        return parseTime(r["RelTime"]) to parseTime(r["TrackDuration"])
    }

    fun volume(context: Context, d: DlnaDevice): Int? {
        val url = d.renderingUrl ?: return null
        val type = d.renderingType ?: return null
        return call(context, url, type, "GetVolume", listOf("InstanceID" to "0", "Channel" to "Master"))["CurrentVolume"]?.toIntOrNull()
    }

    fun setVolume(context: Context, d: DlnaDevice, volume: Int) {
        val url = d.renderingUrl ?: return
        val type = d.renderingType ?: return
        call(context, url, type, "SetVolume",
            listOf("InstanceID" to "0", "Channel" to "Master", "DesiredVolume" to volume.coerceIn(0, 100).toString()))
    }

    // ---- Formats ----

    /** "0:03:25" (or with ".000" for DIDL durations). */
    fun formatTime(ms: Long, millis: Boolean): String {
        val total = (ms.coerceAtLeast(0L)) / 1000
        val base = "%d:%02d:%02d".format(total / 3600, (total / 60) % 60, total % 60)
        return if (millis) "$base.%03d".format(ms.coerceAtLeast(0L) % 1000) else base
    }

    fun parseTime(text: String?): Long? {
        if (text.isNullOrBlank() || text.startsWith("NOT_IMPLEMENTED")) return null
        val parts = text.split(':')
        if (parts.size != 3) return null
        val h = parts[0].toLongOrNull() ?: return null
        val m = parts[1].toLongOrNull() ?: return null
        val s = parts[2].toDoubleOrNull() ?: return null
        return h * 3_600_000 + m * 60_000 + (s * 1000).toLong()
    }

    fun escape(s: String): String = buildString(s.length) {
        for (c in s) when (c) {
            '&' -> append("&amp;")
            '<' -> append("&lt;")
            '>' -> append("&gt;")
            '"' -> append("&quot;")
            '\'' -> append("&apos;")
            else -> append(c)
        }
    }

    private fun unescape(s: String): String =
        s.replace("&lt;", "<").replace("&gt;", ">").replace("&quot;", "\"").replace("&apos;", "'").replace("&amp;", "&")

    /** Song details shown on the player's screen (DIDL-Lite). */
    fun didl(title: String, artist: String, album: String, durationMs: Long, url: String, mime: String, artUrl: String?): String = buildString {
        append("<DIDL-Lite xmlns=\"urn:schemas-upnp-org:metadata-1-0/DIDL-Lite/\" xmlns:dc=\"http://purl.org/dc/elements/1.1/\" ")
        append("xmlns:upnp=\"urn:schemas-upnp-org:metadata-1-0/upnp/\">")
        append("<item id=\"1\" parentID=\"0\" restricted=\"1\">")
        append("<dc:title>").append(escape(title)).append("</dc:title>")
        append("<dc:creator>").append(escape(artist)).append("</dc:creator>")
        append("<upnp:artist>").append(escape(artist)).append("</upnp:artist>")
        append("<upnp:album>").append(escape(album)).append("</upnp:album>")
        if (artUrl != null) append("<upnp:albumArtURI>").append(escape(artUrl)).append("</upnp:albumArtURI>")
        append("<upnp:class>object.item.audioItem.musicTrack</upnp:class>")
        append("<res protocolInfo=\"http-get:*:").append(mime).append(":*\"")
        if (durationMs > 0) append(" duration=\"").append(formatTime(durationMs, millis = true)).append("\"")
        append(">").append(escape(url)).append("</res>")
        append("</item></DIDL-Lite>")
    }

    /** The type the player is told about, from a file extension. */
    fun mimeForSuffix(suffix: String?): String = when (suffix?.lowercase()?.trimStart('.')) {
        "flac" -> "audio/flac"
        "mp3" -> "audio/mpeg"
        "m4a", "mp4", "aac", "alac" -> "audio/mp4"
        "ogg", "oga", "opus" -> "audio/ogg"
        "wav" -> "audio/wav"
        "aif", "aiff" -> "audio/aiff"
        "dsf" -> "audio/dsf"
        "dff" -> "audio/dff"
        "ape" -> "audio/ape"
        "wma" -> "audio/x-ms-wma"
        else -> "audio/mpeg"
    }

    fun suffixForMime(mime: String?): String = when (mime?.lowercase()) {
        "audio/flac", "audio/x-flac" -> "flac"
        "audio/mpeg", "audio/mp3" -> "mp3"
        "audio/mp4", "audio/x-m4a", "audio/aac" -> "m4a"
        "audio/ogg", "application/ogg", "audio/opus" -> "ogg"
        "audio/wav", "audio/x-wav", "audio/wave" -> "wav"
        "audio/aiff", "audio/x-aiff" -> "aiff"
        "audio/dsf", "audio/x-dsf" -> "dsf"
        else -> "mp3"
    }
}
