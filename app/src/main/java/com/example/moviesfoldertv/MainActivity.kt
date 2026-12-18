package com.example.moviesfoldertv

import android.Manifest
import android.app.Activity
import android.app.Dialog
import android.app.RecoverableSecurityException
import android.content.ContentUris
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Outline
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.media.MediaMetadataRetriever
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.os.StatFs
import android.os.StrictMode
import android.provider.MediaStore
import android.text.TextUtils
import android.util.LruCache
import android.util.Size
import android.view.Gravity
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
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

class MainActivity : Activity() {
    private data class VideoItem(
        val uri: Uri?,
        val name: String,
        val mime: String,
        val path: String,
        val sizeBytes: Long,
        val durationMs: Long,
        val widthPx: Int,
        val heightPx: Int,
        val hasSubtitles: Boolean
    )

    private data class VideoMeta(
        val durationMs: Long,
        val widthPx: Int,
        val heightPx: Int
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

    private lateinit var scroll: ScrollView
    private lateinit var list: LinearLayout
    private lateinit var subtitle: TextView
    private lateinit var refreshButton: TextView
    private lateinit var storageMoviesText: TextView
    private lateinit var storageOtherText: TextView
    private lateinit var storageDetailText: TextView
    private lateinit var storageMoviesSegment: View
    private lateinit var storageOtherSegment: View
    private lateinit var storageFreeSegment: View

    private val mainHandler = Handler(Looper.getMainLooper())
    private val ioExecutor: ExecutorService = Executors.newSingleThreadExecutor()
    private val thumbnailExecutor: ExecutorService = Executors.newFixedThreadPool(2)
    private val scanGeneration = AtomicInteger(0)
    private val focusInterpolator = DecelerateInterpolator()
    private val videoMetaCache = ConcurrentHashMap<String, VideoMeta>()

    private val thumbnailCache: LruCache<String, Bitmap> by lazy {
        val maxKb = (Runtime.getRuntime().maxMemory() / 1024L / 8L).toInt().coerceIn(4096, 24576)
        object : LruCache<String, Bitmap>(maxKb) {
            override fun sizeOf(key: String, value: Bitmap): Int {
                return (value.allocationByteCount / 1024).coerceAtLeast(1)
            }
        }
    }

    private var renderedItems: List<VideoItem> = emptyList()
    private var latestStorage: StorageSnapshot = StorageSnapshot(0L, 0L, 0L, 0L, 0L, 0, false)
    private var lastFocusedPath: String? = null
    private var pendingDeleteItem: VideoItem? = null
    private var pendingFocusAfterDeletePath: String? = null
    private var initialScanStarted = false
    private var wasPaused = false

    companion object {
        private const val PERMISSION_REQUEST = 42
        private const val DELETE_REQUEST = 43
        private const val SCAN_TIMEOUT_MS = 4000L
        private const val LOW_SPACE_BYTES = 500L * 1024L * 1024L
        private const val WARN_SPACE_BYTES = 1024L * 1024L * 1024L
        private const val TCL_PACKAGE = "com.tcl.ui_mediaCenter"
        private const val TCL_ACTIVITY = "com.tcl.common.mediaplayer.video.UI.VideoPlayerActivity"
        private val VIDEO_EXTENSIONS = setOf(
            "mp4", "mkv", "avi", "mov", "wmv", "flv", "webm",
            "m4v", "mpg", "mpeg", "ts", "m2ts", "3gp", "vob", "ogv"
        )
        private val SUBTITLE_EXTENSIONS = setOf("srt", "ass", "ssa", "vtt", "sub")
        private val RELEASE_TAG_REGEX = Regex(
            """^(2160p|1080p|720p|480p|4k|uhd|fhd|hd|bluray|blu-ray|bdrip|brrip|webrip|web-dl|webdl|web|hdrip|dvdrip|hdtv|remux|x264|x265|h264|h265|hevc|avc|xvid|divx|10bit|8bit|aac|ac3|eac3|dts|ddp\d*|atmos|truehd|dualaudio|dual|multi|remastered|extended|unrated|directors|proper|repack|yify|yts|rarbg|evo|etrg)$""",
            RegexOption.IGNORE_CASE
        )
        private val YEAR_REGEX = Regex("""^(19\d\d|20\d\d)$""")
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        buildScreen()
        requestPermissionsOrScan()
    }

    override fun onPause() {
        super.onPause()
        wasPaused = true
    }

    override fun onResume() {
        super.onResume()
        if (wasPaused) {
            wasPaused = false
            if (initialScanStarted && ::list.isInitialized && hasReadPermission()) {
                loadMoviesAsync(preserveFocus = true, forceRebuild = false)
            }
        }
    }

    override fun onDestroy() {
        scanGeneration.incrementAndGet()
        mainHandler.removeCallbacksAndMessages(null)
        ioExecutor.shutdownNow()
        thumbnailExecutor.shutdownNow()
        thumbnailCache.evictAll()
        super.onDestroy()
    }

    private fun buildScreen() {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(48), dp(28), dp(48), dp(20))
            background = GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM,
                intArrayOf(0xFF0A0E17.toInt(), 0xFF111827.toInt())
            )
            clipChildren = false
            clipToPadding = false
        }

        // Top Header
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            clipChildren = false
            clipToPadding = false
        }

        val brandBadge = FrameLayout(this).apply {
            background = GradientDrawable(
                GradientDrawable.Orientation.TL_BR,
                intArrayOf(0xFF132033.toInt(), 0xFF1B2E4B.toInt())
            ).apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(11).toFloat()
                setStroke(dp(1), 0xFF2E4A73.toInt())
            }
        }
        val brandIcon = TextView(this).apply {
            text = "▶"
            textSize = 15f
            setTextColor(0xFF38BDF8.toInt())
            gravity = Gravity.CENTER
        }
        brandBadge.addView(brandIcon, FrameLayout.LayoutParams(-1, -1))
        header.addView(brandBadge, LinearLayout.LayoutParams(dp(44), dp(44)).apply { rightMargin = dp(14) })

        val titleCol = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }
        val titleText = TextView(this).apply {
            text = "Movies"
            textSize = 27f
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            setTextColor(0xFFF8FAFC.toInt())
        }
        subtitle = TextView(this).apply {
            text = "Checking /sdcard/Movies…"
            textSize = 14f
            setTextColor(0xFF94A3B8.toInt())
            setPadding(0, dp(1), 0, 0)
        }
        titleCol.addView(titleText)
        titleCol.addView(subtitle)
        header.addView(titleCol, LinearLayout.LayoutParams(0, -2, 1f))

        refreshButton = makeActionButton("↻  Refresh", destructive = false) {
            scanAndRefresh(preserveFocus = false)
        }.apply {
            id = View.generateViewId()
        }
        header.addView(refreshButton, LinearLayout.LayoutParams(-2, dp(46)))
        root.addView(header, LinearLayout.LayoutParams(-1, -2))

        // Segmented TV Storage Card
        val storagePanel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(12), dp(18), dp(13))
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(12).toFloat()
                setColor(0xCC141B26.toInt())
                setStroke(dp(1), 0xFF232D3F.toInt())
            }
        }

        val storageTopRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }

        val legendLeft = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val moviesDot = View(this).apply {
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(0xFF38BDF8.toInt())
            }
        }
        storageMoviesText = TextView(this).apply {
            text = "Movies: —"
            textSize = 13.5f
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setTextColor(0xFFE2E8F0.toInt())
        }
        val otherDot = View(this).apply {
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(0xFF475569.toInt())
            }
        }
        storageOtherText = TextView(this).apply {
            text = "Other: —"
            textSize = 13f
            setTextColor(0xFF94A3B8.toInt())
        }

        legendLeft.addView(moviesDot, LinearLayout.LayoutParams(dp(8), dp(8)).apply { rightMargin = dp(7) })
        legendLeft.addView(storageMoviesText, LinearLayout.LayoutParams(-2, -2).apply { rightMargin = dp(16) })
        legendLeft.addView(otherDot, LinearLayout.LayoutParams(dp(8), dp(8)).apply { rightMargin = dp(7) })
        legendLeft.addView(storageOtherText, LinearLayout.LayoutParams(-2, -2))

        storageDetailText = TextView(this).apply {
            text = "Calculating TV storage…"
            textSize = 13f
            setTextColor(0xFF94A3B8.toInt())
            gravity = Gravity.END
        }
        storageTopRow.addView(legendLeft, LinearLayout.LayoutParams(0, -2, 1f))
        storageTopRow.addView(storageDetailText, LinearLayout.LayoutParams(-2, -2))
        storagePanel.addView(storageTopRow)

        val segmentedTrack = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(4).toFloat()
                setColor(0xFF212A38.toInt())
            }
            outlineProvider = object : ViewOutlineProvider() {
                override fun getOutline(view: View, outline: Outline) {
                    outline.setRoundRect(0, 0, view.width, view.height, dp(4).toFloat())
                }
            }
            clipToOutline = true
        }
        storageMoviesSegment = View(this).apply { setBackgroundColor(0xFF38BDF8.toInt()) }
        storageOtherSegment = View(this).apply { setBackgroundColor(0xFF475569.toInt()) }
        storageFreeSegment = View(this).apply { setBackgroundColor(Color.TRANSPARENT) }

        segmentedTrack.addView(storageMoviesSegment, LinearLayout.LayoutParams(0, -1, 0f))
        segmentedTrack.addView(storageOtherSegment, LinearLayout.LayoutParams(0, -1, 0f))
        segmentedTrack.addView(storageFreeSegment, LinearLayout.LayoutParams(0, -1, 1f))

        storagePanel.addView(segmentedTrack, LinearLayout.LayoutParams(-1, dp(7)).apply { topMargin = dp(10) })
        root.addView(storagePanel, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(14); bottomMargin = dp(10) })

        list = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(4), dp(8), dp(4), dp(24))
            clipChildren = false
            clipToPadding = false
        }
        scroll = ScrollView(this).apply {
            isFillViewport = false
            isVerticalScrollBarEnabled = false
            clipChildren = false
            clipToPadding = false
            addView(list)
        }
        root.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))

        setContentView(root)
        refreshButton.post { refreshButton.requestFocus() }
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    private fun cardBackground(focused: Boolean): GradientDrawable {
        return GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = dp(14).toFloat()
            setColor(if (focused) 0xFF1E293B.toInt() else 0xD9141B26.toInt())
            setStroke(
                dp(if (focused) 3 else 1),
                if (focused) 0xFFF8FAFC.toInt() else 0xFF222C3C.toInt()
            )
        }
    }

    private fun buttonBackground(focused: Boolean, destructive: Boolean): GradientDrawable {
        val fill = when {
            focused && destructive -> 0xFFDC2626.toInt()
            focused -> 0xFF2563EB.toInt()
            destructive -> 0xFF19202B.toInt()
            else -> 0xFF1B2330.toInt()
        }
        val strokeColor = when {
            focused -> 0xFFF8FAFC.toInt()
            destructive -> 0xFF2C3444.toInt()
            else -> 0xFF2F3B4F.toInt()
        }
        return GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = dp(11).toFloat()
            setColor(fill)
            setStroke(dp(if (focused) 3 else 1), strokeColor)
        }
    }

    private fun thumbBorderDrawable(focused: Boolean): GradientDrawable {
        return GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = dp(9).toFloat()
            setColor(Color.TRANSPARENT)
            setStroke(dp(1), if (focused) 0x9938BDF8.toInt() else 0xFF2B3648.toInt())
        }
    }

    private fun makeChip(textValue: String, isAccent: Boolean): TextView {
        return TextView(this).apply {
            text = textValue
            textSize = 11f
            typeface = Typeface.create("sans-serif-medium", if (isAccent) Typeface.BOLD else Typeface.NORMAL)
            setTextColor(if (isAccent) 0xFF7DD3FC.toInt() else 0xFFCBD5E1.toInt())
            setPadding(dp(7), dp(2), dp(7), dp(2))
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(5).toFloat()
                setColor(if (isAccent) 0xFF16273B.toInt() else 0xFF1B2433.toInt())
                setStroke(dp(1), if (isAccent) 0xFF28486B.toInt() else 0xFF2A3548.toInt())
            }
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
            val margin = dp(36)
            val rowTop = row.top
            val rowBottom = row.bottom
            if (rowTop - margin < scrollTop) {
                scroll.smoothScrollTo(0, (rowTop - margin).coerceAtLeast(0))
            } else if (rowBottom + margin > scrollTop + scrollHeight) {
                scroll.smoothScrollTo(0, (rowBottom + margin - scrollHeight).coerceAtLeast(0))
            }
        }
    }

    private fun makeActionButton(label: String, destructive: Boolean, action: () -> Unit): TextView {
        return TextView(this).apply {
            text = label
            textSize = 14f
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setTextColor(if (destructive) 0xFFCBD5E1.toInt() else 0xFFF8FAFC.toInt())
            gravity = Gravity.CENTER
            setPadding(dp(18), dp(8), dp(18), dp(8))
            minWidth = dp(if (destructive) 104 else 128)
            isFocusable = true
            isFocusableInTouchMode = true
            background = buttonBackground(focused = false, destructive = destructive)
            setOnFocusChangeListener { v, focused ->
                v.background = buttonBackground(focused = focused, destructive = destructive)
                if (destructive && v is TextView) {
                    v.setTextColor(if (focused) Color.WHITE else 0xFFCBD5E1.toInt())
                }
                animateFocus(v, focused, targetScale = 1.045f, focusedElevationDp = 8)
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
                scanAndRefresh(preserveFocus = false)
            } else {
                renderPermissionNeededState()
            }
        }
    }

    private fun renderPermissionNeededState() {
        subtitle.text = "Storage permission is needed to read /sdcard/Movies"
        storageMoviesText.text = "Permission required"
        storageOtherText.text = ""
        storageDetailText.text = "Press Refresh to grant access"
        list.removeAllViews()
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(dp(32), dp(36), dp(32), dp(36))
            background = cardBackground(focused = false)
        }
        card.addView(TextView(this).apply {
            text = "Allow media access to browse /sdcard/Movies"
            textSize = 18f
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setTextColor(0xFFF8FAFC.toInt())
            gravity = Gravity.CENTER
        })
        card.addView(TextView(this).apply {
            text = "Select Refresh in the top right and choose Allow when prompted."
            textSize = 14f
            setTextColor(0xFF94A3B8.toInt())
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

    private fun hasMatchingSubtitle(videoPath: String): Boolean {
        val videoFile = File(videoPath)
        val parent = videoFile.parentFile ?: return false
        if (!parent.isDirectory || !parent.canRead()) return false
        val baseName = videoFile.nameWithoutExtension
        val siblings = parent.listFiles() ?: return false
        for (sibling in siblings) {
            if (!sibling.isFile) continue
            val ext = sibling.extension.lowercase(Locale.US)
            if (ext !in SUBTITLE_EXTENSIONS) continue
            val sibBase = sibling.nameWithoutExtension
            if (sibBase.equals(baseName, ignoreCase = true) ||
                sibBase.startsWith("$baseName.", ignoreCase = true)
            ) {
                return true
            }
        }
        return false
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

    private fun cleanMovieTitle(filename: String): String {
        val rawBase = filename.substringBeforeLast('.', filename).trim()
        if (rawBase.isEmpty()) return filename

        val spaced = rawBase
            .replace('.', ' ')
            .replace('_', ' ')
            .replace(Regex("""\[[^\]]*]"""), " ")
            .replace(Regex("""\s+"""), " ")
            .trim()

        val tokens = spaced.split(' ').filter { it.isNotBlank() }
        if (tokens.isEmpty()) return rawBase

        val kept = mutableListOf<String>()
        var yearFound: String? = null

        for ((idx, rawToken) in tokens.withIndex()) {
            val token = rawToken.trim('(', ')', '-', ' ')
            if (token.isEmpty()) continue

            if (idx > 0 && YEAR_REGEX.matches(token)) {
                yearFound = token
                break
            }
            if (RELEASE_TAG_REGEX.matches(token)) {
                break
            }
            kept.add(token)
        }

        val cleanBase = if (kept.isNotEmpty()) kept.joinToString(" ") else rawBase
        return if (yearFound != null) "$cleanBase ($yearFound)" else cleanBase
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
            val items = queryMovies()
            val storage = readStorageSnapshot(items)
            mainHandler.post {
                if (isFinishing || isDestroyed || generation != scanGeneration.get()) return@post
                latestStorage = storage
                if (!forceRebuild && items == renderedItems && list.childCount > 0) {
                    updateStorageUi(storage)
                    updateSubtitle(items.size)
                    return@post
                }
                renderMovies(items, storage, generation, preserveFocus)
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
                    if (file.exists() && file.name.startsWith(".")) continue

                    val sizeFromStore = if (sizeCol >= 0) c.getLong(sizeCol) else 0L
                    val sizeBytes = if (sizeFromStore > 0L) sizeFromStore else file.length().coerceAtLeast(0L)
                    val durationMs = if (durCol >= 0) c.getLong(durCol).coerceAtLeast(0L) else 0L
                    val widthPx = if (widthCol >= 0) c.getInt(widthCol).coerceAtLeast(0) else 0
                    val heightPx = if (heightCol >= 0) c.getInt(heightCol).coerceAtLeast(0) else 0
                    val key = canonicalKey(actualPath)
                    itemsByCanonicalPath[key] = VideoItem(
                        uri = uri,
                        name = name,
                        mime = mime,
                        path = actualPath,
                        sizeBytes = sizeBytes,
                        durationMs = durationMs,
                        widthPx = widthPx,
                        heightPx = heightPx,
                        hasSubtitles = hasMatchingSubtitle(actualPath)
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
                    mime = guessMimeType(file.name),
                    path = file.absolutePath,
                    sizeBytes = file.length().coerceAtLeast(0L),
                    durationMs = 0L,
                    widthPx = 0,
                    heightPx = 0,
                    hasSubtitles = hasMatchingSubtitle(file.absolutePath)
                )
            }
        }

        return itemsByCanonicalPath.values.sortedBy { it.name.lowercase(Locale.US) }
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
            storageMoviesText.text = "Movies: ${formatBytes(storage.movieBytes)}"
            storageOtherText.text = "Other: ${formatBytes(storage.otherBytes)}"
            storageDetailText.text = if (isCriticallyLow) {
                "Low space: ${formatBytes(storage.freeBytes)} free of ${formatBytes(storage.totalBytes)}  ·  ${storage.usedPercent}% used"
            } else {
                "${formatBytes(storage.freeBytes)} free of ${formatBytes(storage.totalBytes)}  ·  ${storage.usedPercent}% used"
            }
            storageDetailText.setTextColor(
                when {
                    isCriticallyLow -> 0xFFFCA5A5.toInt()
                    isWarnLow -> 0xFFFCD34D.toInt()
                    else -> 0xFF94A3B8.toInt()
                }
            )
            storageMoviesSegment.setBackgroundColor(
                when {
                    isCriticallyLow -> 0xFFEF4444.toInt()
                    isWarnLow -> 0xFFF59E0B.toInt()
                    else -> 0xFF38BDF8.toInt()
                }
            )
            val totalDouble = storage.totalBytes.toDouble()
            val movieW = ((storage.movieBytes.coerceIn(0L, storage.usedBytes) / totalDouble) * 1000.0).toFloat()
            val otherW = ((storage.otherBytes / totalDouble) * 1000.0).toFloat()
            val freeW = ((storage.freeBytes / totalDouble) * 1000.0).toFloat().coerceAtLeast(0f)
            setSegmentWeight(storageMoviesSegment, movieW)
            setSegmentWeight(storageOtherSegment, otherW)
            setSegmentWeight(storageFreeSegment, freeW)
        } else {
            storageMoviesText.text = "Movies: ${formatBytes(storage.movieBytes)}"
            storageOtherText.text = ""
            storageDetailText.text = "TV storage info unavailable"
            storageDetailText.setTextColor(0xFF94A3B8.toInt())
            setSegmentWeight(storageMoviesSegment, 0f)
            setSegmentWeight(storageOtherSegment, 0f)
            setSegmentWeight(storageFreeSegment, 1f)
        }
    }

    private fun updateSubtitle(count: Int) {
        subtitle.text = when (count) {
            0 -> "/sdcard/Movies  ·  No videos found"
            1 -> "/sdcard/Movies  ·  1 video"
            else -> "/sdcard/Movies  ·  $count videos"
        }
    }

    private fun renderMovies(
        items: List<VideoItem>,
        storage: StorageSnapshot,
        generation: Int,
        preserveFocus: Boolean
    ) {
        renderedItems = items
        updateStorageUi(storage)
        updateSubtitle(items.size)
        list.removeAllViews()

        if (items.isEmpty()) {
            val emptyCard = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER
                setPadding(dp(32), dp(40), dp(32), dp(40))
                background = cardBackground(focused = false)
            }
            emptyCard.addView(TextView(this).apply {
                text = "No videos in /sdcard/Movies"
                textSize = 18f
                typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                setTextColor(0xFFF8FAFC.toInt())
                gravity = Gravity.CENTER
            })
            emptyCard.addView(TextView(this).apply {
                text = "Copy video files into the Movies folder and press Refresh."
                textSize = 14f
                setTextColor(0xFF94A3B8.toInt())
                gravity = Gravity.CENTER
                setPadding(0, dp(6), 0, 0)
            })
            list.addView(emptyCard, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8) })
            refreshButton.nextFocusDownId = View.NO_ID
            refreshButton.requestFocus()
            return
        }

        val playCards = mutableListOf<View>()
        val deleteButtons = mutableListOf<TextView>()

        items.forEachIndexed { index, item ->
            val (rowView, playCard, deleteBtn) = createVideoRow(item, index, items, generation)
            playCards.add(playCard)
            deleteButtons.add(deleteBtn)
            list.addView(rowView, LinearLayout.LayoutParams(-1, -2))
        }

        refreshButton.nextFocusDownId = playCards.first().id

        for (i in playCards.indices) {
            val card = playCards[i]
            val del = deleteButtons[i]

            card.nextFocusLeftId = card.id
            card.nextFocusRightId = del.id
            card.nextFocusUpId = if (i == 0) refreshButton.id else playCards[i - 1].id
            card.nextFocusDownId = if (i == playCards.lastIndex) card.id else playCards[i + 1].id

            del.nextFocusLeftId = card.id
            del.nextFocusRightId = del.id
            del.nextFocusUpId = if (i == 0) refreshButton.id else deleteButtons[i - 1].id
            del.nextFocusDownId = if (i == deleteButtons.lastIndex) del.id else deleteButtons[i + 1].id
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

    private fun updateMetaChips(
        chipRow: LinearLayout,
        item: VideoItem,
        widthPx: Int,
        heightPx: Int
    ) {
        chipRow.removeAllViews()
        val ext = item.name.substringAfterLast('.', "").uppercase(Locale.US)
        if (ext.isNotEmpty() && ext != item.name.uppercase(Locale.US)) {
            chipRow.addView(makeChip(ext, isAccent = false), LinearLayout.LayoutParams(-2, -2).apply { rightMargin = dp(6) })
        }
        val resLabel = formatResolution(widthPx, heightPx)
        if (resLabel != null) {
            chipRow.addView(makeChip(resLabel, isAccent = false), LinearLayout.LayoutParams(-2, -2).apply { rightMargin = dp(6) })
        }
        if (item.hasSubtitles) {
            chipRow.addView(makeChip("SUB", isAccent = true), LinearLayout.LayoutParams(-2, -2))
        }
    }

    private fun createVideoRow(
        item: VideoItem,
        index: Int,
        allItems: List<VideoItem>,
        generation: Int
    ): Triple<View, View, TextView> {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(6), 0, dp(6))
            clipChildren = false
            clipToPadding = false
        }

        val playHint = TextView(this).apply {
            text = "Play ▶"
            textSize = 13f
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setTextColor(0xFF38BDF8.toInt())
            alpha = 0f
            setPadding(dp(12), 0, dp(4), 0)
        }

        val thumbBorderView = View(this).apply {
            background = thumbBorderDrawable(focused = false)
        }

        val playOverlay = FrameLayout(this).apply {
            alpha = 0f
            scaleX = 0.88f
            scaleY = 0.88f
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(0xB8090D14.toInt())
                setStroke(dp(1), 0xCCF8FAFC.toInt())
            }
            addView(TextView(this@MainActivity).apply {
                text = "▶"
                textSize = 14f
                setTextColor(0xFF7DD3FC.toInt())
                gravity = Gravity.CENTER
            }, FrameLayout.LayoutParams(-1, -1))
        }

        val playCard = LinearLayout(this).apply {
            id = View.generateViewId()
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(12), dp(10), dp(16), dp(10))
            isFocusable = true
            isFocusableInTouchMode = true
            background = cardBackground(focused = false)
            clipChildren = false
            clipToPadding = false
            setOnFocusChangeListener { v, focused ->
                v.background = cardBackground(focused = focused)
                thumbBorderView.background = thumbBorderDrawable(focused = focused)
                animateFocus(v, focused, targetScale = 1.012f, focusedElevationDp = 10)
                playHint.animate().alpha(if (focused) 1f else 0f).setDuration(140L).start()
                playOverlay.animate()
                    .alpha(if (focused) 1f else 0f)
                    .scaleX(if (focused) 1f else 0.88f)
                    .scaleY(if (focused) 1f else 0.88f)
                    .setDuration(140L)
                    .setInterpolator(focusInterpolator)
                    .start()
                if (focused) {
                    lastFocusedPath = item.path
                    ensureVisibleWithMargin(row)
                }
            }
            setOnClickListener { openInTclPlayer(item) }
        }

        val thumbBox = FrameLayout(this).apply {
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(9).toFloat()
                setColor(0xFF1A2230.toInt())
            }
            outlineProvider = object : ViewOutlineProvider() {
                override fun getOutline(view: View, outline: Outline) {
                    outline.setRoundRect(0, 0, view.width, view.height, dp(9).toFloat())
                }
            }
            clipToOutline = true
        }

        val placeholderText = TextView(this).apply {
            text = "▶"
            textSize = 20f
            setTextColor(0xFF475569.toInt())
            gravity = Gravity.CENTER
        }
        thumbBox.addView(placeholderText, FrameLayout.LayoutParams(-1, -1))

        val thumb = ImageView(this).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            contentDescription = "Thumbnail for ${item.name}"
        }
        thumbBox.addView(thumb, FrameLayout.LayoutParams(-1, -1))
        thumbBox.addView(playOverlay, FrameLayout.LayoutParams(dp(40), dp(40)).apply { gravity = Gravity.CENTER })

        val cachedMeta = videoMetaCache[cacheKey(item)]
        val effectiveDuration = if (item.durationMs > 0L) item.durationMs else cachedMeta?.durationMs ?: 0L
        val effectiveW = if (item.widthPx > 0) item.widthPx else cachedMeta?.widthPx ?: 0
        val effectiveH = if (item.heightPx > 0) item.heightPx else cachedMeta?.heightPx ?: 0

        val durationLabel = TextView(this).apply {
            textSize = 11f
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setTextColor(Color.WHITE)
            setPadding(dp(6), dp(2), dp(6), dp(2))
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(4).toFloat()
                setColor(0xCC090C10.toInt())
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
            LinearLayout.LayoutParams(dp(172), dp(97)).apply { rightMargin = dp(18) }
        )

        val infoCol = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_VERTICAL
        }

        val cleanTitle = TextView(this).apply {
            text = cleanMovieTitle(item.name)
            textSize = 18f
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setTextColor(0xFFF8FAFC.toInt())
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }

        val rawFilename = TextView(this).apply {
            text = item.name
            textSize = 12.5f
            setTextColor(0xFF64748B.toInt())
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.MIDDLE
            setPadding(0, dp(2), 0, 0)
        }

        val metaRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(6), 0, 0)
        }

        val sizeText = TextView(this).apply {
            text = formatBytes(item.sizeBytes)
            textSize = 13.5f
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setTextColor(0xFFE2E8F0.toInt())
        }
        metaRow.addView(sizeText, LinearLayout.LayoutParams(-2, -2).apply { rightMargin = dp(10) })

        val chipRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        updateMetaChips(chipRow, item, effectiveW, effectiveH)
        metaRow.addView(chipRow, LinearLayout.LayoutParams(-2, -2))

        infoCol.addView(cleanTitle)
        infoCol.addView(rawFilename)
        infoCol.addView(metaRow)
        playCard.addView(infoCol, LinearLayout.LayoutParams(0, -2, 1f))
        playCard.addView(playHint, LinearLayout.LayoutParams(-2, -2))

        row.addView(playCard, LinearLayout.LayoutParams(0, -2, 1f).apply { rightMargin = dp(14) })

        val deleteBtn = makeActionButton("Delete", destructive = true) {
            val nextNeighbor = when {
                index + 1 < allItems.size -> allItems[index + 1].path
                index - 1 >= 0 -> allItems[index - 1].path
                else -> null
            }
            confirmDelete(item, nextNeighbor)
        }.apply {
            id = View.generateViewId()
            setOnFocusChangeListener { v, focused ->
                v.background = buttonBackground(focused = focused, destructive = true)
                if (v is TextView) {
                    v.setTextColor(if (focused) Color.WHITE else 0xFFCBD5E1.toInt())
                }
                animateFocus(v, focused, targetScale = 1.045f, focusedElevationDp = 8)
                if (focused) {
                    lastFocusedPath = item.path
                    ensureVisibleWithMargin(row)
                }
            }
        }
        row.addView(deleteBtn, LinearLayout.LayoutParams(-2, dp(48)))

        loadThumbnailAndMetaAsync(item, thumb, placeholderText, durationLabel, chipRow, generation)
        return Triple(row, playCard, deleteBtn)
    }

    private fun cacheKey(item: VideoItem): String = "${item.path}:${item.sizeBytes}"

    private fun loadThumbnailAndMetaAsync(
        item: VideoItem,
        thumb: ImageView,
        placeholderText: TextView,
        durationLabel: TextView,
        chipRow: LinearLayout,
        generation: Int
    ) {
        val key = cacheKey(item)
        val cachedBitmap = thumbnailCache.get(key)
        val cachedMeta = videoMetaCache[key]
        val hasCompleteMeta = (item.durationMs > 0L || (cachedMeta?.durationMs ?: 0L) > 0L) &&
            ((item.widthPx > 0 && item.heightPx > 0) || ((cachedMeta?.widthPx ?: 0) > 0 && (cachedMeta?.heightPx ?: 0) > 0))

        if (cachedBitmap != null && !cachedBitmap.isRecycled) {
            thumb.setImageBitmap(cachedBitmap)
            thumb.alpha = 1f
            placeholderText.visibility = View.GONE
            if (hasCompleteMeta) return
        }

        val targetW = dp(344)
        val targetH = dp(194)
        thumbnailExecutor.execute {
            if (generation != scanGeneration.get() || isFinishing || isDestroyed) return@execute

            var bitmap: Bitmap? = if (cachedBitmap != null && !cachedBitmap.isRecycled) cachedBitmap else null
            var resolvedDurationMs = if (item.durationMs > 0L) item.durationMs else cachedMeta?.durationMs ?: 0L
            var resolvedW = if (item.widthPx > 0) item.widthPx else cachedMeta?.widthPx ?: 0
            var resolvedH = if (item.heightPx > 0) item.heightPx else cachedMeta?.heightPx ?: 0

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
            if (resolvedDurationMs > 0L || resolvedW > 0 || resolvedH > 0) {
                videoMetaCache[key] = VideoMeta(resolvedDurationMs, resolvedW, resolvedH)
            }

            val finalDuration = resolvedDurationMs
            val finalW = resolvedW
            val finalH = resolvedH
            mainHandler.post {
                if (generation != scanGeneration.get() || isFinishing || isDestroyed || thumb.parent == null) {
                    return@post
                }
                if (cachedBitmap == null && finalBitmap != null && !finalBitmap.isRecycled) {
                    thumb.alpha = 0f
                    thumb.setImageBitmap(finalBitmap)
                    thumb.animate().alpha(1f).setDuration(180L).start()
                    placeholderText.visibility = View.GONE
                }
                if (finalDuration > 0L && durationLabel.visibility != View.VISIBLE) {
                    durationLabel.text = formatDuration(finalDuration)
                    durationLabel.visibility = View.VISIBLE
                }
                updateMetaChips(chipRow, item, finalW, finalH)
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
                setColor(0xFF151C28.toInt())
                setStroke(dp(1), 0xFF2B374C.toInt())
            }
        }

        panel.addView(TextView(this).apply {
            text = "Delete video?"
            textSize = 20f
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            setTextColor(0xFFF8FAFC.toInt())
        })

        val cleanTitle = cleanMovieTitle(item.name)
        panel.addView(TextView(this).apply {
            text = "Permanently delete \"$cleanTitle\"?"
            textSize = 15f
            setTextColor(0xFFE2E8F0.toInt())
            setPadding(0, dp(10), 0, 0)
        })

        if (cleanTitle != item.name.substringBeforeLast('.', item.name)) {
            panel.addView(TextView(this).apply {
                text = item.name
                textSize = 12.5f
                setTextColor(0xFF64748B.toInt())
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
            setTextColor(0xFF7DD3FC.toInt())
            setPadding(dp(12), dp(8), dp(12), dp(8))
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(8).toFloat()
                setColor(0xFF142538.toInt())
                setStroke(dp(1), 0xFF25456B.toInt())
            }
        }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(14) })

        val btnRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.END
            clipChildren = false
            clipToPadding = false
        }

        val cancelBtn = makeActionButton("Cancel", destructive = false) {
            dialog.dismiss()
        }.apply {
            id = View.generateViewId()
        }
        val deleteBtn = makeActionButton("Delete", destructive = true) {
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
        dialog.setContentView(wrapper)
        dialog.show()
        cancelBtn.post { cancelBtn.requestFocus() }
    }

    private fun deleteVideo(item: VideoItem, nextFocusPath: String?) {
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
        pendingDeleteItem?.let {
            val key = cacheKey(it)
            thumbnailCache.remove(key)
            videoMetaCache.remove(key)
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
}
