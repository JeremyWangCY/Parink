package dev.gorp.app.chat

/**
 * GoRP 的统一输出标签。各家预设和卡给同一种输出起的名字五花八门（正文 <game> / <content>，选项 <options> / <choice>，
 * 思维链 <thinking> / <think_nya~> …），工作台初始化和改造时把卡、世界书、正则、阶段要求里的写法都改成这一套。
 * 引擎按这一套处理（旧写法 [Tag.aliases] 也认，聊天预设不改，靠这里兜底）：显示时卡正则没处理掉的，按 [Tag.shown] 拆掉标签或整块隐藏；
 * 发给模型时按 [Tag.sent] 保留或整块去掉；后台阶段按 [content] 取正文。
 * 变量协议（<UpdateVariable>、<initvar>、<StatusPlaceHolderImpl/>）和出图块（<imgthink>、image###）沿用原名，不在这里。
 * 吐槽、弹幕、小剧场这类非通用块（<tucao>、<danmu>…）各家功能不同，也不统一：名字保持原样，成不显示全看卡自己的正则；
 * 卡没渲染掉的残余，显示和回传时整块去掉（见 [META_NAME]），免得把作者写给自己的话念给玩家。
 */
object Tags {
    enum class Shown { UNWRAP, HIDE }

    /** [aliases] 是常见的旧写法；和 HTML 撞名的（summary、option、progress）不列，免得误伤 <details> 之类。 */
    data class Tag(val name: String, val label: String, val aliases: List<String>, val shown: Shown, val sent: Boolean, val note: String)

    val ALL = listOf(
        Tag("content", "正文", listOf("game", "story", "main_text", "maintext", "正文"), Shown.UNWRAP, sent = true, "回复的主体，小说正文包在里面"),
        Tag("think", "思维链", listOf("thinking", "think_nya~", "konatan_planning~", "Chain_of_Thought", "cot", "reasoning"), Shown.HIDE, sent = false, "写正文前的思考；GoRP 有单独的构思阶段，正文里的思考不显示也不回传"),
        Tag("plan", "剧情推进", listOf("plot", "background", "advice"), Shown.HIDE, sent = false, "正文之外的剧情规划、背景 NPC 动向"),
        Tag("options", "行动选项", listOf("choice", "choices", "act_options", "actions"), Shown.HIDE, sent = false, "给玩家的候选行动，一行一条，和正文分开；GoRP 把它们变成输入框上方的候选按钮，卡正则也可以自己渲染"),
        Tag("status", "状态栏", listOf("statuses", "statusbar", "status_bar", "状态栏"), Shown.UNWRAP, sent = true, "文字状态栏，由卡正则渲染；MVU 卡的状态栏仍用 <StatusPlaceHolderImpl/>"),
        Tag("recap", "小总结", listOf("summarization", "小总结", "current_event"), Shown.HIDE, sent = true, "每楼末尾的一句话纪要（不用 <summary>：和 HTML 的 <details><summary> 撞名）"),
        Tag("disclaimer", "防截断", listOf("safety_check", "guifan"), Shown.HIDE, sent = false, "防截断、免责声明之类给模型看的废话"),
    )

    /** 沿用原名、谁都不能改写的协议块：变量更新、变量初始化、状态栏占位、出图。 */
    val PROTOCOL = listOf("UpdateVariable", "initvar", "StatusPlaceHolderImpl", "imgthink")

    private val byName = ALL.associateBy { it.name }

    operator fun get(name: String): Tag = byName.getValue(name)

    /**
     * 运行时统一名和旧写法都认：聊天预设工作台不改，预设叫模型写 <game>、<choice> 时，显示、回传和后台阶段取正文照样按统一标签处理。
     * 长的写在前，免得 <think> 先吃掉 <think_nya~> 的前缀。
     */
    private fun names(tag: Tag) = (listOf(tag.name) + tag.aliases).sortedByDescending { it.length }.joinToString("|") { Regex.escape(it) }
    private fun open(tag: Tag) = "<(?:${names(tag)})(?:\\s[^<>]*)?>"
    private fun close(tag: Tag) = "</(?:${names(tag)})\\s*>"
    /** 整块；没收尾的（还在流式输出、或模型忘了收）吃到结尾。 */
    private fun block(tag: Tag) = Regex(open(tag) + "[\\s\\S]*?(?:" + close(tag) + "|$)", RegexOption.IGNORE_CASE)
    private fun bare(tag: Tag) = Regex(open(tag) + "|" + close(tag), RegexOption.IGNORE_CASE)

    private val blocks = ALL.associate { it.name to block(it) }
    private val bares = ALL.associate { it.name to bare(it) }
    private val spellings = ALL.associate { tag -> tag.name to listOf(tag.name) + tag.aliases }
    private val aliasPatterns = ALL.flatMap { tag -> tag.aliases.map { alias -> Triple(alias, tag.name, Regex("</?${Regex.escape(alias)}(?=[\\s>/])", RegexOption.IGNORE_CASE)) } }
    private val BLANKS = Regex("(?:[ \\t]*\\r?\\n){3,}")

