package cn.ppps.forwarder.database.viewmodel

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.paging.Pager
import androidx.paging.PagingConfig
import androidx.paging.PagingData
import androidx.paging.cachedIn
import cn.ppps.forwarder.database.dao.SenderDao
import cn.ppps.forwarder.database.entity.Sender
import cn.ppps.forwarder.database.ext.ioThread
import kotlinx.coroutines.flow.Flow

class SenderViewModel(private val dao: SenderDao) : ViewModel() {
    private var status: Int = STATUS_ALL

    fun setStatus(status: Int): SenderViewModel {
        this.status = status
        return this
    }

    fun getStatus(): Int = status

    val allSenders: Flow<PagingData<Sender>> = Pager(
        config = PagingConfig(
            pageSize = 10,
            enablePlaceholders = false,
            initialLoadSize = 10
        )
    ) {
        if (status == STATUS_ALL) {
            dao.pagingSourceAll()
        } else {
            dao.pagingSource(status)
        }
    }.flow.cachedIn(viewModelScope)

    fun insertOrUpdate(sender: Sender) = ioThread {
        if (sender.id > 0) dao.update(sender) else dao.insert(sender)
    }

    fun updateStatus(id: Long, status: Int) = ioThread {
        dao.updateStatusByIds(listOf(id), status)
    }

    fun delete(id: Long) = ioThread {
        dao.delete(id)
    }

    companion object {
        const val STATUS_ALL = -1
    }
}