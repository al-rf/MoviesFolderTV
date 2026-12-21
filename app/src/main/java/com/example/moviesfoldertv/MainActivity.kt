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
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Outline
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.RadialGradient
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.Drawable
import android.graphics.drawable.LayerDrawable
import android.media.MediaCodecList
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
import android.os.SystemClock
import android.os.StrictMode
import android.os.storage.StorageManager
import android.provider.MediaStore
import android.text.SpannableString
import android.text.Spanned
import android.text.TextUtils
import android.text.style.ForegroundColorSpan
import android.text.format.DateFormat
import android.util.AndroidRuntimeException
import android.util.LruCache
import android.util.Size
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewOutlineProvider
import android.view.ViewTreeObserver
import android.view.Window
import android.view.animation.AccelerateDecelerateInterpolator
import android.view.animation.PathInterpolator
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
        val cardRefs: MutableList<PosterCardRef> = mutableListOf(),
        val leftClones: MutableList<PosterCardRef> = mutableListOf(),
        val rightClones: MutableList<PosterCardRef> = mutableListOf(),
        val allPhysicalCards: MutableList<PosterCardRef> = mutableListOf(),
        var leftWrapDivider: View? = null,
        var rightWrapDivider: View? = null,
        var isCarouselEnabled: Boolean = false,
        var carouselBuiltForCount: Int = 0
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
        val glowView: View,
        val badgeLabel: TextView,
        val fallbackFooter: LinearLayout,
        val fallbackTitle: TextView,
        var borderState: Int = -1,
        var shelfIndex: Int = -1,
        var logicalGlobalIndex: Int = -1,
        val isClone: Boolean = false,
        val isRightClone: Boolean = false,
        var mirrorTarget: PosterCardRef? = null,
        val mirrorClones: MutableList<PosterCardRef> = mutableListOf(),
        var alphaTarget: Float = 1f,
        var alphaAnimator: ObjectAnimator? = null,
        var scaleTarget: Float = 1f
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
    private lateinit var categoryBarShell: LinearLayout
    private lateinit var categoryTabsRow: LinearLayout
    private lateinit var categoryTabIndicator: View
    private lateinit var shelfHost: FrameLayout
    private lateinit var storageWidget: LinearLayout
    private lateinit var headerMetaDivider: View
    private var hideStorageRunnable: Runnable? = null
    private val renderedShelves = mutableListOf<ShelfRef>()
    private val categoryTabs = mutableMapOf<ShelfCategory, TextView>()
    private val categoryTabLabels = mutableMapOf<ShelfCategory, Pair<String, String>>()
    private var visibleCategories: List<ShelfCategory> = emptyList()
    private var activeCategory: ShelfCategory = ShelfCategory.MOVIES
    private val lastSelectedInShelf = mutableMapOf<ShelfCategory, Int>()
    private lateinit var subtitle: TextView
    private lateinit var brandIconFrame: FrameLayout
    private lateinit var brandWordmark: WiesflixWordmarkView
    private lateinit var idleBrandScrim: View
    private lateinit var carouselWrapHint: TextView
    private lateinit var heroSection: LinearLayout
    private lateinit var heroTitleSlot: FrameLayout
    private lateinit var heroTitleLogo: ImageView
    private lateinit var heroTitle: TextView
    private lateinit var heroSubtitle: TextView
    private lateinit var heroMetaRow: LinearLayout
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
    private val activeRetrieverCount = AtomicInteger(0)
    @Volatile
    private var pauseRetrievers = false
    private var pendingPlayerLaunchRunnable: Runnable? = null
    private val ambientGeneration = AtomicInteger(0)
    private val backdropGeneration = AtomicInteger(0)
    private val logoGeneration = AtomicInteger(0)
    private val focusInterpolator = PathInterpolator(0.22f, 1f, 0.36f, 1f)
    private val idleEaseInterpolator = PathInterpolator(0.35f, 0.0f, 0.25f, 1.0f)
    private var backdropDebounceRunnable: Runnable? = null
    private var currentHeroKey: String? = null
    private var backdropParallaxX: Float = 0f
    private val videoMetaCache = ConcurrentHashMap<String, VideoMeta>()
    private val dirSubtitleCache = ConcurrentHashMap<String, Set<String>>()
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

    // Adaptive RGB_565 backdrop cache (6–14 MB) to eliminate thrashing during rapid browsing.
    private val bgBackdropCache: LruCache<String, Bitmap> by lazy {
        val maxKb = (Runtime.getRuntime().maxMemory() / 1024L / 10L).toInt().coerceIn(6144, 14336)
        object : LruCache<String, Bitmap>(maxKb) {
            override fun sizeOf(key: String, value: Bitmap): Int {
                return (value.allocationByteCount / 1024).coerceAtLeast(1)
            }
        }
    }

    // Compact cache for transparent TMDB title logos (Netflix-style hero wordmarks).
    private val logoCache: LruCache<String, Bitmap> by lazy {
        object : LruCache<String, Bitmap>(4096) {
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
    private var logoDebounceRunnable: Runnable? = null
    private var ensureVisibleRunnable: Runnable? = null
    private var focusLostCheckRunnable: Runnable? = null
    private var wrapHintHideRunnable: Runnable? = null
    private var carouselNormalizeRunnable: Runnable? = null
    private var carouselNormalizeTarget: PosterCardRef? = null
    private var isNormalizingCarouselFocus: Boolean = false
    private var lastFocusedPhysicalRef: PosterCardRef? = null
    private val carouselRefreshRunnables = mutableMapOf<ShelfCategory, Runnable>()
    private var cardGlowConstantState: Drawable.ConstantState? = null
    private var categoryIndicatorAnimator: ValueAnimator? = null
    private var idleShowcaseRunnable: Runnable? = null
    private var idleKenBurnsAnimator: ValueAnimator? = null
    private var isIdleShowcaseActive = false
    private var lastSelectAtMs: Long = 0L
    private var lastIsRapidScroll: Boolean = false
    private var lastBorderSelectedIdx: Int = -1
    private var lastBorderAnyFocused: Boolean = false
    private var borderStateDirty: Boolean = true
    private var lastTabStyleSignature: String = ""
    private var idleBorderConstantState: Drawable.ConstantState? = null
    private var selectedBorderConstantState: Drawable.ConstantState? = null
    private var focusedBorderConstantState: Drawable.ConstantState? = null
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
        private const val BACKDROP_REST_SCALE = 1.045f
        private const val BACKDROP_PARALLAX_DP = 22
        private const val CARD_CORNER_RADIUS_DP = 10
        private const val CARD_BORDER_OUTSET_DP = 1
        private const val CARD_GLOW_OUTSET_DP = 10
        private const val CARD_FOCUS_SCALE = 1.075f
        private const val CARD_FOCUS_ELEVATION_DP = 18
        private const val WRAP_DIVIDER_WIDTH_DP = 28
        private const val MAX_CAROUSEL_CLONES_PER_SIDE = 8
        private const val IDLE_SHOWCASE_DELAY_MS = 25_000L
        private const val TAG_TMDB_ART = "tmdb_art"
        private val SORT_LEADING_ARTICLE_REGEX = Regex("""^(the|a|an)\s+""", RegexOption.IGNORE_CASE)
        private const val TCL_PACKAGE = "com.tcl.ui_mediaCenter"
        private const val TCL_ACTIVITY = "com.tcl.common.mediaplayer.video.UI.VideoPlayerActivity"
        private val VIDEO_EXTENSIONS = setOf(
            "mp4", "mkv", "avi", "divx", "xvid", "mov", "wmv", "flv", "webm",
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
        brandWordmark.playForwardIntro(delayMs = 220L)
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

    override fun onUserInteraction() {
        super.onUserInteraction()
        if (!isIdleShowcaseActive && !isPaused && !isFinishing && !isDestroyed) {
            resetIdleShowcaseTimer()
        }
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (event.action == KeyEvent.ACTION_DOWN) {
            val isVolumeKey = event.keyCode == KeyEvent.KEYCODE_VOLUME_UP ||
                event.keyCode == KeyEvent.KEYCODE_VOLUME_DOWN ||
                event.keyCode == KeyEvent.KEYCODE_VOLUME_MUTE
            if (!isVolumeKey) {
                if (isIdleShowcaseActive) {
                    exitIdleShowcase(animate = true)
                    resetIdleShowcaseTimer()
                    return true
                }
                resetIdleShowcaseTimer()
            }
        }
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
                            val grouped = activeEntry?.isGroupedShow == true
                            showMovieInfoDialog(
                                activeItem,
                                entryNow,
                                durNow,
                                metaNow?.hasSubtitles == true,
                                showLevel = grouped,
                                episodeCount = if (grouped) activeEntry!!.items.size else 0,
                                totalSizeBytes = if (grouped) activeEntry!!.items.sumOf { it.sizeBytes } else 0L
                            )
                            return true
                        }
                    }
                    KeyEvent.KEYCODE_MEDIA_PLAY,
                    KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE -> {
                        openInTclPlayer(activeItem)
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
        pauseRetrievers = true
        mainHandler.removeCallbacks(endTimeTicker)
        stopHoverPreview()
        stopFolderWatchers()
        usbMountRunnable?.let { mainHandler.removeCallbacks(it) }
        usbMountRunnable = null
        hideStorageRunnable?.let { mainHandler.removeCallbacks(it) }
        hideStorageRunnable = null
        ambientDebounceRunnable?.let { mainHandler.removeCallbacks(it) }
        backdropDebounceRunnable?.let { mainHandler.removeCallbacks(it) }
        backdropDebounceRunnable = null
        logoDebounceRunnable?.let { mainHandler.removeCallbacks(it) }
        logoDebounceRunnable = null
        ensureVisibleRunnable?.let { mainHandler.removeCallbacks(it) }
        ensureVisibleRunnable = null
        focusLostCheckRunnable?.let { mainHandler.removeCallbacks(it) }
        focusLostCheckRunnable = null
        wrapHintHideRunnable?.let { mainHandler.removeCallbacks(it) }
        wrapHintHideRunnable = null
        carouselNormalizeRunnable?.let { mainHandler.removeCallbacks(it) }
        carouselNormalizeRunnable = null
        carouselNormalizeTarget = null
        carouselRefreshRunnables.values.forEach { mainHandler.removeCallbacks(it) }
        carouselRefreshRunnables.clear()
        lastFocusedPhysicalRef = null
        if (::carouselWrapHint.isInitialized) {
            carouselWrapHint.animate().cancel()
            carouselWrapHint.alpha = 0f
        }
        categoryIndicatorAnimator?.cancel()
        categoryIndicatorAnimator = null
        idleShowcaseRunnable?.let { mainHandler.removeCallbacks(it) }
        idleShowcaseRunnable = null
        exitIdleShowcase(animate = false)
        regroupDebounceRunnable?.let { mainHandler.removeCallbacks(it) }
        if (::ambientBackdropBack.isInitialized) ambientBackdropBack.animate().cancel()
        if (::ambientBackdropFront.isInitialized) ambientBackdropFront.animate().cancel()
        if (::tmdbStore.isInitialized) tmdbStore.flushPendingSave()
    }

    override fun onResume() {
        super.onResume()
        isPaused = false
        pauseRetrievers = false
        startEndTimeTicker()
        resetIdleShowcaseTimer()
        if (hasReadPermission()) {
            startFolderWatchers()
        }
        val forceRebuildForUsb = pendingUsbRefreshOnResume
        pendingUsbRefreshOnResume = false
        if (wasPaused || forceRebuildForUsb) {
            wasPaused = false
            if (initialScanStarted && ::shelfHost.isInitialized && hasReadPermission()) {
                loadMoviesAsync(preserveFocus = true, forceRebuild = forceRebuildForUsb)
            }
        }
    }

    override fun onDestroy() {
        scanGeneration.incrementAndGet()
        previewToken.incrementAndGet()
        pauseRetrievers = true
        pendingPlayerLaunchRunnable?.let { mainHandler.removeCallbacks(it) }
        pendingPlayerLaunchRunnable = null
        ambientGeneration.incrementAndGet()
        backdropGeneration.incrementAndGet()
        logoGeneration.incrementAndGet()
        backdropDebounceRunnable?.let { mainHandler.removeCallbacks(it) }
        backdropDebounceRunnable = null
        logoDebounceRunnable?.let { mainHandler.removeCallbacks(it) }
        logoDebounceRunnable = null
        ensureVisibleRunnable?.let { mainHandler.removeCallbacks(it) }
        ensureVisibleRunnable = null
        focusLostCheckRunnable?.let { mainHandler.removeCallbacks(it) }
        focusLostCheckRunnable = null
        wrapHintHideRunnable?.let { mainHandler.removeCallbacks(it) }
        wrapHintHideRunnable = null
        carouselNormalizeRunnable?.let { mainHandler.removeCallbacks(it) }
        carouselNormalizeRunnable = null
        carouselNormalizeTarget = null
        carouselRefreshRunnables.values.forEach { mainHandler.removeCallbacks(it) }
        carouselRefreshRunnables.clear()
        lastFocusedPhysicalRef = null
        if (::carouselWrapHint.isInitialized) {
            carouselWrapHint.animate().cancel()
            carouselWrapHint.alpha = 0f
        }
        categoryIndicatorAnimator?.cancel()
        categoryIndicatorAnimator = null
        idleShowcaseRunnable?.let { mainHandler.removeCallbacks(it) }
        idleShowcaseRunnable = null
        idleKenBurnsAnimator?.cancel()
        idleKenBurnsAnimator = null
        if (::brandWordmark.isInitialized) brandWordmark.stopAndRestore()
        stopFolderWatchers()
        usbMountRunnable?.let { mainHandler.removeCallbacks(it) }
        usbMountRunnable = null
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
        logoCache.evictAll()
        previewCache.evictAll()
        dirSubtitleCache.clear()
        if (::tmdbStore.isInitialized) tmdbStore.shutdown()
        super.onDestroy()
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        when {
            level >= TRIM_MEMORY_COMPLETE || level == TRIM_MEMORY_RUNNING_CRITICAL -> {
                previewCache.evictAll()
                logoCache.evictAll()
                bgBackdropCache.evictAll()
                thumbnailCache.evictAll()
            }
            level >= TRIM_MEMORY_BACKGROUND || level == TRIM_MEMORY_RUNNING_LOW -> {
                previewCache.evictAll()
                logoCache.trimToSize(1024)
                bgBackdropCache.trimToSize(4096)
                thumbnailCache.trimToSize(4096)
            }
            level == TRIM_MEMORY_UI_HIDDEN || level == TRIM_MEMORY_RUNNING_MODERATE -> {
                previewCache.evictAll()
                bgBackdropCache.trimToSize(6144)
            }
        }
    }

    override fun onLowMemory() {
        super.onLowMemory()
        previewCache.evictAll()
        logoCache.evictAll()
        bgBackdropCache.evictAll()
        thumbnailCache.evictAll()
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
            scaleX = BACKDROP_REST_SCALE
            scaleY = BACKDROP_REST_SCALE
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        ambientBackdropFront = ImageView(this).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            alpha = 0f
            scaleX = BACKDROP_REST_SCALE
            scaleY = BACKDROP_REST_SCALE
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

        // Soft top-left corner shade that fades in gently during idle mode so the icon & wordmark stay legible.
        idleBrandScrim = View(this).apply {
            background = GradientDrawable().apply {
                gradientType = GradientDrawable.RADIAL_GRADIENT
                gradientRadius = dp(430).toFloat()
                setGradientCenter(0.08f, 0.04f)
                colors = intArrayOf(
                    0xB809090C.toInt(),
                    0x6609090C.toInt(),
                    0x0009090C
                )
            }
            alpha = 0f
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        root.addView(idleBrandScrim, FrameLayout.LayoutParams(-1, -1))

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
            clipChildren = false
            clipToPadding = false
        }

        brandIconFrame = FrameLayout(this).apply {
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
        brandIconFrame.addView(iconView, FrameLayout.LayoutParams(-1, -1))
        header.addView(brandIconFrame, LinearLayout.LayoutParams(dp(40), dp(40)).apply { rightMargin = dp(13); gravity = Gravity.CENTER_VERTICAL })

        brandWordmark = WiesflixWordmarkView(this, brandIconFrame, mainHandler).apply {
            contentDescription = "Wiesflix"
        }
        header.addView(
            brandWordmark,
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, dp(31)).apply {
                gravity = Gravity.CENTER_VERTICAL
            }
        )

        // Spacer pushing hidden top-bar info & controls cleanly to the right edge.
        header.addView(View(this), LinearLayout.LayoutParams(0, 0, 1f))

        // Library count subtitle now lives in the hidden top bar beside the storage meters.
        subtitle = TextView(this).apply {
            text = "Scanning /sdcard/Movies…"
            textSize = 12f
            maxLines = 1
            maxWidth = dp(210)
            ellipsize = TextUtils.TruncateAt.END
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setTextColor(0xFFD4D4D8.toInt())
            gravity = Gravity.END or Gravity.CENTER_VERTICAL
            alpha = 0f
            translationY = -dp(7).toFloat()
            setShadowLayer(8f, 0f, 1f, 0xCC000000.toInt())
        }
        header.addView(
            subtitle,
            LinearLayout.LayoutParams(-2, -2).apply {
                gravity = Gravity.CENTER_VERTICAL
                leftMargin = dp(16)
                rightMargin = dp(14)
            }
        )
        headerMetaDivider = View(this).apply {
            setBackgroundColor(0x38FFFFFF)
            alpha = 0f
            translationY = -dp(7).toFloat()
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        header.addView(
            headerMetaDivider,
            LinearLayout.LayoutParams(dp(1), dp(22)).apply {
                gravity = Gravity.CENTER_VERTICAL
                rightMargin = dp(16)
            }
        )

        // Compact 3-color storage widget (hidden during browsing; revealed when navigating to header)
        storageWidget = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, 0, dp(20), 0)
            alpha = 0f
            translationY = -dp(7).toFloat()
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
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
            setTextColor(0xFFD4D4D8.toInt())
            setShadowLayer(6f, 0f, 1f, 0xCC000000.toInt())
        }
        storageUsbMoviesDot = View(this).apply { background = dotDrawable(ACCENT_GOLD) }
        storageUsbMoviesText = TextView(this).apply {
            text = "Movies —"
            textSize = 10.5f
            maxLines = 1
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setTextColor(0xFFFDE68A.toInt())
            setShadowLayer(6f, 0f, 1f, 0xCC000000.toInt())
        }
        val usbOtherDot = View(this).apply { background = dotDrawable(COLOR_OTHER_BLUE) }
        storageUsbOtherText = TextView(this).apply {
            text = "Other —"
            textSize = 10.5f
            maxLines = 1
            setTextColor(0xFF93C5FD.toInt())
            setShadowLayer(6f, 0f, 1f, 0xCC000000.toInt())
        }
        storageUsbFreeText = TextView(this).apply {
            text = ""
            textSize = 10.5f
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setTextColor(0xFFE4E4E7.toInt())
            setShadowLayer(6f, 0f, 1f, 0xCC000000.toInt())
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

        header.addView(storageWidget, LinearLayout.LayoutParams(dp(320), -2))

        refreshButton = makeActionButton("↻  Refresh", role = ButtonRole.PRIMARY) {
            scanAndRefresh(preserveFocus = false)
        }.apply {
            id = View.generateViewId()
            alpha = 0f
            translationY = -dp(7).toFloat()
            val prevFocusListener = onFocusChangeListener
            setOnFocusChangeListener { v, focused ->
                prevFocusListener?.onFocusChange(v, focused)
                setHeaderControlsVisible(focused)
            }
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
        heroTitleSlot = FrameLayout(this).apply {
            clipChildren = false
            clipToPadding = false
        }
        heroTitleLogo = ImageView(this).apply {
            scaleType = ImageView.ScaleType.FIT_START
            adjustViewBounds = true
            maxHeight = dp(76)
            maxWidth = dp(460)
            visibility = View.GONE
            alpha = 0f
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        heroTitle = TextView(this).apply {
            textSize = 32f
            letterSpacing = -0.015f
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            setTextColor(0xFFFAFAFA.toInt())
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
            setShadowLayer(14f, 0f, 3f, 0xCC000000.toInt())
        }
        heroTitleSlot.addView(
            heroTitleLogo,
            FrameLayout.LayoutParams(-2, -2, Gravity.START or Gravity.BOTTOM)
        )
        heroTitleSlot.addView(
            heroTitle,
            FrameLayout.LayoutParams(-1, -2, Gravity.START or Gravity.BOTTOM)
        )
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

        heroMetaRow = LinearLayout(this).apply {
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
            openInTclPlayer(item)
        }.apply {
            id = View.generateViewId()
            minWidth = dp(112)
        }
        heroInfoBtn = makeActionButton("Info", role = ButtonRole.SECONDARY) {
            val rowRef = renderedRows.getOrNull(selectedIndex) ?: return@makeActionButton
            val item = rowRef.item
            val metaNow = videoMetaCache[cacheKey(item)]
            val durNow = if (item.durationMs > 0L) item.durationMs else metaNow?.durationMs ?: 0L
            val entryNow = lookupTmdbEntry(item, durNow)
            if (entryNow != null && entryNow.matched) {
                val grouped = rowRef.displayEntry.isGroupedShow
                showMovieInfoDialog(
                    item,
                    entryNow,
                    durNow,
                    metaNow?.hasSubtitles == true,
                    showLevel = grouped,
                    episodeCount = if (grouped) rowRef.displayEntry.items.size else 0,
                    totalSizeBytes = if (grouped) rowRef.displayEntry.items.sumOf { it.sizeBytes } else 0L
                )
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

        heroSection.addView(heroTitleSlot, LinearLayout.LayoutParams(-1, -2))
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

        // Single active horizontal shelf above an anchored bottom category bar (Movies · TV Shows · Other).
        // Pressing UP from ANY card goes straight to its Play / Info / Episodes / Delete hero bar;
        // pressing DOWN from ANY card drops straight into the bottom category tabs.
        shelfHost = FrameLayout(this).apply {
            setBackgroundColor(Color.TRANSPARENT)
            clipChildren = true
            clipToPadding = true
            visibility = View.INVISIBLE
        }
        foreground.addView(shelfHost, LinearLayout.LayoutParams(-1, dp(216)))

        categoryBarShell = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM,
                intArrayOf(0x000B0B0D, 0x8A0B0B0D.toInt(), 0xD60B0B0D.toInt())
            )
            clipChildren = true
            clipToPadding = true
            visibility = View.INVISIBLE
        }
        categoryBarShell.addView(View(this).apply {
            setBackgroundColor(0x1EFFFFFF)
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }, LinearLayout.LayoutParams(-1, dp(1)))
        val categoryTabsHost = FrameLayout(this).apply {
            clipChildren = false
            clipToPadding = false
        }
        categoryTabsRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(30), 0, dp(30), dp(4))
            clipChildren = true
            clipToPadding = true
        }
        categoryTabIndicator = View(this).apply {
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(2).toFloat()
                setColor(ACCENT_GOLD)
            }
            alpha = 0f
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        categoryTabsHost.addView(categoryTabsRow, FrameLayout.LayoutParams(-1, dp(42)))
        categoryTabsHost.addView(
            categoryTabIndicator,
            FrameLayout.LayoutParams(dp(48), dp(2), Gravity.TOP or Gravity.START).apply {
                topMargin = -dp(1)
            }
        )
        carouselWrapHint = TextView(this).apply {
            textSize = 11f
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setTextColor(0xDDFDE68A.toInt())
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(10), dp(3), dp(10), dp(3))
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(6).toFloat()
                setColor(0xB814141A.toInt())
                setStroke(dp(1), 0x44F9BA17)
            }
            alpha = 0f
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        categoryTabsHost.addView(
            carouselWrapHint,
            FrameLayout.LayoutParams(-2, -2, Gravity.CENTER_VERTICAL or Gravity.END).apply {
                rightMargin = dp(40)
            }
        )
        categoryBarShell.addView(categoryTabsHost, LinearLayout.LayoutParams(-1, dp(42)))
        foreground.addView(categoryBarShell, LinearLayout.LayoutParams(-1, dp(43)))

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

    private fun setHeaderControlsVisible(visible: Boolean) {
        if (!::storageWidget.isInitialized || !::refreshButton.isInitialized) return
        hideStorageRunnable?.let { mainHandler.removeCallbacks(it) }
        hideStorageRunnable = null
        if (visible) {
            storageWidget.animate().cancel()
            refreshButton.animate().cancel()
            if (::subtitle.isInitialized) {
                subtitle.animate().cancel()
                subtitle.animate()
                    .alpha(1f)
                    .translationY(0f)
                    .setDuration(220L)
                    .setInterpolator(focusInterpolator)
                    .start()
            }
            if (::headerMetaDivider.isInitialized) {
                headerMetaDivider.animate().cancel()
                headerMetaDivider.animate()
                    .alpha(1f)
                    .translationY(0f)
                    .setDuration(220L)
                    .setInterpolator(focusInterpolator)
                    .start()
            }
            storageWidget.animate()
                .alpha(1f)
                .translationY(0f)
                .setDuration(220L)
                .setInterpolator(focusInterpolator)
                .start()
            refreshButton.animate()
                .alpha(1f)
                .translationY(0f)
                .setDuration(220L)
                .setInterpolator(focusInterpolator)
                .start()
        } else {
            val task = Runnable {
                if (!isFinishing && !isDestroyed &&
                    ::storageWidget.isInitialized && ::refreshButton.isInitialized &&
                    !refreshButton.hasFocus() && renderedRows.isNotEmpty()
                ) {
                    storageWidget.animate().cancel()
                    refreshButton.animate().cancel()
                    val hideY = -dp(6).toFloat()
                    if (::subtitle.isInitialized) {
                        subtitle.animate().cancel()
                        subtitle.animate()
                            .alpha(0f)
                            .translationY(hideY)
                            .setDuration(240L)
                            .setInterpolator(focusInterpolator)
                            .start()
                    }
                    if (::headerMetaDivider.isInitialized) {
                        headerMetaDivider.animate().cancel()
                        headerMetaDivider.animate()
                            .alpha(0f)
                            .translationY(hideY)
                            .setDuration(240L)
                            .setInterpolator(focusInterpolator)
                            .start()
                    }
                    storageWidget.animate()
                        .alpha(0f)
                        .translationY(hideY)
                        .setDuration(240L)
                        .setInterpolator(focusInterpolator)
                        .start()
                    refreshButton.animate()
                        .alpha(0f)
                        .translationY(hideY)
                        .setDuration(240L)
                        .setInterpolator(focusInterpolator)
                        .start()
                }
            }
            hideStorageRunnable = task
            mainHandler.postDelayed(task, 140L)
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

    private fun thumbBorderDrawable(focused: Boolean, selected: Boolean = false): Drawable {
        val strokeColor = when {
            focused -> ACCENT_GOLD
            selected -> 0x88F9BA17.toInt()
            else -> 0x26FFFFFF
        }
        val outsetPx = dp(CARD_BORDER_OUTSET_DP).toFloat()
        val strokeWidthPx = dp(if (focused) 3 else 1).toFloat()
        val cardRadiusPx = dp(CARD_CORNER_RADIUS_DP).toFloat()
        // Focused 3dp gold border wraps 1dp outside frontWrap's clipToOutline boundary so zero card
        // pixels or anti-aliasing fringes can ever poke out; idle/selected 1dp hairline sits flush
        // (0.5px overlap) on the exact same concentric corner center point.
        val outerInsetPx = if (focused) 0f else (outsetPx - 0.5f).coerceAtLeast(0f)
        val outerRadiusPx = cardRadiusPx + (outsetPx - outerInsetPx)
        val fill = if (focused) 0x0CFFFFFF else Color.TRANSPARENT
        return CardBorderDrawable(
            outerRadiusPx = outerRadiusPx,
            outerInsetPx = outerInsetPx,
            strokeWidthPx = strokeWidthPx,
            strokeColor = strokeColor,
            fillColor = fill
        )
    }

    private fun borderDrawableForState(state: Int): Drawable {
        val cached = when (state) {
            2 -> focusedBorderConstantState
            1 -> selectedBorderConstantState
            else -> idleBorderConstantState
        }
        if (cached != null) return cached.newDrawable(resources)
        val created = thumbBorderDrawable(focused = state == 2, selected = state == 1)
        when (state) {
            2 -> focusedBorderConstantState = created.constantState
            1 -> selectedBorderConstantState = created.constantState
            else -> idleBorderConstantState = created.constantState
        }
        return created
    }

    private fun glowDrawableForCard(): Drawable {
        val cached = cardGlowConstantState
        if (cached != null) return cached.newDrawable(resources)
        val created = CardGlowDrawable(
            cardRadiusPx = dp(CARD_CORNER_RADIUS_DP).toFloat(),
            glowOutsetPx = dp(CARD_GLOW_OUTSET_DP).toFloat(),
            glowColor = ACCENT_GOLD
        )
        cardGlowConstantState = created.constantState
        return created
    }

    private fun applyCardBorderAndAlpha(
        r: PosterCardRef,
        isFocused: Boolean,
        isSelected: Boolean,
        anyCardFocused: Boolean,
        rapid: Boolean
    ) {
        val desiredState = when {
            isFocused -> 2
            isSelected -> 1
            else -> 0
        }
        if (r.borderState != desiredState) {
            r.borderState = desiredState
            r.borderView.background = borderDrawableForState(desiredState)
        }
        val targetAlpha = when {
            isFocused -> 1f
            !anyCardFocused && isSelected -> 1f
            anyCardFocused -> 0.80f
            else -> 0.88f
        }
        if (kotlin.math.abs(r.cardView.alpha - targetAlpha) <= 0.01f && r.alphaTarget == targetAlpha) {
            return
        }
        if (!rapid && r.alphaAnimator != null && r.alphaTarget == targetAlpha) {
            return
        }
        // Animate alpha on its own ObjectAnimator so it NEVER cancels cardView.animate() scaleX/scaleY zoom.
        r.alphaAnimator?.cancel()
        r.alphaAnimator = null
        r.alphaTarget = targetAlpha
        if (rapid || kotlin.math.abs(r.cardView.alpha - targetAlpha) <= 0.01f) {
            r.cardView.alpha = targetAlpha
        } else {
            val anim = ObjectAnimator.ofFloat(r.cardView, View.ALPHA, r.cardView.alpha, targetAlpha).apply {
                duration = 170L
                interpolator = focusInterpolator
                addListener(object : AnimatorListenerAdapter() {
                    override fun onAnimationEnd(animation: Animator) {
                        if (r.alphaAnimator === animation) {
                            r.alphaAnimator = null
                        }
                    }

                    override fun onAnimationCancel(animation: Animator) {
                        if (r.alphaAnimator === animation) {
                            r.alphaAnimator = null
                        }
                    }
                })
            }
            r.alphaAnimator = anim
            anim.start()
        }
    }

    private fun updatePosterSelectionBorders(
        forceFull: Boolean = false,
        rapid: Boolean = false,
        knownFocusedRef: PosterCardRef? = null
    ) {
        if (renderedRows.isEmpty()) return
        val activeShelf = renderedShelves.firstOrNull { it.category == activeCategory }
        val physicalCards = if (activeShelf != null && activeShelf.allPhysicalCards.isNotEmpty()) {
            activeShelf.allPhysicalCards
        } else {
            activeShelf?.cardRefs ?: renderedRows
        }
        val anyCardFocused = if (knownFocusedRef != null) true else physicalCards.any { it.cardView.hasFocus() }
        val prevIdx = lastBorderSelectedIdx
        val canPatchOnlyTwo = !forceFull &&
            !borderStateDirty &&
            anyCardFocused == lastBorderAnyFocused &&
            prevIdx in renderedRows.indices &&
            prevIdx != selectedIndex

        if (canPatchOnlyTwo) {
            val prevRef = renderedRows[prevIdx]
            val prevFocused = prevRef !== knownFocusedRef && prevRef.cardView.hasFocus()
            if (rapid && !prevFocused && (prevRef.scaleTarget != 1f || prevRef.cardView.scaleX != 1f)) {
                animateCardFocus(prevRef, focused = false, rapid = true)
            }
            applyCardBorderAndAlpha(prevRef, prevFocused, false, anyCardFocused, rapid)
            if (selectedIndex in renderedRows.indices) {
                val curRef = renderedRows[selectedIndex]
                val curFocused = curRef === knownFocusedRef || (knownFocusedRef == null && curRef.cardView.hasFocus())
                applyCardBorderAndAlpha(curRef, curFocused, true, anyCardFocused, rapid)
            }
            if (knownFocusedRef != null && knownFocusedRef.isClone) {
                applyCardBorderAndAlpha(knownFocusedRef, true, true, anyCardFocused, rapid)
            }
        } else {
            val curSelectedRef = renderedRows.getOrNull(selectedIndex)
            for (r in physicalCards) {
                val isFocused = r === knownFocusedRef || (knownFocusedRef == null && r.cardView.hasFocus())
                val isSelected = !r.isClone && r === curSelectedRef
                applyCardBorderAndAlpha(r, isFocused, isSelected, anyCardFocused, rapid)
            }
        }
        borderStateDirty = false
        lastBorderSelectedIdx = selectedIndex
        lastBorderAnyFocused = anyCardFocused
    }

    private fun animateFocus(view: View, focused: Boolean, targetScale: Float, focusedElevationDp: Int) {
        view.animate().cancel()
        view.animate()
            .scaleX(if (focused) targetScale else 1f)
            .scaleY(if (focused) targetScale else 1f)
            .setDuration(if (focused) 185L else 150L)
            .setInterpolator(focusInterpolator)
            .start()
        view.elevation = if (focused) dp(focusedElevationDp).toFloat() else 0f
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            if (focused && focusedElevationDp >= 10) {
                view.outlineSpotShadowColor = 0xCCF9BA17.toInt()
                view.outlineAmbientShadowColor = 0x66F9BA17.toInt()
            } else {
                view.outlineSpotShadowColor = 0xFF000000.toInt()
                view.outlineAmbientShadowColor = 0xFF000000.toInt()
            }
        }
    }

    private fun animateCardFocus(
        ref: PosterCardRef,
        focused: Boolean,
        targetScale: Float = CARD_FOCUS_SCALE,
        focusedElevationDp: Int = CARD_FOCUS_ELEVATION_DP,
        rapid: Boolean = false
    ) {
        val card = ref.cardView
        val desiredScale = if (focused) targetScale else 1f
        val targetElev = if (focused) dp(focusedElevationDp).toFloat() else 0f
        // Keep elevation on the outline-less parent card solely for Z-ordering over neighbors;
        // frontWrap/borderView stay at 0f so Android's fixed center overhead spotlight never shifts
        // the yellow glow sideways on left/right cards.
        if (card.elevation != targetElev) {
            card.elevation = targetElev
        }
        if (ref.frontWrap.elevation != 0f) {
            ref.frontWrap.elevation = 0f
        }
        if (ref.borderView.elevation != 0f) {
            ref.borderView.elevation = 0f
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            val neutral = 0xFF000000.toInt()
            if (card.outlineSpotShadowColor != neutral) card.outlineSpotShadowColor = neutral
            if (card.outlineAmbientShadowColor != neutral) card.outlineAmbientShadowColor = neutral
            if (ref.frontWrap.outlineSpotShadowColor != neutral) ref.frontWrap.outlineSpotShadowColor = neutral
            if (ref.frontWrap.outlineAmbientShadowColor != neutral) ref.frontWrap.outlineAmbientShadowColor = neutral
        }
        val desiredGlowAlpha = if (focused) 1f else 0f
        if (rapid) {
            ref.glowView.animate().cancel()
            if (ref.glowView.alpha != desiredGlowAlpha) ref.glowView.alpha = desiredGlowAlpha
            card.animate().cancel()
            ref.scaleTarget = desiredScale
            if (card.scaleX != desiredScale) card.scaleX = desiredScale
            if (card.scaleY != desiredScale) card.scaleY = desiredScale
            return
        }
        if (kotlin.math.abs(ref.glowView.alpha - desiredGlowAlpha) > 0.01f) {
            ref.glowView.animate().cancel()
            ref.glowView.animate()
                .alpha(desiredGlowAlpha)
                .setDuration(if (focused) 185L else 150L)
                .setInterpolator(focusInterpolator)
                .start()
        }
        if (ref.scaleTarget == desiredScale &&
            kotlin.math.abs(card.scaleX - desiredScale) < 0.002f &&
            kotlin.math.abs(card.scaleY - desiredScale) < 0.002f
        ) {
            return
        }
        ref.scaleTarget = desiredScale
        card.animate().cancel()
        card.animate()
            .scaleX(desiredScale)
            .scaleY(desiredScale)
            .setDuration(if (focused) 185L else 150L)
            .setInterpolator(focusInterpolator)
            .start()
    }

    private fun ensureVisibleWithMargin(card: View, shelf: ShelfRef? = null, instant: Boolean = false) {
        ensureVisibleRunnable?.let { mainHandler.removeCallbacks(it) }
        ensureVisibleRunnable = null
        val scrollNow: () -> Boolean = {
            if (isFinishing || isDestroyed || card.parent == null) {
                true
            } else {
                val targetShelf = shelf
                    ?: renderedShelves.firstOrNull { it.category == activeCategory }
                val hScroll = targetShelf?.rowScroll
                val scrollWidth = hScroll?.width ?: 0
                if (hScroll != null && scrollWidth > 0 && card.width > 0) {
                    val scrollLeft = hScroll.scrollX
                    val margin = dp(48)
                    val cardLeft = card.left
                    val cardRight = card.right
                    val targetX = when {
                        cardLeft - margin < scrollLeft -> (cardLeft - margin).coerceAtLeast(0)
                        cardRight + margin > scrollLeft + scrollWidth -> (cardRight + margin - scrollWidth).coerceAtLeast(0)
                        else -> -1
                    }
                    if (targetX >= 0) {
                        if (instant) {
                            hScroll.scrollTo(targetX, 0)
                        } else {
                            hScroll.smoothScrollTo(targetX, 0)
                        }
                    }
                    true
                } else {
                    false
                }
            }
        }
        if (instant && scrollNow()) {
            return
        }
        val task = Runnable {
            ensureVisibleRunnable = null
            scrollNow()
        }
        ensureVisibleRunnable = task
        mainHandler.post(task)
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
        shelfHost.removeAllViews()
        categoryTabsRow.removeAllViews()
        categoryTabs.clear()
        categoryTabLabels.clear()
        carouselNormalizeRunnable?.let { mainHandler.removeCallbacks(it) }
        carouselNormalizeRunnable = null
        carouselNormalizeTarget = null
        carouselRefreshRunnables.values.forEach { mainHandler.removeCallbacks(it) }
        carouselRefreshRunnables.clear()
        lastFocusedPhysicalRef = null
        for (s in renderedShelves) {
            for (c in s.leftClones) {
                c.alphaAnimator?.cancel()
                c.alphaAnimator = null
                c.cardView.animate().cancel()
                c.glowView.animate().cancel()
            }
            for (c in s.rightClones) {
                c.alphaAnimator?.cancel()
                c.alphaAnimator = null
                c.cardView.animate().cancel()
                c.glowView.animate().cancel()
            }
            s.leftClones.clear()
            s.rightClones.clear()
            s.allPhysicalCards.clear()
            s.leftWrapDivider = null
            s.rightWrapDivider = null
        }
        renderedShelves.clear()
        for (r in renderedRows) {
            r.alphaAnimator?.cancel()
            r.alphaAnimator = null
            r.cardView.animate().cancel()
            r.glowView.animate().cancel()
            r.mirrorClones.clear()
        }
        renderedRows.clear()
        borderStateDirty = true
        lastBorderSelectedIdx = -1
        lastBorderAnyFocused = false
        lastTabStyleSignature = ""
        heroSection.visibility = View.GONE
        categoryBarShell.visibility = View.INVISIBLE
        shelfHost.visibility = View.INVISIBLE
        emptyStateTitle.text = "Allow media access to browse /sdcard/Movies"
        emptyStateSubtitle.text = "Select Refresh in the top right and choose Allow when prompted."
        emptyStateView.visibility = View.VISIBLE
        setHeaderControlsVisible(true)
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
            "mp4", "m4v", "f4v" -> "video/mp4"
            "mkv" -> "video/x-matroska"
            "avi" -> "video/x-msvideo"
            "divx", "xvid" -> "video/avi"
            "mov" -> "video/quicktime"
            "wmv" -> "video/x-ms-wmv"
            "flv" -> "video/x-flv"
            "webm" -> "video/webm"
            "mpg", "mpeg", "vob" -> "video/mpeg"
            "ts", "m2ts" -> "video/mp2t"
            "3gp" -> "video/3gpp"
            "ogv" -> "video/ogg"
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
            val mimeTypes = files.map { guessMimeType(it.name) }.toTypedArray()
            MediaScannerConnection.scanFile(this, paths, mimeTypes) { _, _ ->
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
        dirSubtitleCache.clear()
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
        shelfHost.removeAllViews()
        categoryTabsRow.removeAllViews()
        categoryTabs.clear()
        categoryTabLabels.clear()
        carouselNormalizeRunnable?.let { mainHandler.removeCallbacks(it) }
        carouselNormalizeRunnable = null
        carouselNormalizeTarget = null
        carouselRefreshRunnables.values.forEach { mainHandler.removeCallbacks(it) }
        carouselRefreshRunnables.clear()
        lastFocusedPhysicalRef = null
        for (s in renderedShelves) {
            for (c in s.leftClones) {
                c.alphaAnimator?.cancel()
                c.alphaAnimator = null
                c.cardView.animate().cancel()
                c.glowView.animate().cancel()
            }
            for (c in s.rightClones) {
                c.alphaAnimator?.cancel()
                c.alphaAnimator = null
                c.cardView.animate().cancel()
                c.glowView.animate().cancel()
            }
            s.leftClones.clear()
            s.rightClones.clear()
            s.allPhysicalCards.clear()
            s.leftWrapDivider = null
            s.rightWrapDivider = null
        }
        renderedShelves.clear()
        for (r in renderedRows) {
            r.alphaAnimator?.cancel()
            r.alphaAnimator = null
            r.cardView.animate().cancel()
            r.glowView.animate().cancel()
            r.mirrorClones.clear()
        }
        renderedRows.clear()
        borderStateDirty = true
        lastBorderSelectedIdx = -1
        lastBorderAnyFocused = false
        lastTabStyleSignature = ""

        if (displayEntries.isEmpty()) {
            selectedIndex = 0
            focusedRowPath = null
            visibleCategories = emptyList()
            heroSection.visibility = View.GONE
            emptyStateTitle.text = if (storage.usbAvailable) "No videos found" else "No videos in /sdcard/Movies"
            emptyStateSubtitle.text = if (storage.usbAvailable) {
                "Copy video files into Movies (internal or USB) and press Refresh."
            } else {
                "Copy video files into the Movies folder and press Refresh."
            }
            emptyStateView.visibility = View.VISIBLE
            categoryBarShell.visibility = View.INVISIBLE
            shelfHost.visibility = View.INVISIBLE
            scheduleAmbientColor(0)
            scheduleBackdropFor(null, 0L)
            setHeaderControlsVisible(true)
            refreshButton.nextFocusDownId = View.NO_ID
            refreshButton.requestFocus()
            return
        }

        heroSection.visibility = View.VISIBLE
        emptyStateView.visibility = View.GONE
        categoryBarShell.visibility = View.VISIBLE
        shelfHost.visibility = View.VISIBLE

        val retryTmdb = forceTmdbRetry
        forceTmdbRetry = false

        val groupedByCategory = displayEntries.groupBy { it.category }
        val nonEmptyCategories = listOf(ShelfCategory.MOVIES, ShelfCategory.TV, ShelfCategory.OTHER)
            .filter { !groupedByCategory[it].isNullOrEmpty() }
        visibleCategories = nonEmptyCategories

        // Preserve previously focused item's category when possible
        val targetKey = if (preserveFocus) lastFocusedPath else null
        val initialMatch = if (targetKey != null) {
            displayEntries.firstOrNull { de ->
                de.groupKey == targetKey || de.items.any { it.path == targetKey }
            }
        } else null
        activeCategory = when {
            initialMatch != null && initialMatch.category in nonEmptyCategories -> initialMatch.category
            activeCategory in nonEmptyCategories -> activeCategory
            else -> nonEmptyCategories.first()
        }

        // Build refined bottom navigation tabs (only non-empty categories shown)
        nonEmptyCategories.forEachIndexed { idx, category ->
            val entriesInShelf = groupedByCategory[category].orEmpty()
            val countText = "${entriesInShelf.size}"
            categoryTabLabels[category] = category.title to countText
            val tabView = TextView(this).apply {
                id = View.generateViewId()
                text = category.title
                textSize = 13.5f
                letterSpacing = 0.02f
                typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(10), dp(4), dp(10), dp(2))
                isFocusable = true
                isFocusableInTouchMode = true
                setShadowLayer(6f, 0f, 1f, 0xCC000000.toInt())
                setOnFocusChangeListener { _, focused ->
                    if (focused && activeCategory != category) {
                        switchActiveCategory(category, focusCards = false)
                    } else {
                        updateCategoryTabStyles()
                    }
                }
                setOnClickListener {
                    switchActiveCategory(category, focusCards = true)
                }
            }
            categoryTabs[category] = tabView
            categoryTabsRow.addView(tabView, LinearLayout.LayoutParams(-2, -1).apply {
                if (idx < nonEmptyCategories.lastIndex) rightMargin = dp(18)
            })
        }

        var globalIndex = 0
        nonEmptyCategories.forEach { category ->
            val entriesInShelf = groupedByCategory[category].orEmpty()
            val shelfBlock = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                clipChildren = true
                clipToPadding = true
                visibility = if (category == activeCategory) View.VISIBLE else View.GONE
            }
            val rowList = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(40), dp(16), dp(40), dp(16))
                clipChildren = false
                clipToPadding = false
            }
            val rowScroll = HorizontalScrollView(this).apply {
                isHorizontalScrollBarEnabled = false
                isSmoothScrollingEnabled = false
                overScrollMode = View.OVER_SCROLL_NEVER
                setBackgroundColor(Color.TRANSPARENT)
                clipChildren = true
                clipToPadding = true
                addView(rowList)
            }
            shelfBlock.addView(rowScroll, LinearLayout.LayoutParams(-1, dp(216)))

            val tabLabel = categoryTabs[category]!!
            val shelfRef = ShelfRef(
                category = category,
                container = shelfBlock,
                headerLabel = tabLabel,
                hintLabel = tabLabel,
                rowScroll = rowScroll,
                rowList = rowList
            )

            entriesInShelf.forEachIndexed { localIdx, displayEntry ->
                val ref = createPosterCard(displayEntry, globalIndex, generation, retryTmdb)
                ref.shelfIndex = localIdx
                ref.logicalGlobalIndex = globalIndex
                globalIndex++
                renderedRows.add(ref)
                shelfRef.cardRefs.add(ref)
                shelfRef.allPhysicalCards.add(ref)
                val lp = LinearLayout.LayoutParams(
                    ref.cardView.layoutParams.width,
                    dp(180)
                ).apply {
                    if (localIdx < entriesInShelf.lastIndex) rightMargin = dp(14)
                }
                rowList.addView(ref.cardView, lp)
            }

            renderedShelves.add(shelfRef)
            shelfHost.addView(shelfBlock, FrameLayout.LayoutParams(-1, -1))
            rowScroll.post {
                if (!isFinishing && !isDestroyed) {
                    refreshShelfCarouselState(shelfRef)
                }
            }
        }

        val matchIndex = if (targetKey != null) {
            renderedRows.indexOfFirst { r ->
                r.displayEntry.groupKey == targetKey || r.displayEntry.items.any { it.path == targetKey }
            }
        } else -1
        val activeShelfStartIdx = renderedShelves.firstOrNull { it.category == activeCategory }
            ?.cardRefs?.firstOrNull()?.let { firstRef -> renderedRows.indexOf(firstRef) } ?: 0
        selectedIndex = when {
            matchIndex >= 0 -> matchIndex
            else -> activeShelfStartIdx.coerceIn(0, renderedRows.lastIndex)
        }
        updateCategoryTabStyles()
        selectItem(selectedIndex, forceBackdrop = true)
        rebuildRowFocusChain()
        resetIdleShowcaseTimer()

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

    private fun buildTypographicMeta(
        widthPx: Int,
        heightPx: Int,
        releaseYear: Int = 0,
        runtimeMinutes: Int = 0,
        durationMs: Long = 0L
    ): String {
        val parts = mutableListOf<String>()
        if (releaseYear > 0) parts.add(releaseYear.toString())
        val rtLabel = formatRuntimeLabel(runtimeMinutes, durationMs)
        if (rtLabel.isNotEmpty()) parts.add(rtLabel)
        val resLabel = formatResolution(widthPx, heightPx)
        if (resLabel != null) parts.add(resLabel)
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

    private fun selectItem(
        index: Int,
        forceBackdrop: Boolean = false,
        knownFocusedRef: PosterCardRef? = null
    ): ShelfRef? {
        val ref = renderedRows.getOrNull(index) ?: return null
        val nowMs = SystemClock.uptimeMillis()
        val isRapidScroll = !forceBackdrop && lastSelectAtMs > 0L && (nowMs - lastSelectAtMs) < 170L
        lastSelectAtMs = nowMs
        lastIsRapidScroll = isRapidScroll
        selectedIndex = index
        val displayEntry = ref.displayEntry
        val categoryChanged = displayEntry.category != activeCategory
        val activeShelf = renderedShelves.firstOrNull { it.category == displayEntry.category }
            ?: renderedShelves.firstOrNull { sr -> sr.cardRefs.any { it === ref } }
        if (activeShelf != null) {
            val localIdx = if (ref.shelfIndex in activeShelf.cardRefs.indices && activeShelf.cardRefs[ref.shelfIndex] === ref) {
                ref.shelfIndex
            } else {
                activeShelf.cardRefs.indexOf(ref)
            }
            if (localIdx >= 0) {
                lastSelectedInShelf[activeShelf.category] = localIdx
                updateBackdropParallax(localIdx, activeShelf.cardRefs.size, rapid = isRapidScroll)
            }
        }
        if (categoryChanged && activeShelf != null) {
            activeCategory = activeShelf.category
            borderStateDirty = true
            for (sr in renderedShelves) {
                sr.container.visibility = if (sr.category == activeCategory) View.VISIBLE else View.GONE
            }
            updateCategoryTabStyles()
        }
        val item = displayEntry.primaryItem
        lastFocusedPath = item.path
        focusedRowPath = item.path
        val meta = videoMetaCache[cacheKey(item)]
        val dur = if (item.durationMs > 0L) item.durationMs else meta?.durationMs ?: 0L
        val resolvedEntry = lookupTmdbEntry(item, dur)
        updateHeroFor(displayEntry, preResolvedEntry = resolvedEntry, rapid = isRapidScroll)
        scheduleBackdropFor(item, dur, force = forceBackdrop, preResolvedEntry = resolvedEntry)
        val ambient = meta?.ambientColor ?: 0
        scheduleAmbientColor(if (ambient != 0) ambient else 0)
        if (displayEntry.isGroupedShow) {
            clearFocusedEndTime()
        } else {
            setFocusedEndTime(item.path, heroEndsAt, dur, rapid = isRapidScroll)
        }
        updatePosterSelectionBorders(
            forceFull = categoryChanged || forceBackdrop,
            rapid = isRapidScroll,
            knownFocusedRef = knownFocusedRef
        )
        if (categoryChanged) {
            rebuildRowFocusChain()
        } else {
            updateActiveFocusAnchors(activeShelf)
        }
        return activeShelf
    }

    private fun updateHeroFor(
        displayEntry: DisplayEntry,
        preResolvedEntry: TmdbMetadataStore.TmdbEntry? = null,
        rapid: Boolean = false
    ) {
        val item = displayEntry.primaryItem
        val meta = videoMetaCache[cacheKey(item)]
        val dur = if (item.durationMs > 0L) item.durationMs else meta?.durationMs ?: 0L
        val wPx = if (item.widthPx > 0) item.widthPx else meta?.widthPx ?: 0
        val hPx = if (item.heightPx > 0) item.heightPx else meta?.heightPx ?: 0
        val entry = preResolvedEntry ?: lookupTmdbEntry(item, dur)
        val isMatched = entry != null && entry.matched

        heroTitle.text = if (displayEntry.isGroupedShow && displayEntry.showName.isNotEmpty()) {
            displayEntry.showName
        } else if (isMatched && entry!!.displayTitle.isNotEmpty()) {
            entry.displayTitle
        } else {
            item.cleanTitle
        }

        if (displayEntry.isGroupedShow) {
            // Keep the TV show hero strictly about the series, not the first episode.
            heroSubtitle.visibility = View.GONE
        } else {
            val (subText, subIsEpisode) = subtitleTextFor(item, entry)
            if (subText.isNotEmpty()) {
                heroSubtitle.text = subText
                heroSubtitle.setTextColor(if (subIsEpisode) 0xFFFDE68A.toInt() else 0xFFA1A1AA.toInt())
                heroSubtitle.ellipsize = if (subIsEpisode) TextUtils.TruncateAt.END else TextUtils.TruncateAt.MIDDLE
                heroSubtitle.visibility = View.VISIBLE
            } else {
                heroSubtitle.visibility = View.GONE
            }
        }

        val heroMetaLine = if (displayEntry.isGroupedShow) {
            val metaParts = mutableListOf<String>()
            val showYear = if (isMatched) {
                entry!!.showYear.takeIf { it > 0 } ?: entry.year
            } else {
                0
            }
            if (showYear > 0) metaParts.add(showYear.toString())
            metaParts.add("${displayEntry.items.size} episodes")
            if (isMatched && entry!!.certification.isNotEmpty()) {
                metaParts.add(entry.certification)
            }
            if (isMatched && entry!!.genres.isNotEmpty()) {
                metaParts.add(entry.genres)
            }
            metaParts.joinToString("   ·   ")
        } else {
            val year = if (isMatched) entry!!.year else 0
            buildTypographicMeta(wPx, hPx, year, entry?.runtimeMinutes ?: 0, dur)
        }
        heroMetaText.text = heroMetaLine
        heroMetaText.visibility = if (heroMetaLine.isNotEmpty()) View.VISIBLE else View.GONE
        heroSubBadge.visibility = if (!displayEntry.isGroupedShow && meta?.hasSubtitles == true) View.VISIBLE else View.GONE
        val cue = formatTmdbCue(entry, forShow = displayEntry.isGroupedShow)
        if (cue.isNotEmpty()) {
            heroTmdbBadge.text = cue
            heroTmdbBadge.visibility = View.VISIBLE
        } else {
            heroTmdbBadge.visibility = View.GONE
        }

        val overview = if (!isMatched) {
            ""
        } else if (displayEntry.isGroupedShow) {
            entry!!.showOverview.ifEmpty { entry.overview }.trim()
        } else {
            entry!!.overview.trim()
        }
        if (overview.isNotEmpty()) {
            heroOverview.text = overview
            heroOverview.visibility = View.VISIBLE
        } else {
            heroOverview.visibility = View.GONE
        }

        heroInfoBtn.visibility = if (isMatched) View.VISIBLE else View.GONE
        heroEpisodesBtn.visibility = if (displayEntry.isGroupedShow) View.VISIBLE else View.GONE
        heroDeleteBtn.visibility = if (displayEntry.isGroupedShow) View.GONE else View.VISIBLE

        val heroKey = displayEntry.groupKey
        val entryChanged = heroKey != currentHeroKey
        currentHeroKey = heroKey
        updateHeroLogoFor(entry, fallbackTitle = heroTitle.text?.toString().orEmpty(), rapid = rapid)
        if (entryChanged) {
            animateHeroSwap(rapid = rapid)
        }
    }

    private fun resetIdleShowcaseTimer() {
        idleShowcaseRunnable?.let { mainHandler.removeCallbacks(it) }
        idleShowcaseRunnable = null
        if (isPaused || isFinishing || isDestroyed) return
        val task = Runnable {
            idleShowcaseRunnable = null
            if (canEnterIdleShowcase()) {
                enterIdleShowcase()
            } else {
                resetIdleShowcaseTimer()
            }
        }
        idleShowcaseRunnable = task
        mainHandler.postDelayed(task, IDLE_SHOWCASE_DELAY_MS)
    }

    private fun canEnterIdleShowcase(): Boolean {
        if (isPaused || isFinishing || isDestroyed || isIdleShowcaseActive) return false
        if (activeDialog != null || isDeleteDialogShowing) return false
        if (!::heroSection.isInitialized || renderedRows.isEmpty()) return false
        if (heroSection.visibility != View.VISIBLE) return false
        return true
    }

    private fun enterIdleShowcase() {
        if (isIdleShowcaseActive) return
        isIdleShowcaseActive = true
        stopHoverPreview()

        // Keep header (square app icon + WIESFLIX wordmark) gracefully visible in idle mode;
        // gently fade out only secondary header controls if they happened to be revealed.
        hideStorageRunnable?.let { mainHandler.removeCallbacks(it) }
        hideStorageRunnable = null
        val secondaryHeaderViews = listOf(subtitle, headerMetaDivider, storageWidget, refreshButton)
        for (v in secondaryHeaderViews) {
            if (v.alpha > 0.01f) {
                v.animate().cancel()
                v.animate()
                    .setStartDelay(0L)
                    .alpha(0f)
                    .setDuration(1100L)
                    .setInterpolator(idleEaseInterpolator)
                    .start()
            }
        }

        if (::idleBrandScrim.isInitialized) {
            idleBrandScrim.animate().cancel()
            idleBrandScrim.animate()
                .setStartDelay(0L)
                .alpha(0.82f)
                .setDuration(1500L)
                .setInterpolator(idleEaseInterpolator)
                .start()
        }

        // Unhurried, staggered cinema dissolve so elements drift away smoothly rather than snapping off.
        val fastDriftViews = listOf(heroActions, categoryBarShell)
        for (v in fastDriftViews) {
            v.animate().cancel()
            v.animate()
                .setStartDelay(0L)
                .alpha(0f)
                .translationY(dp(10).toFloat())
                .setDuration(1150L)
                .setInterpolator(idleEaseInterpolator)
                .start()
        }

        val textDissolveViews = listOf(heroSubtitle, heroMetaRow, heroOverview)
        for (v in textDissolveViews) {
            v.animate().cancel()
            v.animate()
                .setStartDelay(120L)
                .alpha(0f)
                .setDuration(1300L)
                .setInterpolator(idleEaseInterpolator)
                .start()
        }

        shelfHost.animate().cancel()
        shelfHost.animate()
            .setStartDelay(180L)
            .alpha(0f)
            .translationY(dp(24).toFloat())
            .setDuration(1400L)
            .setInterpolator(idleEaseInterpolator)
            .start()

        backdropScrim.animate().cancel()
        backdropScrim.animate()
            .setStartDelay(0L)
            .alpha(0.38f)
            .setDuration(1750L)
            .setInterpolator(idleEaseInterpolator)
            .start()

        // Gently glide the title logo/wordmark down to sit cleanly near the bottom-left edge.
        if (::heroTitleSlot.isInitialized) {
            val deltaY = if (heroSection.height > 0 && heroTitleSlot.bottom > 0) {
                (heroSection.height - heroTitleSlot.bottom + dp(200)).coerceAtLeast(0).toFloat()
            } else {
                dp(200).toFloat()
            }
            heroTitleSlot.animate().cancel()
            heroTitleSlot.animate()
                .setStartDelay(140L)
                .alpha(1f)
                .translationY(deltaY)
                .setDuration(1550L)
                .setInterpolator(idleEaseInterpolator)
                .start()
        }

        wrapHintHideRunnable?.let { mainHandler.removeCallbacks(it) }
        wrapHintHideRunnable = null
        if (::carouselWrapHint.isInitialized) {
            carouselWrapHint.animate().cancel()
            carouselWrapHint.alpha = 0f
        }

        // Start the calm Netflix-style WIESFLIX -> W -> erase -> write -> unfold idle loop.
        if (::brandWordmark.isInitialized) {
            brandWordmark.startIdleLoop(initialDelayMs = 2400L)
        }

        // Subtle, slow Ken Burns breathing zoom on the full-screen artwork.
        idleKenBurnsAnimator?.cancel()
        idleKenBurnsAnimator = ValueAnimator.ofFloat(BACKDROP_REST_SCALE, BACKDROP_REST_SCALE + 0.055f).apply {
            duration = 14_000L
            repeatCount = ValueAnimator.INFINITE
            repeatMode = ValueAnimator.REVERSE
            interpolator = AccelerateDecelerateInterpolator()
            addUpdateListener { anim ->
                val s = anim.animatedValue as Float
                if (::ambientBackdropBack.isInitialized && ambientBackdropBack.drawable != null) {
                    ambientBackdropBack.scaleX = s
                    ambientBackdropBack.scaleY = s
                }
                if (::ambientBackdropFront.isInitialized && ambientBackdropFront.drawable != null) {
                    ambientBackdropFront.scaleX = s
                    ambientBackdropFront.scaleY = s
                }
            }
            start()
        }
    }

    private fun exitIdleShowcase(animate: Boolean) {
        val wasActive = isIdleShowcaseActive
        isIdleShowcaseActive = false
        idleKenBurnsAnimator?.cancel()
        idleKenBurnsAnimator = null
        if (::brandWordmark.isInitialized) {
            brandWordmark.stopAndRestore()
        }
        if (!wasActive) return

        val fadeMs = if (animate) 340L else 0L
        if (::idleBrandScrim.isInitialized) {
            idleBrandScrim.animate().cancel()
            if (animate) {
                idleBrandScrim.animate()
                    .setStartDelay(0L)
                    .alpha(0f)
                    .setDuration(fadeMs)
                    .setInterpolator(focusInterpolator)
                    .start()
            } else {
                idleBrandScrim.alpha = 0f
            }
        }

        if (::refreshButton.isInitialized && refreshButton.hasFocus()) {
            setHeaderControlsVisible(true)
        }

        val chromeViews = listOf(heroSubtitle, heroMetaRow, heroOverview, heroActions, categoryBarShell)
        for (v in chromeViews) {
            v.animate().cancel()
            if (animate) {
                v.animate()
                    .setStartDelay(0L)
                    .alpha(1f)
                    .translationY(0f)
                    .setDuration(fadeMs)
                    .setInterpolator(focusInterpolator)
                    .start()
            } else {
                v.alpha = 1f
                v.translationY = 0f
            }
        }

        shelfHost.animate().cancel()
        if (animate) {
            shelfHost.animate()
                .setStartDelay(0L)
                .alpha(1f)
                .translationY(0f)
                .setDuration(fadeMs)
                .setInterpolator(focusInterpolator)
                .start()
        } else {
            shelfHost.alpha = 1f
            shelfHost.translationY = 0f
        }

        backdropScrim.animate().cancel()
        if (animate) {
            backdropScrim.animate()
                .setStartDelay(0L)
                .alpha(1f)
                .setDuration(fadeMs)
                .setInterpolator(focusInterpolator)
                .start()
        } else {
            backdropScrim.alpha = 1f
        }

        if (::heroTitleSlot.isInitialized) {
            heroTitleSlot.animate().cancel()
            if (animate) {
                heroTitleSlot.animate()
                    .setStartDelay(0L)
                    .alpha(1f)
                    .translationY(0f)
                    .setDuration(fadeMs)
                    .setInterpolator(focusInterpolator)
                    .start()
            } else {
                heroTitleSlot.alpha = 1f
                heroTitleSlot.translationY = 0f
            }
        }

        if (::ambientBackdropBack.isInitialized) {
            ambientBackdropBack.animate().cancel()
            if (animate) {
                ambientBackdropBack.animate()
                    .setStartDelay(0L)
                    .scaleX(BACKDROP_REST_SCALE)
                    .scaleY(BACKDROP_REST_SCALE)
                    .setDuration(380L)
                    .setInterpolator(focusInterpolator)
                    .start()
            } else {
                ambientBackdropBack.scaleX = BACKDROP_REST_SCALE
                ambientBackdropBack.scaleY = BACKDROP_REST_SCALE
            }
        }
        if (::ambientBackdropFront.isInitialized) {
            ambientBackdropFront.animate().cancel()
            if (animate) {
                ambientBackdropFront.animate()
                    .setStartDelay(0L)
                    .scaleX(BACKDROP_REST_SCALE)
                    .scaleY(BACKDROP_REST_SCALE)
                    .setDuration(380L)
                    .setInterpolator(focusInterpolator)
                    .start()
            } else {
                ambientBackdropFront.scaleX = BACKDROP_REST_SCALE
                ambientBackdropFront.scaleY = BACKDROP_REST_SCALE
            }
        }
    }

    private fun animateHeroSwap(rapid: Boolean) {
        val views = listOf(heroTitleSlot, heroSubtitle, heroOverview)
        for (v in views) {
            v.animate().cancel()
            v.translationY = 0f
            if (v.visibility != View.VISIBLE) {
                v.alpha = 1f
                continue
            }
            if (rapid) {
                // Keep hero text steady and instantly legible while holding Left/Right.
                v.alpha = 1f
            } else {
                // Subtle unified pure-opacity settle (no bottom-up slide or stagger).
                v.alpha = 0.45f
                v.animate()
                    .alpha(1f)
                    .setDuration(140L)
                    .setInterpolator(focusInterpolator)
                    .start()
            }
        }
    }

    private fun updateHeroLogoFor(
        entry: TmdbMetadataStore.TmdbEntry?,
        fallbackTitle: String,
        rapid: Boolean = false
    ) {
        if (!::heroTitleLogo.isInitialized || !::heroTitle.isInitialized) return
        logoDebounceRunnable?.let { mainHandler.removeCallbacks(it) }
        logoDebounceRunnable = null

        val logoFile = if (entry != null && entry.matched && entry.logoFile.isNotEmpty()) entry.logoFile else ""
        if (logoFile.isEmpty()) {
            logoGeneration.incrementAndGet()
            heroTitleLogo.animate().cancel()
            heroTitleLogo.tag = null
            heroTitleLogo.setImageDrawable(null)
            heroTitleLogo.visibility = View.GONE
            heroTitleLogo.alpha = 0f
            heroTitle.visibility = View.VISIBLE
            return
        }

        heroTitleLogo.contentDescription = fallbackTitle
        val cached = logoCache.get(logoFile)?.takeIf { !it.isRecycled }
        if (cached != null) {
            logoGeneration.incrementAndGet()
            heroTitleLogo.animate().cancel()
            heroTitleLogo.tag = logoFile
            heroTitleLogo.setImageBitmap(cached)
            heroTitleLogo.visibility = View.VISIBLE
            heroTitleLogo.alpha = 1f
            heroTitle.visibility = View.GONE
            return
        }

        // Keep crisp text title visible until the PNG wordmark finishes decoding.
        if (heroTitleLogo.tag != logoFile) {
            heroTitleLogo.animate().cancel()
            heroTitleLogo.visibility = View.GONE
            heroTitleLogo.alpha = 0f
            heroTitle.visibility = View.VISIBLE
        }

        val gen = logoGeneration.incrementAndGet()
        val reqW = dp(460)
        val reqH = dp(76)
        val decodeTask = Runnable {
            logoDebounceRunnable = null
            if (gen != logoGeneration.get() || isFinishing || isDestroyed) return@Runnable
            tmdbExecutor.execute {
                if (gen != logoGeneration.get() || isFinishing || isDestroyed) return@execute
                val bmp = tmdbStore.loadLogoBitmap(entry, reqW, reqH) ?: return@execute
                if (!bmp.isRecycled) {
                    logoCache.put(logoFile, bmp)
                }
                mainHandler.post {
                    if (gen != logoGeneration.get() || isFinishing || isDestroyed || bmp.isRecycled) return@post
                    heroTitleLogo.tag = logoFile
                    heroTitleLogo.setImageBitmap(bmp)
                    heroTitleLogo.alpha = 0f
                    heroTitleLogo.visibility = View.VISIBLE
                    heroTitle.visibility = View.GONE
                    heroTitleLogo.animate().cancel()
                    heroTitleLogo.animate()
                        .alpha(1f)
                        .setDuration(180L)
                        .setInterpolator(focusInterpolator)
                        .start()
                }
            }
        }
        if (rapid) {
            logoDebounceRunnable = decodeTask
            mainHandler.postDelayed(decodeTask, 110L)
        } else {
            decodeTask.run()
        }
    }

    private fun categoryTabDrawable(active: Boolean, focused: Boolean): LayerDrawable {
        val bgColor = if (focused) 0x22FFFFFF else if (active) 0x0CFFFFFF else Color.TRANSPARENT
        val bg = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = dp(6).toFloat()
            setColor(bgColor)
        }
        return LayerDrawable(arrayOf(bg)).apply {
            setLayerInset(0, 0, dp(6), 0, dp(3))
        }
    }

    private fun animateCategoryIndicator(animate: Boolean = true) {
        if (!::categoryTabIndicator.isInitialized || !::categoryTabsRow.isInitialized) return
        val activeTab = categoryTabs[activeCategory] ?: run {
            categoryTabIndicator.animate().cancel()
            categoryTabIndicator.alpha = 0f
            return
        }
        activeTab.post {
            if (isFinishing || isDestroyed || activeTab.parent == null || activeTab.width <= 0) return@post
            val inset = dp(10)
            val targetX = (categoryTabsRow.left + activeTab.left + inset).toFloat()
            val targetW = (activeTab.width - inset * 2).coerceAtLeast(dp(20))
            val currentLp = categoryTabIndicator.layoutParams
            val shouldSnap = !animate || categoryTabIndicator.alpha <= 0.05f
            if (shouldSnap) {
                categoryTabIndicator.animate().cancel()
                categoryTabIndicator.translationX = targetX
                currentLp.width = targetW
                categoryTabIndicator.layoutParams = currentLp
                categoryTabIndicator.animate()
                    .alpha(1f)
                    .setDuration(180L)
                    .setInterpolator(focusInterpolator)
                    .start()
            } else {
                val startW = currentLp.width.coerceAtLeast(1)
                categoryTabIndicator.animate().cancel()
                categoryTabIndicator.animate()
                    .translationX(targetX)
                    .alpha(if (activeTab.hasFocus()) 1f else 0.85f)
                    .setDuration(240L)
                    .setInterpolator(focusInterpolator)
                    .start()
                categoryIndicatorAnimator?.cancel()
                categoryIndicatorAnimator = null
                if (startW != targetW) {
                    categoryIndicatorAnimator = ValueAnimator.ofInt(startW, targetW).apply {
                        duration = 240L
                        interpolator = focusInterpolator
                        addUpdateListener { anim ->
                            val lp = categoryTabIndicator.layoutParams
                            lp.width = anim.animatedValue as Int
                            categoryTabIndicator.layoutParams = lp
                        }
                        start()
                    }
                }
            }
        }
    }

    private fun updateCategoryTabStyles(force: Boolean = false) {
        val focusedCat = visibleCategories.firstOrNull { categoryTabs[it]?.hasFocus() == true }?.name.orEmpty()
        val sig = "${activeCategory.name}|$focusedCat|${visibleCategories.joinToString(",") { "${it.name}:${categoryTabLabels[it]?.second.orEmpty()}" }}"
        if (!force && sig == lastTabStyleSignature) return
        lastTabStyleSignature = sig
        for (cat in visibleCategories) {
            val tv = categoryTabs[cat] ?: continue
            val isActive = cat == activeCategory
            val isFocused = tv.hasFocus()
            val titleColor = when {
                isFocused -> 0xFFFFFFFF.toInt()
                isActive -> 0xFFFDE68A.toInt()
                else -> 0xFFA6A6B0.toInt()
            }
            val countColor = when {
                isFocused -> 0xCCE4E4E7.toInt()
                isActive -> 0x99FDE68A.toInt()
                else -> 0x66A1A1AA.toInt()
            }
            val labelPair = categoryTabLabels[cat]
            if (labelPair != null) {
                val full = "${labelPair.first}  ${labelPair.second}"
                val spanned = SpannableString(full)
                spanned.setSpan(
                    ForegroundColorSpan(titleColor),
                    0,
                    labelPair.first.length,
                    Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
                )
                spanned.setSpan(
                    ForegroundColorSpan(countColor),
                    labelPair.first.length,
                    full.length,
                    Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
                )
                tv.text = spanned
            } else {
                tv.setTextColor(titleColor)
            }
            tv.typeface = Typeface.create(
                "sans-serif-medium",
                if (isFocused || isActive) Typeface.BOLD else Typeface.NORMAL
            )
            tv.background = categoryTabDrawable(active = isActive, focused = isFocused)
        }
        animateCategoryIndicator(animate = true)
    }

    private fun switchActiveCategory(category: ShelfCategory, focusCards: Boolean) {
        val targetShelf = renderedShelves.firstOrNull { it.category == category } ?: return
        activeCategory = category
        borderStateDirty = true
        for (sr in renderedShelves) {
            if (sr.category == category) {
                val wasHidden = sr.container.visibility != View.VISIBLE
                sr.container.visibility = View.VISIBLE
                if (wasHidden) {
                    sr.container.animate().cancel()
                    sr.container.alpha = 0f
                    sr.container.translationY = dp(10).toFloat()
                    sr.container.animate()
                        .alpha(1f)
                        .translationY(0f)
                        .setDuration(220L)
                        .setInterpolator(focusInterpolator)
                        .start()
                }
            } else {
                sr.container.animate().cancel()
                sr.container.visibility = View.GONE
            }
        }
        val remembered = (lastSelectedInShelf[category] ?: 0).coerceIn(0, targetShelf.cardRefs.lastIndex)
        val targetRef = targetShelf.cardRefs[remembered]
        val globalIdx = renderedRows.indexOf(targetRef)
        if (globalIdx >= 0) {
            selectItem(globalIdx)
        }
        updateCategoryTabStyles()
        rebuildRowFocusChain()
        targetShelf.rowScroll.post {
            if (!isFinishing && !isDestroyed) {
                refreshShelfCarouselState(targetShelf)
            }
        }
        if (focusCards) {
            targetRef.cardView.post {
                if (!isFinishing && !isDestroyed) {
                    targetRef.cardView.requestFocus()
                    ensureVisibleWithMargin(targetRef.cardView)
                }
            }
        }
    }

    private fun createWrapDivider(): View {
        return LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            isFocusable = false
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            addView(
                View(this@MainActivity).apply {
                    background = GradientDrawable(
                        GradientDrawable.Orientation.TOP_BOTTOM,
                        intArrayOf(0x00F9BA17, 0x66F9BA17, 0x00F9BA17)
                    )
                },
                LinearLayout.LayoutParams(dp(1), dp(28))
            )
            addView(
                TextView(this@MainActivity).apply {
                    text = "↻"
                    textSize = 11.5f
                    setTextColor(0xAAFFE699.toInt())
                    gravity = Gravity.CENTER
                    setPadding(0, dp(3), 0, dp(3))
                },
                LinearLayout.LayoutParams(-2, -2)
            )
            addView(
                View(this@MainActivity).apply {
                    background = GradientDrawable(
                        GradientDrawable.Orientation.TOP_BOTTOM,
                        intArrayOf(0x00F9BA17, 0x66F9BA17, 0x00F9BA17)
                    )
                },
                LinearLayout.LayoutParams(dp(1), dp(28))
            )
        }
    }

    private fun scheduleRefreshShelfCarousel(shelf: ShelfRef, delayMs: Long = 80L) {
        carouselRefreshRunnables.remove(shelf.category)?.let { mainHandler.removeCallbacks(it) }
        val task = Runnable {
            carouselRefreshRunnables.remove(shelf.category)
            if (!isFinishing && !isDestroyed && shelf.rowList.parent != null) {
                refreshShelfCarouselState(shelf)
            }
        }
        carouselRefreshRunnables[shelf.category] = task
        mainHandler.postDelayed(task, delayMs)
    }

    private fun isShelfCarouselEligible(shelf: ShelfRef): Boolean {
        val cards = shelf.cardRefs
        if (cards.size < 2) return false
        val viewportW = shelf.rowScroll.width.takeIf { it > 0 } ?: resources.displayMetrics.widthPixels
        var cardsOnlyW = shelf.rowList.paddingLeft + shelf.rowList.paddingRight + (cards.size - 1) * dp(14)
        for (r in cards) {
            val cw = r.cardView.width.takeIf { it > 0 } ?: (r.cardView.layoutParams?.width ?: dp(120))
            cardsOnlyW += cw
        }
        return cardsOnlyW > viewportW + dp(12)
    }

    private fun refreshShelfCarouselState(shelf: ShelfRef) {
        val cards = shelf.cardRefs
        if (cards.isEmpty() || shelf.rowList.parent == null) return
        val enabled = isShelfCarouselEligible(shelf)
        if (enabled && shelf.isCarouselEnabled && shelf.carouselBuiltForCount == cards.size) {
            return
        }
        if (!enabled && !shelf.isCarouselEnabled) {
            return
        }
        if (enabled) {
            attachShelfCarousel(shelf)
        } else {
            detachShelfCarousel(shelf)
        }
    }

    private fun attachShelfCarousel(shelf: ShelfRef) {
        detachShelfCarousel(shelf, rebuildChain = false, restoreScroll = false)
        val cards = shelf.cardRefs
        if (cards.size < 2) return

        val hScroll = shelf.rowScroll
        val rowList = shelf.rowList
        val realFirst = cards.first()
        val oldScrollX = hScroll.scrollX
        val oldRealFirstLeft = realFirst.cardView.left
        val hadRealLayout = realFirst.cardView.width > 0

        val cloneCount = minOf(cards.size, MAX_CAROUSEL_CLONES_PER_SIDE)
        val gapPx = dp(14)
        val dividerW = dp(WRAP_DIVIDER_WIDTH_DP)

        val leftDivider = createWrapDivider()
        val rightDivider = createWrapDivider()
        shelf.leftWrapDivider = leftDivider
        shelf.rightWrapDivider = rightDivider

        // Build right clones (movie 0..cloneCount-1) placed physically after the last movie.
        rowList.addView(
            rightDivider,
            LinearLayout.LayoutParams(dividerW, dp(180)).apply { rightMargin = gapPx }
        )
        for (i in 0 until cloneCount) {
            val realRef = cards[i]
            val clone = createPosterCard(
                displayEntry = realRef.displayEntry,
                index = realRef.logicalGlobalIndex,
                generation = scanGeneration.get(),
                forceTmdb = false,
                isClone = true,
                isRightClone = true,
                cloneOf = realRef
            )
            realRef.mirrorClones.add(clone)
            shelf.rightClones.add(clone)
            val lp = LinearLayout.LayoutParams(
                clone.cardView.layoutParams.width,
                dp(180)
            ).apply {
                if (i < cloneCount - 1) rightMargin = gapPx
            }
            rowList.addView(clone.cardView, lp)
        }

        // Build left clones (movie N-cloneCount..N-1) inserted physically before movie 0.
        var insertIdx = 0
        for (i in (cards.size - cloneCount) until cards.size) {
            val realRef = cards[i]
            val clone = createPosterCard(
                displayEntry = realRef.displayEntry,
                index = realRef.logicalGlobalIndex,
                generation = scanGeneration.get(),
                forceTmdb = false,
                isClone = true,
                isRightClone = false,
                cloneOf = realRef
            )
            realRef.mirrorClones.add(clone)
            shelf.leftClones.add(clone)
            val lp = LinearLayout.LayoutParams(
                clone.cardView.layoutParams.width,
                dp(180)
            ).apply { rightMargin = gapPx }
            rowList.addView(clone.cardView, insertIdx, lp)
            insertIdx++
        }
        rowList.addView(
            leftDivider,
            insertIdx,
            LinearLayout.LayoutParams(dividerW, dp(180)).apply { rightMargin = gapPx }
        )

        // Ensure the real last card now has the standard gap before rightDivider.
        val lastCardLp = cards.last().cardView.layoutParams as? LinearLayout.LayoutParams
        if (lastCardLp != null && lastCardLp.rightMargin != gapPx) {
            lastCardLp.rightMargin = gapPx
            cards.last().cardView.layoutParams = lastCardLp
        }

        shelf.allPhysicalCards.clear()
        shelf.allPhysicalCards.addAll(shelf.leftClones)
        shelf.allPhysicalCards.addAll(cards)
        shelf.allPhysicalCards.addAll(shelf.rightClones)
        shelf.isCarouselEnabled = true
        shelf.carouselBuiltForCount = cards.size

        // Estimate the left prefix offset immediately so even pre-layout focus feels seamless.
        var leftPrefixPx = dividerW + gapPx
        for (c in shelf.leftClones) {
            leftPrefixPx += (c.cardView.layoutParams?.width ?: dp(120)) + gapPx
        }
        if (hadRealLayout) {
            hScroll.scrollTo((oldScrollX + leftPrefixPx).coerceAtLeast(0), 0)
        }

        // Exact post-layout correction so real(0) stays on the EXACT same pixel with 0px shift.
        val vto = rowList.viewTreeObserver
        if (vto.isAlive) {
            vto.addOnGlobalLayoutListener(object : ViewTreeObserver.OnGlobalLayoutListener {
                override fun onGlobalLayout() {
                    val currentVto = rowList.viewTreeObserver
                    if (currentVto.isAlive) {
                        currentVto.removeOnGlobalLayoutListener(this)
                    }
                    if (isFinishing || isDestroyed || !shelf.isCarouselEnabled || realFirst.cardView.parent == null) {
                        return
                    }
                    if (hadRealLayout) {
                        val deltaX = realFirst.cardView.left - oldRealFirstLeft
                        val exactX = (oldScrollX + deltaX).coerceIn(0, (rowList.width - hScroll.width).coerceAtLeast(0))
                        hScroll.scrollTo(exactX, 0)
                    } else {
                        val remembered = (lastSelectedInShelf[shelf.category] ?: 0).coerceIn(0, cards.lastIndex)
                        val targetCard = cards[remembered].cardView
                        val margin = rowList.paddingLeft
                        val viewW = hScroll.width
                        val targetX = if (viewW > 0 && targetCard.width > 0) {
                            (targetCard.left - margin).coerceIn(0, (rowList.width - viewW).coerceAtLeast(0))
                        } else {
                            (realFirst.cardView.left - rowList.paddingLeft).coerceAtLeast(0)
                        }
                        hScroll.scrollTo(targetX, 0)
                    }
                }
            })
        }

        rebuildRowFocusChain()
    }

    private fun detachShelfCarousel(
        shelf: ShelfRef,
        rebuildChain: Boolean = true,
        restoreScroll: Boolean = true
    ) {
        if (carouselNormalizeTarget != null &&
            (shelf.leftClones.contains(carouselNormalizeTarget) || shelf.rightClones.contains(carouselNormalizeTarget))
        ) {
            carouselNormalizeRunnable?.let { mainHandler.removeCallbacks(it) }
            carouselNormalizeRunnable = null
            carouselNormalizeTarget = null
        }

        val rowList = shelf.rowList
        val hScroll = shelf.rowScroll
        val focusedClone = (shelf.leftClones + shelf.rightClones).firstOrNull { it.cardView.hasFocus() }
        if (focusedClone != null) {
            val realTarget = focusedClone.mirrorTarget
            if (realTarget != null && realTarget.cardView.parent != null) {
                isNormalizingCarouselFocus = true
                try {
                    snapCardVisualState(focusedClone, focused = false, selected = false, anyCardFocused = true)
                    snapCardVisualState(realTarget, focused = true, selected = true, anyCardFocused = true)
                    realTarget.cardView.requestFocus()
                    lastFocusedPhysicalRef = realTarget
                } finally {
                    isNormalizingCarouselFocus = false
                }
            }
        }

        for (c in shelf.leftClones) {
            c.alphaAnimator?.cancel()
            c.alphaAnimator = null
            c.cardView.animate().cancel()
            c.glowView.animate().cancel()
            c.mirrorTarget?.mirrorClones?.remove(c)
            rowList.removeView(c.cardView)
        }
        for (c in shelf.rightClones) {
            c.alphaAnimator?.cancel()
            c.alphaAnimator = null
            c.cardView.animate().cancel()
            c.glowView.animate().cancel()
            c.mirrorTarget?.mirrorClones?.remove(c)
            rowList.removeView(c.cardView)
        }
        shelf.leftWrapDivider?.let { rowList.removeView(it) }
        shelf.rightWrapDivider?.let { rowList.removeView(it) }
        shelf.leftClones.clear()
        shelf.rightClones.clear()
        shelf.leftWrapDivider = null
        shelf.rightWrapDivider = null
        shelf.isCarouselEnabled = false
        shelf.carouselBuiltForCount = 0

        val lastCard = shelf.cardRefs.lastOrNull()
        val lastLp = lastCard?.cardView?.layoutParams as? LinearLayout.LayoutParams
        if (lastLp != null && lastLp.rightMargin != 0) {
            lastLp.rightMargin = 0
            lastCard.cardView.layoutParams = lastLp
        }

        shelf.allPhysicalCards.clear()
        shelf.allPhysicalCards.addAll(shelf.cardRefs)

        if (restoreScroll) {
            hScroll.scrollTo(0, 0)
        }
        if (rebuildChain) {
            rebuildRowFocusChain()
        }
    }

    private fun snapCardVisualState(
        ref: PosterCardRef,
        focused: Boolean,
        selected: Boolean,
        anyCardFocused: Boolean
    ) {
        val desiredState = when {
            focused -> 2
            selected -> 1
            else -> 0
        }
        if (ref.borderState != desiredState) {
            ref.borderState = desiredState
            ref.borderView.background = borderDrawableForState(desiredState)
        }
        val targetAlpha = when {
            focused -> 1f
            !anyCardFocused && selected -> 1f
            anyCardFocused -> 0.80f
            else -> 0.88f
        }
        ref.alphaAnimator?.cancel()
        ref.alphaAnimator = null
        ref.alphaTarget = targetAlpha
        ref.cardView.alpha = targetAlpha

        val desiredScale = if (focused) CARD_FOCUS_SCALE else 1f
        ref.cardView.animate().cancel()
        ref.scaleTarget = desiredScale
        ref.cardView.scaleX = desiredScale
        ref.cardView.scaleY = desiredScale

        val desiredElev = if (focused) dp(CARD_FOCUS_ELEVATION_DP).toFloat() else 0f
        ref.cardView.elevation = desiredElev
        ref.frontWrap.elevation = 0f
        ref.borderView.elevation = 0f

        ref.glowView.animate().cancel()
        ref.glowView.alpha = if (focused) 1f else 0f
    }

    private fun scheduleCarouselNormalize(shelf: ShelfRef, cloneRef: PosterCardRef, rapid: Boolean) {
        carouselNormalizeRunnable?.let { mainHandler.removeCallbacks(it) }
        carouselNormalizeRunnable = null
        carouselNormalizeTarget = cloneRef

        val posInClones = if (cloneRef.isRightClone) {
            shelf.rightClones.indexOf(cloneRef)
        } else {
            shelf.leftClones.indexOf(cloneRef)
        }
        val nearOuterEdge = if (cloneRef.isRightClone) {
            posInClones >= (shelf.rightClones.size - 2)
        } else {
            posInClones in 0..1
        }

        val task = Runnable {
            carouselNormalizeRunnable = null
            carouselNormalizeTarget = null
            normalizeCloneToReal(shelf, cloneRef)
        }
        carouselNormalizeRunnable = task
        if (rapid || nearOuterEdge) {
            mainHandler.post(task)
        } else {
            mainHandler.postDelayed(task, 260L)
        }
    }

    private fun normalizeCloneToReal(shelf: ShelfRef, cloneRef: PosterCardRef) {
        if (isFinishing || isDestroyed || !shelf.isCarouselEnabled || !cloneRef.isClone) return
        val realRef = cloneRef.mirrorTarget ?: return
        if (cloneRef.cardView.parent == null || realRef.cardView.parent == null) return
        if (!cloneRef.cardView.hasFocus() && currentFocus !== cloneRef.cardView) return
        val hScroll = shelf.rowScroll
        val rowList = shelf.rowList
        if (hScroll.width <= 0 || cloneRef.cardView.width <= 0 || realRef.cardView.width <= 0) return

        val deltaX = realRef.cardView.left - cloneRef.cardView.left
        val maxScroll = (rowList.width - hScroll.width).coerceAtLeast(0)
        val targetScrollX = (hScroll.scrollX + deltaX).coerceIn(0, maxScroll)

        ensureVisibleRunnable?.let { mainHandler.removeCallbacks(it) }
        ensureVisibleRunnable = null

        isNormalizingCarouselFocus = true
        try {
            // Shift scrollX FIRST so realRef occupies the exact screen pixel cloneRef just stood on,
            // preventing HorizontalScrollView.requestChildFocus from triggering any auto-scroll.
            hScroll.scrollTo(targetScrollX, 0)
            snapCardVisualState(cloneRef, focused = false, selected = false, anyCardFocused = true)
            snapCardVisualState(realRef, focused = true, selected = true, anyCardFocused = true)
            realRef.cardView.requestFocus()
            if (hScroll.scrollX != targetScrollX) {
                hScroll.scrollTo(targetScrollX, 0)
            }
            lastFocusedPhysicalRef = realRef
            lastBorderSelectedIdx = realRef.logicalGlobalIndex
            lastBorderAnyFocused = true
            borderStateDirty = false
        } finally {
            isNormalizingCarouselFocus = false
        }
    }

    private fun showCarouselWrapHint(toStart: Boolean) {
        if (!::carouselWrapHint.isInitialized) return
        wrapHintHideRunnable?.let { mainHandler.removeCallbacks(it) }
        wrapHintHideRunnable = null
        carouselWrapHint.text = if (toStart) "↻  Back to start" else "↻  Jumped to end"
        carouselWrapHint.animate().cancel()
        if (carouselWrapHint.alpha < 0.99f) {
            carouselWrapHint.animate()
                .alpha(1f)
                .setDuration(140L)
                .setInterpolator(focusInterpolator)
                .start()
        }
        val hideTask = Runnable {
            wrapHintHideRunnable = null
            if (!isFinishing && !isDestroyed && ::carouselWrapHint.isInitialized) {
                carouselWrapHint.animate().cancel()
                carouselWrapHint.animate()
                    .alpha(0f)
                    .setDuration(420L)
                    .setInterpolator(idleEaseInterpolator)
                    .start()
            }
        }
        wrapHintHideRunnable = hideTask
        mainHandler.postDelayed(hideTask, 1050L)
    }

    private fun updateActiveFocusAnchors(shelf: ShelfRef?) {
        if (renderedRows.isEmpty()) return
        val activeShelf = shelf ?: renderedShelves.firstOrNull { it.category == activeCategory } ?: return
        if (activeShelf.cardRefs.isEmpty()) return
        val remembered = (lastSelectedInShelf[activeShelf.category] ?: 0).coerceIn(0, activeShelf.cardRefs.lastIndex)
        val activeCardId = activeShelf.cardRefs[remembered].cardView.id
        heroPlayBtn.nextFocusDownId = activeCardId
        if (heroInfoBtn.visibility == View.VISIBLE) {
            heroInfoBtn.nextFocusDownId = activeCardId
        }
        val trailingBtn = if (heroEpisodesBtn.visibility == View.VISIBLE) heroEpisodesBtn else heroDeleteBtn
        trailingBtn.nextFocusDownId = activeCardId
        categoryTabs[activeShelf.category]?.nextFocusUpId = activeCardId
    }

    private fun rebuildRowFocusChain() {
        if (renderedRows.isEmpty()) {
            refreshButton.nextFocusDownId = View.NO_ID
            return
        }
        val activeShelf = renderedShelves.firstOrNull { it.category == activeCategory }
            ?: renderedShelves.firstOrNull()
        val activeTab = activeShelf?.let { categoryTabs[it.category] }
        val activeCard = activeShelf?.let { s ->
            val remembered = (lastSelectedInShelf[s.category] ?: 0).coerceIn(0, s.cardRefs.lastIndex)
            s.cardRefs[remembered].cardView
        } ?: renderedRows.first().cardView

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

        for (tIdx in visibleCategories.indices) {
            val cat = visibleCategories[tIdx]
            val tab = categoryTabs[cat] ?: continue
            val prevTab = visibleCategories.getOrNull(tIdx - 1)?.let { categoryTabs[it] }
            val nextTab = visibleCategories.getOrNull(tIdx + 1)?.let { categoryTabs[it] }
            val shelfForTab = renderedShelves.firstOrNull { it.category == cat }
            val rememberedCard = shelfForTab?.let { s ->
                val rem = (lastSelectedInShelf[cat] ?: 0).coerceIn(0, s.cardRefs.lastIndex)
                s.cardRefs[rem].cardView
            } ?: activeCard
            tab.nextFocusUpId = rememberedCard.id
            tab.nextFocusDownId = tab.id
            tab.nextFocusLeftId = prevTab?.id ?: tab.id
            tab.nextFocusRightId = nextTab?.id ?: tab.id
        }

        // Pressing UP from ANY card goes directly to Play / Info / Episodes / Delete for that exact item;
        // pressing DOWN drops straight to the bottom category tabs to switch between Movies / TV Shows / Other.
        for (shelf in renderedShelves) {
            val physical = if (shelf.allPhysicalCards.isNotEmpty()) shelf.allPhysicalCards else shelf.cardRefs
            if (physical.isEmpty()) continue
            val downTabId = categoryTabs[shelf.category]?.id ?: activeTab?.id
            for (i in physical.indices) {
                val card = physical[i].cardView
                card.nextFocusUpId = heroPlayBtn.id
                card.nextFocusDownId = downTabId ?: card.id
                card.nextFocusLeftId = if (i > 0) physical[i - 1].cardView.id else card.id
                card.nextFocusRightId = if (i < physical.lastIndex) physical[i + 1].cardView.id else card.id
            }
        }
    }

    private fun formatTmdbCue(entry: TmdbMetadataStore.TmdbEntry?, forShow: Boolean = false): String {
        if (entry == null || !entry.matched) return ""
        val avg = if (forShow && entry.showVoteAverage > 0.0) entry.showVoteAverage else entry.voteAverage
        return if (avg > 0.0) {
            String.format(Locale.US, "★ %.1f", avg)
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
        if (mins <= 0) {
            val secs = (fallbackDurationMs / 1000L).toInt()
            return if (secs > 0) "${secs}s" else ""
        }
        val h = mins / 60
        val m = mins % 60
        return when {
            h > 0 && m > 0 -> "${h}h ${m}m"
            h > 0 -> "${h}h"
            else -> "${m}m"
        }
    }

    private fun mirrorBadgeToClones(realRef: PosterCardRef) {
        if (realRef.isClone || realRef.mirrorClones.isEmpty()) return
        val txt = realRef.badgeLabel.text
        val color = realRef.badgeLabel.currentTextColor
        val vis = realRef.badgeLabel.visibility
        for (clone in realRef.mirrorClones) {
            clone.badgeLabel.text = txt
            clone.badgeLabel.setTextColor(color)
            clone.badgeLabel.visibility = vis
        }
    }

    private fun mirrorArtworkToClones(realRef: PosterCardRef, bitmap: Bitmap) {
        if (realRef.isClone || realRef.mirrorClones.isEmpty() || bitmap.isRecycled) return
        val artTag = realRef.thumb.tag
        for (clone in realRef.mirrorClones) {
            clone.thumb.tag = artTag
            clone.thumb.animate().cancel()
            clone.thumb.setImageBitmap(bitmap)
            clone.thumb.alpha = 1f
        }
    }

    private fun updateCardBadge(ref: PosterCardRef, durationMs: Long) {
        val displayEntry = ref.displayEntry
        if (displayEntry.isGroupedShow) {
            ref.badgeLabel.text = "${displayEntry.items.size} eps"
            ref.badgeLabel.setTextColor(0xFFFDE68A.toInt())
            ref.badgeLabel.visibility = View.VISIBLE
            mirrorBadgeToClones(ref)
            return
        }
        val tmdb = lookupTmdbEntry(ref.item, durationMs)
        if (tmdb != null && tmdb.matched && tmdb.mediaType == "tv" && tmdb.seasonNumber > 0 && tmdb.episodeNumber > 0) {
            ref.badgeLabel.text = if (tmdb.endEpisode > tmdb.episodeNumber) "S${tmdb.seasonNumber} E${tmdb.episodeNumber}–${tmdb.endEpisode}" else "S${tmdb.seasonNumber} E${tmdb.episodeNumber}"
            ref.badgeLabel.setTextColor(0xFFFDE68A.toInt())
            ref.badgeLabel.visibility = View.VISIBLE
            mirrorBadgeToClones(ref)
            return
        }
        // Movie and personal video runtimes live in the Hero metadata bar, not on the card corner.
        ref.badgeLabel.visibility = View.GONE
        mirrorBadgeToClones(ref)
    }

    private fun createPosterCard(
        displayEntry: DisplayEntry,
        index: Int,
        generation: Int,
        forceTmdb: Boolean,
        isClone: Boolean = false,
        isRightClone: Boolean = false,
        cloneOf: PosterCardRef? = null
    ): PosterCardRef {
        val item = displayEntry.primaryItem
        val cachedMeta = videoMetaCache[cacheKey(item)]
        val effectiveDuration = if (item.durationMs > 0L) item.durationMs else cachedMeta?.durationMs ?: 0L
        val cachedTmdb = lookupTmdbEntry(item, effectiveDuration)
        val hasPosterMode = if (cloneOf != null) {
            cloneOf.fallbackFooter.visibility == View.GONE
        } else {
            cachedTmdb != null && cachedTmdb.matched && cachedTmdb.posterFile.isNotEmpty()
        }
        val isGrouped = displayEntry.isGroupedShow
        val frontWidth = if (cloneOf != null) {
            cloneOf.frontWrap.layoutParams?.width?.takeIf { it > 0 } ?: if (hasPosterMode) dp(120) else dp(208)
        } else {
            if (hasPosterMode) dp(120) else dp(208)
        }
        val outerWidth = if (isGrouped) frontWidth + dp(8) else frontWidth

        val card = FrameLayout(this).apply {
            id = View.generateViewId()
            layoutParams = LinearLayout.LayoutParams(outerWidth, dp(180))
            isFocusable = true
            isFocusableInTouchMode = true
            clipChildren = false
            clipToPadding = false
        }

        val cardOuterRadiusPx = dp(CARD_CORNER_RADIUS_DP).toFloat()
        val stackStrokeCornerPx = (cardOuterRadiusPx - dp(1) * 0.5f).coerceAtLeast(0f)

        // Perfectly symmetric, hardware-rendered warm gold glow centered behind the card.
        // Replaces Android's directional overhead-spotlight elevation shadow (which drifted sideways).
        val glowOutsetPx = dp(CARD_GLOW_OUTSET_DP)
        val glowView = View(this).apply {
            background = glowDrawableForCard()
            outlineProvider = null
            alpha = 0f
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        card.addView(
            glowView,
            FrameLayout.LayoutParams(
                frontWidth + glowOutsetPx * 2,
                dp(180) + glowOutsetPx * 2,
                Gravity.BOTTOM or Gravity.START
            ).apply {
                leftMargin = -glowOutsetPx
                bottomMargin = -glowOutsetPx
            }
        )

        // Subtle Netflix-style peeking cards behind a stacked TV show poster.
        val stackBack2 = View(this).apply {
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = stackStrokeCornerPx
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
                cornerRadius = stackStrokeCornerPx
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
                cornerRadius = cardOuterRadiusPx
                setColor(0xD9141418.toInt())
            }
            outlineProvider = object : ViewOutlineProvider() {
                override fun getOutline(view: View, outline: Outline) {
                    outline.setRoundRect(0, 0, view.width, view.height, cardOuterRadiusPx)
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

        card.addView(frontWrap, FrameLayout.LayoutParams(frontWidth, dp(180), Gravity.BOTTOM or Gravity.START))

        val borderOutsetPx = dp(CARD_BORDER_OUTSET_DP)
        val borderView = View(this).apply {
            background = borderDrawableForState(0)
            outlineProvider = null
            translationZ = 1f
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        card.addView(
            borderView,
            FrameLayout.LayoutParams(
                frontWidth + borderOutsetPx * 2,
                dp(180) + borderOutsetPx * 2,
                Gravity.BOTTOM or Gravity.START
            ).apply {
                leftMargin = -borderOutsetPx
                bottomMargin = -borderOutsetPx
            }
        )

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
            glowView = glowView,
            badgeLabel = badgeLabel,
            fallbackFooter = fallbackFooter,
            fallbackTitle = fallbackTitle,
            borderState = 0,
            logicalGlobalIndex = index,
            isClone = isClone,
            isRightClone = isRightClone,
            mirrorTarget = cloneOf
        )

        if (cloneOf != null) {
            fallbackTitle.text = cloneOf.fallbackTitle.text
            thumb.contentDescription = cloneOf.thumb.contentDescription
            badgeLabel.text = cloneOf.badgeLabel.text
            badgeLabel.setTextColor(cloneOf.badgeLabel.currentTextColor)
            badgeLabel.visibility = cloneOf.badgeLabel.visibility
            thumb.tag = cloneOf.thumb.tag
            val srcBitmap = (cloneOf.thumb.drawable as? BitmapDrawable)?.bitmap
            if (srcBitmap != null && !srcBitmap.isRecycled) {
                thumb.setImageBitmap(srcBitmap)
                thumb.alpha = 1f
            }
        } else {
            updateCardBadge(ref, effectiveDuration)
        }

        card.setOnClickListener {
            if (displayEntry.isGroupedShow) {
                showEpisodesDialog(displayEntry)
            } else {
                openInTclPlayer(displayEntry.primaryItem)
            }
        }
        card.setOnFocusChangeListener { _, focused ->
            if (isNormalizingCarouselFocus) return@setOnFocusChangeListener
            if (focused) {
                focusLostCheckRunnable?.let { mainHandler.removeCallbacks(it) }
                focusLostCheckRunnable = null
                carouselNormalizeRunnable?.let { mainHandler.removeCallbacks(it) }
                carouselNormalizeRunnable = null
                carouselNormalizeTarget = null

                val prevPhysical = lastFocusedPhysicalRef
                lastFocusedPhysicalRef = ref
                if (prevPhysical != null && !prevPhysical.isClone && ref.isClone) {
                    showCarouselWrapHint(toStart = ref.isRightClone)
                }

                // Run selectItem first so lastIsRapidScroll reflects this keypress before zoom/scroll run.
                val logicalIdx = if (ref.logicalGlobalIndex >= 0) ref.logicalGlobalIndex else index
                val shelfNow = selectItem(logicalIdx, knownFocusedRef = ref)
                animateCardFocus(ref, focused = true, rapid = lastIsRapidScroll)
                ensureVisibleWithMargin(card, shelf = shelfNow, instant = lastIsRapidScroll)
                if (!ref.isClone) {
                    val metaNow = videoMetaCache[cacheKey(item)]
                    val durNow = if (item.durationMs > 0L) item.durationMs else metaNow?.durationMs ?: 0L
                    if (!lastIsRapidScroll && !isTmdbMatched(item, durNow)) {
                        scheduleHoverPreview(item, thumb, previewThumb, durNow)
                    } else {
                        stopHoverPreview()
                    }
                } else {
                    stopHoverPreview()
                    if (shelfNow != null && shelfNow.isCarouselEnabled) {
                        scheduleCarouselNormalize(shelfNow, ref, rapid = lastIsRapidScroll)
                    }
                }
            } else {
                if (carouselNormalizeTarget === ref) {
                    carouselNormalizeRunnable?.let { mainHandler.removeCallbacks(it) }
                    carouselNormalizeRunnable = null
                    carouselNormalizeTarget = null
                }
                if (activePreviewThumb === previewThumb) stopHoverPreview()
                animateCardFocus(ref, focused = false, rapid = lastIsRapidScroll)
                val stillSelected = !ref.isClone && ref.logicalGlobalIndex == selectedIndex
                applyCardBorderAndAlpha(ref, isFocused = false, isSelected = stillSelected, anyCardFocused = true, rapid = lastIsRapidScroll)
                focusLostCheckRunnable?.let { mainHandler.removeCallbacks(it) }
                val checkTask = Runnable {
                    focusLostCheckRunnable = null
                    val anyFocused = renderedShelves.any { s -> s.allPhysicalCards.any { it.cardView.hasFocus() } }
                    if (!isFinishing && !isDestroyed && !anyFocused) {
                        updatePosterSelectionBorders(forceFull = true)
                    }
                }
                focusLostCheckRunnable = checkTask
                mainHandler.post(checkTask)
            }
        }

        if (!isClone) {
            loadThumbnailAndMetaAsync(ref, generation, forceTmdb)
        }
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
            val borderOutsetPx = dp(CARD_BORDER_OUTSET_DP)
            val borderLp = ref.borderView.layoutParams as? FrameLayout.LayoutParams
            val targetBorderW = frontW + borderOutsetPx * 2
            if (borderLp != null && borderLp.width != targetBorderW) {
                borderLp.width = targetBorderW
                ref.borderView.layoutParams = borderLp
            }
            val glowOutsetPx = dp(CARD_GLOW_OUTSET_DP)
            val glowLp = ref.glowView.layoutParams as? FrameLayout.LayoutParams
            val targetGlowW = frontW + glowOutsetPx * 2
            if (glowLp != null && glowLp.width != targetGlowW) {
                glowLp.width = targetGlowW
                ref.glowView.layoutParams = glowLp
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
            if (!ref.isClone) {
                val ownerShelf = renderedShelves.firstOrNull { it.category == ref.displayEntry.category }
                if (ownerShelf != null) {
                    scheduleRefreshShelfCarousel(ownerShelf, delayMs = 80L)
                }
            }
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
        if (!ref.isClone && ref.mirrorClones.isNotEmpty()) {
            for (clone in ref.mirrorClones) {
                applyPosterModeToCard(clone, bitmap)
            }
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
        val dirKey = dir.absolutePath.lowercase(Locale.US)
        val subBases = dirSubtitleCache.getOrPut(dirKey) {
            val entries = try {
                dir.listFiles()
            } catch (_: Exception) {
                null
            }
            if (entries == null) {
                emptySet()
            } else {
                val bases = HashSet<String>()
                for (f in entries) {
                    if (!f.isFile || f.name.startsWith(".")) continue
                    val ext = f.extension.lowercase(Locale.US)
                    if (ext in SUBTITLE_EXTENSIONS) {
                        bases.add(f.nameWithoutExtension.lowercase(Locale.US))
                    }
                }
                bases
            }
        }
        if (subBases.isEmpty()) return false
        if (videoBaseLower in subBases) return true
        for (subBase in subBases) {
            if (subBase.startsWith("$videoBaseLower.") ||
                subBase.startsWith("${videoBaseLower}_") ||
                subBase.startsWith("${videoBaseLower}-")
            ) {
                return true
            }
        }
        return false
    }


    private fun frameBrightnessStats(bitmap: Bitmap): Pair<Float, Float> {
        val w = bitmap.width
        val h = bitmap.height
        if (w <= 0 || h <= 0 || bitmap.isRecycled) return 0f to 0f
        val cols = 16
        val rows = 16
        val lumas = FloatArray(cols * rows)
        var sum = 0f
        var idx = 0
        for (ry in 0 until rows) {
            val y = ((ry + 0.5f) * h / rows).toInt().coerceIn(0, h - 1)
            for (cx in 0 until cols) {
                val x = ((cx + 0.5f) * w / cols).toInt().coerceIn(0, w - 1)
                val px = bitmap.getPixel(x, y)
                val luma = 0.2126f * Color.red(px) + 0.7152f * Color.green(px) + 0.0722f * Color.blue(px)
                lumas[idx++] = luma
                sum += luma
            }
        }
        lumas.sort()
        val mean = sum / lumas.size
        val p95 = lumas[(lumas.size * 95 / 100).coerceIn(0, lumas.lastIndex)]
        return mean to p95
    }

    private fun isLikelyBlackFrame(bitmap: Bitmap): Boolean {
        val (mean, p95) = frameBrightnessStats(bitmap)
        return mean < 18f && p95 < 42f
    }

    private fun extractNonBlackFrame(
        retriever: MediaMetadataRetriever,
        durationMs: Long,
        targetW: Int,
        targetH: Int,
        initialCandidate: Bitmap?
    ): Bitmap? {
        var bestBitmap: Bitmap? = initialCandidate
        var bestScore = if (initialCandidate != null && !initialCandidate.isRecycled) {
            val (m, p) = frameBrightnessStats(initialCandidate)
            m + p
        } else -1f

        val candidateUs = linkedSetOf<Long>()
        if (durationMs > 5_000L) {
            val maxUs = ((durationMs - 2_000L).coerceAtLeast(1_500L)) * 1_000L
            for (pct in intArrayOf(12, 22, 35, 50, 65)) {
                candidateUs.add(((durationMs * pct) / 100L * 1_000L).coerceIn(1_500_000L, maxUs))
            }
            if (durationMs > 90_000L) {
                candidateUs.add(18_000_000L.coerceAtMost(maxUs))
                candidateUs.add(45_000_000L.coerceAtMost(maxUs))
            }
        } else {
            candidateUs.add(1_000_000L)
        }

        for (tsUs in candidateUs) {
            val raw = try {
                retriever.getFrameAtTime(tsUs, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
            } catch (_: Exception) {
                null
            } ?: continue
            val scaled = scaleDownIfLarge(raw, targetW, targetH)
            if (scaled == null || scaled.isRecycled) continue
            val (mean, p95) = frameBrightnessStats(scaled)
            val score = mean + p95
            if (mean >= 18f || p95 >= 42f) {
                return scaled
            }
            if (score > bestScore) {
                bestScore = score
                bestBitmap = scaled
            }
        }

        if (bestBitmap == null) {
            val fallbackRaw = try {
                retriever.frameAtTime
            } catch (_: Exception) {
                null
            }
            if (fallbackRaw != null) {
                bestBitmap = scaleDownIfLarge(fallbackRaw, targetW, targetH)
            }
        }
        return bestBitmap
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
            mirrorArtworkToClones(ref, cachedBitmap)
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

            val initialThumbBlack = bitmap != null && cachedTmdb?.matched != true && isLikelyBlackFrame(bitmap)
            val needsRetriever = !pauseRetrievers && !isPaused && (
                durationMs <= 0L || widthPx <= 0 || heightPx <= 0 ||
                ((bitmap == null || initialThumbBlack) && cachedTmdb?.matched != true)
            )
            if (needsRetriever) {
                activeRetrieverCount.incrementAndGet()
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
                    if ((bitmap == null || initialThumbBlack) && cachedTmdb?.matched != true) {
                        val frame = extractNonBlackFrame(retriever, durationMs, targetW, targetH, bitmap)
                        if (frame != null) {
                            bitmap = frame
                            thumbnailCache.put(key, frame)
                        }
                    }
                } catch (_: Exception) {
                } finally {
                    try {
                        retriever.release()
                    } catch (_: Exception) {
                    }
                    activeRetrieverCount.decrementAndGet()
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
                    mirrorArtworkToClones(ref, finalBitmap)
                }
                updateCardBadge(ref, finalDuration)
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
                    for (clone in ref.mirrorClones) {
                        clone.thumb.contentDescription = ref.thumb.contentDescription
                        clone.fallbackTitle.text = entry.displayTitle
                    }
                }
                if (finalArt != null && !finalArt.isRecycled) {
                    if (hasDedicatedPoster) {
                        applyPosterModeToCard(ref, finalArt)
                    } else if (ref.thumb.tag != TAG_TMDB_ART) {
                        ref.thumb.tag = TAG_TMDB_ART
                        ref.thumb.setImageBitmap(finalArt)
                        ref.thumb.alpha = 1f
                        mirrorArtworkToClones(ref, finalArt)
                    }
                }
                updateCardBadge(ref, durationMs)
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

    private fun buildTclFileUri(file: File): Uri {
        val rawPath = file.absolutePath
        // Many TCL MediaPlayer builds read uri.toString() directly instead of uri.getPath().
        // Passing raw "file://<path>" avoids broken %20/%5B/%5D/%26 escapes on filenames with
        // spaces, brackets, or ampersands, while keeping Uri.fromFile() for #, ?, or %.
        return if (rawPath.contains('#') || rawPath.contains('?') || rawPath.contains('%') || rawPath.contains(';')) {
            Uri.fromFile(file)
        } else {
            Uri.parse("file://$rawPath")
        }
    }

    private fun resolveReadableTclFile(item: VideoItem): File? {
        val rawFile = File(item.path)
        if (!rawFile.exists()) return null
        val canonical = try { rawFile.canonicalFile } catch (_: Exception) { rawFile }
        // Avoid turning a readable /storage/<USB-UUID> path into a restricted /mnt/media_rw/ path.
        return if (rawFile.absolutePath.startsWith("/storage/") && canonical.absolutePath.startsWith("/mnt/")) {
            rawFile
        } else {
            canonical
        }
    }

    private fun buildTclIntent(
        uri: Uri,
        mime: String,
        explicitActivity: Boolean = true,
        newTask: Boolean = false
    ): Intent {
        return Intent(Intent.ACTION_VIEW).apply {
            if (explicitActivity) {
                setClassName(TCL_PACKAGE, TCL_ACTIVITY)
            } else {
                setPackage(TCL_PACKAGE)
            }
            setDataAndType(uri, mime)
            if (uri.scheme == "content") {
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            if (newTask) {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
        }
    }

    private fun friendlyCodecLabel(mime: String): String {
        return when (mime.lowercase(Locale.US)) {
            "video/avc" -> "H.264"
            "video/hevc" -> "HEVC"
            "video/mp4v-es" -> "MPEG-4 (Xvid/DivX)"
            "video/3gpp" -> "H.263"
            "video/x-vnd.on2.vp8" -> "VP8"
            "video/x-vnd.on2.vp9" -> "VP9"
            "video/av01" -> "AV1"
            "video/mpeg2" -> "MPEG-2"
            "video/x-ms-wmv", "video/wvc1" -> "WMV/VC-1"
            "video/x-motion-jpeg", "video/mjpeg" -> "MJPEG"
            "audio/mp4a-latm" -> "AAC"
            "audio/mpeg" -> "MP3"
            "audio/ac3" -> "AC3"
            "audio/eac3", "audio/eac3-joc" -> "E-AC3"
            "audio/vnd.dts", "audio/vnd.dts.hd" -> "DTS"
            "audio/flac" -> "FLAC"
            "audio/opus" -> "Opus"
            "audio/vorbis" -> "Vorbis"
            "audio/raw" -> "PCM"
            else -> mime.substringAfter('/').uppercase(Locale.US)
        }
    }

    private fun hasSystemVideoDecoder(mime: String): Boolean {
        return try {
            val list = MediaCodecList(MediaCodecList.REGULAR_CODECS)
            list.codecInfos.any { info ->
                !info.isEncoder && info.supportedTypes.any { it.equals(mime, ignoreCase = true) }
            }
        } catch (_: Exception) {
            true
        }
    }

    private fun probeStreamCodecsSummary(item: VideoItem): String {
        val extractor = MediaExtractor()
        return try {
            val file = File(item.path)
            if (file.exists() && file.canRead()) {
                extractor.setDataSource(file.absolutePath)
            } else if (item.uri != null) {
                extractor.setDataSource(this, item.uri, null)
            } else {
                return ""
            }
            var videoMime = ""
            var audioMime = ""
            for (i in 0 until extractor.trackCount) {
                val fmt = extractor.getTrackFormat(i)
                val mime = fmt.getString(MediaFormat.KEY_MIME).orEmpty()
                if (videoMime.isEmpty() && mime.startsWith("video/")) videoMime = mime
                if (audioMime.isEmpty() && mime.startsWith("audio/")) audioMime = mime
                if (videoMime.isNotEmpty() && audioMime.isNotEmpty()) break
            }
            val parts = mutableListOf<String>()
            if (videoMime.isNotEmpty()) {
                val vLabel = friendlyCodecLabel(videoMime)
                val hasDec = hasSystemVideoDecoder(videoMime)
                parts.add(if (hasDec) vLabel else "$vLabel (no system decoder)")
            }
            if (audioMime.isNotEmpty()) {
                parts.add(friendlyCodecLabel(audioMime))
            }
            parts.joinToString(" / ")
        } catch (_: Exception) {
            ""
        } finally {
            try { extractor.release() } catch (_: Exception) {}
        }
    }

    private fun openInTclPlayer(item: VideoItem) {
        // Release any active hover-preview MediaMetadataRetriever before handing off to TCL's decoder.
        stopHoverPreview()
        val tmdbEntry = entryForItem(item)
        lastFocusedPath = item.path
        saveLastPlayed(item, tmdbEntry)

        val file = resolveReadableTclFile(item)
        if (file == null || !file.exists()) {
            Toast.makeText(this, "File no longer exists. Refreshing list…", Toast.LENGTH_SHORT).show()
            loadMoviesAsync(preserveFocus = false, forceRebuild = true)
            return
        }
        if (file.length() <= 0L) {
            Toast.makeText(this, "This video file appears to be empty (0 bytes).", Toast.LENGTH_LONG).show()
            return
        }

        val ext = item.name.substringAfterLast('.', "").lowercase(Locale.US)
        val rawItemMime = item.mime.trim().lowercase(Locale.US)
        val primaryMime = when {
            ext == "avi" -> "video/x-msvideo"
            rawItemMime.isEmpty() || rawItemMime == "application/octet-stream" || !rawItemMime.startsWith("video/") -> {
                guessMimeType(item.name)
            }
            else -> rawItemMime
        }

        // Standard MIME first (fixes v4.2/v4.3 overriding AVI with non-standard "video/avi" on explicit intents).
        val mimeCandidates = linkedSetOf<String>()
        mimeCandidates.add(primaryMime)
        if (ext == "avi" || ext == "divx" || ext == "xvid") {
            mimeCandidates.add("video/x-msvideo")
            mimeCandidates.add("video/avi")
            mimeCandidates.add("video/msvideo")
            mimeCandidates.add("video/divx")
        }
        mimeCandidates.add("video/*")

        val fileUri = buildTclFileUri(file)
        val launchAttempts = mutableListOf<Intent>()

        // Pause all background MediaMetadataRetriever work so TCL's VideoPlayerActivity never
        // competes with a scarce single-instance hardware decoder on TV chipsets.
        pauseRetrievers = true
        pendingPlayerLaunchRunnable?.let { mainHandler.removeCallbacks(it) }
        pendingPlayerLaunchRunnable = null

        // Resolve strictly against com.tcl.ui_mediaCenter's manifest <intent-filter>s
        // (requires <queries> on Android 11+). Strictly prefer TCL_ACTIVITY over secondary
        // activities so a mini/preview activity is never launched in place of VideoPlayerActivity.
        fun findTclIntents(uri: Uri): Pair<Intent?, Intent?> {
            var exactMain: Intent? = null
            var secondary: Intent? = null
            for (candidateMime in mimeCandidates) {
                val probe = buildTclIntent(uri, candidateMime, explicitActivity = false)
                val matches = try {
                    packageManager.queryIntentActivities(probe, 0)
                        .filter { it.activityInfo?.packageName == TCL_PACKAGE }
                } catch (_: Exception) {
                    emptyList()
                }
                if (exactMain == null) {
                    val mainMatch = matches.firstOrNull { it.activityInfo.name == TCL_ACTIVITY }
                    if (mainMatch != null) {
                        exactMain = buildTclIntent(uri, candidateMime, explicitActivity = true)
                    }
                }
                if (secondary == null) {
                    val altMatch = matches.firstOrNull {
                        val n = it.activityInfo.name.lowercase(Locale.US)
                        it.activityInfo.name != TCL_ACTIVITY && (n.contains("video") || n.contains("player"))
                    }
                    if (altMatch != null) {
                        val altIntent = buildTclIntent(uri, candidateMime, explicitActivity = false)
                        altIntent.setClassName(altMatch.activityInfo.packageName, altMatch.activityInfo.name)
                        secondary = altIntent
                    }
                }
                if (exactMain != null && secondary != null) break
            }
            return exactMain to secondary
        }

        fun addUnique(intent: Intent?) {
            if (intent == null) return
            if (launchAttempts.none { it.component == intent.component && it.data == intent.data && it.type == intent.type }) {
                launchAttempts.add(intent)
            }
        }

        val (resolvedFileMain, resolvedFileSecondary) = findTclIntents(fileUri)
        val contentUri = item.uri
        val (resolvedContentMain, resolvedContentSecondary) = if (contentUri != null) {
            findTclIntents(contentUri)
        } else {
            null to null
        }

        // Priority: exact TCL VideoPlayerActivity first, then file:// + standard MIME / video/*,
        // then content:// on VideoPlayerActivity, then any secondary TCL video activity last.
        addUnique(resolvedFileMain)
        addUnique(buildTclIntent(fileUri, primaryMime, explicitActivity = true))
        if (primaryMime != "video/*") {
            addUnique(buildTclIntent(fileUri, "video/*", explicitActivity = true))
        }
        addUnique(resolvedContentMain)
        addUnique(resolvedFileSecondary)
        addUnique(resolvedContentSecondary)

        val executeLaunch = {
            if (!isFinishing && !isDestroyed) {
                var lastError: Exception? = null
                var launched = false
                for (intent in launchAttempts) {
                    try {
                        startActivity(intent)
                        launched = true
                        break
                    } catch (e: AndroidRuntimeException) {
                        try {
                            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                            startActivity(intent)
                            launched = true
                            break
                        } catch (retryErr: Exception) {
                            lastError = retryErr
                        }
                    } catch (e: Exception) {
                        lastError = e
                    }
                }
                if (!launched) {
                    pauseRetrievers = false
                    Toast.makeText(
                        this,
                        "TCL Media Player couldn't open this file: ${lastError?.localizedMessage ?: "unknown error"}",
                        Toast.LENGTH_LONG
                    ).show()
                }
            }
        }

        // If a background thumbnail/preview retriever is currently mid-decode, give it up to
        // 200ms to finish release() cleanly on its worker thread before starting TCL's player.
        if (activeRetrieverCount.get() <= 0) {
            executeLaunch()
        } else {
            val deadlineMs = android.os.SystemClock.elapsedRealtime() + 200L
            val waitTask = object : Runnable {
                override fun run() {
                    if (isFinishing || isDestroyed) {
                        pendingPlayerLaunchRunnable = null
                        return
                    }
                    if (activeRetrieverCount.get() <= 0 || android.os.SystemClock.elapsedRealtime() >= deadlineMs) {
                        pendingPlayerLaunchRunnable = null
                        executeLaunch()
                    } else {
                        mainHandler.postDelayed(this, 25L)
                    }
                }
            }
            pendingPlayerLaunchRunnable = waitTask
            mainHandler.postDelayed(waitTask, 25L)
        }
    }

    private fun showMovieInfoDialog(
        item: VideoItem,
        entry: TmdbMetadataStore.TmdbEntry,
        durationMs: Long,
        hasSubtitles: Boolean,
        onClose: (() -> Unit)? = null,
        showLevel: Boolean = false,
        episodeCount: Int = 0,
        totalSizeBytes: Long = 0L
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
                setColor(0xFF121216.toInt())
                setStroke(dp(1), 0xFF2B2B36.toInt())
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

        if (!showLevel && isTvEpisode && entry.seasonNumber > 0 && entry.episodeNumber > 0) {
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
        val displayYear = if (showLevel && entry.showYear > 0) entry.showYear else entry.year
        if (displayYear > 0) facts.add(displayYear.toString())
        if (entry.certification.isNotEmpty()) facts.add(entry.certification)
        if (showLevel && episodeCount > 0) {
            facts.add("$episodeCount episodes")
        } else {
            val rtLabel = formatRuntimeLabel(entry.runtimeMinutes, durationMs)
            if (rtLabel.isNotEmpty()) facts.add(rtLabel)
        }
        if (entry.genres.isNotEmpty()) facts.add(entry.genres)

        val displayRating = if (showLevel && entry.showVoteAverage > 0.0) entry.showVoteAverage else entry.voteAverage
        if (displayRating > 0.0) {
            factsRow.addView(TextView(this).apply {
                text = String.format(Locale.US, "★ %.1f / 10", displayRating)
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
        if (hasSubtitles && !showLevel) {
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

        val displayOverview = if (showLevel) entry.showOverview.ifEmpty { entry.overview } else entry.overview
        if (displayOverview.isNotEmpty()) {
            body.addView(TextView(this).apply {
                text = displayOverview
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

        val infoFooterParts = if (showLevel && episodeCount > 0) {
            mutableListOf("$episodeCount episodes").apply {
                if (totalSizeBytes > 0L) add(formatBytes(totalSizeBytes))
                if (latestStorage.usbAvailable || item.isRemovable) add(item.sourceLabel)
            }
        } else {
            mutableListOf(item.name, formatBytes(item.sizeBytes)).apply {
                val fileExt = item.name.substringAfterLast('.', "").uppercase(Locale.US)
                if (fileExt.isNotEmpty() && fileExt != item.name.uppercase(Locale.US)) {
                    add(fileExt)
                }
                if (latestStorage.usbAvailable || item.isRemovable) {
                    add(item.sourceLabel)
                }
            }
        }
        val infoFooterView = TextView(this).apply {
            text = infoFooterParts.joinToString("   ·   ")
            textSize = 11.5f
            setTextColor(0xFF71717A.toInt())
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.MIDDLE
            setPadding(0, dp(12), 0, 0)
        }
        body.addView(infoFooterView)
        if (!showLevel) {
            // Pure header probe (no decoder allocated) so users can see exact codecs & TV decoder availability.
            ioExecutor.execute {
                val codecSummary = probeStreamCodecsSummary(item)
                if (codecSummary.isNotEmpty() && !isFinishing && !isDestroyed) {
                    mainHandler.post {
                        if (dialog.isShowing && !isFinishing && !isDestroyed) {
                            infoFooterView.text = (infoFooterParts + codecSummary).joinToString("   ·   ")
                        }
                    }
                }
            }
        }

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
        val playBtn = makeActionButton("▶  Play", role = ButtonRole.PRIMARY) {
            launchingPlay = true
            dialog.dismiss()
            openInTclPlayer(item)
        }.apply {
            id = View.generateViewId()
            minWidth = dp(112)
            gravity = Gravity.CENTER
        }
        playBtn.nextFocusRightId = closeBtn.id
        playBtn.nextFocusLeftId = playBtn.id
        closeBtn.nextFocusLeftId = playBtn.id
        closeBtn.nextFocusRightId = closeBtn.id

        buttons.addView(playBtn, LinearLayout.LayoutParams(-2, dp(44)).apply { rightMargin = dp(10) })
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
        animateDialogEnter(panel)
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
                cornerRadius = dp(16).toFloat()
                setColor(0xFF121216.toInt())
                setStroke(dp(1), 0xFF2B2B36.toInt())
            }
            outlineProvider = object : ViewOutlineProvider() {
                override fun getOutline(view: View, outline: Outline) {
                    outline.setRoundRect(0, 0, view.width, view.height, dp(16).toFloat())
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
        val dialogAlive = AtomicBoolean(true)
        val rowLoadedFlags = BooleanArray(displayEntry.items.size)
        val rowThumbJobs = arrayOfNulls<() -> Unit>(displayEntry.items.size)
        val rowDurJobs = arrayOfNulls<() -> Unit>(displayEntry.items.size)
        val rememberedIdx = if (rememberedPath != null) {
            displayEntry.items.indexOfFirst { it.path == rememberedPath }.coerceAtLeast(0)
        } else {
            0
        }
        fun triggerRowLoad(targetIdx: Int) {
            if (targetIdx !in rowLoadedFlags.indices || rowLoadedFlags[targetIdx] || !dialogAlive.get()) return
            rowLoadedFlags[targetIdx] = true
            rowThumbJobs[targetIdx]?.invoke()
            rowDurJobs[targetIdx]?.invoke()
        }
        fun triggerWindowAround(centerIdx: Int) {
            val from = (centerIdx - 4).coerceAtLeast(0)
            val to = (centerIdx + 8).coerceAtMost(displayEntry.items.lastIndex)
            for (k in from..to) {
                triggerRowLoad(k)
            }
        }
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
                rowThumbJobs[idx] = {
                    thumbnailExecutor.execute {
                        if (!dialogAlive.get() || pauseRetrievers || isPaused || isFinishing || isDestroyed) return@execute
                        val loaded = loadVideoThumbnail(epItem, thumbW, thumbH) ?: return@execute
                        if (!loaded.isRecycled) {
                            thumbnailCache.put(cacheKey(epItem), loaded)
                            mainHandler.post {
                                if (dialogAlive.get() && !isFinishing && !isDestroyed && dialog.isShowing && !loaded.isRecycled) {
                                    thumbImg.setImageBitmap(loaded)
                                }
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
            fun formatEpisodeFacts(durationMs: Long, w: Int, h: Int): String {
                val facts = mutableListOf<String>()
                if (cleanedTitle.isNotEmpty() && episodeNum > 0) facts.add("Episode $episodeNum")
                val rtLabel = formatRuntimeLabel(epEntry?.runtimeMinutes ?: 0, durationMs)
                if (rtLabel.isNotEmpty()) facts.add(rtLabel)
                facts.add(formatBytes(epItem.sizeBytes))
                val res = formatResolution(w, h)
                if (res != null) facts.add(res)
                if (latestStorage.usbAvailable || epItem.isRemovable) facts.add(epItem.sourceLabel)
                return facts.joinToString("  ·  ")
            }
            val factsTextView = TextView(this).apply {
                text = formatEpisodeFacts(epDur, epW, epH)
                textSize = 12f
                setTextColor(0xFFA1A1AA.toInt())
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
            }
            factsRow.addView(factsTextView, LinearLayout.LayoutParams(-2, -2))
            if (epDur <= 0L || epW <= 0 || epH <= 0) {
                val epKey = cacheKey(epItem)
                val cachedEntryMeta = epMeta
                rowDurJobs[idx] = {
                    thumbnailExecutor.execute {
                        if (!dialogAlive.get() || pauseRetrievers || isPaused || isFinishing || isDestroyed || !dialog.isShowing) return@execute
                    var probedDur = epDur
                    var probedW = epW
                    var probedH = epH
                    activeRetrieverCount.incrementAndGet()
                    val retriever = MediaMetadataRetriever()
                    try {
                        setRetrieverSource(retriever, epItem)
                        if (probedDur <= 0L) {
                            probedDur = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)
                                ?.toLongOrNull() ?: 0L
                        }
                        if (probedW <= 0 || probedH <= 0) {
                            probedW = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)
                                ?.toIntOrNull() ?: 0
                            probedH = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)
                                ?.toIntOrNull() ?: 0
                            val rot = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)
                                ?.toIntOrNull() ?: 0
                            if (rot == 90 || rot == 270) {
                                val swap = probedW
                                probedW = probedH
                                probedH = swap
                            }
                        }
                    } catch (_: Exception) {
                    } finally {
                        try { retriever.release() } catch (_: Exception) {}
                        activeRetrieverCount.decrementAndGet()
                    }
                    if (probedDur > 0L || probedW > 0 || probedH > 0) {
                        videoMetaCache[epKey] = VideoMeta(
                            durationMs = if (probedDur > 0L) probedDur else cachedEntryMeta?.durationMs ?: 0L,
                            widthPx = if (probedW > 0) probedW else cachedEntryMeta?.widthPx ?: 0,
                            heightPx = if (probedH > 0) probedH else cachedEntryMeta?.heightPx ?: 0,
                            hasSubtitles = cachedEntryMeta?.hasSubtitles ?: false,
                            subtitlesChecked = cachedEntryMeta?.subtitlesChecked ?: false,
                            ambientColor = cachedEntryMeta?.ambientColor ?: 0
                        )
                        val updatedText = formatEpisodeFacts(probedDur, probedW, probedH)
                        mainHandler.post {
                            if (dialogAlive.get() && !isFinishing && !isDestroyed && dialog.isShowing) {
                                factsTextView.text = updatedText
                            }
                        }
                    }
                    }
                }
            }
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
                if (focused) {
                    triggerWindowAround(idx)
                }
            }
            playCard.setOnClickListener {
                dialog.dismiss()
                openInTclPlayer(epItem)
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

        val closeBtn = makeActionButton("Close", role = ButtonRole.SECONDARY) {
            dialog.dismiss()
        }.apply {
            id = View.generateViewId()
            minWidth = dp(108)
            gravity = Gravity.CENTER
            nextFocusLeftId = id
            nextFocusRightId = id
            nextFocusDownId = id
            if (rowPlayViews.isNotEmpty()) nextFocusUpId = rowPlayViews.last().id
        }

        for (i in rowPlayViews.indices) {
            rowPlayViews[i].nextFocusUpId = if (i > 0) rowPlayViews[i - 1].id else rowPlayViews[i].id
            rowPlayViews[i].nextFocusDownId = if (i < rowPlayViews.lastIndex) rowPlayViews[i + 1].id else closeBtn.id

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
        footer.addView(TextView(this).apply {
            text = "Select an episode to play"
            textSize = 12f
            setTextColor(0xFF8B8B96.toInt())
        }, LinearLayout.LayoutParams(0, -2, 1f))
        footer.addView(closeBtn, LinearLayout.LayoutParams(-2, dp(42)))
        body.addView(footer)
        panel.addView(body)

        dialog.setContentView(panel)
        val targetW = minOf(dp(860), (resources.displayMetrics.widthPixels * 0.88f).toInt())
        dialog.window?.setLayout(targetW, LinearLayout.LayoutParams.WRAP_CONTENT)
        val scrollListener = android.view.ViewTreeObserver.OnScrollChangedListener {
            if (!dialogAlive.get() || !dialog.isShowing) return@OnScrollChangedListener
            val viewTop = rowScroll.scrollY - dp(120)
            val viewBottom = rowScroll.scrollY + rowScroll.height + dp(240)
            for (i in rowPlayViews.indices) {
                if (rowLoadedFlags[i]) continue
                val rowParent = rowPlayViews[i].parent as? View ?: continue
                if (rowParent.bottom >= viewTop && rowParent.top <= viewBottom) {
                    triggerRowLoad(i)
                }
            }
        }
        rowScroll.viewTreeObserver.addOnScrollChangedListener(scrollListener)
        dialog.setOnDismissListener {
            dialogAlive.set(false)
            try {
                if (rowScroll.viewTreeObserver.isAlive) {
                    rowScroll.viewTreeObserver.removeOnScrollChangedListener(scrollListener)
                }
            } catch (_: Exception) {
            }
            if (activeDialog === dialog) {
                activeDialog = null
                isDeleteDialogShowing = false
            }
        }
        dialog.show()
        animateDialogEnter(panel)
        triggerWindowAround(rememberedIdx)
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
                cornerRadius = dp(16).toFloat()
                setColor(0xFF121216.toInt())
                setStroke(dp(1), 0xFF2B2B36.toInt())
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
        animateDialogEnter(panel)
        cancelBtn.post { cancelBtn.requestFocus() }
    }

    private fun animateDialogEnter(panel: View) {
        panel.alpha = 0f
        panel.scaleX = 0.96f
        panel.scaleY = 0.96f
        panel.translationY = dp(8).toFloat()
        panel.animate()
            .alpha(1f)
            .scaleX(1f)
            .scaleY(1f)
            .translationY(0f)
            .setDuration(210L)
            .setInterpolator(focusInterpolator)
            .start()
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

    private fun setFocusedEndTime(path: String, label: TextView, durationMs: Long, rapid: Boolean = false) {
        focusedCardPath = path
        focusedCardEndsAtLabel = label
        focusedCardDurationMs = durationMs
        if (durationMs > 0L) {
            label.text = formatEndTime(durationMs)
            if (rapid || label.alpha >= 0.99f) {
                label.animate().cancel()
                label.alpha = 1f
            } else {
                label.animate().cancel()
                label.animate().alpha(1f).setDuration(160L).start()
            }
        } else {
            label.animate().cancel()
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

        val backdropActive = currentBackdropFile != null
        ambientGlowBack.animate().setListener(null).cancel()
        ambientGlowBack.alpha = if (backdropActive) 0f else 1f
        ambientGlowFront.animate().setListener(null).cancel()
        ambientGlowFront.background = glowDrawable
        ambientGlowFront.alpha = 0f
        if (backdropActive) {
            ambientGlowBack.background = glowDrawable
            return
        }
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

    private fun updateBackdropParallax(localIndex: Int, count: Int, rapid: Boolean = false) {
        val normalized = if (count <= 1) 0.5f else (localIndex.toFloat() / (count - 1).toFloat()).coerceIn(0f, 1f)
        val targetX = (0.5f - normalized) * dp(BACKDROP_PARALLAX_DP)
        if (kotlin.math.abs(targetX - backdropParallaxX) < 0.5f) return
        backdropParallaxX = targetX
        val animMs = if (rapid) 200L else 420L
        if (::ambientBackdropBack.isInitialized && ambientBackdropBack.drawable != null) {
            ambientBackdropBack.animate()
                .translationX(targetX)
                .setDuration(animMs)
                .setInterpolator(focusInterpolator)
                .start()
        }
        if (::ambientBackdropFront.isInitialized && ambientBackdropFront.drawable != null) {
            ambientBackdropFront.animate()
                .translationX(targetX)
                .setDuration(animMs)
                .setInterpolator(focusInterpolator)
                .start()
        }
    }

    private fun setAmbientGlowSuppressed(suppressed: Boolean) {
        val targetAlpha = if (suppressed) 0f else 1f
        if (::ambientGlowBack.isInitialized) {
            ambientGlowBack.visibility = View.VISIBLE
            ambientGlowBack.animate().setListener(null).cancel()
            ambientGlowBack.animate()
                .alpha(targetAlpha)
                .setDuration(if (suppressed) 320L else 380L)
                .setInterpolator(focusInterpolator)
                .start()
        }
        if (::ambientGlowFront.isInitialized) {
            ambientGlowFront.visibility = View.VISIBLE
            ambientGlowFront.animate().setListener(null).cancel()
            ambientGlowFront.animate()
                .alpha(if (suppressed) 0f else ambientGlowFront.alpha)
                .setDuration(260L)
                .setInterpolator(focusInterpolator)
                .start()
        }
    }

    private fun scheduleBackdropFor(
        item: VideoItem?,
        durationMs: Long,
        force: Boolean = false,
        preResolvedEntry: TmdbMetadataStore.TmdbEntry? = null
    ) {
        if (!::ambientBackdropBack.isInitialized || !::ambientBackdropFront.isInitialized) return
        val entry = preResolvedEntry ?: if (item != null) lookupTmdbEntry(item, durationMs) else null
        val backdropFile = if (entry != null && entry.matched && entry.isBackdrop && entry.artworkFile.isNotEmpty()) {
            entry.artworkFile
        } else {
            null
        }
        val hasVisibleBackdrop =
            (ambientBackdropBack.drawable != null && ambientBackdropBack.alpha > 0f) ||
            (ambientBackdropFront.drawable != null && ambientBackdropFront.alpha > 0f)
        if (!force && backdropFile == currentBackdropFile) return
        if (force && backdropFile == null && !hasVisibleBackdrop && currentBackdropFile == null) return

        backdropDebounceRunnable?.let { mainHandler.removeCallbacks(it) }
        backdropDebounceRunnable = null

        val delayMs = if (force || currentBackdropFile == null) 0L else 110L
        val gen = backdropGeneration.incrementAndGet()
        val task = Runnable {
            backdropDebounceRunnable = null
            if (gen != backdropGeneration.get() || isFinishing || isDestroyed) return@Runnable

            if (backdropFile == null) {
                currentBackdropFile = null
                setAmbientGlowSuppressed(false)
                ambientBackdropFront.animate().setListener(null).cancel()
                ambientBackdropFront.animate()
                    .alpha(0f)
                    .setDuration(300L)
                    .setInterpolator(focusInterpolator)
                    .setListener(object : AnimatorListenerAdapter() {
                        override fun onAnimationEnd(animation: Animator) {
                            if (gen == backdropGeneration.get()) {
                                ambientBackdropFront.setImageDrawable(null)
                                ambientBackdropFront.scaleX = 1f
                                ambientBackdropFront.scaleY = 1f
                            }
                            ambientBackdropFront.animate().setListener(null)
                        }
                    })
                    .start()
                ambientBackdropBack.animate().setListener(null).cancel()
                ambientBackdropBack.animate()
                    .alpha(0f)
                    .setDuration(340L)
                    .setInterpolator(focusInterpolator)
                    .setListener(object : AnimatorListenerAdapter() {
                        override fun onAnimationEnd(animation: Animator) {
                            if (gen == backdropGeneration.get()) {
                                ambientBackdropBack.setImageDrawable(null)
                                ambientBackdropBack.scaleX = 1f
                                ambientBackdropBack.scaleY = 1f
                            }
                            ambientBackdropBack.animate().setListener(null)
                        }
                    })
                    .start()
                return@Runnable
            }

            val cachedBg = bgBackdropCache.get(backdropFile)?.takeIf { !it.isRecycled }
            if (cachedBg != null) {
                currentBackdropFile = backdropFile
                crossfadeBackdrop(cachedBg, gen)
                return@Runnable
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
        backdropDebounceRunnable = task
        if (delayMs == 0L) {
            task.run()
        } else {
            mainHandler.postDelayed(task, delayMs)
        }
    }

    private fun crossfadeBackdrop(bitmap: Bitmap, gen: Int) {
        ambientBackdropBack.animate().setListener(null).cancel()
        ambientBackdropFront.animate().setListener(null).cancel()

        // Promote any mid-fade front frame to back BEFORE swapping front — prevents snap-back flash!
        val frontDrawable = ambientBackdropFront.drawable
        if (frontDrawable != null && ambientBackdropFront.alpha >= 0.15f) {
            ambientBackdropBack.setImageDrawable(frontDrawable)
            ambientBackdropBack.alpha = 1f
            ambientBackdropBack.scaleX = ambientBackdropFront.scaleX
            ambientBackdropBack.scaleY = ambientBackdropFront.scaleY
            ambientBackdropFront.setImageDrawable(null)
            ambientBackdropFront.alpha = 0f
            ambientBackdropFront.scaleX = 1f
            ambientBackdropFront.scaleY = 1f
        }

        if (ambientBackdropBack.drawable == null || ambientBackdropBack.alpha <= 0.01f) {
            ambientBackdropBack.setImageBitmap(bitmap)
            ambientBackdropBack.alpha = 0f
            ambientBackdropBack.translationX = backdropParallaxX
            ambientBackdropBack.scaleX = BACKDROP_REST_SCALE + 0.03f
            ambientBackdropBack.scaleY = BACKDROP_REST_SCALE + 0.03f
            ambientBackdropFront.setImageDrawable(null)
            ambientBackdropFront.alpha = 0f
            ambientBackdropBack.animate()
                .alpha(1f)
                .scaleX(BACKDROP_REST_SCALE)
                .scaleY(BACKDROP_REST_SCALE)
                .setDuration(520L)
                .setInterpolator(focusInterpolator)
                .setListener(object : AnimatorListenerAdapter() {
                    override fun onAnimationEnd(animation: Animator) {
                        if (gen == backdropGeneration.get() && currentBackdropFile != null) {
                            setAmbientGlowSuppressed(true)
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
        ambientBackdropFront.translationX = backdropParallaxX
        ambientBackdropFront.scaleX = BACKDROP_REST_SCALE + 0.03f
        ambientBackdropFront.scaleY = BACKDROP_REST_SCALE + 0.03f
        ambientBackdropFront.animate()
            .alpha(1f)
            .scaleX(BACKDROP_REST_SCALE)
            .scaleY(BACKDROP_REST_SCALE)
            .setDuration(460L)
            .setInterpolator(focusInterpolator)
            .setListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: Animator) {
                    if (gen == backdropGeneration.get() && !isFinishing && !isDestroyed && !bitmap.isRecycled) {
                        ambientBackdropBack.setImageBitmap(bitmap)
                        ambientBackdropBack.alpha = 1f
                        ambientBackdropBack.translationX = backdropParallaxX
                        ambientBackdropBack.scaleX = BACKDROP_REST_SCALE
                        ambientBackdropBack.scaleY = BACKDROP_REST_SCALE
                        ambientBackdropFront.setImageDrawable(null)
                        ambientBackdropFront.alpha = 0f
                        ambientBackdropFront.scaleX = BACKDROP_REST_SCALE
                        ambientBackdropFront.scaleY = BACKDROP_REST_SCALE
                        setAmbientGlowSuppressed(true)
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
                if (pauseRetrievers || isPaused || token != previewToken.get() || isFinishing || isDestroyed) return@execute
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
        if (pauseRetrievers || isPaused) return frames
        activeRetrieverCount.incrementAndGet()
        val retriever = MediaMetadataRetriever()
        try {
            retriever.setDataSource(path)
            for (fraction in fractions) {
                if (pauseRetrievers || isPaused || token != previewToken.get() || isFinishing || isDestroyed) break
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
            activeRetrieverCount.decrementAndGet()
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

    private class WiesflixWordmarkView(
        context: Context,
        private val linkedIconView: View,
        private val uiHandler: Handler
    ) : View(context) {

        private data class LetterSlice(
            val leftFrac: Float,
            val rightFrac: Float,
            val collapseShiftFrac: Float
        )

        private data class WSeg(
            val x1: Float,
            val y1: Float,
            val x2: Float,
            val y2: Float,
            val clipX: Float,
            val clipW: Float,
            val strokeWidth: Float,
            val length: Float,
            val startFrac: Float,
            val endFrac: Float
        )

        private val wordmarkBmp: Bitmap = BitmapFactory.decodeResource(resources, R.drawable.wiesflix_wordmark) ?: Bitmap.createBitmap(444, 152, Bitmap.Config.ARGB_8888)
        private val aspectRatio: Float = if (wordmarkBmp.height > 0) {
            wordmarkBmp.width.toFloat() / wordmarkBmp.height.toFloat()
        } else {
            444f / 152f
        }

        // Exact pixel-measured letter splits matching the 444x152 arched gold WIESFLIX drawable.
        private val slices = arrayOf(
            LetterSlice(0.0000f, 0.2095f, 0.000f), // W
            LetterSlice(0.2095f, 0.2725f, -0.115f), // I
            LetterSlice(0.2725f, 0.3986f, -0.210f), // E
            LetterSlice(0.3986f, 0.5338f, -0.325f), // S
            LetterSlice(0.5338f, 0.6577f, -0.440f), // F
            LetterSlice(0.6577f, 0.7748f, -0.550f), // L
            LetterSlice(0.7748f, 0.8356f, -0.630f), // I
            LetterSlice(0.8356f, 1.0000f, -0.720f)  // X
        )

        private val maskW = 93
        private val maskH = 152
        private val wMaskBmp: Bitmap = Bitmap.createBitmap(maskW, maskH, Bitmap.Config.ARGB_8888)
        private val wMaskCanvas = Canvas(wMaskBmp)
        private val wMaskPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
        }
        private val dstInPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            xfermode = PorterDuffXfermode(PorterDuff.Mode.DST_IN)
        }
        private val bitmapPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        private val letterPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        private val tipGlowPaint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val tipGlowShader: RadialGradient = RadialGradient(
            0f, 0f, 1f,
            intArrayOf(0xF2FFF7D6.toInt(), 0xA6F9BA17.toInt(), 0x00F9BA17),
            floatArrayOf(0f, 0.42f, 1f),
            Shader.TileMode.CLAMP
        )

        private val wSegs: Array<WSeg> = run {
            val specs = arrayOf(
                floatArrayOf(18.0f, -2f, 32.5f, 140f, 0.0f, 35.0f, 28f),
                floatArrayOf(33.5f, 140f, 49.5f, -2f, 33.2f, 17.0f, 28f),
                floatArrayOf(49.5f, -2f, 65.0f, 132f, 48.8f, 16.6f, 28f),
                floatArrayOf(65.5f, 132f, 81.0f, -2f, 63.8f, 29.2f, 28f)
            )
            val lengths = FloatArray(specs.size) { i ->
                val r = specs[i]
                kotlin.math.hypot((r[2] - r[0]).toDouble(), (r[3] - r[1]).toDouble()).toFloat()
            }
            val total = lengths.sum().coerceAtLeast(1f)
            var acc = 0f
            Array(specs.size) { i ->
                val r = specs[i]
                val len = lengths[i]
                val st = acc / total
                acc += len
                val en = acc / total
                WSeg(r[0], r[1], r[2], r[3], r[4], r[5], r[6], len, st, en)
            }
        }

        private val srcFull = Rect(0, 0, wordmarkBmp.width, wordmarkBmp.height)
        private val dstFull = RectF()
        private val srcW = Rect(0, 0, (wordmarkBmp.width * slices[0].rightFrac).toInt(), wordmarkBmp.height)
        private val dstW = RectF()
        private val srcLetter = Rect()
        private val dstLetter = RectF()

        private val easeOut = PathInterpolator(0.22f, 1f, 0.36f, 1f)
        private val easeTuck = PathInterpolator(0.65f, 0f, 0.35f, 1f)

        private var wProgress = 1f
        private var tailProgress = 1f
        private var isExpandingTail = true
        private var isDrawingW = false
        private var isErasingW = false
        private var wBounceScale = 1f
        private var idleLoopActive = false

        private var activeAnimator: ValueAnimator? = null
        private var bounceAnimator: ValueAnimator? = null
        private var iconPulseAnimator: ValueAnimator? = null
        private val scheduledRunnables = mutableListOf<Runnable>()

        private fun penEase(t: Float): Float {
            val c = t.coerceIn(0f, 1f)
            val cubic = if (c < 0.5f) {
                4f * c * c * c
            } else {
                val m = -2f * c + 2f
                1f - (m * m * m) / 2f
            }
            return 0.72f * cubic + 0.28f * c
        }

        private fun clearPending() {
            for (r in scheduledRunnables) {
                uiHandler.removeCallbacks(r)
            }
            scheduledRunnables.clear()
            activeAnimator?.cancel()
            activeAnimator = null
            bounceAnimator?.cancel()
            bounceAnimator = null
            iconPulseAnimator?.cancel()
            iconPulseAnimator = null
        }

        private fun postDelayedTracked(delayMs: Long, block: () -> Unit) {
            lateinit var task: Runnable
            task = Runnable {
                scheduledRunnables.remove(task)
                if (!wordmarkBmp.isRecycled) {
                    block()
                }
            }
            scheduledRunnables.add(task)
            uiHandler.postDelayed(task, delayMs)
        }

        fun playForwardIntro(delayMs: Long = 220L) {
            clearPending()
            idleLoopActive = false
            wProgress = 0f
            tailProgress = 0f
            isExpandingTail = true
            isDrawingW = false
            isErasingW = false
            wBounceScale = 1f
            linkedIconView.scaleX = 1f
            linkedIconView.scaleY = 1f
            invalidate()
            postDelayedTracked(delayMs) {
                runWriteThenUnfold(onComplete = null)
            }
        }

        fun startIdleLoop(initialDelayMs: Long = 2400L) {
            clearPending()
            idleLoopActive = true
            wProgress = 1f
            tailProgress = 1f
            isExpandingTail = true
            isDrawingW = false
            isErasingW = false
            wBounceScale = 1f
            invalidate()
            postDelayedTracked(initialDelayMs) {
                if (idleLoopActive) runIdleCycle()
            }
        }

        fun stopAndRestore() {
            idleLoopActive = false
            clearPending()
            wProgress = 1f
            tailProgress = 1f
            isExpandingTail = true
            isDrawingW = false
            isErasingW = false
            wBounceScale = 1f
            linkedIconView.scaleX = 1f
            linkedIconView.scaleY = 1f
            invalidate()
        }

        private fun runIdleCycle() {
            if (!idleLoopActive) return
            // 1) Collapse X -> I behind W
            isExpandingTail = false
            isDrawingW = false
            isErasingW = false
            animateFloat(from = 1f, to = 0f, durationMs = 560L, onUpdate = { v ->
                tailProgress = v
                invalidate()
            }) {
                if (!idleLoopActive) return@animateFloat
                // 2) Reverse-write (erase) W top-right -> top-left
                isErasingW = true
                animateFloat(from = 1f, to = 0f, durationMs = 680L, usePenEase = true, onUpdate = { v ->
                    wProgress = v
                    invalidate()
                }) {
                    isErasingW = false
                    invalidate()
                    if (!idleLoopActive) return@animateFloat
                    // 3) Calm breath on just the square app icon
                    postDelayedTracked(420L) {
                        if (!idleLoopActive) return@postDelayedTracked
                        // 4) Write W back live + 5) Unfold I -> X
                        runWriteThenUnfold {
                            if (idleLoopActive) {
                                postDelayedTracked(4600L) {
                                    if (idleLoopActive) runIdleCycle()
                                }
                            }
                        }
                    }
                }
            }
        }

        private fun runWriteThenUnfold(onComplete: (() -> Unit)?) {
            isDrawingW = true
            isErasingW = false
            isExpandingTail = true
            tailProgress = 0f
            animateFloat(from = 0f, to = 1f, durationMs = 780L, usePenEase = true, onUpdate = { v ->
                wProgress = v
                invalidate()
            }) {
                isDrawingW = false
                triggerWSettleAndIconPulse()
                animateFloat(from = 0f, to = 1f, durationMs = 580L, onUpdate = { v ->
                    tailProgress = v
                    invalidate()
                }) {
                    tailProgress = 1f
                    wProgress = 1f
                    invalidate()
                    onComplete?.invoke()
                }
            }
        }

        private fun triggerWSettleAndIconPulse() {
            bounceAnimator?.cancel()
            bounceAnimator = ValueAnimator.ofFloat(1f, 1.055f, 0.99f, 1f).apply {
                duration = 420L
                interpolator = easeOut
                addUpdateListener {
                    wBounceScale = it.animatedValue as Float
                    invalidate()
                }
                start()
            }
            iconPulseAnimator?.cancel()
            iconPulseAnimator = ValueAnimator.ofFloat(1f, 1.045f, 1f).apply {
                duration = 460L
                interpolator = easeOut
                addUpdateListener {
                    val s = it.animatedValue as Float
                    linkedIconView.scaleX = s
                    linkedIconView.scaleY = s
                }
                start()
            }
        }

        private fun animateFloat(
            from: Float,
            to: Float,
            durationMs: Long,
            usePenEase: Boolean = false,
            onUpdate: (Float) -> Unit,
            onEnd: () -> Unit
        ) {
            activeAnimator?.cancel()
            var canceled = false
            val anim = ValueAnimator.ofFloat(0f, 1f).apply {
                duration = durationMs
                addUpdateListener {
                    val raw = it.animatedValue as Float
                    val e = if (usePenEase) penEase(raw) else raw
                    onUpdate(from + (to - from) * e)
                }
                addListener(object : AnimatorListenerAdapter() {
                    override fun onAnimationCancel(animation: Animator) {
                        canceled = true
                    }

                    override fun onAnimationEnd(animation: Animator) {
                        if (activeAnimator === animation) {
                            activeAnimator = null
                        }
                        if (!canceled) onEnd()
                    }
                })
            }
            activeAnimator = anim
            anim.start()
        }

        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            val hMode = MeasureSpec.getMode(heightMeasureSpec)
            val hSize = MeasureSpec.getSize(heightMeasureSpec)
            val h = if (hMode == MeasureSpec.EXACTLY || hMode == MeasureSpec.AT_MOST) {
                hSize
            } else {
                (31f * resources.displayMetrics.density).toInt()
            }
            val w = (h * aspectRatio + 0.5f).toInt()
            setMeasuredDimension(w, h)
        }

        override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
            super.onSizeChanged(w, h, oldw, oldh)
            dstFull.set(0f, 0f, w.toFloat(), h.toFloat())
            dstW.set(0f, 0f, w * slices[0].rightFrac, h.toFloat())
        }

        override fun onDetachedFromWindow() {
            idleLoopActive = false
            clearPending()
            linkedIconView.scaleX = 1f
            linkedIconView.scaleY = 1f
            super.onDetachedFromWindow()
        }

        override fun onDraw(canvas: Canvas) {
            val w = width.toFloat()
            val h = height.toFloat()
            if (w <= 0f || h <= 0f || wordmarkBmp.isRecycled) return

            // Fast zero-seam path at rest.
            if (wProgress >= 0.999f && tailProgress >= 0.999f && kotlin.math.abs(wBounceScale - 1f) < 0.001f) {
                canvas.drawBitmap(wordmarkBmp, srcFull, dstFull, bitmapPaint)
                return
            }

            // Draw trailing 7 letters (I E S F L I X) cascading behind W.
            if (tailProgress > 0.001f) {
                val bw = wordmarkBmp.width
                val bh = wordmarkBmp.height
                val totalTrail = slices.size - 1
                for (i in totalTrail downTo 1) {
                    val slice = slices[i]
                    val orderIdx = if (isExpandingTail) (i - 1) else (totalTrail - i)
                    val staggerStart = orderIdx * 0.068f
                    val span = 0.58f
                    val rawLocal = ((if (isExpandingTail) tailProgress else (1f - tailProgress)) - staggerStart) / span
                    val clamped = rawLocal.coerceIn(0f, 1f)
                    val eased = if (isExpandingTail) {
                        easeOut.getInterpolation(clamped)
                    } else {
                        1f - easeTuck.getInterpolation(clamped)
                    }
                    if (eased <= 0.005f) continue

                    val leftPx = slice.leftFrac * w
                    val rightPx = slice.rightFrac * w
                    val sliceW = rightPx - leftPx
                    val shiftX = slice.collapseShiftFrac * w * (1f - eased)
                    val scaleX = 0.72f + 0.28f * eased
                    val scaleY = 0.95f + 0.05f * eased
                    val centerY = h * 0.52f
                    val halfH = (h * 0.5f) * scaleY

                    srcLetter.set((slice.leftFrac * bw).toInt(), 0, (slice.rightFrac * bw).toInt(), bh)
                    dstLetter.set(
                        leftPx + shiftX,
                        centerY - halfH,
                        leftPx + shiftX + sliceW * scaleX,
                        centerY + halfH
                    )
                    letterPaint.alpha = (255f * (eased * 1.15f).coerceIn(0f, 1f)).toInt()
                    canvas.drawBitmap(wordmarkBmp, srcLetter, dstLetter, letterPaint)
                }
            }

            // Draw the arched gold "W" with optional 4-stroke handwriting mask + warm tip glow.
            if (wProgress > 0.001f) {
                val pivotX = dstW.width() * 0.52f
                val pivotY = h * 0.52f
                val hasBounce = kotlin.math.abs(wBounceScale - 1f) >= 0.001f
                if (hasBounce) {
                    canvas.save()
                    canvas.scale(wBounceScale, wBounceScale, pivotX, pivotY)
                }
                if (wProgress >= 0.999f) {
                    canvas.drawBitmap(wordmarkBmp, srcW, dstW, bitmapPaint)
                } else {
                    wMaskBmp.eraseColor(Color.TRANSPARENT)
                    for (seg in wSegs) {
                        val local = ((wProgress - seg.startFrac) / (seg.endFrac - seg.startFrac)).coerceIn(0f, 1f)
                        if (local <= 0f) continue
                        wMaskPaint.strokeWidth = seg.strokeWidth
                        wMaskCanvas.save()
                        wMaskCanvas.clipRect(seg.clipX, 0f, seg.clipX + seg.clipW, maskH.toFloat())
                        val ex = seg.x1 + (seg.x2 - seg.x1) * local
                        val ey = seg.y1 + (seg.y2 - seg.y1) * local
                        wMaskCanvas.drawLine(seg.x1, seg.y1, ex, ey, wMaskPaint)
                        wMaskCanvas.restore()
                    }
                    val saved = canvas.saveLayer(dstW, null)
                    canvas.drawBitmap(wordmarkBmp, srcW, dstW, bitmapPaint)
                    canvas.drawBitmap(wMaskBmp, null, dstW, dstInPaint)
                    canvas.restoreToCount(saved)

                    if ((isDrawingW || isErasingW) && wProgress in 0.02f..0.98f) {
                        var tipX = 18f
                        var tipY = 0f
                        for (seg in wSegs) {
                            if (wProgress <= seg.endFrac || seg === wSegs.last()) {
                                val l = ((wProgress - seg.startFrac) / (seg.endFrac - seg.startFrac)).coerceIn(0f, 1f)
                                tipX = seg.x1 + (seg.x2 - seg.x1) * l
                                tipY = seg.y1 + (seg.y2 - seg.y1) * l
                                break
                            }
                        }
                        val edgeFade = (kotlin.math.min(wProgress, 1f - wProgress) / 0.12f).coerceIn(0f, 1f)
                        val sx = dstW.width() / maskW.toFloat()
                        val sy = h / maskH.toFloat()
                        val glowR = (if (isDrawingW) 20f else 17f) * sy
                        canvas.save()
                        canvas.translate(tipX * sx, tipY * sy)
                        canvas.scale(glowR, glowR)
                        tipGlowPaint.shader = tipGlowShader
                        tipGlowPaint.alpha = (230f * edgeFade).toInt()
                        canvas.drawCircle(0f, 0f, 1f, tipGlowPaint)
                        canvas.restore()
                    }
                }
                if (hasBounce) {
                    canvas.restore()
                }
            }
        }
    }


    // Crisp hardware anti-aliased rounded border drawn via EVEN_ODD concentric paths.
    // Eliminates GradientDrawable stroke inset/corner-thickness mismatches and clipToOutline corner artifacts.
    private class CardBorderDrawable(
        private val outerRadiusPx: Float,
        private val outerInsetPx: Float,
        private val strokeWidthPx: Float,
        private val strokeColor: Int,
        private val fillColor: Int
    ) : Drawable() {

        private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            color = strokeColor
        }
        private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            color = fillColor
        }
        private val ringPath = Path().apply {
            fillType = Path.FillType.EVEN_ODD
        }
        private val outerRect = RectF()
        private val innerRect = RectF()
        private var currentInnerRadius = 0f

        override fun onBoundsChange(bounds: Rect) {
            super.onBoundsChange(bounds)
            rebuildPath(bounds)
        }

        private fun rebuildPath(b: Rect) {
            outerRect.set(
                b.left + outerInsetPx,
                b.top + outerInsetPx,
                b.right - outerInsetPx,
                b.bottom - outerInsetPx
            )
            innerRect.set(
                outerRect.left + strokeWidthPx,
                outerRect.top + strokeWidthPx,
                outerRect.right - strokeWidthPx,
                outerRect.bottom - strokeWidthPx
            )
            val maxOuterR = (kotlin.math.min(outerRect.width(), outerRect.height()) * 0.5f).coerceAtLeast(0f)
            val outerR = outerRadiusPx.coerceIn(0f, maxOuterR)
            currentInnerRadius = (outerR - strokeWidthPx).coerceAtLeast(0f)

            ringPath.reset()
            ringPath.fillType = Path.FillType.EVEN_ODD
            if (outerRect.width() > 0f && outerRect.height() > 0f) {
                ringPath.addRoundRect(outerRect, outerR, outerR, Path.Direction.CW)
            }
            if (innerRect.width() > 0f && innerRect.height() > 0f) {
                ringPath.addRoundRect(innerRect, currentInnerRadius, currentInnerRadius, Path.Direction.CW)
            }
        }

        override fun draw(canvas: Canvas) {
            if (outerRect.isEmpty) {
                rebuildPath(bounds)
            }
            if (fillColor != Color.TRANSPARENT && innerRect.width() > 0f && innerRect.height() > 0f) {
                canvas.drawRoundRect(innerRect, currentInnerRadius, currentInnerRadius, fillPaint)
            }
            if (strokeColor != Color.TRANSPARENT && !ringPath.isEmpty) {
                canvas.drawPath(ringPath, strokePaint)
            }
        }

        override fun setAlpha(alpha: Int) {
            strokePaint.alpha = (Color.alpha(strokeColor) * alpha) / 255
            fillPaint.alpha = (Color.alpha(fillColor) * alpha) / 255
            invalidateSelf()
        }

        override fun setColorFilter(colorFilter: android.graphics.ColorFilter?) {
            strokePaint.colorFilter = colorFilter
            fillPaint.colorFilter = colorFilter
            invalidateSelf()
        }

        @Deprecated("Deprecated in Java")
        override fun getOpacity(): Int = android.graphics.PixelFormat.TRANSLUCENT

        override fun getConstantState(): ConstantState = object : ConstantState() {
            override fun newDrawable(): Drawable = CardBorderDrawable(
                outerRadiusPx, outerInsetPx, strokeWidthPx, strokeColor, fillColor
            )
            override fun getChangingConfigurations(): Int = 0
        }
    }

    // Perfectly centered, hardware-accelerated warm-gold outer halo built from concentric
    // rounded-rect layers. Replaces Android 9+'s directional overhead spotlight elevation shadow
    // so the glow sits identically dead-center on left, center, and right shelf cards (API 23-35).
    private class CardGlowDrawable(
        private val cardRadiusPx: Float,
        private val glowOutsetPx: Float,
        private val glowColor: Int
    ) : Drawable() {

        private val layerCount = 10
        private val layerAlphas = intArrayOf(4, 6, 8, 11, 14, 17, 20, 23, 25, 28)
        private val layerRects = Array(layerCount) { RectF() }
        private val layerRadii = FloatArray(layerCount)
        private val layerPaints = Array(layerCount) { idx ->
            Paint(Paint.ANTI_ALIAS_FLAG).apply {
                style = Paint.Style.FILL
                color = Color.argb(
                    layerAlphas[idx],
                    Color.red(glowColor),
                    Color.green(glowColor),
                    Color.blue(glowColor)
                )
            }
        }
        private var currentAlpha = 255
        private var boundsReady = false

        override fun onBoundsChange(bounds: Rect) {
            super.onBoundsChange(bounds)
            rebuildLayers(bounds)
        }

        private fun rebuildLayers(b: Rect) {
            if (b.isEmpty) {
                boundsReady = false
                return
            }
            val stepPx = glowOutsetPx / layerCount.toFloat()
            for (i in 0 until layerCount) {
                val inset = stepPx * i
                val r = layerRects[i]
                r.set(
                    b.left + inset,
                    b.top + inset,
                    b.right - inset,
                    b.bottom - inset
                )
                val maxR = (kotlin.math.min(r.width(), r.height()) * 0.5f).coerceAtLeast(0f)
                val spreadRemaining = (glowOutsetPx - inset).coerceAtLeast(0f)
                layerRadii[i] = (cardRadiusPx + spreadRemaining).coerceIn(0f, maxR)
            }
            boundsReady = true
        }

        override fun draw(canvas: Canvas) {
            if (!boundsReady) rebuildLayers(bounds)
            if (!boundsReady) return
            for (i in 0 until layerCount) {
                val r = layerRects[i]
                if (r.width() > 0f && r.height() > 0f) {
                    canvas.drawRoundRect(r, layerRadii[i], layerRadii[i], layerPaints[i])
                }
            }
        }

        override fun setAlpha(alpha: Int) {
            if (currentAlpha == alpha) return
            currentAlpha = alpha
            for (i in 0 until layerCount) {
                layerPaints[i].alpha = (layerAlphas[i] * alpha) / 255
            }
            invalidateSelf()
        }

        override fun setColorFilter(colorFilter: android.graphics.ColorFilter?) {
            for (i in 0 until layerCount) {
                layerPaints[i].colorFilter = colorFilter
            }
            invalidateSelf()
        }

        @Deprecated("Deprecated in Java")
        override fun getOpacity(): Int = android.graphics.PixelFormat.TRANSLUCENT

        override fun getConstantState(): ConstantState = object : ConstantState() {
            override fun newDrawable(): Drawable = CardGlowDrawable(cardRadiusPx, glowOutsetPx, glowColor)
            override fun getChangingConfigurations(): Int = 0
        }
    }

}
