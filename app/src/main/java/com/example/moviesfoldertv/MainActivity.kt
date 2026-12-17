package com.example.moviesfoldertv

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.ContentUris
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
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
import android.view.Gravity
import android.view.View
import android.widget.*
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.concurrent.Executors
import kotlin.math.max

class MainActivity : Activity() {
    private lateinit var page: LinearLayout
    private lateinit var status: TextView
    private lateinit var storageText: TextView
    private lateinit var movieGrid: LinearLayout
    private lateinit var refreshButton: TextView
    private lateinit var storageBar: ProgressBar
    private lateinit var heroBackdrop: ImageView
    private val worker = Executors.newFixedThreadPool(3)
    private val main = Handler(Looper.getMainLooper())
    private val movies = mutableListOf<Movie>()
    private val prefs by lazy { getSharedPreferences("movies", MODE_PRIVATE) }
    private var pendingDeleteUri: Uri? = null

    data class Movie(val name:String, val uri:Uri, val mime:String, val path:String, val bytes:Long, val modified:Long)
    data class Metadata(val title:String, val year:String, val overview:String, val poster:String, val backdrop:String)

    companion object {
        private const val PERMISSION_REQUEST = 42
        private const val DELETE_REQUEST = 43
        private const val TCL_PACKAGE = "com.tcl.ui_mediaCenter"
        private const val TCL_ACTIVITY = "com.tcl.common.mediaplayer.video.UI.VideoPlayerActivity"
        private const val IMAGE_BASE = "https://image.tmdb.org/t/p/"
    }

    override fun onCreate(savedInstanceState:Bundle?) { super.onCreate(savedInstanceState); buildScreen(); requestPermissionsOrScan() }
    override fun onResume() { super.onResume(); if (::movieGrid.isInitialized && hasReadPermission()) scanAndRefresh() }
    override fun onDestroy() { super.onDestroy(); worker.shutdownNow() }
    private fun dp(v:Int)= (v*resources.displayMetrics.density).toInt()

    private fun bg(color:Int, radius:Int=16, stroke:Int=0):GradientDrawable = GradientDrawable().apply {
        shape=GradientDrawable.RECTANGLE; cornerRadius=dp(radius).toFloat(); setColor(color)
        if(stroke>0) setStroke(dp(stroke),0xFF65718B.toInt())
    }
    private fun text(value:String,size:Float,color:Int=Color.WHITE,bold:Boolean=false):TextView = TextView(this).apply {
        text=value; textSize=size; setTextColor(color); if(bold) typeface=Typeface.create("sans-serif",Typeface.BOLD)
    }
    private fun focus(view:View, destructive:Boolean=false) {
        view.background=bg(if(destructive) 0xFF352329.toInt() else 0xFF202A3A.toInt(),14,1)
        view.isFocusable=true; view.isFocusableInTouchMode=true
        view.setOnFocusChangeListener { v, yes ->
            v.background=bg(if(yes) { if(destructive) 0xFFB83B52.toInt() else 0xFF365DAD.toInt() } else { if(destructive) 0xFF352329.toInt() else 0xFF202A3A.toInt() },14,if(yes) 3 else 1)
            v.scaleX=if(yes) 1.035f else 1f; v.scaleY=if(yes) 1.035f else 1f
            v.elevation=if(yes) dp(10).toFloat() else 0f
        }
    }
    private fun button(label:String, action:()->Unit, destructive:Boolean=false):TextView = text(label,15f,Color.WHITE,true).apply {
        gravity=Gravity.CENTER; setPadding(dp(18),dp(11),dp(18),dp(11)); focus(this,destructive); setOnClickListener{action()}
    }

