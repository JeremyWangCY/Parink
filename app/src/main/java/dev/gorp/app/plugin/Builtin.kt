package dev.gorp.app.plugin

import dev.gorp.app.chat.Agent
import dev.gorp.app.chat.Stages
import dev.gorp.app.chat.Tags
import dev.gorp.app.data.card.CardSetups
import dev.gorp.app.data.card.CharacterCard
import dev.gorp.app.data.db.MessageEntity
import dev.gorp.app.data.memory.MemoryStore
import dev.gorp.app.data.story.StoryScripts
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonElement

/**
 * 内置插件：和外部插件同一套清单、开关和钩子顺序，只是用 Kotlin 写、直接拿 App 里的服务。
 * 总开关在插件页（默认开），每张卡的细项仍在卡设置里，两边都开才生效。
 */
interface BuiltinPlugin {
    val manifest: PluginManifest

    /** 正文之前：要加进构思指引和正文注记的一段话。 */
    suspend fun prompt(turn: Turn): String? = null

    /** 给构思和正文 agent 的工具（只在卡开了工具时用）。 */
    fun tools(turn: Turn): List<Agent.Tool> = emptyList()

    /** 正文落楼之后。出错只记日志，不挡后面的插件。 */
    suspend fun afterReply(turn: Turn) {}

    /**
     * 设置面板，和外部插件同一套声明式节点；没有就是空。
     * [chatId] 是打开面板的那一局，[ctx] 是这一局的插件上下文（和外部插件 panel 事件拿到的同一份）；
     * 设置页里试跑时两者都是 null，要按对话取数据的面板（比如骰子读变量）得自己处理。
     */
    suspend fun panel(action: String?, values: Map<String, JsonElement>, chatId: String? = null, ctx: PluginHost.Ctx? = null): List<PanelNode> = emptyList()

    /**
     * 一轮的上下文。[memory] 是轮次开始时读好的记忆（落楼后的钩子里是 null，要用自己读），
     * [replyId] 只在落楼后有，[phase] 切换界面上显示的阶段名。
     */
    class Turn(
        val chatId: String,
        val cardId: String,
        val card: CharacterCard,
        val setup: CardSetups.Setup,
        val history: List<MessageEntity>,
        val ctx: PluginHost.Ctx,
        val memory: MemoryStore.Memory? = null,
        val replyId: Long? = null,
        val phase: (String) -> Unit = {},
    ) {
        val alive: Set<Long> get() = history.map { it.id }.toSet()
    }
}

object Builtins {
    private fun manifest(id: String, name: String, description: String, hooks: Set<String>, vararg permissions: Permission) =
        PluginManifest(id, name, "内置", description, permissions.toSet(), hooks, emptyList(), emptyList(), builtin = true)

    val SCRIPT = manifest("script", "剧本", "按进度把剧本片段交给构思和正文，每轮往后推一段", setOf("prompt", "reply"), Permission.CHAT, Permission.PROMPT, Permission.STORAGE)
    val OPTIONS = manifest("options", "候选选项", "每轮结束给玩家几条接下来可以做的事", setOf("reply"), Permission.CHAT, Permission.MODEL)

    val IMAGE = manifest("image", "插图", "落楼后用分镜模型挑瞬间配图，或照正文里的出图块画", setOf("reply"), Permission.CHAT, Permission.MODEL, Permission.NET)

    val DICE = manifest(
        "dice", "骰子",
        "掷骰与检定（COC / DND / 对抗）。属性和「接下来能做什么」来自这一局的记录表（主角表 / 重要角色表的属性列、检定建议表、选项表和交互列），记录表读不到时退回当前楼的 MVU 变量；掷过之后会在下一轮正文前加一条注记",
        setOf("prompt", "reply"), Permission.CHAT, Permission.PROMPT, Permission.UI, Permission.SEND,
    )

    /** 插件页上的顺序，也是钩子的执行顺序；外部插件排在这些后面。 */
    val ALL = listOf(SCRIPT, OPTIONS, IMAGE, DICE)
    val IDS = ALL.map { it.id }.toSet()

    /**
     * 默认关着的内置插件。
     *
     * 其余内置插件（剧本、候选选项、插图）装好就是开的，因为它们是"卡开了细项才生效"，
     * 总开关只是个急停。骰子不一样：它对每张卡都可用，开着就会在面板里多一个入口，
     * 玩家掷过骰子还会往下一轮提示词里加注记——没用骰子的卡不该被塞进去。
     * 所以骰子要玩家在插件页手动打开：开着的 id 记在 enabled.json（和外部插件同一个文件），
     * 不写进 disabled.json。见 [PluginStore]。
     */
    val DEFAULT_OFF = setOf(DICE.id)
}

/** 剧本：正文前给当前进度的片段，落楼后推进一段；重试结算时同一楼不重复推。 */
class ScriptPlugin(private val scripts: StoryScripts, private val memory: MemoryStore) : BuiltinPlugin {
    override val manifest = Builtins.SCRIPT

    override suspend fun prompt(turn: BuiltinPlugin.Turn): String? {
        val name = turn.setup.script ?: return null
        val text = withContext(Dispatchers.IO) { scripts.text(name) } ?: return null
        val offset = turn.memory?.scriptOffset ?: withContext(Dispatchers.IO) { memory.load(turn.chatId, turn.alive).scriptOffset }
        if (offset >= text.length) return null
        val excerpt = StoryScripts.excerpt(text, offset, turn.setup.scriptStep).ifBlank { return null }
        return Stages.script(name, excerpt, offset * 100 / text.length.coerceAtLeast(1))
    }

    override suspend fun afterReply(turn: BuiltinPlugin.Turn) = withContext(Dispatchers.IO) {
        val replyId = turn.replyId ?: return@withContext
        val text = scripts.text(turn.setup.script ?: return@withContext) ?: return@withContext
        val marks = memory.load(turn.chatId, turn.alive).script
        if (marks.any { it.at == replyId }) return@withContext
        val from = marks.lastOrNull { it.at < replyId }?.offset ?: 0
        memory.putScript(turn.chatId, turn.alive, MemoryStore.ScriptMark(replyId, StoryScripts.align(text, from + turn.setup.scriptStep).coerceAtMost(text.length)))
    }
}

/**
 * 候选选项：回复自带 <options> 块就直接记下（[keep]），不调模型；否则卡开了自动选项时让辅助模型给几条（[suggest]，生成还在 ChatEngine）。
 */
class OptionsPlugin(
    private val keep: suspend (BuiltinPlugin.Turn, List<String>) -> Unit,
    private val suggest: suspend (BuiltinPlugin.Turn) -> Unit,
    /** 插件页总开关（[PluginStore.isEnabled]），宿主注入；默认开着是给老调用和测试用的。 */
    private val enabled: () -> Boolean = { true },
) : BuiltinPlugin {
    override val manifest = Builtins.OPTIONS

    override suspend fun afterReply(turn: BuiltinPlugin.Turn) {
        // 两层开关在这一处一次判掉：插件页总开关没开、或卡设置没开自动选项，都不产出候选按钮。
        // 原来「正文自带 <options> 就 keep」在卡开关判断之前直接返回，绕过了开关；现在自带选项和
        // 模型生成两条路共用同一道门（PluginHost.builtins() 也按总开关过滤，这里再写一次是统一口径）。
        if (!enabled() || !turn.setup.options.enabled) return
        val own = turn.history.lastOrNull()?.takeIf { it.role != "user" }?.let { Tags.options(it.content) }.orEmpty()
        if (own.isNotEmpty()) return keep(turn, own)
        turn.phase("候选选项")
        suggest(turn)
    }
}
