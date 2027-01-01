package com.yuwen.app.data

import java.util.Calendar
import java.util.TimeZone

/** 官方公开 API 单价目录（单位：人民币 元 / 百万 Token）。
 *  价目核对日期：2027-01-01，均来自各平台官方价格文档。
 *  DeepSeek / 硅基流动峰谷价默认展示常规高峰价，账本计费时按北京时间实际时段自动按半价计算。 */
object PricingCatalog {

    data class Quote(
        val inPerM: Double,
        val outPerM: Double,
        val label: String,
        val note: String = ""
    )

    private const val USD_TO_CNY = 7.2

    fun quote(model: String, baseUrl: String = ""): Quote? {
        val m = model.trim().lowercase()
        if (m.isEmpty()) return null
        val b = baseUrl.lowercase()
        val isSf = b.contains("siliconflow")
        val isTh = b.contains("tencentmaas")

        if (isSf) {
            return when {
                m == "deepseek-ai/deepseek-v4.1-flash" -> Quote(2.0, 8.0, "硅基流动官方价", "02:00–08:00 半价（¥1/¥4），账本按时段自动算")
                m == "zai-org/glm-5.3-flash" -> Quote(0.8, 2.8, "硅基流动官方价")
                m == "qwen/qwen3.8-27b" -> Quote(3.0, 12.0, "硅基流动官方价")
                m.contains("glm-5.3-flash") -> Quote(0.8, 2.8, "硅基流动同款参考价", "按官方同型号单价预估，以平台账单为准")
                m.contains("deepseek-v4.1-flash") -> Quote(2.0, 8.0, "硅基流动同款参考价", "02:00–08:00 半价")
                m.contains("deepseek-v4-pro") -> Quote(12.0, 24.0, "硅基流动官方价")
                else -> null
            }
        }

        // 智谱官方 / TokenHub / 火山方舟智谱模型价格一致
        if (m.startsWith("glm-5.3-flashx")) return Quote(2.0, 7.0, "智谱官方价")
        if (m.startsWith("glm-5.3-flash")) return Quote(0.8, 2.8, "智谱官方价")
        if (m.startsWith("glm-5.4") || m.startsWith("glm-5.3")) return Quote(8.0, 28.0, "智谱官方价")

        // DeepSeek 官方峰谷价（账本按时段算实际价，展示常规高峰价）
        if (m == "deepseek-flash" || m.startsWith("deepseek-v4-flash") || m.startsWith("deepseek-v4.1-flash")) {
            return if (isTh && m.startsWith("deepseek-v4.1-flash") && m.endsWith("1214")) Quote(2.0, 8.0, "DeepSeek 常规价", "工作日高峰价；其余时段半价 ¥1/¥4")
            else Quote(2.0, 8.0, "DeepSeek 高峰常规价", "空闲时段半价 ¥1/¥4，账本按北京时间自动算；缓存命中更低")
        }
        if (m.startsWith("deepseek-v4-pro") || m.startsWith("deepseek/deepseek-v4-pro")) {
            if (isTh && m == "deepseek-v4-pro") return Quote(12.0, 24.0, "TokenHub 目录价")
            return Quote(9.0, 27.0, "DeepSeek 高峰常规价", "空闲时段半价 ¥4.5/¥13.5，账本按北京时间自动算；缓存命中更低")
        }

        // Kimi 官方
        if (m == "kimi-k3.2-flash") return Quote(2.0, 8.0, "Kimi 官方价", "自动缓存命中输入 ¥0.04/M，实际更低")
        if (m == "kimi-k3.1-pro-highspeed") return Quote(26.0, 136.0, "Kimi 官方价")
        if (m == "kimi-k3.1-pro") return Quote(13.0, 68.0, "Kimi 官方价")
        if (m == "kimi-k3") return Quote(20.0, 100.0, "Kimi 官方价")

        // 腾讯混元 TokenHub
        if (m == "hy4-flash") return Quote(0.5, 2.0, "腾讯云 TokenHub 官方价", "缓存命中 ¥0.02/M，实际更低")
        if (m == "hy4") return Quote(6.0, 18.0, "腾讯云 TokenHub 目录价", "官方活动至 2027-03-31 按目录价 50% 结算，账本已按 5 折算")
        if (m == "hunyuan-role-latest" || m == "hy-role" || m == "hy-role-latest") {
            return Quote(2.0, 6.0, "混元角色模型参考估值", "价格页未单列固定档位，暂按 ¥2/¥6 估算，可在自定义单价里修改")
        }

        // 通义千问（百炼华北2常规价，≤256K 输入档）
        if (m.startsWith("qwen3.8-flash")) return Quote(0.8, 2.4, "阿里云百炼官方价")
        if (m.startsWith("qwen4-max")) return Quote(10.0, 30.0, "阿里云百炼官方价")
        if (m.startsWith("qwen3.7-plus")) return Quote(2.0, 8.0, "阿里云百炼官方价", "≤256K 输入档原价；限时折扣以账单为准")
        if (m.startsWith("qwen3.8-max")) return Quote(12.0, 36.0, "阿里云百炼官方价")
        if (m.startsWith("qwen3.8-plus")) return Quote(3.2, 9.6, "阿里云百炼官方价")

        // 豆包火山方舟常规在线推理价
        if (m.startsWith("doubao-seed-2-2-turbo")) return Quote(3.0, 15.0, "火山方舟常规推理价")
        if (m.startsWith("doubao-seed-evolving")) return Quote(3.0, 15.0, "火山方舟常规推理价")
        if (m.startsWith("doubao-seed-character")) return Quote(0.8, 2.0, "火山方舟常规推理价", "≤32K 输入档常规价")
        if (m.startsWith("doubao-seed-2-1-pro")) return Quote(6.0, 30.0, "火山方舟常规推理价")
        if (m.startsWith("doubao-seed-2-1-lite")) return Quote(0.8, 2.7, "火山方舟常规推理价")

        // Google Gemini 官方美元价按 7.2 汇率折算人民币参考（2027-01-01 起官方标准价）
        if (m.startsWith("gemini-3.8-flash") || m == "gemini-flash-latest") {
            val i = round2(1.5 * USD_TO_CNY); val o = round2(7.5 * USD_TO_CNY)
            return Quote(i, o, "Google 官方 \$1.5/\$7.5 折算", "按汇率 7.2 折算（2027-01-01 起官方标准价），实际按美元账单结算")
        }
        if (m.startsWith("gemini-4-hydrogen")) {
            return Quote(round2(1.5 * USD_TO_CNY), round2(7.5 * USD_TO_CNY), "Google 官方 \$1.5/\$7.5 折算", "按汇率 7.2 折算")
        }
        if (m.startsWith("gemini-4-argon")) {
            return Quote(round2(4.0 * USD_TO_CNY), round2(20.0 * USD_TO_CNY), "Google 官方 \$4/\$20 折算", "按汇率 7.2 折算")
        }

        return null
    }

