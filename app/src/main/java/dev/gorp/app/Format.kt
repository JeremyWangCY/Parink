package dev.gorp.app

import java.util.Locale

/**
 * token 用量和字数的缩写只有一个口径：「1.2k / 12k / 1M」。Locale 固定 ROOT，
 * 免得同一份用量在不同系统语言里写成逗号、测试还得 replace(',', '.')。
 *
 * 下面几处是刻意的展示差异，别再合进来：
 * - `ServiceList.tokens`：上下文档位是 8k / 128k 这种整数，整千才缩写，不写「128.0k」；
 * - `PromptInspector.Int.short`：长文本统计按中文习惯用「万」；
 * - `CardProfiles.Spent.time` / `RoundStats.seconds`：一个是格子里的「3m3s」，一个是详情里的「3.2 秒」。
 */
object Format {
    fun number(n: Int): String = when {
        n >= 1_000_000 -> compact(n / 1_000_000.0, "M")
        n >= 1000 -> {
            // 999999 四舍五入会写成 "1000k"，和 1000000 的 "1M" 断档；这里直接归到 M 档。
            val thousands = String.format(Locale.ROOT, "%.1f", n / 1000.0).removeSuffix(".0")
            if (thousands == "1000") "1M" else thousands + "k"
        }
        else -> n.toString()
    }

    /** 整数倍不带小数：12000 → 12k，1234 → 1.2k。 */
    private fun compact(value: Double, unit: String): String =
        String.format(Locale.ROOT, "%.1f", value).removeSuffix(".0") + unit
}