    /**
     * 兜底：统一标签表管不到的元信息块。预设和卡常自带一套（<tucao> 吐槽、<erii_memo> 备忘、<!-- Technical Footer --> 页脚…），
     * 名字各家不同，列不完，就按名字认：思考、备忘、吐槽、弹幕、小剧场这一类，卡正则没渲染掉的，显示和回传都整块去掉，
     * 免得把作者的心里话念给玩家、下一轮还照着再写一遍。名字不像元信息的（<Time>、<Kotone> 这种卡的标签）原样留着，交给卡正则。
     */
    private val META_NAME = Regex(
        "think|thought|plan|planning|cot|reason|analysis|draft|seed|memo|note|aside|footer|tucao|danmu|chorus|" +
            "构思|草稿|备忘|笔记|吐槽|弹幕|小剧场|旁白",
        RegexOption.IGNORE_CASE,
    )
    private val UNKNOWN_BLOCK = Regex("<([A-Za-z][\\w~.\\-]*)(?:\\s[^<>]*)?>[\\s\\S]*?</\\1\\s*>", RegexOption.IGNORE_CASE)
    private val COMMENT = Regex("<!--[\\s\\S]*?(?:-->|$)")

    /** 显示：在卡正则之后跑，卡正则已经渲染掉的就不在了，剩下的按表拆包或隐藏。 */
    fun display(text: String): String {
        val out = fallback(transform(text) { tag -> if (tag.shown == Shown.HIDE) blocks.getValue(tag.name) to "" else bares.getValue(tag.name) to "" })
        return if (out == text) text else out.replace(BLANKS, "\n\n").trim()
    }

    /** 发给模型的历史楼层（助手的）：去掉不回传的块，其余原样留着，模型下一轮照着自己的格式写。 */
    fun prompt(text: String): String {
        val out = fallback(transform(text) { tag -> if (!tag.sent) blocks.getValue(tag.name) to "" else null })
        return if (out == text) text else out.replace(BLANKS, "\n\n").trim()
    }

    /** 统一标签表之外的兜底：HTML 注释整段去掉；元信息块整块去掉；别的标签不碰。 */
    private fun fallback(text: String): String {
        if (!text.contains('<')) return text
        val uncommented = COMMENT.replace(text, "")
        if (!uncommented.contains('<')) return uncommented
        return UNKNOWN_BLOCK.replace(uncommented) { match -> if (META_NAME.containsMatchIn(match.groupValues[1])) "" else match.value }
    }

    private fun transform(text: String, rule: (Tag) -> Pair<Regex, String>?): String {
        if (!text.contains('<')) return text
        var out = text
        for (tag in ALL) {
            if (spellings.getValue(tag.name).none { out.contains("<$it", ignoreCase = true) || out.contains("</$it", ignoreCase = true) }) continue
            val (regex, replacement) = rule(tag) ?: continue
            out = out.replace(regex, replacement)
        }
        return if (out == text) text else out.replace(BLANKS, "\n\n").trim()
    }

    /** 契约里固定的一条验收项：初始化时定死，之后验收和改造都按它查。 */
    val ACCEPT = "输出使用统一标签：正文包在 <content>…</content> 里，选项包在 <options>…</options> 里，其余输出也用统一标签表里的名字"

    private val CONTENT_BLOCK = Regex(open(get("content")) + "([\\s\\S]*?)(?:" + close(get("content")) + "|$)", RegexOption.IGNORE_CASE)
    private val OPTIONS_BLOCK = Regex(open(get("options")) + "([\\s\\S]*?)" + close(get("options")), RegexOption.IGNORE_CASE)
    /** 选项行前面的编号、项目符号、「选项一：」之类。 */
    private val OPTION_PREFIX = Regex("^(?:[-*+•>]\\s*|\\d{1,2}[.、)）:：]\\s*|[A-Da-d][.、)）:：]\\s*|选项\\s*[一二三四五六七八九十\\d]+\\s*[:：.、]?\\s*|<option(?:\\s[^<>]*)?>)+")

    /** 正文：有 <content> 块就取块里的（多块按顺序接起来），没有就整段去掉其他统一标签块后的文字。 */
    fun content(text: String): String {
        val found = CONTENT_BLOCK.findAll(text).map { it.groupValues[1].trim() }.filter(String::isNotEmpty).toList()
        if (found.isNotEmpty()) return found.joinToString("\n\n")
        return transform(text) { tag -> if (tag.name == "content") null else blocks.getValue(tag.name) to "" }
    }

    /** 回复自带的 <options> 块里的候选行动，一行一条；没有块返回空表。 */
    fun options(text: String): List<String> = OPTIONS_BLOCK.findAll(text)
        .flatMap { it.groupValues[1].lines() }
        .map { it.replace(Regex("</option\\s*>", RegexOption.IGNORE_CASE), "").trim().replace(OPTION_PREFIX, "").trim() }
        .filter { it.isNotEmpty() && it.length <= 120 }
        .distinct().take(6).toList()

    /** 去掉选项块：填表的回复里除了 SQL 还带候选行动，解析 SQL 前要先把它切掉，否则那几行会被当成语句。 */
    fun withoutOptions(text: String): String = blocks.getValue("options").replace(text, "")

