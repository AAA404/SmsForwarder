package cn.ppps.forwarder.utils

import android.content.Context
import android.content.SharedPreferences
import android.os.Build
import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import java.io.*
import kotlin.properties.ReadWriteProperty
import kotlin.reflect.KProperty

@Suppress("unused", "UNCHECKED_CAST")
class SharedPreference<T>(private val name: String, private val default: T) : ReadWriteProperty<Any?, T> {

    companion object {
        lateinit var preference: SharedPreferences

        private const val JSON_EXPORT_PREFIX = "JSON_V1:"

        private val ALLOWED_DESERIALIZATION_CLASSES: Set<String> = setOf(
            "java.util.HashMap",
            "java.util.LinkedHashMap",
            "java.util.TreeMap",
            "java.util.Collections\$UnmodifiableMap",
            "java.util.Collections\$SingletonMap",
            "java.util.Collections\$EmptyMap",
            "java.util.HashSet",
            "java.util.LinkedHashSet",
            "java.util.ArrayList",
            "java.util.Collections\$UnmodifiableSet",
            "java.util.Collections\$EmptySet",
            "java.lang.String",
            "java.lang.Boolean",
            "java.lang.Byte",
            "java.lang.Short",
            "java.lang.Integer",
            "java.lang.Long",
            "java.lang.Float",
            "java.lang.Double",
            "java.lang.Number",
            "java.lang.Object",
        )

        fun init(context: Context) {
            preference = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                val directBootContext: Context = context.createDeviceProtectedStorageContext()
                directBootContext.getSharedPreferences(context.packageName, Context.MODE_PRIVATE)
            } else {
                context.getSharedPreferences(context.packageName, Context.MODE_PRIVATE)
            }
        }

        //判断key是否已存储，用于区分"用户显式设置过"和"沿用默认值"
        fun contains(key: String): Boolean = preference.contains(key)

        //删除全部数据
        fun clearPreference() = preference.edit().clear().apply()

        //根据key删除存储数据
        fun clearPreference(key: String) = preference.edit().remove(key).commit()

        //导出全部数据（使用类型安全 JSON 格式，避免 Java 反序列化风险）
        fun exportPreference(): String {
            return exportMapToJson(preference.all)
        }

        //预解析备份配置数据（支持新版 JSON_V1 及受白名单限制的旧版 Java 序列化格式）
        fun parseImportData(data: String): Map<String, Any> {
            if (data.isBlank()) return emptyMap()
            return if (data.startsWith(JSON_EXPORT_PREFIX)) {
                importMapFromJson(data)
            } else {
                val obj = deSerialization<Any>(data)
                if (obj !is Map<*, *>) {
                    throw IllegalArgumentException("Invalid settings payload: expected Map")
                }
                val result = LinkedHashMap<String, Any>()
                for ((k, v) in obj) {
                    if (k is String && v != null) {
                        result[k] = v
                    }
                }
                result
            }
        }

        //导入全部数据（支持新版 JSON_V1 与旧版白名单反序列化）
        fun importPreference(data: String) {
            val map = parseImportData(data)
            val editor = preference.edit()
            writeMapToEditor(editor, map)
            editor.apply()
        }

        //原子替换全部配置并在同一 Editor 中写入覆盖项（如保留设备名/SIM 备注与关闭 Root 保活）
        fun replaceAllPreferences(
            map: Map<String, Any>,
            overrides: (SharedPreferences.Editor) -> Unit = {}
        ) {
            val editor = preference.edit()
            editor.clear()
            writeMapToEditor(editor, map)
            overrides(editor)
            editor.commit()
        }

        private fun writeMapToEditor(editor: SharedPreferences.Editor, map: Map<String, Any>) {
            for ((key, value) in map) {
                when (value) {
                    is Long -> editor.putLong(key, value)
                    is Int -> editor.putInt(key, value)
                    is String -> editor.putString(key, value)
                    is Boolean -> editor.putBoolean(key, value)
                    is Float -> editor.putFloat(key, value)
                    is Set<*> -> editor.putStringSet(key, value.filterIsInstance<String>().toSet())
                    else -> editor.putString(key, value.toString())
                }
            }
        }

