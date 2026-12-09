package com.rebase.ytmdl.extensions
import com.rebase.ytmdl.core.ResolvedAudioSource
import com.yausername.youtubedl_android.YoutubeDL
import com.yausername.youtubedl_android.YoutubeDLRequest
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
interface AudioExtension { val name: String; fun resolveStream(videoId: String, watchUrl: String): ResolvedAudioSource? }
class InnerTubeClientExtension : AudioExtension {
    override val name = "InnerTube Direct Extension"
    private data class ClientSpec(val clientName: String, val clientVersion: String, val androidSdk: Int?, val deviceModel: String?, val osVersion: String?, val userAgent: String)
    private val specs = listOf(
        ClientSpec("ANDROID_VR", "1.60.19", 32, "Quest 3", "12", "com.google.android.apps.youtube.vr.oculus/1.60.19 (Linux; U; Android 12; Quest 3 Build/SQ3A.220605.009.A1) gzip"),
        ClientSpec("IOS", "19.29.1", null, "iPhone16,2", "17.5.1.21F90", "com.google.ios.youtube/19.29.1 (iPhone16,2; U; CPU iOS 17_5_1 like Mac OS X;)")
    )
    override fun resolveStream(videoId: String, watchUrl: String): ResolvedAudioSource? {
        if (videoId.isBlank()) return null
        for (spec in specs) {
            try {
                val conn = (URL("https://www.youtube.com/youtubei/v1/player?prettyPrint=false").openConnection() as HttpURLConnection).apply {
                    requestMethod = "POST"; connectTimeout = 4000; readTimeout = 4500; doOutput = true
                    setRequestProperty("Content-Type", "application/json"); setRequestProperty("User-Agent", spec.userAgent)
                    setRequestProperty("X-YouTube-Client-Name", if (spec.clientName == "IOS") "5" else "28"); setRequestProperty("X-YouTube-Client-Version", spec.clientVersion)
                }
                val body = JSONObject().apply {
                    put("context", JSONObject().apply { put("client", JSONObject().apply {
                        put("clientName", spec.clientName); put("clientVersion", spec.clientVersion); put("hl", "id"); put("gl", "ID")
                        if (spec.androidSdk != null) put("androidSdkVersion", spec.androidSdk)
                        if (spec.deviceModel != null) put("deviceModel", spec.deviceModel)
                        if (spec.osVersion != null) put("osVersion", spec.osVersion)
                    }) })
                    put("videoId", videoId); put("contentCheckOk", true); put("racyCheckOk", true)
                }
                conn.outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }
                if (conn.responseCode == 200) {
                    val json = JSONObject(conn.inputStream.bufferedReader().readText())
                    val streamingData = json.optJSONObject("streamingData") ?: continue
                    val adaptiveFormats = streamingData.optJSONArray("adaptiveFormats") ?: continue
                    var bestUrl = ""; var bestBitrate = 0; var bestMime = "audio/mp4"
                    for (i in 0 until adaptiveFormats.length()) {
                        val fmt = adaptiveFormats.getJSONObject(i); val mime = fmt.optString("mimeType", ""); val directUrl = fmt.optString("url", ""); val bitrate = fmt.optInt("bitrate", 0)
                        if (mime.startsWith("audio/") && directUrl.startsWith("http") && bitrate > bestBitrate) { bestBitrate = bitrate; bestUrl = directUrl; bestMime = mime.substringBefore(";") }
                    }
                    if (bestUrl.isNotBlank()) return ResolvedAudioSource(bestUrl, spec.userAgent, mapOf("User-Agent" to spec.userAgent), bestMime, "$name (${spec.clientName})")
                }
            } catch (_: Exception) {}
        }
        return null
    }
}
class YoutubeDlFallbackExtension(private val isEngineReady: () -> Boolean) : AudioExtension {
    override val name = "YtDlp Cipher Extension"
    override fun resolveStream(videoId: String, watchUrl: String): ResolvedAudioSource? {
        if (!isEngineReady()) return null
        val profiles = listOf("android_vr" to "com.google.android.apps.youtube.vr.oculus/1.60.19 (Linux; U; Android 12; Quest 3 Build/SQ3A.220605.009.A1) gzip", "ios" to "com.google.ios.youtube/19.29.1 (iPhone16,2; U; CPU iOS 17_5_1 like Mac OS X;)", "tv_embedded" to "Mozilla/5.0 (ChromiumStylePlatform) Cobalt/Version")
        for ((client, ua) in profiles) {
            try {
                val req = YoutubeDLRequest(watchUrl).apply {
                    addOption("-g"); addOption("-f", "bestaudio[ext=m4a]/bestaudio/best"); addOption("--no-playlist"); addOption("--no-warnings"); addOption("--force-ipv4"); addOption("--extractor-args", "youtube:player_client=$client")
                }
                val res = YoutubeDL.getInstance().execute(req, "ext_${videoId}_$client")
                val url = res.out.trim().lines().firstOrNull { it.startsWith("http") } ?: ""
                if (url.isNotBlank()) return ResolvedAudioSource(url, ua, mapOf("User-Agent" to ua), "audio/mp4", "$name ($client)")
            } catch (_: Exception) {}
        }
        return null
    }
}
