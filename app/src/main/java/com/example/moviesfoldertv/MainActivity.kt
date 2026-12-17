package com.example.moviesfoldertv

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.ContentUris
import android.content.Intent
import android.content.pm.PackageManager
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.os.StrictMode
import android.provider.MediaStore
import android.view.Gravity
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import java.io.File

class MainActivity : Activity() {
    private lateinit var list: LinearLayout
    private lateinit var status: TextView
    private lateinit var refreshButton: Button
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
        val root = LinearLayout(this).apply { orientation=LinearLayout.VERTICAL; setPadding(36,22,36,22); setBackgroundColor(0xFF101010.toInt()) }
        root.addView(TextView(this).apply { text="Movies"; textSize=30f; setTextColor(-1); setPadding(0,0,0,8) })
        refreshButton = Button(this).apply { text="Refresh"; isFocusable=true; setOnClickListener { scanAndRefresh() } }
        root.addView(refreshButton, LinearLayout.LayoutParams(-2,-2))
        status = TextView(this).apply { text="Looking for videos…"; textSize=17f; setTextColor(0xFFBBBBBB.toInt()); setPadding(0,8,0,12) }
        root.addView(status)
        list = LinearLayout(this).apply { orientation=LinearLayout.VERTICAL }
        root.addView(list); setContentView(root)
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
        val projection=arrayOf(MediaStore.Video.Media._ID,MediaStore.Video.Media.DISPLAY_NAME,MediaStore.Video.Media.MIME_TYPE,MediaStore.Video.Media.RELATIVE_PATH,MediaStore.Video.Media.DATA)
        var count=0
        try {
            contentResolver.query(collection,projection,"${MediaStore.Video.Media.RELATIVE_PATH} = ?",arrayOf("Movies/"),"${MediaStore.Video.Media.DISPLAY_NAME} COLLATE NOCASE ASC")?.use { c ->
                val idCol=c.getColumnIndexOrThrow(MediaStore.Video.Media._ID); val nameCol=c.getColumnIndexOrThrow(MediaStore.Video.Media.DISPLAY_NAME); val mimeCol=c.getColumnIndexOrThrow(MediaStore.Video.Media.MIME_TYPE)
                val pathCol=c.getColumnIndex(MediaStore.Video.Media.DATA)
                while(c.moveToNext()){
                    val uri=ContentUris.withAppendedId(collection,c.getLong(idCol))
                    val name=c.getString(nameCol)?:"Video"
                    val mime=c.getString(mimeCol)?:"video/*"
                    val path=if(pathCol>=0) c.getString(pathCol) else null
                    addVideoRow(name,uri,mime,path ?: File(Environment.getExternalStorageDirectory(),"Movies/$name").absolutePath)
                    count++
                }
            }
            status.text=if(count==0) "No videos found in Internal storage / Movies." else "$count video(s) found"
        } catch(e:Exception){ status.text="Couldn't read Movies folder: ${e.localizedMessage?:"unknown error"}" }
    }
    private fun addVideoRow(name:String,uri:Uri,mime:String,path:String) {
        val row=LinearLayout(this).apply { orientation=LinearLayout.HORIZONTAL; gravity=Gravity.CENTER_VERTICAL; setPadding(0,3,0,3) }
        val play=TextView(this).apply {
            text=name; textSize=20f; setTextColor(-1); gravity=Gravity.CENTER_VERTICAL; setPadding(16,13,12,13); isFocusable=true; isFocusableInTouchMode=true
            background=getDrawable(android.R.drawable.list_selector_background); setOnClickListener { openInTclPlayer(File(path),mime) }
        }
        row.addView(play,LinearLayout.LayoutParams(0,-2,1f))
        row.addView(Button(this).apply { text="Delete"; isFocusable=true; setOnClickListener { confirmDelete(name,uri) } },LinearLayout.LayoutParams(-2,-2))
        list.addView(row,LinearLayout.LayoutParams(-1,-2))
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
