package com.rebase.ytmdl.innertube
import android.net.Uri
import com.rebase.ytmdl.core.TrackItem
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
class InnerTubeCatalog {
    fun sanitizeWatchUrl(raw: String): String {
        return try {
            val uri = Uri.parse(raw)
            val vParam = uri.getQueryParameter("v")
            if (!vParam.isNullOrBlank()) return "https://www.youtube.com/watch?v=$vParam"
            if (uri.host.orEmpty().contains("youtu.be") && !uri.lastPathSegment.isNullOrBlank()) return "https://www.youtube.com/watch?v=${uri.lastPathSegment}"
            raw.replace("music.youtube.com", "www.youtube.com")
        } catch (_: Exception) { raw.replace("music.youtube.com", "www.youtube.com") }
    }
    fun extractVideoId(watchUrl: String): String = try { Uri.parse(sanitizeWatchUrl(watchUrl)).getQueryParameter("v") ?: "" } catch (_: Exception) { "" }
    fun searchTracks(query: String, limit: Int = 18): List<TrackItem> {
        try {
            val url = URL("https://www.youtube.com/youtubei/v1/search?prettyPrint=false")
            val conn = (url.openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"; connectTimeout = 4500; readTimeout = 5000; doOutput = true
                setRequestProperty("Content-Type", "application/json")
                setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android 16) AppleWebKit/537.36 Chrome/131.0.0.0 Mobile Safari/537.36")
            }
            val payload = JSONObject().apply {
                put("context", JSONObject().apply { put("client", JSONObject().apply { put("clientName", "WEB"); put("clientVersion", "2.20250101.00.00"); put("hl", "id"); put("gl", "ID") }) })
                put("query", "$query song audio")
            }
            conn.outputStream.use { it.write(payload.toString().toByteArray(Charsets.UTF_8)) }
            if (conn.responseCode == 200) {
                val rawJson = conn.inputStream.bufferedReader().readText()
                val out = ArrayList<TrackItem>(); val seenIds = HashSet<String>()
                val regex = Regex("\"videoRenderer\":\\{\"videoId\":\"([a-zA-Z0-9_-]{11})\".*?\"title\":\\{\"runs\":\\[\\{\"text\":\"(.*?)\"\\}\\].*?\"longBylineText\":\\{\"runs\":\\[\\{\"text\":\"(.*?)\"")
                for (match in regex.findAll(rawJson)) {
                    val id = match.groupValues[1]
                    if (seenIds.add(id)) {
                        out.add(TrackItem(id = id, title = match.groupValues[2].replace("\\\"", "\"").replace("\\u0026", "&").replace("\\/", "/"), artist = match.groupValues[3].replace("\\\"", "\"").replace("\\u0026", "&").replace("\\/", "/"), album = "YouTube Music", watchUrl = "https://www.youtube.com/watch?v=$id", thumbUrl = "https://i.ytimg.com/vi/$id/hqdefault.jpg", isLocal = false))
                        if (out.size >= limit) break
                    }
                }
                return out
            }
        } catch (_: Exception) {}
        return emptyList()
    }
}
