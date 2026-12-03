package cn.ppps.forwarder.utils

import android.content.Context
import android.content.SharedPreferences
import android.os.Build
import java.io.*
import kotlin.properties.ReadWriteProperty
import kotlin.reflect.KProperty

/**
 * 转发历史工具类
 *
 * @author pppscn
 * @since 2022年5月9日
 */
@Suppress("UNCHECKED_CAST", "unused")
class HistoryUtils<T>(private val name: String, private val default: T) : ReadWriteProperty<Any?, T> {

    companion object {
        lateinit var preference: SharedPreferences
        private const val PRUNE_INTERVAL_MS = 5 * 60 * 1000L
        private const val MAX_HISTORY_ENTRIES = 2000
        @Volatile
        private var lastPruneTimeMs: Long = 0L

        fun init(context: Context) {
            preference = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                val directBootContext: Context = context.createDeviceProtectedStorageContext()
                directBootContext.getSharedPreferences(context.packageName + ".history", Context.MODE_PRIVATE)
            } else {
                context.getSharedPreferences(context.packageName + ".history", Context.MODE_PRIVATE)
            }
        }

        //删除全部数据
        fun clearPreference() = preference.edit().clear().apply()

        //根据key删除存储数据
        fun clearPreference(key: String) = preference.edit().remove(key).commit()

        //定期清理过期的去重记录，防止 SharedPreferences 无限增长
        fun pruneExpiredIfNeeded(nowMillis: Long, ttlMillis: Long, maxEntries: Int = MAX_HISTORY_ENTRIES) {
            if (!::preference.isInitialized) return
            if (nowMillis - lastPruneTimeMs < PRUNE_INTERVAL_MS && preference.all.size <= maxEntries) return
            lastPruneTimeMs = nowMillis
            val keysToRemove = findKeysToPrune(preference.all, nowMillis, ttlMillis, maxEntries)
            if (keysToRemove.isNotEmpty()) {
                val editor = preference.edit()
                for (key in keysToRemove) {
                    editor.remove(key)
                }
                editor.apply()
            }
        }

        internal fun findKeysToPrune(
            entries: Map<String, *>,
            nowMillis: Long,
            ttlMillis: Long,
            maxEntries: Int = MAX_HISTORY_ENTRIES
        ): Set<String> {
            val effectiveTtl = ttlMillis.coerceAtLeast(0L)
            val toRemove = LinkedHashSet<String>()
            val surviving = mutableListOf<Pair<String, Long>>()

            for ((key, value) in entries) {
                val ts = (value as? Number)?.toLong()
                if (ts == null || ts <= 0L || nowMillis - ts > effectiveTtl || ts - nowMillis > 60_000L) {
                    toRemove.add(key)
                } else {
                    surviving.add(key to ts)
                }
            }

            if (surviving.size > maxEntries) {
                surviving.sortBy { it.second }
                val excess = surviving.size - maxEntries
                for (i in 0 until excess) {
                    toRemove.add(surviving[i].first)
                }
            }

            return toRemove
        }
    }

    override fun setValue(thisRef: Any?, property: KProperty<*>, value: T) {
        return putPreference(name, value)
    }

    override fun getValue(thisRef: Any?, property: KProperty<*>): T {
        return getPreference(name, default)
    }

    /**
     * 查找数据 返回给调用方法一个具体的对象
     * 如果查找不到类型就采用反序列化方法来返回类型
     * default是默认对象 以防止会返回空对象的异常
     * 即如果name没有查找到value 就返回默认的序列化对象，然后经过反序列化返回
     */
    private fun getPreference(name: String, default: T): T = with(preference) {
        val res: Any = when (default) {
            is Long -> getLong(name, default)
            is String -> this.getString(name, default)!!
            is Int -> getInt(name, default)
            is Boolean -> getBoolean(name, default)
            is Float -> getFloat(name, default)
            //else -> throw IllegalArgumentException("This type can be get from Preferences")
            else -> deSerialization(getString(name, serialize(default)).toString())
        }
        return res as T
    }

    private fun putPreference(name: String, value: T) = with(preference.edit()) {
        when (value) {
            is Long -> putLong(name, value)
            is Int -> putInt(name, value)
            is String -> putString(name, value)
            is Boolean -> putBoolean(name, value)
            is Float -> putFloat(name, value)
            //else -> throw IllegalArgumentException("This type can be saved into Preferences")
            else -> putString(name, serialize(value))
        }.apply()
    }

    /**
     * 序列化对象
     * @throws IOException
     */
    @Throws(IOException::class)
    private fun <T> serialize(obj: T): String {
        val byteArrayOutputStream = ByteArrayOutputStream()
        val objectOutputStream = ObjectOutputStream(
            byteArrayOutputStream
        )
        objectOutputStream.writeObject(obj)
        var serStr = byteArrayOutputStream.toString("ISO-8859-1")
        serStr = java.net.URLEncoder.encode(serStr, "UTF-8")
        objectOutputStream.close()
        byteArrayOutputStream.close()
        return serStr
    }

    /**
     * 反序列化对象
     * @param str
     * @throws IOException
     * @throws ClassNotFoundException
     */
    @Throws(IOException::class, ClassNotFoundException::class)
    private fun <T> deSerialization(str: String): T {
        val redStr = java.net.URLDecoder.decode(str, "UTF-8")
        val byteArrayInputStream = ByteArrayInputStream(
            redStr.toByteArray(charset("ISO-8859-1"))
        )
        val objectInputStream = ObjectInputStream(
            byteArrayInputStream
        )
        val obj = objectInputStream.readObject() as T
        objectInputStream.close()
        byteArrayInputStream.close()
        return obj
    }
}