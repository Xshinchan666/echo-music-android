package com.rebase.ytmdl

import android.animation.ObjectAnimator
import android.animation.PropertyValuesHolder
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.provider.Settings
import android.text.Editable
import android.text.Spannable
import android.text.SpannableStringBuilder
import android.text.TextWatcher
import android.text.style.ForegroundColorSpan
import android.text.style.RelativeSizeSpan
import android.text.style.StyleSpan
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.animation.DecelerateInterpolator
import android.view.animation.OvershootInterpolator
import android.view.inputmethod.EditorInfo
import android.widget.*
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.NotificationCompat
import com.rebase.ytmdl.core.LyricLine
import com.rebase.ytmdl.core.TrackItem
import com.rebase.ytmdl.extensions.InnerTubeClientExtension
import com.rebase.ytmdl.extensions.YoutubeDlFallbackExtension
import com.rebase.ytmdl.innertube.InnerTubeCatalog
import com.rebase.ytmdl.localmedia.LocalMediaRepository
import com.rebase.ytmdl.lyrics.LyricsProvider
import com.rebase.ytmdl.playback.AudioResolver
import com.rebase.ytmdl.viewmodels.MusicRepository
import com.yausername.ffmpeg.FFmpeg
import com.yausername.youtubedl_android.YoutubeDL
import com.yausername.youtubedl_android.YoutubeDLRequest
import java.io.File
import java.net.URL
import java.util.Locale
import java.util.concurrent.Executors

class MainActivity : AppCompatActivity() {

    private lateinit var rootFrame: FrameLayout
    private lateinit var topHeaderBar: LinearLayout
    private lateinit var downloadBanner: LinearLayout
    private lateinit var tvDownloadNotice: TextView
    private lateinit var progressBar: ProgressBar
    private lateinit var tvTopHeaderTitle: TextView

    private lateinit var pageHome: LinearLayout
    private lateinit var pageExplore: LinearLayout
    private lateinit var pageLibrary: LinearLayout
    private lateinit var pageSettings: ScrollView

    private lateinit var exploreIdleSection: LinearLayout
    private lateinit var lvExploreResults: ListView

    private lateinit var fullPlayerOverlay: LinearLayout
    private lateinit var queueOverlay: LinearLayout
    private lateinit var eqOverlay: LinearLayout

    private lateinit var miniPlayer: LinearLayout
    private lateinit var ivMiniCover: ImageView
    private lateinit var tvMiniTitle: TextView
    private lateinit var tvMiniArtist: TextView
    private lateinit var btnMiniPlayPause: ImageButton

    private lateinit var ivFullCover: ImageView
    private lateinit var lyricsContainer: ScrollView
    private lateinit var tvLyricsBody: TextView
    private lateinit var tvFullTitle: TextView
    private lateinit var tvFullArtist: TextView
    private lateinit var btnToggleLyrics: ImageButton
    private lateinit var btnPlayerDownload: ImageButton
    private lateinit var btnFavoriteToggle: ImageButton
    private lateinit var seekBarFull: SeekBar
    private lateinit var tvCurTime: TextView
    private lateinit var tvTotTime: TextView
    private lateinit var btnFullPlayPause: ImageButton
    private lateinit var btnFullShuffle: ImageButton
    private lateinit var btnFullRepeat: ImageButton
    private lateinit var spectrumView: SpectrumVisualizerView
    private lateinit var playerBottomDrawerContent: LinearLayout
    private lateinit var tvBottomDrawerHeader: TextView
    private lateinit var lvPlayerBottomMix: ListView
    private var activeBottomDrawerTab: Int = -1

    private val homeTracks = ArrayList<TrackItem>()
    private val exploreTracks = ArrayList<TrackItem>()
    private val libraryTracks = ArrayList<TrackItem>()
    private val queueTracks = ArrayList<TrackItem>()
    private val bottomMixTracks = ArrayList<TrackItem>()
    private val recentQueries = ArrayList<String>()

    private val syncedLyricsList = ArrayList<LyricLine>()
    private var lastHighlightedLyricIdx = -1

    private val ioPool = Executors.newFixedThreadPool(4)

    private lateinit var homeAdapter: BaseAdapter
    private lateinit var exploreAdapter: BaseAdapter
    private lateinit var libraryAdapter: BaseAdapter
    private lateinit var queueAdapter: BaseAdapter
    private lateinit var bottomMixAdapter: BaseAdapter
    private lateinit var recentAdapter: BaseAdapter

    private var useHiResMp3 = true
    private var lyricsVisible = false
    private var currentHomeSubTab = 0
    private var eqPresetIdx = 0
    @Volatile private var engineReady = false
    @Volatile private var activeStreamToken = 0L
    @Volatile private var retriedCurrentError = false
    private var downloadNotifSeq = 200

    private lateinit var repository: MusicRepository

    private var musicService: MusicPlaybackService? = null
    private var serviceBound = false
    private val uiHandler = Handler(Looper.getMainLooper())

    private val prefs by lazy { getSharedPreferences("music_pro_prefs", Context.MODE_PRIVATE) }

