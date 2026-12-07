package com.professor.mangadownloader
import android.app.*
import android.content.*
import android.graphics.*
import android.graphics.pdf.PdfDocument
import android.os.Build
import android.provider.MediaStore
import android.webkit.CookieManager
import androidx.core.app.NotificationCompat
import androidx.work.*
import kotlinx.coroutines.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.*
import java.net.*
import java.net.InetAddress
import java.util.zip.*

class MangaDownloadWorker(c:Context,p:WorkerParameters):CoroutineWorker(c,p){
 companion object{private const val CHANNEL="manga_native_downloads";private const val NOTIFY=704;private const val MAX_IMAGE=32*1024*1024}
 override suspend fun doWork():Result=withContext(Dispatchers.IO){
  val id=inputData.getString("jobId")?:return@withContext Result.failure()
  val dao=MangaDatabase.get(applicationContext).jobs();val record=dao.get(id)?:return@withContext Result.failure()
  val job=JSONObject(record.payload);val mode=job.optInt("mode",1);val chapters=job.getJSONArray("chapters")
  val total=record.totalImages.coerceAtLeast(1);val root=File(applicationContext.filesDir,"download-cache/"+id).apply{mkdirs()}
  try{
   dao.setState(id,"running",null);setForeground(notification("Preparing download",0,total));var done=0
   for(ci in 0 until chapters.length()){
    active();val ch=chapters.getJSONObject(ci);val urls=ch.getJSONArray("urls");val ref=ch.getString("referrer");https(ref)
    val folder=File(root,ci.toString()).apply{mkdirs()}
    for(pi in 0 until urls.length()){
     active();val image=File(folder,pi.toString()+".img")
     if(!image.isFile||image.length()==0L){val part=File(folder,pi.toString()+".part");try{fetch(urls.getString(pi),ref,job.optString("userAgent"),part);if(!part.renameTo(image))throw IOException("Unable to checkpoint page")}finally{part.delete()}}
     done++;dao.checkpoint(id,ci,pi+1,done);setForeground(notification("Downloading "+ch.optString("title")+" ("+done+"/"+total+")",done,total))
    }
   }
   if(mode==1){val out=File(root,"combined.tmp");makePdf(chapters,root,out,null);publish(out,"Manga-Collection.pdf","application/pdf")}
   else for(ci in 0 until chapters.length()){
    active();val ch=chapters.getJSONObject(ci);val name=safe(ch.optString("title","Chapter "+(ci+1)));val out=File(root,ci.toString()+".tmp")
    if(mode==2)makeZip(ch,File(root,ci.toString()),out) else makePdf(null,root,out,ci)
    publish(out,if(mode==2)name+".zip" else name+".pdf",if(mode==2)"application/zip" else "application/pdf")
   }
   dao.setState(id,"completed",null);root.deleteRecursively()
   manager().notify(NOTIFY+1,NotificationCompat.Builder(applicationContext,CHANNEL).setSmallIcon(android.R.drawable.stat_sys_download_done).setContentTitle("Manga Downloader+").setContentText("Download completed").setAutoCancel(true).build())
   Result.success()
  }catch(e:CancellationException){throw e}
  catch(e:IOException){if(runAttemptCount<5){dao.setState(id,"retrying",e.message);Result.retry()}else{dao.setState(id,"failed",e.message);failure(e);Result.failure()}}
  catch(e:Exception){dao.setState(id,"failed",e.message?: "Download failed");failure(e);Result.failure()}
 }
 private fun active(){if(isStopped)throw CancellationException("Work stopped")}
 private fun https(s:String):URL {
  val u=URL(s)
  require(u.protocol=="https"&&u.userInfo==null){"Only HTTPS URLs are allowed"}
  val addresses=InetAddress.getAllByName(u.host)
  require(addresses.isNotEmpty() && addresses.all { a ->
   !a.isAnyLocalAddress && !a.isLoopbackAddress && !a.isLinkLocalAddress &&
   !a.isSiteLocalAddress && !a.isMulticastAddress &&
   !(a.address.size==16 && (a.address[0].toInt() and 0xFE)==0xFC)
  }){"Private or local image host blocked"}
  return u
 }
 private fun fetch(raw:String,ref:String,agent:String,out:File){
  var url=https(raw);https(ref)
  for(r in 0..5){
   val c=url.openConnection() as HttpURLConnection
   try{
    c.instanceFollowRedirects=false;c.connectTimeout=20000;c.readTimeout=30000;c.setRequestProperty("User-Agent",agent);c.setRequestProperty("Referer",ref)
    CookieManager.getInstance().getCookie(url.toString())?.let{c.setRequestProperty("Cookie",it)}
    val code=c.responseCode
    if(code in 300..399){if(r==5)throw IOException("Too many redirects");url=https(URL(url,c.getHeaderField("Location")?:throw IOException("Missing redirect")).toString());continue}
    if(code==429||code==408||code>=500){c.getHeaderField("Retry-After")?.toLongOrNull()?.coerceIn(1,60)?.let{Thread.sleep(it*1000)};throw IOException("Temporary image server response HTTP "+code)}
    if(code !in 200..299)throw IllegalStateException("Image server returned HTTP "+code)
    if(c.contentLengthLong>MAX_IMAGE)throw IllegalStateException("Image exceeds 32 MB")
    FileOutputStream(out).use{o->c.inputStream.use{i->val b=ByteArray(16384);var n=0;while(true){val k=i.read(b);if(k<0)break;n+=k;if(n>MAX_IMAGE)throw IllegalStateException("Image exceeds 32 MB");o.write(b,0,k)};o.fd.sync()}}
    if(out.length()==0L)throw IOException("Empty image");return
   }finally{c.disconnect()}
  };throw IOException("Image request failed")
 }
 private fun makeZip(ch:JSONObject,folder:File,out:File){val urls=ch.getJSONArray("urls");ZipOutputStream(FileOutputStream(out)).use{z->for(i in 0 until urls.length()){active();val f=File(folder,i.toString()+".img");if(!f.isFile)throw IOException("Missing page; refusing partial ZIP");z.putNextEntry(ZipEntry((i+1).toString().padStart(urls.length().toString().length,'0')+extension(f)));f.inputStream().use{it.copyTo(z)};z.closeEntry()}}}
 private fun extension(f:File):String{val b=f.inputStream().use{ByteArray(12).also{a->it.read(a)}};return when{b[0]==0x89.toByte()&&b[1]==0x50.toByte()->".png";b[0]==0xff.toByte()&&b[1]==0xd8.toByte()->".jpg";String(b,0,4)=="RIFF"&&String(b,8,4)=="WEBP"->".webp";String(b,0,3)=="GIF"->".gif";else->".img"}}
 private fun makePdf(chapters:org.json.JSONArray?,root:File,out:File,only:Int?){val d=PdfDocument();try{val first=only?:0;val last=only?:((chapters?.length()?:0)-1);var number=1
  for(ci in first..last){val ch=chapters?.getJSONObject(ci);val count=ch?.getJSONArray("urls")?.length()?:File(root,ci.toString()).listFiles()?.count{it.extension=="img"}?:0
   for(pi in 0 until count){active();val f=File(root,ci.toString()+"/"+pi+".img");if(!f.isFile)throw IOException("Missing page; refusing partial PDF");val bytes=f.readBytes();val bmp=BitmapFactory.decodeByteArray(bytes,0,bytes.size)?:throw IllegalStateException("Unsupported image")
    try{val w=1000;val h=(bmp.height.toDouble()*w/bmp.width).toInt().coerceIn(1,14000);val p=d.startPage(PdfDocument.PageInfo.Builder(w,h,number++).create());p.canvas.drawBitmap(bmp,null,Rect(0,0,w,h),Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG));d.finishPage(p)}finally{bmp.recycle()}
   }
  };FileOutputStream(out).use{d.writeTo(it);it.fd.sync()}
 }finally{d.close()}}
 private fun publish(src:File,name:String,mime:String){if(!src.isFile||src.length()==0L)throw IOException("Empty output")
  val v=ContentValues().apply{put(MediaStore.Downloads.DISPLAY_NAME,name);put(MediaStore.Downloads.MIME_TYPE,mime);put(MediaStore.Downloads.RELATIVE_PATH,"Download/Manga Downloader");put(MediaStore.Downloads.IS_PENDING,1)}
  val uri=applicationContext.contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI,v)?:throw IOException("Cannot create output")
  try{val size=applicationContext.contentResolver.openOutputStream(uri)?.use{o->src.inputStream().use{it.copyTo(o)};src.length()}?:throw IOException("Cannot write output")
   if(size!=src.length())throw IOException("Output verification failed")
   if(applicationContext.contentResolver.update(uri,ContentValues().apply{put(MediaStore.Downloads.IS_PENDING,0)},null,null)<=0)throw IOException("Cannot finalize output")
  }catch(e:Exception){applicationContext.contentResolver.delete(uri,null,null);throw e}finally{src.delete()}
 }
 private fun notification(s:String,p:Int,t:Int):ForegroundInfo{val m=manager();if(Build.VERSION.SDK_INT>=26)m.createNotificationChannel(NotificationChannel(CHANNEL,"Background manga downloads",NotificationManager.IMPORTANCE_LOW))
  val n=NotificationCompat.Builder(applicationContext,CHANNEL).setSmallIcon(android.R.drawable.stat_sys_download).setContentTitle("Manga Downloader+").setContentText(s).setProgress(t,p.coerceIn(0,t),false).setOngoing(true).setOnlyAlertOnce(true).build();return ForegroundInfo(NOTIFY,n)}
 private fun failure(e:Exception){manager().notify(NOTIFY+1,NotificationCompat.Builder(applicationContext,CHANNEL).setSmallIcon(android.R.drawable.stat_notify_error).setContentTitle("Manga download failed").setContentText(e.message?.take(100)?: "Retry from the app").setAutoCancel(true).build())}
 private fun manager()=applicationContext.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
 private fun safe(s:String)=s.replace(Regex("[^a-zA-Z0-9._ -]"),"_").take(80).ifBlank{"Chapter"}
}