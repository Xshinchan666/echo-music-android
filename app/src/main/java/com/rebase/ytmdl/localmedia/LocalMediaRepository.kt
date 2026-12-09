package com.rebase.ytmdl.localmedia
import android.os.Environment
import com.rebase.ytmdl.core.TrackItem
import java.io.File
import java.util.Locale
class LocalMediaRepository {
    fun getMusicDirectory(): File {
        val dir = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), "YT_Music")
        if (!dir.exists()) dir.mkdirs()
        return dir
    }
    fun getAllLocalTracks(): List<TrackItem> {
        val dir = getMusicDirectory()
        return dir.listFiles()?.filter { it.isFile }?.sortedByDescending { it.lastModified() }.orEmpty().map { f ->
            val sizeMb = String.format(Locale.US, "%.1f MB", f.length() / (1024.0 * 1024.0))
            TrackItem(id = f.absolutePath, title = f.nameWithoutExtension, artist = "Artis Offline", album = "${f.extension.uppercase()} • $sizeMb", watchUrl = f.absolutePath, isLocal = true, localFile = f)
        }
    }
}
