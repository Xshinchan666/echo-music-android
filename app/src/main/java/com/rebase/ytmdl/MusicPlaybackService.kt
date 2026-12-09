package com.rebase.ytmdl

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaMetadataRetriever
import android.media.audiofx.BassBoost
import android.media.audiofx.Equalizer
import android.media.audiofx.Virtualizer
import android.net.Uri
import android.os.Binder
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import com.rebase.ytmdl.core.ResolvedAudioSource
import java.io.File

data class RemoteMixItem(
    val title: String,
    val artist: String,
    val watchUrl: String,
    val thumbUrl: String? = null
)

class MusicPlaybackService : Service() {

    inner class LocalBinder : Binder() {
        fun getService(): MusicPlaybackService = this@MusicPlaybackService
    }

    private val binder = LocalBinder()
    private var exoPlayer: ExoPlayer? = null
    private var equalizer: Equalizer? = null
    private var bassBoost: BassBoost? = null
    private var virtualizer: Virtualizer? = null

    var playlist: List<File> = emptyList()
    var currentIndex: Int = -1
    var currentFile: File? = null

    var remoteMixPlaylist: List<RemoteMixItem> = emptyList()
    var remoteMixIndex: Int = -1
    var currentStreamUrl: String? = null

    var currentTitle: String = "Belum ada lagu diputar"
    var currentArtist: String = "Echo Music Engine"
    var currentCover: Bitmap? = null
    var isRepeatOne: Boolean = false
    var isShuffle: Boolean = false

    var eqEnabled: Boolean = true
    val bandLevels = IntArray(5) { 0 }
    var bassStrength: Short = 400
    var virtStrength: Short = 500

    var onStateChanged: (() -> Unit)? = null
    var onRequestRemoteTrack: ((RemoteMixItem) -> Unit)? = null
    var onStreamError: ((String) -> Unit)? = null