    private fun buildScreen() {
        val root=LinearLayout(this).apply { orientation=LinearLayout.VERTICAL; setBackgroundColor(0xFF0B1020.toInt()); setPadding(dp(34),dp(20),dp(34),dp(24)); clipChildren=false; clipToPadding=false }
        val header=LinearLayout(this).apply { gravity=Gravity.CENTER_VERTICAL; orientation=LinearLayout.HORIZONTAL }
        val brand=LinearLayout(this).apply { orientation=LinearLayout.VERTICAL }
        brand.addView(text("MOVIES",25f,Color.WHITE,true))
        brand.addView(text("Your little home cinema",13f,0xFF9BA8C1.toInt()))
        header.addView(brand,LinearLayout.LayoutParams(0,-2,1f))
        refreshButton=button("↻  Refresh",{scanAndRefresh()})
        header.addView(refreshButton,LinearLayout.LayoutParams(-2,dp(46)))
        val settings=button("⚙  TMDB setup",{showApiKeyDialog()})
        val sparams=LinearLayout.LayoutParams(-2,dp(46)); sparams.leftMargin=dp(12); header.addView(settings,sparams)
        root.addView(header)

        val heroFrame=FrameLayout(this).apply { background=bg(0xFF243B69.toInt(),22); clipToOutline=true }
        heroBackdrop=ImageView(this).apply { scaleType=ImageView.ScaleType.CENTER_CROP; alpha=0.48f }
        heroFrame.addView(heroBackdrop,FrameLayout.LayoutParams(-1,-1))
        val hero=LinearLayout(this).apply { orientation=LinearLayout.VERTICAL; gravity=Gravity.BOTTOM; setPadding(dp(24),dp(20),dp(24),dp(20)); background=GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT,intArrayOf(0xE8171B36.toInt(),0x99171B36.toInt(),0x33171B36.toInt())).apply{cornerRadius=dp(22).toFloat()} }
        hero.addView(text("YOUR MOVIE NIGHT",12f,0xFFCAD7FF.toInt(),true))
        hero.addView(text("Pick something\ngood to watch.",28f,Color.WHITE,true).apply{setPadding(0,dp(8),0,dp(5))})
        hero.addView(text("Your movies, ready on the big screen.",15f,0xFFE0E7F5.toInt()))
        heroFrame.addView(hero,FrameLayout.LayoutParams(-1,-1))
        val hp=LinearLayout.LayoutParams(-1,dp(158)); hp.topMargin=dp(18); root.addView(heroFrame,hp)

