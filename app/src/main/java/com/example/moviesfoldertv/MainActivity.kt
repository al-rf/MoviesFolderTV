package com.example.moviesfoldertv

import android.Manifest
import android.app.Activity
import android.app.Dialog
import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ObjectAnimator
import android.animation.PropertyValuesHolder
import android.animation.ValueAnimator
import android.app.RecoverableSecurityException
import android.content.BroadcastReceiver
import android.content.ClipData
import android.content.ContentUris
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Outline
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.LayerDrawable
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.media.MediaScannerConnection
import android.media.ThumbnailUtils
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.os.FileObserver
import android.os.Handler
import android.os.Looper
import android.os.StatFs
import android.os.StrictMode
import android.os.storage.StorageManager
import android.provider.MediaStore
import android.text.TextUtils
import android.text.format.DateFormat
import android.util.LruCache
import android.util.Size
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewOutlineProvider
import android.view.Window
import android.view.animation.DecelerateInterpolator
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.concurrent.TimeUnit
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

class MainActivity : Activity() {
    private enum class ShelfCategory(val title: String) {
        MOVIES("Movies"),
        TV("TV Shows"),
        OTHER("Other")
    }

    private data class DisplayEntry(
        val groupKey: String,
        val isGroupedShow: Boolean,
        val showName: String,
        val tmdbId: Int,
        val items: List<VideoItem>,
        val primaryItem: VideoItem,
        val category: ShelfCategory = ShelfCategory.OTHER
    )

    private data class ShelfRef(
        val category: ShelfCategory,
        val container: LinearLayout,
        val headerLabel: TextView,
        val hintLabel: TextView,
        val rowScroll: HorizontalScrollView,
        val rowList: LinearLayout,
        val cardRefs: MutableList<PosterCardRef> = mutableListOf()
    )

    private data class StorageSource(
        val root: File,
        val moviesDir: File,
        val isRemovable: Boolean,
        val label: String,
        val volumeName: String?
    )

    private data class VideoItem(
        val uri: Uri?,
        val name: String,
        val cleanTitle: String,
        val mime: String,
        val path: String,
        val sizeBytes: Long,
        val modifiedMs: Long,
        val durationMs: Long,
        val widthPx: Int,
        val heightPx: Int,
        val isRemovable: Boolean = false,
        val volumeRoot: String = "",
        val sourceLabel: String = "Internal"
    )

    private data class VideoMeta(
        val durationMs: Long,
        val widthPx: Int,
        val heightPx: Int,
        val hasSubtitles: Boolean,
        val subtitlesChecked: Boolean,
        val ambientColor: Int
    )

    private data class PosterCardRef(
        val displayEntry: DisplayEntry,
        val item: VideoItem,
        val cardView: FrameLayout,
        val frontWrap: FrameLayout,
        val artWrap: FrameLayout,
        val stackBack1: View,
        val stackBack2: View,
        val thumb: ImageView,
        val previewThumb: ImageView,
        val borderView: View,
        val badgeLabel: TextView,
        val progressBarTrack: FrameLayout,
        val progressBarFill: View,
        val fallbackFooter: LinearLayout,
        val fallbackTitle: TextView
    )

    private data class StorageSnapshot(
        val movieBytes: Long,
        val totalBytes: Long,
        val usedBytes: Long,
        val otherBytes: Long,
        val freeBytes: Long,
        val usedPercent: Int,
        val available: Boolean,
        val usbAvailable: Boolean = false,
        val usbMovieBytes: Long = 0L,
        val usbTotalBytes: Long = 0L,
        val usbUsedBytes: Long = 0L,
        val usbOtherBytes: Long = 0L,
        val usbFreeBytes: Long = 0L,
        val usbUsedPercent: Int = 0,
        val usbLabel: String = "USB",
        val usbRoot: String = ""
    )

