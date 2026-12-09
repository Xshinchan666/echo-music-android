package com.rebase.ytmdl.playback
import com.rebase.ytmdl.core.ResolvedAudioSource
import com.rebase.ytmdl.extensions.AudioExtension
import com.rebase.ytmdl.innertube.InnerTubeCatalog
import java.util.concurrent.ConcurrentHashMap
class AudioResolver(private val catalog: InnerTubeCatalog, private val extensions: List<AudioExtension>) {
    private val cache = ConcurrentHashMap<String, ResolvedAudioSource>()
    fun resolve(watchUrl: String, bypassCache: Boolean = false): ResolvedAudioSource? {
        val cleanUrl = catalog.sanitizeWatchUrl(watchUrl)
        val videoId = catalog.extractVideoId(cleanUrl)
        if (!bypassCache) cache[cleanUrl]?.let { return it } else cache.remove(cleanUrl)
        for (ext in extensions) {
            val resolved = ext.resolveStream(videoId, cleanUrl)
            if (resolved != null && resolved.streamUrl.isNotBlank()) { cache[cleanUrl] = resolved; return resolved }
        }
        return null
    }
}
