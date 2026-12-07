package com.professor.mangadownloader
import android.content.Context
import androidx.room.*
@Entity(tableName="download_jobs")
data class DownloadJobEntity(@PrimaryKey val id:String,val payload:String,val state:String,val chapterIndex:Int=0,val imageIndex:Int=0,val completedImages:Int=0,val totalImages:Int=0,val error:String?=null,val updatedAt:Long=System.currentTimeMillis())
@Dao interface DownloadJobDao {
 @Insert(onConflict=OnConflictStrategy.ABORT) suspend fun insert(job:DownloadJobEntity)
 @Query("SELECT * FROM download_jobs WHERE id=:id LIMIT 1") suspend fun get(id:String):DownloadJobEntity?
 @Query("SELECT * FROM download_jobs ORDER BY updatedAt DESC") suspend fun getAll():List<DownloadJobEntity>
 @Query("UPDATE download_jobs SET state='running',updatedAt=:now WHERE id=:id AND state IN ('queued','retrying','running')") suspend fun markRunning(id:String,now:Long=System.currentTimeMillis()):Int
 @Query("SELECT * FROM download_jobs WHERE state='queued'") suspend fun getQueued():List<DownloadJobEntity>
 @Query("SELECT * FROM download_jobs WHERE state IN ('queued','running','retrying')") suspend fun getRecoverable():List<DownloadJobEntity>
 @Query("UPDATE download_jobs SET state=:state,error=:error,updatedAt=:now WHERE id=:id") suspend fun setState(id:String,state:String,error:String?,now:Long=System.currentTimeMillis())
 // Guarded writers for the worker: never overwrite a user-chosen paused/cancelled state.
 @Query("UPDATE download_jobs SET state=:state,error=:error,updatedAt=:now WHERE id=:id AND state IN ('queued','running','retrying')") suspend fun transitionIfActive(id:String,state:String,error:String?,now:Long=System.currentTimeMillis()):Int
 @Query("UPDATE download_jobs SET error=:error,updatedAt=:now WHERE id=:id AND state IN ('running','retrying')") suspend fun setErrorIfActive(id:String,error:String?,now:Long=System.currentTimeMillis()):Int
 @Query("UPDATE download_jobs SET state=:state,updatedAt=:now WHERE id=:id") suspend fun setStateKeepError(id:String,state:String,now:Long=System.currentTimeMillis())
 @Query("UPDATE download_jobs SET chapterIndex=:chapter,imageIndex=:image,completedImages=:completed,updatedAt=:now WHERE id=:id") suspend fun checkpoint(id:String,chapter:Int,image:Int,completed:Int,now:Long=System.currentTimeMillis())
 @Query("DELETE FROM download_jobs WHERE updatedAt < :cutoff AND state IN ('completed','completed_with_errors','failed','cancelled')") suspend fun pruneFinished(cutoff:Long)
}
@Database(entities=[DownloadJobEntity::class],version=1,exportSchema=false)
abstract class MangaDatabase:RoomDatabase(){
 abstract fun jobs():DownloadJobDao
 companion object{
  @Volatile private var instance:MangaDatabase?=null
  fun get(context:Context):MangaDatabase=instance?: synchronized(this){instance?:Room.databaseBuilder(context.applicationContext,MangaDatabase::class.java,"manga-downloads.db").build().also{instance=it}}
 }
}