    override fun onBind(intent: Intent?): IBinder = binder

    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()
        initExoPlayer()
    }

    private fun initExoPlayer() {
        val audioAttrs = AudioAttributes.Builder()
            .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC)
            .setUsage(C.USAGE_MEDIA)
            .build()

        exoPlayer = ExoPlayer.Builder(this)
            .setAudioAttributes(audioAttrs, true)
            .setHandleAudioBecomingNoisy(true)
            .build()
            .apply {
                addListener(object : Player.Listener {
                    override fun onIsPlayingChanged(isPlaying: Boolean) {
                        updateForegroundNotification()
                        onStateChanged?.invoke()
                    }

                    override fun onPlaybackStateChanged(playbackState: Int) {
                        if (playbackState == Player.STATE_READY) {
                            attachAudioEffects(audioSessionId)
                            updateForegroundNotification()
                            onStateChanged?.invoke()
                        } else if (playbackState == Player.STATE_ENDED) {
                            if (isRepeatOne) {
                                seekTo(0)
                                play()
                            } else {
                                playNext()
                            }
                        }
                    }

                    override fun onPlayerError(error: PlaybackException) {
                        val failedUrl = currentStreamUrl
                        updateForegroundNotification()
                        onStateChanged?.invoke()
                        if (!failedUrl.isNullOrBlank()) {
                            onStreamError?.invoke(failedUrl)
                        }
                    }
                })
            }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            "ACTION_TOGGLE" -> togglePlayPause()
            "ACTION_NEXT" -> playNext()
            "ACTION_PREV" -> playPrevious()
        }
        return START_STICKY
    }

    fun playFromList(files: List<File>, index: Int) {
        if (files.isEmpty() || index !in files.indices) return
        remoteMixPlaylist = emptyList()
        remoteMixIndex = -1
        playlist = files
        currentIndex = index
        playFile(files[index])
    }

    fun playResolvedSource(
        resolved: ResolvedAudioSource,
        youtubeWatchUrl: String,
        title: String,
        artist: String,
        cover: Bitmap? = null
    ) {
        val player = exoPlayer ?: return
        currentFile = null
        currentStreamUrl = youtubeWatchUrl
        currentTitle = title
        currentArtist = artist
        currentCover = cover

        val httpFactory = DefaultHttpDataSource.Factory()
            .setUserAgent(resolved.userAgent)
            .setDefaultRequestProperties(resolved.headers)
            .setAllowCrossProtocolRedirects(true)
            .setConnectTimeoutMs(8000)
            .setReadTimeoutMs(10000)

        val mediaSource = ProgressiveMediaSource.Factory(httpFactory)
            .createMediaSource(MediaItem.fromUri(Uri.parse(resolved.streamUrl)))

        player.stop()
        player.setMediaSource(mediaSource)
        player.prepare()
        player.playWhenReady = true

        updateForegroundNotification()
        onStateChanged?.invoke()
    }

    private fun playFile(file: File) {
        val player = exoPlayer ?: return
        currentFile = file
        currentStreamUrl = null
        extractMetadata(file)

        player.stop()
        player.setMediaItem(MediaItem.fromUri(Uri.fromFile(file)))
        player.prepare()
        player.playWhenReady = true

        updateForegroundNotification()
        onStateChanged?.invoke()
    }

    private fun attachAudioEffects(sessionId: Int) {
        if (sessionId == C.AUDIO_SESSION_ID_UNSET || sessionId == 0) return
        try {
            releaseAudioEffects()
            equalizer = Equalizer(0, sessionId).apply {
                enabled = eqEnabled
                val bands = numberOfBands.toInt().coerceAtMost(5)
                for (i in 0 until bands) {
                    setBandLevel(i.toShort(), bandLevels[i].toShort())
                }
            }
            bassBoost = BassBoost(0, sessionId).apply {
                enabled = eqEnabled
                if (strengthSupported) setStrength(bassStrength)
            }
            virtualizer = Virtualizer(0, sessionId).apply {
                enabled = eqEnabled
                if (strengthSupported) setStrength(virtStrength)
            }
        } catch (_: Exception) {}
    }

    fun setEqualizerEnabled(enabled: Boolean) {
        eqEnabled = enabled
        try {
            equalizer?.enabled = enabled
            bassBoost?.enabled = enabled
            virtualizer?.enabled = enabled
        } catch (_: Exception) {}
    }

    fun setBandGain(bandIndex: Int, levelMb: Int) {
        if (bandIndex in 0..4) {
            bandLevels[bandIndex] = levelMb
            try { equalizer?.setBandLevel(bandIndex.toShort(), levelMb.toShort()) } catch (_: Exception) {}
        }
    }

    fun setBassLevel(strength: Int) {
        bassStrength = strength.coerceIn(0, 1000).toShort()
        try { bassBoost?.setStrength(bassStrength) } catch (_: Exception) {}
    }

    fun setVirtualizerLevel(strength: Int) {
        virtStrength = strength.coerceIn(0, 1000).toShort()
        try { virtualizer?.setStrength(virtStrength) } catch (_: Exception) {}
    }

    private fun releaseAudioEffects() {
        try { equalizer?.release() } catch (_: Exception) {}
        try { bassBoost?.release() } catch (_: Exception) {}
        try { virtualizer?.release() } catch (_: Exception) {}
        equalizer = null
        bassBoost = null
        virtualizer = null
    }

    private fun extractMetadata(file: File) {
        val mmr = MediaMetadataRetriever()
        try {
            mmr.setDataSource(file.absolutePath)
            val metaTitle = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_TITLE)
            val metaArtist = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ARTIST)
            currentTitle = if (!metaTitle.isNullOrBlank()) metaTitle else file.nameWithoutExtension
            currentArtist = if (!metaArtist.isNullOrBlank()) metaArtist else "Artis Offline"
            val artBytes = mmr.embeddedPicture
            currentCover = if (artBytes != null) {
                BitmapFactory.decodeByteArray(artBytes, 0, artBytes.size)
            } else {
                null
            }
        } catch (_: Exception) {
            currentTitle = file.nameWithoutExtension
            currentArtist = "Artis Offline"
            currentCover = null
        } finally {
            try { mmr.release() } catch (_: Exception) {}
        }
    }

    fun togglePlayPause() {
        val player = exoPlayer ?: return
        if (player.isPlaying) player.pause() else player.play()
        updateForegroundNotification()
        onStateChanged?.invoke()
    }

    fun playNext() {
        if (currentStreamUrl != null && remoteMixPlaylist.isNotEmpty()) {
            remoteMixIndex = if (isShuffle) {
                remoteMixPlaylist.indices.random()
            } else {
                (remoteMixIndex + 1) % remoteMixPlaylist.size
            }
            onRequestRemoteTrack?.invoke(remoteMixPlaylist[remoteMixIndex])
            return
        }
        if (playlist.isEmpty()) return
        currentIndex = if (isShuffle) {
            playlist.indices.random()
        } else {
            (currentIndex + 1) % playlist.size
        }
        playFile(playlist[currentIndex])
    }

    fun playPrevious() {
        if (currentStreamUrl != null && remoteMixPlaylist.isNotEmpty()) {
            remoteMixIndex = if (remoteMixIndex - 1 < 0) remoteMixPlaylist.size - 1 else remoteMixIndex - 1
            onRequestRemoteTrack?.invoke(remoteMixPlaylist[remoteMixIndex])
            return
        }
        if (playlist.isEmpty()) return
        currentIndex = if (currentIndex - 1 < 0) playlist.size - 1 else currentIndex - 1
        playFile(playlist[currentIndex])
    }

    fun isPlaying(): Boolean = exoPlayer?.isPlaying == true
    fun getDuration(): Int = (exoPlayer?.duration ?: 0L).coerceAtLeast(0L).toInt()
    fun getCurrentPosition(): Int = (exoPlayer?.currentPosition ?: 0L).coerceAtLeast(0L).toInt()
    fun seekTo(ms: Int) { exoPlayer?.seekTo(ms.toLong()) }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val ch = NotificationChannel(
                "ytm_bg_player",
                "Pemutar Musik Notifikasi",
                NotificationManager.IMPORTANCE_DEFAULT
            ).apply {
                setShowBadge(false)
                setSound(null, null)
            }
            getSystemService(NotificationManager::class.java).createNotificationChannel(ch)
        }
    }

    private fun actionPendingIntent(action: String, reqCode: Int): PendingIntent {
        val intent = Intent(this, MusicPlaybackService::class.java).setAction(action)
        return PendingIntent.getService(
            this,
            reqCode,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }

    private fun updateForegroundNotification() {
        val openAppIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val playing = isPlaying()
        val playIcon = if (playing) android.R.drawable.ic_media_pause else android.R.drawable.ic_media_play
        val playLabel = if (playing) "Pause" else "Play"
        val coverBmp = currentCover ?: BitmapFactory.decodeResource(resources, R.mipmap.ic_launcher)

        val bigStyle = NotificationCompat.BigPictureStyle()
            .bigPicture(coverBmp)
            .bigLargeIcon(null as Bitmap?)
            .setSummaryText(currentArtist)

        val notif = NotificationCompat.Builder(this, "ytm_bg_player")
            .setContentTitle(currentTitle)
            .setContentText("$currentArtist • ${if (playing) "Sedang Diputar" else "Dijeda"}")
            .setSubText(if (currentStreamUrl != null) "Media3 ExoPlayer • Echo" else "Echo Offline")
            .setSmallIcon(android.R.drawable.ic_media_play)
            .setLargeIcon(coverBmp)
            .setContentIntent(openAppIntent)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .setCategory(NotificationCompat.CATEGORY_TRANSPORT)
            .setStyle(bigStyle)
            .addAction(android.R.drawable.ic_media_previous, "Prev", actionPendingIntent("ACTION_PREV", 10))
            .addAction(playIcon, playLabel, actionPendingIntent("ACTION_TOGGLE", 11))
            .addAction(android.R.drawable.ic_media_next, "Next", actionPendingIntent("ACTION_NEXT", 12))
            .setOngoing(playing)
            .setOnlyAlertOnce(true)
            .build()

        startForeground(101, notif)
    }

    override fun onDestroy() {
        super.onDestroy()
        releaseAudioEffects()
        exoPlayer?.release()
        exoPlayer = null
    }
}