    /** 一处改名：旧标签 [old] 改成统一标签 [name]。 */
    data class Rename(val old: String, val name: String) {
        override fun toString() = "<$old>→<$name>"
    }

    /** 文本里还在用的旧标签，按统一标签表的顺序，去重。 */
    fun renames(text: String): List<Rename> {
        if (!text.contains('<')) return emptyList()
        return aliasPatterns.filter { it.third.containsMatchIn(text) }.map { Rename(it.first, it.second) }.distinct()
    }

    private val renamePatterns = ALL.flatMap { tag -> tag.aliases.map { alias -> Regex("<(/?)${Regex.escape(alias)}(?=[\\s>/])", RegexOption.IGNORE_CASE) to tag.name } }

    /** 把旧标签换成统一标签（属性、内容都不动）；开场白改写的底稿，模型整理格式失败时也用它。 */
    fun rewrite(text: String): String {
        if (!text.contains('<')) return text
        return renamePatterns.fold(text) { out, (regex, name) -> out.replace(regex) { "<" + it.groupValues[1] + name } }
    }

    private val ANY_TAG = Regex("<[^<>]*>")
    private val SPACES = Regex("\\s+")

    /** 去掉所有标签和空白后文字一样：只动了标签和排版，剧情一个字没改。 */
    fun sameStory(before: String, after: String): Boolean =
        before.replace(ANY_TAG, "").replace(SPACES, "") == after.replace(ANY_TAG, "").replace(SPACES, "")

    /** 同 [renames]，"<game>→<content>" 这样的文字。 */
    fun aliases(text: String): List<String> = renames(text).map(Rename::toString)

    /** 说明改名的话：「把 <game> 改写为 <content>」「不要用 <choice>」「以统一标签为准」。 */
    private val EXPLAIN = Regex("旧|改写|改成|改为|换成|替换|代替|取代|不要|别用|不再|而非|而不是|兼容|都认|为准|→|->")

    /** 真正还在用的旧标签：去掉说明性的提及（同一行在讲改名，或同一行写了对应的统一标签）。格式同 [aliases]。 */
    fun leftovers(text: String): List<String> = text.lines().flatMap { line ->
        renames(line).filter { rename -> !EXPLAIN.containsMatchIn(line) && !Regex("</?${rename.name}(?=[\\s>/])", RegexOption.IGNORE_CASE).containsMatchIn(line) }
    }.distinct().map(Rename::toString)

    /**
     * 一处改名之后正则跟上了没有：拿 `<旧>样例</旧>` 和 `<新>样例</新>` 各试一次，认旧写法的正则都得也认新写法，
     * 否则返回它们的名字。开场白和旧楼层还是旧写法，所以要两种都认，不要求去掉旧的。没有正则认旧写法时返回空表。
     */
    fun regexMisses(scripts: List<CardRegex.Script>, rename: Rename): List<String> {
        val old = "<${rename.old}>\n样例\n</${rename.old}>"
        val new = "<${rename.name}>\n样例\n</${rename.name}>"
        return scripts.filter { script ->
            val regex = CardRegex.compile(script.find)?.first ?: return@filter false
            regex.containsMatchIn(old) && !regex.containsMatchIn(new)
        }.map { it.name }.distinct()
    }

    /** 所有改名一起查：「名字」只认 <旧>，不认 <新>。 */
    fun regexGaps(scripts: List<CardRegex.Script>): List<String> = aliasPatterns.flatMap { (alias, name, _) ->
        regexMisses(scripts, Rename(alias, name)).map { "「$it」只认 <$alias>，不认 <$name>" }
    }.distinct()

    /** 给工作台的标签表。 */
    fun guide(): String = buildString {
        append("【统一标签】GoRP 只认下面这套输出标签。卡、世界书、正则、阶段要求里给同类输出起的别的名字，一律改写成这里的标签：\n")
        ALL.forEach { tag ->
            append("- <").append(tag.name).append(">…</").append(tag.name).append(">　").append(tag.label).append("：").append(tag.note)
            append("；常见旧写法 ").append(tag.aliases.joinToString(" ") { "<$it>" })
            append("；GoRP 显示时").append(if (tag.shown == Shown.HIDE) "隐藏" else "去掉标签只留内容").append("（卡正则可以先把它渲染成别的样子）")
            append("，发给模型时").append(if (tag.sent) "保留" else "整块去掉").append('\n')
        }
        append("<summary> 当小总结用的也改成 <recap>（<details><summary> 折叠框里的不动）。")
        append("变量协议 <UpdateVariable>、<initvar>、<StatusPlaceHolderImpl/> 和出图块 <imgthink>、image###…### 保持原名。")
        append("吐槽、弹幕、小剧场这类不在表里的非通用块（<tucao>、<danmu>、<spinoff>…）一律不改名，相关正则也不动。\n")
        append("改了名就必须同步改正则：卡里每条认旧标签的 regex_scripts 都要改成新旧两种都认（例如 /<(content|game)>([\\s\\S]*?)<\\/\\1>/g），验收会对每处改名逐条用新写法试。")
    }
}
