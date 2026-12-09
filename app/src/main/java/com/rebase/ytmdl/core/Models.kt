package com.rebase.ytmdl.core
import java.io.File
data class TrackItem(val id: String, val title: String, val artist: String, val album: String = "Single", val watchUrl: String, val thumbUrl: String? = null, val isLocal: Boolean = false, val localFile: File? = null, val durationLabel: String = "")
data class ResolvedAudioSource(val streamUrl: String, val userAgent: String, val headers: Map<String, String>, val mimeType: String, val sourceName: String)
data class LyricLine(val timeMs: Int, val text: String)
