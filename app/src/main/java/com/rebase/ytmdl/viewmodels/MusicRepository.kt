package com.rebase.ytmdl.viewmodels
import com.rebase.ytmdl.core.LyricLine
import com.rebase.ytmdl.core.ResolvedAudioSource
import com.rebase.ytmdl.core.TrackItem
import com.rebase.ytmdl.innertube.InnerTubeCatalog
import com.rebase.ytmdl.localmedia.LocalMediaRepository
import com.rebase.ytmdl.lyrics.LyricsProvider
import com.rebase.ytmdl.playback.AudioResolver
import java.io.File
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
class MusicRepository(val catalog: InnerTubeCatalog, val resolver: AudioResolver, val lyricsProvider: LyricsProvider, val localRepo: LocalMediaRepository) {
    private val searchCache = ConcurrentHashMap<String, List<TrackItem>>()
    fun searchCatalog(query: String): List<TrackItem> {
        val key = query.trim().lowercase(Locale.US); searchCache[key]?.let { if (it.isNotEmpty()) return it }
        val results = catalog.searchTracks(query); if (results.isNotEmpty()) searchCache[key] = results; return results
    }
    fun resolveAudioSource(watchUrl: String, bypassCache: Boolean = false): ResolvedAudioSource? = resolver.resolve(watchUrl, bypassCache)
    fun getLyrics(title: String, artist: String, localFile: File?): Pair<List<LyricLine>, String> = lyricsProvider.fetchLyrics(title, artist, localFile)
    fun getLocalTracks(): List<TrackItem> = localRepo.getAllLocalTracks()
}
