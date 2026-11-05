package dev.gorp.app.chat

import dev.gorp.app.data.card.CardSetups.Person
import dev.gorp.app.data.card.CharacterCard
import kotlinx.serialization.Serializable

/**
 * 初始化时对正文预设（用户导入的 ST 预设）做的优化。存进本卡的改造结果，作为条目的开关覆盖和改写，不写回预设文件：
 * 换卡或关掉「用改造结果」就是原样。
 *
 * - 思考块统一成 `<think>`：条目里和正则里的 `<thinking>`、`<cot>` 等改名。
 * - 文风：预设自带的文风条目里留最合适的 1～3 个，只开最合适的一个，其余关闭但保留。
 * - 人称：初始化时按卡判断默认值；预设条目里的 `{{person}}` 宏换成人称，正文的常驻部分也写一句。
 * - 互斥组（吐槽、弹幕这类几选一）：只开一个，组里每个选项对应的正则跟着开关。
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
        /** 统一成 `<think>` 的旧思考标签。 */
        val THINK_TAGS = listOf("thinking", "think_process", "thought", "thoughts", "reasoning", "cot", "思考", "思维链", "内心")

        private val STYLE_WORDS = listOf("文风", "风格", "文笔", "笔触", "style", "写作风格")
        private val EXTRA_WORDS = listOf("吐槽", "弹幕", "小剧场", "评论区", "论坛", "番外", "彩蛋", "后记", "幕后")
        private val GROUP_HINTS = listOf("互斥", "选一", "二选一", "多选一", "择一")
        private val SEPARATORS = Regex("""[-—｜|/·:：】\]]""")

        /** 人称宏：预设条目里写 `{{person}}`，换成「第一人称」之类。 */
        const val PERSON_MACRO = "{{person}}"

        fun unifyThink(text: String): String {
            var out = text
            for (tag in THINK_TAGS) out = out.replace(Regex("""<(/?)\s*${Regex.escape(tag)}\s*>""", RegexOption.IGNORE_CASE), "<$1think>")
            return out
        }

        /** 正则 find 里的思考标签名也换掉（只换标签名，不动正则结构）。 */
        fun unifyThinkRegex(find: String): String {
            var out = find
            for (tag in THINK_TAGS) out = out.replace(Regex("""(<(?:\\?/)?)${Regex.escape(tag)}(?!\w)""", RegexOption.IGNORE_CASE), "$1think")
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
            val you = text.count { it == '你' } + Regex("""\{\{user}}""").findAll(text).count() / 3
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

        /** 把优化套到预设上（[person] 是卡设置选的，空就用 tune 里的）。[tune] 为 null 原样返回。 */
        fun apply(preset: Preset, tune: PresetTune?, person: Person? = null): Preset {
            val who = person ?: tune?.person
            if (tune == null && who == null) return preset
            val prompts = preset.prompts.map { item ->
                val content = (tune?.rewrites?.get(item.identifier) ?: item.content).let { text -> who?.let { text.replace(PERSON_MACRO, it.label) } ?: text }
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
                    if (option.regex.isEmpty()) add("「${group.name}」的「${option.label}」没有对应的正则")
                    val on = entryOn[option.entry] == true
                    option.regex.filter { regexOn[it] != on }.forEach { add("「${group.name}」的「${option.label}」${if (on) "开着" else "关着"}，正则「$it」却${if (on) "关着" else "开着"}") }
                }
                if (group.options.count { entryOn[it.entry] == true } != 1) add("「${group.name}」没有恰好开一个")
            }
            if (tune.styles.isNotEmpty() && tuned.prompts.count { isStyle(it) && it.enabled } > 1) add("文风开了不止一个")
        }
    }
}
