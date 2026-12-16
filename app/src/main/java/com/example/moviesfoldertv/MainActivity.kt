package com.example.moviesfoldertv

import android.Manifest
import android.app.Activity
import android.content.ContentUris
import android.content.Intent
import android.content.pm.PackageManager
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.provider.MediaStore
import android.view.Gravity
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import java.io.File

class MainActivity : Activity() {
    private lateinit var list: LinearLayout
    private lateinit var status: TextView
    private lateinit var refreshButton: Button
    private val permissionRequest = 42
    private var scanInProgress = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        buildScreen()
        if (Build.VERSION.SDK_INT <= 32 &&
            checkSelfPermission(Manifest.permission.READ_EXTERNAL_STORAGE) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE), permissionRequest)
        } else {
            scanAndRefresh()
        }
    }

    override fun onResume() {
        super.onResume()
        if (::list.isInitialized &&
            (Build.VERSION.SDK_INT > 32 ||
             checkSelfPermission(Manifest.permission.READ_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED)) {
            scanAndRefresh()
        }
    }

    private fun buildScreen() {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(36, 24, 36, 24)
            setBackgroundColor(0xFF101010.toInt())
        }
        root.addView(TextView(this).apply {
            text = "Movies"
            textSize = 30f
            setTextColor(0xFFFFFFFF.toInt())
            setPadding(0, 0, 0, 12)
        })
        refreshButton = Button(this).apply {
            text = "Refresh"
            isFocusable = true
            setOnClickListener { scanAndRefresh(force = true) }
        }
        root.addView(refreshButton, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT
        ))
        status = TextView(this).apply {
            text = "Looking for videos…"
            textSize = 17f
            setTextColor(0xFFBBBBBB.toInt())
            setPadding(0, 12, 0, 16)
        }
        root.addView(status)
        list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        root.addView(list)
        setContentView(root)
    }

    override fun onRequestPermissionsResult(
        requestCode: Int, permissions: Array<out String>, grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == permissionRequest &&
            grantResults.firstOrNull() == PackageManager.PERMISSION_GRANTED) {
            scanAndRefresh(force = true)
        } else {
            status.text = "Storage permission is needed to show your Movies folder."
        }
    }

    private fun scanAndRefresh(force: Boolean = false) {
        if (scanInProgress && !force) return
        scanInProgress = true
        refreshButton.isEnabled = false
        status.text = "Scanning Movies folder…"

        val moviesDir = File(Environment.getExternalStorageDirectory(), "Movies")
        val files = moviesDir.listFiles()
            ?.filter { it.isFile && !it.name.startsWith(".") }
            ?: emptyList()

        if (files.isEmpty()) {
            scanInProgress = false
            refreshButton.isEnabled = true
            loadMovies()
            return
        }

        var remaining = files.size
        for (file in files) {
            MediaScannerConnection.scanFile(
                this,
                arrayOf(file.absolutePath),
                null
            ) { _, _ ->
                remaining--
                if (remaining == 0) {
                    runOnUiThread {
                        scanInProgress = false
                        refreshButton.isEnabled = true
                        loadMovies()
                    }
                }
            }
        }
    }

    private fun loadMovies() {
        list.removeAllViews()
        val collection = MediaStore.Video.Media.EXTERNAL_CONTENT_URI
        val projection = arrayOf(
            MediaStore.Video.Media._ID,
            MediaStore.Video.Media.DISPLAY_NAME,
            MediaStore.Video.Media.MIME_TYPE,
            MediaStore.Video.Media.RELATIVE_PATH
        )
        val selection = "${MediaStore.Video.Media.RELATIVE_PATH} = ?"
        val args = arrayOf("Movies/")
        val order = "${MediaStore.Video.Media.DISPLAY_NAME} COLLATE NOCASE ASC"
        var count = 0
        try {
            contentResolver.query(collection, projection, selection, args, order)?.use { cursor ->
                val idCol = cursor.getColumnIndexOrThrow(MediaStore.Video.Media._ID)
                val nameCol = cursor.getColumnIndexOrThrow(MediaStore.Video.Media.DISPLAY_NAME)
                val mimeCol = cursor.getColumnIndexOrThrow(MediaStore.Video.Media.MIME_TYPE)
                while (cursor.moveToNext()) {
                    val uri = ContentUris.withAppendedId(collection, cursor.getLong(idCol))
                    val name = cursor.getString(nameCol) ?: "Video"
                    val mime = cursor.getString(mimeCol) ?: "video/*"
                    addVideo(name, uri, mime)
                    count++
                }
            }
            status.text = if (count == 0)
                "No videos found in Internal storage / Movies."
            else "$count video(s) found"
        } catch (e: Exception) {
            status.text = "Couldn't read Movies folder: ${e.localizedMessage ?: "unknown error"}"
        }
    }

    private fun addVideo(name: String, uri: Uri, mime: String) {
        list.addView(TextView(this).apply {
            text = name
            textSize = 21f
            setTextColor(0xFFFFFFFF.toInt())
            gravity = Gravity.CENTER_VERTICAL
            setPadding(18, 14, 18, 14)
            isFocusable = true
            isFocusableInTouchMode = true
            background = getDrawable(android.R.drawable.list_selector_background)
            setOnClickListener {
                try {
                    startActivity(Intent(Intent.ACTION_VIEW).apply {
                        setDataAndType(uri, mime)
                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    })
                } catch (_: Exception) {
                    status.text = "No video player is installed."
                }
            }
        }, LinearLayout.LayoutParams(-1, -2))
    }
}
