package cn.ppps.forwarder.database.ext

import androidx.room.TypeConverter
import cn.ppps.forwarder.core.Core
import cn.ppps.forwarder.database.entity.Sender

class ConvertersSenderList {

    @TypeConverter
    fun stringToObject(value: String?): List<Sender> {
        val ids = parseSenderIds(value)
        if (ids.isEmpty()) return emptyList()
        return Core.sender.getByIds(ids, value.orEmpty())
    }

    @TypeConverter
    fun objectToString(list: List<Sender>?): String {
        if (list.isNullOrEmpty()) return ""
        return list.joinToString(",") { it.id.toString() }
    }

    companion object {
        internal fun parseSenderIds(value: String?): List<Long> {
            if (value.isNullOrBlank()) return emptyList()
            return value.split(",").mapNotNull { it.trim().toLongOrNull() }
        }
    }
}