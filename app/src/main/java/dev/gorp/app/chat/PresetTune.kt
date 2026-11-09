package dev.gorp.app.chat

import dev.gorp.app.data.card.CardSetups.Person
import dev.gorp.app.data.card.CharacterCard
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/**
 * 初始化时对正文预设（用户导入的 ST 预设）做的优化。存进本卡的改造结果，作为条目的开关覆盖和改写，不写回预设文件：
 * 换卡或关掉「用改造结果」就是原样。
 *
 * - 思考块统一成 `<think>`：条目里和正则里的 `<thinking>`、`<cot>` 等改名。
 * - 文风：预设自带的文风条目里留最合适的 1～3 个，只开最合适的一个，其余关闭但保留。
 * - 人称：初始化时按卡判断默认值；预设条目里的 `{{person}}` 宏换成人称，正文的常驻部分也写一句。
 * - 互斥组（吐槽、弹幕这类几选一）：只开一个，组里每个选项对应的正则跟着开关。
 *
 * 初始化里由模型判断（[decide]），字面匹配（[derive]）只当提示给它，模型几次都没给出合格结果时才直接用。
 */
@Serializable
data class PresetTune(
    /** 条目 identifier → 开关覆盖。 */
    val entries: Map<String, Boolean> = emptyMap(),
    /** 条目 identifier → 改写后的内容。 */
    val rewrites: Map<String, String> = emptyMap(),
    /** 正则名 → 开关覆盖（含预设里原本关着的）。 */
    val regex: Map<String, Boolean> = emptyMap(),
    /** 正则名 → 改写后的 findRegex。 */
    val regexFind: Map<String, String> = emptyMap(),
    /** 留下的文风条目（identifier），第一个是开着的那个。 */
    val styles: List<String> = emptyList(),
    val groups: List<Group> = emptyList(),
    /** 初始化判断的人称；卡设置里选过的优先。 */
    val person: Person? = null,
    /** 模型另外认出来、也统一成 `<think>` 的思考标签名。 */
    val think: List<String> = emptyList(),
    /** 每项选择的理由：「文风」「人称」和各互斥组名 → 一句话。 */
    val why: Map<String, String> = emptyMap(),
) {
    /** 互斥组：[options] 里只开 [chosen] 那一个。 */
    @Serializable
    data class Group(val name: String, val options: List<Option>, val chosen: String)

    /** 组里的一个选项：条目 identifier 和它对应的正则名。 */
    @Serializable
    data class Option(val entry: String, val label: String, val regex: List<String> = emptyList())

    /** 切换互斥组 [group] 的选项，条目和正则一起联动。 */
    fun choose(group: String, entry: String): PresetTune {
        val target = groups.firstOrNull { it.name == group } ?: return this
        if (target.options.none { it.entry == entry }) return this
        val next = groups.map { if (it.name == group) it.copy(chosen = entry) else it }
        return copy(groups = next).linked()
    }

    /** 文风换成 [entry]：留下的文风里只开它一个。 */
    fun chooseStyle(entry: String): PresetTune =
        if (entry !in styles) this else copy(entries = entries + styles.associateWith { it == entry }, styles = listOf(entry) + (styles - entry))

    /** 按各组当前的选择重写条目和正则的开关。 */
    fun linked(): PresetTune {
        val entryOn = entries.toMutableMap()
        val regexOn = regex.toMutableMap()
        groups.forEach { group ->
            group.options.forEach { option ->
                val on = option.entry == group.chosen
                entryOn[option.entry] = on
                option.regex.forEach { regexOn[it] = on }
            }
        }
        return copy(entries = entryOn, regex = regexOn)
    }

    companion object {
        /** 统一成 `<think>` 的旧思考标签：常见写法加上统一标签表里 think 的别名（含 `konatan_planning~` 这类带 ~ 的）。 */
        val THINK_TAGS = (
            listOf("thinking", "think_process", "thought", "thoughts", "reasoning", "cot", "思考", "思维链", "内心") +
                Tags.ALL.first { it.name == "think" }.aliases
            ).distinctBy { it.lowercase() }

        private val STYLE_WORDS = listOf("文风", "风格", "文笔", "笔触", "style", "写作风格")
        private val EXTRA_WORDS = listOf("吐槽", "弹幕", "小剧场", "评论区", "论坛", "番外", "彩蛋", "后记", "幕后")
        private val GROUP_HINTS = listOf("互斥", "选一", "二选一", "多选一", "择一")
        private val SEPARATORS = Regex("""[-—｜|/·:：】\]]""")

        /** 人称宏：预设条目里写 `{{person}}`，换成「第一人称」之类。 */
        const val PERSON_MACRO = "{{person}}"

        /** 不知道人称时 `{{person}}` 换成这个：宏原文不能留在提示词里，模型会把它照抄进正文。 */
        const val PERSON_UNKNOWN = "开场白所用的人称"

        /** 文本里的 `{{person}}` 换成人称（「第一人称」之类）。 */
        fun withPerson(text: String, who: Person?): String = text.replace(PERSON_MACRO, who?.label ?: PERSON_UNKNOWN)

        fun unifyThink(text: String, extra: List<String> = emptyList()): String {
            var out = text
            for (tag in THINK_TAGS + extra) out = out.replace(Regex("""<(/?)\s*${Regex.escape(tag)}\s*>""", RegexOption.IGNORE_CASE), "<$1think>")
            if (out == text) return text
            // 外层已经包了 <think>、里面还套着旧标签的，改名后会叠成两层：并成一层。
            return flattenThink(out)
        }

        private val THINK_TAG = Regex("""<(/?)think>""", RegexOption.IGNORE_CASE)

        /**
         * 套在另一对 `<think>…</think>` 里面的整对去掉标签、留下内文。开闭按栈配对，所以外层和内层之间隔着说明文字
         * （「思考需用 … 包裹」⏎ `<think>步骤…</think>` ⏎ `</think>`）也能并；中间只有空白的空对（「用<think></think>包裹」这种提及）
         * 不动；配不上对的标签原样留着，交给 [thinkUnbalanced] 报。
         */
        fun flattenThink(text: String): String {
            val tags = THINK_TAG.findAll(text).toList()
            val stack = ArrayDeque<Int>()
            val pairs = mutableListOf<Pair<Int, Int>>()
            tags.forEachIndexed { index, tag ->
                if (tag.groupValues[1].isEmpty()) stack.addLast(index) else stack.removeLastOrNull()?.let { pairs += it to index }
            }
            fun empty(pair: Pair<Int, Int>) = text.substring(tags[pair.first].range.last + 1, tags[pair.second].range.first).isBlank()
            val real = pairs.filterNot(::empty)
            fun gap(from: Int, to: Int) = text.substring(tags[from].range.last + 1, tags[to].range.first)
            // 去掉的开标签紧跟在另一个开标签后面（闭标签紧挨着下一个闭标签）时，中间的空白一起去掉。
            fun open(index: Int) = tags[index].range.let { range ->
                if (index > 0 && tags[index - 1].groupValues[1].isEmpty() && gap(index - 1, index).isBlank()) tags[index - 1].range.last + 1..range.last else range
            }
            fun close(index: Int) = tags[index].range.let { range ->
                if (index < tags.lastIndex && tags[index + 1].groupValues[1].isNotEmpty() && gap(index, index + 1).isBlank()) range.first until tags[index + 1].range.first else range
            }
            val drop = real.filter { inner -> real.any { outer -> outer.first < inner.first && inner.second < outer.second } }
                .flatMap { listOf(open(it.first), close(it.second)) }.sortedBy { it.first }
            if (drop.isEmpty()) return text
            return buildString {
                var at = 0
                drop.forEach { range -> append(text, at, range.first); at = range.last + 1 }
                append(text, at, text.length)
            }
        }

        /**
         * 启用条目按注入顺序拼起来后，`<think>` 结构坏掉的条目名：多出闭标签（正文会漏进思考块），或两层同时开着（并层没并干净）。
         * 不逐条数：预设常把开标签写在「思维链开始」那条、闭合交给别处，末尾留一个没闭合的开标签正是预填充起点，逐条数会把这种写法全判成错。
         */
        fun thinkUnbalanced(tuned: Preset): List<String> {
            var depth = 0
            val bad = LinkedHashSet<String>()
            tuned.prompts.filter { it.enabled && !it.marker }.forEach { item ->
                val name = item.name.ifBlank { item.identifier }
                val base = depth
                var broke = false
                THINK_TAG.findAll(item.content).forEach { tag ->
                    depth += if (tag.groupValues[1].isEmpty()) 1 else -1
                    // 多出闭标签，或本条里又开了一层（并层没并干净）：算这条的错，深度收回本条入口的样子，别传染给后面的条目。
                    if (depth < 0 || depth > base + 1) broke = true
                }
                if (broke) { bad += name; depth = base }
            }
            return bad.toList()
        }

        /** 正则 find 里的思考标签名也换掉（只换标签名，不动正则结构）。 */
        fun unifyThinkRegex(find: String, extra: List<String> = emptyList()): String {
            var out = find
            for (tag in THINK_TAGS + extra) out = out.replace(Regex("""(<(?:\\?/)?)${Regex.escape(tag)}(?!\w)""", RegexOption.IGNORE_CASE), "$1think")
            return out
        }

        fun isStyle(item: Preset.Item) = !item.marker && STYLE_WORDS.any { item.name.contains(it, ignoreCase = true) }

        /** 正文常驻部分里的人称一句。 */
        fun personNote(person: Person?): String? = person?.let { "【人称】正文用${it.label}叙述（主角称「${if (it == Person.THIRD) "名字或他/她" else it.word}」）。" }

        /** 按开场白判断人称：去掉对白后数「我」和「你」，多的那个占绝对多数才算，其余第三人称。 */
        fun detectPerson(card: CharacterCard): Person {
            val text = (card.firstMes.ifBlank { card.description })
                .replace(Regex("""「[^」]*」|“[^”]*”|"[^"]*"|『[^』]*』"""), "")
            val me = text.count { it == '我' }
            val you = text.count { it == '你' } + Regex("""\{\{user\}\}""").findAll(text).count() / 3
            return when {
                you >= 3 && you >= me * 2 -> Person.SECOND
                me >= 3 && me >= you * 2 -> Person.FIRST
                else -> Person.THIRD
            }
        }

        /** 文风条目和卡的贴合度：名字和内容里的二元字串在卡的设定里出现了几个。 */
        fun styleScore(item: Preset.Item, card: CharacterCard): Int {
            val corpus = listOf(card.description, card.personality, card.scenario, card.tags.joinToString(" ")).joinToString("\n")
            val words = (item.name + item.content.take(400)).windowed(2).filter { w -> w.all { it.isLetter() } }.toSet()
            return words.count { it in corpus }
        }

        /**
         * 预设里像是给别的卡写的条目：开着的条目（名字和内容，已套上改写）里有本卡设定里找不到的专有人名。
         * 程序只认两种写法，宁漏不错：「{{user}} 不是/并非 X」，和「X 的备忘/日记/手账/笔记/心声/独白」（多半配着 `<xxx_memo>` 这类专属标签）。
         * 返回条目 id → 认出的名字。
         */
        fun foreign(preset: Preset, card: CharacterCard): Map<String, List<String>> {
            val corpus = corpus(card)
            return preset.prompts.filter { it.enabled && !it.marker && it.content.isNotBlank() }.mapNotNull { item ->
                val text = item.name + "\n" + item.content
                val names = (NOT_USER.findAll(text) + OWNED.findAll(text)).map { it.groupValues[1] }
                    .mapNotNull { name -> name.takeIf { it !in GENERIC_PEOPLE && name.windowed(2).none { w -> w in GENERIC_PEOPLE } } }
                    .filter { name -> name.length >= 2 && (2..name.length).none { name.takeLast(it) in corpus } }
                    .map { it.takeLast(3) }.distinct().toList()
                names.takeIf { it.isNotEmpty() }?.let { item.identifier to it }
            }.toMap()
        }

        /** 本卡所有设定文字（名字、描述、开场白、示例、世界书），找专有名用。 */
        private fun corpus(card: CharacterCard): String = (
            listOf(card.name, card.description, card.personality, card.scenario, card.firstMes, card.mesExample, card.systemPrompt, card.postHistoryInstructions, card.creatorNotes) +
                card.tags + card.alternateGreetings + card.openings.map { it.text } +
                card.book?.entries.orEmpty().flatMap { listOf(it.comment, it.content) + it.keys + it.secondaryKeys }
            ).joinToString("\n")

        private val NOT_USER = Regex("""\{\{user\}\}\s*(?:不是|并非|而非|不等于)\s*[「『“"]?([\u4e00-\u9fff]{2,5})""")
        private val OWNED = Regex("""([\u4e00-\u9fff]{2,4})的(?:备忘|日记|手账|笔记|心声|独白)""")

        /** 「X 的备忘」里不算专有名的泛称。 */
        private val GENERIC_PEOPLE = setOf("主角", "角色", "玩家", "用户", "作者", "旁白", "叙述", "叙事", "内心", "自己", "人物", "对方", "女主", "男主", "配角", "我们", "你们", "他们", "她们", "大家", "今天", "当前", "本轮", "每轮")

        /** 找互斥组：同一前缀下两条以上、前缀带「互斥」之类字样；或者名字里是吐槽、弹幕这类附加内容的两条以上。 */
        fun groups(preset: Preset): List<Pair<String, List<Preset.Item>>> {
            val items = preset.prompts.filter { !it.marker && it.content.isNotBlank() && !isStyle(it) }
            val byPrefix = items.mapNotNull { item ->
                val cut = SEPARATORS.find(item.name)?.range?.first?.takeIf { it > 0 } ?: return@mapNotNull null
                item.name.substring(0, cut).trim('【', '[', ' ') to item
            }.groupBy({ it.first }, { it.second })
                .filter { (prefix, list) -> list.size >= 2 && (GROUP_HINTS.any { it in prefix } || list.all { item -> EXTRA_WORDS.any { it in item.name } }) }
            val taken = byPrefix.values.flatten().toSet()
            val extras = items.filter { it !in taken && EXTRA_WORDS.any { word -> word in it.name } }
            return byPrefix.toList() + listOfNotNull(extras.takeIf { it.size >= 2 }?.let { "附加内容" to it })
        }

        /** 选项的区分词：名字去掉组前缀后的部分。 */
        private fun label(item: Preset.Item, group: String) = item.name.removePrefix(group).trim('【', '】', '[', ']', ' ', '-', '—', '｜', '|', '/', '·', ':', '：').ifBlank { item.name }

        /** 一个选项对应的正则：正则名里有它的区分词，或 find 里有它内容里用到的标签。 */
        fun regexFor(item: Preset.Item, label: String, scripts: List<CardRegex.Script>): List<String> {
            val tags = Regex("""<([A-Za-z_][\w-]*)""").findAll(item.content).map { it.groupValues[1].lowercase() }.filter { it !in COMMON_TAGS }.toSet()
            val words = listOf(label) + EXTRA_WORDS.filter { it in item.name }
            return scripts.filter { script ->
                words.any { it.isNotBlank() && it in script.name } || tags.any { tag -> script.find.contains(tag, ignoreCase = true) }
            }.map { it.name }.distinct()
        }

        private val COMMON_TAGS = setOf("think", "content", "plan", "options", "status", "recap", "disclaimer", "br", "p", "div", "span", "user", "char")

        /** 初始化时算出这张卡的优化结果。预设里没有可优化的就给 null（旧 profile 也是 null，一切照旧）。 */
        fun derive(preset: Preset, card: CharacterCard): PresetTune? {
            val rewrites = preset.prompts.filter { !it.marker }.mapNotNull { item ->
                unifyThink(item.content).takeIf { it != item.content }?.let { item.identifier to it }
            }.toMap()
            val regexFind = preset.scripts.mapNotNull { script -> unifyThinkRegex(script.find).takeIf { it != script.find }?.let { script.name to it } }.toMap()
            val entries = mutableMapOf<String, Boolean>()
            val styles = preset.prompts.filter(::isStyle).sortedByDescending { styleScore(it, card) }
            val kept = styles.take(3)
            styles.forEachIndexed { index, item -> entries[item.identifier] = index == 0 }
            val groups = groups(preset).map { (name, list) ->
                val options = list.map { item -> label(item, name).let { Option(item.identifier, it, regexFor(item, it, preset.scripts)) } }
                Group(name, options, list.firstOrNull { it.enabled }?.identifier ?: list.first().identifier)
            }
            val tune = PresetTune(entries, rewrites, emptyMap(), regexFind, kept.map { it.identifier }, groups, detectPerson(card)).linked()
            return tune.takeIf { it.rewrites.isNotEmpty() || it.regexFind.isNotEmpty() || it.styles.isNotEmpty() || it.groups.isNotEmpty() || it.person != null }
        }

        /**
         * 按模型的判断定优化结果（JSON 见 Workbench.tuneTask）。逐项校验：条目 id 要在预设里，文风 1～3 个且默认开的在其中，
         * 每个互斥组至少两个选项、默认开的在组里，一个条目只进一组；套上之后每组恰好开一个、正则跟着开关。不合格就抛错交回模型。
         * 选项对应的正则沿用字面匹配（[heuristic]）认出来的，新组按 [regexFor] 找。
         */
        fun decide(element: JsonElement, preset: Preset, heuristic: PresetTune?, foreign: Map<String, List<String>> = emptyMap()): PresetTune {
            val obj = element as? JsonObject ?: throw IllegalArgumentException("应是 JSON 对象")
            val items = preset.prompts.filter { !it.marker }.associateBy { it.identifier }
            val errors = mutableListOf<String>()
            fun text(key: String, from: JsonObject = obj) = (from[key] as? JsonPrimitive)?.contentOrNull?.trim().orEmpty()
            fun ids(key: String, from: JsonObject = obj) = (from[key] as? JsonArray).orEmpty().mapNotNull { (it as? JsonPrimitive)?.contentOrNull?.trim() }.distinct()
            fun known(id: String, where: String) = (id in items).also { if (!it) errors += "$where 里的「$id」不是预设条目的 id" }

            val styles = ids("styles").filter { known(it, "styles") }
            val style = text("style").ifBlank { styles.firstOrNull().orEmpty() }
            val styleItems = preset.prompts.filter(::isStyle).map { it.identifier }
            if (styleItems.isNotEmpty() || styles.isNotEmpty()) {
                if (styles.size !in 1..3) errors += "styles 要 1～3 个，现在 ${styles.size} 个"
                if (style !in styles) errors += "style「$style」要是 styles 里的一个"
            }

            val why = mutableMapOf<String, String>()
            text("styleWhy").takeIf(String::isNotEmpty)?.let { why["文风"] = it }
            text("personWhy").takeIf(String::isNotEmpty)?.let { why["人称"] = it }
            val taken = mutableSetOf<String>()
            val old = heuristic?.groups.orEmpty().flatMap { it.options }.associateBy { it.entry }
            val groups = (obj["groups"] as? JsonArray).orEmpty().mapNotNull { raw ->
                val group = raw as? JsonObject ?: run { errors += "groups 每项应是对象"; return@mapNotNull null }
                val name = text("name", group).ifBlank { errors += "互斥组要有 name"; return@mapNotNull null }
                val options = ids("options", group).filter { known(it, "「$name」的 options") }
                val chosen = text("chosen", group)
                if (options.size < 2) errors += "「$name」至少要两个选项"
                if (chosen !in options) errors += "「$name」的 chosen「$chosen」要是它的选项之一"
                options.filter { it in styles }.forEach { errors += "「${items[it]?.name}」是文风，不能同时进互斥组「$name」" }
                options.filter { !taken.add(it) }.forEach { errors += "「${items[it]?.name}」同时在两个互斥组里" }
                text("why", group).takeIf(String::isNotEmpty)?.let { why[name] = it }
                Group(name, options.map { id -> old[id] ?: items.getValue(id).let { item -> label(item, name).let { Option(id, it, regexFor(item, it, preset.scripts)) } } }, chosen)
            }

            val said = text("person")
            val person = Person.entries.firstOrNull { said == it.label || said.equals(it.name, ignoreCase = true) || (said.isNotEmpty() && it.label.startsWith(said)) }
            if (person == null) errors += "person 要写「第一人称」「第二人称」「第三人称」之一"
            val think = ids("think").map { it.trim('<', '>', '/', ' ') }.filter { it.isNotEmpty() && !it.equals("think", ignoreCase = true) && it !in THINK_TAGS }
            think.filterNot { TAG_NAME.matches(it) }.forEach { errors += "think 里的「$it」不是标签名" }
            // 别的卡专属的条目：模型列的 off，加上程序认出来、模型没在 keep 里说留的（[foreign]）。文风和互斥组的选项归它们自己管。
            val inGroups = groups.flatMap { group -> group.options.map { it.entry } }.toSet()
            val keep = ids("keep").toSet()
            val off = (ids("off").filter { known(it, "off") } + foreign.keys.filter { it in items && it !in keep }).distinct()
            off.filter { it in styles || it in inGroups }.forEach { errors += "「${items[it]?.name}」是文风或互斥组的选项，要关就别选它，不用放进 off" }
            text("offWhy").takeIf(String::isNotEmpty)?.let { why[FOREIGN] = it }
            if (errors.isNotEmpty()) throw IllegalArgumentException(errors.joinToString("；"))

            val rewrites = preset.prompts.filter { !it.marker }.mapNotNull { item ->
                unifyThink(item.content, think).takeIf { it != item.content }?.let { item.identifier to it }
            }.toMap()
            val regexFind = preset.scripts.mapNotNull { script -> unifyThinkRegex(script.find, think).takeIf { it != script.find }?.let { script.name to it } }.toMap()
            // 字面匹配认成文风、模型没选的，一并关掉：文风只开一个。
            val entries = (styleItems + styles).distinct().associateWith { it == style } + off.associateWith { false }
            val tune = PresetTune(entries, rewrites, emptyMap(), regexFind, listOf(style).filter { it in styles } + (styles - style), groups, person, think, why).linked()
            val broken = problems(tune, preset).filterNot { it.endsWith(NO_REGEX) }
            if (broken.isNotEmpty()) throw IllegalArgumentException("套上之后：" + broken.joinToString("；"))
            return tune
        }

        /** 回修改预设调整的结果：[tune] 是套上能用的几项之后的，[changes] 采纳了什么，[rejected] 项名 → 为什么没采纳。 */
        data class Revision(val tune: PresetTune, val changes: List<String>, val rejected: List<Pair<String, String>>)

        /**
         * 回修里改预设调整（JSON 见 Workbench.fixTask 的 tune 字段）：`style` 换文风，`groups` 组名 → 要开的条目（空字符串是整组摘掉），`person` 改人称，
         * `think` 追加要统一成 `<think>` 的旧标签名，`why` 补理由。逐项套用、逐项校验：条目要在预设里、组和选项要存在，
         * 套上后不能多出问题（每组恰好开一个、正则跟着开关、文风只开一个），不过的只丢那一项。[tune] 为 null 时从空的调整开始。
         */
        fun revise(tune: PresetTune?, patch: JsonObject, preset: Preset): Revision {
            var current = tune ?: PresetTune()
            val changes = mutableListOf<String>()
            val rejected = mutableListOf<Pair<String, String>>()
            val items = preset.prompts.filter { !it.marker }.associateBy { it.identifier }
            fun count(t: PresetTune) = problems(t, preset).count { !it.endsWith(NO_REGEX) }
            fun take(name: String, next: PresetTune, change: String) {
                if (count(next) > count(current)) rejected += name to ("套上之后：" + (problems(next, preset) - problems(current, preset).toSet()).joinToString("；"))
                else { current = next; changes += change }
            }
            fun text(element: JsonElement?) = (element as? JsonPrimitive)?.contentOrNull?.trim().orEmpty()

            patch["style"]?.let { raw ->
                val id = text(raw)
                val item = items[id]
                when {
                    item == null -> rejected += "文风" to "「$id」不是预设条目的 id"
                    id !in current.styles && !isStyle(item) -> rejected += "文风" to "「${item.name}」不是文风条目"
                    current.groups.any { group -> group.options.any { it.entry == id } } -> rejected += "文风" to "「${item.name}」在互斥组里，不能当文风"
                    else -> {
                        // 新选的文风放到留下的里面（最多 3 个），预设里其余文风全关。
                        val styles = (listOf(id) + (current.styles - id)).take(3)
                        val off = preset.prompts.filter(::isStyle).map { it.identifier } + current.styles
                        val next = current.copy(entries = current.entries + off.associateWith { false } + (id to true), styles = styles)
                        take("文风", next, "文风换成「${item.name}」")
                    }
                }
            }
            (patch["groups"] as? JsonObject)?.forEach { (name, raw) ->
                val id = text(raw)
                val group = current.groups.firstOrNull { it.name == name }
                when {
                    group == null -> rejected += "互斥组「$name」" to "没有这个组，有：${current.groups.joinToString("、") { it.name }.ifEmpty { "（无）" }}"
                    // 空串或 null：整组摘掉，不再当互斥组（各条目和正则的开关停在现在的样子，程序不再联动）。
                    id.isEmpty() || id == "null" -> take("互斥组「$name」", current.copy(groups = current.groups - group), "互斥组「$name」摘掉，不再联动")
                    group.options.none { it.entry == id } -> rejected += "互斥组「$name」" to "「$id」不是这个组的选项，选项：${group.options.joinToString("、") { it.entry }}；要整组摘掉就给空字符串"
                    else -> take("互斥组「$name」", current.choose(name, id), "互斥组「$name」开「${items[id]?.name ?: id}」")
                }
            }
            patch["person"]?.let { raw ->
                val said = text(raw)
                val person = Person.entries.firstOrNull { said == it.label || said.equals(it.name, ignoreCase = true) || (said.isNotEmpty() && it.label.startsWith(said)) }
                if (person == null) rejected += "人称" to "person 要写「第一人称」「第二人称」「第三人称」之一"
                else { current = current.copy(person = person); changes += "人称改成${person.label}" }
            }
            (patch["think"] as? JsonArray)?.let { raw ->
                val tags = raw.map { text(it).trim('<', '>', '/', ' ') }.filter { it.isNotEmpty() && !it.equals("think", ignoreCase = true) && it !in THINK_TAGS }
                val bad = tags.filterNot { TAG_NAME.matches(it) }
                if (bad.isNotEmpty()) rejected += "思考块" to "「${bad.joinToString("、")}」不是标签名"
                val added = (tags - bad.toSet()).filter { it !in current.think }
                if (added.isNotEmpty()) {
                    val think = current.think + added
                    // 改写从预设原文重算：思考标签之外的改写只有这一种来源。
                    val rewrites = preset.prompts.filter { !it.marker }.mapNotNull { item ->
                        unifyThink(item.content, think).takeIf { it != item.content }?.let { item.identifier to it }
                    }.toMap()
                    val regexFind = preset.scripts.mapNotNull { script -> unifyThinkRegex(script.find, think).takeIf { it != script.find }?.let { script.name to it } }.toMap()
                    current = current.copy(think = think, rewrites = rewrites, regexFind = regexFind)
                    changes += "思考块另外统一：" + added.joinToString("、") { "<$it>" }
                }
            }
            (patch["why"] as? JsonObject)?.let { raw ->
                val why = raw.mapNotNull { (key, value) -> text(value).takeIf(String::isNotEmpty)?.let { key to it } }.toMap()
                if (why.isNotEmpty()) current = current.copy(why = current.why + why)
            }
            return Revision(current, changes, rejected)
        }

        /** 回修时给模型看的可选项：文风候选和各互斥组的选项，都带 id。 */
        fun options(tune: PresetTune?, preset: Preset): String = buildString {
            val names = preset.prompts.associate { it.identifier to it.name }
            val styles = (tune?.styles.orEmpty() + preset.prompts.filter(::isStyle).map { it.identifier }).distinct()
            if (styles.isNotEmpty()) append("文风候选：").append(styles.joinToString("、") { "$it「${names[it] ?: it}」" }).append('\n')
            tune?.groups?.forEach { group ->
                append("互斥组「${group.name}」选项：").append(group.options.joinToString("、") { "${it.entry}「${names[it.entry] ?: it.label}」" }).append("（给空字符串是整组摘掉）\n")
            }
        }

        private const val NO_REGEX = "没有对应的正则"

        /** [why] 里关掉别的卡专属条目的理由。 */
        const val FOREIGN = "别的卡"
        /** 标签名：字母或下划线开头；预设里常见 `konatan_planning~` 这种带 ~ 的，也认。 */
        private val TAG_NAME = Regex("""[\p{L}_][\p{L}\p{N}_~-]*""")

        /** 套上优化之后，启用的条目里还留着的旧思考标签（含模型另认的 [extra]）。 */
        fun thinkLeftovers(tuned: Preset, extra: List<String> = emptyList()): List<String> {
            val text = tuned.prompts.filter { it.enabled && !it.marker }.joinToString("\n") { it.content }
            return (THINK_TAGS + extra).filter { tag -> Regex("""</?\s*${Regex.escape(tag)}\s*>""", RegexOption.IGNORE_CASE).containsMatchIn(text) }.map { "<$it>" }
        }

        /** 把优化套到预设上（[person] 是卡设置选的，空就用 tune 里的）。[tune] 为 null 原样返回。 */
        fun apply(preset: Preset, tune: PresetTune?, person: Person? = null): Preset {
            val who = person ?: tune?.person
            if (tune == null && who == null) return preset
            val prompts = preset.prompts.map { item ->
                val content = (tune?.rewrites?.get(item.identifier) ?: item.content).let { text -> who?.let { withPerson(text, it) } ?: text }
                item.copy(content = content, enabled = tune?.entries?.get(item.identifier) ?: item.enabled)
            }
            val scripts = preset.scripts.map { script ->
                script.copy(find = tune?.regexFind?.get(script.name) ?: script.find, enabled = tune?.regex?.get(script.name) ?: script.enabled)
            }
            return preset.copy(prompts = prompts, scripts = scripts, regex = scripts.filter { it.enabled })
        }

        /** 验收：每个互斥组的每个选项都有对应的正则，且正则开关和选项开关一致。返回没过的说明，全过给空表。 */
        fun problems(tune: PresetTune, preset: Preset): List<String> = buildList {
            val tuned = apply(preset, tune)
            val entryOn = tuned.prompts.associate { it.identifier to it.enabled }
            val regexOn = tuned.scripts.associate { it.name to it.enabled }
            tune.groups.forEach { group ->
                group.options.forEach { option ->
                    if (option.regex.isEmpty()) add("「${group.name}」的「${option.label}」$NO_REGEX")
                    val on = entryOn[option.entry] == true
                    option.regex.filter { regexOn[it] != on }.forEach { add("「${group.name}」的「${option.label}」${if (on) "开着" else "关着"}，正则「$it」却${if (on) "关着" else "开着"}") }
                }
                if (group.options.count { entryOn[it.entry] == true } != 1) add("「${group.name}」没有恰好开一个")
            }
            if (tune.styles.isNotEmpty() && tuned.prompts.count { isStyle(it) && it.enabled } > 1) add("文风开了不止一个")
        }
    }
}
