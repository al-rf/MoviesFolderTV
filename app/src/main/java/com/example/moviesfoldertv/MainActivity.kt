package com.example.moviesfoldertv

import android.Manifest
import android.app.Activity
import android.content.ContentUris
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.MediaStore
import android.view.Gravity
import android.widget.LinearLayout
import android.widget.TextView

class MainActivity : Activity() {
    private lateinit var list: LinearLayout
    private lateinit var status: TextView
    private val permissionRequest = 42

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(36, 24, 36, 24)
            setBackgroundColor(0xFF101010.toInt())
        }
        root.addView(TextView(this).apply {
            text = "Movies"; textSize = 30f; setTextColor(0xFFFFFFFF.toInt())
            setPadding(0, 0, 0, 18)
        })
        status = TextView(this).apply {
            text = "Looking for videos…"; textSize = 17f
            setTextColor(0xFFBBBBBB.toInt()); setPadding(0, 0, 0, 16)
        }
        root.addView(status)
        list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        root.addView(list)
        setContentView(root)

        if (Build.VERSION.SDK_INT <= 32 &&
            checkSelfPermission(Manifest.permission.READ_EXTERNAL_STORAGE) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE), permissionRequest)
        } else loadMovies()
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == permissionRequest && grantResults.firstOrNull() == PackageManager.PERMISSION_GRANTED) loadMovies()
        else status.text = "Storage permission is needed to show your Movies folder."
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
            status.text = if (count == 0) "No videos found in Internal storage / Movies." else "$count video(s)"
        } catch (e: Exception) {
            status.text = "Couldn't read Movies folder: ${e.localizedMessage ?: "unknown error"}"
        }
    }

    private fun addVideo(name: String, uri: Uri, mime: String) {
        list.addView(TextView(this).apply {
            text = name; textSize = 21f; setTextColor(0xFFFFFFFF.toInt())
            gravity = Gravity.CENTER_VERTICAL; setPadding(18, 14, 18, 14)
            isFocusable = true; isFocusableInTouchMode = true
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
