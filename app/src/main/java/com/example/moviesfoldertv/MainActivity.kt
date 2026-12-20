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
import android.content.ContentUris
import android.content.Context
import android.content.Intent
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
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.os.FileObserver
import android.os.Handler
import android.os.Looper
import android.os.StatFs
import android.os.StrictMode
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
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

class MainActivity : Activity() {
    private enum class SortMode { ALPHABETIC, RECENT }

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
        val heightPx: Int
    )

    private data class VideoMeta(
        val durationMs: Long,
        val widthPx: Int,
        val heightPx: Int,
        val hasSubtitles: Boolean,
        val subtitlesChecked: Boolean,
        val ambientColor: Int
    )

    private data class RowNav(
        val playCard: View,
        val infoBtn: TextView,
        val deleteBtn: TextView
    )

    private data class StorageSnapshot(
        val movieBytes: Long,
        val totalBytes: Long,
        val usedBytes: Long,
        val otherBytes: Long,
        val freeBytes: Long,
        val usedPercent: Int,
        val available: Boolean
    )

    private lateinit var header: LinearLayout
    private lateinit var contentFrame: FrameLayout
    private lateinit var ambientGlowBack: View
    private lateinit var ambientGlowFront: View
    private lateinit var ambientBackdropBack: ImageView
    private lateinit var ambientBackdropFront: ImageView
    private lateinit var backdropScrim: View
    private lateinit var scroll: ScrollView
    private lateinit var list: LinearLayout
    private lateinit var subtitle: TextView
    private lateinit var sortButton: TextView
    private lateinit var refreshButton: TextView
    private lateinit var storageMoviesDot: View
    private lateinit var storageMoviesText: TextView
    private lateinit var storageOtherText: TextView
    private lateinit var storageFreeText: TextView
    private lateinit var storageMoviesSegment: View
    private lateinit var storageOtherSegment: View
    private lateinit var storageFreeSegment: View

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

    private var sortMode: SortMode = SortMode.ALPHABETIC
    @Volatile
    private var allItems: List<VideoItem> = emptyList()
    private var renderedItems: List<VideoItem> = emptyList()
    private val renderedRows = mutableListOf<RowNav>()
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
        private const val KEY_SORT_MODE = "sort_mode"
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
            """\b(web[-_. ]?dl|web[-_. ]?rip|blu[-_. ]?ray|bd[-_. ]?rip|br[-_. ]?rip|hd[-_. ]?rip|dvd[-_. ]?rip|dts[-_. ]?hd|ddp?5\.1|ddp?7\.1|aac\s?2\.0|aac\s?5\.1|h\.?264|h\.?265|yts\.mx|yts\.lt|dual[-_. ]?audio|director'?s[-_. ]?cut)\b""",
            RegexOption.IGNORE_CASE
        )
        private val RELEASE_TAG_REGEX = Regex(
            """^(2160p|1080p|720p|480p|360p|4k|uhd|fhd|hd|sd|bluray|bdrip|brrip|webrip|webdl|web|hdrip|dvdrip|hdtv|remux|cam|ts|hdcam|x264|x265|h264|h265|hevc|avc|av1|xvid|divx|10bit|8bit|hdr|hdr10|dv|dovi|aac|ac3|eac3|dts|atmos|truehd|flac|mp3|dual|multi|dubbed|subbed|remastered|extended|unrated|theatrical|proper|repack|internal|yify|yts|rarbg|evo|etrg|sparks|geckos|fgt|psa|tgx|galaxyrg|mx)$""",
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
        val prefs = getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        sortMode = if (prefs.getString(KEY_SORT_MODE, "az") == "recent") {
            SortMode.RECENT
        } else {
            SortMode.ALPHABETIC
        }
        tmdbStore = TmdbMetadataStore(applicationContext)
        buildScreen()
        requestPermissionsOrScan()
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (event.action == KeyEvent.ACTION_DOWN && activeDialog == null && !isPaused && !isFinishing && !isDestroyed) {
            val rowPath = focusedRowPath
            if (rowPath != null) {
                when (event.keyCode) {
                    KeyEvent.KEYCODE_INFO,
                    KeyEvent.KEYCODE_MENU,
                    KeyEvent.KEYCODE_BUTTON_Y,
                    KeyEvent.KEYCODE_I -> {
                        val item = allItems.firstOrNull { it.path == rowPath }
                        if (item != null) {
                            val metaNow = videoMetaCache[cacheKey(item)]
                            val durNow = if (item.durationMs > 0L) item.durationMs else metaNow?.durationMs ?: 0L
                            val entryNow = lookupTmdbEntry(item, durNow)
                            if (entryNow != null && entryNow.matched) {
                                showMovieInfoDialog(item, entryNow, durNow, metaNow?.hasSubtitles == true)
                                return true
                            }
                        }
                    }
                    KeyEvent.KEYCODE_MEDIA_PLAY,
                    KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE -> {
                        val item = allItems.firstOrNull { it.path == rowPath }
                        if (item != null) {
                            openInTclPlayer(item)
                            return true
                        }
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
        ambientDebounceRunnable?.let { mainHandler.removeCallbacks(it) }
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
        if (wasPaused) {
            wasPaused = false
            if (initialScanStarted && ::list.isInitialized && hasReadPermission()) {
                loadMoviesAsync(preserveFocus = true, forceRebuild = false)
            }
        }
    }

    override fun onDestroy() {
        scanGeneration.incrementAndGet()
        previewToken.incrementAndGet()
        ambientGeneration.incrementAndGet()
        backdropGeneration.incrementAndGet()
        stopFolderWatchers()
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
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(BASE_BG_COLOR)
        }

        // Pinned opaque single-horizon top bar (never shows scrolled content behind it)
        header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(48), dp(24), dp(48), dp(16))
            setBackgroundColor(BASE_BG_COLOR)
            clipChildren = false
            clipToPadding = false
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
            contentDescription = "Movies app icon"
        }
        iconFrame.addView(iconView, FrameLayout.LayoutParams(-1, -1))
        header.addView(iconFrame, LinearLayout.LayoutParams(dp(42), dp(42)).apply { rightMargin = dp(14) })

        val titleCol = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }
        val titleText = TextView(this).apply {
            text = "Movies"
            textSize = 24f
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            setTextColor(0xFFFAFAFA.toInt())
        }
        subtitle = TextView(this).apply {
            text = "Scanning /sdcard/Movies…"
            textSize = 13f
            setTextColor(0xFF71717A.toInt())
            setPadding(0, dp(1), 0, 0)
        }
        titleCol.addView(titleText)
        titleCol.addView(subtitle)
        header.addView(titleCol, LinearLayout.LayoutParams(0, -2, 1f))

        // Intuitive color-coded inline storage widget
        val storageWidget = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, 0, dp(22), 0)
        }
        val storageLabelRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }

        storageMoviesDot = View(this).apply {
            background = dotDrawable(ACCENT_GOLD)
        }
        storageMoviesText = TextView(this).apply {
            text = "Movies —"
            textSize = 11.5f
            maxLines = 1
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setTextColor(0xFFFDE68A.toInt())
        }

        val otherDot = View(this).apply {
            background = dotDrawable(COLOR_OTHER_BLUE)
        }
        storageOtherText = TextView(this).apply {
            text = "Other —"
            textSize = 11.5f
            maxLines = 1
            setTextColor(0xFF93C5FD.toInt())
        }

        storageFreeText = TextView(this).apply {
            text = ""
            textSize = 11.5f
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setTextColor(0xFFE4E4E7.toInt())
            gravity = Gravity.END
        }

        storageLabelRow.addView(storageMoviesDot, LinearLayout.LayoutParams(dp(7), dp(7)).apply { rightMargin = dp(5) })
        storageLabelRow.addView(storageMoviesText, LinearLayout.LayoutParams(-2, -2).apply { rightMargin = dp(10) })
        storageLabelRow.addView(otherDot, LinearLayout.LayoutParams(dp(7), dp(7)).apply { rightMargin = dp(5) })
        storageLabelRow.addView(storageOtherText, LinearLayout.LayoutParams(-2, -2).apply { rightMargin = dp(10) })
        storageLabelRow.addView(storageFreeText, LinearLayout.LayoutParams(0, -2, 1f))
        storageWidget.addView(storageLabelRow, LinearLayout.LayoutParams(-1, -2))

        val segmentedTrack = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(3).toFloat()
                setColor(0xFF202026.toInt())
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
        storageWidget.addView(segmentedTrack, LinearLayout.LayoutParams(-1, dp(6)).apply { topMargin = dp(6) })

        header.addView(storageWidget, LinearLayout.LayoutParams(dp(362), -2))

        sortButton = makeActionButton(sortLabel(), role = ButtonRole.PRIMARY) {
            toggleSortMode()
        }.apply {
            id = View.generateViewId()
            minWidth = dp(126)
            maxLines = 1
        }
        header.addView(sortButton, LinearLayout.LayoutParams(-2, dp(42)).apply { rightMargin = dp(10) })

        refreshButton = makeActionButton("↻  Refresh", role = ButtonRole.PRIMARY) {
            scanAndRefresh(preserveFocus = false)
        }.apply {
            id = View.generateViewId()
        }
        header.addView(refreshButton, LinearLayout.LayoutParams(-2, dp(42)))

        sortButton.nextFocusRightId = refreshButton.id
        sortButton.nextFocusLeftId = sortButton.id
        refreshButton.nextFocusLeftId = sortButton.id
        refreshButton.nextFocusRightId = refreshButton.id

        root.addView(header, LinearLayout.LayoutParams(-1, -2))

        val divider = View(this).apply { setBackgroundColor(0xFF1E1E24.toInt()) }
        root.addView(divider, LinearLayout.LayoutParams(-1, dp(1)))

        list = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(44), dp(14), dp(44), dp(28))
            clipChildren = false
            clipToPadding = false
        }
        contentFrame = FrameLayout(this).apply {
            setBackgroundColor(BASE_BG_COLOR)
        }
        ambientGlowBack = View(this).apply { alpha = 1f }
        ambientGlowFront = View(this).apply { alpha = 0f }
        contentFrame.addView(ambientGlowBack, FrameLayout.LayoutParams(-1, -1))
        contentFrame.addView(ambientGlowFront, FrameLayout.LayoutParams(-1, -1))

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
        contentFrame.addView(ambientBackdropBack, FrameLayout.LayoutParams(-1, -1))
        contentFrame.addView(ambientBackdropFront, FrameLayout.LayoutParams(-1, -1))

        backdropScrim = View(this).apply {
            val horizScrim = GradientDrawable(
                GradientDrawable.Orientation.LEFT_RIGHT,
                intArrayOf(
                    0xDF0B0B0D.toInt(),
                    0xC60B0B0D.toInt(),
                    0x7A0B0B0D.toInt()
                )
            )
            val vertScrim = GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM,
                intArrayOf(
                    0xA60B0B0D.toInt(),
                    0x380B0B0D.toInt(),
                    0xCF0B0B0D.toInt()
                )
            )
            background = LayerDrawable(arrayOf(horizScrim, vertScrim))
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        contentFrame.addView(backdropScrim, FrameLayout.LayoutParams(-1, -1))

        scroll = ScrollView(this).apply {
            isFillViewport = false
            isVerticalScrollBarEnabled = false
            setBackgroundColor(Color.TRANSPARENT)
            clipChildren = true
            clipToPadding = true
            addView(list)
        }
        contentFrame.addView(scroll, FrameLayout.LayoutParams(-1, -1))
        root.addView(contentFrame, LinearLayout.LayoutParams(-1, 0, 1f))

        setContentView(root)
        refreshButton.post { refreshButton.requestFocus() }
    }

    private enum class ButtonRole { PRIMARY, SECONDARY, DESTRUCTIVE }

    private fun sortLabel(): String = if (sortMode == SortMode.RECENT) "Sort: Recent" else "Sort: A–Z"

    private fun toggleSortMode() {
        sortMode = if (sortMode == SortMode.ALPHABETIC) SortMode.RECENT else SortMode.ALPHABETIC
        getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_SORT_MODE, if (sortMode == SortMode.RECENT) "recent" else "az")
            .apply()
        sortButton.text = sortLabel()
        scroll.scrollTo(0, 0)
        if (allItems.isNotEmpty()) {
            val sorted = sortItems(allItems)
            renderMovies(sorted, latestStorage, scanGeneration.get(), preserveFocus = true, focusHeader = true)
            scroll.post {
                if (!isFinishing && !isDestroyed) {
                    scroll.scrollTo(0, 0)
                }
            }
        }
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
        return entry != null && entry.matched && entry.artworkFile.isNotEmpty()
    }

    private fun preferredBaseBitmap(item: VideoItem, durationMs: Long): Bitmap? {
        val entry = lookupTmdbEntry(item, durationMs)
        if (entry != null && entry.matched && entry.artworkFile.isNotEmpty()) {
            val art = tmdbArtCache.get(entry.artworkFile)
            if (art != null && !art.isRecycled) return art
        }
        val local = thumbnailCache.get(cacheKey(item))
        return if (local != null && !local.isRecycled) local else null
    }

    private fun sortKeyFor(item: VideoItem): String {
        val raw = displayTitleFor(item).trim().lowercase(Locale.US)
        val stripped = raw.replace(SORT_LEADING_ARTICLE_REGEX, "").trim()
        return stripped.ifEmpty { raw }
    }

    private fun sortItems(items: List<VideoItem>): List<VideoItem> {
        return when (sortMode) {
            SortMode.ALPHABETIC -> items.sortedWith(
                compareBy<VideoItem> { sortKeyFor(it) }
                    .thenBy { displayTitleFor(it).lowercase(Locale.US) }
            )
            SortMode.RECENT -> items.sortedWith(
                compareByDescending<VideoItem> { it.modifiedMs }
                    .thenBy { sortKeyFor(it) }
            )
        }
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

    private fun thumbBorderDrawable(focused: Boolean): GradientDrawable {
        return GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = dp(9).toFloat()
            setColor(Color.TRANSPARENT)
            setStroke(dp(1), if (focused) 0x99F9BA17.toInt() else 0xFF222228.toInt())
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

    private fun ensureVisibleWithMargin(row: View) {
        row.post {
            if (isFinishing || isDestroyed) return@post
            val scrollTop = scroll.scrollY
            val scrollHeight = scroll.height
            if (scrollHeight <= 0) return@post
            val margin = dp(28)
            val rowTop = row.top
            val rowBottom = row.bottom
            if (rowTop - margin < scrollTop) {
                scroll.smoothScrollTo(0, (rowTop - margin).coerceAtLeast(0))
            } else if (rowBottom + margin > scrollTop + scrollHeight) {
                scroll.smoothScrollTo(0, (rowBottom + margin - scrollHeight).coerceAtLeast(0))
            }
        }
    }

    private fun makeActionButton(label: String, role: ButtonRole, action: () -> Unit): TextView {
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
                if (focused && role == ButtonRole.PRIMARY) {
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
        list.removeAllViews()
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(dp(32), dp(42), dp(32), dp(42))
            background = rowBackground(focused = false)
        }
        card.addView(TextView(this).apply {
            text = "Allow media access to browse /sdcard/Movies"
            textSize = 18f
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setTextColor(0xFFFAFAFA.toInt())
            gravity = Gravity.CENTER
        })
        card.addView(TextView(this).apply {
            text = "Select Refresh in the top right and choose Allow when prompted."
            textSize = 14f
            setTextColor(0xFF71717A.toInt())
            gravity = Gravity.CENTER
            setPadding(0, dp(8), 0, 0)
        })
        list.addView(card, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(12) })
        refreshButton.requestFocus()
    }

    private fun moviesDirectory(): File = File(Environment.getExternalStorageDirectory(), "Movies")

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

        val kept = mutableListOf<String>()
        var yearFound: Int? = null

        for ((idx, rawToken) in tokens.withIndex()) {
            val token = rawToken.trim('(', ')', '-', '–', '—', ' ')
            if (token.isEmpty()) continue

            if (idx > 0 && YEAR_REGEX.matches(token)) {
                yearFound = token.toIntOrNull()
                break
            }
            if (RELEASE_TAG_REGEX.matches(token)) {
                break
            }
            kept.add(token)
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
        subtitle.text = "Scanning /sdcard/Movies…"

        ioExecutor.execute {
            val files = collectVideoFilesOnDisk(moviesDirectory())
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
                if (!forceRebuild && sortedItems == renderedItems && list.childCount > 0) {
                    updateStorageUi(storage)
                    updateSubtitle(sortedItems.size)
                    return@post
                }
                renderMovies(sortedItems, storage, generation, preserveFocus, focusHeader = false)
            }
        }
    }

    private fun queryMovies(): List<VideoItem> {
        val dir = moviesDirectory()
        val moviesPrefix = dir.absolutePath.trimEnd('/') + "/"
        val itemsByCanonicalPath = LinkedHashMap<String, VideoItem>()

        val collection = MediaStore.Video.Media.EXTERNAL_CONTENT_URI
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

        val selection: String
        val selectionArgs: Array<String>
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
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
                    val mime = c.getString(mimeCol) ?: guessMimeType(name)
                    val rawPath = if (pathCol >= 0) c.getString(pathCol) else null
                    val actualPath = rawPath ?: File(dir, name).absolutePath
                    val file = File(actualPath)
                    if (rawPath != null && !file.exists()) continue
                    if (file.exists() && file.name.startsWith(".")) continue

                    val sizeFromStore = if (sizeCol >= 0) c.getLong(sizeCol) else 0L
                    val sizeBytes = if (sizeFromStore > 0L) sizeFromStore else file.length().coerceAtLeast(0L)
                    val modSec = if (modCol >= 0) c.getLong(modCol) else 0L
                    val fileModMs = if (file.exists()) file.lastModified() else 0L
                    val modifiedMs = maxOf(modSec * 1000L, fileModMs)
                    val durationMs = if (durCol >= 0) c.getLong(durCol).coerceAtLeast(0L) else 0L
                    val widthPx = if (widthCol >= 0) c.getInt(widthCol).coerceAtLeast(0) else 0
                    val heightPx = if (heightCol >= 0) c.getInt(heightCol).coerceAtLeast(0) else 0
                    val key = canonicalKey(actualPath)
                    itemsByCanonicalPath[key] = VideoItem(
                        uri = uri,
                        name = name,
                        cleanTitle = cleanMovieTitle(name),
                        mime = mime,
                        path = actualPath,
                        sizeBytes = sizeBytes,
                        modifiedMs = modifiedMs,
                        durationMs = durationMs,
                        widthPx = widthPx,
                        heightPx = heightPx
                    )
                }
            }
        } catch (_: Exception) {
            // Fall through to direct disk scan below if MediaStore query fails.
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
                    heightPx = 0
                )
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
        val movieBytes = items.sumOf { it.sizeBytes.coerceAtLeast(0L) }
        return try {
            val stats = StatFs(Environment.getExternalStorageDirectory().absolutePath)
            val total = stats.totalBytes.coerceAtLeast(0L)
            val free = stats.availableBytes.coerceIn(0L, total)
            val used = (total - free).coerceAtLeast(0L)
            val clampedMovieBytes = movieBytes.coerceIn(0L, used)
            val otherBytes = (used - clampedMovieBytes).coerceAtLeast(0L)
            val usedPercent = if (total > 0L) {
                ((used.toDouble() / total.toDouble()) * 100.0).toInt().coerceIn(0, 100)
            } else {
                0
            }
            StorageSnapshot(movieBytes, total, used, otherBytes, free, usedPercent, available = true)
        } catch (_: Exception) {
            StorageSnapshot(movieBytes, 0L, 0L, 0L, 0L, 0, available = false)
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
            storageMoviesText.text = "Movies ${formatBytes(storage.movieBytes)}"
            storageOtherText.text = "Other ${formatBytes(storage.otherBytes)}"
            val moviesAccent = if (isCriticallyLow) ACCENT_CRIMSON else ACCENT_GOLD
            storageFreeText.text = if (isCriticallyLow) {
                "Low · ${formatBytes(storage.freeBytes)} free"
            } else {
                "${formatBytes(storage.freeBytes)} free / ${formatBytes(storage.totalBytes)}"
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
    }

    private fun updateSubtitle(count: Int) {
        subtitle.text = when (count) {
            0 -> "/sdcard/Movies  ·  Empty"
            1 -> "/sdcard/Movies  ·  1 file"
            else -> "/sdcard/Movies  ·  $count files"
        }
    }

    private fun renderMovies(
        items: List<VideoItem>,
        storage: StorageSnapshot,
        generation: Int,
        preserveFocus: Boolean,
        focusHeader: Boolean
    ) {
        stopHoverPreview()
        clearFocusedEndTime()
        renderedItems = items
        updateStorageUi(storage)
        updateSubtitle(items.size)
        list.removeAllViews()
        renderedRows.clear()

        if (items.isEmpty()) {
            focusedRowPath = null
            scheduleAmbientColor(0)
            scheduleBackdropFor(null, 0L)
            val emptyCard = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER
                setPadding(dp(32), dp(48), dp(32), dp(48))
                background = rowBackground(focused = false)
            }
            emptyCard.addView(TextView(this).apply {
                text = "No videos in /sdcard/Movies"
                textSize = 18f
                typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                setTextColor(0xFFFAFAFA.toInt())
                gravity = Gravity.CENTER
            })
            emptyCard.addView(TextView(this).apply {
                text = "Copy video files into the Movies folder and press Refresh."
                textSize = 14f
                setTextColor(0xFF71717A.toInt())
                gravity = Gravity.CENTER
                setPadding(0, dp(6), 0, 0)
            })
            list.addView(emptyCard, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8) })
            sortButton.nextFocusDownId = View.NO_ID
            refreshButton.nextFocusDownId = View.NO_ID
            refreshButton.requestFocus()
            return
        }

        val retryTmdb = forceTmdbRetry
        forceTmdbRetry = false

        items.forEachIndexed { index, item ->
            val (rowView, nav) = createVideoRow(item, index, items, generation, retryTmdb)
            renderedRows.add(nav)
            list.addView(rowView, LinearLayout.LayoutParams(-1, -2))
        }

        rebuildRowFocusChain()
        val playCards = renderedRows.map { it.playCard }

        if (focusHeader) {
            sortButton.post {
                if (!isFinishing && !isDestroyed) {
                    sortButton.requestFocus()
                }
            }
            return
        }

        val targetPath = if (preserveFocus) lastFocusedPath else null
        val matchIndex = if (targetPath != null) items.indexOfFirst { it.path == targetPath } else -1
        val focusView = if (matchIndex >= 0) playCards[matchIndex] else playCards.first()
        focusView.post {
            if (!isFinishing && !isDestroyed) {
                focusView.requestFocus()
            }
        }
    }

    private fun buildTypographicMeta(item: VideoItem, widthPx: Int, heightPx: Int): String {
        val parts = mutableListOf(formatBytes(item.sizeBytes))
        val resLabel = formatResolution(widthPx, heightPx)
        if (resLabel != null) {
            parts.add(resLabel)
        }
        val ext = item.name.substringAfterLast('.', "").uppercase(Locale.US)
        if (ext.isNotEmpty() && ext != item.name.uppercase(Locale.US)) {
            parts.add(ext)
        }
        if (sortMode == SortMode.RECENT) {
            val rel = formatRelativeDate(item.modifiedMs)
            if (rel.isNotEmpty()) {
                parts.add(rel)
            }
        }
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

    private fun rebuildRowFocusChain() {
        if (renderedRows.isEmpty()) {
            sortButton.nextFocusDownId = View.NO_ID
            refreshButton.nextFocusDownId = View.NO_ID
            return
        }
        val firstRow = renderedRows.first()
        sortButton.nextFocusDownId = firstRow.playCard.id
        refreshButton.nextFocusDownId = if (firstRow.infoBtn.visibility == View.VISIBLE) {
            firstRow.infoBtn.id
        } else {
            firstRow.deleteBtn.id
        }

        for (i in renderedRows.indices) {
            val row = renderedRows[i]
            val card = row.playCard
            val info = row.infoBtn
            val del = row.deleteBtn
            val hasInfo = info.visibility == View.VISIBLE

            val upRightTarget = if (i == 0) {
                refreshButton.id
            } else {
                val prev = renderedRows[i - 1]
                if (prev.infoBtn.visibility == View.VISIBLE) prev.infoBtn.id else prev.deleteBtn.id
            }
            val downRightTarget = if (i == renderedRows.lastIndex) {
                if (hasInfo) info.id else del.id
            } else {
                val next = renderedRows[i + 1]
                if (next.infoBtn.visibility == View.VISIBLE) next.infoBtn.id else next.deleteBtn.id
            }

            card.nextFocusLeftId = card.id
            card.nextFocusRightId = if (hasInfo) info.id else del.id
            card.nextFocusUpId = if (i == 0) sortButton.id else renderedRows[i - 1].playCard.id
            card.nextFocusDownId = if (i == renderedRows.lastIndex) card.id else renderedRows[i + 1].playCard.id

            if (hasInfo) {
                info.nextFocusLeftId = card.id
                info.nextFocusRightId = del.id
                info.nextFocusUpId = upRightTarget
                info.nextFocusDownId = downRightTarget
            }

            del.nextFocusLeftId = if (hasInfo) info.id else card.id
            del.nextFocusRightId = del.id
            del.nextFocusUpId = if (i == 0) refreshButton.id else renderedRows[i - 1].deleteBtn.id
            del.nextFocusDownId = if (i == renderedRows.lastIndex) del.id else renderedRows[i + 1].deleteBtn.id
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

    private fun subtitleTextFor(item: VideoItem, entry: TmdbMetadataStore.TmdbEntry?): Pair<String, TextUtils.TruncateAt> {
        return if (entry != null && entry.matched && entry.mediaType == "tv" && entry.episodeTitle.isNotEmpty()) {
            entry.episodeTitle to TextUtils.TruncateAt.END
        } else {
            item.name to TextUtils.TruncateAt.MIDDLE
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

    private fun createVideoRow(
        item: VideoItem,
        index: Int,
        allItems: List<VideoItem>,
        generation: Int,
        forceTmdb: Boolean
    ): Pair<View, RowNav> {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(5), 0, dp(5))
            clipChildren = false
            clipToPadding = false
        }

        val thumbBorderView = View(this).apply {
            background = thumbBorderDrawable(focused = false)
        }

        val thumbBox = FrameLayout(this).apply {
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(9).toFloat()
                setColor(0xFF18181C.toInt())
            }
            outlineProvider = object : ViewOutlineProvider() {
                override fun getOutline(view: View, outline: Outline) {
                    outline.setRoundRect(0, 0, view.width, view.height, dp(9).toFloat())
                }
            }
            clipToOutline = true
        }

        // Clean dark placeholder until video frame fades in (no play glyph).
        val thumb = ImageView(this).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            contentDescription = "Thumbnail for ${item.name}"
        }
        thumbBox.addView(thumb, FrameLayout.LayoutParams(-1, -1))

        // Secondary layer for smooth multi-frame hover previews.
        val previewThumb = ImageView(this).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            alpha = 0f
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        thumbBox.addView(previewThumb, FrameLayout.LayoutParams(-1, -1))

        val cachedMeta = videoMetaCache[cacheKey(item)]
        val effectiveDuration = if (item.durationMs > 0L) item.durationMs else cachedMeta?.durationMs ?: 0L
        val effectiveW = if (item.widthPx > 0) item.widthPx else cachedMeta?.widthPx ?: 0
        val effectiveH = if (item.heightPx > 0) item.heightPx else cachedMeta?.heightPx ?: 0
        val cachedTmdb = lookupTmdbEntry(item, effectiveDuration)
        val initialDisplayTitle = if (cachedTmdb != null && cachedTmdb.matched && cachedTmdb.displayTitle.isNotEmpty()) {
            cachedTmdb.displayTitle
        } else {
            item.cleanTitle
        }

        val endsAtLabel = TextView(this).apply {
            textSize = 12.5f
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setTextColor(0xFFFDE68A.toInt())
            alpha = 0f
            maxLines = 1
        }

        val playCard = LinearLayout(this).apply {
            id = View.generateViewId()
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(10), dp(10), dp(18), dp(10))
            isFocusable = true
            isFocusableInTouchMode = true
            background = rowBackground(focused = false)
            clipChildren = false
            clipToPadding = false
            setOnFocusChangeListener { v, focused ->
                v.background = rowBackground(focused = focused)
                thumbBorderView.background = thumbBorderDrawable(focused = focused)
                animateFocus(v, focused, targetScale = 1.012f, focusedElevationDp = 8)
                if (focused) {
                    lastFocusedPath = item.path
                    focusedRowPath = item.path
                    ensureVisibleWithMargin(row)
                    val metaNow = videoMetaCache[cacheKey(item)]
                    val durNow = if (item.durationMs > 0L) item.durationMs else metaNow?.durationMs ?: 0L
                    setFocusedEndTime(item.path, endsAtLabel, durNow)
                    scheduleAmbientColor(metaNow?.ambientColor ?: 0)
                    scheduleBackdropFor(item, durNow)
                    scheduleHoverPreview(item, thumb, previewThumb, durNow)
                } else {
                    endsAtLabel.animate().cancel()
                    endsAtLabel.animate().alpha(0f).setDuration(120L).start()
                    if (focusedCardPath == item.path) {
                        clearFocusedEndTime()
                    }
                    if (activePreviewThumb === previewThumb) {
                        stopHoverPreview()
                    }
                }
            }
            setOnClickListener { openInTclPlayer(item) }
        }

        val durationLabel = TextView(this).apply {
            textSize = 11f
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setTextColor(0xFFF4F4F5.toInt())
            setPadding(dp(6), dp(2), dp(6), dp(2))
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(4).toFloat()
                setColor(0xCC09090B.toInt())
            }
            if (effectiveDuration > 0L) {
                text = formatDuration(effectiveDuration)
                visibility = View.VISIBLE
            } else {
                visibility = View.GONE
            }
        }
        val badgeParams = FrameLayout.LayoutParams(-2, -2).apply {
            gravity = Gravity.BOTTOM or Gravity.END
            rightMargin = dp(6)
            bottomMargin = dp(6)
        }
        thumbBox.addView(durationLabel, badgeParams)
        thumbBox.addView(thumbBorderView, FrameLayout.LayoutParams(-1, -1))

        playCard.addView(
            thumbBox,
            LinearLayout.LayoutParams(dp(188), dp(106)).apply { rightMargin = dp(20) }
        )

        val infoCol = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_VERTICAL
        }

        val cleanTitle = TextView(this).apply {
            text = initialDisplayTitle
            textSize = 18.5f
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setTextColor(0xFFFAFAFA.toInt())
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }

        val (initialSubText, initialSubEllipsize) = subtitleTextFor(item, cachedTmdb)
        val rawFilename = TextView(this).apply {
            text = initialSubText
            textSize = 12.5f
            setTextColor(0xFF71717A.toInt())
            maxLines = 1
            ellipsize = initialSubEllipsize
            setPadding(0, dp(3), 0, 0)
        }

        val metaRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(7), 0, 0)
        }

        val metaText = TextView(this).apply {
            text = buildTypographicMeta(item, effectiveW, effectiveH)
            textSize = 13.5f
            setTextColor(0xFFD4D4D8.toInt())
        }
        metaRow.addView(metaText, LinearLayout.LayoutParams(-2, -2))

        val subBadge = TextView(this).apply {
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
            visibility = if (cachedMeta?.hasSubtitles == true) View.VISIBLE else View.GONE
        }
        metaRow.addView(subBadge, LinearLayout.LayoutParams(-2, -2).apply { leftMargin = dp(10) })

        val tmdbCueText = formatTmdbCue(cachedTmdb)
        val tmdbBadge = TextView(this).apply {
            text = tmdbCueText
            textSize = 12.5f
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setTextColor(ACCENT_GOLD)
            visibility = if (tmdbCueText.isNotEmpty()) View.VISIBLE else View.GONE
        }
        metaRow.addView(tmdbBadge, LinearLayout.LayoutParams(-2, -2).apply { leftMargin = dp(12) })
        metaRow.addView(endsAtLabel, LinearLayout.LayoutParams(-2, -2).apply { leftMargin = dp(14) })

        infoCol.addView(cleanTitle)
        infoCol.addView(rawFilename)
        infoCol.addView(metaRow)
        playCard.addView(infoCol, LinearLayout.LayoutParams(0, -2, 1f))

        row.addView(playCard, LinearLayout.LayoutParams(0, -2, 1f).apply { rightMargin = dp(10) })

        val infoBtn = makeActionButton("Info", role = ButtonRole.SECONDARY) {
            val metaNow = videoMetaCache[cacheKey(item)]
            val durNow = if (item.durationMs > 0L) item.durationMs else metaNow?.durationMs ?: 0L
            val entryNow = lookupTmdbEntry(item, durNow)
            if (entryNow != null && entryNow.matched) {
                showMovieInfoDialog(item, entryNow, durNow, metaNow?.hasSubtitles == true)
            }
        }.apply {
            id = View.generateViewId()
            visibility = if (cachedTmdb != null && cachedTmdb.matched) View.VISIBLE else View.GONE
            setOnFocusChangeListener { v, focused ->
                v.background = buttonBackground(focused = focused, role = ButtonRole.SECONDARY)
                if (v is TextView) {
                    v.setTextColor(buttonTextColor(focused = focused, role = ButtonRole.SECONDARY))
                }
                animateFocus(v, focused, targetScale = 1.04f, focusedElevationDp = 6)
                if (focused) {
                    lastFocusedPath = item.path
                    focusedRowPath = item.path
                    ensureVisibleWithMargin(row)
                    stopHoverPreview()
                    clearFocusedEndTime()
                    val metaNow = videoMetaCache[cacheKey(item)]
                    val durNow = if (item.durationMs > 0L) item.durationMs else metaNow?.durationMs ?: 0L
                    scheduleAmbientColor(metaNow?.ambientColor ?: 0)
                    scheduleBackdropFor(item, durNow)
                }
            }
        }
        row.addView(infoBtn, LinearLayout.LayoutParams(-2, dp(44)).apply { rightMargin = dp(8) })

        val deleteBtn = makeActionButton("Delete", role = ButtonRole.DESTRUCTIVE) {
            val nextNeighbor = when {
                index + 1 < allItems.size -> allItems[index + 1].path
                index - 1 >= 0 -> allItems[index - 1].path
                else -> null
            }
            confirmDelete(item, nextNeighbor)
        }.apply {
            id = View.generateViewId()
            setOnFocusChangeListener { v, focused ->
                v.background = buttonBackground(focused = focused, role = ButtonRole.DESTRUCTIVE)
                if (v is TextView) {
                    v.setTextColor(buttonTextColor(focused = focused, role = ButtonRole.DESTRUCTIVE))
                }
                animateFocus(v, focused, targetScale = 1.04f, focusedElevationDp = 6)
                if (focused) {
                    lastFocusedPath = item.path
                    focusedRowPath = item.path
                    ensureVisibleWithMargin(row)
                    stopHoverPreview()
                    clearFocusedEndTime()
                    val metaNow = videoMetaCache[cacheKey(item)]
                    val durNow = if (item.durationMs > 0L) item.durationMs else metaNow?.durationMs ?: 0L
                    scheduleAmbientColor(metaNow?.ambientColor ?: 0)
                    scheduleBackdropFor(item, durNow)
                }
            }
        }
        row.addView(deleteBtn, LinearLayout.LayoutParams(-2, dp(44)))

        loadThumbnailAndMetaAsync(item, thumb, previewThumb, cleanTitle, rawFilename, tmdbBadge, infoBtn, durationLabel, metaText, subBadge, generation, forceTmdb)
        return row to RowNav(playCard, infoBtn, deleteBtn)
    }

    private fun cacheKey(item: VideoItem): String = "${item.path}:${item.sizeBytes}:${item.modifiedMs}"

    private fun loadThumbnailAndMetaAsync(
        item: VideoItem,
        thumb: ImageView,
        previewThumb: ImageView,
        cleanTitle: TextView,
        subtitleLabel: TextView,
        tmdbBadge: TextView,
        infoBtn: TextView,
        durationLabel: TextView,
        metaText: TextView,
        subBadge: TextView,
        generation: Int,
        forceTmdb: Boolean
    ) {
        val key = cacheKey(item)
        val cachedBitmap = thumbnailCache.get(key)
        val cachedMeta = videoMetaCache[key]
        val knownDuration = if (item.durationMs > 0L) item.durationMs else cachedMeta?.durationMs ?: 0L
        val cachedTmdb = lookupTmdbEntry(item, knownDuration)
        val cachedTmdbArt = if (cachedTmdb != null && cachedTmdb.matched && cachedTmdb.artworkFile.isNotEmpty()) {
            tmdbArtCache.get(cachedTmdb.artworkFile)?.takeIf { !it.isRecycled }
        } else {
            null
        }
        val subtitlesAlreadyChecked = cachedMeta?.subtitlesChecked == true
        val ambientAlreadyExtracted = (cachedMeta?.ambientColor ?: 0) != 0
        val hasCompleteMeta = (item.durationMs > 0L || (cachedMeta?.durationMs ?: 0L) > 0L) &&
            ((item.widthPx > 0 && item.heightPx > 0) || ((cachedMeta?.widthPx ?: 0) > 0 && (cachedMeta?.heightPx ?: 0) > 0)) &&
            subtitlesAlreadyChecked &&
            ambientAlreadyExtracted

        if (cachedTmdbArt != null) {
            thumb.tag = TAG_TMDB_ART
            thumb.setImageBitmap(cachedTmdbArt)
            thumb.alpha = 1f
        } else if (cachedBitmap != null && !cachedBitmap.isRecycled) {
            thumb.tag = null
            thumb.setImageBitmap(cachedBitmap)
            thumb.alpha = 1f
        }

        if (hasCompleteMeta && (cachedTmdbArt != null || cachedBitmap != null && !cachedBitmap.isRecycled)) {
            maybeResolveTmdbAsync(item, thumb, previewThumb, cleanTitle, subtitleLabel, tmdbBadge, infoBtn, knownDuration, generation, forceTmdb)
            return
        }

        val targetW = dp(376)
        val targetH = dp(212)
        thumbnailExecutor.execute {
            if (generation != scanGeneration.get() || isFinishing || isDestroyed) return@execute

            var bitmap: Bitmap? = if (cachedBitmap != null && !cachedBitmap.isRecycled) cachedBitmap else null
            var resolvedDurationMs = if (item.durationMs > 0L) item.durationMs else cachedMeta?.durationMs ?: 0L
            var resolvedW = if (item.widthPx > 0) item.widthPx else cachedMeta?.widthPx ?: 0
            var resolvedH = if (item.heightPx > 0) item.heightPx else cachedMeta?.heightPx ?: 0
            val resolvedHasSubs = if (subtitlesAlreadyChecked) {
                cachedMeta?.hasSubtitles == true
            } else {
                hasEmbeddedSubtitles(item.path)
            }

            if (bitmap == null && item.uri != null) {
                try {
                    bitmap = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                        contentResolver.loadThumbnail(item.uri, Size(targetW, targetH), null)
                    } else {
                        val videoId = ContentUris.parseId(item.uri)
                        @Suppress("DEPRECATION")
                        MediaStore.Video.Thumbnails.getThumbnail(
                            contentResolver,
                            videoId,
                            MediaStore.Video.Thumbnails.MINI_KIND,
                            null
                        )
                    }
                } catch (_: Exception) {
                    bitmap = null
                }
            }

            if (bitmap == null || resolvedDurationMs <= 0L || resolvedW <= 0 || resolvedH <= 0) {
                val retriever = MediaMetadataRetriever()
                try {
                    retriever.setDataSource(item.path)
                    if (resolvedDurationMs <= 0L) {
                        resolvedDurationMs = retriever
                            .extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)
                            ?.toLongOrNull() ?: 0L
                    }
                    if (resolvedW <= 0) {
                        resolvedW = retriever
                            .extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)
                            ?.toIntOrNull() ?: 0
                    }
                    if (resolvedH <= 0) {
                        resolvedH = retriever
                            .extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)
                            ?.toIntOrNull() ?: 0
                    }
                    if (bitmap == null) {
                        val candidates = listOf(5_000L, resolvedDurationMs / 3, 1_000L, 0L)
                        for (timeMs in candidates.distinct()) {
                            if (timeMs < 0L || (resolvedDurationMs > 0L && timeMs >= resolvedDurationMs)) continue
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
                            if (frame != null) {
                                bitmap = frame
                                break
                            }
                        }
                    }
                } catch (_: Exception) {
                    // Leave missing fields unavailable gracefully.
                } finally {
                    try {
                        retriever.release()
                    } catch (_: Exception) {
                    }
                }
            }

            val finalBitmap = bitmap
            if (finalBitmap != null && !finalBitmap.isRecycled && cachedBitmap == null) {
                thumbnailCache.put(key, finalBitmap)
            }
            val existingAmbient = videoMetaCache[key]?.ambientColor ?: 0
            val resolvedAmbient = when {
                existingAmbient != 0 -> existingAmbient
                finalBitmap != null && !finalBitmap.isRecycled -> extractAmbientColor(finalBitmap)
                else -> 0
            }

            videoMetaCache[key] = VideoMeta(
                durationMs = resolvedDurationMs,
                widthPx = resolvedW,
                heightPx = resolvedH,
                hasSubtitles = resolvedHasSubs,
                subtitlesChecked = true,
                ambientColor = resolvedAmbient
            )

            val finalDuration = resolvedDurationMs
            val finalW = resolvedW
            val finalH = resolvedH
            val finalHasSubs = resolvedHasSubs
            val finalAmbient = resolvedAmbient
            mainHandler.post {
                if (generation != scanGeneration.get() || isFinishing || isDestroyed || thumb.parent == null) {
                    return@post
                }
                if (thumb.tag != TAG_TMDB_ART && cachedBitmap == null && finalBitmap != null && !finalBitmap.isRecycled) {
                    thumb.alpha = 0f
                    thumb.setImageBitmap(finalBitmap)
                    thumb.animate().alpha(1f).setDuration(180L).start()
                }
                if (finalDuration > 0L && durationLabel.visibility != View.VISIBLE) {
                    durationLabel.text = formatDuration(finalDuration)
                    durationLabel.visibility = View.VISIBLE
                }
                val updatedMeta = buildTypographicMeta(item, finalW, finalH)
                if (metaText.text != updatedMeta) {
                    metaText.text = updatedMeta
                }
                subBadge.visibility = if (finalHasSubs) View.VISIBLE else View.GONE
                if (focusedCardPath == item.path) {
                    val durChanged = finalDuration > 0L && focusedCardDurationMs != finalDuration
                    if (durChanged) {
                        focusedCardDurationMs = finalDuration
                        updateFocusedEndTime()
                    }
                    if (finalAmbient != 0 && thumb.tag != TAG_TMDB_ART) {
                        scheduleAmbientColor(finalAmbient)
                    }
                    if (durChanged && finalDuration >= MIN_PREVIEW_DURATION_MS &&
                        activePreviewThumb === previewThumb &&
                        hoverPreviewCycleRunnable == null
                    ) {
                        scheduleHoverPreview(item, thumb, previewThumb, finalDuration)
                    }
                }
                maybeResolveTmdbAsync(item, thumb, previewThumb, cleanTitle, subtitleLabel, tmdbBadge, infoBtn, finalDuration, generation, forceTmdb)
            }
        }
    }

    private fun maybeResolveTmdbAsync(
        item: VideoItem,
        thumb: ImageView,
        previewThumb: ImageView,
        cleanTitle: TextView,
        subtitleLabel: TextView,
        tmdbBadge: TextView,
        infoBtn: TextView,
        durationMs: Long,
        generation: Int,
        forceRetry: Boolean
    ) {
        if (!::tmdbStore.isInitialized || isFinishing || isDestroyed) return
        val localKey = cacheKey(item)
        val tmdbKey = tmdbStore.cacheKeyFor(item.name, item.sizeBytes, durationMs)
        if (forceRetry) {
            tmdbAttemptedThisSession.remove(tmdbKey)
        }
        val cachedEntry = tmdbStore.getCached(tmdbKey)
            ?: tmdbStore.findCachedForFile(item.name, item.sizeBytes)
        val needsArtLoad = cachedEntry != null &&
            cachedEntry.matched &&
            cachedEntry.artworkFile.isNotEmpty() &&
            tmdbArtCache.get(cachedEntry.artworkFile)?.takeIf { !it.isRecycled } == null
        val needsNetworkLookup = tmdbStore.isConfigured() &&
            (forceRetry || tmdbAttemptedThisSession.add(tmdbKey))

        if (!needsArtLoad && !needsNetworkLookup) return

        val targetW = dp(376)
        val targetH = dp(212)
        tmdbExecutor.execute {
            if (generation != scanGeneration.get() || isFinishing || isDestroyed) return@execute

            val entry = if (needsNetworkLookup) {
                val (queryTitle, filenameYear) = splitTitleAndYear(item.name)
                tmdbStore.resolveAndCache(
                    key = tmdbKey,
                    rawFilename = item.name,
                    queryTitle = queryTitle,
                    filenameYear = filenameYear,
                    durationMs = durationMs,
                    forceRetryUnmatched = forceRetry
                ) ?: cachedEntry
            } else {
                cachedEntry
            }

            if (entry == null || !entry.matched || generation != scanGeneration.get() || isFinishing || isDestroyed) {
                return@execute
            }

            var artBitmap = if (entry.artworkFile.isNotEmpty()) {
                tmdbArtCache.get(entry.artworkFile)?.takeIf { !it.isRecycled }
            } else {
                null
            }
            if (artBitmap == null && entry.artworkFile.isNotEmpty()) {
                if (entry.isBackdrop) {
                    // Decode w1280 backdrop ONCE (RGB_565) for both background & scaled card thumbnail.
                    var fullBg = bgBackdropCache.get(entry.artworkFile)?.takeIf { !it.isRecycled }
                    if (fullBg == null) {
                        val bgW = maxOf(contentFrame.width, dp(960)).coerceAtMost(1280)
                        val bgH = maxOf(contentFrame.height, dp(540)).coerceAtMost(720)
                        fullBg = tmdbStore.loadArtworkBitmap(entry, bgW, bgH, Bitmap.Config.RGB_565)
                        if (fullBg != null && !fullBg.isRecycled) {
                            bgBackdropCache.put(entry.artworkFile, fullBg)
                        }
                    }
                    if (fullBg != null && !fullBg.isRecycled) {
                        artBitmap = if (fullBg.width > targetW || fullBg.height > targetH) {
                            val scale = minOf(targetW.toFloat() / fullBg.width, targetH.toFloat() / fullBg.height)
                            val dstW = (fullBg.width * scale).toInt().coerceAtLeast(1)
                            val dstH = (fullBg.height * scale).toInt().coerceAtLeast(1)
                            Bitmap.createScaledBitmap(fullBg, dstW, dstH, true)
                        } else {
                            fullBg
                        }
                    }
                } else {
                    artBitmap = tmdbStore.loadArtworkBitmap(entry, targetW, targetH)
                }
                if (artBitmap != null && !artBitmap.isRecycled) {
                    tmdbArtCache.put(entry.artworkFile, artBitmap)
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
                if (generation != scanGeneration.get() || isFinishing || isDestroyed || thumb.parent == null) {
                    return@post
                }
                if (entry.displayTitle.isNotEmpty() && cleanTitle.text.toString() != entry.displayTitle) {
                    cleanTitle.text = entry.displayTitle
                }
                val (subText, subEllipsize) = subtitleTextFor(item, entry)
                if (subtitleLabel.text.toString() != subText) {
                    subtitleLabel.ellipsize = subEllipsize
                    subtitleLabel.text = subText
                }
                if (entry.displayTitle.isNotEmpty()) {
                    thumb.contentDescription = "Artwork for ${entry.displayTitle}"
                }
                val cue = formatTmdbCue(entry)
                if (cue.isNotEmpty()) {
                    tmdbBadge.text = cue
                    tmdbBadge.visibility = View.VISIBLE
                }
                if (infoBtn.visibility != View.VISIBLE) {
                    infoBtn.visibility = View.VISIBLE
                    rebuildRowFocusChain()
                }
                if (finalArt != null && !finalArt.isRecycled) {
                    if (activePreviewThumb === previewThumb) {
                        activeBaseBitmap = finalArt
                        stopHoverPreview()
                    }
                    if (thumb.tag != TAG_TMDB_ART) {
                        thumb.tag = TAG_TMDB_ART
                        thumb.animate().cancel()
                        thumb.alpha = 0.25f
                        thumb.setImageBitmap(finalArt)
                        thumb.animate().alpha(1f).setDuration(220L).start()
                    }
                }
                if (focusedRowPath == item.path) {
                    if (artAmbient != 0) {
                        scheduleAmbientColor(artAmbient)
                    }
                    if (entry.isBackdrop && entry.artworkFile.isNotEmpty()) {
                        scheduleBackdropFor(item, durationMs)
                    }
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

    private fun openInTclPlayer(item: VideoItem) {
        lastFocusedPath = item.path
        val file = File(item.path)
        if (!file.exists()) {
            Toast.makeText(this, "File no longer exists. Refreshing list…", Toast.LENGTH_SHORT).show()
            loadMoviesAsync(preserveFocus = false, forceRebuild = true)
            return
        }

        StrictMode.setVmPolicy(StrictMode.VmPolicy.Builder().build())
        val fileUri = Uri.fromFile(file)
        val tclIntent = Intent(Intent.ACTION_VIEW).apply {
            setClassName(TCL_PACKAGE, TCL_ACTIVITY)
            setDataAndType(fileUri, item.mime)
        }
        try {
            startActivity(tclIntent)
            return
        } catch (_: Exception) {
            // Fall back to system video player intent if TCL component is unavailable.
        }

        val fallbackIntent = Intent(Intent.ACTION_VIEW).apply {
            if (item.uri != null) {
                setDataAndType(item.uri, item.mime)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            } else {
                setDataAndType(fileUri, item.mime)
            }
        }
        try {
            startActivity(fallbackIntent)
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
        hasSubtitles: Boolean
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
        val heroBitmap = cachedFullHero ?: if (entry.artworkFile.isNotEmpty()) {
            tmdbArtCache.get(entry.artworkFile)?.takeIf { !it.isRecycled }
        } else {
            null
        }
        if (heroBitmap != null && entry.isBackdrop) {
            val heroBox = FrameLayout(this)
            val heroImg = ImageView(this).apply {
                scaleType = ImageView.ScaleType.CENTER_CROP
                setImageBitmap(heroBitmap)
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
            val topPad = if (heroBitmap != null && entry.isBackdrop) dp(4) else dp(24)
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
            val epCode = TmdbMetadataStore.formatEpisodeCode(entry.seasonNumber, entry.episodeNumber)
            val epLine = if (entry.episodeTitle.isNotEmpty()) "$epCode  ·  ${entry.episodeTitle}" else epCode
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

        body.addView(TextView(this).apply {
            text = "${item.name}   ·   ${formatBytes(item.sizeBytes)}"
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
        val closeBtn = makeActionButton("Close", role = ButtonRole.SECONDARY) {
            dialog.dismiss()
        }.apply {
            id = View.generateViewId()
            minWidth = dp(104)
            gravity = Gravity.CENTER
        }
        val playBtn = makeActionButton("Play", role = ButtonRole.PRIMARY) {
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
            }
        }
        dialog.show()
        playBtn.post { playBtn.requestFocus() }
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
        val shownTitle = if (tmdbForDel != null && tmdbForDel.matched && tmdbForDel.displayTitle.isNotEmpty()) {
            if (tmdbForDel.mediaType == "tv") {
                if (tmdbForDel.episodeTitle.isNotEmpty()) {
                    "${tmdbForDel.displayTitle} — ${tmdbForDel.episodeTitle}"
                } else {
                    tmdbForDel.displayTitle
                }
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

        if (shownTitle != item.name.substringBeforeLast('.', item.name)) {
            panel.addView(TextView(this).apply {
                text = item.name
                textSize = 12.5f
                setTextColor(0xFF71717A.toInt())
                maxLines = 2
                ellipsize = TextUtils.TruncateAt.MIDDLE
                setPadding(0, dp(4), 0, 0)
            })
        }

        val spaceText = if (latestStorage.available) {
            val freeAfter = latestStorage.freeBytes + item.sizeBytes.coerceAtLeast(0L)
            "Frees ${formatBytes(item.sizeBytes)}  ·  ${formatBytes(freeAfter)} free after delete"
        } else {
            "Frees ${formatBytes(item.sizeBytes)}"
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
                val oldEntry = tmdbStore.findCachedForFile(it.name, it.sizeBytes)
                if (oldEntry != null && oldEntry.artworkFile.isNotEmpty()) {
                    bgBackdropCache.remove(oldEntry.artworkFile)
                    tmdbArtCache.remove(oldEntry.artworkFile)
                    if (currentBackdropFile == oldEntry.artworkFile) {
                        scheduleBackdropFor(null, 0L)
                    }
                }
                tmdbStore.removeEntriesForFile(it.name, it.sizeBytes)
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
        val rootDir = moviesDirectory()
        if (!rootDir.exists() || !rootDir.isDirectory || !rootDir.canRead()) return

        val dirsToWatch = mutableListOf(rootDir)
        rootDir.listFiles()?.forEach { child ->
            if (dirsToWatch.size < 5 && child.isDirectory && !child.name.startsWith(".") && child.canRead()) {
                dirsToWatch.add(child)
            }
        }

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
                val diskFiles = collectVideoFilesOnDisk(moviesDirectory())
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

        val targetHeader = if (color == 0) BASE_BG_COLOR else blendColors(BASE_BG_COLOR, color, 0.09f)
        headerColorAnimator?.cancel()
        headerColorAnimator = ValueAnimator.ofArgb(currentHeaderColor, targetHeader).apply {
            duration = 380L
            interpolator = focusInterpolator
            addUpdateListener { anim ->
                val valColor = anim.animatedValue as Int
                currentHeaderColor = valColor
                header.setBackgroundColor(valColor)
            }
            start()
        }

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

    private fun scheduleBackdropFor(item: VideoItem?, durationMs: Long) {
        if (!::ambientBackdropBack.isInitialized || !::ambientBackdropFront.isInitialized) return
        val entry = if (item != null) lookupTmdbEntry(item, durationMs) else null
        val backdropFile = if (entry != null && entry.matched && entry.isBackdrop && entry.artworkFile.isNotEmpty()) {
            entry.artworkFile
        } else {
            null
        }
        if (backdropFile == currentBackdropFile) return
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