    private val serviceConnection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
            val binder = service as MusicPlaybackService.LocalBinder
            musicService = binder.getService().apply {
                onStateChanged = { runOnUiThread { syncAllPlayerViews() } }
                onStreamError = { failedWatchUrl ->
                    runOnUiThread {
                        if (!retriedCurrentError && failedWatchUrl.isNotBlank()) {
                            retriedCurrentError = true
                            val retryItem = TrackItem(
                                id = failedWatchUrl,
                                title = currentTitle,
                                artist = currentArtist,
                                watchUrl = failedWatchUrl,
                                isLocal = false
                            )
                            streamAndPlayTrack(retryItem, rebuildMix = false, bypassCache = true)
                        } else {
                            Toast.makeText(this@MainActivity, "Sumber audio terbatas, beralih lagu...", Toast.LENGTH_SHORT).show()
                            playNext()
                        }
                    }
                }
                onRequestRemoteTrack = { mixItem ->
                    runOnUiThread {
                        streamAndPlayTrack(
                            TrackItem(
                                id = mixItem.watchUrl,
                                title = mixItem.title,
                                artist = mixItem.artist,
                                album = "Mix Otomatis",
                                watchUrl = mixItem.watchUrl,
                                thumbUrl = mixItem.thumbUrl,
                                isLocal = false
                            ),
                            rebuildMix = false,
                            bypassCache = false
                        )
                    }
                }
            }
            serviceBound = true
            syncAllPlayerViews()
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            serviceBound = false
            musicService = null
        }
    }

    private val progressTicker = object : Runnable {
        override fun run() {
            val svc = musicService
            if (svc != null && svc.getDuration() > 0) {
                val dur = svc.getDuration()
                val pos = svc.getCurrentPosition()
                seekBarFull.max = dur
                seekBarFull.progress = pos
                tvCurTime.text = formatDuration(pos)
                tvTotTime.text = formatDuration(dur)

                if (lyricsVisible && syncedLyricsList.isNotEmpty()) {
                    updateRunningLyricsHighlight(pos)
                }
            }
            uiHandler.postDelayed(this, 250)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        val catalog = InnerTubeCatalog()
        val resolver = AudioResolver(
            catalog = catalog,
            extensions = listOf(
                InnerTubeClientExtension(),
                YoutubeDlFallbackExtension { engineReady }
            )
        )
        repository = MusicRepository(
            catalog = catalog,
            resolver = resolver,
            lyricsProvider = LyricsProvider(),
            localRepo = LocalMediaRepository()
        )

        createDownloadNotificationChannel()
        bindViews()
        setupAdapters()
        loadRecentQueries()
        setupNavigationAndActions()
        requestStorageAccess()
        handleIncomingShareIntent(intent)
        bindMusicService()
        refreshLocalLists()
        initEnginesSilently()
    }

    private fun createDownloadNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = getSystemService(NotificationManager::class.java)
            val ch = NotificationChannel(
                "ytm_download_progress",
                "Progres Unduhan Musik",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "Menampilkan status dan progres unduhan lagu"
                setShowBadge(false)
                setSound(null, null)
            }
            nm.createNotificationChannel(ch)
        }
    }

    private fun showSystemDownloadNotification(
        notifId: Int,
        title: String,
        statusText: String,
        progress: Int,
        ongoing: Boolean
    ) {
        val nm = getSystemService(NotificationManager::class.java)
        val openIntent = PendingIntent.getActivity(
            this,
            notifId,
            Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val builder = NotificationCompat.Builder(this, "ytm_download_progress")
            .setSmallIcon(if (ongoing) android.R.drawable.stat_sys_download else android.R.drawable.stat_sys_download_done)
            .setContentTitle(title)
            .setContentText(statusText)
            .setContentIntent(openIntent)
            .setOnlyAlertOnce(true)
            .setOngoing(ongoing)
            .setAutoCancel(!ongoing)
            .setPriority(NotificationCompat.PRIORITY_LOW)

        if (ongoing) {
            if (progress in 0..100) builder.setProgress(100, progress, false)
            else builder.setProgress(100, 0, true)
        } else {
            builder.setProgress(0, 0, false)
        }
        nm.notify(notifId, builder.build())
    }

    private fun bindMusicService() {
        val svcIntent = Intent(this, MusicPlaybackService::class.java)
        startService(svcIntent)
        bindService(svcIntent, serviceConnection, Context.BIND_AUTO_CREATE)
    }

    private fun bindViews() {
        rootFrame = findViewById(R.id.rootFrame)
        topHeaderBar = findViewById(R.id.topHeaderBar)
        downloadBanner = findViewById(R.id.downloadBanner)
        downloadBanner.visibility = View.GONE
        tvDownloadNotice = findViewById(R.id.tvDownloadNotice)
        progressBar = findViewById(R.id.progressBar)
        tvTopHeaderTitle = findViewById(R.id.tvTopHeaderTitle)

        pageHome = findViewById(R.id.pageHome)
        pageExplore = findViewById(R.id.pageExplore)
        pageLibrary = findViewById(R.id.pageLibrary)
        pageSettings = findViewById(R.id.pageSettings)

        exploreIdleSection = findViewById(R.id.exploreIdleSection)
        lvExploreResults = findViewById(R.id.lvExploreResults)

        fullPlayerOverlay = findViewById(R.id.fullPlayerOverlay)
        queueOverlay = findViewById(R.id.queueOverlay)
        eqOverlay = findViewById(R.id.eqOverlay)

        miniPlayer = findViewById(R.id.miniPlayer)
        ivMiniCover = findViewById(R.id.ivMiniCover)
        tvMiniTitle = findViewById(R.id.tvMiniTitle)
        tvMiniArtist = findViewById(R.id.tvMiniArtist)
        btnMiniPlayPause = findViewById(R.id.btnMiniPlayPause)

        ivFullCover = findViewById(R.id.ivFullCover)
        lyricsContainer = findViewById(R.id.lyricsContainer)
        tvLyricsBody = findViewById(R.id.tvLyricsBody)
        tvFullTitle = findViewById(R.id.tvFullTitle)
        tvFullArtist = findViewById(R.id.tvFullArtist)
        btnToggleLyrics = findViewById(R.id.btnToggleLyrics)
        btnPlayerDownload = findViewById(R.id.btnPlayerDownload)
        btnFavoriteToggle = findViewById(R.id.btnFavoriteToggle)
        seekBarFull = findViewById(R.id.seekBarFull)
        tvCurTime = findViewById(R.id.tvCurTime)
        tvTotTime = findViewById(R.id.tvTotTime)
        btnFullPlayPause = findViewById(R.id.btnFullPlayPause)
        btnFullShuffle = findViewById(R.id.btnFullShuffle)
        btnFullRepeat = findViewById(R.id.btnFullRepeat)
        spectrumView = findViewById(R.id.spectrumView)
        playerBottomDrawerContent = findViewById(R.id.playerBottomDrawerContent)
        tvBottomDrawerHeader = findViewById(R.id.tvBottomDrawerHeader)
        lvPlayerBottomMix = findViewById(R.id.lvPlayerBottomMix)
    }

    private fun loadRecentQueries() {
        val saved = prefs.getString("recent_searches", "") ?: ""
        recentQueries.clear()
        if (saved.isNotBlank()) {
            recentQueries.addAll(saved.split("||").filter { it.isNotBlank() }.take(5))
        }
        updateRecentVisibility()
    }

    private fun updateRecentVisibility() {
        val lvRecent = findViewById<ListView>(R.id.lvRecentSearches)
        val hasHistory = recentQueries.isNotEmpty()
        lvRecent.visibility = if (hasHistory) View.VISIBLE else View.GONE
        val parent = lvRecent.parent as? ViewGroup
        if (parent != null && parent.childCount > 0) {
            parent.getChildAt(0).visibility = if (hasHistory) View.VISIBLE else View.GONE
        }
    }

    private fun saveRecentQuery(q: String) {
        val clean = q.trim()
        if (clean.isEmpty() || clean.startsWith("http")) return
        val updated = recentQueries.filterNot { it.equals(clean, ignoreCase = true) }.toMutableList()
        updated.add(0, clean)
        if (updated.size > 5) updated.subList(5, updated.size).clear()
        prefs.edit().putString("recent_searches", updated.joinToString("||")).apply()
        uiHandler.post {
            recentQueries.clear()
            recentQueries.addAll(updated)
            recentAdapter.notifyDataSetChanged()
            updateRecentVisibility()
        }
    }

    private fun createTrackAdapter(source: List<TrackItem>): BaseAdapter {
        return object : BaseAdapter() {
            override fun getCount(): Int = source.size
            override fun getItem(position: Int): Any = source[position]
            override fun getItemId(position: Int): Long = position.toLong()
            override fun getView(position: Int, convertView: View?, parent: ViewGroup?): View {
                val v = convertView ?: LayoutInflater.from(this@MainActivity)
                    .inflate(R.layout.item_track, parent, false)
                val item = source[position]
                v.findViewById<TextView>(R.id.tvItemTitle).text = item.title
                v.findViewById<TextView>(R.id.tvItemSubtitle).text =
                    if (item.isLocal) item.album else "${item.artist} • ${item.album}"
                v.findViewById<ImageView>(R.id.ivTrackActionIcon).setImageResource(R.drawable.ic_play)
                return v
            }
        }
    }

    private fun setupAdapters() {
        homeAdapter = createTrackAdapter(homeTracks)
        exploreAdapter = createTrackAdapter(exploreTracks)
        libraryAdapter = createTrackAdapter(libraryTracks)
        queueAdapter = createTrackAdapter(queueTracks)
        bottomMixAdapter = createTrackAdapter(bottomMixTracks)

        recentAdapter = object : BaseAdapter() {
            override fun getCount(): Int = recentQueries.size
            override fun getItem(position: Int): Any = recentQueries[position]
            override fun getItemId(position: Int): Long = position.toLong()
            override fun getView(position: Int, convertView: View?, parent: ViewGroup?): View {
                val v = convertView ?: LayoutInflater.from(this@MainActivity)
                    .inflate(R.layout.item_recent_search, parent, false)
                v.findViewById<TextView>(R.id.tvRecentQuery).text = recentQueries[position]
                return v
            }
        }

        findViewById<ListView>(R.id.lvRecentSearches).apply {
            adapter = recentAdapter
            setOnItemClickListener { _, _, pos, _ ->
                if (pos < 0 || pos >= recentQueries.size) return@setOnItemClickListener
                val q = recentQueries[pos]
                val et = findViewById<EditText>(R.id.etSearchUrl)
                et.setText(q)
                et.setSelection(q.length)
                searchTracks(q)
            }
        }

        findViewById<ListView>(R.id.lvHomeTracks).apply {
            adapter = homeAdapter
            setOnItemClickListener { _, _, pos, _ -> playTrackList(homeTracks, pos) }
        }

        lvExploreResults.apply {
            adapter = exploreAdapter
            setOnItemClickListener { _, _, pos, _ ->
                val item = exploreTracks.getOrNull(pos) ?: return@setOnItemClickListener
                streamAndPlayTrack(item)
            }
        }

        findViewById<ListView>(R.id.lvLibraryTracks).apply {
            adapter = libraryAdapter
            setOnItemClickListener { _, _, pos, _ -> playTrackList(libraryTracks, pos) }
        }

        findViewById<ListView>(R.id.lvQueueTracks).apply {
            adapter = queueAdapter
            setOnItemClickListener { _, _, pos, _ ->
                val item = queueTracks.getOrNull(pos) ?: return@setOnItemClickListener
                if (item.isLocal) playTrackList(queueTracks, pos)
                else {
                    musicService?.remoteMixIndex = pos
                    streamAndPlayTrack(item, rebuildMix = false)
                }
            }
        }

        lvPlayerBottomMix.apply {
            adapter = bottomMixAdapter
            setOnItemClickListener { _, _, pos, _ ->
                val item = bottomMixTracks.getOrNull(pos) ?: return@setOnItemClickListener
                if (item.isLocal) playTrackList(bottomMixTracks, pos)
                else {
                    musicService?.remoteMixIndex = pos
                    streamAndPlayTrack(item, rebuildMix = false)
                }
            }
        }
    }

    private fun setupNavigationAndActions() {
        val navHome = findViewById<LinearLayout>(R.id.navHome)
        val navExplore = findViewById<LinearLayout>(R.id.navExplore)
        val navLibrary = findViewById<LinearLayout>(R.id.navLibrary)
        val navProfile = findViewById<LinearLayout>(R.id.navProfile)

        val ivHome = findViewById<ImageView>(R.id.ivNavHome)
        val ivExplore = findViewById<ImageView>(R.id.ivNavExplore)
        val ivLibrary = findViewById<ImageView>(R.id.ivNavLibrary)
        val ivProfile = findViewById<ImageView>(R.id.ivNavProfile)

        val tvHome = findViewById<TextView>(R.id.tvNavHome)
        val tvExplore = findViewById<TextView>(R.id.tvNavExplore)
        val tvLibrary = findViewById<TextView>(R.id.tvNavLibrary)
        val tvProfile = findViewById<TextView>(R.id.tvNavProfile)

        fun switchMainTab(tab: Int) {
            pageHome.visibility = if (tab == 0) View.VISIBLE else View.GONE
            pageExplore.visibility = if (tab == 1) View.VISIBLE else View.GONE
            pageLibrary.visibility = if (tab == 2) View.VISIBLE else View.GONE
            pageSettings.visibility = if (tab == 3) View.VISIBLE else View.GONE

            topHeaderBar.visibility = if (tab == 1) View.GONE else View.VISIBLE

            val active = Color.parseColor("#FF1744")
            val inactive = Color.parseColor("#8E929F")
            val pills = listOf(ivHome, ivExplore, ivLibrary, ivProfile)
            val labels = listOf(tvHome, tvExplore, tvLibrary, tvProfile)

            pills.forEachIndexed { idx, iv ->
                if (idx == tab) {
                    iv.setBackgroundResource(R.drawable.bg_nav_pill_active)
                    iv.setColorFilter(active)
                    labels[idx].setTextColor(active)
                    animateBounce(iv)
                } else {
                    iv.background = null
                    iv.setColorFilter(inactive)
                    labels[idx].setTextColor(inactive)
                }
            }

            tvTopHeaderTitle.text = when (tab) {
                0 -> "Tenun Music"
                1 -> "Telusuri"
                2 -> "Koleksi"
                else -> "Pengaturan"
            }
            if (tab == 0 || tab == 2) refreshLocalLists()
        }

        navHome.setOnClickListener { switchMainTab(0) }
        navExplore.setOnClickListener { switchMainTab(1) }
        navLibrary.setOnClickListener { switchMainTab(2) }
        navProfile.setOnClickListener { switchMainTab(3) }
        findViewById<ImageButton>(R.id.btnTopSearch).setOnClickListener { switchMainTab(1) }

        val etSearchUrl = findViewById<EditText>(R.id.etSearchUrl)
        findViewById<ImageButton>(R.id.btnExploreBack).setOnClickListener {
            if (lvExploreResults.visibility == View.VISIBLE) {
                lvExploreResults.visibility = View.GONE
                exploreIdleSection.visibility = View.VISIBLE
                updateRecentVisibility()
                etSearchUrl.setText("")
            } else {
                switchMainTab(0)
            }
        }

        etSearchUrl.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                if (s.isNullOrBlank()) {
                    lvExploreResults.visibility = View.GONE
                    exploreIdleSection.visibility = View.VISIBLE
                    updateRecentVisibility()
                }
            }
            override fun afterTextChanged(s: Editable?) {}
        })

        findViewById<ImageButton>(R.id.btnVoiceWaveSearch).setOnClickListener { btn ->
            animateBounce(btn)
            etSearchUrl.requestFocus()
        }

        findViewById<LinearLayout>(R.id.cardCatNewRelease).setOnClickListener {
            etSearchUrl.setText("Lagu Rilis Baru Indonesia")
            searchTracks("Lagu Rilis Baru Indonesia")
        }
        findViewById<LinearLayout>(R.id.cardCatCharts).setOnClickListener {
            etSearchUrl.setText("Top 50 Tangga Lagu Indonesia")
            searchTracks("Top 50 Tangga Lagu Indonesia")
        }
        findViewById<LinearLayout>(R.id.cardCatMoods).setOnClickListener {
            etSearchUrl.setText("Chill Acoustic Mood")
            searchTracks("Chill Acoustic Mood")
        }

        val subBeranda = findViewById<TextView>(R.id.subTabBeranda)
        val subFavorit = findViewById<TextView>(R.id.subTabFavorit)
        val subPlaylist = findViewById<TextView>(R.id.subTabPlaylist)
        val subAlbum = findViewById<TextView>(R.id.subTabAlbum)
        fun setHomeSubTab(idx: Int) {
            currentHomeSubTab = idx
            val subs = listOf(subBeranda, subFavorit, subPlaylist, subAlbum)
            subs.forEachIndexed { i, tv ->
                tv.setTextColor(if (i == idx) Color.WHITE else Color.parseColor("#8E929F"))
            }
            refreshLocalLists()
        }
        subBeranda.setOnClickListener { setHomeSubTab(0) }
        subFavorit.setOnClickListener { setHomeSubTab(1) }
        subPlaylist.setOnClickListener { setHomeSubTab(2) }
        subAlbum.setOnClickListener { setHomeSubTab(3) }

        findViewById<ImageButton>(R.id.btnHeroPlay).setOnClickListener { btn ->
            animateBounce(btn)
            if (homeTracks.isNotEmpty()) playTrackList(homeTracks, 0) else switchMainTab(1)
        }
        findViewById<LinearLayout>(R.id.cardChillVibes).setOnClickListener {
            switchMainTab(1)
            etSearchUrl.setText("Chill Vibes Acoustic")
            searchTracks("Chill Vibes Acoustic")
        }
        findViewById<LinearLayout>(R.id.cardTop50).setOnClickListener {
            switchMainTab(1)
            etSearchUrl.setText("Top 50 Hits Indonesia")
            searchTracks("Top 50 Hits Indonesia")
        }
        findViewById<LinearLayout>(R.id.cardMoodBooster).setOnClickListener {
            switchMainTab(1)
            etSearchUrl.setText("Mood Booster Pop")
            searchTracks("Mood Booster Pop")
        }

        findViewById<ImageButton>(R.id.btnSearchAction).setOnClickListener { btn ->
            animateBounce(btn)
            val q = etSearchUrl.text.toString().trim()
            if (q.startsWith("http://") || q.startsWith("https://")) {
                streamAndPlayTrack(TrackItem(q, "Tautan YouTube Music", "YouTube Music", "Streaming", q))
            } else if (q.isNotEmpty()) {
                searchTracks(q)
            }
        }
        etSearchUrl.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_SEARCH) {
                val q = etSearchUrl.text.toString().trim()
                if (q.startsWith("http://") || q.startsWith("https://")) {
                    streamAndPlayTrack(TrackItem(q, "Tautan YouTube Music", "YouTube Music", "Streaming", q))
                } else if (q.isNotEmpty()) {
                    searchTracks(q)
                }
                true
            } else false
        }

        miniPlayer.setOnClickListener { openPlayerWithEchoAnimation() }
        btnMiniPlayPause.setOnClickListener { animateBounce(btnMiniPlayPause); musicService?.togglePlayPause() }
        findViewById<ImageButton>(R.id.btnMiniQueue).setOnClickListener { openQueueOverlay() }
        findViewById<ImageButton>(R.id.btnCloseFullPlayer).setOnClickListener { closePlayerWithEchoAnimation() }
        findViewById<ImageButton>(R.id.btnOpenQueueFromPlayer).setOnClickListener { openQueueOverlay() }

        btnFullPlayPause.setOnClickListener { animateBounce(btnFullPlayPause); musicService?.togglePlayPause() }
        findViewById<ImageButton>(R.id.btnFullNext).setOnClickListener { v -> animateBounce(v); musicService?.playNext() }
        findViewById<ImageButton>(R.id.btnFullPrev).setOnClickListener { v -> animateBounce(v); musicService?.playPrevious() }

        btnFullShuffle.setOnClickListener {
            val svc = musicService ?: return@setOnClickListener
            svc.isShuffle = !svc.isShuffle
            animateBounce(btnFullShuffle)
            btnFullShuffle.setColorFilter(if (svc.isShuffle) Color.parseColor("#FF1744") else Color.parseColor("#B0B4C0"))
        }
        btnFullRepeat.setOnClickListener {
            val svc = musicService ?: return@setOnClickListener
            svc.isRepeatOne = !svc.isRepeatOne
            animateBounce(btnFullRepeat)
            btnFullRepeat.setColorFilter(if (svc.isRepeatOne) Color.parseColor("#FF1744") else Color.parseColor("#B0B4C0"))
        }

        btnToggleLyrics.setOnClickListener { btn ->
            animateBounce(btn)
            toggleLyricsDisplay(!lyricsVisible)
        }

        btnPlayerDownload.setOnClickListener { btn ->
            animateBounce(btn)
            val svc = musicService ?: return@setOnClickListener
            val remoteUrl = svc.currentStreamUrl
            if (!remoteUrl.isNullOrBlank()) {
                btnPlayerDownload.setColorFilter(Color.parseColor("#4CAF50"))
                downloadUrl(remoteUrl, svc.currentTitle)
            } else if (svc.currentFile != null) {
                Toast.makeText(this, "Lagu sudah tersimpan offline.", Toast.LENGTH_SHORT).show()
            }
        }

        btnFavoriteToggle.setOnClickListener {
            val key = musicService?.currentFile?.absolutePath ?: musicService?.currentStreamUrl ?: return@setOnClickListener
            animateBounce(btnFavoriteToggle)
            val favs = prefs.getStringSet("favorites", emptySet())?.toMutableSet() ?: mutableSetOf()
            if (favs.contains(key)) {
                favs.remove(key)
                btnFavoriteToggle.setImageResource(R.drawable.ic_heart_outline)
            } else {
                favs.add(key)
                btnFavoriteToggle.setImageResource(R.drawable.ic_heart_filled)
            }
            prefs.edit().putStringSet("favorites", favs).apply()
            refreshLocalLists()
        }

        val tabUpNext = findViewById<TextView>(R.id.tabPlayerUpNext)
        val tabRelated = findViewById<TextView>(R.id.tabPlayerRelated)
        val btnCloseDrawer = findViewById<TextView>(R.id.btnCloseBottomDrawer)

        fun hideBottomDrawerWithAnim() {
            activeBottomDrawerTab = -1
            tabUpNext.setTextColor(Color.parseColor("#A8ACB8"))
            tabRelated.setTextColor(Color.parseColor("#A8ACB8"))
            if (playerBottomDrawerContent.visibility == View.VISIBLE) {
                playerBottomDrawerContent.animate()
                    .alpha(0f)
                    .translationY(60f)
                    .setDuration(190L)
                    .setInterpolator(DecelerateInterpolator())
                    .withEndAction {
                        playerBottomDrawerContent.visibility = View.GONE
                        playerBottomDrawerContent.alpha = 1f
                        playerBottomDrawerContent.translationY = 0f
                    }
                    .start()
            }
        }

        fun openOrToggleBottomDrawer(idx: Int) {
            if (activeBottomDrawerTab == idx && playerBottomDrawerContent.visibility == View.VISIBLE) {
                hideBottomDrawerWithAnim()
                return
            }
            activeBottomDrawerTab = idx
            tabUpNext.setTextColor(if (idx == 0) Color.parseColor("#FF1744") else Color.parseColor("#A8ACB8"))
            tabRelated.setTextColor(if (idx == 1) Color.parseColor("#FF1744") else Color.parseColor("#A8ACB8"))

            tvBottomDrawerHeader.text = if (idx == 0) "Mix Berikutnya" else "Lagu Terkait"
            lvPlayerBottomMix.visibility = View.VISIBLE
            refreshBottomMixList()

            if (playerBottomDrawerContent.visibility != View.VISIBLE) {
                playerBottomDrawerContent.alpha = 0f
                playerBottomDrawerContent.translationY = 80f
                playerBottomDrawerContent.visibility = View.VISIBLE
                playerBottomDrawerContent.animate()
                    .alpha(1f)
                    .translationY(0f)
                    .setDuration(260L)
                    .setInterpolator(DecelerateInterpolator())
                    .start()
            }
        }

        tabUpNext.setOnClickListener { animateBounce(it); openOrToggleBottomDrawer(0) }
        tabRelated.setOnClickListener { animateBounce(it); openOrToggleBottomDrawer(1) }
        btnCloseDrawer.setOnClickListener { hideBottomDrawerWithAnim() }

        seekBarFull.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                if (fromUser) musicService?.seekTo(progress)
            }
            override fun onStartTrackingTouch(seekBar: SeekBar?) {}
            override fun onStopTrackingTouch(seekBar: SeekBar?) {}
        })

        findViewById<ImageButton>(R.id.btnCloseQueue).setOnClickListener { queueOverlay.visibility = View.GONE }
        findViewById<Button>(R.id.btnQueueShuffle).setOnClickListener {
            musicService?.isShuffle = true
            musicService?.playNext()
        }
        findViewById<Button>(R.id.btnQueueRepeat).setOnClickListener {
            val svc = musicService ?: return@setOnClickListener
            svc.isRepeatOne = !svc.isRepeatOne
        }

        findViewById<ImageButton>(R.id.btnTopEq).setOnClickListener { eqOverlay.visibility = View.VISIBLE }
        findViewById<LinearLayout>(R.id.rowOpenEqualizer).setOnClickListener { eqOverlay.visibility = View.VISIBLE }
        findViewById<ImageButton>(R.id.btnCloseEq).setOnClickListener { eqOverlay.visibility = View.GONE }

        findViewById<Switch>(R.id.swEqMaster).setOnCheckedChangeListener { _, isChecked ->
            musicService?.setEqualizerEnabled(isChecked)
        }

        val bandIds = listOf(R.id.sbBand0, R.id.sbBand1, R.id.sbBand2, R.id.sbBand3, R.id.sbBand4)
        bandIds.forEachIndexed { idx, id ->
            findViewById<SeekBar>(id).setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(sb: SeekBar?, prog: Int, fromUser: Boolean) {
                    if (fromUser) musicService?.setBandGain(idx, prog - 1000)
                }
                override fun onStartTrackingTouch(sb: SeekBar?) {}
                override fun onStopTrackingTouch(sb: SeekBar?) {}
            })
        }

        findViewById<SeekBar>(R.id.sbBassBoost).setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(sb: SeekBar?, prog: Int, fromUser: Boolean) {
                if (fromUser) musicService?.setBassLevel(prog)
            }
            override fun onStartTrackingTouch(sb: SeekBar?) {}
            override fun onStopTrackingTouch(sb: SeekBar?) {}
        })

        findViewById<SeekBar>(R.id.sbVirtualizer).setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(sb: SeekBar?, prog: Int, fromUser: Boolean) {
                if (fromUser) musicService?.setVirtualizerLevel(prog)
            }
            override fun onStartTrackingTouch(sb: SeekBar?) {}
            override fun onStopTrackingTouch(sb: SeekBar?) {}
        })

        val presets = listOf(
            "Pop" to intArrayOf(200, 300, -50, 250, 400),
            "Bass Boost" to intArrayOf(700, 500, 0, 100, 200),
            "Rock" to intArrayOf(450, 250, -100, 350, 500),
            "Flat" to intArrayOf(0, 0, 0, 0, 0)
        )
        findViewById<Button>(R.id.btnEqPreset).setOnClickListener { btn ->
            eqPresetIdx = (eqPresetIdx + 1) % presets.size
            val (name, gains) = presets[eqPresetIdx]
            (btn as Button).text = "Preset: $name  ▾"
            gains.forEachIndexed { i, g ->
                findViewById<SeekBar>(bandIds[i]).progress = g + 1000
                musicService?.setBandGain(i, g)
            }
        }

        findViewById<LinearLayout>(R.id.rowAudioQuality).setOnClickListener {
            useHiResMp3 = !useHiResMp3
            findViewById<TextView>(R.id.tvQualityValue).text =
                if (useHiResMp3) "Hi-Res (320 kbps) ›" else "Asli (Opus / M4A) ›"
        }
        findViewById<Switch>(R.id.swDarkMode).setOnCheckedChangeListener { _, dark ->
            rootFrame.setBackgroundColor(if (dark) Color.parseColor("#09090B") else Color.parseColor("#F5F6FA"))
        }
        findViewById<Switch>(R.id.swVisualizer).setOnCheckedChangeListener { _, show ->
            spectrumView.visibility = if (show) View.VISIBLE else View.INVISIBLE
        }
    }

    private fun toggleLyricsDisplay(show: Boolean) {
        lyricsVisible = show
        findViewById<View>(R.id.vinylDiscContainer)?.visibility = if (lyricsVisible) View.GONE else View.VISIBLE
        ivFullCover.visibility = if (lyricsVisible) View.GONE else View.VISIBLE
        lyricsContainer.visibility = if (lyricsVisible) View.VISIBLE else View.GONE
        btnToggleLyrics.setColorFilter(if (lyricsVisible) Color.parseColor("#FF1744") else Color.WHITE)
        if (lyricsVisible) fetchLyricsForCurrentTrack()
    }

    private fun animateBounce(view: View) {
        val scaleX = PropertyValuesHolder.ofFloat(View.SCALE_X, 0.88f, 1.04f, 1.0f)
        val scaleY = PropertyValuesHolder.ofFloat(View.SCALE_Y, 0.88f, 1.04f, 1.0f)
        ObjectAnimator.ofPropertyValuesHolder(view, scaleX, scaleY).apply {
            duration = 240L
            interpolator = OvershootInterpolator(1.5f)
            start()
        }
    }

    private fun openPlayerWithEchoAnimation() {
        miniPlayer.visibility = View.GONE
        if (fullPlayerOverlay.visibility != View.VISIBLE) {
            fullPlayerOverlay.alpha = 0f
            fullPlayerOverlay.translationY = 140f
            fullPlayerOverlay.visibility = View.VISIBLE
            fullPlayerOverlay.animate()
                .alpha(1f)
                .translationY(0f)
                .setDuration(260L)
                .setInterpolator(DecelerateInterpolator())
                .start()
        }
        syncAllPlayerViews()
    }

    private fun closePlayerWithEchoAnimation() {
        miniPlayer.visibility = View.VISIBLE
        fullPlayerOverlay.animate()
            .alpha(0f)
            .translationY(140f)
            .setDuration(210L)
            .setInterpolator(DecelerateInterpolator())
            .withEndAction {
                fullPlayerOverlay.visibility = View.GONE
                fullPlayerOverlay.alpha = 1f
                fullPlayerOverlay.translationY = 0f
            }
            .start()
    }

    private fun extractDominantColor(bmp: Bitmap?): Int {
        if (bmp == null) return Color.parseColor("#FF1744")
        return try {
            val scaled = Bitmap.createScaledBitmap(bmp, 16, 16, true)
            var r = 0L; var g = 0L; var b = 0L; var count = 0L
            for (x in 0 until 16) {
                for (y in 0 until 16) {
                    val px = scaled.getPixel(x, y)
                    r += Color.red(px); g += Color.green(px); b += Color.blue(px)
                    count++
                }
            }
            Color.rgb(
                (r / count).toInt().coerceIn(55, 235),
                (g / count).toInt().coerceIn(45, 220),
                (b / count).toInt().coerceIn(65, 240)
            )
        } catch (_: Exception) {
            Color.parseColor("#FF1744")
        }
    }

    private fun applyEchoDynamicBackdrop(cover: Bitmap?) {
        val accent = extractDominantColor(cover)
        spectrumView.accentColor = accent
        val darkTop = Color.argb(
            255,
            (Color.red(accent) * 0.24f).toInt(),
            (Color.green(accent) * 0.24f).toInt(),
            (Color.blue(accent) * 0.24f).toInt()
        )
        fullPlayerOverlay.background = GradientDrawable(
            GradientDrawable.Orientation.TOP_BOTTOM,
            intArrayOf(darkTop, Color.parseColor("#111015"), Color.parseColor("#0B0B0E"))
        )
        findViewById<View>(R.id.viewEchoAura)?.background = GradientDrawable(
            GradientDrawable.Orientation.TL_BR,
            intArrayOf(accent, Color.TRANSPARENT)
        ).apply { cornerRadius = 48f }
    }

    private fun refreshBottomMixList() {
        val svc = musicService
        bottomMixTracks.clear()
        if (svc != null && svc.currentStreamUrl != null && svc.remoteMixPlaylist.isNotEmpty()) {
            svc.remoteMixPlaylist.forEachIndexed { idx, m ->
                val tag = if (idx == svc.remoteMixIndex) "Sedang Diputar" else m.artist
                bottomMixTracks.add(TrackItem(m.watchUrl, m.title, tag, "Mix", m.watchUrl, m.thumbUrl, false))
            }
        } else {
            bottomMixTracks.addAll(libraryTracks)
        }
        bottomMixAdapter.notifyDataSetChanged()
    }

    private fun openQueueOverlay() {
        refreshBottomMixList()
        queueTracks.clear()
        queueTracks.addAll(bottomMixTracks)
        queueAdapter.notifyDataSetChanged()
        queueOverlay.visibility = View.VISIBLE
    }

    private fun playTrackList(list: List<TrackItem>, index: Int) {
        val files = list.mapNotNull { it.localFile }
        if (files.isEmpty() || index !in files.indices) return
        musicService?.playFromList(files, index)
        openPlayerWithEchoAnimation()
    }

    private fun prefetchStreams(tracks: List<TrackItem>) {
        tracks.take(2).forEach { item ->
            ioPool.execute { repository.resolveAudioSource(item.watchUrl, bypassCache = false) }
        }
    }

    private fun streamAndPlayTrack(track: TrackItem, rebuildMix: Boolean = true, bypassCache: Boolean = false) {
        val myToken = System.currentTimeMillis()
        activeStreamToken = myToken
        if (!bypassCache) retriedCurrentError = false

        val cleanUrl = repository.catalog.sanitizeWatchUrl(track.watchUrl)

        tvMiniTitle.text = track.title
        tvMiniArtist.text = "Memuat stream audio..."
        tvFullTitle.text = track.title
        tvFullArtist.text = track.artist
        btnPlayerDownload.setColorFilter(Color.parseColor("#FF1744"))
        openPlayerWithEchoAnimation()

        ioPool.execute {
            val resolved = repository.resolveAudioSource(cleanUrl, bypassCache = bypassCache)
            var coverBmp: Bitmap? = null
            if (!track.thumbUrl.isNullOrBlank()) {
                try {
                    coverBmp = BitmapFactory.decodeStream(URL(track.thumbUrl).openStream())
                } catch (_: Exception) {}
            }

            runOnUiThread {
                if (activeStreamToken != myToken) return@runOnUiThread
                if (resolved != null) {
                    musicService?.playResolvedSource(
                        resolved = resolved,
                        youtubeWatchUrl = cleanUrl,
                        title = track.title,
                        artist = track.artist,
                        cover = coverBmp
                    )
                    if (rebuildMix) {
                        buildAutoMixForTrack(track.title, track.artist, cleanUrl, track.thumbUrl, myToken)
                    } else {
                        val svc = musicService
                        if (svc != null && svc.remoteMixPlaylist.size > svc.remoteMixIndex + 1) {
                            val nextItem = svc.remoteMixPlaylist[svc.remoteMixIndex + 1]
                            ioPool.execute { repository.resolveAudioSource(nextItem.watchUrl, false) }
                        }
                    }
                } else {
                    tvMiniArtist.text = "Audio tidak tersedia"
                    Toast.makeText(this, "Audio tidak tersedia untuk lagu ini.", Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    private fun buildAutoMixForTrack(seedTitle: String, seedArtist: String, seedWatchUrl: String, seedThumb: String?, ownerToken: Long) {
        ioPool.execute {
            try {
                val cleanArtist = if (seedArtist.equals("YouTube Music", true)) "" else seedArtist
                val related = repository.searchCatalog("$seedTitle $cleanArtist".trim())
                val mixList = ArrayList<RemoteMixItem>()
                mixList.add(RemoteMixItem(seedTitle, seedArtist, seedWatchUrl, seedThumb))
                for (t in related) {
                    if (t.watchUrl != seedWatchUrl) {
                        mixList.add(RemoteMixItem(t.title, t.artist, t.watchUrl, t.thumbUrl))
                    }
                }

                runOnUiThread {
                    if (activeStreamToken != ownerToken) return@runOnUiThread
                    musicService?.remoteMixPlaylist = mixList
                    musicService?.remoteMixIndex = 0
                    refreshBottomMixList()
                    if (mixList.size > 1) {
                        ioPool.execute { repository.resolveAudioSource(mixList[1].watchUrl, false) }
                    }
                }
            } catch (_: Exception) {}
        }
    }

    private fun syncAllPlayerViews() {
        val svc = musicService ?: return
        val playing = svc.isPlaying()
        tvMiniTitle.text = svc.currentTitle
        tvMiniArtist.text = svc.currentArtist
        tvFullTitle.text = svc.currentTitle
        tvFullArtist.text = svc.currentArtist
        tvFullTitle.isSelected = true

        btnMiniPlayPause.setImageResource(if (playing) R.drawable.ic_pause else R.drawable.ic_play)
        btnFullPlayPause.setImageResource(if (playing) R.drawable.ic_pause_dark else R.drawable.ic_play_dark)
        spectrumView.isActive = playing

        btnPlayerDownload.setColorFilter(
            if (svc.currentFile != null) Color.parseColor("#4CAF50") else Color.parseColor("#FF1744")
        )

        val cover = svc.currentCover
        applyEchoDynamicBackdrop(cover)
        updateVinylSpinAnimation(playing)
        if (cover != null) {
            val circleBmp = toCircularBitmap(cover)
            ivMiniCover.setImageBitmap(circleBmp)
            ivFullCover.setImageBitmap(circleBmp)
        } else {
            ivMiniCover.setImageResource(R.mipmap.ic_launcher)
            ivFullCover.setImageResource(R.mipmap.ic_launcher)
        }

        if (playing) {
            ivFullCover.animate().scaleX(1.0f).scaleY(1.0f).setDuration(260L).start()
        } else {
            ivFullCover.animate().scaleX(0.94f).scaleY(0.94f).setDuration(260L).start()
        }

        val curKey = svc.currentFile?.absolutePath ?: svc.currentStreamUrl
        val favs = prefs.getStringSet("favorites", emptySet()).orEmpty()
        btnFavoriteToggle.setImageResource(
            if (curKey != null && favs.contains(curKey)) R.drawable.ic_heart_filled else R.drawable.ic_heart_outline
        )
        refreshBottomMixList()
        if (lyricsVisible) fetchLyricsForCurrentTrack()
    }

    private fun updateRunningLyricsHighlight(currentPosMs: Int) {
        if (syncedLyricsList.isEmpty()) return
        var activeIdx = 0
        for (i in syncedLyricsList.indices) {
            if (currentPosMs >= syncedLyricsList[i].timeMs) {
                activeIdx = i
            } else {
                break
            }
        }
        if (activeIdx == lastHighlightedLyricIdx) return
        lastHighlightedLyricIdx = activeIdx

        val ssb = SpannableStringBuilder()
        var activeStartOffset = 0

        syncedLyricsList.forEachIndexed { idx, line ->
            val start = ssb.length
            ssb.append(line.text).append("\n\n")
            val end = ssb.length

            if (idx == activeIdx) {
                activeStartOffset = start
                ssb.setSpan(ForegroundColorSpan(Color.parseColor("#FF1744")), start, end, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE)
                ssb.setSpan(StyleSpan(Typeface.BOLD), start, end, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE)
                ssb.setSpan(RelativeSizeSpan(1.18f), start, end, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE)
            } else if (idx < activeIdx) {
                ssb.setSpan(ForegroundColorSpan(Color.parseColor("#7A7E8A")), start, end, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE)
            } else {
                ssb.setSpan(ForegroundColorSpan(Color.parseColor("#D4D7E0")), start, end, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE)
            }
        }

        tvLyricsBody.text = ssb
        tvLyricsBody.post {
            val layout = tvLyricsBody.layout ?: return@post
            val lineNum = layout.getLineForOffset(activeStartOffset)
            val targetY = (layout.getLineTop(lineNum) - (lyricsContainer.height / 3)).coerceAtLeast(0)
            lyricsContainer.smoothScrollTo(0, targetY)
        }
    }

    private fun fetchLyricsForCurrentTrack() {
        val svc = musicService ?: return
        syncedLyricsList.clear()
        lastHighlightedLyricIdx = -1
        tvLyricsBody.text = "Memuat lirik berjalan..."

        ioPool.execute {
            val (synced, plain) = repository.getLyrics(svc.currentTitle, svc.currentArtist, svc.currentFile)
            runOnUiThread {
                if (synced.isNotEmpty()) {
                    syncedLyricsList.clear()
                    syncedLyricsList.addAll(synced)
                    lastHighlightedLyricIdx = -1
                    updateRunningLyricsHighlight(musicService?.getCurrentPosition() ?: 0)
                } else {
                    tvLyricsBody.text = if (plain.isNotBlank()) plain else "Lirik belum tersedia untuk:\n${svc.currentTitle}"
                }
            }
        }
    }

    private fun refreshLocalLists() {
        val allLocal = repository.getLocalTracks()
        val favSet = prefs.getStringSet("favorites", emptySet()).orEmpty()

        libraryTracks.clear()
        libraryTracks.addAll(allLocal)
        libraryAdapter.notifyDataSetChanged()
        findViewById<TextView>(R.id.tvLibrarySummary).text = "Koleksi Offline • ${allLocal.size} Lagu"

        homeTracks.clear()
        val filtered = if (currentHomeSubTab == 1) allLocal.filter { favSet.contains(it.id) } else allLocal
        homeTracks.addAll(filtered)
        homeAdapter.notifyDataSetChanged()
    }

    private fun searchTracks(query: String) {
        saveRecentQuery(query)
        ioPool.execute {
            val results = repository.searchCatalog(query)
            runOnUiThread {
                if (results.isNotEmpty()) {
                    exploreTracks.clear()
                    exploreTracks.addAll(results)
                    exploreAdapter.notifyDataSetChanged()
                    exploreIdleSection.visibility = View.GONE
                    lvExploreResults.visibility = View.VISIBLE
                    prefetchStreams(results)
                } else {
                    Toast.makeText(this, "Tidak ada hasil ditemukan.", Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    private fun waitUntilEngineReady(timeoutMs: Long = 10000L): Boolean {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (!engineReady && System.currentTimeMillis() < deadline) {
            try { Thread.sleep(150) } catch (_: Exception) {}
        }
        return engineReady
    }

    private fun downloadUrl(rawUrl: String, displayTitle: String = "Lagu Tenun Music") {
        if (!waitUntilEngineReady(8000L)) {
            Toast.makeText(this, "Mesin unduhan belum siap, coba sesaat lagi.", Toast.LENGTH_SHORT).show()
            return
        }
        val cleanUrl = repository.catalog.sanitizeWatchUrl(rawUrl)
        val notifId = ++downloadNotifSeq
        val trackTitle = displayTitle.ifBlank { "Mengunduh Lagu" }

        Toast.makeText(this, "Mengunduh: $trackTitle", Toast.LENGTH_SHORT).show()
        showSystemDownloadNotification(notifId, trackTitle, "Menyiapkan unduhan (0%)...", 0, true)

        ioPool.execute {
            val outDir = repository.localRepo.getMusicDirectory()
            val profiles = listOf("android_vr", "ios", "tv_embedded")
            var ok = false
            for (profile in profiles) {
                try {
                    val req = YoutubeDLRequest(cleanUrl).apply {
                        addOption("-f", "bestaudio/best")
                        addOption("-o", "${outDir.absolutePath}/%(artist,uploader)s - %(title)s.%(ext)s")
                        addOption("--add-metadata")
                        addOption("--no-warnings")
                        addOption("--force-ipv4")
                        addOption("--extractor-args", "youtube:player_client=$profile")
                        if (useHiResMp3) {
                            addOption("-x")
                            addOption("--audio-format", "mp3")
                            addOption("--audio-quality", "320K")
                            addOption("--embed-thumbnail")
                        }
                    }
                    YoutubeDL.getInstance().execute(req, "dl_$notifId") { progress, _, _ ->
                        val pct = if (progress >= 0f) progress.toInt().coerceIn(0, 99) else 0
                        showSystemDownloadNotification(notifId, trackTitle, "Mengunduh... $pct%", pct, true)
                    }
                    ok = true
                    break
                } catch (_: Exception) {}
            }

            runOnUiThread {
                if (ok) {
                    refreshLocalLists()
                    btnPlayerDownload.setColorFilter(Color.parseColor("#4CAF50"))
                    showSystemDownloadNotification(notifId, trackTitle, "Unduhan selesai • Tersimpan di Koleksi", 100, false)
                } else {
                    btnPlayerDownload.setColorFilter(Color.parseColor("#FF1744"))
                    showSystemDownloadNotification(notifId, trackTitle, "Unduhan gagal • Coba lagi", 0, false)
                }
            }
        }
    }

    private fun formatDuration(ms: Int): String {
        val totalSec = ms / 1000
        return String.format(Locale.US, "%d:%02d", totalSec / 60, totalSec % 60)
    }

    override fun onBackPressed() {
        when {
            eqOverlay.visibility == View.VISIBLE -> eqOverlay.visibility = View.GONE
            queueOverlay.visibility == View.VISIBLE -> queueOverlay.visibility = View.GONE
            fullPlayerOverlay.visibility == View.VISIBLE -> closePlayerWithEchoAnimation()
            else -> moveTaskToBack(true)
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleIncomingShareIntent(intent)
    }

    private fun handleIncomingShareIntent(intent: Intent?) {
        if (intent?.action == Intent.ACTION_SEND && intent.type == "text/plain") {
            val sharedText = intent.getStringExtra(Intent.EXTRA_TEXT) ?: return
            val extracted = sharedText.split("\\s+".toRegex()).firstOrNull { it.startsWith("http") } ?: sharedText
            val clean = repository.catalog.sanitizeWatchUrl(extracted)
            findViewById<EditText>(R.id.etSearchUrl).setText(clean)
            streamAndPlayTrack(TrackItem(clean, "Tautan YouTube Music", "YouTube Music", "Streaming", clean))
        }
    }

    private fun requestStorageAccess() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            if (checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) != android.content.pm.PackageManager.PERMISSION_GRANTED) {
                requestPermissions(arrayOf(android.Manifest.permission.POST_NOTIFICATIONS), 1001)
            }
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && !Environment.isExternalStorageManager()) {
            startActivity(Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, Uri.parse("package:$packageName")))
        }
    }

    private fun initEnginesSilently() {
        ioPool.execute {
            try {
                YoutubeDL.getInstance().init(application)
                FFmpeg.getInstance().init(application)
                engineReady = true
            } catch (_: Exception) {}
        }
    }

    override fun onResume() {
        super.onResume()
        uiHandler.post(progressTicker)
        syncAllPlayerViews()
    }

    override fun onPause() {
        super.onPause()
        uiHandler.removeCallbacks(progressTicker)
    }

    override fun onDestroy() {
        super.onDestroy()
        if (serviceBound) {
            unbindService(serviceConnection)
            serviceBound = false
        }
    }

    private var vinylSpinAnimator: ObjectAnimator? = null

    private fun toCircularBitmap(src: Bitmap): Bitmap {
        val size = minOf(src.width, src.height)
        val x = (src.width - size) / 2
        val y = (src.height - size) / 2
        val squared = Bitmap.createBitmap(src, x, y, size, size)
        val out = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val canvas = android.graphics.Canvas(out)
        val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG)
        val shader = android.graphics.BitmapShader(squared, android.graphics.Shader.TileMode.CLAMP, android.graphics.Shader.TileMode.CLAMP)
        paint.shader = shader
        val r = size / 2f
        canvas.drawCircle(r, r, r, paint)
        return out
    }

    private fun updateVinylSpinAnimation(isPlaying: Boolean) {
        val disc = findViewById<View>(R.id.vinylDiscContainer) ?: return
        if (vinylSpinAnimator == null) {
            vinylSpinAnimator = ObjectAnimator.ofFloat(disc, View.ROTATION, 0f, 360f).apply {
                duration = 14000L
                repeatCount = ObjectAnimator.INFINITE
                interpolator = android.view.animation.LinearInterpolator()
            }
        }
        if (isPlaying) {
            if (vinylSpinAnimator?.isPaused == true) vinylSpinAnimator?.resume()
            else if (vinylSpinAnimator?.isRunning != true) vinylSpinAnimator?.start()
        } else {
            if (vinylSpinAnimator?.isRunning == true) vinylSpinAnimator?.pause()
        }
    }

}