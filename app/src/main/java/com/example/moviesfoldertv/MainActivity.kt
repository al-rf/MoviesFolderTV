package com.example.moviesfoldertv

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.ContentUris
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import android.widget.ImageView
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.os.StrictMode
import android.os.StatFs
import android.util.Size
import android.provider.MediaStore
import android.view.Gravity
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import android.widget.ScrollView
import java.io.File
import java.util.concurrent.Executors

class MainActivity : Activity() {
    private lateinit var list: LinearLayout
    private lateinit var status: TextView
    private lateinit var refreshButton: TextView
    private lateinit var storageText: TextView
    private lateinit var storageBar: ProgressBar
    private val thumbnailExecutor = Executors.newSingleThreadExecutor()
    companion object {
        private const val PERMISSION_REQUEST = 42
        private const val DELETE_REQUEST = 43
        private const val TCL_PACKAGE = "com.tcl.ui_mediaCenter"
        private const val TCL_ACTIVITY = "com.tcl.common.mediaplayer.video.UI.VideoPlayerActivity"
    }
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState); buildScreen(); requestPermissionsOrScan()
    }
    override fun onResume() {
        super.onResume()
        if (::list.isInitialized && hasReadPermission()) scanAndRefresh()
    }
    private fun buildScreen() {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(36), dp(22), dp(36), dp(22))
            setBackgroundColor(0xFF101010.toInt())
            clipChildren = false
            clipToPadding = false
        }
        root.addView(TextView(this).apply { text="Movies"; textSize=30f; setTextColor(-1); setPadding(0,0,0,8) })
        refreshButton = makeActionButton("↻   Refresh", destructive = false) { scanAndRefresh() }
        root.addView(refreshButton, LinearLayout.LayoutParams(-2, dp(52)))

        val storagePanel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(12), dp(16), dp(12))
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(12).toFloat()
                setColor(0xFF202020.toInt())
            }
        }
        storageText = TextView(this).apply {
            text = "TV storage · calculating…"
            textSize = 14f
            setTextColor(Color.WHITE)
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        }
        storagePanel.addView(storageText)
        storageBar = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 100
            progress = 0
            progressTintList = android.content.res.ColorStateList.valueOf(0xFF42A5F5.toInt())
            progressBackgroundTintList = android.content.res.ColorStateList.valueOf(0xFF454545.toInt())
        }
        storagePanel.addView(storageBar, LinearLayout.LayoutParams(-1, dp(7)).apply { topMargin = dp(9) })
        root.addView(storagePanel, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(14) })

        status = TextView(this).apply { text="Looking for videos…"; textSize=17f; setTextColor(0xFFBBBBBB.toInt()); setPadding(0,8,0,12) }
        root.addView(status)
        list = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            clipChildren = false
            clipToPadding = false
        }
        val scroll = ScrollView(this).apply {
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

    private fun focusBackground(focused: Boolean, destructive: Boolean): GradientDrawable {
        val fill = when {
            focused -> if (destructive) 0xFFE53935.toInt() else 0xFFD71920.toInt()
            destructive -> 0xFF342020.toInt()
            else -> 0xFF24272B.toInt()
        }
        return GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = dp(9).toFloat()
            setColor(fill)
            setStroke(dp(if (focused) 3 else 1), if (focused) Color.WHITE else 0xFF666B70.toInt())
        }
    }

    private fun makeActionButton(label: String, destructive: Boolean, action: () -> Unit): TextView {
        return TextView(this).apply {
            text = label
            textSize = 16f
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            setPadding(dp(18), dp(8), dp(18), dp(8))
            minWidth = dp(if (destructive) 92 else 132)
            isFocusable = true
            isFocusableInTouchMode = true
            background = focusBackground(false, destructive)
            setOnFocusChangeListener { v, focused ->
                v.background = focusBackground(focused, destructive)
                v.scaleX = if (focused) 1.07f else 1f
                v.scaleY = if (focused) 1.07f else 1f
                v.elevation = if (focused) dp(10).toFloat() else 0f
                v.alpha = if (focused) 1f else 0.92f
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
        val needed= mutableListOf<String>()
        if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.READ_MEDIA_VIDEO) != PackageManager.PERMISSION_GRANTED) needed.add(Manifest.permission.READ_MEDIA_VIDEO)
        else if (Build.VERSION.SDK_INT <= 32 && checkSelfPermission(Manifest.permission.READ_EXTERNAL_STORAGE) != PackageManager.PERMISSION_GRANTED) needed.add(Manifest.permission.READ_EXTERNAL_STORAGE)
        if (Build.VERSION.SDK_INT<=29 && checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE)!=PackageManager.PERMISSION_GRANTED) needed.add(Manifest.permission.WRITE_EXTERNAL_STORAGE)
        if (needed.isNotEmpty()) requestPermissions(needed.toTypedArray(),PERMISSION_REQUEST) else scanAndRefresh()
    }
    override fun onRequestPermissionsResult(requestCode:Int, permissions:Array<out String>, grantResults:IntArray) {
        super.onRequestPermissionsResult(requestCode,permissions,grantResults)
        if (requestCode==PERMISSION_REQUEST && hasReadPermission()) scanAndRefresh() else if(requestCode==PERMISSION_REQUEST) status.text="Storage permission is needed to show Movies."
    }
    private fun scanAndRefresh() {
        refreshButton.isEnabled=false; status.text="Scanning Movies folder…"
        val dir=File(Environment.getExternalStorageDirectory(),"Movies")
        val files=dir.listFiles()?.filter { it.isFile && !it.name.startsWith(".") } ?: emptyList()
        if(files.isEmpty()){ refreshButton.isEnabled=true; loadMovies(); return }
        var remaining=files.size
        files.forEach { f -> MediaScannerConnection.scanFile(this,arrayOf(f.absolutePath),null){ _,_-> remaining--; if(remaining==0) runOnUiThread { refreshButton.isEnabled=true; loadMovies() } } }
    }
    private fun loadMovies() {
        list.removeAllViews(); val collection=MediaStore.Video.Media.EXTERNAL_CONTENT_URI
        val projection=arrayOf(MediaStore.Video.Media._ID,MediaStore.Video.Media.DISPLAY_NAME,MediaStore.Video.Media.MIME_TYPE,MediaStore.Video.Media.RELATIVE_PATH,MediaStore.Video.Media.DATA,MediaStore.Video.Media.SIZE)
        var count=0
        var movieBytes=0L
        try {
            contentResolver.query(collection,projection,"${MediaStore.Video.Media.RELATIVE_PATH} = ?",arrayOf("Movies/"),"${MediaStore.Video.Media.DISPLAY_NAME} COLLATE NOCASE ASC")?.use { c ->
                val idCol=c.getColumnIndexOrThrow(MediaStore.Video.Media._ID); val nameCol=c.getColumnIndexOrThrow(MediaStore.Video.Media.DISPLAY_NAME); val mimeCol=c.getColumnIndexOrThrow(MediaStore.Video.Media.MIME_TYPE)
                val pathCol=c.getColumnIndex(MediaStore.Video.Media.DATA)
                val sizeCol=c.getColumnIndex(MediaStore.Video.Media.SIZE)
                while(c.moveToNext()){
                    val uri=ContentUris.withAppendedId(collection,c.getLong(idCol))
                    val name=c.getString(nameCol)?:"Video"
                    val mime=c.getString(mimeCol)?:"video/*"
                    val path=if(pathCol>=0) c.getString(pathCol) else null
                    val actualPath = path ?: File(Environment.getExternalStorageDirectory(),"Movies/$name").absolutePath
                    addVideoRow(name,uri,mime,actualPath)
                    movieBytes += if (sizeCol >= 0) c.getLong(sizeCol) else File(actualPath).length()
                    count++
                }
            }
            updateStorage(movieBytes)
            status.text=if(count==0) "No videos found in Internal storage / Movies." else "$count video(s) found"
        } catch(e:Exception){ status.text="Couldn't read Movies folder: ${e.localizedMessage?:"unknown error"}" }
    }
    private fun updateStorage(movieBytes: Long) {
        try {
            val stats = StatFs(Environment.getExternalStorageDirectory().absolutePath)
            val total = stats.totalBytes.coerceAtLeast(0L)
            val free = stats.availableBytes.coerceIn(0L, total)
            val used = (total - free).coerceAtLeast(0L)
            val usedPercent = if (total > 0L) ((used.toDouble() / total.toDouble()) * 100.0).toInt().coerceIn(0, 100) else 0
            storageText.text = "Movies: ${formatBytes(movieBytes)}   ·   TV used: ${formatBytes(used)} / ${formatBytes(total)}   ·   ${formatBytes(free)} free"
            storageBar.isIndeterminate = false
            storageBar.max = 100
            storageBar.progress = usedPercent
        } catch (_: Exception) {
            storageText.text = "Movies: ${formatBytes(movieBytes)}   ·   TV storage unavailable"
            storageBar.progress = 0
        }
    }

    private fun formatBytes(bytes: Long): String {
        val mb = bytes / (1024.0 * 1024.0)
        return if (mb >= 1024.0) String.format("%.1f GB", mb / 1024.0) else String.format("%.0f MB", mb)
    }

    private fun addVideoRow(name:String,uri:Uri,mime:String,path:String) {
        val row=LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(5), 0, dp(5))
            clipChildren = false
            clipToPadding = false
        }
        val thumb = ImageView(this).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            setBackgroundColor(0xFF30343A.toInt())
            contentDescription = "Thumbnail for $name"
        }
        row.addView(thumb, LinearLayout.LayoutParams(dp(112), dp(66)).apply { rightMargin = dp(12) })
        val info = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_VERTICAL }
        val play=TextView(this).apply {
            text=name; textSize=18f; setTextColor(Color.WHITE); gravity=Gravity.CENTER_VERTICAL
            setPadding(dp(16),dp(8),dp(12),dp(4)); isFocusable=true; isFocusableInTouchMode=true
            background = focusBackground(false, destructive = false)
            setOnFocusChangeListener { v, focused ->
                v.background = focusBackground(focused, destructive = false)
                v.scaleX = if (focused) 1.015f else 1f
                v.scaleY = if (focused) 1.035f else 1f
                v.elevation = if (focused) dp(8).toFloat() else 0f
            }
            setOnClickListener { openInTclPlayer(File(path),mime) }
        }
        val sizeText = TextView(this).apply {
            text = formatBytes(File(path).length())
            textSize = 13f
            setTextColor(0xFFAAAAAA.toInt())
            setPadding(dp(16), 0, dp(12), dp(7))
        }
        info.addView(play)
        info.addView(sizeText)
        row.addView(info, LinearLayout.LayoutParams(0, -2, 1f))
        row.addView(makeActionButton("Delete", destructive = true) { confirmDelete(name,uri) },LinearLayout.LayoutParams(-2,dp(48)))
        list.addView(row,LinearLayout.LayoutParams(-1,-2))

        // Ask Android's MediaStore thumbnail provider first. This is more reliable
        // on Android TV devices than decoding arbitrary files directly with
        // MediaMetadataRetriever (which can return black frames for some codecs).
        thumbnailExecutor.execute {
            var bitmap: Bitmap? = null
            try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    bitmap = contentResolver.loadThumbnail(uri, Size(dp(336), dp(198)), null)
                } else {
                    val videoId = android.content.ContentUris.parseId(uri)
                    @Suppress("DEPRECATION")
                    bitmap = MediaStore.Video.Thumbnails.getThumbnail(
                        contentResolver, videoId, MediaStore.Video.Thumbnails.MINI_KIND, null
                    )
                }
            } catch (_: Exception) {
                // Fallback for providers that do not generate a thumbnail.
                val retriever = MediaMetadataRetriever()
                try {
                    retriever.setDataSource(path)
                    val durationMs = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
                    val candidates = listOf(5_000L, durationMs / 3, 1_000L, 0L)
                    for (timeMs in candidates.distinct()) {
                        if (timeMs < 0L || (durationMs > 0L && timeMs >= durationMs)) continue
                        val frame = retriever.getFrameAtTime(timeMs * 1_000L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                        if (frame != null) { bitmap = frame; break }
                    }
                } catch (_: Exception) {
                } finally {
                    try { retriever.release() } catch (_: Exception) {}
                }
            }
            val result = bitmap
            if (result != null) runOnUiThread {
                if (!isFinishing && thumb.parent != null) thumb.setImageBitmap(result)
            }
        }
    }
    private fun openInTclPlayer(file:File,mime:String) {
        // This TCL firmware registers its native player for file:// video intents.
        // The TCL player is a trusted preinstalled system app on this same device.
        StrictMode.setVmPolicy(StrictMode.VmPolicy.Builder().build())
        val fileUri=Uri.fromFile(file)
        val intent=Intent(Intent.ACTION_VIEW).apply { setClassName(TCL_PACKAGE,TCL_ACTIVITY); setDataAndType(fileUri,mime) }
        try { startActivity(intent) } catch(e:Exception) { Toast.makeText(this,"Couldn't open TCL Media Player: ${e.localizedMessage?:"unknown error"}",Toast.LENGTH_LONG).show() }
    }
    private fun confirmDelete(name:String,uri:Uri) {
        AlertDialog.Builder(this).setTitle("Delete video?").setMessage("Permanently delete \"$name\"?").setNegativeButton("Cancel",null).setPositiveButton("Delete"){ _,_-> deleteVideo(uri) }.show()
    }
    private fun deleteVideo(uri:Uri) {
        try {
            if(Build.VERSION.SDK_INT>=Build.VERSION_CODES.R) {
                val request=MediaStore.createDeleteRequest(contentResolver,listOf(uri))
                startIntentSenderForResult(request.intentSender,DELETE_REQUEST,null,0,0,0)
            } else {
                val n=contentResolver.delete(uri,null,null)
                if(n>0) Toast.makeText(this,"Video deleted",Toast.LENGTH_SHORT).show() else Toast.makeText(this,"Couldn't delete this video",Toast.LENGTH_LONG).show()
                scanAndRefresh()
            }
        } catch(e:Exception) { Toast.makeText(this,"Delete failed: ${e.localizedMessage?:"unknown error"}",Toast.LENGTH_LONG).show() }
    }
    @Deprecated("Legacy callback retained for Android TV compatibility")
    override fun onActivityResult(requestCode:Int,resultCode:Int,data:Intent?) {
        super.onActivityResult(requestCode,resultCode,data)
        if(requestCode==DELETE_REQUEST){ if(resultCode==RESULT_OK) Toast.makeText(this,"Video deleted",Toast.LENGTH_SHORT).show(); scanAndRefresh() }
    }
}
