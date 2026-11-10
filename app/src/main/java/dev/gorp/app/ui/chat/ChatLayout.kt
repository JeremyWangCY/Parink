package dev.gorp.app.ui.chat

/**
 * 对话页里几处「算位置」的规矩，抽成纯函数：列表头部几行、楼层和倒排下标互换、插图回到哪一楼、插件效果谁来收。
 * 原来这些散在 ChatScreen 的三四个地方各算一遍，条件不一致就落到相邻楼（审计 A3）。纯 Kotlin，JVM 单测。
 */
internal object ChatLayout {
    /**
     * 倒排列表里排在楼层前面的几行（reverseLayout 下就是屏幕最下面那几行）：
     * [tail] 回合操作区（候选行动、脚本按钮、「让 AI 接着写」），[generation] 生成中的那一楼，[round] 最新一楼下的用量行。
     * 显示和跳楼都只认这一份，条件改一处就够。
     */
    data class Head(val tail: Boolean, val generation: Boolean, val round: Boolean) {
        val rows: Int get() = (if (tail) 1 else 0) + (if (generation) 1 else 0) + (if (round) 1 else 0)
    }

    /** 「让 AI 接着写」那颗快捷钮：没在生成、输入框空着、最后一楼不是玩家说的。 */
    fun quick(generating: Boolean, running: Boolean, inputBlank: Boolean, lastRole: String?): Boolean =
        !generating && !running && inputBlank && lastRole != null && lastRole != "user"

    fun head(
        immersed: Boolean,
        generating: Boolean,
        running: Boolean,
        hasOptions: Boolean,
        hasScriptButtons: Boolean,
        inputBlank: Boolean,
        atLatest: Boolean,
        hasRound: Boolean,
        lastRole: String?,
    ): Head {
        val quick = quick(generating, running, inputBlank, lastRole)
        return Head(
            // 阅读模式下回合操作区整块收掉。
            tail = !immersed && !generating && (hasOptions || hasScriptButtons || quick),
            generation = generating,
            // 跳到旧楼层时最后一楼不是最新楼，用量行不显示。
            round = !generating && atLatest && hasRound && lastRole != "user",
        )
    }

    /** 窗口里正序第 [position] 楼在倒排列表里的 item 下标。 */
    fun itemIndex(head: Int, windowSize: Int, position: Int): Int = head + (windowSize - 1 - position)

    /** 倒排列表的 item 下标换回窗口里的正序位置；落在头部那几行上时是 windowSize 或更大。 */
    fun position(head: Int, windowSize: Int, item: Int): Int = windowSize - 1 - (item - head)

    /**
     * 插图属于哪一楼：新数据直接有 messageId；旧数据只有 floor（楼号 seq），按楼号在已装进来的楼里找。
     * floor 不能当下标用：界面只装了最近几十楼。三处跳楼（插图菜单、详情、对话图库）共用这一个。
     */
    fun messageFor(messageId: Long?, floor: Int?, idOfSeq: (Int) -> Long?): Long? = messageId ?: floor?.let(idOfSeq)

    /**
     * 插件效果交给哪个对话：指名给某个对话的只给它；全局的（chatId 为 null）只交给当前看得见的那一个，
     * 不然几个活着的对话都会各填一次输入框、各发一次（审计 A2）。
     */
    fun acceptsEffect(target: String?, chatId: String, visible: Boolean): Boolean =
        if (target == null) visible else target == chatId
}