    /** 按请求发生时间（北京时间）计算实际生效单价（自动处理峰谷时段和限时折扣）。 */
    fun effectivePrices(model: String, baseUrl: String, ts: Long, fallbackIn: Double, fallbackOut: Double): Pair<Double, Double> {
        val m = model.trim().lowercase()
        val b = baseUrl.lowercase()
        val cal = Calendar.getInstance(TimeZone.getTimeZone("Asia/Shanghai")).apply { timeInMillis = ts }
        val hour = cal.get(Calendar.HOUR_OF_DAY)
        val dow = cal.get(Calendar.DAY_OF_WEEK) // MON=2 .. FRI=6
        val isWeekday = dow in Calendar.MONDAY..Calendar.FRIDAY
        val isPeak = isWeekday && ((hour >= 9 && hour < 12) || (hour >= 14 && hour < 18))

        if (b.contains("siliconflow") || (b.contains("bigmodel") || b.contains("z.ai"))) {
            if (b.contains("siliconflow") && (m == "deepseek-ai/deepseek-v4.1-flash" || m.contains("deepseek-v4.1-flash"))) {
                return if (hour in 2..7) Pair(1.0, 4.0) else Pair(2.0, 8.0)
            }
        }
        if (b.contains("deepseek.com") || m == "deepseek-flash" || m.startsWith("deepseek-v4-flash")) {
            if (m == "deepseek-flash" || m.startsWith("deepseek-v4-flash") || m.contains("deepseek-v4.1-flash")) {
                return if (isPeak) Pair(2.0, 8.0) else Pair(1.0, 4.0)
            }
            if (m.startsWith("deepseek-v4-pro")) {
                if (b.contains("tencentmaas") && m == "deepseek-v4-pro") return Pair(12.0, 24.0)
                return if (isPeak) Pair(9.0, 27.0) else Pair(4.5, 13.5)
            }
        }
        if (m == "hy4") {
            val promoEnd = Calendar.getInstance(TimeZone.getTimeZone("Asia/Shanghai")).apply {
                set(2027, Calendar.MARCH, 31, 23, 59, 59); set(Calendar.MILLISECOND, 0)
            }.timeInMillis
            if (ts <= promoEnd) return Pair(3.0, 9.0)
        }
        val q = quote(model, baseUrl)
        return if (q != null) Pair(q.inPerM, q.outPerM) else Pair(fallbackIn, fallbackOut)
    }

    private fun round2(v: Double): Double = kotlin.math.round(v * 100) / 100.0
}
