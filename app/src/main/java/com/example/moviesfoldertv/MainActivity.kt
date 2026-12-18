package com.example.moviesfoldertv

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.app.RecoverableSecurityException
import android.content.ContentUris
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Outline
import android.graphics.Typeface
import android.graphics.drawable.ClipDrawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.LayerDrawable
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
import android.util.Size
import android.view.Gravity
import android.view.View
import android.view.ViewOutlineProvider
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import java.io.File
import java.util.Locale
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
        val durationMs: Long
    )

    private data class StorageSnapshot(
        val movieBytes: Long,
        val totalBytes: Long,
        val usedBytes: Long,
        val freeBytes: Long,
        val usedPercent: Int,
        val available: Boolean
    )

    private lateinit var scroll: ScrollView
    private lateinit var list: LinearLayout
    private lateinit var subtitle: TextView
    private lateinit var refreshButton: TextView
    private lateinit var storageSummaryText: TextView
    private lateinit var storageDetailText: TextView
    private lateinit var storageBar: ProgressBar
    private lateinit var storageFillDrawable: GradientDrawable

    private val mainHandler = Handler(Looper.getMainLooper())
    private val ioExecutor: ExecutorService = Executors.newSingleThreadExecutor()
    private val thumbnailExecutor: ExecutorService = Executors.newFixedThreadPool(2)
    private val scanGeneration = AtomicInteger(0)

    private var lastFocusedPath: String? = null
    private var pendingDeleteItem: VideoItem? = null
    private var pendingFocusAfterDeletePath: String? = null
    private var initialScanStarted = false
    private var wasPaused = false

    companion object {
        private const val PERMISSION_REQUEST = 42
        private const val DELETE_REQUEST = 43
        private const val SCAN_TIMEOUT_MS = 4000L
        private const val TCL_PACKAGE = "com.tcl.ui_mediaCenter"
        private const val TCL_ACTIVITY = "com.tcl.common.mediaplayer.video.UI.VideoPlayerActivity"
        private val VIDEO_EXTENSIONS = setOf(
            "mp4", "mkv", "avi", "mov", "wmv", "flv", "webm",
            "m4v", "mpg", "mpeg", "ts", "m2ts", "3gp", "vob", "ogv"
        )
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
                loadMoviesAsync(preserveFocus = true)
            }
        }
    }

    override fun onDestroy() {
        scanGeneration.incrementAndGet()
        mainHandler.removeCallbacksAndMessages(null)
        ioExecutor.shutdownNow()
        thumbnailExecutor.shutdownNow()
        super.onDestroy()
    }

    private fun buildScreen() {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(40), dp(26), dp(40), dp(22))
            setBackgroundColor(0xFF0E1116.toInt())
            clipChildren = false
            clipToPadding = false
        }

        // Header row: Title + movie count on left, Refresh button on right
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            clipChildren = false
            clipToPadding = false
        }

        val titleCol = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }
        val titleText = TextView(this).apply {
            text = "Movies"
            textSize = 30f
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            setTextColor(Color.WHITE)
        }
        subtitle = TextView(this).apply {
            text = "Checking /sdcard/Movies…"
            textSize = 15f
            setTextColor(0xFF9CA3AF.toInt())
            setPadding(0, dp(2), 0, 0)
        }
        titleCol.addView(titleText)
        titleCol.addView(subtitle)
        header.addView(titleCol, LinearLayout.LayoutParams(0, -2, 1f))

        refreshButton = makeActionButton("↻  Refresh", destructive = false) {
            scanAndRefresh(preserveFocus = false)
        }.apply {
            id = View.generateViewId()
        }
        header.addView(refreshButton, LinearLayout.LayoutParams(-2, dp(48)))
        root.addView(header, LinearLayout.LayoutParams(-1, -2))

        // Storage usage card
        val storagePanel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(14), dp(18), dp(14))
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(12).toFloat()
                setColor(0xFF171B22.toInt())
                setStroke(dp(1), 0xFF282E38.toInt())
            }
        }

        val storageTopRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        storageSummaryText = TextView(this).apply {
            text = "TV Storage"
            textSize = 15f
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setTextColor(Color.WHITE)
        }
        storageDetailText = TextView(this).apply {
            text = "Calculating…"
            textSize = 14f
            setTextColor(0xFFB6C0CE.toInt())
            gravity = Gravity.END
        }
        storageTopRow.addView(storageSummaryText, LinearLayout.LayoutParams(0, -2, 1f))
        storageTopRow.addView(storageDetailText, LinearLayout.LayoutParams(-2, -2))
        storagePanel.addView(storageTopRow)

        val trackDrawable = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = dp(4).toFloat()
            setColor(0xFF2A313D.toInt())
        }
        storageFillDrawable = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = dp(4).toFloat()
            setColor(0xFF38BDF8.toInt())
        }
        val clipProgress = ClipDrawable(storageFillDrawable, Gravity.START, ClipDrawable.HORIZONTAL)
        val progressLayers = LayerDrawable(arrayOf(trackDrawable, clipProgress)).apply {
            setId(0, android.R.id.background)
            setId(1, android.R.id.progress)
        }

        storageBar = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            isIndeterminate = false
            max = 100
            progress = 0
            progressDrawable = progressLayers
        }
        storagePanel.addView(storageBar, LinearLayout.LayoutParams(-1, dp(8)).apply { topMargin = dp(10) })
        root.addView(storagePanel, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(14); bottomMargin = dp(12) })

        // Movie list
        list = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(4), dp(8), dp(4), dp(12))
            clipChildren = false
            clipToPadding = false
        }
        scroll = ScrollView(this).apply {
            isFillViewport = false
            isVerticalScrollBarEnabled = true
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
            cornerRadius = dp(12).toFloat()
            setColor(if (focused) 0xFF232A36.toInt() else 0xFF161A21.toInt())
            setStroke(
                dp(if (focused) 3 else 1),
                if (focused) Color.WHITE else 0xFF262C36.toInt()
            )
        }
    }

    private fun buttonBackground(focused: Boolean, destructive: Boolean): GradientDrawable {
        val fill = when {
            focused && destructive -> 0xFFE53935.toInt()
            focused -> 0xFF2563EB.toInt()
            destructive -> 0xFF2E1B1E.toInt()
            else -> 0xFF212630.toInt()
        }
        val strokeColor = when {
            focused -> Color.WHITE
            destructive -> 0xFF5C2B31.toInt()
            else -> 0xFF363D4A.toInt()
        }
        return GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = dp(10).toFloat()
            setColor(fill)
            setStroke(dp(if (focused) 3 else 1), strokeColor)
        }
    }

    private fun makeActionButton(label: String, destructive: Boolean, action: () -> Unit): TextView {
        return TextView(this).apply {
            text = label
            textSize = 15f
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            setPadding(dp(18), dp(8), dp(18), dp(8))
            minWidth = dp(if (destructive) 104 else 132)
            isFocusable = true
            isFocusableInTouchMode = true
            background = buttonBackground(focused = false, destructive = destructive)
            setOnFocusChangeListener { v, focused ->
                v.background = buttonBackground(focused = focused, destructive = destructive)
                v.scaleX = if (focused) 1.05f else 1f
                v.scaleY = if (focused) 1.05f else 1f
                v.elevation = if (focused) dp(8).toFloat() else 0f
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
                subtitle.text = "Storage permission is required to read /sdcard/Movies."
                storageSummaryText.text = "Permission required"
                storageDetailText.text = "Grant media access and press Refresh"
            }
        }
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

    private fun scanAndRefresh(preserveFocus: Boolean) {
        if (!hasReadPermission()) {
            requestPermissionsOrScan()
            return
        }
        refreshButton.isEnabled = false
        refreshButton.alpha = 0.6f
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
        loadMoviesAsync(preserveFocus)
    }

    private fun loadMoviesAsync(preserveFocus: Boolean) {
        val generation = scanGeneration.incrementAndGet()
        ioExecutor.execute {
            val items = queryMovies()
            val storage = readStorageSnapshot(items)
            mainHandler.post {
                if (isFinishing || isDestroyed || generation != scanGeneration.get()) return@post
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
            MediaStore.Video.Media.DURATION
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
                    val key = canonicalKey(actualPath)
                    itemsByCanonicalPath[key] = VideoItem(
                        uri = uri,
                        name = name,
                        mime = mime,
                        path = actualPath,
                        sizeBytes = sizeBytes,
                        durationMs = durationMs
                    )
                }
            }
        } catch (_: Exception) {
            // Fall through to direct disk scan below if MediaStore query fails.
        }

        // Fallback: include any readable video files in /sdcard/Movies not yet indexed by MediaStore.
        for (file in collectVideoFilesOnDisk(dir)) {
            val key = canonicalKey(file.absolutePath)
            if (!itemsByCanonicalPath.containsKey(key)) {
                itemsByCanonicalPath[key] = VideoItem(
                    uri = null,
                    name = file.name,
                    mime = guessMimeType(file.name),
                    path = file.absolutePath,
                    sizeBytes = file.length().coerceAtLeast(0L),
                    durationMs = 0L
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
            val usedPercent = if (total > 0L) {
                ((used.toDouble() / total.toDouble()) * 100.0).toInt().coerceIn(0, 100)
            } else {
                0
            }
            StorageSnapshot(movieBytes, total, used, free, usedPercent, available = true)
        } catch (_: Exception) {
            StorageSnapshot(movieBytes, 0L, 0L, 0L, 0, available = false)
        }
    }

    private fun updateStorageUi(storage: StorageSnapshot) {
        if (storage.available) {
            storageSummaryText.text = "Movies: ${formatBytes(storage.movieBytes)}"
            storageDetailText.text =
                "${formatBytes(storage.freeBytes)} free  ·  ${formatBytes(storage.usedBytes)} / ${formatBytes(storage.totalBytes)} used (${storage.usedPercent}%)"
            val barColor = when {
                storage.usedPercent >= 92 -> 0xFFEF4444.toInt()
                storage.usedPercent >= 80 -> 0xFFF59E0B.toInt()
                else -> 0xFF38BDF8.toInt()
            }
            storageFillDrawable.setColor(barColor)
            storageBar.progress = storage.usedPercent
        } else {
            storageSummaryText.text = "Movies: ${formatBytes(storage.movieBytes)}"
            storageDetailText.text = "TV storage info unavailable"
            storageFillDrawable.setColor(0xFF38BDF8.toInt())
            storageBar.progress = 0
        }
    }

    private fun renderMovies(
        items: List<VideoItem>,
        storage: StorageSnapshot,
        generation: Int,
        preserveFocus: Boolean
    ) {
        updateStorageUi(storage)
        list.removeAllViews()

        if (items.isEmpty()) {
            subtitle.text = "No videos found in /sdcard/Movies"
            val emptyBox = TextView(this).apply {
                text = "Put video files into /sdcard/Movies and press Refresh."
                textSize = 16f
                setTextColor(0xFF9CA3AF.toInt())
                gravity = Gravity.CENTER
                setPadding(dp(24), dp(48), dp(24), dp(48))
            }
            list.addView(emptyBox, LinearLayout.LayoutParams(-1, -2))
            refreshButton.nextFocusDownId = View.NO_ID
            refreshButton.requestFocus()
            return
        }

        subtitle.text = if (items.size == 1) "1 video in /sdcard/Movies" else "${items.size} videos in /sdcard/Movies"

        val playCards = mutableListOf<View>()
        val deleteButtons = mutableListOf<TextView>()

        items.forEachIndexed { index, item ->
            val (rowView, playCard, deleteBtn) = createVideoRow(item, index, items, generation)
            playCards.add(playCard)
            deleteButtons.add(deleteBtn)
            list.addView(rowView, LinearLayout.LayoutParams(-1, -2))
        }

        // Wire explicit D-Pad navigation so Up/Down always moves cleanly row-by-row
        // and Right/Left toggles between the movie card and its Delete button.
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

        // Focus target: restore previous movie if requested, otherwise focus first movie.
        val targetPath = if (preserveFocus) lastFocusedPath else null
        val matchIndex = if (targetPath != null) items.indexOfFirst { it.path == targetPath } else -1
        val focusView = if (matchIndex >= 0) playCards[matchIndex] else playCards.first()
        focusView.post {
            if (!isFinishing && !isDestroyed) {
                focusView.requestFocus()
            }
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

        // Main focusable movie card (thumbnail + filename + file size)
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
                v.scaleX = if (focused) 1.015f else 1f
                v.scaleY = if (focused) 1.025f else 1f
                v.elevation = if (focused) dp(8).toFloat() else 0f
                if (focused) {
                    lastFocusedPath = item.path
                }
            }
            setOnClickListener { openInTclPlayer(item) }
        }

        // 16:9 Thumbnail container with rounded corners + duration badge
        val thumbBox = FrameLayout(this).apply {
            setBackgroundColor(0xFF232832.toInt())
            outlineProvider = object : ViewOutlineProvider() {
                override fun getOutline(view: View, outline: Outline) {
                    outline.setRoundRect(0, 0, view.width, view.height, dp(8).toFloat())
                }
            }
            clipToOutline = true
        }

        val placeholderText = TextView(this).apply {
            text = "▶"
            textSize = 22f
            setTextColor(0xFF4B5563.toInt())
            gravity = Gravity.CENTER
        }
        thumbBox.addView(placeholderText, FrameLayout.LayoutParams(-1, -1))

        val thumb = ImageView(this).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            contentDescription = "Thumbnail for ${item.name}"
        }
        thumbBox.addView(thumb, FrameLayout.LayoutParams(-1, -1))

        val durationLabel = TextView(this).apply {
            textSize = 11f
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setTextColor(Color.WHITE)
            setPadding(dp(6), dp(2), dp(6), dp(2))
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(4).toFloat()
                setColor(0xCC000000.toInt())
            }
            if (item.durationMs > 0L) {
                text = formatDuration(item.durationMs)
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

        playCard.addView(
            thumbBox,
            LinearLayout.LayoutParams(dp(160), dp(90)).apply { rightMargin = dp(16) }
        )

        val infoCol = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_VERTICAL
        }

        val nameText = TextView(this).apply {
            text = item.name
            textSize = 19f
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setTextColor(Color.WHITE)
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
        }
        val ext = item.name.substringAfterLast('.', "").uppercase(Locale.US)
        val metaSummary = if (ext.isNotEmpty() && ext != item.name.uppercase(Locale.US)) {
            "${formatBytes(item.sizeBytes)}  ·  $ext"
        } else {
            formatBytes(item.sizeBytes)
        }
        val metaText = TextView(this).apply {
            text = metaSummary
            textSize = 14f
            setTextColor(0xFF9CA3AF.toInt())
            setPadding(0, dp(4), 0, 0)
        }
        infoCol.addView(nameText)
        infoCol.addView(metaText)
        playCard.addView(infoCol, LinearLayout.LayoutParams(0, -2, 1f))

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
                v.scaleX = if (focused) 1.05f else 1f
                v.scaleY = if (focused) 1.05f else 1f
                v.elevation = if (focused) dp(8).toFloat() else 0f
                if (focused) {
                    lastFocusedPath = item.path
                }
            }
        }
        row.addView(deleteBtn, LinearLayout.LayoutParams(-2, dp(48)))

        loadThumbnailAsync(item, thumb, placeholderText, durationLabel, generation)
        return Triple(row, playCard, deleteBtn)
    }

    private fun loadThumbnailAsync(
        item: VideoItem,
        thumb: ImageView,
        placeholderText: TextView,
        durationLabel: TextView,
        generation: Int
    ) {
        val targetW = dp(320)
        val targetH = dp(180)
        thumbnailExecutor.execute {
            if (generation != scanGeneration.get() || isFinishing || isDestroyed) return@execute

            var bitmap: Bitmap? = null
            var resolvedDurationMs = item.durationMs

            if (item.uri != null) {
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

            if (bitmap == null || resolvedDurationMs <= 0L) {
                val retriever = MediaMetadataRetriever()
                try {
                    retriever.setDataSource(item.path)
                    if (resolvedDurationMs <= 0L) {
                        resolvedDurationMs = retriever
                            .extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)
                            ?.toLongOrNull() ?: 0L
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
                    // Leave bitmap null so placeholder remains visible.
                } finally {
                    try {
                        retriever.release()
                    } catch (_: Exception) {
                    }
                }
            }

            val finalBitmap = bitmap
            val finalDuration = resolvedDurationMs
            mainHandler.post {
                if (generation != scanGeneration.get() || isFinishing || isDestroyed || thumb.parent == null) {
                    return@post
                }
                if (finalBitmap != null) {
                    thumb.setImageBitmap(finalBitmap)
                    placeholderText.visibility = View.GONE
                }
                if (finalDuration > 0L && durationLabel.visibility != View.VISIBLE) {
                    durationLabel.text = formatDuration(finalDuration)
                    durationLabel.visibility = View.VISIBLE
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
            loadMoviesAsync(preserveFocus = false)
            return
        }

        // Preserve direct launch of TCL's built-in media player via file:// URI.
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
        val dialog = AlertDialog.Builder(this, android.R.style.Theme_Material_Dialog_Alert)
            .setTitle("Delete video?")
            .setMessage("Permanently delete \"${item.name}\" (${formatBytes(item.sizeBytes)})?")
            .setNegativeButton("Cancel", null)
            .setPositiveButton("Delete") { _, _ ->
                deleteVideo(item, nextFocusPath)
            }
            .create()
        dialog.show()
        // Default focus on Cancel so accidental double-clicks on TV remote don't delete.
        dialog.getButton(AlertDialog.BUTTON_NEGATIVE)?.let { btn -> btn.post { btn.requestFocus() } }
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
        lastFocusedPath = pendingFocusAfterDeletePath
        pendingDeleteItem = null
        pendingFocusAfterDeletePath = null
        Toast.makeText(this, "Video deleted", Toast.LENGTH_SHORT).show()
        loadMoviesAsync(preserveFocus = true)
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
