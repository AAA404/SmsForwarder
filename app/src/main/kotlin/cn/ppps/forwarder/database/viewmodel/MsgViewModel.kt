package cn.ppps.forwarder.database.viewmodel

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.paging.Pager
import androidx.paging.PagingConfig
import androidx.paging.PagingData
import androidx.paging.cachedIn
import androidx.sqlite.db.SimpleSQLiteQuery
import cn.ppps.forwarder.database.dao.MsgDao
import cn.ppps.forwarder.database.entity.MsgAndLogs
import cn.ppps.forwarder.database.ext.ioThread
import cn.ppps.forwarder.utils.Log
import kotlinx.coroutines.flow.Flow
import java.text.SimpleDateFormat
import java.util.Locale

class MsgViewModel(private val dao: MsgDao) : ViewModel() {
    private var type: String = TYPE_ALL
    private var filter: MutableMap<String, Any> = mutableMapOf()

    fun setType(type: String): MsgViewModel {
        this.type = type
        return this
    }

    fun getType(): String = type

    fun setFilter(filter: MutableMap<String, Any>): MsgViewModel {
        this.filter = filter
        return this
    }

    val allMsg: Flow<PagingData<MsgAndLogs>> = Pager(
        config = PagingConfig(
            pageSize = 10,
            enablePlaceholders = false,
            initialLoadSize = 10
        )
    ) {
        if (filter.isEmpty()) {
            if (isAllType(type)) {
                dao.pagingSourceAll()
            } else {
                dao.pagingSource(type)
            }
        } else {
            val query = buildFilteredQuery(
                selectPrefix = "SELECT * FROM Msg",
                type = type,
                filter = filter,
                orderBy = "ORDER BY id DESC"
            )
            dao.pagingSource(query)
        }
    }.flow.cachedIn(viewModelScope)

    fun delete(id: Long) = ioThread {
        dao.delete(id)
    }

    fun deleteAll() = ioThread {
        if (isAllType(type) && filter.isEmpty()) {
            dao.deleteAll()
            return@ioThread
        }
        val query = buildFilteredQuery(
            selectPrefix = "DELETE FROM Msg",
            type = type,
            filter = filter
        )
        Log.d("MsgViewModel", "sql: ${query.sql}")
        dao.deleteAll(query)
    }

    companion object {
        const val TYPE_ALL = "all"

        fun isAllType(type: String?): Boolean =
            type.isNullOrBlank() || type.equals(TYPE_ALL, ignoreCase = true)

        internal fun buildFilteredQuerySpec(
            selectPrefix: String,
            type: String,
            filter: Map<String, Any>,
            orderBy: String = ""
        ): Pair<String, Array<Any>> {
            val args = mutableListOf<Any>()
            val sb = StringBuilder().apply {
                append(selectPrefix)
                if (isAllType(type)) {
                    append(" WHERE 1 = 1")
                } else {
                    append(" WHERE type = ?")
                    args.add(type)
                }

                filter["from"]?.toString()?.takeIf { it.isNotEmpty() }?.let {
                    append(" AND `from` LIKE ?")
                    args.add("%$it%")
                }
                filter["content"]?.toString()?.takeIf { it.isNotEmpty() }?.let {
                    append(" AND content LIKE ?")
                    args.add("%$it%")
                }
                filter["title"]?.toString()?.takeIf { it.isNotEmpty() }?.let {
                    append(" AND sim_info LIKE ?")
                    args.add("%$it%")
                }
                filter["start_time"]?.toString()?.takeIf { it.isNotEmpty() }?.let {
                    val millis = parseDateTimeMillis(it)
                    if (millis != null) {
                        append(" AND time >= ?")
                        args.add(millis)
                    }
                }
                filter["end_time"]?.toString()?.takeIf { it.isNotEmpty() }?.let {
                    val millis = parseDateTimeMillis(it)
                    if (millis != null) {
                        append(" AND time <= ?")
                        args.add(millis)
                    }
                }
                val simSlot = (filter["sim_slot"] as? Number)?.toInt()
                if (simSlot != null && simSlot != -1) {
                    append(" AND sim_slot = ?")
                    args.add(simSlot)
                }
                val callTypeFilter = (filter["call_type"] as? Collection<*>)
                    ?.mapNotNull { (it as? Number)?.toInt() ?: it?.toString()?.toIntOrNull() }
                if (!callTypeFilter.isNullOrEmpty()) {
                    val placeholders = callTypeFilter.joinToString(",") { "?" }
                    append(" AND call_type IN ($placeholders)")
                    args.addAll(callTypeFilter)
                }
                val forwardStatusFilter = (filter["forward_status"] as? Collection<*>)
                    ?.mapNotNull { (it as? Number)?.toInt() ?: it?.toString()?.toIntOrNull() }
                if (!forwardStatusFilter.isNullOrEmpty()) {
                    val placeholders = forwardStatusFilter.joinToString(",") { "?" }
                    if (isAllType(type)) {
                        append(" AND id IN (SELECT DISTINCT msg_id FROM Logs WHERE forward_status IN ($placeholders))")
                    } else {
                        append(" AND id IN (SELECT DISTINCT msg_id FROM Logs WHERE type = ? AND forward_status IN ($placeholders))")
                        args.add(type)
                    }
                    args.addAll(forwardStatusFilter)
                }

                if (orderBy.isNotEmpty()) {
                    append(" ").append(orderBy)
                }
            }
            return sb.toString() to args.toTypedArray()
        }

        fun buildFilteredQuery(
            selectPrefix: String,
            type: String,
            filter: Map<String, Any>,
            orderBy: String = ""
        ): SimpleSQLiteQuery {
            val (sql, args) = buildFilteredQuerySpec(selectPrefix, type, filter, orderBy)
            return SimpleSQLiteQuery(sql, args)
        }

        private fun parseDateTimeMillis(value: String): Long? {
            return runCatching {
                SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.getDefault()).parse(value)?.time
            }.getOrNull()
        }
    }
}
