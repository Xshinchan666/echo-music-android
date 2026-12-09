package com.rebase.ytmdl.innertube

import android.net.Uri
import com.rebase.ytmdl.core.TrackItem
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

class InnerTubeCatalog {

    fun sanitizeWatchUrl(raw: String): String {
        return try {
            val trimmed = raw.trim()
            val uri = Uri.parse(trimmed)
            val vParam = uri.getQueryParameter("v")
            if (!vParam.isNullOrBlank()) return "https://www.youtube.com/watch?v=$vParam"
            if (uri.host.orEmpty().contains("youtu.be") && !uri.lastPathSegment.isNullOrBlank()) {
                return "https://www.youtube.com/watch?v=${uri.lastPathSegment}"
            }
            trimmed.replace("music.youtube.com", "www.youtube.com")
        } catch (_: Exception) {
            raw.trim().replace("music.youtube.com", "www.youtube.com")
        }
    }

    fun extractVideoId(watchUrl: String): String {
        return try {
            val clean = sanitizeWatchUrl(watchUrl)
            val v = Uri.parse(clean).getQueryParameter("v")
            if (!v.isNullOrBlank()) return v
            val m = Regex("([a-zA-Z0-9_-]{11})").find(clean)
            m?.groupValues?.get(1) ?: ""
        } catch (_: Exception) {
            ""
        }
    }

    fun searchTracks(query: String, limit: Int = 20): List<TrackItem> {
        try {
            val url = URL("https://www.youtube.com/youtubei/v1/search?prettyPrint=false")
            val conn = (url.openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                connectTimeout = 6000
                readTimeout = 7000
                doOutput = true
                setRequestProperty("Content-Type", "application/json")
                setRequestProperty("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36")
            }

            val payload = JSONObject().apply {
                put("context", JSONObject().apply {
                    put("client", JSONObject().apply {
                        put("clientName", "WEB")
                        put("clientVersion", "2.20250115.01.00")
                        put("hl", "id")
                        put("gl", "ID")
                    })
                })
                put("query", query.trim())
            }

            conn.outputStream.use { it.write(payload.toString().toByteArray(Charsets.UTF_8)) }

            if (conn.responseCode == 200) {
                val root = JSONObject(conn.inputStream.bufferedReader().readText())
                val out = ArrayList<TrackItem>()
                val seenIds = HashSet<String>()
                collectVideoRenderers(root, out, seenIds, limit)
                return out
            }
        } catch (_: Exception) {}
        return emptyList()
    }

    private fun collectVideoRenderers(
        node: Any?,
        out: MutableList<TrackItem>,
        seenIds: MutableSet<String>,
        limit: Int
    ) {
        if (out.size >= limit || node == null) return
        when (node) {
            is JSONObject -> {
                val vr = node.optJSONObject("videoRenderer")
                if (vr != null) {
                    val videoId = vr.optString("videoId", "")
                    if (videoId.length == 11 && seenIds.add(videoId)) {
                        val title = extractRunsText(vr.optJSONObject("title")).ifBlank { "Lagu Tenun Music" }
                        val artist = extractRunsText(vr.optJSONObject("ownerText"))
                            .ifBlank { extractRunsText(vr.optJSONObject("longBylineText")) }
                            .ifBlank { "YouTube Music" }
                        val duration = vr.optJSONObject("lengthText")?.optString("simpleText", "") ?: ""
                        out.add(
                            TrackItem(
                                id = videoId,
                                title = title,
                                artist = artist,
                                album = if (duration.isNotBlank()) duration else "Tenun Stream",
                                watchUrl = "https://www.youtube.com/watch?v=$videoId",
                                thumbUrl = "https://i.ytimg.com/vi/$videoId/hqdefault.jpg",
                                isLocal = false,
                                durationLabel = duration
                            )
                        )
                    }
                }
                val keys = node.keys()
                while (keys.hasNext() && out.size < limit) {
                    val k = keys.next()
                    collectVideoRenderers(node.opt(k), out, seenIds, limit)
                }
            }
            is JSONArray -> {
                for (i in 0 until node.length()) {
                    if (out.size >= limit) break
                    collectVideoRenderers(node.opt(i), out, seenIds, limit)
                }
            }
        }
    }

    private fun extractRunsText(obj: JSONObject?): String {
        if (obj == null) return ""
        val simple = obj.optString("simpleText", "")
        if (simple.isNotBlank()) return simple
        val runs = obj.optJSONArray("runs") ?: return ""
        val sb = StringBuilder()
        for (i in 0 until runs.length()) {
            sb.append(runs.optJSONObject(i)?.optString("text", "") ?: "")
        }
        return sb.toString().trim()
    }
}
