package cn.ppps.forwarder.database.repository

import androidx.annotation.WorkerThread
import cn.ppps.forwarder.database.dao.MsgDao
import cn.ppps.forwarder.database.entity.Msg
import io.reactivex.Single

class MsgRepository(private val msgDao: MsgDao) {

    @WorkerThread
    suspend fun insert(msg: Msg): Long = msgDao.insert(msg)

    @WorkerThread
    fun delete(id: Long) = msgDao.delete(id)

    fun deleteAll() = msgDao.deleteAll()

    @WorkerThread
    fun deleteTimeAgo(time: Long) = msgDao.deleteTimeAgo(time)

    fun countAll(): Single<Int> = msgDao.countAll()

}