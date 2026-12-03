package cn.ppps.forwarder.utils

import cn.ppps.forwarder.R
import cn.ppps.forwarder.entity.MsgInfo
import com.xuexiang.xutil.resource.ResUtils.getString
import java.util.*

@Suppress("unused")
object RuleLineUtils {
    const val TAG = "RuleLineUtils"
    private var START_LOG = false

    @Throws(Exception::class)
    @JvmStatic
    fun main(args: Array<String>) {
        val a = """并且 是 手机号 相等 10086
 或者 是 手机号 结尾 哈哈哈
  并且 是 短信内容 包含 test
 或者 是 手机号 结尾 pppscn
并且 是 手机号 相等 100861
并且 是 手机号 相等 100861"""
        val msg = MsgInfo("sms", "10086", "哈哈哈", Date(), "15888888888")
        logg("check:" + checkRuleLines(msg, a))
    }

    fun startLog(startLog: Boolean) {
        START_LOG = startLog
    }

    private fun logg(msg: String?) {
        if (START_LOG) {
            Log.i(TAG, msg!!)
        }
    }

    @Throws(Exception::class)
    fun checkRuleLines(msg: MsgInfo, ruleLines: String?): Boolean {
        if (ruleLines.isNullOrBlank()) return false

        var lineNum = 0
        var headRuleLine: RuleLine? = null
        var beforeRuleLine: RuleLine? = null
        Scanner(ruleLines).use { scanner ->
            while (scanner.hasNextLine()) {
                val line = scanner.nextLine()
                if (line.isBlank()) continue
                logg("$lineNum : $line")
                //第一行
                if (lineNum == 0) {
                    //第一行不允许缩进
                    if (line.startsWith(" ")) {
                        val errMsg = runCatching { getString(R.string.no_indentation_allowed_on_the_first_line) }
                            .getOrNull().takeUnless { it.isNullOrEmpty() }
                            ?: "No indentation allowed on the first line"
                        throw Exception(errMsg)
                    }
                }

                // process the line
                beforeRuleLine = generateRuleTree(line, lineNum, beforeRuleLine)
                if (lineNum == 0) {
                    headRuleLine = beforeRuleLine
                }
                lineNum++
            }
        }
        val head = headRuleLine ?: return false
        return checkRuleTree(msg, head)
    }

    /**
     * 使用规则树判断消息是否命中规则
     * Rule节点是否命中取决于：该节点是否命中、该节点子结点（如果有的话）是否命中、该节点下节点（如果有的话）是否命中
     * 递归检查
     */
    @Throws(Exception::class)
    fun checkRuleTree(msg: MsgInfo, currentRuleLine: RuleLine?): Boolean {
        if (currentRuleLine == null) return false

        //该节点是否命中
        var currentAll = currentRuleLine.checkMsg(msg)
        logg("current:$currentRuleLine checked:$currentAll")

        //该节点子结点（如果有的话）是否命中
        val child = currentRuleLine.getChildRuleLine()
        if (child != null) {
            logg(" child:$child")
            currentAll = when {
                RuleLine.isConjunctionAnd(child.conjunction) -> currentAll && checkRuleTree(msg, child)
                RuleLine.isConjunctionOr(child.conjunction) -> currentAll || checkRuleTree(msg, child)
                else -> throw Exception("child wrong conjunction: ${child.conjunction}")
            }
        }

        //该节点下节点（如果有的话）是否命中
        val next = currentRuleLine.getNextRuleLine()
        if (next != null) {
            logg("next:$next")
            currentAll = when {
                RuleLine.isConjunctionAnd(next.conjunction) -> currentAll && checkRuleTree(msg, next)
                RuleLine.isConjunctionOr(next.conjunction) -> currentAll || checkRuleTree(msg, next)
                else -> throw Exception("next wrong conjunction: ${next.conjunction}")
            }
        }
        return currentAll
    }

    /**
     * 生成规则树
     * 一行代表一个规则
     */
    @Throws(Exception::class)
    fun generateRuleTree(line: String, lineNum: Int, parentRuleLine: RuleLine?): RuleLine {
        //val words = line.split(" ".toRegex()).toTypedArray()
        return RuleLine(line, lineNum, parentRuleLine)
    }
}