    private lateinit var header: LinearLayout
    private lateinit var contentFrame: FrameLayout
    private lateinit var ambientGlowBack: View
    private lateinit var ambientGlowFront: View
    private lateinit var ambientBackdropBack: ImageView
    private lateinit var ambientBackdropFront: ImageView
    private lateinit var backdropScrim: View
    private lateinit var shelvesScroll: ScrollView
    private lateinit var shelvesContainer: LinearLayout
    private val renderedShelves = mutableListOf<ShelfRef>()
    private val lastSelectedInShelf = mutableMapOf<ShelfCategory, Int>()
    private lateinit var subtitle: TextView
    private lateinit var heroSection: LinearLayout
    private lateinit var heroTitle: TextView
    private lateinit var heroSubtitle: TextView
    private lateinit var heroMetaText: TextView
    private lateinit var heroSubBadge: TextView
    private lateinit var heroTmdbBadge: TextView
    private lateinit var heroEndsAt: TextView
    private lateinit var heroOverview: TextView
    private lateinit var heroActions: LinearLayout
    private lateinit var heroPlayBtn: TextView
    private lateinit var heroInfoBtn: TextView
    private lateinit var heroDeleteBtn: TextView
    private lateinit var heroEpisodesBtn: TextView
    private lateinit var emptyStateView: LinearLayout
    private lateinit var emptyStateTitle: TextView
    private lateinit var emptyStateSubtitle: TextView
    private lateinit var refreshButton: TextView
    private lateinit var storageMoviesDot: View
    private lateinit var storageMoviesText: TextView
    private lateinit var storageOtherText: TextView
    private lateinit var storageFreeText: TextView
    private lateinit var storageMoviesSegment: View
    private lateinit var storageOtherSegment: View
    private lateinit var storageFreeSegment: View
    private lateinit var storageUsbSection: LinearLayout
    private lateinit var storageUsbLabelText: TextView
    private lateinit var storageUsbMoviesDot: View
    private lateinit var storageUsbMoviesText: TextView
    private lateinit var storageUsbOtherText: TextView
    private lateinit var storageUsbFreeText: TextView
    private lateinit var storageUsbMoviesSegment: View
    private lateinit var storageUsbOtherSegment: View
    private lateinit var storageUsbFreeSegment: View
    private var usbReceiverRegistered = false
    private var usbMountRunnable: Runnable? = null
    private var pendingUsbRefreshOnResume = false
    private val usbMountReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (isFinishing || isDestroyed) return
            val action = intent?.action ?: return
            if (action == Intent.ACTION_MEDIA_MOUNTED ||
                action == Intent.ACTION_MEDIA_UNMOUNTED ||
                action == Intent.ACTION_MEDIA_EJECT ||
                action == Intent.ACTION_MEDIA_REMOVED ||
                action == Intent.ACTION_MEDIA_BAD_REMOVAL
            ) {
                if (!hasReadPermission()) return
                usbMountRunnable?.let { mainHandler.removeCallbacks(it) }
                if (isPaused) {
                    pendingUsbRefreshOnResume = true
                    return
                }
                val delayMs = if (action == Intent.ACTION_MEDIA_MOUNTED) 900L else 250L
                val task = Runnable {
                    usbMountRunnable = null
                    if (!isFinishing && !isDestroyed && !isPaused && hasReadPermission()) {
                        startFolderWatchers()
                        loadMoviesAsync(preserveFocus = true, forceRebuild = true)
                    } else if (isPaused) {
                        pendingUsbRefreshOnResume = true
                    }
                }
                usbMountRunnable = task
                mainHandler.postDelayed(task, delayMs)
            }
        }
    }

    private val mainHandler = Handler(Looper.getMainLooper())
    private val ioExecutor: ExecutorService = Executors.newSingleThreadExecutor()
    private val thumbnailExecutor: ExecutorService = Executors.newFixedThreadPool(2)
    private val previewExecutor: ExecutorService = Executors.newSingleThreadExecutor()
    private val tmdbExecutor: ExecutorService = Executors.newSingleThreadExecutor()
    private val scanGeneration = AtomicInteger(0)
    private val previewToken = AtomicInteger(0)
    private val ambientGeneration = AtomicInteger(0)
    private val backdropGeneration = AtomicInteger(0)
    private val focusInterpolator = DecelerateInterpolator()
    private val videoMetaCache = ConcurrentHashMap<String, VideoMeta>()
    private val tmdbAttemptedThisSession = ConcurrentHashMap.newKeySet<String>()
    private lateinit var tmdbStore: TmdbMetadataStore
    @Volatile
    private var forceTmdbRetry = false

    private val tmdbArtCache: LruCache<String, Bitmap> by lazy {
        val maxKb = (Runtime.getRuntime().maxMemory() / 1024L / 10L).toInt().coerceIn(4096, 16384)
        object : LruCache<String, Bitmap>(maxKb) {
            override fun sizeOf(key: String, value: Bitmap): Int {
                return (value.allocationByteCount / 1024).coerceAtLeast(1)
            }
        }
    }

    // Small RGB_565 cache (~2-3 full-size 1280x720 backdrops) to keep RAM usage low on TCL TVs.
    private val bgBackdropCache: LruCache<String, Bitmap> by lazy {
        object : LruCache<String, Bitmap>(6144) {
            override fun sizeOf(key: String, value: Bitmap): Int {
                return (value.allocationByteCount / 1024).coerceAtLeast(1)
            }
        }
    }

    private val thumbnailCache: LruCache<String, Bitmap> by lazy {
        val maxKb = (Runtime.getRuntime().maxMemory() / 1024L / 8L).toInt().coerceIn(4096, 24576)
        object : LruCache<String, Bitmap>(maxKb) {
            override fun sizeOf(key: String, value: Bitmap): Int {
                return (value.allocationByteCount / 1024).coerceAtLeast(1)
            }
        }
    }

    @Volatile
    private var allItems: List<VideoItem> = emptyList()
    private var renderedItems: List<VideoItem> = emptyList()
    private var renderedDisplayEntries: List<DisplayEntry> = emptyList()
    private var regroupDebounceRunnable: Runnable? = null
    private val renderedRows = mutableListOf<PosterCardRef>()
    private var selectedIndex: Int = 0
    private var latestStorage: StorageSnapshot = StorageSnapshot(0L, 0L, 0L, 0L, 0L, 0, false)
    private var lastFocusedPath: String? = null
    private var pendingDeleteItem: VideoItem? = null
    private var pendingFocusAfterDeletePath: String? = null
    private var initialScanStarted = false
    private val previewCache: LruCache<String, List<Bitmap>> by lazy {
        val maxKb = (Runtime.getRuntime().maxMemory() / 1024L / 16L).toInt().coerceIn(4096, 12288)
        object : LruCache<String, List<Bitmap>>(maxKb) {
            override fun sizeOf(key: String, value: List<Bitmap>): Int {
                return value.sumOf { (it.allocationByteCount / 1024).coerceAtLeast(1) }.coerceAtLeast(1)
            }
        }
    }

    private val folderObservers = mutableListOf<FileObserver>()
    private val lastObservedSizes = ConcurrentHashMap<String, Long>()
    private var watcherDebounceRunnable: Runnable? = null
    private var watcherRetryCount = 0
    private var suppressWatcherUntilMs = 0L

    private var ambientDebounceRunnable: Runnable? = null
    private var currentHeaderColor: Int = BASE_BG_COLOR
    private var headerColorAnimator: ValueAnimator? = null
    private var currentBackdropFile: String? = null
    private var focusedRowPath: String? = null

    private var focusedCardEndsAtLabel: TextView? = null
    private var focusedCardDurationMs: Long = 0L
    private var focusedCardPath: String? = null

    private var hoverPreviewStartRunnable: Runnable? = null
    private var hoverPreviewCycleRunnable: Runnable? = null
    private var activePreviewThumb: ImageView? = null
    private var activeBaseThumb: ImageView? = null
    private var activeBaseBitmap: Bitmap? = null
    private var activePreviewAlphaAnim: ObjectAnimator? = null
    private var activePreviewScaleAnim: ObjectAnimator? = null

    private var isPaused = false
    private var isDeleteDialogShowing = false
    private var activeDialog: Dialog? = null
    private var wasPaused = false
    private var upNextRunnable: Runnable? = null
    private var activePlaybackPath: String? = null
    private var activePlaybackItem: VideoItem? = null
    private var activePlaybackStartedMs: Long = 0L
    private var activePlaybackDurationMs: Long = 0L
    private var activePlaybackBasePosMs: Long = 0L
    private var activePlaybackTmdbTvId: Int = -1

    private val endTimeTicker = object : Runnable {
        override fun run() {
            if (isFinishing || isDestroyed || isPaused) return
            updateFocusedEndTime()
            val now = System.currentTimeMillis()
            val delayToNextMinute = (60_000L - (now % 60_000L)).coerceIn(1_000L, 60_000L)
            mainHandler.postDelayed(this, delayToNextMinute)
        }
    }

    companion object {
        private const val PREFS_NAME = "movies_tv_prefs"
        private const val KEY_LAST_PLAYED_PATH = "last_played_path"
        private const val KEY_LAST_PLAYED_TV_PREFIX = "last_played_tv_"
        private const val KEY_WATCH_POS_PREFIX = "watch_pos_"
        private const val KEY_AUTO_PLAY_NEXT = "auto_play_next_episode"
        private const val CONTINUE_MIN_MS = 30_000L
        private const val AUTO_NEXT_MIN_SESSION_MS = 5 * 60_000L
        private const val WATCHED_RATIO = 0.88f
        private const val UP_NEXT_COUNTDOWN_SEC = 8
        private const val PERMISSION_REQUEST = 42
        private const val DELETE_REQUEST = 43
        private const val SCAN_TIMEOUT_MS = 4000L
        private const val LOW_SPACE_BYTES = 500L * 1024L * 1024L
        private const val WARN_SPACE_BYTES = 1024L * 1024L * 1024L
        private const val BASE_BG_COLOR = 0xFF0B0B0D.toInt()
        private const val ACCENT_GOLD = 0xFFF9BA17.toInt()
        private const val ACCENT_CRIMSON = 0xFFD9464A.toInt()
        private const val COLOR_OTHER_BLUE = 0xFF3B82F6.toInt()
        private const val HOVER_PREVIEW_DELAY_MS = 900L
        private const val HOVER_PREVIEW_INTERVAL_MS = 1850L
        private const val AMBIENT_DEBOUNCE_MS = 90L
        private const val MIN_PREVIEW_DURATION_MS = 6_000L
        private const val TAG_TMDB_ART = "tmdb_art"
        private val SORT_LEADING_ARTICLE_REGEX = Regex("""^(the|a|an)\s+""", RegexOption.IGNORE_CASE)
        private const val TCL_PACKAGE = "com.tcl.ui_mediaCenter"
        private const val TCL_ACTIVITY = "com.tcl.common.mediaplayer.video.UI.VideoPlayerActivity"
        private val VIDEO_EXTENSIONS = setOf(
            "mp4", "mkv", "avi", "mov", "wmv", "flv", "webm",
            "m4v", "mpg", "mpeg", "ts", "m2ts", "3gp", "vob", "ogv"
        )
        private val MP4_EXTENSIONS = setOf("mp4", "m4v", "mov", "3gp", "f4v")
        private val SUBTITLE_EXTENSIONS = setOf(
            "srt", "ass", "ssa", "vtt", "sub", "idx", "sup", "smi", "ttml", "dfxp"
        )
        private val CHAPTER_TEXT_REGEX = Regex(
            """^(chapter|ch\.?|scene|part|title|track|act|intro|outro)\s*[-:#.]?\s*(\d+|[ivx]+)?$""",
            RegexOption.IGNORE_CASE
        )
        private val SUBTITLE_MIME_EXACT = setOf(
            "application/x-subrip",
            "application/x-ssa",
            "application/x-ass",
            "application/ttml+xml",
            "application/x-quicktime-tx3g",
            "application/pgs",
            "application/vobsub",
            "application/dvbsubs",
            "application/x-mp4-vtt",
            "application/x-mp4-cea-608"
        )
        private const val EBML_ID_HEADER = 0x1A45DFA3L
        private const val MKV_ID_SEGMENT = 0x18538067L
        private const val MKV_ID_SEEK_HEAD = 0x114D9B74L
        private const val MKV_ID_SEEK = 0x4DBBL
        private const val MKV_ID_SEEK_ID = 0x53ABL
        private const val MKV_ID_SEEK_POSITION = 0x53ACL
        private const val MKV_ID_TRACKS = 0x1654AE6BL
        private const val MKV_ID_TRACK_ENTRY = 0xAEL
        private const val MKV_ID_TRACK_TYPE = 0x83L
        private const val MKV_ID_CLUSTER = 0x1F43B675L
        private const val MKV_TRACK_TYPE_SUBTITLE = 0x11L
        private const val EBML_UNKNOWN_SIZE = -2L
        private val MULTI_TAG_REGEX = Regex(
            """\b(web[-_. ]?dl|web[-_. ]?rip|blu[-_. ]?ray|bd[-_. ]?rip|br[-_. ]?rip|hd[-_. ]?rip|dvd[-_. ]?rip|dts[-_. ]?hd|ddp?[-_. ]?5[-_. ]?1|ddp?[-_. ]?7[-_. ]?1|ddp?[-_. ]?2[-_. ]?0|aac[-_. ]?2[-_. ]?0|aac[-_. ]?5[-_. ]?1|h[-_. ]?264|h[-_. ]?265|yts\.mx|yts\.lt|yts\.am|yts\.ag|dual[-_. ]?audio|director'?s?[-_. ]?cut|special[-_. ]?edition|ultimate[-_. ]?edition|extended[-_. ]?edition|final[-_. ]?cut|theatrical[-_. ]?cut)\b""",
            RegexOption.IGNORE_CASE
        )
        private val RELEASE_TAG_REGEX = Regex(
            """^(2160p|1080p|720p|480p|360p|4k|uhd|fhd|hd|sd|bluray|bdrip|brrip|webrip|webdl|web|hdrip|dvdrip|hdtv|remux|cam|ts|hdcam|amzn|nf|dsnp|hmax|atvp|hulu|pcok|pmtp|x264|x265|h264|h265|hevc|avc|av1|xvid|divx|10bit|8bit|hdr|hdr10|hdr10plus|dv|dovi|imax|aac|ac3|eac3|ddp|dts|atmos|truehd|flac|mp3|dual|multi|dubbed|subbed|vfq|truefrench|remastered|extended|unrated|uncut|redux|theatrical|proper|repack|internal|yify|yts|rarbg|evo|etrg|sparks|geckos|fgt|psa|tgx|galaxyrg|ntb|flux|cmrg|syncopy|mx|rcvr|utr|qxr|tigole|joy|vyndros)$""",
            RegexOption.IGNORE_CASE
        )
        private val TRAILING_GROUP_REGEX = Regex(
            """-(yify|yts|rarbg|evo|etrg|sparks|geckos|fgt|psa|tgx|galaxyrg|ntb|flux|rovers|deflate|amiable|cakes|ion10|vxt|bone)$""",
            RegexOption.IGNORE_CASE
        )
        private val YEAR_REGEX = Regex("""^(19\d\d|20\d\d)$""")
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Allow file:// URIs required by TCL's built-in media player activity.
        StrictMode.setVmPolicy(StrictMode.VmPolicy.Builder().build())
        tmdbStore = TmdbMetadataStore(applicationContext)
        buildScreen()
        registerUsbMountReceiver()
        requestPermissionsOrScan()
    }

    private fun registerUsbMountReceiver() {
        if (usbReceiverRegistered) return
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_MEDIA_MOUNTED)
            addAction(Intent.ACTION_MEDIA_UNMOUNTED)
            addAction(Intent.ACTION_MEDIA_EJECT)
            addAction(Intent.ACTION_MEDIA_REMOVED)
            addAction(Intent.ACTION_MEDIA_BAD_REMOVAL)
            addDataScheme("file")
        }
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                registerReceiver(usbMountReceiver, filter, Context.RECEIVER_EXPORTED)
            } else {
                registerReceiver(usbMountReceiver, filter)
            }
            usbReceiverRegistered = true
        } catch (_: Exception) {
        }
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (event.action == KeyEvent.ACTION_DOWN && activeDialog == null && !isPaused && !isFinishing && !isDestroyed) {
            val activeEntry = renderedRows.getOrNull(selectedIndex)?.displayEntry
            val activeItem = activeEntry?.primaryItem
                ?: focusedRowPath?.let { p -> allItems.firstOrNull { it.path == p } }
            if (activeItem != null) {
                when (event.keyCode) {
                    KeyEvent.KEYCODE_INFO,
                    KeyEvent.KEYCODE_MENU,
                    KeyEvent.KEYCODE_BUTTON_Y,
                    KeyEvent.KEYCODE_I -> {
                        val metaNow = videoMetaCache[cacheKey(activeItem)]
                        val durNow = if (activeItem.durationMs > 0L) activeItem.durationMs else metaNow?.durationMs ?: 0L
                        val entryNow = lookupTmdbEntry(activeItem, durNow)
                        if (entryNow != null && entryNow.matched) {
                            showMovieInfoDialog(activeItem, entryNow, durNow, metaNow?.hasSubtitles == true)
                            return true
                        }
                    }
                    KeyEvent.KEYCODE_MEDIA_PLAY,
                    KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE -> {
                        requestPlayItem(activeItem)
                        return true
                    }
                }
            }
        }
        return super.dispatchKeyEvent(event)
    }

    override fun onPause() {
        super.onPause()
        isPaused = true
        wasPaused = true
        mainHandler.removeCallbacks(endTimeTicker)
        stopHoverPreview()
        stopFolderWatchers()
        usbMountRunnable?.let { mainHandler.removeCallbacks(it) }
        usbMountRunnable = null
        upNextRunnable?.let { mainHandler.removeCallbacks(it) }
        upNextRunnable = null
        ambientDebounceRunnable?.let { mainHandler.removeCallbacks(it) }
        regroupDebounceRunnable?.let { mainHandler.removeCallbacks(it) }
        if (::ambientBackdropBack.isInitialized) ambientBackdropBack.animate().cancel()
        if (::ambientBackdropFront.isInitialized) ambientBackdropFront.animate().cancel()
    }

    override fun onResume() {
        super.onResume()
        isPaused = false
        startEndTimeTicker()
        if (hasReadPermission()) {
            startFolderWatchers()
        }
        val forceRebuildForUsb = pendingUsbRefreshOnResume
        pendingUsbRefreshOnResume = false
        var pendingUpNext: Pair<VideoItem, VideoItem>? = null
        val launchedPath = activePlaybackPath
        val launchedItem = activePlaybackItem
        val startedMs = activePlaybackStartedMs
        if (wasPaused && launchedPath != null && startedMs > 0L) {
            val elapsedMs = (System.currentTimeMillis() - startedMs).coerceAtLeast(0L)
            val durMs = activePlaybackDurationMs
            val basePosMs = activePlaybackBasePosMs
            val tvId = activePlaybackTmdbTvId
            activePlaybackPath = null
            activePlaybackItem = null
            activePlaybackStartedMs = 0L
            activePlaybackDurationMs = 0L
            activePlaybackBasePosMs = 0L
            activePlaybackTmdbTvId = -1

            if (elapsedMs >= CONTINUE_MIN_MS && durMs > 0L) {
                val totalPosMs = (basePosMs + elapsedMs).coerceAtMost(durMs)
                if (totalPosMs >= (durMs * WATCHED_RATIO).toLong()) {
                    setSavedProgress(launchedPath, 0L)
                    if (tvId > 0 && isAutoPlayNextEnabled() && elapsedMs >= AUTO_NEXT_MIN_SESSION_MS && launchedItem != null) {
                        val nextEp = findNextEpisodeAfter(launchedItem, tvId)
                        if (nextEp != null) {
                            pendingUpNext = launchedItem to nextEp
                        }
                    }
                } else {
                    setSavedProgress(launchedPath, totalPosMs)
                }
            }
            if (::shelvesContainer.isInitialized) {
                updateAllCardProgressBars()
            }
        }
        if (wasPaused || forceRebuildForUsb) {
            wasPaused = false
            if (initialScanStarted && ::shelvesContainer.isInitialized && hasReadPermission()) {
                loadMoviesAsync(preserveFocus = true, forceRebuild = forceRebuildForUsb)
            }
        }
        val upNextPair = pendingUpNext
        if (upNextPair != null && !isFinishing && !isDestroyed) {
            mainHandler.postDelayed({
                if (!isFinishing && !isDestroyed && !isPaused && activeDialog == null) {
                    showUpNextCountdownDialog(upNextPair.first, upNextPair.second)
                }
            }, 350L)
        }
    }

    override fun onDestroy() {
        scanGeneration.incrementAndGet()
        previewToken.incrementAndGet()
        ambientGeneration.incrementAndGet()
        backdropGeneration.incrementAndGet()
        stopFolderWatchers()
        usbMountRunnable?.let { mainHandler.removeCallbacks(it) }
        usbMountRunnable = null
        upNextRunnable?.let { mainHandler.removeCallbacks(it) }
        upNextRunnable = null
        if (usbReceiverRegistered) {
            try {
                unregisterReceiver(usbMountReceiver)
            } catch (_: Exception) {
            }
            usbReceiverRegistered = false
        }
        stopHoverPreview()
        activeDialog?.dismiss()
        activeDialog = null
        headerColorAnimator?.cancel()
        mainHandler.removeCallbacksAndMessages(null)
        ioExecutor.shutdownNow()
        thumbnailExecutor.shutdownNow()
        previewExecutor.shutdownNow()
        tmdbExecutor.shutdownNow()
        thumbnailCache.evictAll()
        tmdbArtCache.evictAll()
        bgBackdropCache.evictAll()
        previewCache.evictAll()
        super.onDestroy()
    }

    private fun buildScreen() {
        val root = FrameLayout(this).apply {
            setBackgroundColor(BASE_BG_COLOR)
        }
        contentFrame = root

        // Full-bleed background layers behind header, hero stage, and poster shelf.
        ambientGlowBack = View(this).apply { alpha = 1f }
        ambientGlowFront = View(this).apply { alpha = 0f }
        root.addView(ambientGlowBack, FrameLayout.LayoutParams(-1, -1))
        root.addView(ambientGlowFront, FrameLayout.LayoutParams(-1, -1))

        ambientBackdropBack = ImageView(this).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            alpha = 0f
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        ambientBackdropFront = ImageView(this).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            alpha = 0f
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        root.addView(ambientBackdropBack, FrameLayout.LayoutParams(-1, -1))
        root.addView(ambientBackdropFront, FrameLayout.LayoutParams(-1, -1))

        // Directional scrim: darker on left (hero text) & bottom (poster shelf), open on upper right.
        backdropScrim = View(this).apply {
            val horizScrim = GradientDrawable(
                GradientDrawable.Orientation.LEFT_RIGHT,
                intArrayOf(
                    0xEA0B0B0D.toInt(),
                    0xB80B0B0D.toInt(),
                    0x400B0B0D.toInt()
                )
            )
            val vertScrim = GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM,
                intArrayOf(
                    0x4A0B0B0D.toInt(),
                    0x000B0B0D.toInt(),
                    0x550B0B0D.toInt(),
                    0xE00B0B0D.toInt()
                )
            )
            background = LayerDrawable(arrayOf(horizScrim, vertScrim))
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        root.addView(backdropScrim, FrameLayout.LayoutParams(-1, -1))

        val foreground = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            clipChildren = true
            clipToPadding = true
        }

        // Slim floating top bar (icon + title + storage meter + Sort + Refresh)
        header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(40), dp(16), dp(40), dp(6))
            setBackgroundColor(Color.TRANSPARENT)
        }

        val iconFrame = FrameLayout(this).apply {
            outlineProvider = object : ViewOutlineProvider() {
                override fun getOutline(view: View, outline: Outline) {
                    outline.setRoundRect(0, 0, view.width, view.height, dp(10).toFloat())
                }
            }
            clipToOutline = true
        }
        val iconView = ImageView(this).apply {
            setImageResource(R.mipmap.ic_launcher)
            scaleType = ImageView.ScaleType.CENTER_CROP
            contentDescription = "Wiesflix app icon"
        }
        iconFrame.addView(iconView, FrameLayout.LayoutParams(-1, -1))
        header.addView(iconFrame, LinearLayout.LayoutParams(dp(40), dp(40)).apply { rightMargin = dp(12) })

        val titleCol = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }
        val titleText = TextView(this).apply {
            text = "Wiesflix"
            textSize = 21f
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            setTextColor(0xFFFAFAFA.toInt())
            setShadowLayer(10f, 0f, 2f, 0xCC000000.toInt())
        }
        subtitle = TextView(this).apply {
            text = "Scanning /sdcard/Movies…"
            textSize = 12f
            setTextColor(0xFFD4D4D8.toInt())
            setPadding(0, dp(1), 0, 0)
            setShadowLayer(8f, 0f, 1f, 0xCC000000.toInt())
        }
        titleCol.addView(titleText)
        titleCol.addView(subtitle)
        header.addView(titleCol, LinearLayout.LayoutParams(0, -2, 1f))

        // Compact 3-color storage widget
        val storageWidget = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, 0, dp(20), 0)
        }
        val storageLabelRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        storageMoviesDot = View(this).apply { background = dotDrawable(ACCENT_GOLD) }
        storageMoviesText = TextView(this).apply {
            text = "Movies —"
            textSize = 11f
            maxLines = 1
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setTextColor(0xFFFDE68A.toInt())
            setShadowLayer(6f, 0f, 1f, 0xCC000000.toInt())
        }
        val otherDot = View(this).apply { background = dotDrawable(COLOR_OTHER_BLUE) }
        storageOtherText = TextView(this).apply {
            text = "Other —"
            textSize = 11f
            maxLines = 1
            setTextColor(0xFF93C5FD.toInt())
            setShadowLayer(6f, 0f, 1f, 0xCC000000.toInt())
        }
        storageFreeText = TextView(this).apply {
            text = ""
            textSize = 11f
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setTextColor(0xFFE4E4E7.toInt())
            setShadowLayer(6f, 0f, 1f, 0xCC000000.toInt())
            gravity = Gravity.END
        }
        storageLabelRow.addView(storageMoviesDot, LinearLayout.LayoutParams(dp(6), dp(6)).apply { rightMargin = dp(4) })
        storageLabelRow.addView(storageMoviesText, LinearLayout.LayoutParams(-2, -2).apply { rightMargin = dp(9) })
        storageLabelRow.addView(otherDot, LinearLayout.LayoutParams(dp(6), dp(6)).apply { rightMargin = dp(4) })
        storageLabelRow.addView(storageOtherText, LinearLayout.LayoutParams(-2, -2).apply { rightMargin = dp(9) })
        storageLabelRow.addView(storageFreeText, LinearLayout.LayoutParams(0, -2, 1f))
        storageWidget.addView(storageLabelRow, LinearLayout.LayoutParams(-1, -2))

        val segmentedTrack = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(3).toFloat()
                setColor(0x66202026)
            }
            outlineProvider = object : ViewOutlineProvider() {
                override fun getOutline(view: View, outline: Outline) {
                    outline.setRoundRect(0, 0, view.width, view.height, dp(3).toFloat())
                }
            }
            clipToOutline = true
        }
        storageMoviesSegment = View(this).apply { setBackgroundColor(ACCENT_GOLD) }
        storageOtherSegment = View(this).apply { setBackgroundColor(COLOR_OTHER_BLUE) }
        storageFreeSegment = View(this).apply { setBackgroundColor(Color.TRANSPARENT) }
        segmentedTrack.addView(storageMoviesSegment, LinearLayout.LayoutParams(0, -1, 0f))
        segmentedTrack.addView(storageOtherSegment, LinearLayout.LayoutParams(0, -1, 0f))
        segmentedTrack.addView(storageFreeSegment, LinearLayout.LayoutParams(0, -1, 1f))
        storageWidget.addView(segmentedTrack, LinearLayout.LayoutParams(-1, dp(5)).apply { topMargin = dp(5) })

        storageUsbSection = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
            setPadding(0, dp(6), 0, 0)
        }
        val usbLabelRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        storageUsbLabelText = TextView(this).apply {
            text = "USB"
            textSize = 10f
            letterSpacing = 0.04f
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            setTextColor(0xFFA1A1AA.toInt())
        }
        storageUsbMoviesDot = View(this).apply { background = dotDrawable(ACCENT_GOLD) }
        storageUsbMoviesText = TextView(this).apply {
            text = "Movies —"
            textSize = 10.5f
            maxLines = 1
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setTextColor(0xFFFDE68A.toInt())
        }
        val usbOtherDot = View(this).apply { background = dotDrawable(COLOR_OTHER_BLUE) }
        storageUsbOtherText = TextView(this).apply {
            text = "Other —"
            textSize = 10.5f
            maxLines = 1
            setTextColor(0xFF93C5FD.toInt())
        }
        storageUsbFreeText = TextView(this).apply {
            text = ""
            textSize = 10.5f
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setTextColor(0xFFE4E4E7.toInt())
            gravity = Gravity.END
        }
        usbLabelRow.addView(storageUsbLabelText, LinearLayout.LayoutParams(-2, -2).apply { rightMargin = dp(7) })
        usbLabelRow.addView(storageUsbMoviesDot, LinearLayout.LayoutParams(dp(5), dp(5)).apply { rightMargin = dp(4) })
        usbLabelRow.addView(storageUsbMoviesText, LinearLayout.LayoutParams(-2, -2).apply { rightMargin = dp(8) })
        usbLabelRow.addView(usbOtherDot, LinearLayout.LayoutParams(dp(5), dp(5)).apply { rightMargin = dp(4) })
        usbLabelRow.addView(storageUsbOtherText, LinearLayout.LayoutParams(-2, -2).apply { rightMargin = dp(8) })
        usbLabelRow.addView(storageUsbFreeText, LinearLayout.LayoutParams(0, -2, 1f))
        storageUsbSection.addView(usbLabelRow, LinearLayout.LayoutParams(-1, -2))

        val usbTrack = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(3).toFloat()
                setColor(0x66202026)
            }
            outlineProvider = object : ViewOutlineProvider() {
                override fun getOutline(view: View, outline: Outline) {
                    outline.setRoundRect(0, 0, view.width, view.height, dp(3).toFloat())
                }
            }
            clipToOutline = true
        }
        storageUsbMoviesSegment = View(this).apply { setBackgroundColor(ACCENT_GOLD) }
        storageUsbOtherSegment = View(this).apply { setBackgroundColor(COLOR_OTHER_BLUE) }
        storageUsbFreeSegment = View(this).apply { setBackgroundColor(Color.TRANSPARENT) }
        usbTrack.addView(storageUsbMoviesSegment, LinearLayout.LayoutParams(0, -1, 0f))
        usbTrack.addView(storageUsbOtherSegment, LinearLayout.LayoutParams(0, -1, 0f))
        usbTrack.addView(storageUsbFreeSegment, LinearLayout.LayoutParams(0, -1, 1f))
        storageUsbSection.addView(usbTrack, LinearLayout.LayoutParams(-1, dp(4)).apply { topMargin = dp(4) })
        storageWidget.addView(storageUsbSection, LinearLayout.LayoutParams(-1, -2))

        header.addView(storageWidget, LinearLayout.LayoutParams(dp(360), -2))

        refreshButton = makeActionButton("↻  Refresh", role = ButtonRole.PRIMARY) {
            scanAndRefresh(preserveFocus = false)
        }.apply {
            id = View.generateViewId()
        }
        header.addView(refreshButton, LinearLayout.LayoutParams(-2, dp(40)))

        refreshButton.nextFocusLeftId = refreshButton.id
        refreshButton.nextFocusRightId = refreshButton.id
        foreground.addView(header, LinearLayout.LayoutParams(-1, -2))

        // Hero Stage (middle-left over wide-open landscape backdrop)
        val heroHost = FrameLayout(this).apply {
            setPadding(dp(40), dp(4), dp(40), dp(2))
            clipChildren = false
            clipToPadding = false
        }

        heroSection = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.BOTTOM
            clipChildren = false
            clipToPadding = false
        }
        heroTitle = TextView(this).apply {
            textSize = 30f
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            setTextColor(0xFFFAFAFA.toInt())
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
            setShadowLayer(12f, 0f, 3f, 0xCC000000.toInt())
        }
        heroSubtitle = TextView(this).apply {
            textSize = 15f
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setTextColor(0xFFFDE68A.toInt())
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            setPadding(0, dp(4), 0, 0)
            visibility = View.GONE
            setShadowLayer(8f, 0f, 2f, 0xAA000000.toInt())
        }

        val heroMetaRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(9), 0, 0)
        }
        heroMetaText = TextView(this).apply {
            textSize = 13.5f
            setTextColor(0xFFE4E4E7.toInt())
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        heroSubBadge = TextView(this).apply {
            text = "SUB"
            textSize = 10.5f
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            setTextColor(ACCENT_GOLD)
            setPadding(dp(7), dp(2), dp(7), dp(2))
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(4).toFloat()
                setColor(0xCC231D10.toInt())
            }
            visibility = View.GONE
        }
        heroTmdbBadge = TextView(this).apply {
            textSize = 13f
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            setTextColor(ACCENT_GOLD)
            visibility = View.GONE
        }
        heroEndsAt = TextView(this).apply {
            textSize = 13f
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setTextColor(0xFFFDE68A.toInt())
            alpha = 0f
            maxLines = 1
        }
        heroMetaRow.addView(heroMetaText, LinearLayout.LayoutParams(-2, -2))
        heroMetaRow.addView(heroSubBadge, LinearLayout.LayoutParams(-2, -2).apply { leftMargin = dp(10) })
        heroMetaRow.addView(heroTmdbBadge, LinearLayout.LayoutParams(-2, -2).apply { leftMargin = dp(12) })
        heroMetaRow.addView(heroEndsAt, LinearLayout.LayoutParams(-2, -2).apply { leftMargin = dp(14) })

        heroOverview = TextView(this).apply {
            textSize = 13.5f
            setLineSpacing(dp(2).toFloat(), 1f)
            setTextColor(0xFFD4D4D8.toInt())
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
            setPadding(0, dp(8), 0, 0)
            visibility = View.GONE
            setShadowLayer(8f, 0f, 2f, 0xAA000000.toInt())
        }

        heroActions = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(11), 0, dp(4))
            clipChildren = false
            clipToPadding = false
        }
        heroPlayBtn = makeActionButton("▶  Play", role = ButtonRole.PRIMARY) {
            val item = renderedRows.getOrNull(selectedIndex)?.item ?: return@makeActionButton
            requestPlayItem(item)
        }.apply {
            id = View.generateViewId()
            minWidth = dp(112)
        }
        heroInfoBtn = makeActionButton("Info", role = ButtonRole.SECONDARY) {
            val item = renderedRows.getOrNull(selectedIndex)?.item ?: return@makeActionButton
            val metaNow = videoMetaCache[cacheKey(item)]
            val durNow = if (item.durationMs > 0L) item.durationMs else metaNow?.durationMs ?: 0L
            val entryNow = lookupTmdbEntry(item, durNow)
            if (entryNow != null && entryNow.matched) {
                showMovieInfoDialog(item, entryNow, durNow, metaNow?.hasSubtitles == true)
            }
        }.apply {
            id = View.generateViewId()
            minWidth = dp(86)
            visibility = View.GONE
        }
        heroEpisodesBtn = makeActionButton("Episodes", role = ButtonRole.SECONDARY) {
            val entry = renderedRows.getOrNull(selectedIndex)?.displayEntry ?: return@makeActionButton
            if (entry.isGroupedShow) {
                showEpisodesDialog(entry)
            }
        }.apply {
            id = View.generateViewId()
            minWidth = dp(104)
            visibility = View.GONE
        }
        heroDeleteBtn = makeActionButton("Delete", role = ButtonRole.DESTRUCTIVE) {
            val entry = renderedRows.getOrNull(selectedIndex)?.displayEntry ?: return@makeActionButton
            if (entry.isGroupedShow) {
                showEpisodesDialog(entry)
                return@makeActionButton
            }
            val nextPath = renderedRows.getOrNull(selectedIndex + 1)?.displayEntry?.groupKey
                ?: renderedRows.getOrNull(selectedIndex - 1)?.displayEntry?.groupKey
            confirmDelete(entry.primaryItem, nextPath)
        }.apply {
            id = View.generateViewId()
            minWidth = dp(92)
        }
        heroActions.addView(heroPlayBtn, LinearLayout.LayoutParams(-2, dp(42)).apply { rightMargin = dp(10) })
        heroActions.addView(heroInfoBtn, LinearLayout.LayoutParams(-2, dp(42)).apply { rightMargin = dp(10) })
        heroActions.addView(heroEpisodesBtn, LinearLayout.LayoutParams(-2, dp(42)))
        heroActions.addView(heroDeleteBtn, LinearLayout.LayoutParams(-2, dp(42)))

        heroSection.addView(heroTitle)
        heroSection.addView(heroSubtitle)
        heroSection.addView(heroMetaRow)
        heroSection.addView(heroOverview)
        heroSection.addView(heroActions)

        val heroWidthPx = (resources.displayMetrics.widthPixels * 0.62f).toInt().coerceAtLeast(dp(500))
        heroHost.addView(heroSection, FrameLayout.LayoutParams(heroWidthPx, -2, Gravity.BOTTOM or Gravity.START))

        emptyStateView = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(dp(32), dp(36), dp(32), dp(36))
            visibility = View.GONE
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(14).toFloat()
                setColor(0xB8111115.toInt())
                setStroke(dp(1), 0xFF25252E.toInt())
            }
        }
        emptyStateTitle = TextView(this).apply {
            text = "No videos in /sdcard/Movies"
            textSize = 18f
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setTextColor(0xFFFAFAFA.toInt())
            gravity = Gravity.CENTER
        }
        emptyStateSubtitle = TextView(this).apply {
            text = "Copy video files into the Movies folder and press Refresh."
            textSize = 14f
            setTextColor(0xFFA1A1AA.toInt())
            gravity = Gravity.CENTER
            setPadding(0, dp(6), 0, 0)
        }
        emptyStateView.addView(emptyStateTitle)
        emptyStateView.addView(emptyStateSubtitle)
        heroHost.addView(emptyStateView, FrameLayout.LayoutParams(-1, -2, Gravity.CENTER))

        foreground.addView(heroHost, LinearLayout.LayoutParams(-1, 0, 1f))

        // Bottom subdivided shelves: Movies, TV Shows, Other (only non-empty categories are shown)
        shelvesContainer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            clipChildren = true
            clipToPadding = true
            setPadding(0, dp(2), 0, dp(14))
        }
        shelvesScroll = ScrollView(this).apply {
            isVerticalScrollBarEnabled = false
            isFillViewport = false
            overScrollMode = View.OVER_SCROLL_NEVER
            setBackgroundColor(Color.TRANSPARENT)
            clipChildren = true
            clipToPadding = true
            addView(shelvesContainer, FrameLayout.LayoutParams(-1, -2))
        }
        foreground.addView(shelvesScroll, LinearLayout.LayoutParams(-1, dp(252)))

        root.addView(foreground, FrameLayout.LayoutParams(-1, -1))
        setContentView(root)
        refreshButton.post { refreshButton.requestFocus() }
    }

    private enum class ButtonRole { PRIMARY, SECONDARY, DESTRUCTIVE }

    private fun saveLastPlayed(item: VideoItem, tmdbEntry: TmdbMetadataStore.TmdbEntry?) {
        val editor = getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit()
        editor.putString(KEY_LAST_PLAYED_PATH, item.path)
        if (tmdbEntry != null && tmdbEntry.matched && tmdbEntry.mediaType == "tv" && tmdbEntry.tmdbId > 0) {
            editor.putString("$KEY_LAST_PLAYED_TV_PREFIX${tmdbEntry.tmdbId}", item.path)
        }
        editor.apply()
    }

    private fun lastPlayedForShow(tmdbId: Int): String? {
        if (tmdbId <= 0) return null
        return getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getString("$KEY_LAST_PLAYED_TV_PREFIX$tmdbId", null)
    }

    private fun progressPrefKey(path: String): String {
        val canonical = try { File(path).canonicalPath } catch (_: Exception) { path }
        val bytes = java.security.MessageDigest.getInstance("SHA-256")
            .digest(canonical.toByteArray(Charsets.UTF_8))
        val hex = StringBuilder(16)
        for (i in 0 until 8) {
            hex.append(String.format(Locale.US, "%02x", bytes[i]))
        }
        return "$KEY_WATCH_POS_PREFIX$hex"
    }

    private fun getSavedProgress(path: String): Long {
        return getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getLong(progressPrefKey(path), 0L)
            .coerceAtLeast(0L)
    }

    private fun setSavedProgress(path: String, posMs: Long) {
        val editor = getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit()
        val key = progressPrefKey(path)
        if (posMs <= 0L) editor.remove(key) else editor.putLong(key, posMs)
        editor.apply()
    }

    private fun isAutoPlayNextEnabled(): Boolean {
        return getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getBoolean(KEY_AUTO_PLAY_NEXT, true)
    }

    private fun setAutoPlayNextEnabled(enabled: Boolean) {
        getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit()
            .putBoolean(KEY_AUTO_PLAY_NEXT, enabled)
            .apply()
    }

    private fun findNextEpisodeAfter(current: VideoItem, tmdbTvId: Int): VideoItem? {
        if (tmdbTvId <= 0) return null
        val episodes = allItems
            .mapNotNull { candidate ->
                val e = entryForItem(candidate)
                if (e != null && e.matched && e.mediaType == "tv" && e.tmdbId == tmdbTvId) {
                    Triple(candidate, e.seasonNumber, e.episodeNumber)
                } else null
            }
            .sortedWith(compareBy({ it.second }, { it.third }, { it.first.name.lowercase(Locale.US) }))
        val idx = episodes.indexOfFirst { it.first.path == current.path }
        if (idx < 0 || idx >= episodes.lastIndex) return null
        return episodes[idx + 1].first
    }

    private fun updateCardProgressBar(ref: PosterCardRef, durationMs: Long) {
        val progressPath = if (ref.displayEntry.isGroupedShow) {
            ref.displayEntry.primaryItem.path
        } else {
            ref.item.path
        }
        val savedPos = getSavedProgress(progressPath)
        val fraction = if (durationMs > 0L && savedPos >= CONTINUE_MIN_MS) {
            (savedPos.toFloat() / durationMs.toFloat()).coerceIn(0f, 1f)
        } else 0f
        if (fraction > 0f && fraction < WATCHED_RATIO) {
            ref.progressBarTrack.visibility = View.VISIBLE
            ref.progressBarTrack.post {
                val trackW = ref.progressBarTrack.width
                if (trackW > 0) {
                    val fillW = (trackW * fraction).toInt().coerceIn(dp(6), trackW)
                    val lp = ref.progressBarFill.layoutParams
                    lp.width = fillW
                    ref.progressBarFill.layoutParams = lp
                }
            }
        } else {
            ref.progressBarTrack.visibility = View.GONE
        }
    }

    private fun updateAllCardProgressBars() {
        for (ref in renderedRows) {
            val meta = videoMetaCache[cacheKey(ref.item)]
            val dur = if (ref.item.durationMs > 0L) ref.item.durationMs else meta?.durationMs ?: 0L
            updateCardProgressBar(ref, dur)
        }
    }

    private fun clearLastPlayedIfMatches(path: String, tmdbId: Int) {
        val prefs = getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val editor = prefs.edit()
        var changed = false
        if (prefs.getString(KEY_LAST_PLAYED_PATH, null) == path) {
            editor.remove(KEY_LAST_PLAYED_PATH)
            changed = true
        }
        if (tmdbId > 0 && prefs.getString("$KEY_LAST_PLAYED_TV_PREFIX$tmdbId", null) == path) {
            editor.remove("$KEY_LAST_PLAYED_TV_PREFIX$tmdbId")
            changed = true
        }
        if (changed) editor.apply()
    }

    private fun lookupTmdbEntry(item: VideoItem, durationMs: Long): TmdbMetadataStore.TmdbEntry? {
        if (!::tmdbStore.isInitialized) return null
        val key = tmdbStore.cacheKeyFor(item.name, item.sizeBytes, durationMs)
        return tmdbStore.getCached(key)
            ?: tmdbStore.findCachedForFile(item.name, item.sizeBytes)
    }

    private fun displayTitleFor(item: VideoItem): String {
        val dur = if (item.durationMs > 0L) item.durationMs else videoMetaCache[cacheKey(item)]?.durationMs ?: 0L
        val entry = lookupTmdbEntry(item, dur)
        return if (entry != null && entry.matched && entry.displayTitle.isNotEmpty()) {
            entry.displayTitle
        } else {
            item.cleanTitle
        }
    }

    private fun isTmdbMatched(item: VideoItem, durationMs: Long): Boolean {
        val entry = lookupTmdbEntry(item, durationMs)
        return entry != null && entry.matched && (entry.posterFile.isNotEmpty() || entry.artworkFile.isNotEmpty())
    }

    private fun preferredBaseBitmap(item: VideoItem, durationMs: Long): Bitmap? {
        val entry = lookupTmdbEntry(item, durationMs)
        if (entry != null && entry.matched) {
            val key = entry.posterFile.ifEmpty { entry.artworkFile }
            if (key.isNotEmpty()) {
                val art = tmdbArtCache.get(key)
                if (art != null && !art.isRecycled) return art
            }
        }
        val local = thumbnailCache.get(cacheKey(item))
        return if (local != null && !local.isRecycled) local else null
    }

    private fun sortKeyFor(item: VideoItem): String {
        val raw = displayTitleFor(item).trim().lowercase(Locale.US)
        val stripped = raw.replace(SORT_LEADING_ARTICLE_REGEX, "").trim()
        return stripped.ifEmpty { raw }
    }

    private fun entryForItem(item: VideoItem): TmdbMetadataStore.TmdbEntry? {
        val dur = if (item.durationMs > 0L) item.durationMs else videoMetaCache[cacheKey(item)]?.durationMs ?: 0L
        return lookupTmdbEntry(item, dur)
    }

    private fun sortItems(items: List<VideoItem>): List<VideoItem> {
        return items.sortedWith(
            compareBy<VideoItem> { sortKeyFor(it) }
                .thenBy { entryForItem(it)?.seasonNumber ?: 0 }
                .thenBy { entryForItem(it)?.episodeNumber ?: 0 }
                .thenBy { it.name.lowercase(Locale.US) }
        )
    }

    private fun buildDisplayEntries(items: List<VideoItem>): List<DisplayEntry> {
        val tvGroups = LinkedHashMap<Int, MutableList<VideoItem>>()
        val tvNames = HashMap<Int, String>()
        val singles = mutableListOf<VideoItem>()

        for (item in items) {
            val entry = entryForItem(item)
            if (entry != null && entry.matched && entry.mediaType == "tv" && entry.tmdbId > 0) {
                tvGroups.getOrPut(entry.tmdbId) { mutableListOf() }.add(item)
                if (!tvNames.containsKey(entry.tmdbId)) {
                    tvNames[entry.tmdbId] = entry.showName.ifEmpty { entry.displayTitle.ifEmpty { item.cleanTitle } }
                }
            } else {
                singles.add(item)
            }
        }

        val result = mutableListOf<DisplayEntry>()
        for ((tmdbId, eps) in tvGroups) {
            val sortedEps = eps.sortedWith(
                compareBy<VideoItem> { entryForItem(it)?.seasonNumber ?: 0 }
                    .thenBy { entryForItem(it)?.episodeNumber ?: 0 }
                    .thenBy { it.name.lowercase(Locale.US) }
            )
            if (sortedEps.size >= 2) {
                val remembered = lastPlayedForShow(tmdbId)
                val primary = remembered?.let { p -> sortedEps.firstOrNull { it.path == p } } ?: sortedEps.first()
                result.add(
                    DisplayEntry(
                        groupKey = "tv:$tmdbId",
                        isGroupedShow = true,
                        showName = tvNames[tmdbId] ?: primary.cleanTitle,
                        tmdbId = tmdbId,
                        items = sortedEps,
                        primaryItem = primary,
                        category = ShelfCategory.TV
                    )
                )
            } else {
                val only = sortedEps.first()
                result.add(
                    DisplayEntry(
                        groupKey = only.path,
                        isGroupedShow = false,
                        showName = tvNames[tmdbId] ?: only.cleanTitle,
                        tmdbId = tmdbId,
                        items = sortedEps,
                        primaryItem = only,
                        category = ShelfCategory.TV
                    )
                )
            }
        }

        for (item in singles) {
            val entry = entryForItem(item)
            val cat = when {
                entry != null && entry.matched && entry.mediaType == "tv" -> ShelfCategory.TV
                entry != null && entry.matched -> ShelfCategory.MOVIES
                ::tmdbStore.isInitialized && tmdbStore.parseTvEpisodeQuery(item.name) != null -> ShelfCategory.TV
                else -> ShelfCategory.OTHER
            }
            result.add(
                DisplayEntry(
                    groupKey = item.path,
                    isGroupedShow = false,
                    showName = entry?.showName ?: "",
                    tmdbId = if (entry != null && entry.matched && entry.mediaType == "tv") entry.tmdbId else 0,
                    items = listOf(item),
                    primaryItem = item,
                    category = cat
                )
            )
        }

        return result.sortedWith(
            compareBy<DisplayEntry> { it.category.ordinal }
                .thenBy { de ->
                    val raw = (if (de.isGroupedShow) de.showName else displayTitleFor(de.primaryItem)).trim().lowercase(Locale.US)
                    raw.replace(SORT_LEADING_ARTICLE_REGEX, "").trim().ifEmpty { raw }
                }.thenBy { de ->
                    de.primaryItem.name.lowercase(Locale.US)
                }
        )
    }

    private fun scheduleRegroupIfNeeded() {
        if (isFinishing || isDestroyed || activeDialog != null) return
        regroupDebounceRunnable?.let { mainHandler.removeCallbacks(it) }
        val task = Runnable {
            regroupDebounceRunnable = null
            if (isFinishing || isDestroyed || activeDialog != null) return@Runnable
            val items = renderedItems
            if (items.isEmpty()) return@Runnable
            val nextGroups = buildDisplayEntries(items)
            val sameStructure = nextGroups.size == renderedDisplayEntries.size &&
                nextGroups.indices.all {
                    val a = nextGroups[it]
                    val b = renderedDisplayEntries[it]
                    a.groupKey == b.groupKey && a.items.size == b.items.size && a.category == b.category
                }
            if (!sameStructure) {
                renderMovies(items, latestStorage, scanGeneration.get(), preserveFocus = true)
            }
        }
        regroupDebounceRunnable = task
        mainHandler.postDelayed(task, 260L)
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    private fun dotDrawable(color: Int): GradientDrawable {
        return GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(color)
        }
    }

    private fun rowBackground(focused: Boolean): GradientDrawable {
        return GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = dp(12).toFloat()
            setColor(if (focused) 0xE61A1916.toInt() else 0xC4111115.toInt())
            if (focused) {
                setStroke(dp(2), ACCENT_GOLD)
            } else {
                setStroke(dp(1), 0x6625252E.toInt())
            }
        }
    }

    private fun buttonBackground(focused: Boolean, role: ButtonRole): GradientDrawable {
        val fill = when {
            focused && role == ButtonRole.DESTRUCTIVE -> ACCENT_CRIMSON
            focused -> ACCENT_GOLD
            role == ButtonRole.DESTRUCTIVE -> 0xBF141418.toInt()
            else -> 0xFF18181D.toInt()
        }
        val strokeColor = when {
            focused && role == ButtonRole.DESTRUCTIVE -> 0xFFFAFAFA.toInt()
            focused -> ACCENT_GOLD
            role == ButtonRole.DESTRUCTIVE -> 0xFF23232A.toInt()
            else -> 0xFF2A2A32.toInt()
        }
        return GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = dp(10).toFloat()
            setColor(fill)
            setStroke(dp(if (focused) 2 else 1), strokeColor)
        }
    }

    private fun buttonTextColor(focused: Boolean, role: ButtonRole): Int {
        return when {
            focused && role == ButtonRole.DESTRUCTIVE -> Color.WHITE
            focused -> 0xFF0B0B0D.toInt()
            role == ButtonRole.DESTRUCTIVE -> 0xFF71717A.toInt()
            else -> 0xFFE4E4E7.toInt()
        }
    }

    private fun thumbBorderDrawable(focused: Boolean, selected: Boolean = false): GradientDrawable {
        val strokeColor = when {
            focused -> ACCENT_GOLD
            selected -> 0x88F9BA17.toInt()
            else -> 0x26FFFFFF
        }
        val strokeWidth = if (focused) dp(2) else dp(1)
        return GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = dp(10).toFloat()
            setColor(Color.TRANSPARENT)
            setStroke(strokeWidth, strokeColor)
        }
    }

    private fun updatePosterSelectionBorders() {
        for (i in renderedRows.indices) {
            val r = renderedRows[i]
            r.borderView.background = thumbBorderDrawable(
                focused = r.cardView.hasFocus(),
                selected = i == selectedIndex
            )
        }
    }

    private fun animateFocus(view: View, focused: Boolean, targetScale: Float, focusedElevationDp: Int) {
        view.animate()
            .scaleX(if (focused) targetScale else 1f)
            .scaleY(if (focused) targetScale else 1f)
            .setDuration(140L)
            .setInterpolator(focusInterpolator)
            .start()
        view.elevation = if (focused) dp(focusedElevationDp).toFloat() else 0f
    }

    private fun ensureVisibleWithMargin(card: View) {
        card.post {
            if (isFinishing || isDestroyed) return@post
            val shelf = renderedShelves.firstOrNull { sr -> sr.cardRefs.any { it.cardView === card } } ?: return@post
            val hScroll = shelf.rowScroll
            val scrollLeft = hScroll.scrollX
            val scrollWidth = hScroll.width
            if (scrollWidth > 0) {
                val margin = dp(48)
                val cardLeft = card.left
                val cardRight = card.right
                if (cardLeft - margin < scrollLeft) {
                    hScroll.smoothScrollTo((cardLeft - margin).coerceAtLeast(0), 0)
                } else if (cardRight + margin > scrollLeft + scrollWidth) {
                    hScroll.smoothScrollTo((cardRight + margin - scrollWidth).coerceAtLeast(0), 0)
                }
            }
            val targetY = shelf.container.top.coerceAtLeast(0)
            shelvesScroll.smoothScrollTo(0, targetY)
        }
    }

    private fun makeActionButton(
        label: String,
        role: ButtonRole,
        clearBgOnFocus: Boolean = false,
        action: () -> Unit
    ): TextView {
        return TextView(this).apply {
            text = label
            textSize = 13.5f
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setTextColor(buttonTextColor(focused = false, role = role))
            gravity = Gravity.CENTER
            setPadding(dp(15), dp(7), dp(15), dp(7))
            minWidth = dp(if (role == ButtonRole.DESTRUCTIVE) 88 else 112)
            isFocusable = true
            isFocusableInTouchMode = true
            background = buttonBackground(focused = false, role = role)
            setOnFocusChangeListener { v, focused ->
                v.background = buttonBackground(focused = focused, role = role)
                if (v is TextView) {
                    v.setTextColor(buttonTextColor(focused = focused, role = role))
                }
                animateFocus(v, focused, targetScale = 1.04f, focusedElevationDp = 6)
                if (focused && clearBgOnFocus && role == ButtonRole.PRIMARY) {
                    stopHoverPreview()
                    clearFocusedEndTime()
                    focusedRowPath = null
                    scheduleAmbientColor(0)
                    scheduleBackdropFor(null, 0L)
                }
            }
            setOnClickListener { action() }
        }
    }

    private fun hasReadPermission(): Boolean = if (Build.VERSION.SDK_INT >= 33) {
        checkSelfPermission(Manifest.permission.READ_MEDIA_VIDEO) == PackageManager.PERMISSION_GRANTED
    } else {
        checkSelfPermission(Manifest.permission.READ_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED
    }

    private fun requestPermissionsOrScan() {
        val needed = mutableListOf<String>()
        if (Build.VERSION.SDK_INT >= 33) {
            if (checkSelfPermission(Manifest.permission.READ_MEDIA_VIDEO) != PackageManager.PERMISSION_GRANTED) {
                needed.add(Manifest.permission.READ_MEDIA_VIDEO)
            }
        } else {
            if (checkSelfPermission(Manifest.permission.READ_EXTERNAL_STORAGE) != PackageManager.PERMISSION_GRANTED) {
                needed.add(Manifest.permission.READ_EXTERNAL_STORAGE)
            }
        }
        if (Build.VERSION.SDK_INT <= 29 &&
            checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE) != PackageManager.PERMISSION_GRANTED
        ) {
            needed.add(Manifest.permission.WRITE_EXTERNAL_STORAGE)
        }

        if (needed.isNotEmpty()) {
            requestPermissions(needed.toTypedArray(), PERMISSION_REQUEST)
        } else if (!initialScanStarted) {
            initialScanStarted = true
            startFolderWatchers()
            scanAndRefresh(preserveFocus = false)
        }
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == PERMISSION_REQUEST) {
            if (hasReadPermission()) {
                initialScanStarted = true
                startFolderWatchers()
                scanAndRefresh(preserveFocus = false)
            } else {
                renderPermissionNeededState()
            }
        }
    }

    private fun renderPermissionNeededState() {
        subtitle.text = "Storage permission required"
        storageMoviesText.text = "Permission required"
        storageOtherText.text = ""
        storageFreeText.text = ""
        shelvesContainer.removeAllViews()
        renderedShelves.clear()
        renderedRows.clear()
        heroSection.visibility = View.GONE
        shelvesScroll.visibility = View.INVISIBLE
        emptyStateTitle.text = "Allow media access to browse /sdcard/Movies"
        emptyStateSubtitle.text = "Select Refresh in the top right and choose Allow when prompted."
        emptyStateView.visibility = View.VISIBLE
        refreshButton.nextFocusDownId = View.NO_ID
        refreshButton.requestFocus()
    }

    private fun moviesDirectory(): File = File(Environment.getExternalStorageDirectory(), "Movies")

    private fun findMoviesSubdir(root: File): File {
        val exact = File(root, "Movies")
        if (exact.exists() && exact.isDirectory) return exact
        val match = try {
            root.listFiles()?.firstOrNull { it.isDirectory && it.name.equals("Movies", ignoreCase = true) }
        } catch (_: Exception) {
            null
        }
        return match ?: exact
    }

    private fun discoverStorageSources(): List<StorageSource> {
        val seenRoots = HashSet<String>()
        val sources = mutableListOf<StorageSource>()

        val internalRoot = Environment.getExternalStorageDirectory()
        val internalCanonical = canonicalKey(internalRoot.absolutePath)
        seenRoots.add(internalCanonical)
        val internalVolName = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            MediaStore.VOLUME_EXTERNAL_PRIMARY
        } else null
        sources.add(
            StorageSource(
                root = internalRoot,
                moviesDir = findMoviesSubdir(internalRoot),
                isRemovable = false,
                label = "Internal",
                volumeName = internalVolName
            )
        )

        // Primary discovery: StorageManager removable mounted volumes (Android 12/API 30+ gives exact directory + MediaStore volumeName).
        try {
            val sm = getSystemService(Context.STORAGE_SERVICE) as? StorageManager
            if (sm != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                for (vol in sm.storageVolumes) {
                    if (!vol.isRemovable) continue
                    if (vol.state != Environment.MEDIA_MOUNTED) continue
                    val volRoot: File? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                        vol.directory
                    } else {
                        val uuid = vol.uuid
                        if (!uuid.isNullOrBlank()) File("/storage/$uuid") else null
                    }
                    if (volRoot == null || !volRoot.exists() || !volRoot.isDirectory) continue
                    val canon = canonicalKey(volRoot.absolutePath)
                    if (!seenRoots.add(canon)) continue
                    val volName = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                        vol.mediaStoreVolumeName
                    } else {
                        vol.uuid?.lowercase(Locale.US)
                    }
                    sources.add(
                        StorageSource(
                            root = volRoot,
                            moviesDir = findMoviesSubdir(volRoot),
                            isRemovable = true,
                            label = "USB",
                            volumeName = volName
                        )
                    )
                }
            }
        } catch (_: Exception) {
        }

        // Fallback discovery: app-specific external dirs walk up to volume root (covers older TV firmware).
        try {
            getExternalFilesDirs(null).forEach { appDir ->
                if (appDir == null) return@forEach
                val idx = appDir.absolutePath.indexOf("/Android/")
                if (idx <= 0) return@forEach
                val rootPath = appDir.absolutePath.substring(0, idx)
                val volRoot = File(rootPath)
                if (!volRoot.exists() || !volRoot.isDirectory || !volRoot.canRead()) return@forEach
                val canon = canonicalKey(volRoot.absolutePath)
                if (canon == internalCanonical || !seenRoots.add(canon)) return@forEach
                val volName = volRoot.name.takeIf { it.isNotBlank() && it != "0" }?.lowercase(Locale.US)
                sources.add(
                    StorageSource(
                        root = volRoot,
                        moviesDir = findMoviesSubdir(volRoot),
                        isRemovable = true,
                        label = "USB",
                        volumeName = volName
                    )
                )
            }
        } catch (_: Exception) {
        }

        return sources
    }

    private fun collectAllVideoFilesOnDisk(sources: List<StorageSource> = discoverStorageSources()): List<File> {
        val all = mutableListOf<File>()
        for (src in sources) {
            all.addAll(collectVideoFilesOnDisk(src.moviesDir))
        }
        return all
    }

    private fun collectVideoFilesOnDisk(dir: File): List<File> {
        if (!dir.exists() || !dir.isDirectory || !dir.canRead()) return emptyList()
        val found = mutableListOf<File>()
        fun walk(current: File, depth: Int) {
            if (depth > 3) return
            val children = current.listFiles() ?: return
            for (child in children) {
                if (child.name.startsWith(".")) continue
                if (child.isDirectory) {
                    walk(child, depth + 1)
                } else if (child.isFile && isVideoFileName(child.name)) {
                    found.add(child)
                }
            }
        }
        walk(dir, 0)
        return found
    }

    private fun isVideoFileName(name: String): Boolean {
        val ext = name.substringAfterLast('.', "").lowercase(Locale.US)
        return ext in VIDEO_EXTENSIONS
    }

    private fun isSubtitleMime(mime: String): Boolean {
        return mime.startsWith("text/") ||
            mime.contains("subtitle") ||
            mime in SUBTITLE_MIME_EXACT
    }

    private fun hasEmbeddedSubtitles(videoPath: String): Boolean {
        val ext = videoPath.substringAfterLast('.', "").lowercase(Locale.US)
        if (ext in MP4_EXTENSIONS) {
            val mp4Result = hasMp4RealSubtitleTrack(File(videoPath))
            if (mp4Result != null) {
                return mp4Result
            }
        }

        val extractor = MediaExtractor()
        try {
            extractor.setDataSource(videoPath)
            val count = extractor.trackCount
            for (i in 0 until count) {
                val format = try {
                    extractor.getTrackFormat(i)
                } catch (_: Exception) {
                    null
                } ?: continue
                val mime = try {
                    format.getString(MediaFormat.KEY_MIME)?.lowercase(Locale.US)
                } catch (_: Exception) {
                    null
                } ?: continue
                if (!isSubtitleMime(mime)) continue
                if (ext in MP4_EXTENSIONS && mime == "application/x-quicktime-tx3g") {
                    if (isExtractorTx3gChapterOnly(extractor, i)) {
                        continue
                    }
                }
                return true
            }
        } catch (_: Exception) {
            // Fall through to Matroska EBML header scan below.
        } finally {
            try {
                extractor.release()
            } catch (_: Exception) {
            }
        }

        if (ext == "mkv" || ext == "webm") {
            return hasMkvSubtitleTrack(File(videoPath))
        }
        return false
    }

    private fun isExtractorTx3gChapterOnly(extractor: MediaExtractor, trackIndex: Int): Boolean {
        return try {
            extractor.selectTrack(trackIndex)
            val buf = ByteBuffer.allocate(4096)
            var nonEmpty = 0
            var realDialogue = 0
            var checked = 0
            while (checked < 6) {
                buf.clear()
                val read = extractor.readSampleData(buf, 0)
                if (read < 0) break
                val text = decodeTx3gSample(buf.array(), read)
                if (text.isNotEmpty()) {
                    nonEmpty++
                    if (!CHAPTER_TEXT_REGEX.matches(text)) {
                        realDialogue++
                    }
                }
                checked++
                if (!extractor.advance()) break
            }
            extractor.unselectTrack(trackIndex)
            (nonEmpty > 0 && realDialogue == 0) || (checked > 0 && nonEmpty == 0)
        } catch (_: Exception) {
            false
        }
    }

    private fun decodeTx3gSample(bytes: ByteArray, length: Int): String {
        if (length < 2) return ""
        val textLen = ((bytes[0].toInt() and 0xFF) shl 8) or (bytes[1].toInt() and 0xFF)
        if (textLen <= 0 || 2 + textLen > length) return ""
        return try {
            String(bytes, 2, textLen, Charsets.UTF_8).trim()
        } catch (_: Exception) {
            ""
        }
    }

    private data class Mp4SubCandidate(
        val trackId: Int,
        val handler: String,
        val sampleFormat: String,
        val name: String,
        val durationSec: Double,
        val sampleCount: Int,
        val constSampleSize: Int,
        val sampleSizes: IntArray,
        val chunkOffsets: LongArray,
        val stscFirstChunk: IntArray,
        val stscSamplesPerChunk: IntArray
    )

    /**
     * Parses MP4/M4V/MOV `moov` boxes directly to filter out embedded chapter tracks
     * (`tref/chap`, tracks named "Chapter", sparse chapter markers, and `tx3g` tracks
     * whose cues only contain labels like "Chapter 1"). Returns null if inconclusive.
     */
    private fun hasMp4RealSubtitleTrack(file: File): Boolean? {
        if (!file.exists() || !file.isFile || !file.canRead()) return null
        return try {
            RandomAccessFile(file, "r").use { raf ->
                val fileLen = raf.length()
                if (fileLen < 16L) return@use null
                val moov = findMp4Box(raf, 0L, fileLen, "moov") ?: return@use null
                val chapterTrackIds = HashSet<Int>()
                val candidates = mutableListOf<Mp4SubCandidate>()

                forEachMp4Box(raf, moov.first, moov.second) { type, cs, ce ->
                    if (type != "trak") return@forEachMp4Box
                    var trackId = 0
                    var handler = ""
                    var sampleFormat = ""
                    var trackName = ""
                    var timescale = 0L
                    var duration = 0L
                    var sampleCount = 0
                    var constSampleSize = 0
                    var sampleSizes = IntArray(0)
                    var chunkOffsets = LongArray(0)
                    var stscFirst = IntArray(0)
                    var stscSpc = IntArray(0)

                    forEachMp4Box(raf, cs, ce) { ct, cStart, cEnd ->
                        when (ct) {
                            "tkhd" -> if (cEnd - cStart >= 24L) {
                                raf.seek(cStart)
                                val ver = raf.readUnsignedByte()
                                val idOffset = if (ver == 1) 20L else 12L
                                if (cEnd - cStart >= idOffset + 4L) {
                                    raf.seek(cStart + idOffset)
                                    trackId = raf.readInt()
                                }
                            }
                            "tref" -> forEachMp4Box(raf, cStart, cEnd) { rt, rStart, rEnd ->
                                if (rt == "chap") {
                                    raf.seek(rStart)
                                    while (raf.filePointer + 4L <= rEnd) {
                                        chapterTrackIds.add(raf.readInt())
                                    }
                                }
                            }
                            "udta" -> forEachMp4Box(raf, cStart, cEnd) { ut, uStart, uEnd ->
                                if (ut == "name") {
                                    val len = (uEnd - uStart).coerceAtMost(128L).toInt()
                                    if (len > 0) {
                                        val buf = ByteArray(len)
                                        raf.seek(uStart)
                                        raf.readFully(buf)
                                        trackName = String(buf, Charsets.UTF_8).trim('\u0000', ' ')
                                    }
                                }
                            }
                            "mdia" -> forEachMp4Box(raf, cStart, cEnd) { mt, mStart, mEnd ->
                                when (mt) {
                                    "hdlr" -> if (mEnd - mStart >= 12L) {
                                        raf.seek(mStart + 8L)
                                        val fourCc = ByteArray(4)
                                        raf.readFully(fourCc)
                                        handler = String(fourCc, Charsets.ISO_8859_1)
                                    }
                                    "mdhd" -> if (mEnd - mStart >= 24L) {
                                        raf.seek(mStart)
                                        val ver = raf.readUnsignedByte()
                                        if (ver == 1 && mEnd - mStart >= 32L) {
                                            raf.seek(mStart + 20L)
                                            timescale = raf.readInt().toLong() and 0xFFFFFFFFL
                                            duration = raf.readLong()
                                        } else {
                                            raf.seek(mStart + 12L)
                                            timescale = raf.readInt().toLong() and 0xFFFFFFFFL
                                            duration = raf.readInt().toLong() and 0xFFFFFFFFL
                                        }
                                    }
                                    "minf" -> forEachMp4Box(raf, mStart, mEnd) { nt, nStart, nEnd ->
                                        if (nt == "stbl") {
                                            forEachMp4Box(raf, nStart, nEnd) { st, sStart, sEnd ->
                                                when (st) {
                                                    "stsd" -> if (sEnd - sStart >= 16L) {
                                                        raf.seek(sStart + 12L)
                                                        val entryFourCc = ByteArray(4)
                                                        raf.readFully(entryFourCc)
                                                        sampleFormat = String(entryFourCc, Charsets.ISO_8859_1)
                                                    }
                                                    "stsz" -> if (sEnd - sStart >= 12L) {
                                                        raf.seek(sStart + 4L)
                                                        constSampleSize = raf.readInt()
                                                        sampleCount = raf.readInt()
                                                        if (constSampleSize == 0 && sampleCount > 0) {
                                                            val take = minOf(sampleCount, 8)
                                                            val sizes = IntArray(take)
                                                            for (i in 0 until take) {
                                                                if (raf.filePointer + 4L <= sEnd) {
                                                                    sizes[i] = raf.readInt()
                                                                }
                                                            }
                                                            sampleSizes = sizes
                                                        }
                                                    }
                                                    "stco" -> if (sEnd - sStart >= 8L) {
                                                        raf.seek(sStart + 4L)
                                                        val cnt = raf.readInt()
                                                        val take = minOf(maxOf(cnt, 0), 8)
                                                        val offs = LongArray(take)
                                                        for (i in 0 until take) {
                                                            if (raf.filePointer + 4L <= sEnd) {
                                                                offs[i] = raf.readInt().toLong() and 0xFFFFFFFFL
                                                            }
                                                        }
                                                        chunkOffsets = offs
                                                    }
                                                    "co64" -> if (sEnd - sStart >= 8L) {
                                                        raf.seek(sStart + 4L)
                                                        val cnt = raf.readInt()
                                                        val take = minOf(maxOf(cnt, 0), 8)
                                                        val offs = LongArray(take)
                                                        for (i in 0 until take) {
                                                            if (raf.filePointer + 8L <= sEnd) {
                                                                offs[i] = raf.readLong()
                                                            }
                                                        }
                                                        chunkOffsets = offs
                                                    }
                                                    "stsc" -> if (sEnd - sStart >= 8L) {
                                                        raf.seek(sStart + 4L)
                                                        val cnt = raf.readInt()
                                                        val take = minOf(maxOf(cnt, 0), 4)
                                                        val fc = IntArray(take)
                                                        val spc = IntArray(take)
                                                        for (i in 0 until take) {
                                                            if (raf.filePointer + 12L <= sEnd) {
                                                                fc[i] = raf.readInt()
                                                                spc[i] = raf.readInt()
                                                                raf.skipBytes(4)
                                                            }
                                                        }
                                                        stscFirst = fc
                                                        stscSpc = spc
                                                    }
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }

                    if (handler == "sbtl" || handler == "subt" || handler == "clcp" || handler == "text") {
                        val durSec = if (timescale > 0L && duration > 0L) duration.toDouble() / timescale.toDouble() else 0.0
                        candidates.add(
                            Mp4SubCandidate(
                                trackId = trackId,
                                handler = handler,
                                sampleFormat = sampleFormat,
                                name = trackName,
                                durationSec = durSec,
                                sampleCount = sampleCount,
                                constSampleSize = constSampleSize,
                                sampleSizes = sampleSizes,
                                chunkOffsets = chunkOffsets,
                                stscFirstChunk = stscFirst,
                                stscSamplesPerChunk = stscSpc
                            )
                        )
                    }
                }

                for (cand in candidates) {
                    if (cand.trackId in chapterTrackIds) continue
                    if (cand.name.contains("chapter", ignoreCase = true)) continue
                    if (cand.sampleCount <= 0) continue

                    // Generic `text` tracks with very few cues over a long movie are chapter markers.
                    if (cand.handler == "text" && cand.durationSec >= 180.0) {
                        val avgSecPerCue = cand.durationSec / cand.sampleCount.toDouble()
                        if (cand.sampleCount <= 2 || (cand.sampleCount <= 25 && avgSecPerCue >= 180.0)) {
                            continue
                        }
                    }

                    // For tx3g tracks, inspect the first few samples directly so "Chapter 1" tracks are skipped.
                    val isTx3g = cand.sampleFormat == "tx3g" || cand.sampleFormat.isEmpty()
                    if (isTx3g && cand.chunkOffsets.isNotEmpty() && (cand.constSampleSize > 0 || cand.sampleSizes.isNotEmpty())) {
                        var samplesChecked = 0
                        var nonEmpty = 0
                        var realDialogue = 0
                        var sIdx = 0
                        for (cIdx in cand.chunkOffsets.indices) {
                            if (sIdx >= cand.sampleCount || samplesChecked >= 6) break
                            val chunkNum = cIdx + 1
                            var spc = 1
                            for (eIdx in cand.stscFirstChunk.indices) {
                                if (cand.stscFirstChunk[eIdx] <= chunkNum) {
                                    spc = cand.stscSamplesPerChunk[eIdx].coerceAtLeast(1)
                                } else {
                                    break
                                }
                            }
                            var cursor = cand.chunkOffsets[cIdx]
                            for (k in 0 until spc) {
                                if (sIdx >= cand.sampleCount || samplesChecked >= 6) break
                                val sz = if (cand.constSampleSize > 0) {
                                    cand.constSampleSize
                                } else if (sIdx < cand.sampleSizes.size) {
                                    cand.sampleSizes[sIdx]
                                } else {
                                    0
                                }
                                if (sz in 2..4096 && cursor >= 0L && cursor + sz <= fileLen) {
                                    val raw = ByteArray(sz)
                                    raf.seek(cursor)
                                    raf.readFully(raw)
                                    val txt = decodeTx3gSample(raw, sz)
                                    if (txt.isNotEmpty()) {
                                        nonEmpty++
                                        if (!CHAPTER_TEXT_REGEX.matches(txt)) {
                                            realDialogue++
                                        }
                                    }
                                }
                                cursor += sz.toLong()
                                sIdx++
                                samplesChecked++
                            }
                        }
                        if ((nonEmpty > 0 && realDialogue == 0) || (samplesChecked >= cand.sampleCount && nonEmpty == 0)) {
                            continue
                        }
                    }

                    return@use true
                }
                false
            }
        } catch (_: Exception) {
            null
        }
    }

    private fun findMp4Box(raf: RandomAccessFile, start: Long, end: Long, targetType: String): Pair<Long, Long>? {
        var found: Pair<Long, Long>? = null
        forEachMp4Box(raf, start, end) { type, cs, ce ->
            if (found == null && type == targetType) {
                found = cs to ce
            }
        }
        return found
    }

    private fun forEachMp4Box(
        raf: RandomAccessFile,
        start: Long,
        end: Long,
        onBox: (type: String, contentStart: Long, contentEnd: Long) -> Unit
    ) {
        var pos = start
        val hdr = ByteArray(8)
        while (pos + 8L <= end) {
            raf.seek(pos)
            if (raf.read(hdr) < 8) break
            var size = ((hdr[0].toLong() and 0xFF) shl 24) or
                ((hdr[1].toLong() and 0xFF) shl 16) or
                ((hdr[2].toLong() and 0xFF) shl 8) or
                (hdr[3].toLong() and 0xFF)
            val type = String(hdr, 4, 4, Charsets.ISO_8859_1)
            var hdrLen = 8L
            if (size == 1L) {
                if (pos + 16L > end) break
                size = raf.readLong()
                hdrLen = 16L
            } else if (size == 0L) {
                size = end - pos
            }
            if (size < hdrLen) break
            val boxEnd = minOf(pos + size, end)
            onBox(type, pos + hdrLen, boxEnd)
            pos = boxEnd
        }
    }

    private fun hasMkvSubtitleTrack(file: File): Boolean {
        if (!file.exists() || !file.isFile || !file.canRead()) return false
        return try {
            RandomAccessFile(file, "r").use { raf ->
                val fileLen = raf.length()
                if (fileLen < 12L) return@use false

                // Verify EBML header
                if (readEbmlId(raf) != EBML_ID_HEADER) return@use false
                val ebmlSize = readEbmlSize(raf)
                if (ebmlSize < 0L) return@use false
                val segPos = raf.filePointer + ebmlSize
                if (segPos >= fileLen) return@use false
                raf.seek(segPos)

                // Expect Matroska Segment
                if (readEbmlId(raf) != MKV_ID_SEGMENT) return@use false
                val segSize = readEbmlSize(raf)
                val segDataStart = raf.filePointer
                val segEnd = if (segSize == EBML_UNKNOWN_SIZE || segSize < 0L) {
                    fileLen
                } else {
                    minOf(fileLen, segDataStart + segSize)
                }

                var tracksSeekOffset: Long? = null
                var steps = 0
                while (raf.filePointer < segEnd && steps++ < 64) {
                    val elemId = readEbmlId(raf)
                    if (elemId == -1L) break
                    val elemSize = readEbmlSize(raf)
                    if (elemSize == -1L) break
                    val payloadStart = raf.filePointer

                    if (elemId == MKV_ID_TRACKS) {
                        val tracksEnd = if (elemSize == EBML_UNKNOWN_SIZE) segEnd else minOf(segEnd, payloadStart + elemSize)
                        return@use parseMkvTracksForSubtitles(raf, tracksEnd)
                    } else if (elemId == MKV_ID_SEEK_HEAD && elemSize > 0L) {
                        val seekHeadEnd = minOf(segEnd, payloadStart + elemSize)
                        if (tracksSeekOffset == null) {
                            tracksSeekOffset = findTracksOffsetInSeekHead(raf, seekHeadEnd)
                        }
                        raf.seek(seekHeadEnd)
                    } else if (elemId == MKV_ID_CLUSTER) {
                        // Past metadata headers; jump via SeekHead if available
                        break
                    } else {
                        if (elemSize == EBML_UNKNOWN_SIZE) break
                        val next = payloadStart + elemSize
                        if (next <= payloadStart || next > segEnd) break
                        raf.seek(next)
                    }
                }

                val seekOff = tracksSeekOffset
                if (seekOff != null && seekOff >= 0L) {
                    val target = segDataStart + seekOff
                    if (target in segDataStart until segEnd) {
                        raf.seek(target)
                        if (readEbmlId(raf) == MKV_ID_TRACKS) {
                            val size = readEbmlSize(raf)
                            if (size != -1L) {
                                val tracksEnd = if (size == EBML_UNKNOWN_SIZE) segEnd else minOf(segEnd, raf.filePointer + size)
                                return@use parseMkvTracksForSubtitles(raf, tracksEnd)
                            }
                        }
                    }
                }
                false
            }
        } catch (_: Exception) {
            false
        }
    }

    private fun findTracksOffsetInSeekHead(raf: RandomAccessFile, seekHeadEnd: Long): Long? {
        var entries = 0
        while (raf.filePointer < seekHeadEnd && entries++ < 32) {
            val id = readEbmlId(raf)
            if (id == -1L) return null
            val size = readEbmlSize(raf)
            if (size < 0L) return null
            val start = raf.filePointer
            val end = minOf(seekHeadEnd, start + size)
            if (id == MKV_ID_SEEK) {
                var seekId = -1L
                var seekPos = -1L
                var sub = 0
                while (raf.filePointer < end && sub++ < 8) {
                    val cid = readEbmlId(raf)
                    if (cid == -1L) break
                    val csize = readEbmlSize(raf)
                    if (csize < 0L) break
                    val cstart = raf.filePointer
                    val cend = minOf(end, cstart + csize)
                    when (cid) {
                        MKV_ID_SEEK_ID -> seekId = readUnsignedBigEndian(raf, (cend - cstart).toInt())
                        MKV_ID_SEEK_POSITION -> seekPos = readUnsignedBigEndian(raf, (cend - cstart).toInt())
                    }
                    raf.seek(cend)
                }
                if (seekId == MKV_ID_TRACKS && seekPos >= 0L) {
                    return seekPos
                }
            }
            if (end <= start) return null
            raf.seek(end)
        }
        return null
    }

    private fun parseMkvTracksForSubtitles(raf: RandomAccessFile, tracksEnd: Long): Boolean {
        var entries = 0
        while (raf.filePointer < tracksEnd && entries++ < 64) {
            val id = readEbmlId(raf)
            if (id == -1L) return false
            val size = readEbmlSize(raf)
            if (size < 0L) return false
            val start = raf.filePointer
            val end = minOf(tracksEnd, start + size)
            if (id == MKV_ID_TRACK_ENTRY) {
                var sub = 0
                while (raf.filePointer < end && sub++ < 64) {
                    val cid = readEbmlId(raf)
                    if (cid == -1L) break
                    val csize = readEbmlSize(raf)
                    if (csize == -1L) break
                    val cstart = raf.filePointer
                    if (csize == EBML_UNKNOWN_SIZE) break
                    val cend = minOf(end, cstart + csize)
                    if (cid == MKV_ID_TRACK_TYPE) {
                        val trackType = readUnsignedBigEndian(raf, (cend - cstart).toInt())
                        if (trackType == MKV_TRACK_TYPE_SUBTITLE) {
                            return true
                        }
                    }
                    if (cend <= cstart) break
                    raf.seek(cend)
                }
            }
            if (end <= start) return false
            raf.seek(end)
        }
        return false
    }

    private fun readEbmlId(raf: RandomAccessFile): Long {
        val first = raf.read()
        if (first < 0) return -1L
        var mask = 0x80
        var length = 1
        while (length <= 4 && (first and mask) == 0) {
            mask = mask shr 1
            length++
        }
        if (length > 4) return -1L
        var value = first.toLong()
        for (i in 1 until length) {
            val b = raf.read()
            if (b < 0) return -1L
            value = (value shl 8) or b.toLong()
        }
        return value
    }

    private fun readEbmlSize(raf: RandomAccessFile): Long {
        val first = raf.read()
        if (first < 0) return -1L
        var mask = 0x80
        var length = 1
        while (length <= 8 && (first and mask) == 0) {
            mask = mask shr 1
            length++
        }
        if (length > 8) return -1L
        var value = (first and (mask - 1)).toLong()
        var allOnes = value == (mask - 1).toLong()
        for (i in 1 until length) {
            val b = raf.read()
            if (b < 0) return -1L
            value = (value shl 8) or b.toLong()
            if (b != 0xFF) allOnes = false
        }
        return if (allOnes) EBML_UNKNOWN_SIZE else value
    }

    private fun readUnsignedBigEndian(raf: RandomAccessFile, byteCount: Int): Long {
        if (byteCount <= 0 || byteCount > 8) return -1L
        var value = 0L
        for (i in 0 until byteCount) {
            val b = raf.read()
            if (b < 0) return -1L
            value = (value shl 8) or b.toLong()
        }
        return value
    }

    private fun guessMimeType(name: String): String {
        return when (name.substringAfterLast('.', "").lowercase(Locale.US)) {
            "mp4", "m4v" -> "video/mp4"
            "mkv" -> "video/x-matroska"
            "avi" -> "video/x-msvideo"
            "mov" -> "video/quicktime"
            "wmv" -> "video/x-ms-wmv"
            "flv" -> "video/x-flv"
            "webm" -> "video/webm"
            "mpg", "mpeg" -> "video/mpeg"
            "ts", "m2ts" -> "video/mp2t"
            "3gp" -> "video/3gpp"
            else -> "video/*"
        }
    }

    private fun splitTitleAndYear(filename: String): Pair<String, Int?> {
        var rawBase = filename.substringBeforeLast('.', filename).trim()
        if (rawBase.isEmpty()) return filename to null

        // Strip trailing release group tags such as "-YIFY" or "-RARBG"
        rawBase = rawBase.replace(TRAILING_GROUP_REGEX, "")

        // Remove bracketed sections [1080p], [YTS.MX], etc.
        rawBase = rawBase.replace(Regex("""\[[^\]]*]"""), " ")

        // Strip parenthesized tags unless it's a 4-digit release year
        rawBase = rawBase.replace(Regex("""\(([^)]*)\)""")) { match ->
            val inner = match.groupValues[1].trim()
            if (YEAR_REGEX.matches(inner)) " $inner " else " "
        }

        // Normalize multi-part release tags (WEB-DL, Blu-Ray, H.265, AAC5.1, etc.)
        rawBase = rawBase.replace(MULTI_TAG_REGEX, " ")

        // Normalize spaced dashes ("Title - 2014 - 1080p", "Title - Part 2")
        var normalized = rawBase
            .replace(Regex("""\s*[-–—]+\s*"""), " ")
            .replace('.', ' ')
            .replace('_', ' ')

        // If the filename had no spaces originally and still uses dashes as separators, expand dashes
        if (!rawBase.contains(' ') && normalized.contains('-')) {
            normalized = normalized.replace('-', ' ')
        }

        normalized = normalized.replace(Regex("""\s+"""), " ").trim()
        val tokens = normalized.split(' ').filter { it.isNotBlank() }
        if (tokens.isEmpty()) return filename.substringBeforeLast('.', filename) to null

        val maxValidYear = Calendar.getInstance().get(Calendar.YEAR) + 1
        val preTagTokens = mutableListOf<String>()
        for (rawToken in tokens) {
            val token = rawToken.trim('(', ')', '-', '–', '—', ' ')
            if (token.isEmpty()) continue
            if (RELEASE_TAG_REGEX.matches(token)) break
            preTagTokens.add(token)
        }

        var yearIndex = -1
        var yearFound: Int? = null
        for (idx in preTagTokens.lastIndex downTo 1) {
            val candidate = preTagTokens[idx]
            if (YEAR_REGEX.matches(candidate)) {
                val parsed = candidate.toIntOrNull()
                if (parsed != null && parsed in 1900..maxValidYear) {
                    yearIndex = idx
                    yearFound = parsed
                    break
                }
            }
        }

        val kept = if (yearIndex > 0) {
            preTagTokens.subList(0, yearIndex)
        } else {
            preTagTokens
        }

        val cleanBase = if (kept.isNotEmpty()) {
            kept.joinToString(" ").trimEnd(' ', '-', '–', '—', ':')
        } else {
            filename.substringBeforeLast('.', filename)
        }
        return cleanBase to yearFound
    }

    private fun cleanMovieTitle(filename: String): String {
        val (title, year) = splitTitleAndYear(filename)
        return if (year != null) "$title ($year)" else title
    }

    private fun formatResolution(widthPx: Int, heightPx: Int): String? {
        if (widthPx <= 0 && heightPx <= 0) return null
        val h = maxOf(heightPx, 0)
        val w = maxOf(widthPx, 0)
        return when {
            h >= 2000 || w >= 3800 -> "4K"
            h >= 1000 || w >= 1900 -> "1080p"
            h >= 700 || w >= 1260 -> "720p"
            h >= 460 -> "480p"
            else -> "SD"
        }
    }

    private fun scanAndRefresh(preserveFocus: Boolean) {
        if (!hasReadPermission()) {
            requestPermissionsOrScan()
            return
        }
        forceTmdbRetry = true
        refreshButton.isEnabled = false
        refreshButton.alpha = 0.65f
        val hasUsbNow = discoverStorageSources().any { it.isRemovable }
        subtitle.text = if (hasUsbNow) "Scanning internal & USB…" else "Scanning /sdcard/Movies…"

        ioExecutor.execute {
            val files = collectAllVideoFilesOnDisk()
            if (files.isEmpty()) {
                mainHandler.post {
                    finishRefresh(preserveFocus)
                }
                return@execute
            }

            val remaining = AtomicInteger(files.size)
            val completed = AtomicBoolean(false)
            val finishOnce = {
                if (completed.compareAndSet(false, true)) {
                    mainHandler.post {
                        finishRefresh(preserveFocus)
                    }
                }
            }

            mainHandler.postDelayed({ finishOnce() }, SCAN_TIMEOUT_MS)

            val paths = files.map { it.absolutePath }.toTypedArray()
            MediaScannerConnection.scanFile(this, paths, null) { _, _ ->
                if (remaining.decrementAndGet() <= 0) {
                    finishOnce()
                }
            }
        }
    }

    private fun finishRefresh(preserveFocus: Boolean) {
        if (isFinishing || isDestroyed) return
        refreshButton.isEnabled = true
        refreshButton.alpha = 1f
        loadMoviesAsync(preserveFocus = preserveFocus, forceRebuild = true)
    }

    private fun loadMoviesAsync(preserveFocus: Boolean, forceRebuild: Boolean) {
        val generation = scanGeneration.incrementAndGet()
        ioExecutor.execute {
            val rawItems = queryMovies()
            val sortedItems = sortItems(rawItems)
            val storage = readStorageSnapshot(rawItems)
            mainHandler.post {
                if (isFinishing || isDestroyed || generation != scanGeneration.get()) return@post
                allItems = rawItems
                latestStorage = storage
                if (!forceRebuild && sortedItems == renderedItems && renderedRows.isNotEmpty()) {
                    updateStorageUi(storage)
                    updateSubtitle(sortedItems.size)
                    return@post
                }
                renderMovies(sortedItems, storage, generation, preserveFocus, focusHeader = false)
            }
        }
    }

    private fun queryMovies(): List<VideoItem> {
        val sources = discoverStorageSources()
        val itemsByCanonicalPath = LinkedHashMap<String, VideoItem>()

        val projection = mutableListOf(
            MediaStore.Video.Media._ID,
            MediaStore.Video.Media.DISPLAY_NAME,
            MediaStore.Video.Media.MIME_TYPE,
            MediaStore.Video.Media.DATA,
            MediaStore.Video.Media.SIZE,
            MediaStore.Video.Media.DATE_MODIFIED,
            MediaStore.Video.Media.DURATION,
            MediaStore.Video.Media.WIDTH,
            MediaStore.Video.Media.HEIGHT
        )
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            projection.add(MediaStore.Video.Media.RELATIVE_PATH)
        }

        for (source in sources) {
            val dir = source.moviesDir
            val moviesPrefix = dir.absolutePath.trimEnd('/') + "/"
            val collection: Uri = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && !source.volumeName.isNullOrBlank()) {
                try {
                    MediaStore.Video.Media.getContentUri(source.volumeName)
                } catch (_: Exception) {
                    MediaStore.Video.Media.EXTERNAL_CONTENT_URI
                }
            } else {
                MediaStore.Video.Media.EXTERNAL_CONTENT_URI
            }

            val selection: String
            val selectionArgs: Array<String>
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && !source.volumeName.isNullOrBlank()) {
                selection = "${MediaStore.Video.Media.RELATIVE_PATH} LIKE ?"
                selectionArgs = arrayOf("Movies/%")
            } else {
                @Suppress("DEPRECATION")
                selection = "${MediaStore.Video.Media.DATA} LIKE ?"
                selectionArgs = arrayOf("$moviesPrefix%")
            }

            try {
                contentResolver.query(
                    collection,
                    projection.toTypedArray(),
                    selection,
                    selectionArgs,
                    "${MediaStore.Video.Media.DISPLAY_NAME} COLLATE NOCASE ASC"
                )?.use { c ->
                    val idCol = c.getColumnIndexOrThrow(MediaStore.Video.Media._ID)
                    val nameCol = c.getColumnIndexOrThrow(MediaStore.Video.Media.DISPLAY_NAME)
                    val mimeCol = c.getColumnIndexOrThrow(MediaStore.Video.Media.MIME_TYPE)
                    val pathCol = c.getColumnIndex(MediaStore.Video.Media.DATA)
                    val sizeCol = c.getColumnIndex(MediaStore.Video.Media.SIZE)
                    val modCol = c.getColumnIndex(MediaStore.Video.Media.DATE_MODIFIED)
                    val durCol = c.getColumnIndex(MediaStore.Video.Media.DURATION)
                    val widthCol = c.getColumnIndex(MediaStore.Video.Media.WIDTH)
                    val heightCol = c.getColumnIndex(MediaStore.Video.Media.HEIGHT)

                    while (c.moveToNext()) {
                        val uri = ContentUris.withAppendedId(collection, c.getLong(idCol))
                        val name = c.getString(nameCol) ?: "Video"
                        val rawMime = c.getString(mimeCol)?.trim().orEmpty()
                        val mime = if (rawMime.isEmpty() || rawMime == "application/octet-stream" || !rawMime.startsWith("video/")) {
                            guessMimeType(name)
                        } else {
                            rawMime
                        }
                        val rawPath = if (pathCol >= 0) c.getString(pathCol) else null
                        val actualPath = rawPath ?: File(dir, name).absolutePath
                        val file = File(actualPath)
                        if (rawPath != null && !file.exists()) continue
                        if (file.exists() && file.name.startsWith(".")) continue
                        val key = canonicalKey(actualPath)
                        itemsByCanonicalPath[key] = VideoItem(
                            uri = uri,
                            name = name,
                            cleanTitle = cleanMovieTitle(name),
                            mime = mime,
                            path = actualPath,
                            sizeBytes = (if (sizeCol >= 0) c.getLong(sizeCol) else 0L).let {
                                if (it > 0L) it else file.length().coerceAtLeast(0L)
                            },
                            modifiedMs = maxOf(
                                (if (modCol >= 0) c.getLong(modCol) else 0L) * 1000L,
                                if (file.exists()) file.lastModified() else 0L
                            ),
                            durationMs = if (durCol >= 0) c.getLong(durCol).coerceAtLeast(0L) else 0L,
                            widthPx = if (widthCol >= 0) c.getInt(widthCol).coerceAtLeast(0) else 0,
                            heightPx = if (heightCol >= 0) c.getInt(heightCol).coerceAtLeast(0) else 0,
                            isRemovable = source.isRemovable,
                            volumeRoot = source.root.absolutePath,
                            sourceLabel = source.label
                        )
                    }
                }
            } catch (_: Exception) {
                // Fall through to direct disk scan below if MediaStore query fails for this volume.
            }

            for (file in collectVideoFilesOnDisk(dir)) {
                val key = canonicalKey(file.absolutePath)
                if (!itemsByCanonicalPath.containsKey(key)) {
                    itemsByCanonicalPath[key] = VideoItem(
                        uri = null,
                        name = file.name,
                        cleanTitle = cleanMovieTitle(file.name),
                        mime = guessMimeType(file.name),
                        path = file.absolutePath,
                        sizeBytes = file.length().coerceAtLeast(0L),
                        modifiedMs = file.lastModified(),
                        durationMs = 0L,
                        widthPx = 0,
                        heightPx = 0,
                        isRemovable = source.isRemovable,
                        volumeRoot = source.root.absolutePath,
                        sourceLabel = source.label
                    )
                }
            }
        }

        val result = itemsByCanonicalPath.values.toList()
        lastObservedSizes.clear()
        for (item in result) {
            lastObservedSizes[item.path] = item.sizeBytes
        }
        return result
    }

    private fun canonicalKey(path: String): String {
        return try {
            File(path).canonicalPath
        } catch (_: Exception) {
            File(path).absolutePath
        }
    }

    private fun readStorageSnapshot(items: List<VideoItem>): StorageSnapshot {
        val sources = discoverStorageSources()
        val internalMovieBytes = items.filter { !it.isRemovable }.sumOf { it.sizeBytes.coerceAtLeast(0L) }
        val usbMovieBytes = items.filter { it.isRemovable }.sumOf { it.sizeBytes.coerceAtLeast(0L) }
        val usbSources = sources.filter { it.isRemovable }
        val seenUsbRoots = HashSet<String>()
        var usbAvail = false
        var usbTotal = 0L
        var usbFree = 0L
        var usbDriveCount = 0
        var firstUsbRoot = ""
        for (usbSrc in usbSources) {
            val canon = canonicalKey(usbSrc.root.absolutePath)
            if (!seenUsbRoots.add(canon)) continue
            try {
                val uStats = StatFs(usbSrc.root.absolutePath)
                val t = uStats.totalBytes.coerceAtLeast(0L)
                if (t <= 0L) continue
                val f = uStats.availableBytes.coerceIn(0L, t)
                usbTotal += t
                usbFree += f
                if (firstUsbRoot.isEmpty()) firstUsbRoot = usbSrc.root.absolutePath
                usbDriveCount++
            } catch (_: Exception) {
                // Skip unreadable/unmounted removable volume.
            }
        }
        val usbUsed = (usbTotal - usbFree).coerceAtLeast(0L)
        val clampedUsbMovies = usbMovieBytes.coerceIn(0L, usbUsed)
        val usbOther = (usbUsed - clampedUsbMovies).coerceAtLeast(0L)
        val usbPct = if (usbTotal > 0L) {
            ((usbUsed.toDouble() / usbTotal.toDouble()) * 100.0).toInt().coerceIn(0, 100)
        } else 0
        usbAvail = usbTotal > 0L && usbDriveCount > 0
        val usbDisplayLabel = if (usbDriveCount > 1) "USB ($usbDriveCount)" else "USB"

        return try {
            val stats = StatFs(Environment.getExternalStorageDirectory().absolutePath)
            val total = stats.totalBytes.coerceAtLeast(0L)
            val free = stats.availableBytes.coerceIn(0L, total)
            val used = (total - free).coerceAtLeast(0L)
            val clampedMovieBytes = internalMovieBytes.coerceIn(0L, used)
            val otherBytes = (used - clampedMovieBytes).coerceAtLeast(0L)
            val usedPercent = if (total > 0L) {
                ((used.toDouble() / total.toDouble()) * 100.0).toInt().coerceIn(0, 100)
            } else 0
            StorageSnapshot(
                movieBytes = internalMovieBytes,
                totalBytes = total,
                usedBytes = used,
                otherBytes = otherBytes,
                freeBytes = free,
                usedPercent = usedPercent,
                available = true,
                usbAvailable = usbAvail,
                usbMovieBytes = usbMovieBytes,
                usbTotalBytes = usbTotal,
                usbUsedBytes = usbUsed,
                usbOtherBytes = usbOther,
                usbFreeBytes = usbFree,
                usbUsedPercent = usbPct,
                usbLabel = usbDisplayLabel,
                usbRoot = firstUsbRoot
            )
        } catch (_: Exception) {
            StorageSnapshot(
                movieBytes = internalMovieBytes,
                totalBytes = 0L,
                usedBytes = 0L,
                otherBytes = 0L,
                freeBytes = 0L,
                usedPercent = 0,
                available = false,
                usbAvailable = usbAvail,
                usbMovieBytes = usbMovieBytes,
                usbTotalBytes = usbTotal,
                usbUsedBytes = usbUsed,
                usbOtherBytes = usbOther,
                usbFreeBytes = usbFree,
                usbUsedPercent = usbPct,
                usbLabel = usbDisplayLabel,
                usbRoot = firstUsbRoot
            )
        }
    }

    private fun setSegmentWeight(view: View, weightValue: Float) {
        val lp = view.layoutParams as LinearLayout.LayoutParams
        lp.weight = weightValue
        view.layoutParams = lp
    }

    private fun updateStorageUi(storage: StorageSnapshot) {
        if (storage.available && storage.totalBytes > 0L) {
            val isCriticallyLow = storage.freeBytes < LOW_SPACE_BYTES || storage.usedPercent >= 90
            val isWarnLow = storage.freeBytes < WARN_SPACE_BYTES || storage.usedPercent >= 80
            val intPrefix = if (storage.usbAvailable) "Int · " else ""
            storageMoviesText.text = "${intPrefix}Movies ${formatBytes(storage.movieBytes)}"
            storageOtherText.text = "Other ${formatBytes(storage.otherBytes)}"
            val moviesAccent = if (isCriticallyLow) ACCENT_CRIMSON else ACCENT_GOLD
            storageFreeText.text = if (isCriticallyLow) {
                "Low · ${formatBytes(storage.freeBytes)} free"
            } else {
                "${formatBytes(storage.freeBytes)} free"
            }
            storageFreeText.setTextColor(
                when {
                    isCriticallyLow -> 0xFFFCA5A5.toInt()
                    isWarnLow -> 0xFFFCD34D.toInt()
                    else -> 0xFFE4E4E7.toInt()
                }
            )
            storageMoviesDot.background = dotDrawable(moviesAccent)
            storageMoviesText.setTextColor(
                if (isCriticallyLow) 0xFFFCA5A5.toInt() else 0xFFFDE68A.toInt()
            )
            storageMoviesSegment.setBackgroundColor(moviesAccent)
            val totalDouble = storage.totalBytes.toDouble()
            val movieW = ((storage.movieBytes.coerceIn(0L, storage.usedBytes) / totalDouble) * 1000.0).toFloat()
            val otherW = ((storage.otherBytes / totalDouble) * 1000.0).toFloat()
            val freeW = ((storage.freeBytes / totalDouble) * 1000.0).toFloat().coerceAtLeast(0f)
            setSegmentWeight(storageMoviesSegment, movieW)
            setSegmentWeight(storageOtherSegment, otherW)
            setSegmentWeight(storageFreeSegment, freeW)
        } else {
            storageMoviesText.text = "Movies ${formatBytes(storage.movieBytes)}"
            storageOtherText.text = ""
            storageFreeText.text = ""
            setSegmentWeight(storageMoviesSegment, 0f)
            setSegmentWeight(storageOtherSegment, 0f)
            setSegmentWeight(storageFreeSegment, 1f)
        }

        if (storage.usbAvailable && storage.usbTotalBytes > 0L) {
            storageUsbSection.visibility = View.VISIBLE
            val usbCrit = storage.usbFreeBytes < LOW_SPACE_BYTES || storage.usbUsedPercent >= 90
            val usbWarn = storage.usbFreeBytes < WARN_SPACE_BYTES || storage.usbUsedPercent >= 80
            val usbAccent = if (usbCrit) ACCENT_CRIMSON else ACCENT_GOLD
            storageUsbLabelText.text = storage.usbLabel.uppercase(Locale.US)
            storageUsbMoviesText.text = "Movies ${formatBytes(storage.usbMovieBytes)}"
            storageUsbOtherText.text = "Other ${formatBytes(storage.usbOtherBytes)}"
            storageUsbFreeText.text = if (usbCrit) {
                "Low · ${formatBytes(storage.usbFreeBytes)} free"
            } else {
                "${formatBytes(storage.usbFreeBytes)} free"
            }
            storageUsbFreeText.setTextColor(
                when {
                    usbCrit -> 0xFFFCA5A5.toInt()
                    usbWarn -> 0xFFFCD34D.toInt()
                    else -> 0xFFE4E4E7.toInt()
                }
            )
            storageUsbMoviesDot.background = dotDrawable(usbAccent)
            storageUsbMoviesText.setTextColor(if (usbCrit) 0xFFFCA5A5.toInt() else 0xFFFDE68A.toInt())
            storageUsbMoviesSegment.setBackgroundColor(usbAccent)
            val totalD = storage.usbTotalBytes.toDouble()
            setSegmentWeight(storageUsbMoviesSegment, ((storage.usbMovieBytes.coerceIn(0L, storage.usbUsedBytes) / totalD) * 1000.0).toFloat())
            setSegmentWeight(storageUsbOtherSegment, ((storage.usbOtherBytes / totalD) * 1000.0).toFloat())
            setSegmentWeight(storageUsbFreeSegment, ((storage.usbFreeBytes / totalD) * 1000.0).toFloat().coerceAtLeast(0f))
        } else {
            storageUsbSection.visibility = View.GONE
        }
    }

    private fun updateSubtitle(count: Int) {
        val hasUsb = latestStorage.usbAvailable
        subtitle.text = if (hasUsb) {
            when (count) {
                0 -> "Internal & USB  ·  Empty"
                1 -> "Internal & USB  ·  1 file"
                else -> "Internal & USB  ·  $count files"
            }
        } else {
            when (count) {
                0 -> "/sdcard/Movies  ·  Empty"
                1 -> "/sdcard/Movies  ·  1 file"
                else -> "/sdcard/Movies  ·  $count files"
            }
        }
    }

    private fun renderMovies(
        items: List<VideoItem>,
        storage: StorageSnapshot,
        generation: Int,
        preserveFocus: Boolean,
        focusHeader: Boolean = false
    ) {
        stopHoverPreview()
        clearFocusedEndTime()
        renderedItems = items
        val displayEntries = buildDisplayEntries(items)
        renderedDisplayEntries = displayEntries
        updateStorageUi(storage)
        updateSubtitle(items.size)
        shelvesContainer.removeAllViews()
        renderedShelves.clear()
        renderedRows.clear()

        if (displayEntries.isEmpty()) {
            selectedIndex = 0
            focusedRowPath = null
            heroSection.visibility = View.GONE
            emptyStateTitle.text = if (storage.usbAvailable) "No videos found" else "No videos in /sdcard/Movies"
            emptyStateSubtitle.text = if (storage.usbAvailable) {
                "Copy video files into Movies (internal or USB) and press Refresh."
            } else {
                "Copy video files into the Movies folder and press Refresh."
            }
            emptyStateView.visibility = View.VISIBLE
            shelvesScroll.visibility = View.INVISIBLE
            scheduleAmbientColor(0)
            scheduleBackdropFor(null, 0L)
            refreshButton.nextFocusDownId = View.NO_ID
            refreshButton.requestFocus()
            return
        }

        heroSection.visibility = View.VISIBLE
        emptyStateView.visibility = View.GONE
        shelvesScroll.visibility = View.VISIBLE

        val retryTmdb = forceTmdbRetry
        forceTmdbRetry = false

        val groupedByCategory = displayEntries.groupBy { it.category }
        val nonEmptyCategories = listOf(ShelfCategory.MOVIES, ShelfCategory.TV, ShelfCategory.OTHER)
            .filter { !groupedByCategory[it].isNullOrEmpty() }

        var globalIndex = 0
        nonEmptyCategories.forEachIndexed { shelfIdx, category ->
            val entriesInShelf = groupedByCategory[category].orEmpty()
            val prevCat = nonEmptyCategories.getOrNull(shelfIdx - 1)
            val nextCat = nonEmptyCategories.getOrNull(shelfIdx + 1)

            val shelfBlock = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                clipChildren = true
                clipToPadding = true
                setPadding(0, if (shelfIdx == 0) dp(4) else dp(8), 0, dp(4))
            }

            val headerRow = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(40), dp(2), dp(40), dp(4))
            }
            val fileCountInShelf = entriesInShelf.sumOf { it.items.size }
            val labelText = TextView(this).apply {
                text = if (category == ShelfCategory.TV && fileCountInShelf != entriesInShelf.size) {
                    "${category.title}   ·   ${entriesInShelf.size} shows ($fileCountInShelf eps)"
                } else {
                    "${category.title}   ·   ${entriesInShelf.size}"
                }
                textSize = 13f
                typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
                setTextColor(0xFFA1A1AA.toInt())
                setShadowLayer(6f, 0f, 1f, 0xCC000000.toInt())
            }
            val hintParts = mutableListOf<String>()
            if (prevCat != null) hintParts.add("↑ ${prevCat.title}")
            if (nextCat != null) hintParts.add("↓ ${nextCat.title}")
            val hintText = TextView(this).apply {
                text = hintParts.joinToString("   ")
                textSize = 11f
                typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                setTextColor(0x88E4E4E7.toInt())
                setShadowLayer(4f, 0f, 1f, 0xAA000000.toInt())
            }
            headerRow.addView(labelText, LinearLayout.LayoutParams(0, -2, 1f))
            headerRow.addView(hintText, LinearLayout.LayoutParams(-2, -2))
            shelfBlock.addView(headerRow, LinearLayout.LayoutParams(-1, dp(26)))

            val rowList = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(40), dp(14), dp(40), dp(14))
                clipChildren = false
                clipToPadding = false
            }
            val rowScroll = HorizontalScrollView(this).apply {
                isHorizontalScrollBarEnabled = false
                overScrollMode = View.OVER_SCROLL_NEVER
                setBackgroundColor(Color.TRANSPARENT)
                clipChildren = true
                clipToPadding = true
                addView(rowList)
            }
            shelfBlock.addView(rowScroll, LinearLayout.LayoutParams(-1, dp(212)))

            val shelfRef = ShelfRef(
                category = category,
                container = shelfBlock,
                headerLabel = labelText,
                hintLabel = hintText,
                rowScroll = rowScroll,
                rowList = rowList
            )

            entriesInShelf.forEachIndexed { localIdx, displayEntry ->
                val ref = createPosterCard(displayEntry, globalIndex, generation, retryTmdb)
                globalIndex++
                renderedRows.add(ref)
                shelfRef.cardRefs.add(ref)
                val lp = LinearLayout.LayoutParams(
                    ref.cardView.layoutParams.width,
                    dp(180)
                ).apply {
                    if (localIdx < entriesInShelf.lastIndex) rightMargin = dp(14)
                }
                rowList.addView(ref.cardView, lp)
            }

            renderedShelves.add(shelfRef)
            shelvesContainer.addView(shelfBlock, LinearLayout.LayoutParams(-1, -2))
        }

        val targetKey = if (preserveFocus) lastFocusedPath else null
        val matchIndex = if (targetKey != null) {
            displayEntries.indexOfFirst { de ->
                de.groupKey == targetKey || de.items.any { it.path == targetKey }
            }
        } else -1
        selectedIndex = if (matchIndex >= 0) matchIndex else 0
        selectItem(selectedIndex, forceBackdrop = true)
        rebuildRowFocusChain()

        if (focusHeader) {
            refreshButton.post {
                if (!isFinishing && !isDestroyed) refreshButton.requestFocus()
            }
            return
        }

        val focusView = renderedRows[selectedIndex].cardView
        focusView.post {
            if (!isFinishing && !isDestroyed) {
                focusView.requestFocus()
                ensureVisibleWithMargin(focusView)
            }
        }
    }

    private fun buildTypographicMeta(item: VideoItem, widthPx: Int, heightPx: Int): String {
        val parts = mutableListOf(formatBytes(item.sizeBytes))
        val resLabel = formatResolution(widthPx, heightPx)
        if (resLabel != null) parts.add(resLabel)
        val ext = item.name.substringAfterLast('.', "").uppercase(Locale.US)
        if (ext.isNotEmpty() && ext != item.name.uppercase(Locale.US)) parts.add(ext)
        return parts.joinToString("   ·   ")
    }

    private fun formatRelativeDate(modifiedMs: Long): String {
        if (modifiedMs <= 0L) return ""
        val now = Calendar.getInstance()
        val then = Calendar.getInstance().apply { timeInMillis = modifiedMs }
        val startOfNow = Calendar.getInstance().apply {
            set(now.get(Calendar.YEAR), now.get(Calendar.MONTH), now.get(Calendar.DAY_OF_MONTH), 0, 0, 0)
            set(Calendar.MILLISECOND, 0)
        }.timeInMillis
        val startOfThen = Calendar.getInstance().apply {
            set(then.get(Calendar.YEAR), then.get(Calendar.MONTH), then.get(Calendar.DAY_OF_MONTH), 0, 0, 0)
            set(Calendar.MILLISECOND, 0)
        }.timeInMillis
        val diffDays = TimeUnit.MILLISECONDS.toDays(startOfNow - startOfThen)
        return when {
            diffDays <= 0L -> "Today"
            diffDays == 1L -> "Yesterday"
            diffDays < 7L -> "${diffDays}d ago"
            diffDays < 30L -> "${diffDays / 7L}w ago"
            now.get(Calendar.YEAR) == then.get(Calendar.YEAR) -> {
                SimpleDateFormat("MMM d", Locale.US).format(Date(modifiedMs))
            }
            else -> {
                SimpleDateFormat("MMM d, yyyy", Locale.US).format(Date(modifiedMs))
            }
        }
    }

    private fun selectItem(index: Int, forceBackdrop: Boolean = false) {
        val ref = renderedRows.getOrNull(index) ?: return
        selectedIndex = index
        val displayEntry = ref.displayEntry
        val activeShelf = renderedShelves.firstOrNull { sr -> sr.cardRefs.any { it === ref } }
        if (activeShelf != null) {
            val localIdx = activeShelf.cardRefs.indexOf(ref)
            if (localIdx >= 0) lastSelectedInShelf[activeShelf.category] = localIdx
        }
        for (sr in renderedShelves) {
            val isActive = sr === activeShelf
            sr.headerLabel.setTextColor(if (isActive) 0xFFFDE68A.toInt() else 0xFFA1A1AA.toInt())
        }
        val item = displayEntry.primaryItem
        lastFocusedPath = item.path
        focusedRowPath = item.path
        updateHeroFor(displayEntry)
        val meta = videoMetaCache[cacheKey(item)]
        val dur = if (item.durationMs > 0L) item.durationMs else meta?.durationMs ?: 0L
        scheduleBackdropFor(item, dur, force = forceBackdrop)
        val ambient = meta?.ambientColor ?: 0
        if (ambient != 0) {
            scheduleAmbientColor(ambient)
        } else {
            scheduleAmbientColor(0)
        }
        if (displayEntry.isGroupedShow) {
            clearFocusedEndTime()
        } else {
            setFocusedEndTime(item.path, heroEndsAt, dur)
        }
        updatePosterSelectionBorders()
        rebuildRowFocusChain()
    }

    private fun updateHeroFor(displayEntry: DisplayEntry) {
        val item = displayEntry.primaryItem
        val meta = videoMetaCache[cacheKey(item)]
        val dur = if (item.durationMs > 0L) item.durationMs else meta?.durationMs ?: 0L
        val wPx = if (item.widthPx > 0) item.widthPx else meta?.widthPx ?: 0
        val hPx = if (item.heightPx > 0) item.heightPx else meta?.heightPx ?: 0
        val entry = lookupTmdbEntry(item, dur)
        val isMatched = entry != null && entry.matched

        heroTitle.text = if (displayEntry.isGroupedShow && displayEntry.showName.isNotEmpty()) {
            displayEntry.showName
        } else if (isMatched && entry!!.displayTitle.isNotEmpty()) {
            entry.displayTitle
        } else {
            item.cleanTitle
        }

        val (rawSubText, subIsEpisode) = subtitleTextFor(item, entry)
        val isResuming = displayEntry.isGroupedShow && lastPlayedForShow(displayEntry.tmdbId) == item.path
        val subText = if (isResuming && rawSubText.isNotEmpty()) {
            "Last played  ·  $rawSubText"
        } else {
            rawSubText
        }
        if (subText.isNotEmpty()) {
            heroSubtitle.text = subText
            heroSubtitle.setTextColor(if (subIsEpisode) 0xFFFDE68A.toInt() else 0xFFA1A1AA.toInt())
            heroSubtitle.ellipsize = if (subIsEpisode) TextUtils.TruncateAt.END else TextUtils.TruncateAt.MIDDLE
            heroSubtitle.visibility = View.VISIBLE
        } else {
            heroSubtitle.visibility = View.GONE
        }

        if (displayEntry.isGroupedShow) {
            val totalBytes = displayEntry.items.sumOf { it.sizeBytes }
            val metaParts = mutableListOf(formatBytes(totalBytes), "${displayEntry.items.size} episodes")
            val resLabel = formatResolution(wPx, hPx)
            if (resLabel != null) metaParts.add(resLabel)
            heroMetaText.text = metaParts.joinToString("   ·   ")
        } else {
            heroMetaText.text = buildTypographicMeta(item, wPx, hPx)
        }
        heroSubBadge.visibility = if (!displayEntry.isGroupedShow && meta?.hasSubtitles == true) View.VISIBLE else View.GONE
        val cue = formatTmdbCue(entry)
        if (cue.isNotEmpty()) {
            heroTmdbBadge.text = cue
            heroTmdbBadge.visibility = View.VISIBLE
        } else {
            heroTmdbBadge.visibility = View.GONE
        }

        val overview = if (isMatched) entry!!.overview.trim() else ""
        if (overview.isNotEmpty()) {
            heroOverview.text = overview
            heroOverview.visibility = View.VISIBLE
        } else {
            heroOverview.visibility = View.GONE
        }

        heroInfoBtn.visibility = if (isMatched) View.VISIBLE else View.GONE
        heroEpisodesBtn.visibility = if (displayEntry.isGroupedShow) View.VISIBLE else View.GONE
        heroDeleteBtn.visibility = if (displayEntry.isGroupedShow) View.GONE else View.VISIBLE
    }

    private fun rebuildRowFocusChain() {
        if (renderedRows.isEmpty()) {
            refreshButton.nextFocusDownId = View.NO_ID
            return
        }
        val activeCard = renderedRows.getOrNull(selectedIndex)?.cardView ?: renderedRows.first().cardView
        val hasInfo = heroInfoBtn.visibility == View.VISIBLE
        val trailingBtn = if (heroEpisodesBtn.visibility == View.VISIBLE) heroEpisodesBtn else heroDeleteBtn

        refreshButton.nextFocusDownId = heroPlayBtn.id

        heroPlayBtn.nextFocusLeftId = heroPlayBtn.id
        heroPlayBtn.nextFocusRightId = if (hasInfo) heroInfoBtn.id else trailingBtn.id
        heroPlayBtn.nextFocusUpId = refreshButton.id
        heroPlayBtn.nextFocusDownId = activeCard.id

        if (hasInfo) {
            heroInfoBtn.nextFocusLeftId = heroPlayBtn.id
            heroInfoBtn.nextFocusRightId = trailingBtn.id
            heroInfoBtn.nextFocusUpId = refreshButton.id
            heroInfoBtn.nextFocusDownId = activeCard.id
        }

        trailingBtn.nextFocusLeftId = if (hasInfo) heroInfoBtn.id else heroPlayBtn.id
        trailingBtn.nextFocusRightId = trailingBtn.id
        trailingBtn.nextFocusUpId = refreshButton.id
        trailingBtn.nextFocusDownId = activeCard.id

        for (sIdx in renderedShelves.indices) {
            val shelf = renderedShelves[sIdx]
            val cards = shelf.cardRefs
            if (cards.isEmpty()) continue
            val prevShelf = renderedShelves.getOrNull(sIdx - 1)
            val nextShelf = renderedShelves.getOrNull(sIdx + 1)
            val prevTargetId = prevShelf?.let { ps ->
                val remembered = (lastSelectedInShelf[ps.category] ?: 0).coerceIn(0, ps.cardRefs.lastIndex)
                ps.cardRefs[remembered].cardView.id
            } ?: heroPlayBtn.id
            val nextTargetId = nextShelf?.let { ns ->
                val remembered = (lastSelectedInShelf[ns.category] ?: 0).coerceIn(0, ns.cardRefs.lastIndex)
                ns.cardRefs[remembered].cardView.id
            }
            for (i in cards.indices) {
                val card = cards[i].cardView
                card.nextFocusUpId = prevTargetId
                card.nextFocusDownId = nextTargetId ?: card.id
                card.nextFocusLeftId = if (i == 0) card.id else cards[i - 1].cardView.id
                card.nextFocusRightId = if (i == cards.lastIndex) card.id else cards[i + 1].cardView.id
            }
        }
    }

    private fun formatTmdbCue(entry: TmdbMetadataStore.TmdbEntry?): String {
        if (entry == null || !entry.matched) return ""
        return if (entry.voteAverage > 0.0) {
            String.format(Locale.US, "★ %.1f", entry.voteAverage)
        } else {
            "TMDB"
        }
    }

    private fun subtitleTextFor(item: VideoItem, entry: TmdbMetadataStore.TmdbEntry?): Pair<String, Boolean> {
        return if (entry != null && entry.matched && entry.mediaType == "tv") {
            val epLabel = TmdbMetadataStore.formatEpisodeLabel(entry.seasonNumber, entry.episodeNumber, entry.episodeTitle, entry.endEpisode)
            epLabel to true
        } else if (entry != null && entry.matched) {
            "" to false
        } else {
            item.name to false
        }
    }

    private fun formatRuntimeLabel(runtimeMinutes: Int, fallbackDurationMs: Long): String {
        val mins = if (runtimeMinutes > 0) runtimeMinutes else (fallbackDurationMs / 60_000L).toInt()
        if (mins <= 0) return ""
        val h = mins / 60
        val m = mins % 60
        return when {
            h > 0 && m > 0 -> "${h}h ${m}m"
            h > 0 -> "${h}h"
            else -> "${m}m"
        }
    }

    private fun updateCardBadge(ref: PosterCardRef, durationMs: Long) {
        val displayEntry = ref.displayEntry
        if (displayEntry.isGroupedShow) {
            ref.badgeLabel.text = "${displayEntry.items.size} eps"
            ref.badgeLabel.setTextColor(0xFFFDE68A.toInt())
            ref.badgeLabel.visibility = View.VISIBLE
            return
        }
        val tmdb = lookupTmdbEntry(ref.item, durationMs)
        if (tmdb != null && tmdb.matched && tmdb.mediaType == "tv" && tmdb.seasonNumber > 0 && tmdb.episodeNumber > 0) {
            ref.badgeLabel.text = if (tmdb.endEpisode > tmdb.episodeNumber) "S${tmdb.seasonNumber} E${tmdb.episodeNumber}–${tmdb.endEpisode}" else "S${tmdb.seasonNumber} E${tmdb.episodeNumber}"
            ref.badgeLabel.setTextColor(0xFFFDE68A.toInt())
            ref.badgeLabel.visibility = View.VISIBLE
            return
        }
        val durStr = formatDuration(durationMs)
        if (durStr.isNotEmpty()) {
            ref.badgeLabel.text = durStr
            ref.badgeLabel.setTextColor(0xFFF4F4F5.toInt())
            ref.badgeLabel.visibility = View.VISIBLE
        } else {
            ref.badgeLabel.visibility = View.GONE
        }
    }

    private fun createPosterCard(
        displayEntry: DisplayEntry,
        index: Int,
        generation: Int,
        forceTmdb: Boolean
    ): PosterCardRef {
        val item = displayEntry.primaryItem
        val cachedMeta = videoMetaCache[cacheKey(item)]
        val effectiveDuration = if (item.durationMs > 0L) item.durationMs else cachedMeta?.durationMs ?: 0L
        val cachedTmdb = lookupTmdbEntry(item, effectiveDuration)
        val hasPosterMode = cachedTmdb != null && cachedTmdb.matched && cachedTmdb.posterFile.isNotEmpty()
        val isGrouped = displayEntry.isGroupedShow
        val frontWidth = if (hasPosterMode) dp(120) else dp(208)
        val outerWidth = if (isGrouped) frontWidth + dp(8) else frontWidth

        val card = FrameLayout(this).apply {
            id = View.generateViewId()
            layoutParams = LinearLayout.LayoutParams(outerWidth, dp(180))
            isFocusable = true
            isFocusableInTouchMode = true
            clipChildren = false
            clipToPadding = false
        }

        // Subtle Netflix-style peeking cards behind a stacked TV show poster.
        val stackBack2 = View(this).apply {
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(10).toFloat()
                setColor(0xFF1E1E26.toInt())
                setStroke(dp(1), 0x33FFFFFF)
            }
            alpha = 0.7f
            visibility = if (isGrouped && displayEntry.items.size >= 3) View.VISIBLE else View.GONE
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        val stackBack1 = View(this).apply {
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(10).toFloat()
                setColor(0xFF24242E.toInt())
                setStroke(dp(1), 0x44FFFFFF)
            }
            alpha = 0.88f
            visibility = if (isGrouped) View.VISIBLE else View.GONE
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        card.addView(
            stackBack2,
            FrameLayout.LayoutParams(frontWidth, dp(164), Gravity.BOTTOM or Gravity.START).apply {
                leftMargin = dp(8)
                bottomMargin = dp(10)
            }
        )
        card.addView(
            stackBack1,
            FrameLayout.LayoutParams(frontWidth, dp(172), Gravity.BOTTOM or Gravity.START).apply {
                leftMargin = dp(4)
                bottomMargin = dp(5)
            }
        )

        val frontWrap = FrameLayout(this).apply {
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(10).toFloat()
                setColor(0xD9141418.toInt())
            }
            outlineProvider = object : ViewOutlineProvider() {
                override fun getOutline(view: View, outline: Outline) {
                    outline.setRoundRect(0, 0, view.width, view.height, dp(10).toFloat())
                }
            }
            clipToOutline = true
        }

        val inner = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }

        val artWrap = FrameLayout(this).apply {
            setBackgroundColor(0xFF18181C.toInt())
        }
        val thumb = ImageView(this).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            contentDescription = if (isGrouped) {
                "Artwork for ${displayEntry.showName}, ${displayEntry.items.size} episodes"
            } else {
                "Artwork for ${item.cleanTitle}"
            }
        }
        val previewThumb = ImageView(this).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            alpha = 0f
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        val badgeLabel = TextView(this).apply {
            textSize = 10.5f
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            setTextColor(0xFFF4F4F5.toInt())
            setPadding(dp(6), dp(2), dp(6), dp(2))
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(4).toFloat()
                setColor(0xDC09090B.toInt())
            }
            visibility = View.GONE
        }
        artWrap.addView(thumb, FrameLayout.LayoutParams(-1, -1))
        artWrap.addView(previewThumb, FrameLayout.LayoutParams(-1, -1))
        artWrap.addView(
            badgeLabel,
            FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM or Gravity.END).apply {
                setMargins(0, 0, dp(7), dp(7))
            }
        )

        val fallbackFooter = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(11), dp(8), dp(11), dp(9))
            visibility = if (hasPosterMode) View.GONE else View.VISIBLE
        }
        val fallbackTitle = TextView(this).apply {
            text = if (isGrouped) displayEntry.showName else item.cleanTitle
            textSize = 13f
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setTextColor(0xFFFAFAFA.toInt())
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
            setLineSpacing(dp(1).toFloat(), 1f)
        }
        fallbackFooter.addView(fallbackTitle)

        if (hasPosterMode) {
            inner.addView(artWrap, LinearLayout.LayoutParams(-1, -1))
        } else {
            inner.addView(artWrap, LinearLayout.LayoutParams(-1, dp(117)))
            inner.addView(fallbackFooter, LinearLayout.LayoutParams(-1, 0, 1f))
        }
        frontWrap.addView(inner, FrameLayout.LayoutParams(-1, -1))

        val progressBarTrack = FrameLayout(this).apply {
            setBackgroundColor(0x9909090B.toInt())
            visibility = View.GONE
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        val progressBarFill = View(this).apply {
            setBackgroundColor(ACCENT_GOLD)
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        progressBarTrack.addView(progressBarFill, FrameLayout.LayoutParams(0, -1, Gravity.START))
        frontWrap.addView(progressBarTrack, FrameLayout.LayoutParams(-1, dp(3), Gravity.BOTTOM))

        val borderView = View(this).apply {
            background = thumbBorderDrawable(focused = false)
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        frontWrap.addView(borderView, FrameLayout.LayoutParams(-1, -1))
        card.addView(frontWrap, FrameLayout.LayoutParams(frontWidth, dp(180), Gravity.BOTTOM or Gravity.START))

        val ref = PosterCardRef(
            displayEntry = displayEntry,
            item = item,
            cardView = card,
            frontWrap = frontWrap,
            artWrap = artWrap,
            stackBack1 = stackBack1,
            stackBack2 = stackBack2,
            thumb = thumb,
            previewThumb = previewThumb,
            borderView = borderView,
            badgeLabel = badgeLabel,
            progressBarTrack = progressBarTrack,
            progressBarFill = progressBarFill,
            fallbackFooter = fallbackFooter,
            fallbackTitle = fallbackTitle
        )
        updateCardBadge(ref, effectiveDuration)
        updateCardProgressBar(ref, effectiveDuration)

        card.setOnClickListener {
            if (displayEntry.isGroupedShow) {
                showEpisodesDialog(displayEntry)
            } else {
                requestPlayItem(displayEntry.primaryItem)
            }
        }
        card.setOnFocusChangeListener { v, focused ->
            borderView.background = thumbBorderDrawable(focused = focused, selected = index == selectedIndex)
            animateFocus(v, focused, targetScale = 1.07f, focusedElevationDp = 12)
            if (focused) {
                selectItem(index)
                ensureVisibleWithMargin(card)
                val metaNow = videoMetaCache[cacheKey(item)]
                val durNow = if (item.durationMs > 0L) item.durationMs else metaNow?.durationMs ?: 0L
                if (!isTmdbMatched(item, durNow)) {
                    scheduleHoverPreview(item, thumb, previewThumb, durNow)
                } else {
                    stopHoverPreview()
                }
            } else {
                if (activePreviewThumb === previewThumb) stopHoverPreview()
            }
        }

        loadThumbnailAndMetaAsync(ref, generation, forceTmdb)
        return ref
    }

    private fun applyPosterModeToCard(ref: PosterCardRef, bitmap: Bitmap) {
        val inner = ref.artWrap.parent as? LinearLayout ?: return
        val wasPoster = ref.fallbackFooter.visibility == View.GONE
        if (!wasPoster) {
            val frontW = dp(120)
            val outerW = if (ref.displayEntry.isGroupedShow) frontW + dp(8) else frontW
            ref.fallbackFooter.visibility = View.GONE
            ref.artWrap.layoutParams = LinearLayout.LayoutParams(-1, -1)
            val frontLp = ref.frontWrap.layoutParams as? FrameLayout.LayoutParams
            if (frontLp != null && frontLp.width != frontW) {
                frontLp.width = frontW
                ref.frontWrap.layoutParams = frontLp
            }
            val b1Lp = ref.stackBack1.layoutParams as? FrameLayout.LayoutParams
            if (b1Lp != null && b1Lp.width != frontW) {
                b1Lp.width = frontW
                ref.stackBack1.layoutParams = b1Lp
            }
            val b2Lp = ref.stackBack2.layoutParams as? FrameLayout.LayoutParams
            if (b2Lp != null && b2Lp.width != frontW) {
                b2Lp.width = frontW
                ref.stackBack2.layoutParams = b2Lp
            }
            val lp = ref.cardView.layoutParams as? LinearLayout.LayoutParams
            if (lp != null && lp.width != outerW) {
                lp.width = outerW
                ref.cardView.layoutParams = lp
            }
            inner.requestLayout()
            if (ref.cardView.hasFocus()) {
                ensureVisibleWithMargin(ref.cardView)
            }
        }
        if (activePreviewThumb === ref.previewThumb) {
            activeBaseBitmap = bitmap
            stopHoverPreview()
        }
        if (ref.thumb.tag != TAG_TMDB_ART) {
            ref.thumb.tag = TAG_TMDB_ART
            ref.thumb.animate().cancel()
            ref.thumb.alpha = 0.25f
            ref.thumb.setImageBitmap(bitmap)
            ref.thumb.animate().alpha(1f).setDuration(220L).start()
        } else {
            ref.thumb.setImageBitmap(bitmap)
            ref.thumb.alpha = 1f
        }
    }

    private fun cacheKey(item: VideoItem): String = "${item.path}:${item.sizeBytes}:${item.modifiedMs}"

    private fun loadVideoThumbnail(item: VideoItem, targetW: Int, targetH: Int): Bitmap? {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && item.uri != null) {
            try {
                val bm = contentResolver.loadThumbnail(item.uri, Size(targetW, targetH), null)
                return scaleDownIfLarge(bm, targetW, targetH)
            } catch (_: Exception) {
            }
        }
        try {
            val bm = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                ThumbnailUtils.createVideoThumbnail(File(item.path), Size(targetW, targetH), null)
            } else {
                @Suppress("DEPRECATION")
                ThumbnailUtils.createVideoThumbnail(item.path, MediaStore.Video.Thumbnails.MINI_KIND)
            }
            if (bm != null) return scaleDownIfLarge(bm, targetW, targetH)
        } catch (_: Exception) {
        }
        return null
    }

    private fun setRetrieverSource(retriever: MediaMetadataRetriever, item: VideoItem) {
        if (item.uri != null) {
            try {
                retriever.setDataSource(this, item.uri)
                return
            } catch (_: Exception) {
            }
        }
        retriever.setDataSource(item.path)
    }

    private fun detectSubtitles(item: VideoItem): Boolean {
        val videoFile = File(item.path)
        val parent = videoFile.parentFile
        if (parent != null && parent.exists() && parent.isDirectory) {
            val baseName = videoFile.nameWithoutExtension.lowercase(Locale.US)
            if (hasMatchingSidecarSubtitle(parent, baseName)) return true
            for (subDirName in listOf("Subs", "subs", "Subtitles", "subtitles")) {
                val subDir = File(parent, subDirName)
                if (subDir.exists() && subDir.isDirectory && hasMatchingSidecarSubtitle(subDir, baseName)) {
                    return true
                }
            }
        }
        return hasEmbeddedSubtitles(item.path)
    }

    private fun hasMatchingSidecarSubtitle(dir: File, videoBaseLower: String): Boolean {
        val entries = try {
            dir.listFiles()
        } catch (_: Exception) {
            null
        } ?: return false
        for (f in entries) {
            if (!f.isFile || f.name.startsWith(".")) continue
            val ext = f.extension.lowercase(Locale.US)
            if (ext !in SUBTITLE_EXTENSIONS) continue
            val subBase = f.nameWithoutExtension.lowercase(Locale.US)
            if (subBase == videoBaseLower ||
                subBase.startsWith("$videoBaseLower.") ||
                subBase.startsWith("${videoBaseLower}_") ||
                subBase.startsWith("${videoBaseLower}-")
            ) {
                return true
            }
        }
        return false
    }


    private fun loadThumbnailAndMetaAsync(
        ref: PosterCardRef,
        generation: Int,
        forceTmdb: Boolean
    ) {
        val item = ref.item
        val key = cacheKey(item)
        val cachedBitmap = thumbnailCache.get(key)
        val cachedMeta = videoMetaCache[key]
        val knownDuration = if (item.durationMs > 0L) item.durationMs else cachedMeta?.durationMs ?: 0L
        val cachedTmdb = lookupTmdbEntry(item, knownDuration)
        val posterKey = if (cachedTmdb != null && cachedTmdb.matched) {
            cachedTmdb.posterFile.ifEmpty { cachedTmdb.artworkFile }
        } else {
            ""
        }
        val cachedPoster = if (posterKey.isNotEmpty()) {
            tmdbArtCache.get(posterKey)?.takeIf { !it.isRecycled }
        } else {
            null
        }
        val subtitlesAlreadyChecked = cachedMeta?.subtitlesChecked == true
        val ambientAlreadyExtracted = (cachedMeta?.ambientColor ?: 0) != 0
        val hasCompleteMeta = (item.durationMs > 0L || (cachedMeta?.durationMs ?: 0L) > 0L) &&
            ((item.widthPx > 0 && item.heightPx > 0) || ((cachedMeta?.widthPx ?: 0) > 0 && (cachedMeta?.heightPx ?: 0) > 0)) &&
            subtitlesAlreadyChecked &&
            ambientAlreadyExtracted

        if (cachedPoster != null) {
            applyPosterModeToCard(ref, cachedPoster)
        } else if (cachedBitmap != null && !cachedBitmap.isRecycled) {
            ref.thumb.tag = null
            ref.thumb.setImageBitmap(cachedBitmap)
            ref.thumb.alpha = 1f
        }

        if (hasCompleteMeta && (cachedPoster != null || (cachedBitmap != null && !cachedBitmap.isRecycled))) {
            maybeResolveTmdbAsync(ref, knownDuration, generation, forceTmdb)
            return
        }

        val targetW = dp(376)
        val targetH = dp(212)
        thumbnailExecutor.execute {
            if (generation != scanGeneration.get() || isFinishing || isDestroyed) return@execute

            var bitmap = if (cachedBitmap != null && !cachedBitmap.isRecycled) cachedBitmap else null
            if (bitmap == null && cachedTmdb?.matched != true) {
                bitmap = loadVideoThumbnail(item, targetW, targetH)
                if (bitmap != null) thumbnailCache.put(key, bitmap)
            }

            var durationMs = knownDuration
            var widthPx = if (item.widthPx > 0) item.widthPx else cachedMeta?.widthPx ?: 0
            var heightPx = if (item.heightPx > 0) item.heightPx else cachedMeta?.heightPx ?: 0
            var hasSubtitles = cachedMeta?.hasSubtitles ?: false
            var subtitlesChecked = subtitlesAlreadyChecked
            var ambientColor = cachedMeta?.ambientColor ?: 0

            val needsRetriever = durationMs <= 0L || widthPx <= 0 || heightPx <= 0 || (bitmap == null && cachedTmdb?.matched != true)
            if (needsRetriever) {
                val retriever = MediaMetadataRetriever()
                try {
                    setRetrieverSource(retriever, item)
                    if (durationMs <= 0L) {
                        durationMs = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)
                            ?.toLongOrNull() ?: 0L
                    }
                    if (widthPx <= 0 || heightPx <= 0) {
                        widthPx = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)
                            ?.toIntOrNull() ?: 0
                        heightPx = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)
                            ?.toIntOrNull() ?: 0
                        val rotation = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)
                            ?.toIntOrNull() ?: 0
                        if (rotation == 90 || rotation == 270) {
                            val swap = widthPx
                            widthPx = heightPx
                            heightPx = swap
                        }
                    }
                    if (bitmap == null && cachedTmdb?.matched != true) {
                        val frame = if (durationMs > 5000L) {
                            val probeUs = (durationMs * 100L).coerceIn(1_500_000L, 15_000_000L)
                            retriever.getFrameAtTime(probeUs, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                                ?: retriever.getFrameAtTime(2_000_000L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                                ?: retriever.frameAtTime
                        } else {
                            retriever.frameAtTime
                        }
                        if (frame != null) {
                            bitmap = scaleDownIfLarge(frame, targetW, targetH)
                            if (bitmap != null) thumbnailCache.put(key, bitmap)
                        }
                    }
                } catch (_: Exception) {
                } finally {
                    try {
                        retriever.release()
                    } catch (_: Exception) {
                    }
                }
            }

            if (!subtitlesChecked) {
                hasSubtitles = detectSubtitles(item)
                subtitlesChecked = true
            }
            if (ambientColor == 0 && bitmap != null && !bitmap.isRecycled) {
                ambientColor = extractAmbientColor(bitmap)
            }

            val updatedMeta = VideoMeta(durationMs, widthPx, heightPx, hasSubtitles, subtitlesChecked, ambientColor)
            videoMetaCache[key] = updatedMeta

            val finalBitmap = bitmap
            val finalDuration = durationMs
            val finalAmbient = ambientColor

            mainHandler.post {
                if (generation != scanGeneration.get() || isFinishing || isDestroyed || ref.thumb.parent == null) {
                    return@post
                }
                if (finalBitmap != null && !finalBitmap.isRecycled && ref.thumb.tag != TAG_TMDB_ART) {
                    val wasEmpty = ref.thumb.drawable == null
                    ref.thumb.setImageBitmap(finalBitmap)
                    if (wasEmpty) {
                        ref.thumb.alpha = 0f
                        ref.thumb.animate().alpha(1f).setDuration(220L).start()
                    } else {
                        ref.thumb.alpha = 1f
                    }
                }
                updateCardBadge(ref, finalDuration)
                updateCardProgressBar(ref, finalDuration)
                if (renderedRows.getOrNull(selectedIndex)?.item?.path == item.path) {
                    updateHeroFor(ref.displayEntry)
                    val durChanged = finalDuration > 0L && focusedCardDurationMs != finalDuration
                    if (durChanged && !ref.displayEntry.isGroupedShow) {
                        focusedCardDurationMs = finalDuration
                        updateFocusedEndTime()
                    }
                    if (finalAmbient != 0 && ref.thumb.tag != TAG_TMDB_ART) {
                        scheduleAmbientColor(finalAmbient)
                    }
                    if (durChanged && finalDuration >= MIN_PREVIEW_DURATION_MS &&
                        activePreviewThumb === ref.previewThumb &&
                        hoverPreviewCycleRunnable == null
                    ) {
                        scheduleHoverPreview(item, ref.thumb, ref.previewThumb, finalDuration)
                    }
                }
                maybeResolveTmdbAsync(ref, finalDuration, generation, forceTmdb)
            }
        }
    }

    private fun maybeResolveTmdbAsync(
        ref: PosterCardRef,
        durationMs: Long,
        generation: Int,
        forceRetry: Boolean
    ) {
        if (!::tmdbStore.isInitialized || isFinishing || isDestroyed) return
        val item = ref.item
        val localKey = cacheKey(item)
        val tmdbKey = tmdbStore.cacheKeyFor(item.name, item.sizeBytes, durationMs)
        if (forceRetry) {
            tmdbAttemptedThisSession.remove(tmdbKey)
        }
        val cachedEntry = tmdbStore.getCached(tmdbKey)
            ?: tmdbStore.findCachedForFile(item.name, item.sizeBytes)
        val cachedPosterKey = cachedEntry?.posterFile?.takeIf { it.isNotEmpty() }
            ?: cachedEntry?.artworkFile?.takeIf { it.isNotEmpty() }
            ?: ""
        val needsArtLoad = cachedEntry != null &&
            cachedEntry.matched &&
            cachedPosterKey.isNotEmpty() &&
            tmdbArtCache.get(cachedPosterKey)?.takeIf { !it.isRecycled } == null
        val needsNetworkLookup = tmdbStore.isConfigured() &&
            (forceRetry || tmdbAttemptedThisSession.add(tmdbKey))

        if (!needsArtLoad && !needsNetworkLookup) return

        val posterW = dp(240)
        val posterH = dp(360)
        tmdbExecutor.execute {
            if (generation != scanGeneration.get() || isFinishing || isDestroyed) return@execute

            val entry = if (needsNetworkLookup) {
                val (queryTitle, filenameYear) = splitTitleAndYear(item.name)
                val parentDir = File(item.path).parentFile
                val grandParentDir = parentDir?.parentFile
                tmdbStore.resolveAndCache(
                    key = tmdbKey,
                    rawFilename = item.name,
                    queryTitle = queryTitle,
                    filenameYear = filenameYear,
                    durationMs = durationMs,
                    forceRetryUnmatched = forceRetry,
                    parentDirName = parentDir?.name.orEmpty(),
                    grandParentDirName = grandParentDir?.name.orEmpty()
                ) ?: cachedEntry
            } else {
                cachedEntry
            }

            if (entry == null || !entry.matched || generation != scanGeneration.get() || isFinishing || isDestroyed) {
                return@execute
            }

            // Prefer crisp 2:3 portrait poster for shelf card; fall back to landscape artwork if missing.
            val hasDedicatedPoster = entry.posterFile.isNotEmpty()
            val cacheSlotKey = if (hasDedicatedPoster) entry.posterFile else entry.artworkFile
            var artBitmap = if (cacheSlotKey.isNotEmpty()) {
                tmdbArtCache.get(cacheSlotKey)?.takeIf { !it.isRecycled }
            } else {
                null
            }
            if (artBitmap == null && cacheSlotKey.isNotEmpty()) {
                artBitmap = if (hasDedicatedPoster) {
                    tmdbStore.loadPosterBitmap(entry, posterW, posterH)
                } else {
                    tmdbStore.loadArtworkBitmap(entry, dp(376), dp(212))
                }
                if (artBitmap != null && !artBitmap.isRecycled) {
                    tmdbArtCache.put(cacheSlotKey, artBitmap)
                }
            }

            val artAmbient = if (artBitmap != null && !artBitmap.isRecycled) {
                extractAmbientColor(artBitmap)
            } else {
                0
            }
            if (artAmbient != 0) {
                videoMetaCache[localKey]?.let { current ->
                    videoMetaCache[localKey] = current.copy(ambientColor = artAmbient)
                }
            }

            val finalArt = artBitmap
            mainHandler.post {
                if (generation != scanGeneration.get() || isFinishing || isDestroyed || ref.thumb.parent == null) {
                    return@post
                }
                if (entry.displayTitle.isNotEmpty()) {
                    ref.thumb.contentDescription = "Artwork for ${entry.displayTitle}"
                    ref.fallbackTitle.text = entry.displayTitle
                }
                if (finalArt != null && !finalArt.isRecycled) {
                    if (hasDedicatedPoster) {
                        applyPosterModeToCard(ref, finalArt)
                    } else if (ref.thumb.tag != TAG_TMDB_ART) {
                        ref.thumb.tag = TAG_TMDB_ART
                        ref.thumb.setImageBitmap(finalArt)
                        ref.thumb.alpha = 1f
                    }
                }
                updateCardBadge(ref, durationMs)
                updateCardProgressBar(ref, durationMs)
                if (renderedRows.getOrNull(selectedIndex)?.item?.path == item.path) {
                    updateHeroFor(ref.displayEntry)
                    rebuildRowFocusChain()
                    if (artAmbient != 0) scheduleAmbientColor(artAmbient)
                    if (entry.isBackdrop && entry.artworkFile.isNotEmpty()) {
                        scheduleBackdropFor(item, durationMs)
                    }
                }
                if (entry.mediaType == "tv" && entry.tmdbId > 0) {
                    scheduleRegroupIfNeeded()
                }
            }
        }
    }

    private fun scaleDownIfLarge(source: Bitmap?, maxW: Int, maxH: Int): Bitmap? {
        if (source == null) return null
        if (source.width <= maxW && source.height <= maxH) return source
        val scale = minOf(maxW.toFloat() / source.width, maxH.toFloat() / source.height)
        val dstW = (source.width * scale).toInt().coerceAtLeast(1)
        val dstH = (source.height * scale).toInt().coerceAtLeast(1)
        val scaled = Bitmap.createScaledBitmap(source, dstW, dstH, true)
        if (scaled !== source) {
            source.recycle()
        }
        return scaled
    }

    private fun formatBytes(bytes: Long): String {
        val safe = bytes.coerceAtLeast(0L)
        return when {
            safe >= 1024L * 1024L * 1024L -> {
                String.format(Locale.US, "%.1f GB", safe / (1024.0 * 1024.0 * 1024.0))
            }
            safe >= 1024L * 1024L -> {
                String.format(Locale.US, "%.0f MB", safe / (1024.0 * 1024.0))
            }
            safe >= 1024L -> {
                String.format(Locale.US, "%.0f KB", safe / 1024.0)
            }
            else -> "$safe B"
        }
    }

    private fun formatDuration(durationMs: Long): String {
        val totalSeconds = (durationMs / 1000L).coerceAtLeast(0L)
        val hours = totalSeconds / 3600L
        val minutes = (totalSeconds % 3600L) / 60L
        val seconds = totalSeconds % 60L
        return if (hours > 0L) {
            String.format(Locale.US, "%d:%02d:%02d", hours, minutes, seconds)
        } else {
            String.format(Locale.US, "%d:%02d", minutes, seconds)
        }
    }

    private fun effectiveDurationForItem(item: VideoItem): Long {
        val meta = videoMetaCache[cacheKey(item)]
        return if (item.durationMs > 0L) item.durationMs else meta?.durationMs ?: 0L
    }

    private fun requestPlayItem(item: VideoItem) {
        val file = File(item.path)
        if (!file.exists()) {
            Toast.makeText(this, "File no longer exists. Refreshing list…", Toast.LENGTH_SHORT).show()
            loadMoviesAsync(preserveFocus = false, forceRebuild = true)
            return
        }
        val durMs = effectiveDurationForItem(item)
        val savedPosMs = getSavedProgress(item.path)
        if (savedPosMs >= CONTINUE_MIN_MS && (durMs <= 0L || savedPosMs < (durMs * WATCHED_RATIO).toLong())) {
            showContinueOrRestartDialog(item, savedPosMs, durMs)
        } else {
            openInTclPlayer(item, 0L)
        }
    }

    private fun showContinueOrRestartDialog(item: VideoItem, savedPosMs: Long, durMs: Long) {
        stopHoverPreview()
        activeDialog?.dismiss()
        isDeleteDialogShowing = true

        val dialog = Dialog(this)
        activeDialog = dialog
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE)
        dialog.window?.setBackgroundDrawableResource(android.R.color.transparent)

        val panel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(26), dp(24), dp(26), dp(22))
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(14).toFloat()
                setColor(0xFF141418.toInt())
                setStroke(dp(1), 0xFF2B2B34.toInt())
            }
        }

        val tmdb = entryForItem(item)
        val titleStr = if (tmdb != null && tmdb.matched && tmdb.displayTitle.isNotEmpty()) {
            if (tmdb.mediaType == "tv") {
                val epLabel = TmdbMetadataStore.formatEpisodeLabel(tmdb.seasonNumber, tmdb.episodeNumber, endEpisode = tmdb.endEpisode)
                val showBase = tmdb.showName.ifEmpty { tmdb.displayTitle }
                if (epLabel.isNotEmpty()) "$showBase · $epLabel" else showBase
            } else tmdb.displayTitle
        } else {
            item.cleanTitle
        }

        panel.addView(TextView(this).apply {
            text = "Continue watching?"
            textSize = 20f
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            setTextColor(0xFFFAFAFA.toInt())
        })
        panel.addView(TextView(this).apply {
            text = titleStr
            textSize = 14.5f
            setTextColor(0xFFE4E4E7.toInt())
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
            setPadding(0, dp(6), 0, 0)
        })

        val posLabel = formatDuration(savedPosMs)
        val durLabel = if (durMs > 0L) " of ${formatDuration(durMs)}" else ""
        panel.addView(TextView(this).apply {
            text = "Around $posLabel$durLabel watched (estimated from session time in TCL Media Player)."
            textSize = 12.5f
            setTextColor(0xFFA1A1AA.toInt())
            setPadding(0, dp(6), 0, dp(14))
        })

        val actions = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.END
        }
        val continueBtn = makeActionButton("▶  Continue", role = ButtonRole.PRIMARY) {
            dialog.dismiss()
            openInTclPlayer(item, savedPosMs)
        }.apply {
            id = View.generateViewId()
            minWidth = dp(126)
            gravity = Gravity.CENTER
        }
        val restartBtn = makeActionButton("↺  From beginning", role = ButtonRole.SECONDARY) {
            dialog.dismiss()
            setSavedProgress(item.path, 0L)
            updateAllCardProgressBars()
            openInTclPlayer(item, 0L)
        }.apply {
            id = View.generateViewId()
            minWidth = dp(148)
            gravity = Gravity.CENTER
        }
        val watchedBtn = makeActionButton("Mark watched", role = ButtonRole.SECONDARY) {
            dialog.dismiss()
            setSavedProgress(item.path, 0L)
            updateAllCardProgressBars()
        }.apply {
            id = View.generateViewId()
            minWidth = dp(122)
            gravity = Gravity.CENTER
        }

        continueBtn.nextFocusLeftId = continueBtn.id
        continueBtn.nextFocusRightId = restartBtn.id
        restartBtn.nextFocusLeftId = continueBtn.id
        restartBtn.nextFocusRightId = watchedBtn.id
        watchedBtn.nextFocusLeftId = restartBtn.id
        watchedBtn.nextFocusRightId = watchedBtn.id

        actions.addView(continueBtn, LinearLayout.LayoutParams(-2, dp(42)).apply { rightMargin = dp(10) })
        actions.addView(restartBtn, LinearLayout.LayoutParams(-2, dp(42)).apply { rightMargin = dp(10) })
        actions.addView(watchedBtn, LinearLayout.LayoutParams(-2, dp(42)))
        panel.addView(actions)

        dialog.setContentView(panel)
        dialog.window?.setLayout(dp(560), LinearLayout.LayoutParams.WRAP_CONTENT)
        dialog.setOnDismissListener {
            if (activeDialog === dialog) {
                activeDialog = null
                isDeleteDialogShowing = false
            }
        }
        dialog.show()
        continueBtn.post { continueBtn.requestFocus() }
    }

    private fun showUpNextCountdownDialog(finishedEp: VideoItem, nextEp: VideoItem) {
        stopHoverPreview()
        activeDialog?.dismiss()
        upNextRunnable?.let { mainHandler.removeCallbacks(it) }
        upNextRunnable = null
        isDeleteDialogShowing = true

        val dialog = Dialog(this)
        activeDialog = dialog
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE)
        dialog.window?.setBackgroundDrawableResource(android.R.color.transparent)

        val panel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(26), dp(24), dp(26), dp(22))
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(14).toFloat()
                setColor(0xFF141418.toInt())
                setStroke(dp(1), 0xFF2B2B34.toInt())
            }
        }

        val nextTmdb = entryForItem(nextEp)
        val finishedTmdb = entryForItem(finishedEp)
        val showName = nextTmdb?.showName?.ifEmpty { finishedTmdb?.showName.orEmpty() }
            ?: finishedTmdb?.showName.orEmpty()
        val epLabel = if (nextTmdb != null && nextTmdb.seasonNumber > 0 && nextTmdb.episodeNumber > 0) {
            TmdbMetadataStore.formatEpisodeLabel(nextTmdb.seasonNumber, nextTmdb.episodeNumber, endEpisode = nextTmdb.endEpisode)
        } else ""
        val cleanEpTitle = if (nextTmdb != null && nextTmdb.matched) {
            TmdbMetadataStore.cleanEpisodeTitle(nextTmdb.seasonNumber, nextTmdb.episodeNumber, nextTmdb.episodeTitle)
        } else nextEp.cleanTitle
        val headline = listOf(showName, epLabel).filter { it.isNotBlank() }.joinToString(" · ")

        panel.addView(TextView(this).apply {
            text = "Up next"
            textSize = 13f
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            setTextColor(ACCENT_GOLD)
        })
        panel.addView(TextView(this).apply {
            text = if (headline.isNotBlank()) headline else nextEp.cleanTitle
            textSize = 20f
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            setTextColor(0xFFFAFAFA.toInt())
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
            setPadding(0, dp(4), 0, 0)
        })
        if (cleanEpTitle.isNotBlank() && cleanEpTitle != headline) {
            panel.addView(TextView(this).apply {
                text = cleanEpTitle
                textSize = 14f
                setTextColor(0xFFD4D4D8.toInt())
                maxLines = 2
                ellipsize = TextUtils.TruncateAt.END
                setPadding(0, dp(4), 0, 0)
            })
        }

        val countdownText = TextView(this).apply {
            text = "Playing in ${UP_NEXT_COUNTDOWN_SEC}s…"
            textSize = 12.5f
            setTextColor(0xFFA1A1AA.toInt())
            setPadding(0, dp(10), 0, dp(14))
        }
        panel.addView(countdownText)

        var canceled = false
        val playNowBtn = makeActionButton("▶  Play Now", role = ButtonRole.PRIMARY) {
            canceled = true
            upNextRunnable?.let { mainHandler.removeCallbacks(it) }
            upNextRunnable = null
            dialog.dismiss()
            openInTclPlayer(nextEp, 0L)
        }.apply {
            id = View.generateViewId()
            minWidth = dp(126)
            gravity = Gravity.CENTER
        }
        val cancelBtn = makeActionButton("Cancel", role = ButtonRole.SECONDARY) {
            canceled = true
            upNextRunnable?.let { mainHandler.removeCallbacks(it) }
            upNextRunnable = null
            dialog.dismiss()
        }.apply {
            id = View.generateViewId()
            minWidth = dp(104)
            gravity = Gravity.CENTER
        }
        playNowBtn.nextFocusLeftId = playNowBtn.id
        playNowBtn.nextFocusRightId = cancelBtn.id
        cancelBtn.nextFocusLeftId = playNowBtn.id
        cancelBtn.nextFocusRightId = cancelBtn.id

        val actions = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.END
            addView(playNowBtn, LinearLayout.LayoutParams(-2, dp(42)).apply { rightMargin = dp(10) })
            addView(cancelBtn, LinearLayout.LayoutParams(-2, dp(42)))
        }
        panel.addView(actions)

        var remaining = UP_NEXT_COUNTDOWN_SEC
        val tick = object : Runnable {
            override fun run() {
                if (canceled || isFinishing || isDestroyed || isPaused || activeDialog !== dialog) return
                remaining -= 1
                if (remaining <= 0) {
                    upNextRunnable = null
                    dialog.dismiss()
                    openInTclPlayer(nextEp, 0L)
                } else {
                    countdownText.text = "Playing in ${remaining}s…"
                    mainHandler.postDelayed(this, 1000L)
                }
            }
        }
        upNextRunnable = tick

        dialog.setContentView(panel)
        dialog.window?.setLayout(dp(500), LinearLayout.LayoutParams.WRAP_CONTENT)
        dialog.setOnDismissListener {
            canceled = true
            upNextRunnable?.let { mainHandler.removeCallbacks(it) }
            upNextRunnable = null
            if (activeDialog === dialog) {
                activeDialog = null
                isDeleteDialogShowing = false
            }
        }
        dialog.show()
        playNowBtn.post { playNowBtn.requestFocus() }
        mainHandler.postDelayed(tick, 1000L)
    }

    private fun openInTclPlayer(item: VideoItem, startPosMs: Long = 0L) {
        val tmdbEntry = entryForItem(item)
        lastFocusedPath = item.path
        saveLastPlayed(item, tmdbEntry)

        val rawFile = File(item.path)
        if (!rawFile.exists()) {
            Toast.makeText(this, "File no longer exists. Refreshing list…", Toast.LENGTH_SHORT).show()
            loadMoviesAsync(preserveFocus = false, forceRebuild = true)
            return
        }
        val file = try { rawFile.canonicalFile } catch (_: Exception) { rawFile }
        val mime = if (item.mime.isBlank() || item.mime == "application/octet-stream" || !item.mime.startsWith("video/")) {
            guessMimeType(item.name)
        } else {
            item.mime
        }

        // Record elapsed-time playback session for Continue Watching & Auto-Play Next Episode.
        activePlaybackPath = item.path
        activePlaybackItem = item
        activePlaybackStartedMs = System.currentTimeMillis()
        activePlaybackDurationMs = effectiveDurationForItem(item)
        activePlaybackBasePosMs = startPosMs.coerceAtLeast(0L)
        activePlaybackTmdbTvId = if (tmdbEntry != null && tmdbEntry.matched && tmdbEntry.mediaType == "tv") {
            tmdbEntry.tmdbId
        } else -1

        // Primary: direct file:// URI required by TCL's built-in media player activity.
        // Switching to content:// first caused "Unable to get the media resource file" on every file.
        val fileUri = Uri.fromFile(file)
        val tclFileIntent = Intent(Intent.ACTION_VIEW).apply {
            setClassName(TCL_PACKAGE, TCL_ACTIVITY)
            setDataAndType(fileUri, mime)
            putExtra(Intent.EXTRA_STREAM, fileUri)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            if (startPosMs > 0L) {
                putExtra("play_position", startPosMs)
                putExtra("position", startPosMs.toInt())
                putExtra("start_time", startPosMs)
            }
        }
        try {
            startActivity(tclFileIntent)
            return
        } catch (_: Exception) {
        }

        // Fallback if the TCL player activity isn't available or rejects the intent.
        openWithSystemChooser(item, mime, file)
    }

    private fun openWithSystemChooser(item: VideoItem, mimeOverride: String? = null, fileOverride: File? = null) {
        val rawFile = fileOverride ?: File(item.path)
        if (!rawFile.exists()) {
            Toast.makeText(this, "File no longer exists.", Toast.LENGTH_SHORT).show()
            return
        }
        val file = try { rawFile.canonicalFile } catch (_: Exception) { rawFile }
        val mime = mimeOverride ?: if (item.mime.isBlank() || item.mime == "application/octet-stream" || !item.mime.startsWith("video/")) {
            guessMimeType(item.name)
        } else {
            item.mime
        }
        val contentUri = item.uri
        val fallbackUri = contentUri ?: Uri.fromFile(file)
        val viewIntent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(fallbackUri, mime)
            if (contentUri != null) {
                clipData = ClipData.newRawUri(item.name, contentUri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        try {
            val chooser = Intent.createChooser(viewIntent, "Open with…").apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            startActivity(chooser)
        } catch (e: Exception) {
            Toast.makeText(
                this,
                "Couldn't open media player: ${e.localizedMessage ?: "unknown error"}",
                Toast.LENGTH_LONG
            ).show()
        }
    }

    private fun showMovieInfoDialog(
        item: VideoItem,
        entry: TmdbMetadataStore.TmdbEntry,
        durationMs: Long,
        hasSubtitles: Boolean,
        onClose: (() -> Unit)? = null
    ) {
        stopHoverPreview()
        activeDialog?.dismiss()
        isDeleteDialogShowing = true

        val dialog = Dialog(this)
        activeDialog = dialog
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE)
        dialog.window?.setBackgroundDrawableResource(android.R.color.transparent)

        val panel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(16).toFloat()
                setColor(0xFF141418.toInt())
                setStroke(dp(1), 0xFF2B2B34.toInt())
            }
            outlineProvider = object : ViewOutlineProvider() {
                override fun getOutline(view: View, outline: Outline) {
                    outline.setRoundRect(0, 0, view.width, view.height, dp(16).toFloat())
                }
            }
            clipToOutline = true
        }

        // Top hero backdrop strip (reuses cached w1280 bitmap, upgrading asynchronously if needed).
        val cachedFullHero = if (entry.artworkFile.isNotEmpty()) {
            bgBackdropCache.get(entry.artworkFile)?.takeIf { !it.isRecycled }
        } else {
            null
        }
        val heroBitmap = cachedFullHero
        if (entry.isBackdrop && entry.artworkFile.isNotEmpty()) {
            val heroBox = FrameLayout(this)
            val heroImg = ImageView(this).apply {
                scaleType = ImageView.ScaleType.CENTER_CROP
                if (heroBitmap != null) setImageBitmap(heroBitmap)
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            }
            if (cachedFullHero == null && entry.artworkFile.isNotEmpty()) {
                val bgW = maxOf(contentFrame.width, dp(960)).coerceAtMost(1280)
                val bgH = maxOf(contentFrame.height, dp(540)).coerceAtMost(720)
                tmdbExecutor.execute {
                    if (isFinishing || isDestroyed) return@execute
                    val fullBmp = tmdbStore.loadArtworkBitmap(entry, bgW, bgH, Bitmap.Config.RGB_565)
                        ?: return@execute
                    if (!fullBmp.isRecycled) {
                        bgBackdropCache.put(entry.artworkFile, fullBmp)
                    }
                    mainHandler.post {
                        if (!isFinishing && !isDestroyed && dialog.isShowing && !fullBmp.isRecycled) {
                            heroImg.setImageBitmap(fullBmp)
                        }
                    }
                }
            }
            val heroScrim = View(this).apply {
                background = GradientDrawable(
                    GradientDrawable.Orientation.TOP_BOTTOM,
                    intArrayOf(
                        0x33141418,
                        0xAA141418.toInt(),
                        0xFF141418.toInt()
                    )
                )
            }
            heroBox.addView(heroImg, FrameLayout.LayoutParams(-1, -1))
            heroBox.addView(heroScrim, FrameLayout.LayoutParams(-1, -1))
            panel.addView(heroBox, LinearLayout.LayoutParams(-1, dp(156)))
        }

        val body = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            val topPad = if (entry.isBackdrop && entry.artworkFile.isNotEmpty()) dp(4) else dp(24)
            setPadding(dp(26), topPad, dp(26), dp(22))
        }

        val isTvEpisode = entry.mediaType == "tv"
        body.addView(TextView(this).apply {
            text = if (isTvEpisode && entry.showName.isNotEmpty()) {
                entry.showName
            } else {
                entry.displayTitle.ifEmpty { item.cleanTitle }
            }
            textSize = 24f
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            setTextColor(0xFFFAFAFA.toInt())
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
        })

        if (isTvEpisode && entry.seasonNumber > 0 && entry.episodeNumber > 0) {
            val epLine = TmdbMetadataStore.formatEpisodeLabel(entry.seasonNumber, entry.episodeNumber, entry.episodeTitle, entry.endEpisode)
            body.addView(TextView(this).apply {
                text = epLine
                textSize = 14.5f
                typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                setTextColor(0xFFFDE68A.toInt())
                setPadding(0, dp(3), 0, 0)
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
            })
        } else if (entry.tagline.isNotEmpty()) {
            body.addView(TextView(this).apply {
                text = "\"${entry.tagline}\""
                textSize = 13.5f
                typeface = Typeface.create("sans-serif", Typeface.ITALIC)
                setTextColor(0xFFA1A1AA.toInt())
                setPadding(0, dp(3), 0, 0)
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
            })
        }

        // Facts row: Year · Cert · Runtime · Genres   +   Gold ★ Rating
        val factsRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(10), 0, 0)
        }
        val facts = mutableListOf<String>()
        if (entry.year > 0) facts.add(entry.year.toString())
        if (entry.certification.isNotEmpty()) facts.add(entry.certification)
        val rtLabel = formatRuntimeLabel(entry.runtimeMinutes, durationMs)
        if (rtLabel.isNotEmpty()) facts.add(rtLabel)
        if (entry.genres.isNotEmpty()) facts.add(entry.genres)

        if (entry.voteAverage > 0.0) {
            factsRow.addView(TextView(this).apply {
                text = String.format(Locale.US, "★ %.1f / 10", entry.voteAverage)
                textSize = 14f
                typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
                setTextColor(ACCENT_GOLD)
            }, LinearLayout.LayoutParams(-2, -2).apply { rightMargin = dp(12) })
        }
        if (facts.isNotEmpty()) {
            factsRow.addView(TextView(this).apply {
                text = facts.joinToString("   ·   ")
                textSize = 13.5f
                setTextColor(0xFFD4D4D8.toInt())
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
            }, LinearLayout.LayoutParams(0, -2, 1f))
        }
        if (hasSubtitles) {
            factsRow.addView(TextView(this).apply {
                text = "SUB"
                textSize = 10.5f
                typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
                setTextColor(ACCENT_GOLD)
                setPadding(dp(7), dp(2), dp(7), dp(2))
                background = GradientDrawable().apply {
                    shape = GradientDrawable.RECTANGLE
                    cornerRadius = dp(4).toFloat()
                    setColor(0xFF231D10.toInt())
                }
            }, LinearLayout.LayoutParams(-2, -2).apply { leftMargin = dp(10) })
        }
        body.addView(factsRow)

        if (entry.overview.isNotEmpty()) {
            body.addView(TextView(this).apply {
                text = entry.overview
                textSize = 14.5f
                setLineSpacing(dp(3).toFloat(), 1f)
                setTextColor(0xFFE4E4E7.toInt())
                maxLines = 5
                ellipsize = TextUtils.TruncateAt.END
                setPadding(0, dp(12), 0, 0)
            })
        }

        if (entry.director.isNotEmpty() || entry.cast.isNotEmpty()) {
            val credits = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(0, dp(12), 0, 0)
            }
            if (entry.director.isNotEmpty()) {
                credits.addView(TextView(this).apply {
                    text = if (isTvEpisode) "Creator: ${entry.director}" else "Director: ${entry.director}"
                    textSize = 13f
                    setTextColor(0xFFD4D4D8.toInt())
                    maxLines = 1
                    ellipsize = TextUtils.TruncateAt.END
                })
            }
            if (entry.cast.isNotEmpty()) {
                credits.addView(TextView(this).apply {
                    text = "Starring: ${entry.cast}"
                    textSize = 13f
                    setTextColor(0xFFA1A1AA.toInt())
                    maxLines = 1
                    ellipsize = TextUtils.TruncateAt.END
                    setPadding(0, dp(3), 0, 0)
                })
            }
            body.addView(credits)
        }

        val infoFooterParts = mutableListOf(item.name, formatBytes(item.sizeBytes))
        if (latestStorage.usbAvailable || item.isRemovable) {
            infoFooterParts.add(item.sourceLabel)
        }
        body.addView(TextView(this).apply {
            text = infoFooterParts.joinToString("   ·   ")
            textSize = 11.5f
            setTextColor(0xFF71717A.toInt())
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.MIDDLE
            setPadding(0, dp(12), 0, 0)
        })

        val buttons = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.END
            setPadding(0, dp(18), 0, 0)
        }
        var launchingPlay = false
        val closeBtn = makeActionButton("Close", role = ButtonRole.SECONDARY) {
            dialog.dismiss()
        }.apply {
            id = View.generateViewId()
            minWidth = dp(104)
            gravity = Gravity.CENTER
        }
        val openWithBtn = makeActionButton("Open with…", role = ButtonRole.SECONDARY) {
            launchingPlay = true
            dialog.dismiss()
            openWithSystemChooser(item)
        }.apply {
            id = View.generateViewId()
            minWidth = dp(116)
            gravity = Gravity.CENTER
        }
        val playBtn = makeActionButton("▶  Play", role = ButtonRole.PRIMARY) {
            launchingPlay = true
            dialog.dismiss()
            requestPlayItem(item)
        }.apply {
            id = View.generateViewId()
            minWidth = dp(112)
            gravity = Gravity.CENTER
        }
        playBtn.nextFocusRightId = openWithBtn.id
        playBtn.nextFocusLeftId = playBtn.id
        openWithBtn.nextFocusLeftId = playBtn.id
        openWithBtn.nextFocusRightId = closeBtn.id
        closeBtn.nextFocusLeftId = openWithBtn.id
        closeBtn.nextFocusRightId = closeBtn.id

        buttons.addView(playBtn, LinearLayout.LayoutParams(-2, dp(44)).apply { rightMargin = dp(10) })
        buttons.addView(openWithBtn, LinearLayout.LayoutParams(-2, dp(44)).apply { rightMargin = dp(10) })
        buttons.addView(closeBtn, LinearLayout.LayoutParams(-2, dp(44)))
        body.addView(buttons)
        panel.addView(body)

        dialog.setContentView(panel)
        dialog.window?.setLayout(dp(640), LinearLayout.LayoutParams.WRAP_CONTENT)
        dialog.setOnDismissListener {
            if (activeDialog === dialog) {
                activeDialog = null
                isDeleteDialogShowing = false
                if (!launchingPlay && onClose != null && !isFinishing && !isDestroyed) {
                    mainHandler.post { onClose() }
                }
            }
        }
        dialog.show()
        playBtn.post { playBtn.requestFocus() }
    }

    private fun showEpisodesDialog(displayEntry: DisplayEntry) {
        stopHoverPreview()
        activeDialog?.dismiss()
        isDeleteDialogShowing = true

        val dialog = Dialog(this)
        activeDialog = dialog
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE)
        dialog.window?.setBackgroundDrawableResource(android.R.color.transparent)

        val panel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(18).toFloat()
                setColor(0xFF121216.toInt())
                setStroke(dp(1), 0xFF2B2B36.toInt())
            }
            outlineProvider = object : ViewOutlineProvider() {
                override fun getOutline(view: View, outline: Outline) {
                    outline.setRoundRect(0, 0, view.width, view.height, dp(18).toFloat())
                }
            }
            clipToOutline = true
        }

        val firstItem = displayEntry.primaryItem
        val firstEntry = entryForItem(firstItem)
        val distinctSeasons = displayEntry.items
            .mapNotNull { entryForItem(it)?.seasonNumber?.takeIf { s -> s > 0 } }
            .distinct()
            .sorted()
        val hasMultipleSeasons = distinctSeasons.size > 1
        val totalBytes = displayEntry.items.sumOf { it.sizeBytes }

        // Full-bleed widescreen header banner with title, rating, and counts overlaid cleanly.
        val headerBox = FrameLayout(this).apply {
            setBackgroundColor(0xFF18181F.toInt())
        }
        val hasHeroBg = firstEntry != null && firstEntry.isBackdrop && firstEntry.artworkFile.isNotEmpty()
        if (hasHeroBg) {
            val heroImg = ImageView(this).apply {
                scaleType = ImageView.ScaleType.CENTER_CROP
                val cachedBg = bgBackdropCache.get(firstEntry!!.artworkFile)?.takeIf { !it.isRecycled }
                if (cachedBg != null) setImageBitmap(cachedBg)
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            }
            if (heroImg.drawable == null) {
                val bgW = maxOf(contentFrame.width, dp(960)).coerceAtMost(1280)
                val bgH = maxOf(contentFrame.height, dp(540)).coerceAtMost(720)
                tmdbExecutor.execute {
                    if (isFinishing || isDestroyed) return@execute
                    val fullBmp = tmdbStore.loadArtworkBitmap(firstEntry!!, bgW, bgH, Bitmap.Config.RGB_565)
                        ?: return@execute
                    if (!fullBmp.isRecycled) {
                        bgBackdropCache.put(firstEntry.artworkFile, fullBmp)
                    }
                    mainHandler.post {
                        if (!isFinishing && !isDestroyed && dialog.isShowing && !fullBmp.isRecycled) {
                            heroImg.setImageBitmap(fullBmp)
                        }
                    }
                }
            }
            headerBox.addView(heroImg, FrameLayout.LayoutParams(-1, -1))
        }
        headerBox.addView(View(this).apply {
            background = GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM,
                intArrayOf(
                    0x55121216,
                    0xCC121216.toInt(),
                    0xFF121216.toInt()
                )
            )
        }, FrameLayout.LayoutParams(-1, -1))
        headerBox.addView(View(this).apply {
            background = GradientDrawable(
                GradientDrawable.Orientation.LEFT_RIGHT,
                intArrayOf(
                    0xEE121216.toInt(),
                    0x88121216.toInt(),
                    0x22121216
                )
            )
        }, FrameLayout.LayoutParams(-1, -1))

        val headerText = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.BOTTOM
            setPadding(dp(28), dp(22), dp(28), dp(14))
        }
        headerText.addView(TextView(this).apply {
            text = displayEntry.showName.ifEmpty { firstItem.cleanTitle }
            textSize = 26f
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            setTextColor(0xFFFAFAFA.toInt())
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            setShadowLayer(8f, 0f, 2f, 0xCC000000.toInt())
        })
        val headerMeta = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(4), 0, 0)
        }
        val showRating = firstEntry?.voteAverage ?: 0.0
        if (showRating > 0.0) {
            headerMeta.addView(TextView(this).apply {
                text = String.format(Locale.US, "★ %.1f", showRating)
                textSize = 13f
                typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
                setTextColor(ACCENT_GOLD)
            }, LinearLayout.LayoutParams(-2, -2).apply { rightMargin = dp(12) })
        }
        val summaryParts = mutableListOf<String>()
        if (distinctSeasons.size == 1) {
            summaryParts.add("Season ${distinctSeasons.first()}")
        } else if (hasMultipleSeasons) {
            summaryParts.add("${distinctSeasons.size} seasons")
        }
        summaryParts.add("${displayEntry.items.size} episodes")
        summaryParts.add(formatBytes(totalBytes))
        headerMeta.addView(TextView(this).apply {
            text = summaryParts.joinToString("   ·   ")
            textSize = 13f
            setTextColor(0xFFD4D4D8.toInt())
        })
        headerText.addView(headerMeta)
        headerBox.addView(headerText, FrameLayout.LayoutParams(-1, -1))
        panel.addView(headerBox, LinearLayout.LayoutParams(-1, if (hasHeroBg) dp(134) else dp(98)))

        val body = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(6), dp(18), dp(16))
        }

        val rowsContainer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(6), dp(6), dp(8), dp(6))
            clipChildren = false
            clipToPadding = false
        }
        val rowScroll = ScrollView(this).apply {
            isVerticalScrollBarEnabled = false
            clipChildren = false
            clipToPadding = false
            addView(rowsContainer)
        }

        val rememberedPath = lastPlayedForShow(displayEntry.tmdbId)
        var initialFocusView: View? = null
        val rowPlayViews = mutableListOf<View>()
        val rowInfoBtns = mutableListOf<TextView?>()
        val rowDelBtns = mutableListOf<TextView>()
        var lastSeasonHeader = -1

        fun episodeCardBg(focused: Boolean, isLast: Boolean): GradientDrawable = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = dp(12).toFloat()
            when {
                focused -> {
                    setColor(0xFF232018.toInt())
                    setStroke(dp(2), ACCENT_GOLD)
                }
                isLast -> {
                    setColor(0xFF1C1A15.toInt())
                    setStroke(dp(1), 0x44F9BA17)
                }
                else -> {
                    setColor(0xFF18181E.toInt())
                    setStroke(dp(1), 0xFF25252F.toInt())
                }
            }
        }

        displayEntry.items.forEachIndexed { idx, epItem ->
            val epMeta = videoMetaCache[cacheKey(epItem)]
            val epDur = if (epItem.durationMs > 0L) epItem.durationMs else epMeta?.durationMs ?: 0L
            val epW = if (epItem.widthPx > 0) epItem.widthPx else epMeta?.widthPx ?: 0
            val epH = if (epItem.heightPx > 0) epItem.heightPx else epMeta?.heightPx ?: 0
            val epEntry = lookupTmdbEntry(epItem, epDur)
            val isLast = rememberedPath == epItem.path
            val seasonNum = epEntry?.seasonNumber ?: 0
            val episodeNum = epEntry?.episodeNumber ?: 0

            if (hasMultipleSeasons && seasonNum > 0 && seasonNum != lastSeasonHeader) {
                lastSeasonHeader = seasonNum
                rowsContainer.addView(TextView(this).apply {
                    text = "SEASON $seasonNum"
                    textSize = 11f
                    letterSpacing = 0.08f
                    typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
                    setTextColor(0xFFA1A1AA.toInt())
                    setPadding(dp(4), if (idx == 0) dp(4) else dp(12), dp(4), dp(6))
                })
            }

            val epOuter = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(0, 0, dp(4), 0)
                clipChildren = false
                clipToPadding = false
            }

            // Clicking the episode tile itself plays immediately (no noisy "Play" button repeated on every row).
            val playCard = LinearLayout(this).apply {
                id = View.generateViewId()
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(10), dp(10), dp(14), dp(10))
                isFocusable = true
                isFocusableInTouchMode = true
                background = episodeCardBg(focused = false, isLast = isLast)
            }

            val thumbBox = FrameLayout(this).apply {
                background = GradientDrawable().apply {
                    shape = GradientDrawable.RECTANGLE
                    cornerRadius = dp(8).toFloat()
                    setColor(0xFF0E0E12.toInt())
                }
                outlineProvider = object : ViewOutlineProvider() {
                    override fun getOutline(view: View, outline: Outline) {
                        outline.setRoundRect(0, 0, view.width, view.height, dp(8).toFloat())
                    }
                }
                clipToOutline = true
            }
            val thumbImg = ImageView(this).apply {
                scaleType = ImageView.ScaleType.CENTER_CROP
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            }
            val localThumb = thumbnailCache.get(cacheKey(epItem))?.takeIf { !it.isRecycled }
            if (localThumb != null) {
                thumbImg.setImageBitmap(localThumb)
            } else {
                val thumbW = dp(112)
                val thumbH = dp(63)
                thumbnailExecutor.execute {
                    if (isFinishing || isDestroyed) return@execute
                    val loaded = loadVideoThumbnail(epItem, thumbW, thumbH) ?: return@execute
                    if (!loaded.isRecycled) {
                        thumbnailCache.put(cacheKey(epItem), loaded)
                        mainHandler.post {
                            if (!isFinishing && !isDestroyed && dialog.isShowing && !loaded.isRecycled) {
                                thumbImg.setImageBitmap(loaded)
                            }
                        }
                    }
                }
            }
            thumbBox.addView(thumbImg, FrameLayout.LayoutParams(-1, -1))
            thumbBox.addView(View(this).apply {
                background = GradientDrawable(
                    GradientDrawable.Orientation.TOP_BOTTOM,
                    intArrayOf(0x11000000, 0x88000000.toInt())
                )
            }, FrameLayout.LayoutParams(-1, -1))

            val epEndNum = epEntry?.endEpisode ?: 0
            val epBadgeText = if (seasonNum > 0 && episodeNum > 0) {
                if (epEndNum > episodeNum) "S$seasonNum E$episodeNum–$epEndNum" else "S$seasonNum E$episodeNum"
            } else {
                "${idx + 1}"
            }
            thumbBox.addView(TextView(this).apply {
                text = epBadgeText
                textSize = 10f
                typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
                setTextColor(0xFFFDE68A.toInt())
                setPadding(dp(6), dp(2), dp(6), dp(2))
                background = GradientDrawable().apply {
                    shape = GradientDrawable.RECTANGLE
                    cornerRadius = dp(4).toFloat()
                    setColor(0xCC09090B.toInt())
                }
            }, FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM or Gravity.END).apply {
                rightMargin = dp(5)
                bottomMargin = dp(5)
            })

            playCard.addView(thumbBox, LinearLayout.LayoutParams(dp(112), dp(63)).apply { rightMargin = dp(12) })

            val textCol = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
            }
            val cleanedTitle = if (epEntry != null && epEntry.matched) {
                TmdbMetadataStore.cleanEpisodeTitle(seasonNum, episodeNum, epEntry.episodeTitle)
            } else ""
            val headline = when {
                cleanedTitle.isNotEmpty() -> cleanedTitle
                episodeNum > 0 -> "Episode $episodeNum"
                else -> epItem.cleanTitle
            }

            val titleRow = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            titleRow.addView(TextView(this).apply {
                text = headline
                textSize = 15f
                typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
                setTextColor(if (isLast) 0xFFFDE68A.toInt() else 0xFFFAFAFA.toInt())
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
            }, LinearLayout.LayoutParams(0, -2, 1f))
            if (isLast) {
                titleRow.addView(TextView(this).apply {
                    text = "LAST PLAYED"
                    textSize = 9.5f
                    letterSpacing = 0.05f
                    typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
                    setTextColor(ACCENT_GOLD)
                    setPadding(dp(6), dp(2), dp(6), dp(2))
                    background = GradientDrawable().apply {
                        shape = GradientDrawable.RECTANGLE
                        cornerRadius = dp(4).toFloat()
                        setColor(0xFF2B2412.toInt())
                    }
                }, LinearLayout.LayoutParams(-2, -2).apply { leftMargin = dp(8) })
            }
            textCol.addView(titleRow)

            val factsRow = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(0, dp(3), 0, 0)
            }
            val facts = mutableListOf<String>()
            if (cleanedTitle.isNotEmpty() && episodeNum > 0) facts.add("Episode $episodeNum")
            val rtLabel = formatRuntimeLabel(epEntry?.runtimeMinutes ?: 0, epDur)
            if (rtLabel.isNotEmpty()) facts.add(rtLabel)
            facts.add(formatBytes(epItem.sizeBytes))
            val res = formatResolution(epW, epH)
            if (res != null) facts.add(res)
            if (latestStorage.usbAvailable || epItem.isRemovable) facts.add(epItem.sourceLabel)
            factsRow.addView(TextView(this).apply {
                text = facts.joinToString("  ·  ")
                textSize = 12f
                setTextColor(0xFFA1A1AA.toInt())
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
            }, LinearLayout.LayoutParams(-2, -2))
            if (epMeta?.hasSubtitles == true) {
                factsRow.addView(TextView(this).apply {
                    text = "SUB"
                    textSize = 9.5f
                    typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
                    setTextColor(ACCENT_GOLD)
                    setPadding(dp(5), dp(1), dp(5), dp(1))
                    background = GradientDrawable().apply {
                        shape = GradientDrawable.RECTANGLE
                        cornerRadius = dp(4).toFloat()
                        setColor(0xFF231D10.toInt())
                    }
                }, LinearLayout.LayoutParams(-2, -2).apply { leftMargin = dp(8) })
            }
            textCol.addView(factsRow)

            val epOverview = if (epEntry != null && epEntry.matched) epEntry.overview.trim() else ""
            if (epOverview.isNotEmpty()) {
                textCol.addView(TextView(this).apply {
                    text = epOverview
                    textSize = 11.5f
                    setTextColor(0xFF8B8B96.toInt())
                    maxLines = 1
                    ellipsize = TextUtils.TruncateAt.END
                    setPadding(0, dp(3), 0, 0)
                })
            }

            playCard.addView(textCol, LinearLayout.LayoutParams(0, -2, 1f))

            playCard.setOnFocusChangeListener { v, focused ->
                v.background = episodeCardBg(focused = focused, isLast = isLast)
                // Crisp border & lift without scaling past dialog/scroll edges.
                animateFocus(v, focused, targetScale = 1.0f, focusedElevationDp = 4)
            }
            playCard.setOnClickListener {
                dialog.dismiss()
                requestPlayItem(epItem)
            }

            val infoBtn = if (epEntry != null && epEntry.matched) {
                makeActionButton("Info", role = ButtonRole.SECONDARY) {
                    dialog.dismiss()
                    showMovieInfoDialog(
                        epItem,
                        epEntry,
                        epDur,
                        epMeta?.hasSubtitles == true,
                        onClose = { showEpisodesDialog(displayEntry) }
                    )
                }.apply {
                    id = View.generateViewId()
                    minWidth = dp(64)
                    textSize = 12.5f
                    setPadding(dp(12), dp(6), dp(12), dp(6))
                }
            } else null

            val delBtn = makeActionButton("Delete", role = ButtonRole.DESTRUCTIVE) {
                val nextSibling = displayEntry.items.getOrNull(idx + 1)?.path
                    ?: displayEntry.items.getOrNull(idx - 1)?.path
                    ?: renderedRows.getOrNull(selectedIndex + 1)?.displayEntry?.groupKey
                    ?: renderedRows.getOrNull(selectedIndex - 1)?.displayEntry?.groupKey
                dialog.dismiss()
                confirmDelete(epItem, nextSibling)
            }.apply {
                id = View.generateViewId()
                minWidth = dp(74)
                textSize = 12.5f
                setPadding(dp(12), dp(6), dp(12), dp(6))
            }

            playCard.nextFocusLeftId = playCard.id
            playCard.nextFocusRightId = infoBtn?.id ?: delBtn.id
            if (infoBtn != null) {
                infoBtn.nextFocusLeftId = playCard.id
                infoBtn.nextFocusRightId = delBtn.id
            }
            delBtn.nextFocusLeftId = infoBtn?.id ?: playCard.id
            delBtn.nextFocusRightId = delBtn.id

            epOuter.addView(playCard, LinearLayout.LayoutParams(0, -2, 1f).apply { rightMargin = dp(10) })
            if (infoBtn != null) {
                epOuter.addView(infoBtn, LinearLayout.LayoutParams(-2, dp(38)).apply { rightMargin = dp(8) })
            }
            epOuter.addView(delBtn, LinearLayout.LayoutParams(-2, dp(38)))

            rowsContainer.addView(epOuter, LinearLayout.LayoutParams(-1, -2).apply {
                if (idx < displayEntry.items.lastIndex) bottomMargin = dp(9)
            })

            rowPlayViews.add(playCard)
            rowInfoBtns.add(infoBtn)
            rowDelBtns.add(delBtn)
            if (isLast || initialFocusView == null) {
                initialFocusView = playCard
            }
        }

        val autoNextBtn = makeActionButton(
            if (isAutoPlayNextEnabled()) "Auto-play next: On" else "Auto-play next: Off",
            role = ButtonRole.SECONDARY
        ) {
            val nextVal = !isAutoPlayNextEnabled()
            setAutoPlayNextEnabled(nextVal)
            (activeDialog?.findViewWithTag<TextView>("auto_next_btn"))?.text =
                if (nextVal) "Auto-play next: On" else "Auto-play next: Off"
        }.apply {
            id = View.generateViewId()
            tag = "auto_next_btn"
            minWidth = dp(164)
            textSize = 12.5f
            gravity = Gravity.CENTER
            if (rowPlayViews.isNotEmpty()) nextFocusUpId = rowPlayViews.last().id
        }
        val closeBtn = makeActionButton("Close", role = ButtonRole.SECONDARY) {
            dialog.dismiss()
        }.apply {
            id = View.generateViewId()
            minWidth = dp(108)
            gravity = Gravity.CENTER
            nextFocusDownId = id
            if (rowPlayViews.isNotEmpty()) nextFocusUpId = rowPlayViews.last().id
        }
        autoNextBtn.nextFocusLeftId = autoNextBtn.id
        autoNextBtn.nextFocusRightId = closeBtn.id
        autoNextBtn.nextFocusDownId = autoNextBtn.id
        closeBtn.nextFocusLeftId = autoNextBtn.id
        closeBtn.nextFocusRightId = closeBtn.id

        for (i in rowPlayViews.indices) {
            rowPlayViews[i].nextFocusUpId = if (i > 0) rowPlayViews[i - 1].id else rowPlayViews[i].id
            rowPlayViews[i].nextFocusDownId = if (i < rowPlayViews.lastIndex) rowPlayViews[i + 1].id else autoNextBtn.id

            val info = rowInfoBtns[i]
            if (info != null) {
                info.nextFocusUpId = if (i > 0) (rowInfoBtns[i - 1]?.id ?: rowPlayViews[i - 1].id) else info.id
                info.nextFocusDownId = if (i < rowPlayViews.lastIndex) (rowInfoBtns[i + 1]?.id ?: rowPlayViews[i + 1].id) else closeBtn.id
            }
            rowDelBtns[i].nextFocusUpId = if (i > 0) rowDelBtns[i - 1].id else rowDelBtns[i].id
            rowDelBtns[i].nextFocusDownId = if (i < rowDelBtns.lastIndex) rowDelBtns[i + 1].id else closeBtn.id
        }

        val screenH = resources.displayMetrics.heightPixels
        val maxScrollH = minOf(
            (screenH * 0.44f).toInt(),
            (screenH - dp(248)).coerceAtLeast(dp(160))
        ).coerceAtLeast(dp(160))
        val scrollLp = if (displayEntry.items.size > 3) {
            LinearLayout.LayoutParams(-1, maxScrollH)
        } else {
            LinearLayout.LayoutParams(-1, -2)
        }
        body.addView(rowScroll, scrollLp)

        val footer = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(6), dp(12), dp(6), dp(2))
        }
        footer.addView(autoNextBtn, LinearLayout.LayoutParams(-2, dp(40)))
        footer.addView(View(this), LinearLayout.LayoutParams(0, 1, 1f))
        footer.addView(closeBtn, LinearLayout.LayoutParams(-2, dp(42)))
        body.addView(footer)
        panel.addView(body)

        dialog.setContentView(panel)
        val targetW = minOf(dp(860), (resources.displayMetrics.widthPixels * 0.88f).toInt())
        dialog.window?.setLayout(targetW, LinearLayout.LayoutParams.WRAP_CONTENT)
        dialog.setOnDismissListener {
            if (activeDialog === dialog) {
                activeDialog = null
                isDeleteDialogShowing = false
            }
        }
        dialog.show()
        (initialFocusView ?: closeBtn).post { (initialFocusView ?: closeBtn).requestFocus() }
    }

    private fun confirmDelete(item: VideoItem, nextFocusPath: String?) {
        val dialog = Dialog(this)
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE)
        dialog.window?.setBackgroundDrawableResource(android.R.color.transparent)

        val panel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(26), dp(24), dp(26), dp(24))
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(14).toFloat()
                setColor(0xFF141418.toInt())
                setStroke(dp(1), 0xFF27272E.toInt())
            }
        }

        panel.addView(TextView(this).apply {
            text = "Delete video?"
            textSize = 20f
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            setTextColor(0xFFFAFAFA.toInt())
        })

        val metaForDel = videoMetaCache[cacheKey(item)]
        val durForDel = if (item.durationMs > 0L) item.durationMs else metaForDel?.durationMs ?: 0L
        val tmdbForDel = lookupTmdbEntry(item, durForDel)
        val isTvDel = tmdbForDel != null && tmdbForDel.matched && tmdbForDel.mediaType == "tv"
        val shownTitle = if (tmdbForDel != null && tmdbForDel.matched && tmdbForDel.displayTitle.isNotEmpty()) {
            if (isTvDel) {
                val baseShow = tmdbForDel.showName.ifEmpty { tmdbForDel.displayTitle }
                val epBase = TmdbMetadataStore.formatEpisodeLabel(tmdbForDel.seasonNumber, tmdbForDel.episodeNumber, endEpisode = tmdbForDel.endEpisode)
                if (epBase.isNotEmpty()) "$baseShow — $epBase" else baseShow
            } else if (tmdbForDel.year > 0) {
                "${tmdbForDel.displayTitle} (${tmdbForDel.year})"
            } else {
                tmdbForDel.displayTitle
            }
        } else {
            item.cleanTitle
        }
        panel.addView(TextView(this).apply {
            text = "Permanently delete \"$shownTitle\"?"
            textSize = 15f
            setTextColor(0xFFE4E4E7.toInt())
            setPadding(0, dp(10), 0, 0)
        })

        val cleanDelEpTitle = if (isTvDel) {
            TmdbMetadataStore.cleanEpisodeTitle(
                tmdbForDel!!.seasonNumber,
                tmdbForDel.episodeNumber,
                tmdbForDel.episodeTitle
            )
        } else ""
        if (cleanDelEpTitle.isNotEmpty()) {
            panel.addView(TextView(this).apply {
                text = cleanDelEpTitle
                textSize = 13f
                setTextColor(0xFFFDE68A.toInt())
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
                setPadding(0, dp(3), 0, 0)
            })
        }

        if (shownTitle != item.name.substringBeforeLast('.', item.name)) {
            panel.addView(TextView(this).apply {
                text = item.name
                textSize = 12f
                setTextColor(0xFF71717A.toInt())
                maxLines = 2
                ellipsize = TextUtils.TruncateAt.MIDDLE
                setPadding(0, dp(4), 0, 0)
            })
        }

        val spaceText = if (item.isRemovable && latestStorage.usbAvailable) {
            val freeAfter = latestStorage.usbFreeBytes + item.sizeBytes.coerceAtLeast(0L)
            "Frees ${formatBytes(item.sizeBytes)} on USB  ·  ${formatBytes(freeAfter)} free after delete"
        } else if (!item.isRemovable && latestStorage.available) {
            val freeAfter = latestStorage.freeBytes + item.sizeBytes.coerceAtLeast(0L)
            val loc = if (latestStorage.usbAvailable) " on Internal" else ""
            "Frees ${formatBytes(item.sizeBytes)}$loc  ·  ${formatBytes(freeAfter)} free after delete"
        } else {
            val loc = if (item.isRemovable) " on USB" else ""
            "Frees ${formatBytes(item.sizeBytes)}$loc"
        }
        panel.addView(TextView(this).apply {
            text = spaceText
            textSize = 13f
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setTextColor(0xFFFDE68A.toInt())
            setPadding(dp(12), dp(8), dp(12), dp(8))
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(8).toFloat()
                setColor(0xFF231D10.toInt())
                setStroke(dp(1), 0xFF4A3B19.toInt())
            }
        }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(14) })

        val btnRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.END
            clipChildren = false
            clipToPadding = false
        }

        val cancelBtn = makeActionButton("Cancel", role = ButtonRole.SECONDARY) {
            dialog.dismiss()
        }.apply {
            id = View.generateViewId()
        }
        val deleteBtn = makeActionButton("Delete", role = ButtonRole.DESTRUCTIVE) {
            dialog.dismiss()
            deleteVideo(item, nextFocusPath)
        }.apply {
            id = View.generateViewId()
        }

        cancelBtn.nextFocusRightId = deleteBtn.id
        cancelBtn.nextFocusLeftId = cancelBtn.id
        deleteBtn.nextFocusLeftId = cancelBtn.id
        deleteBtn.nextFocusRightId = deleteBtn.id

        btnRow.addView(cancelBtn, LinearLayout.LayoutParams(-2, dp(44)).apply { rightMargin = dp(12) })
        btnRow.addView(deleteBtn, LinearLayout.LayoutParams(-2, dp(44)))
        panel.addView(btnRow, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(20) })

        val wrapper = FrameLayout(this).apply {
            setPadding(dp(16), dp(16), dp(16), dp(16))
            addView(panel, FrameLayout.LayoutParams(dp(480), -2))
        }
        stopHoverPreview()
        activeDialog?.dismiss()
        activeDialog = dialog
        isDeleteDialogShowing = true
        dialog.setOnDismissListener {
            if (activeDialog === dialog) {
                activeDialog = null
                isDeleteDialogShowing = false
            }
        }
        dialog.setContentView(wrapper)
        dialog.show()
        cancelBtn.post { cancelBtn.requestFocus() }
    }

    private fun deleteVideo(item: VideoItem, nextFocusPath: String?) {
        suppressWatcherUntilMs = System.currentTimeMillis() + 2500L
        pendingDeleteItem = item
        pendingFocusAfterDeletePath = nextFocusPath

        if (item.uri == null) {
            tryDirectFileDelete(item)
            return
        }

        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                val request = MediaStore.createDeleteRequest(contentResolver, listOf(item.uri))
                startIntentSenderForResult(request.intentSender, DELETE_REQUEST, null, 0, 0, 0)
            } else {
                val rows = contentResolver.delete(item.uri, null, null)
                if (rows > 0) {
                    onDeleteSucceeded()
                } else {
                    tryDirectFileDelete(item)
                }
            }
        } catch (e: Exception) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && e is RecoverableSecurityException) {
                try {
                    startIntentSenderForResult(
                        e.userAction.actionIntent.intentSender,
                        DELETE_REQUEST,
                        null,
                        0,
                        0,
                        0
                    )
                } catch (sendErr: Exception) {
                    Toast.makeText(
                        this,
                        "Delete failed: ${sendErr.localizedMessage ?: "unknown error"}",
                        Toast.LENGTH_LONG
                    ).show()
                }
            } else {
                tryDirectFileDelete(item)
            }
        }
    }

    private fun tryDirectFileDelete(item: VideoItem) {
        val file = File(item.path)
        if (!file.exists() || file.delete()) {
            onDeleteSucceeded()
        } else {
            pendingDeleteItem = null
            pendingFocusAfterDeletePath = null
            Toast.makeText(this, "Couldn't delete this video", Toast.LENGTH_LONG).show()
        }
    }

    private fun onDeleteSucceeded() {
        suppressWatcherUntilMs = System.currentTimeMillis() + 1800L
        pendingDeleteItem?.let {
            val key = cacheKey(it)
            thumbnailCache.remove(key)
            previewCache.remove(key)
            videoMetaCache.remove(key)
            if (::tmdbStore.isInitialized) {
                val deletedCanon = canonicalKey(it.path)
                val otherCopyExists = allItems.any { other ->
                    canonicalKey(other.path) != deletedCanon &&
                        other.name.equals(it.name, ignoreCase = true) &&
                        other.sizeBytes == it.sizeBytes &&
                        File(other.path).exists()
                }
                val oldEntry = tmdbStore.findCachedForFile(it.name, it.sizeBytes)
                clearLastPlayedIfMatches(it.path, if (oldEntry != null && oldEntry.mediaType == "tv") oldEntry.tmdbId else 0)
                if (!otherCopyExists) {
                    if (oldEntry != null) {
                        if (oldEntry.artworkFile.isNotEmpty()) {
                            bgBackdropCache.remove(oldEntry.artworkFile)
                            tmdbArtCache.remove(oldEntry.artworkFile)
                            if (currentBackdropFile == oldEntry.artworkFile) {
                                scheduleBackdropFor(null, 0L, force = true)
                            }
                        }
                        if (oldEntry.posterFile.isNotEmpty()) {
                            tmdbArtCache.remove(oldEntry.posterFile)
                        }
                    }
                    tmdbStore.removeEntriesForFile(it.name, it.sizeBytes)
                }
            }
        }
        lastFocusedPath = pendingFocusAfterDeletePath
        pendingDeleteItem = null
        pendingFocusAfterDeletePath = null
        Toast.makeText(this, "Video deleted", Toast.LENGTH_SHORT).show()
        loadMoviesAsync(preserveFocus = true, forceRebuild = true)
    }

    @Deprecated("Legacy callback retained for Android TV compatibility")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == DELETE_REQUEST) {
            if (resultCode == RESULT_OK) {
                onDeleteSucceeded()
            } else {
                lastFocusedPath = pendingDeleteItem?.path
                pendingDeleteItem = null
                pendingFocusAfterDeletePath = null
            }
        }
    }

    // --- Feature 1: Live Folder Watcher (with transfer-stability debounce) ---

    private fun startFolderWatchers() {
        stopFolderWatchers()
        if (!hasReadPermission()) return
        val maxWatchers = 16
        val dirsToWatch = mutableListOf<File>()
        val watchedCanon = HashSet<String>()
        val readableRoots = discoverStorageSources()
            .map { it.moviesDir }
            .filter { it.exists() && it.isDirectory && it.canRead() }

        // Pass 1: guarantee every drive's root Movies/ folder is watched first.
        for (rootDir in readableRoots) {
            val canon = canonicalKey(rootDir.absolutePath)
            if (dirsToWatch.size < maxWatchers && watchedCanon.add(canon)) {
                dirsToWatch.add(rootDir)
            }
        }

        // Pass 2: breadth-first subfolders up to depth 2 across all drives.
        if (dirsToWatch.size < maxWatchers) {
            val queue = ArrayDeque<Pair<File, Int>>()
            for (rootDir in readableRoots) {
                queue.add(rootDir to 0)
            }
            while (queue.isNotEmpty() && dirsToWatch.size < maxWatchers) {
                val (current, depth) = queue.removeFirst()
                if (depth >= 2) continue
                val children = try {
                    current.listFiles()
                } catch (_: Exception) {
                    null
                } ?: continue
                for (child in children) {
                    if (!child.isDirectory || child.name.startsWith(".") || !child.canRead()) continue
                    val canon = canonicalKey(child.absolutePath)
                    if (dirsToWatch.size < maxWatchers && watchedCanon.add(canon)) {
                        dirsToWatch.add(child)
                        queue.add(child to (depth + 1))
                    }
                }
            }
        }
        if (dirsToWatch.isEmpty()) return

        val mask = FileObserver.CREATE or
            FileObserver.CLOSE_WRITE or
            FileObserver.MOVED_TO or
            FileObserver.MOVED_FROM or
            FileObserver.DELETE or
            FileObserver.DELETE_SELF

        for (dir in dirsToWatch) {
            val observer = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                object : FileObserver(dir, mask) {
                    override fun onEvent(event: Int, path: String?) {
                        onFolderEvent(event, path)
                    }
                }
            } else {
                @Suppress("DEPRECATION")
                object : FileObserver(dir.absolutePath, mask) {
                    override fun onEvent(event: Int, path: String?) {
                        onFolderEvent(event, path)
                    }
                }
            }
            try {
                observer.startWatching()
                folderObservers.add(observer)
            } catch (_: Exception) {
                // Ignore unwatcheable directories gracefully.
            }
        }
    }

    private fun stopFolderWatchers() {
        watcherDebounceRunnable?.let { mainHandler.removeCallbacks(it) }
        watcherDebounceRunnable = null
        watcherRetryCount = 0
        for (observer in folderObservers) {
            try {
                observer.stopWatching()
            } catch (_: Exception) {
            }
        }
        folderObservers.clear()
    }

    private fun onFolderEvent(event: Int, relPath: String?) {
        if (System.currentTimeMillis() < suppressWatcherUntilMs) return
        val isDirEvent = (event and FileObserver.DELETE_SELF) != 0
        if (!isDirEvent) {
            val name = relPath ?: return
            if (name.startsWith(".") || !isVideoFileName(name)) return
        }
        val delay = if ((event and (FileObserver.CLOSE_WRITE or FileObserver.MOVED_TO or FileObserver.DELETE or FileObserver.MOVED_FROM)) != 0) {
            800L
        } else {
            1600L
        }
        mainHandler.post {
            if (!isFinishing && !isDestroyed && !isPaused) {
                scheduleFolderWatcherCheck(delay)
            }
        }
    }

    private fun scheduleFolderWatcherCheck(delayMs: Long) {
        watcherDebounceRunnable?.let { mainHandler.removeCallbacks(it) }
        val task = Runnable {
            if (isFinishing || isDestroyed || isPaused || !hasReadPermission() || pendingDeleteItem != null) {
                return@Runnable
            }
            ioExecutor.execute {
                val diskFiles = collectAllVideoFilesOnDisk()
                val currentSizes = HashMap<String, Long>(diskFiles.size)
                var hasZeroByteNewFile = false
                for (file in diskFiles) {
                    val len = file.length().coerceAtLeast(0L)
                    currentSizes[file.absolutePath] = len
                    if (len == 0L && !lastObservedSizes.containsKey(file.absolutePath)) {
                        hasZeroByteNewFile = true
                    }
                }

                val sizesStillChanging = currentSizes != lastObservedSizes || hasZeroByteNewFile
                if (sizesStillChanging && watcherRetryCount < 60) {
                    lastObservedSizes.clear()
                    lastObservedSizes.putAll(currentSizes)
                    watcherRetryCount++
                    mainHandler.post {
                        if (!isFinishing && !isDestroyed && !isPaused) {
                            scheduleFolderWatcherCheck(1800L)
                        }
                    }
                    return@execute
                }

                watcherRetryCount = 0
                val currentKnownPaths = allItems.mapTo(HashSet()) { it.path }
                val newDiskPaths = diskFiles.map { it.absolutePath }.filter { it !in currentKnownPaths }
                val removedCount = currentKnownPaths.count { it !in currentSizes }

                if (newDiskPaths.isNotEmpty()) {
                    val completed = AtomicBoolean(false)
                    val remaining = AtomicInteger(newDiskPaths.size)
                    val finishScan = {
                        if (completed.compareAndSet(false, true)) {
                            mainHandler.post {
                                if (!isFinishing && !isDestroyed && !isPaused) {
                                    loadMoviesAsync(preserveFocus = true, forceRebuild = false)
                                    startFolderWatchers()
                                }
                            }
                        }
                    }
                    mainHandler.postDelayed({ finishScan() }, 2500L)
                    MediaScannerConnection.scanFile(
                        this@MainActivity,
                        newDiskPaths.toTypedArray(),
                        null
                    ) { _, _ ->
                        if (remaining.decrementAndGet() <= 0) {
                            finishScan()
                        }
                    }
                } else if (removedCount > 0 || currentSizes != lastObservedSizes) {
                    lastObservedSizes.clear()
                    lastObservedSizes.putAll(currentSizes)
                    mainHandler.post {
                        if (!isFinishing && !isDestroyed && !isPaused) {
                            loadMoviesAsync(preserveFocus = true, forceRebuild = false)
                            startFolderWatchers()
                        }
                    }
                }
            }
        }
        watcherDebounceRunnable = task
        mainHandler.postDelayed(task, delayMs)
    }

    // --- Feature 2: Live "Ends at" Clock ---

    private fun startEndTimeTicker() {
        mainHandler.removeCallbacks(endTimeTicker)
        mainHandler.post(endTimeTicker)
    }

    private fun setFocusedEndTime(path: String, label: TextView, durationMs: Long) {
        focusedCardPath = path
        focusedCardEndsAtLabel = label
        focusedCardDurationMs = durationMs
        label.animate().cancel()
        if (durationMs > 0L) {
            label.text = formatEndTime(durationMs)
            label.animate().alpha(1f).setDuration(160L).start()
        } else {
            label.text = ""
            label.alpha = 0f
        }
    }

    private fun clearFocusedEndTime() {
        focusedCardEndsAtLabel?.let {
            it.animate().cancel()
            it.alpha = 0f
        }
        focusedCardEndsAtLabel = null
        focusedCardDurationMs = 0L
        focusedCardPath = null
    }

    private fun updateFocusedEndTime() {
        val label = focusedCardEndsAtLabel ?: return
        val dur = focusedCardDurationMs
        if (dur <= 0L) {
            label.alpha = 0f
            return
        }
        label.text = formatEndTime(dur)
        if (label.alpha < 1f) {
            label.animate().alpha(1f).setDuration(140L).start()
        }
    }

    private fun formatEndTime(durationMs: Long): String {
        val endMs = System.currentTimeMillis() + durationMs
        val pattern = if (DateFormat.is24HourFormat(this)) "HH:mm" else "h:mm a"
        return "Ends ${SimpleDateFormat(pattern, Locale.US).format(Date(endMs))}"
    }

    // --- Feature 4: Ambient Thumbnail Glow ---

    private fun extractAmbientColor(bitmap: Bitmap): Int {
        return try {
            val w = bitmap.width
            val h = bitmap.height
            if (w < 4 || h < 4) return 0
            val cols = 12
            val rows = 8
            val hsv = FloatArray(3)
            val binWeight = FloatArray(12)
            val binR = FloatArray(12)
            val binG = FloatArray(12)
            val binB = FloatArray(12)
            var totalWeight = 0f

            for (gy in 0 until rows) {
                val py = ((gy + 0.5f) / rows * h).toInt().coerceIn(0, h - 1)
                for (gx in 0 until cols) {
                    val px = ((gx + 0.5f) / cols * w).toInt().coerceIn(0, w - 1)
                    val pixel = bitmap.getPixel(px, py)
                    Color.colorToHSV(pixel, hsv)
                    val s = hsv[1]
                    val v = hsv[2]
                    if (v < 0.16f || s < 0.18f || (v > 0.94f && s < 0.12f)) continue
                    val weight = (s * s) * v
                    val bin = ((hsv[0] / 30f).toInt()).coerceIn(0, 11)
                    binWeight[bin] += weight
                    binR[bin] += Color.red(pixel) * weight
                    binG[bin] += Color.green(pixel) * weight
                    binB[bin] += Color.blue(pixel) * weight
                    totalWeight += weight
                }
            }

            if (totalWeight <= 0.01f) {
                return 0xFF474B57.toInt()
            }
            var bestBin = 0
            for (i in 1 until 12) {
                if (binWeight[i] > binWeight[bestBin]) bestBin = i
            }
            val bw = binWeight[bestBin]
            val avg = Color.rgb(
                (binR[bestBin] / bw).toInt().coerceIn(0, 255),
                (binG[bestBin] / bw).toInt().coerceIn(0, 255),
                (binB[bestBin] / bw).toInt().coerceIn(0, 255)
            )
            Color.colorToHSV(avg, hsv)
            hsv[1] = hsv[1].coerceIn(0.38f, 0.72f)
            hsv[2] = hsv[2].coerceIn(0.46f, 0.68f)
            Color.HSVToColor(hsv)
        } catch (_: Exception) {
            0
        }
    }

    private fun scheduleAmbientColor(color: Int) {
        ambientDebounceRunnable?.let { mainHandler.removeCallbacks(it) }
        val task = Runnable {
            if (!isFinishing && !isDestroyed && !isPaused) {
                applyAmbientColor(color)
            }
        }
        ambientDebounceRunnable = task
        mainHandler.postDelayed(task, AMBIENT_DEBOUNCE_MS)
    }

    private fun applyAmbientColor(color: Int) {
        if (!::contentFrame.isInitialized || !::header.isInitialized) return
        val gen = ambientGeneration.incrementAndGet()

        headerColorAnimator?.cancel()
        headerColorAnimator = null
        currentHeaderColor = Color.TRANSPARENT
        header.setBackgroundColor(Color.TRANSPARENT)

        ambientGlowFront.animate().cancel()
        if (color == 0) {
            ambientGlowFront.background = null
            ambientGlowFront.alpha = 0f
            ambientGlowBack.animate().cancel()
            ambientGlowBack.animate()
                .alpha(0f)
                .setDuration(360L)
                .setInterpolator(focusInterpolator)
                .setListener(object : AnimatorListenerAdapter() {
                    override fun onAnimationEnd(animation: Animator) {
                        if (gen == ambientGeneration.get()) {
                            ambientGlowBack.background = null
                            ambientGlowBack.alpha = 1f
                        }
                        ambientGlowBack.animate().setListener(null)
                    }
                })
                .start()
            return
        }

        val radiusPx = maxOf(contentFrame.width, contentFrame.height, dp(720)) * 0.72f
        val glowDrawable = GradientDrawable(
            GradientDrawable.Orientation.TL_BR,
            intArrayOf(
                withAlpha(color, 0x42),
                withAlpha(color, 0x18),
                Color.TRANSPARENT
            )
        ).apply {
            gradientType = GradientDrawable.RADIAL_GRADIENT
            setGradientCenter(0.24f, 0.34f)
            gradientRadius = radiusPx
        }

        ambientGlowBack.animate().setListener(null).cancel()
        ambientGlowBack.alpha = 1f
        ambientGlowFront.animate().setListener(null).cancel()
        ambientGlowFront.background = glowDrawable
        ambientGlowFront.alpha = 0f
        ambientGlowFront.animate()
            .alpha(1f)
            .setDuration(420L)
            .setInterpolator(focusInterpolator)
            .setListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: Animator) {
                    if (gen == ambientGeneration.get() && !isFinishing && !isDestroyed) {
                        ambientGlowFront.background = null
                        ambientGlowFront.alpha = 0f
                        ambientGlowBack.background = glowDrawable
                        ambientGlowBack.alpha = 1f
                    }
                    ambientGlowFront.animate().setListener(null)
                }
            })
            .start()
    }

    private fun withAlpha(color: Int, alpha: Int): Int {
        return Color.argb(alpha.coerceIn(0, 255), Color.red(color), Color.green(color), Color.blue(color))
    }

    private fun blendColors(base: Int, tint: Int, ratio: Float): Int {
        val r = (Color.red(base) + (Color.red(tint) - Color.red(base)) * ratio).toInt().coerceIn(0, 255)
        val g = (Color.green(base) + (Color.green(tint) - Color.green(base)) * ratio).toInt().coerceIn(0, 255)
        val b = (Color.blue(base) + (Color.blue(tint) - Color.blue(base)) * ratio).toInt().coerceIn(0, 255)
        return Color.rgb(r, g, b)
    }

    private fun scheduleBackdropFor(item: VideoItem?, durationMs: Long, force: Boolean = false) {
        if (!::ambientBackdropBack.isInitialized || !::ambientBackdropFront.isInitialized) return
        val entry = if (item != null) lookupTmdbEntry(item, durationMs) else null
        val backdropFile = if (entry != null && entry.matched && entry.isBackdrop && entry.artworkFile.isNotEmpty()) {
            entry.artworkFile
        } else {
            null
        }
        val hasVisibleBackdrop = ambientBackdropBack.drawable != null && ambientBackdropBack.alpha > 0f
        if (!force && backdropFile == currentBackdropFile) return
        if (force && backdropFile == null && !hasVisibleBackdrop && currentBackdropFile == null) return
        val gen = backdropGeneration.incrementAndGet()

        if (backdropFile == null) {
            currentBackdropFile = null
            ambientGlowBack.visibility = View.VISIBLE
            ambientGlowFront.visibility = View.VISIBLE
            ambientBackdropFront.animate().setListener(null).cancel()
            ambientBackdropFront.animate()
                .alpha(0f)
                .setDuration(320L)
                .setInterpolator(focusInterpolator)
                .setListener(object : AnimatorListenerAdapter() {
                    override fun onAnimationEnd(animation: Animator) {
                        if (gen == backdropGeneration.get()) {
                            ambientBackdropFront.setImageDrawable(null)
                        }
                        ambientBackdropFront.animate().setListener(null)
                    }
                })
                .start()
            ambientBackdropBack.animate().setListener(null).cancel()
            ambientBackdropBack.animate()
                .alpha(0f)
                .setDuration(360L)
                .setInterpolator(focusInterpolator)
                .setListener(object : AnimatorListenerAdapter() {
                    override fun onAnimationEnd(animation: Animator) {
                        if (gen == backdropGeneration.get()) {
                            ambientBackdropBack.setImageDrawable(null)
                        }
                        ambientBackdropBack.animate().setListener(null)
                    }
                })
                .start()
            return
        }

        val cachedBg = bgBackdropCache.get(backdropFile)?.takeIf { !it.isRecycled }
        if (cachedBg != null) {
            currentBackdropFile = backdropFile
            crossfadeBackdrop(cachedBg, gen)
            return
        }

        val targetW = maxOf(contentFrame.width, dp(960)).coerceAtMost(1280)
        val targetH = maxOf(contentFrame.height, dp(540)).coerceAtMost(720)
        tmdbExecutor.execute {
            if (gen != backdropGeneration.get() || isFinishing || isDestroyed) return@execute
            val bmp = tmdbStore.loadArtworkBitmap(entry, targetW, targetH, Bitmap.Config.RGB_565)
                ?: return@execute
            if (!bmp.isRecycled) {
                bgBackdropCache.put(backdropFile, bmp)
            }
            mainHandler.post {
                if (gen != backdropGeneration.get() || isFinishing || isDestroyed || bmp.isRecycled) return@post
                currentBackdropFile = backdropFile
                crossfadeBackdrop(bmp, gen)
            }
        }
    }

    private fun crossfadeBackdrop(bitmap: Bitmap, gen: Int) {
        ambientBackdropBack.animate().setListener(null).cancel()
        ambientBackdropFront.animate().setListener(null).cancel()
        if (ambientBackdropBack.drawable == null || ambientBackdropBack.alpha == 0f) {
            ambientBackdropBack.setImageBitmap(bitmap)
            ambientBackdropBack.alpha = 0f
            ambientBackdropFront.setImageDrawable(null)
            ambientBackdropFront.alpha = 0f
            ambientBackdropBack.animate()
                .alpha(1f)
                .setDuration(420L)
                .setInterpolator(focusInterpolator)
                .setListener(object : AnimatorListenerAdapter() {
                    override fun onAnimationEnd(animation: Animator) {
                        if (gen == backdropGeneration.get() && currentBackdropFile != null) {
                            ambientGlowBack.visibility = View.INVISIBLE
                            ambientGlowFront.visibility = View.INVISIBLE
                        }
                        ambientBackdropBack.animate().setListener(null)
                    }
                })
                .start()
            return
        }
        ambientBackdropBack.alpha = 1f
        ambientBackdropFront.setImageBitmap(bitmap)
        ambientBackdropFront.alpha = 0f
        ambientBackdropFront.animate()
            .alpha(1f)
            .setDuration(420L)
            .setInterpolator(focusInterpolator)
            .setListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: Animator) {
                    if (gen == backdropGeneration.get() && !isFinishing && !isDestroyed && !bitmap.isRecycled) {
                        ambientBackdropBack.setImageBitmap(bitmap)
                        ambientBackdropBack.alpha = 1f
                        ambientBackdropFront.setImageDrawable(null)
                        ambientBackdropFront.alpha = 0f
                        ambientGlowBack.visibility = View.INVISIBLE
                        ambientGlowFront.visibility = View.INVISIBLE
                    }
                    ambientBackdropFront.animate().setListener(null)
                }
            })
            .start()
    }

    // --- Feature 5: Multi-Frame Hover Preview (Crossfade + Subtle Zoom) ---

    private fun stopHoverPreview() {
        previewToken.incrementAndGet()
        hoverPreviewStartRunnable?.let { mainHandler.removeCallbacks(it) }
        hoverPreviewStartRunnable = null
        hoverPreviewCycleRunnable?.let { mainHandler.removeCallbacks(it) }
        hoverPreviewCycleRunnable = null

        activePreviewAlphaAnim?.cancel()
        activePreviewAlphaAnim = null
        activePreviewScaleAnim?.cancel()
        activePreviewScaleAnim = null

        val base = activeBaseThumb
        val preview = activePreviewThumb
        val restoreBitmap = activeBaseBitmap

        activeBaseThumb = null
        activePreviewThumb = null
        activeBaseBitmap = null

        base?.let {
            it.animate().cancel()
            if (restoreBitmap != null && !restoreBitmap.isRecycled) {
                it.setImageBitmap(restoreBitmap)
            }
            it.scaleX = 1f
            it.scaleY = 1f
        }
        preview?.let {
            it.animate().cancel()
            it.animate().alpha(0f).setDuration(150L).start()
            it.scaleX = 1f
            it.scaleY = 1f
        }
    }

    private fun scheduleHoverPreview(
        item: VideoItem,
        baseThumb: ImageView,
        previewThumb: ImageView,
        durationMs: Long
    ) {
        stopHoverPreview()
        if (isTmdbMatched(item, durationMs)) {
            return
        }
        val key = cacheKey(item)
        val token = previewToken.incrementAndGet()
        activeBaseThumb = baseThumb
        activePreviewThumb = previewThumb
        activeBaseBitmap = preferredBaseBitmap(item, durationMs)

        val startTask = Runnable {
            if (token != previewToken.get() || isPaused || isDeleteDialogShowing || isFinishing || isDestroyed) {
                return@Runnable
            }
            if (baseThumb.parent == null || durationMs < MIN_PREVIEW_DURATION_MS) {
                return@Runnable
            }
            activeBaseBitmap = preferredBaseBitmap(item, durationMs)
            val cachedFrames = previewCache.get(key)
            if (cachedFrames != null && cachedFrames.isNotEmpty()) {
                val valid = cachedFrames.filter { !it.isRecycled }
                if (valid.isNotEmpty()) {
                    startPreviewCycle(token, baseThumb, previewThumb, activeBaseBitmap, valid)
                    return@Runnable
                }
            }

            val targetW = dp(376)
            val targetH = dp(212)
            previewExecutor.execute {
                if (token != previewToken.get() || isFinishing || isDestroyed) return@execute
                val extracted = extractPreviewFrames(item.path, durationMs, targetW, targetH, token)
                if (extracted.isEmpty() || token != previewToken.get()) return@execute
                previewCache.put(key, extracted)
                mainHandler.post {
                    if (token == previewToken.get() && !isPaused && !isDeleteDialogShowing && !isFinishing && !isDestroyed && baseThumb.parent != null) {
                        val primary = preferredBaseBitmap(item, durationMs)
                        activeBaseBitmap = primary
                        startPreviewCycle(token, baseThumb, previewThumb, primary, extracted)
                    }
                }
            }
        }
        hoverPreviewStartRunnable = startTask
        mainHandler.postDelayed(startTask, HOVER_PREVIEW_DELAY_MS)
    }

    private fun extractPreviewFrames(
        path: String,
        durationMs: Long,
        targetW: Int,
        targetH: Int,
        token: Int
    ): List<Bitmap> {
        val frames = mutableListOf<Bitmap>()
        val fractions = floatArrayOf(0.18f, 0.48f, 0.74f)
        val retriever = MediaMetadataRetriever()
        try {
            retriever.setDataSource(path)
            for (fraction in fractions) {
                if (token != previewToken.get() || isFinishing || isDestroyed) break
                val timeMs = (durationMs * fraction).toLong().coerceIn(0L, (durationMs - 500L).coerceAtLeast(0L))
                val frame = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
                    retriever.getScaledFrameAtTime(
                        timeMs * 1_000L,
                        MediaMetadataRetriever.OPTION_CLOSEST_SYNC,
                        targetW,
                        targetH
                    )
                } else {
                    val raw = retriever.getFrameAtTime(
                        timeMs * 1_000L,
                        MediaMetadataRetriever.OPTION_CLOSEST_SYNC
                    )
                    scaleDownIfLarge(raw, targetW, targetH)
                }
                if (frame != null && !frame.isRecycled) {
                    frames.add(frame)
                }
            }
        } catch (_: Exception) {
            // Gracefully fall back to static thumbnail if preview extraction fails.
        } finally {
            try {
                retriever.release()
            } catch (_: Exception) {
            }
        }
        return frames
    }

    private fun startPreviewCycle(
        token: Int,
        baseThumb: ImageView,
        previewThumb: ImageView,
        primaryBitmap: Bitmap?,
        previewFrames: List<Bitmap>
    ) {
        val sequence = mutableListOf<Bitmap>()
        sequence.addAll(previewFrames.filter { !it.isRecycled })
        if (primaryBitmap != null && !primaryBitmap.isRecycled) {
            sequence.add(primaryBitmap)
        }
        if (sequence.size < 2) return

        var stepIndex = 0
        var showOnPreviewLayer = true

        val cycleTask = object : Runnable {
            override fun run() {
                if (token != previewToken.get() || isPaused || isDeleteDialogShowing || isFinishing || isDestroyed || baseThumb.parent == null) {
                    return
                }
                val nextBitmap = sequence[stepIndex % sequence.size]
                if (!nextBitmap.isRecycled) {
                    activePreviewAlphaAnim?.cancel()
                    activePreviewScaleAnim?.cancel()
                    if (showOnPreviewLayer) {
                        previewThumb.animate().cancel()
                        previewThumb.setImageBitmap(nextBitmap)
                        previewThumb.scaleX = 1.0f
                        previewThumb.scaleY = 1.0f
                        previewThumb.alpha = 0f
                        activePreviewAlphaAnim = ObjectAnimator.ofFloat(previewThumb, View.ALPHA, 0f, 1f).apply {
                            duration = 420L
                            interpolator = focusInterpolator
                            start()
                        }
                        activePreviewScaleAnim = ObjectAnimator.ofPropertyValuesHolder(
                            previewThumb,
                            PropertyValuesHolder.ofFloat(View.SCALE_X, 1.0f, 1.055f),
                            PropertyValuesHolder.ofFloat(View.SCALE_Y, 1.0f, 1.055f)
                        ).apply {
                            duration = HOVER_PREVIEW_INTERVAL_MS
                            interpolator = focusInterpolator
                            start()
                        }
                    } else {
                        baseThumb.animate().cancel()
                        baseThumb.setImageBitmap(nextBitmap)
                        baseThumb.scaleX = 1.0f
                        baseThumb.scaleY = 1.0f
                        previewThumb.animate().cancel()
                        activePreviewAlphaAnim = ObjectAnimator.ofFloat(previewThumb, View.ALPHA, previewThumb.alpha, 0f).apply {
                            duration = 420L
                            interpolator = focusInterpolator
                            start()
                        }
                        activePreviewScaleAnim = ObjectAnimator.ofPropertyValuesHolder(
                            baseThumb,
                            PropertyValuesHolder.ofFloat(View.SCALE_X, 1.0f, 1.055f),
                            PropertyValuesHolder.ofFloat(View.SCALE_Y, 1.0f, 1.055f)
                        ).apply {
                            duration = HOVER_PREVIEW_INTERVAL_MS
                            interpolator = focusInterpolator
                            start()
                        }
                    }
                    showOnPreviewLayer = !showOnPreviewLayer
                }
                stepIndex++
                mainHandler.postDelayed(this, HOVER_PREVIEW_INTERVAL_MS)
            }
        }
        hoverPreviewCycleRunnable = cycleTask
        mainHandler.post(cycleTask)
    }
}
