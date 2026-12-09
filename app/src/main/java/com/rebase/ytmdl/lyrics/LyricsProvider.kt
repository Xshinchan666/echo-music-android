package com.rebase.ytmdl.lyrics
import com.rebase.ytmdl.core.LyricLine
import org.json.JSONArray
import java.io.File
import java.net.URL
import java.net.URLEncoder
class LyricsProvider {
    fun parseSyncedLrc(rawLrc: String): List<LyricLine> {
        val result = ArrayList<LyricLine>(); val lineRegex = Regex("\\[(\\d{1,2}):(\\d{2})(?:\\.(\\d{1,3}))?](.*)")
        for (line in rawLrc.lines()) {
            val match = lineRegex.find(line.trim())
            if (match != null) {
                val min = match.groupValues[1].toIntOrNull() ?: 0; val sec = match.groupValues[2].toIntOrNull() ?: 0
                val fracStr = match.groupValues[3]; val msFrac = when (fracStr.length) { 1 -> (fracStr.toIntOrNull() ?: 0) * 100; 2 -> (fracStr.toIntOrNull() ?: 0) * 10; 3 -> fracStr.toIntOrNull() ?: 0; else -> 0 }
                val text = match.groupValues[4].trim()
                if (text.isNotEmpty()) result.add(LyricLine(min * 60_000 + sec * 1000 + msFrac, text))
            }
        }
        return result.sortedBy { it.timeMs }
    }
    fun fetchLyrics(title: String, artist: String, localFile: File?): Pair<List<LyricLine>, String> {
        if (localFile != null) {
            val lrcFile = File(localFile.parentFile, "${localFile.nameWithoutExtension}.lrc")
            if (lrcFile.exists() && lrcFile.length() > 0L) { val raw = lrcFile.readText(); return parseSyncedLrc(raw) to raw }
        }
        val cleanTitle = title.replace(Regex("\\(.*?\\)|\\[.*?]"), "").replace(Regex("official|music|video|lyrics|lirik|audio|hd|4k", RegexOption.IGNORE_CASE), "").trim()
        val cleanArtist = if (artist.equals("YouTube Music", true) || artist.equals("Artis Offline", true)) "" else artist
        return try {
            val resp = URL("https://lrclib.net/api/search?q=${URLEncoder.encode("$cleanTitle $cleanArtist".trim(), "UTF-8")}").readText()
            val arr = JSONArray(resp); var synced = ""; var plain = ""
            for (i in 0 until arr.length()) {
                val obj = arr.getJSONObject(i); val s = obj.optString("syncedLyrics", ""); val p = obj.optString("plainLyrics", "")
                if (s.isNotBlank()) { synced = s; break }
                if (plain.isBlank() && p.isNotBlank()) plain = p
            }
            if (synced.isNotBlank()) parseSyncedLrc(synced) to synced else emptyList<LyricLine>() to plain
        } catch (_: Exception) { emptyList<LyricLine>() to "" }
    }
}
