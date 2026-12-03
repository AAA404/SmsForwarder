package cn.ppps.forwarder.utils

import com.xuexiang.xaop.annotation.MemoryCache
import java.util.Calendar

@Suppress("SameParameterValue")
object DataProvider {

    private const val INTERVAL_MINUTES = 10
    private const val MAX_PERIOD_INDEX = 24 * 60 / INTERVAL_MINUTES // 144 -> "24:00"

    //获取时间段
    @JvmStatic
    @get:MemoryCache
    val timePeriodOption: List<String>
        get() {
            return getTimePeriod(24, INTERVAL_MINUTES) //修改时请注意会不会造成旧版下标越界
        }

    /**
     * 获取时间段
     *
     * @param interval 时间间隔（分钟）
     * @return
     */
    private fun getTimePeriod(totalHour: Int, interval: Int): List<String> {
        val list: MutableList<String> = ArrayList()
        var point: Int
        var hour: Int
        var min: Int
        for (i in 0..totalHour * 60 / interval) {
            point = i * interval
            hour = point / 60
            min = point - hour * 60
            list.add((if (hour <= 9) "0$hour" else "" + hour) + ":" + if (min <= 9) "0$min" else "" + min)
        }
        return list
    }

    /**
     * 判断当前时间是否在时间段内
     */
    fun isCurrentTimeInPeriod(periodStartIndex: Int, periodEndIndex: Int): Boolean {
        val currentTime = Calendar.getInstance()
        return isTimeInPeriod(
            periodStartIndex = periodStartIndex,
            periodEndIndex = periodEndIndex,
            currentHour = currentTime.get(Calendar.HOUR_OF_DAY),
            currentMinute = currentTime.get(Calendar.MINUTE)
        )
    }

    /**
     * 基于整数分钟判定时间是否落在 [periodStartIndex, periodEndIndex) 区间内，
     * 正确支持 24:00 (index 144) 与跨午夜区间，并对越界下标做安全拦截。
     */
    internal fun isTimeInPeriod(
        periodStartIndex: Int,
        periodEndIndex: Int,
        currentHour: Int,
        currentMinute: Int
    ): Boolean {
        if (periodStartIndex !in 0..MAX_PERIOD_INDEX || periodEndIndex !in 0..MAX_PERIOD_INDEX) {
            return false
        }
        if (periodStartIndex == periodEndIndex) {
            return false
        }

        val startMinutes = periodStartIndex * INTERVAL_MINUTES
        val endMinutes = periodEndIndex * INTERVAL_MINUTES
        val currentMinutes = currentHour * 60 + currentMinute

        return if (endMinutes < startMinutes) {
            // 跨天的情况（如 22:00 ~ 07:00）
            currentMinutes >= startMinutes || currentMinutes < endMinutes
        } else {
            // 不跨天的情况（含结束时间为 24:00 = 1440 分钟）
            currentMinutes >= startMinutes && currentMinutes < endMinutes
        }
    }

}