        val storage=LinearLayout(this).apply { orientation=LinearLayout.VERTICAL; setPadding(dp(18),dp(13),dp(18),dp(13)); background=bg(0xFF171F32.toInt(),16) }
        val storageHeader=LinearLayout(this).apply{orientation=LinearLayout.HORIZONTAL;gravity=Gravity.CENTER_VERTICAL}
        storageHeader.addView(text("TV STORAGE",12f,0xFF9EACC8.toInt(),true),LinearLayout.LayoutParams(0,-2,1f))
        storageText=text("Calculating…",14f,Color.WHITE,true); storageHeader.addView(storageText)
        storage.addView(storageHeader)
        storageBar=ProgressBar(this,null,android.R.attr.progressBarStyleHorizontal).apply { max=100; progress=0; progressTintList=android.content.res.ColorStateList.valueOf(0xFF7C8FFF.toInt()); progressBackgroundTintList=android.content.res.ColorStateList.valueOf(0xFF303A50.toInt()) }
        val bp=LinearLayout.LayoutParams(-1,dp(7)); bp.topMargin=dp(9); storage.addView(storageBar,bp)
        root.addView(storage,LinearLayout.LayoutParams(-1,-2).apply{topMargin=dp(12)})
        status=text("Looking for movies…",14f,0xFFAAB6CC.toInt()).apply{setPadding(dp(2),dp(17),0,dp(8))}; root.addView(status)
        val section=LinearLayout(this).apply{orientation=LinearLayout.HORIZONTAL;gravity=Gravity.CENTER_VERTICAL}
        section.addView(text("Your library",22f,Color.WHITE,true),LinearLayout.LayoutParams(0,-2,1f))
        section.addView(text("NEW MOVIES APPEAR HERE",10f,0xFF8293B7.toInt(),true))
        root.addView(section)
        movieGrid=LinearLayout(this).apply{orientation=LinearLayout.VERTICAL;clipChildren=false;clipToPadding=false}
        val scroll=ScrollView(this).apply{isFillViewport=false;clipChildren=false;clipToPadding=false;addView(movieGrid)}
        root.addView(scroll,LinearLayout.LayoutParams(-1,0,1f))
        root.addView(text("Movie information and artwork powered by TMDB · Not endorsed or certified by TMDB",10f,0xFF687895.toInt()).apply{setPadding(dp(2),dp(10),0,0)})
        setContentView(root)
    }

    private fun showApiKeyDialog() {
        val input=EditText(this).apply { setSingleLine(true); hint="TMDB API key"; setText(prefs.getString("tmdb_key", "") ?: "") }
        val box=LinearLayout(this).apply{orientation=LinearLayout.VERTICAL;setPadding(dp(22),dp(8),dp(22),0);addView(text("Add your free TMDB API key to fetch movie posters and backdrops. The key stays on this TV.",14f,0xFF444444.toInt()));addView(input)}
        AlertDialog.Builder(this).setTitle("Movie artwork setup").setView(box).setPositiveButton("Save"){_,_->prefs.edit().putString("tmdb_key",input.text.toString().trim()).apply(); clearMetadataCache(); scanAndRefresh()}.setNeutralButton("Clear key"){_,_->prefs.edit().remove("tmdb_key").apply();clearMetadataCache();scanAndRefresh()}.setNegativeButton("Cancel",null).show()
    }
    private fun clearMetadataCache(){prefs.edit().remove("metadata_cache").apply()}

    private fun hasReadPermission()=if(Build.VERSION.SDK_INT>=33) checkSelfPermission(Manifest.permission.READ_MEDIA_VIDEO)==PackageManager.PERMISSION_GRANTED else checkSelfPermission(Manifest.permission.READ_EXTERNAL_STORAGE)==PackageManager.PERMISSION_GRANTED
    private fun requestPermissionsOrScan(){val needed= mutableListOf<String>();if(Build.VERSION.SDK_INT>=33&&checkSelfPermission(Manifest.permission.READ_MEDIA_VIDEO)!=PackageManager.PERMISSION_GRANTED)needed.add(Manifest.permission.READ_MEDIA_VIDEO) else if(Build.VERSION.SDK_INT<=32&&checkSelfPermission(Manifest.permission.READ_EXTERNAL_STORAGE)!=PackageManager.PERMISSION_GRANTED)needed.add(Manifest.permission.READ_EXTERNAL_STORAGE);if(Build.VERSION.SDK_INT<=29&&checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE)!=PackageManager.PERMISSION_GRANTED)needed.add(Manifest.permission.WRITE_EXTERNAL_STORAGE);if(needed.isNotEmpty())requestPermissions(needed.toTypedArray(),PERMISSION_REQUEST)else scanAndRefresh()}
    override fun onRequestPermissionsResult(requestCode:Int,permissions:Array<out String>,grantResults:IntArray){super.onRequestPermissionsResult(requestCode,permissions,grantResults);if(requestCode==PERMISSION_REQUEST&&hasReadPermission())scanAndRefresh()else if(requestCode==PERMISSION_REQUEST)status.text="Storage permission is needed to show Movies."}

    private fun scanAndRefresh(){refreshButton.isEnabled=false;status.text="Refreshing your library…";val dir=File(Environment.getExternalStorageDirectory(),"Movies");val files=dir.listFiles()?.filter{it.isFile&&!it.name.startsWith(".")}?: emptyList();if(files.isEmpty()){refreshButton.isEnabled=true;loadMovies();return};var remaining=files.size;files.forEach{f->MediaScannerConnection.scanFile(this,arrayOf(f.absolutePath),null){_,_->remaining--;if(remaining==0)runOnUiThread{refreshButton.isEnabled=true;loadMovies()}}}}
    private fun loadMovies(){movieGrid.removeAllViews();movies.clear();val collection=MediaStore.Video.Media.EXTERNAL_CONTENT_URI;val projection=arrayOf(MediaStore.Video.Media._ID,MediaStore.Video.Media.DISPLAY_NAME,MediaStore.Video.Media.MIME_TYPE,MediaStore.Video.Media.DATA,MediaStore.Video.Media.SIZE,MediaStore.Video.Media.DATE_MODIFIED);var total=0L
        try{contentResolver.query(collection,projection,null,null,"${MediaStore.Video.Media.DATE_ADDED} DESC")?.use{c->val id=c.getColumnIndexOrThrow(MediaStore.Video.Media._ID);val name=c.getColumnIndexOrThrow(MediaStore.Video.Media.DISPLAY_NAME);val mime=c.getColumnIndexOrThrow(MediaStore.Video.Media.MIME_TYPE);val path=c.getColumnIndex(MediaStore.Video.Media.DATA);val size=c.getColumnIndex(MediaStore.Video.Media.SIZE);val mod=c.getColumnIndex(MediaStore.Video.Media.DATE_MODIFIED);while(c.moveToNext()){val p=if(path>=0)c.getString(path)else null;val filePath=p?:File(Environment.getExternalStorageDirectory(),"Movies/${c.getString(name)}").absolutePath;if(!filePath.contains("/Movies/"))continue;val file=File(filePath);val m=Movie(c.getString(name)?:"Video",ContentUris.withAppendedId(collection,c.getLong(id)),c.getString(mime)?:"video/*",filePath,if(size>=0)c.getLong(size)else file.length(),if(mod>=0)c.getLong(mod)else file.lastModified());movies.add(m);total+=m.bytes}}
            addMovieCards();updateStorage(total);status.text=when(movies.size){0->"No movies yet. Send a video to the TV's Movies folder to get started.";1->"1 movie in your library";else->"${movies.size} movies in your library"}
            if(prefs.getString("tmdb_key","").isNullOrBlank()&&movies.isNotEmpty())status.text="${status.text}  ·  Add a TMDB key for posters and backdrops."
        }catch(e:Exception){status.text="Couldn't read Movies folder: ${e.localizedMessage?:"unknown error"}";updateStorage(total)}
    }
    private fun updateStorage(movieBytes:Long){val stat=StatFs(Environment.getExternalStorageDirectory().absolutePath);val total=stat.totalBytes;val free=stat.availableBytes;val used=total-free;val percent=if(total>0)(used*100/total).toInt()else 0;storageText.text="${formatBytes(movieBytes)} in Movies  ·  ${formatBytes(free)} free";storageBar.progress=percent}
    private fun formatBytes(n:Long):String{val mb=n/1024.0/1024.0;return if(mb>=1024)String.format("%.1f GB",mb/1024)else String.format("%.0f MB",mb)}

    private fun addMovieCards(){if(movies.isEmpty()){val empty=LinearLayout(this).apply{orientation=LinearLayout.VERTICAL;gravity=Gravity.CENTER;setPadding(dp(20),dp(34),dp(20),dp(34));background=bg(0xFF141C2D.toInt(),18)};empty.addView(text("Your next movie night starts here",20f,Color.WHITE,true));empty.addView(text("Send a movie from your laptop and it will appear here.",14f,0xFF9EACC8.toInt()).apply{setPadding(0,dp(8),0,0)});movieGrid.addView(empty);return}
        val key=prefs.getString("tmdb_key","")?:"";val rows=movies.chunked(4);rows.forEach{group->val row=LinearLayout(this).apply{orientation=LinearLayout.HORIZONTAL;gravity=Gravity.TOP;clipChildren=false;clipToPadding=false};group.forEach{movie->row.addView(movieCard(movie,key),LinearLayout.LayoutParams(0,-2,1f).apply{rightMargin=dp(12);bottomMargin=dp(16)})};movieGrid.addView(row)}
    }
    private fun movieCard(movie:Movie,key:String):View{val card=LinearLayout(this).apply{orientation=LinearLayout.VERTICAL;setPadding(dp(8),dp(8),dp(8),dp(9));background=bg(0xFF151E30.toInt(),16,1);clipChildren=false;clipToPadding=false}
        val poster=ImageView(this).apply{scaleType=ImageView.ScaleType.CENTER_CROP;setBackgroundColor(0xFF293650.toInt());layoutParams=LinearLayout.LayoutParams(-1,dp(174));setImageResource(android.R.drawable.ic_media_play)};card.addView(poster)
        val title=text(movie.name.nameWithoutExtension(),15f,Color.WHITE,true).apply{maxLines=2;tag=movie.name;setPadding(dp(2),dp(8),dp(2),dp(2))};card.addView(title)
        card.addView(text(formatBytes(movie.bytes),12f,0xFF9BA9C4.toInt()).apply{setPadding(dp(2),0,0,dp(8))})
        val actions=LinearLayout(this).apply{orientation=LinearLayout.HORIZONTAL;gravity=Gravity.CENTER_VERTICAL}
        val play=button("▶  Play",{openInTclPlayer(File(movie.path),movie.mime)});actions.addView(play,LinearLayout.LayoutParams(0,dp(40),1f))
        val del=button("✕",{confirmDelete(movie.name,movie.uri)},true);val dpms=LinearLayout.LayoutParams(dp(42),dp(40));dpms.leftMargin=dp(6);actions.addView(del,dpms);card.addView(actions)
        focus(card);card.setOnClickListener{openInTclPlayer(File(movie.path),movie.mime)}
        if(key.isNotBlank())loadMetadata(movie,key,poster,title)
        return card
    }
    private fun String.nameWithoutExtension():String{val s=substringBeforeLast('.',this).replace(Regex("[._]")," ").replace(Regex("\\s+")," ").trim();return s.ifBlank{this}}
    private fun lookupTitle(filename:String):Pair<String,String?>{var s=filename.substringBeforeLast('.',filename).replace(Regex("[._]")," ");val year=Regex("\\b(19|20)\\d{2}\\b").find(s)?.value;s=s.replace(Regex("\\b(19|20)\\d{2}\\b.*$"),"").replace(Regex("(?i)\\b(1080p|720p|2160p|4k|bluray|blu ray|brrip|webrip|web dl|h264|h265|x264|x265|hevc|hdr|dvdrip)\\b.*$"),"").trim();return Pair(s.ifBlank{filename.substringBeforeLast('.',filename)},year)}
    private fun loadMetadata(movie:Movie,key:String,poster:ImageView,titleView:TextView){val cacheKey="meta_${movie.name}_${movie.bytes}_${movie.modified}";val cached=prefs.getString(cacheKey,null);if(cached!=null){try{applyMetadata(JSONObject(cached),poster,titleView);return}catch(_:Exception){}}
        worker.execute{try{val (query,year)=lookupTitle(movie.name);val url="https://api.themoviedb.org/3/search/movie?api_key=${URLEncoder.encode(key,"UTF-8")}&query=${URLEncoder.encode(query,"UTF-8")}"+(year?.let{"&year=$it"}?:"");val json=getJson(url);val results=json.optJSONArray("results");if(results!=null&&results.length()>0){val best=results.getJSONObject(0);val meta=JSONObject().apply{put("title",best.optString("title",query));put("year",best.optString("release_date","").take(4));put("overview",best.optString("overview",""));put("poster",best.optString("poster_path",""));put("backdrop",best.optString("backdrop_path",""))};prefs.edit().putString(cacheKey,meta.toString()).apply();main.post{if(!isFinishing)applyMetadata(meta,poster,titleView)}}}catch(_:Exception){}}
    }
    private fun getJson(url:String):JSONObject{val conn=URL(url).openConnection() as HttpURLConnection;conn.connectTimeout=10000;conn.readTimeout=10000;conn.setRequestProperty("Accept","application/json");try{return JSONObject(conn.inputStream.bufferedReader().use{it.readText()})}finally{conn.disconnect()}}
    private fun applyMetadata(meta:JSONObject,poster:ImageView,titleView:TextView){val title=meta.optString("title","");val year=meta.optString("year","");if(title.isNotBlank())titleView.text=if(year.isNotBlank())"$title  ($year)"else title;val path=meta.optString("poster","");if(path.isNotBlank())loadImage(IMAGE_BASE+"w342"+path,poster);val backdrop=meta.optString("backdrop","");if(backdrop.isNotBlank()&&movies.firstOrNull()?.name==titleView.tag)loadImage(IMAGE_BASE+"w1280"+backdrop,heroBackdrop)}
    private fun loadImage(url:String,view:ImageView){worker.execute{try{val conn=URL(url).openConnection() as HttpURLConnection;conn.connectTimeout=10000;conn.readTimeout=10000;val bmp=conn.inputStream.use{BitmapFactory.decodeStream(it)};conn.disconnect();if(bmp!=null)main.post{if(!isFinishing)view.setImageBitmap(bmp)}}catch(_:Exception){}}}

    private fun openInTclPlayer(file:File,mime:String){StrictMode.setVmPolicy(StrictMode.VmPolicy.Builder().build());val intent=Intent(Intent.ACTION_VIEW).apply{setClassName(TCL_PACKAGE,TCL_ACTIVITY);setDataAndType(Uri.fromFile(file),mime)};try{startActivity(intent)}catch(e:Exception){Toast.makeText(this,"Couldn't open TCL Media Player: ${e.localizedMessage?:"unknown error"}",Toast.LENGTH_LONG).show()}}
    private fun confirmDelete(name:String,uri:Uri){AlertDialog.Builder(this).setTitle("Remove movie?").setMessage("Delete \"$name\" from the TV? This cannot be undone.").setNegativeButton("Keep it",null).setPositiveButton("Delete movie"){_,_->pendingDeleteUri=uri;deleteVideo(uri)}.show()}
    private fun deleteVideo(uri:Uri){try{if(Build.VERSION.SDK_INT>=Build.VERSION_CODES.R){val request=MediaStore.createDeleteRequest(contentResolver,listOf(uri));startIntentSenderForResult(request.intentSender,DELETE_REQUEST,null,0,0,0)}else{val n=contentResolver.delete(uri,null,null);if(n>0)Toast.makeText(this,"Movie removed",Toast.LENGTH_SHORT).show();scanAndRefresh()}}catch(e:Exception){Toast.makeText(this,"Delete failed: ${e.localizedMessage?:"unknown error"}",Toast.LENGTH_LONG).show()}}
    @Deprecated("Legacy callback retained for Android TV compatibility") override fun onActivityResult(requestCode:Int,resultCode:Int,data:Intent?){super.onActivityResult(requestCode,resultCode,data);if(requestCode==DELETE_REQUEST){if(resultCode==RESULT_OK)Toast.makeText(this,"Movie removed",Toast.LENGTH_SHORT).show();scanAndRefresh()}}
}
