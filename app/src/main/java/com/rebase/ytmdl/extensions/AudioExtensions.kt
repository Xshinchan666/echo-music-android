package com.rebase.ytmdl.extensions

import com.rebase.ytmdl.core.ResolvedAudioSource
import com.yausername.youtubedl_android.YoutubeDL
import com.yausername.youtubedl_android.YoutubeDLRequest
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

interface AudioExtension {
    val name: String
    fun resolveStream(videoId: String, watchUrl: String): ResolvedAudioSource?
}

class InnerTubeClientExtension : AudioExtension {
    override val name = "Tenun InnerTube Extension"

    private data class ClientSpec(
        val clientName: String,
        val clientVersion: String,
        val clientIdHeader: String,
        val androidSdk: Int?,
        val deviceModel: String?,
        val osVersion: String?,
        val userAgent: String
    )

    private val specs = listOf(
        ClientSpec(
            clientName = "ANDROID_VR",
            clientVersion = "1.60.19",
            clientIdHeader = "28",
            androidSdk = 32,
            deviceModel = "Quest 3",
            osVersion = "12",
            userAgent = "com.google.android.apps.youtube.vr.oculus/1.60.19 (Linux; U; Android 12; Quest 3 Build/SQ3A.220605.009.A1) gzip"
        ),
        ClientSpec(
            clientName = "IOS",
            clientVersion = "19.45.4",
            clientIdHeader = "5",
            androidSdk = null,
            deviceModel = "iPhone16,2",
            osVersion = "18.1.0.22B83",
            userAgent = "com.google.ios.youtube/19.45.4 (iPhone16,2; U; CPU iOS 18_1_0 like Mac OS X;)"
        )
    )

    override fun resolveStream(videoId: String, watchUrl: String): ResolvedAudioSource? {
        if (videoId.isBlank()) return null
        for (spec in specs) {
            try {
                val url = URL("https://www.youtube.com/youtubei/v1/player?prettyPrint=false")
                val conn = (url.openConnection() as HttpURLConnection).apply {
                    requestMethod = "POST"
                    connectTimeout = 5000
                    readTimeout = 6000
                    doOutput = true
                    setRequestProperty("Content-Type", "application/json")
                    setRequestProperty("User-Agent", spec.userAgent)
                    setRequestProperty("X-YouTube-Client-Name", spec.clientIdHeader)
                    setRequestProperty("X-YouTube-Client-Version", spec.clientVersion)
                }

                val clientObj = JSONObject().apply {
                    put("clientName", spec.clientName)
                    put("clientVersion", spec.clientVersion)
                    put("hl", "id")
                    put("gl", "ID")
                    if (spec.androidSdk != null) put("androidSdkVersion", spec.androidSdk)
                    if (spec.deviceModel != null) put("deviceModel", spec.deviceModel)
                    if (spec.osVersion != null) put("osVersion", spec.osVersion)
                }

                val body = JSONObject().apply {
                    put("context", JSONObject().apply { put("client", clientObj) })
                    put("videoId", videoId)
                    put("contentCheckOk", true)
                    put("racyCheckOk", true)
                }

                conn.outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }

                if (conn.responseCode == 200) {
                    val json = JSONObject(conn.inputStream.bufferedReader().readText())
                    val streamingData = json.optJSONObject("streamingData") ?: continue

                    // Cek HLS manifestUrl jika tersedia (paling stabil di ExoPlayer)
                    val hlsUrl = streamingData.optString("hlsManifestUrl", "")
                    if (hlsUrl.startsWith("http")) {
                        return ResolvedAudioSource(
                            streamUrl = hlsUrl,
                            userAgent = spec.userAgent,
                            headers = mapOf("User-Agent" to spec.userAgent),
                            mimeType = "application/x-mpegURL",
                            sourceName = "${spec.clientName} HLS"
                        )
                    }

                    val adaptiveFormats = streamingData.optJSONArray("adaptiveFormats") ?: continue
                    var bestUrl = ""
                    var bestBitrate = 0
                    var bestMime = "audio/mp4"

                    for (i in 0 until adaptiveFormats.length()) {
                        val fmt = adaptiveFormats.getJSONObject(i)
                        val mime = fmt.optString("mimeType", "")
                        val directUrl = fmt.optString("url", "")
                        val bitrate = fmt.optInt("bitrate", 0)
                        if (mime.startsWith("audio/") && directUrl.startsWith("http") && bitrate > bestBitrate) {
                            bestBitrate = bitrate
                            bestUrl = directUrl
                            bestMime = mime.substringBefore(";")
                        }
                    }

                    if (bestUrl.isNotBlank()) {
                        return ResolvedAudioSource(
                            streamUrl = bestUrl,
                            userAgent = spec.userAgent,
                            headers = mapOf("User-Agent" to spec.userAgent),
                            mimeType = bestMime,
                            sourceName = spec.clientName
                        )
                    }
                }
            } catch (_: Exception) {}
        }
        return null
    }
}

class YoutubeDlFallbackExtension(private val isEngineReady: () -> Boolean) : AudioExtension {
    override val name = "YtDlp Cipher Extension"

    override fun resolveStream(videoId: String, watchUrl: String): ResolvedAudioSource? {
        val deadline = System.currentTimeMillis() + 8000L
        while (!isEngineReady() && System.currentTimeMillis() < deadline) {
            try { Thread.sleep(150) } catch (_: Exception) {}
        }
        if (!isEngineReady()) return null

        val profiles = listOf(
            "android_vr" to "com.google.android.apps.youtube.vr.oculus/1.60.19 (Linux; U; Android 12; Quest 3 Build/SQ3A.220605.009.A1) gzip",
            "ios" to "com.google.ios.youtube/19.45.4 (iPhone16,2; U; CPU iOS 18_1_0 like Mac OS X;)",
            "tv_embedded" to "Mozilla/5.0 (ChromiumStylePlatform) Cobalt/Version",
            "android_sdkless" to "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 Chrome/131.0.0.0 Mobile Safari/537.36"
        )
        for ((client, ua) in profiles) {
            try {
                val req = YoutubeDLRequest(watchUrl).apply {
                    addOption("-g")
                    addOption("-f", "bestaudio[ext=m4a]/bestaudio/best")
                    addOption("--no-playlist")
                    addOption("--no-warnings")
                    addOption("--force-ipv4")
                    addOption("--extractor-args", "youtube:player_client=$client")
                }
                val res = YoutubeDL.getInstance().execute(req, "ext_${videoId}_$client")
                val url = res.out.trim().lines().firstOrNull { it.startsWith("http") } ?: ""
                if (url.isNotBlank()) {
                    return ResolvedAudioSource(
                        streamUrl = url,
                        userAgent = ua,
                        headers = mapOf("User-Agent" to ua),
                        mimeType = "audio/mp4",
                        sourceName = "YtDlp ($client)"
                    )
                }
            } catch (_: Exception) {}
        }
        return null
    }
}