        internal fun exportMapToJson(map: Map<String, *>): String {
            val root = JsonObject()
            for ((key, value) in map) {
                if (value == null) continue
                val entry = JsonObject()
                when (value) {
                    is Long -> {
                        entry.addProperty("t", "L")
                        entry.addProperty("v", value)
                    }

                    is Int -> {
                        entry.addProperty("t", "I")
                        entry.addProperty("v", value)
                    }

                    is String -> {
                        entry.addProperty("t", "S")
                        entry.addProperty("v", value)
                    }

                    is Boolean -> {
                        entry.addProperty("t", "B")
                        entry.addProperty("v", value)
                    }

                    is Float -> {
                        entry.addProperty("t", "F")
                        entry.addProperty("v", value)
                    }

                    is Set<*> -> {
                        entry.addProperty("t", "SS")
                        val arr = JsonArray()
                        for (item in value) {
                            if (item is String) arr.add(item)
                        }
                        entry.add("v", arr)
                    }

                    else -> {
                        entry.addProperty("t", "S")
                        entry.addProperty("v", value.toString())
                    }
                }
                root.add(key, entry)
            }
            return JSON_EXPORT_PREFIX + root.toString()
        }

        internal fun importMapFromJson(data: String): Map<String, Any> {
            val json = data.removePrefix(JSON_EXPORT_PREFIX)
            val parsed = JsonParser.parseString(json)
            if (!parsed.isJsonObject) {
                throw IllegalArgumentException("Invalid JSON_V1 settings payload")
            }
            val result = LinkedHashMap<String, Any>()
            val root = parsed.asJsonObject
            for ((key, elem) in root.entrySet()) {
                if (!elem.isJsonObject) continue
                val entry = elem.asJsonObject
                val type = entry.get("t")?.takeIf { it.isJsonPrimitive }?.asString ?: continue
                val valueElem = entry.get("v") ?: continue
                when (type) {
                    "L" -> if (valueElem.isJsonPrimitive) result[key] = valueElem.asLong
                    "I" -> if (valueElem.isJsonPrimitive) result[key] = valueElem.asInt
                    "S" -> if (valueElem.isJsonPrimitive) result[key] = valueElem.asString
                    "B" -> if (valueElem.isJsonPrimitive) result[key] = valueElem.asBoolean
                    "F" -> if (valueElem.isJsonPrimitive) result[key] = valueElem.asFloat
                    "SS" -> if (valueElem.isJsonArray) {
                        val set = LinkedHashSet<String>()
                        for (item in valueElem.asJsonArray) {
                            if (item.isJsonPrimitive) set.add(item.asString)
                        }
                        result[key] = set
                    }
                }
            }
            return result
        }

        private class AllowlistedObjectInputStream(input: InputStream) : ObjectInputStream(input) {
            override fun resolveClass(desc: ObjectStreamClass): Class<*> {
                val className = desc.name
                if (className !in ALLOWED_DESERIALIZATION_CLASSES) {
                    throw InvalidClassException(className, "Disallowed class in preference deserialization")
                }
                return super.resolveClass(desc)
            }

            override fun resolveProxyClass(interfaces: Array<out String>): Class<*> {
                throw InvalidClassException("Proxy classes are not allowed in preference deserialization")
            }
        }

        /**
         * 序列化对象
         * @throws IOException
         */
        @Throws(IOException::class)
        internal fun <T> serialize(obj: T): String {
            ByteArrayOutputStream().use { byteArrayOutputStream ->
                ObjectOutputStream(byteArrayOutputStream).use { objectOutputStream ->
                    objectOutputStream.writeObject(obj)
                    objectOutputStream.flush()
                }
                val serStr = byteArrayOutputStream.toString("ISO-8859-1")
                return java.net.URLEncoder.encode(serStr, "UTF-8")
            }
        }

        /**
         * 反序列化对象（仅允许基础集合与原始类型白名单）
         * @param str
         * @throws IOException
         * @throws ClassNotFoundException
         */
        @Throws(IOException::class, ClassNotFoundException::class)
        internal fun <T> deSerialization(str: String): T {
            val redStr = java.net.URLDecoder.decode(str, "UTF-8")
            ByteArrayInputStream(redStr.toByteArray(charset("ISO-8859-1"))).use { byteArrayInputStream ->
                AllowlistedObjectInputStream(byteArrayInputStream).use { objectInputStream ->
                    return objectInputStream.readObject() as T
                }
            }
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
}