package dev.gorp.app.chat

import dev.gorp.app.chat.Agent.Companion.optString
import dev.gorp.app.chat.Agent.Companion.string
import dev.gorp.app.chat.Agent.Companion.tool
import dev.gorp.app.chat.Workbench.Companion.CONTENT_OPEN
import dev.gorp.app.chat.Workbench.Companion.parseJson
import dev.gorp.app.chat.Workbench.Dropped
import dev.gorp.app.chat.Workbench.Fix
import dev.gorp.app.chat.Workbench.FixTry
import dev.gorp.app.chat.Workbench.Guidance
import dev.gorp.app.chat.Workbench.Issues
import dev.gorp.app.chat.Workbench.Rejected
import dev.gorp.app.chat.Workbench.Run
import dev.gorp.app.chat.Workbench.SheetPlan
import dev.gorp.app.chat.Workbench.Step
import dev.gorp.app.data.card.CardSetups
import dev.gorp.app.data.card.CardProfiles.Check
import dev.gorp.app.data.card.CardProfiles.Contract
import dev.gorp.app.data.card.CharacterCard
import dev.gorp.app.data.llm.ModelConfig
import dev.gorp.app.data.memory.Sheet
import dev.gorp.app.data.memory.TableSql
import dev.gorp.app.data.web.Web
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import java.io.IOException

/**
 * 初始化的流水线（不含保存）：盘点 → 读卡分析 → 记录表与阶段要求 → 世界书 → 正则、预设调整与开场白 → 验收修正。
 * 模型步骤只有 5 个。程序能查的规则都放进产出那一步的校验里，不过就把错误交回同一个 agent 当场改；验收只剩要判断的，
 * 判不过要给出处，回修是逐项调工具改、每次调用当场校验。
 * 不碰安卓和文件：落盘、进度、计量都走 [Hooks]，单测能用假模型从头跑到尾。
 */
class InitFlow(
    private val agent: Agent,
    private val config: ModelConfig,
    /** 工作台系统提示（带工作台预设和用户要求）。 */
    private val system: String,
    private val card: CharacterCard,
    private val preset: Preset?,
    /** 用户选用的记录表模板（没有就是空）。 */
    private val template: List<Sheet>,
    /** [Workbench.material] 切好的卡材料。 */
    private val parts: List<String>,
    /** null 表示不联网。 */
    private val web: Web?,
    private val hooks: Hooks = Hooks(),
    /** 合并后的世界书里各本书的条目数，目录标「书：…」用。 */
    private val spans: List<Pair<String, Int>> = emptyList(),
    /** 检定开关：用户没选过就按卡和预设定下来。 */
    private val checksOn: () -> Boolean = { false },
) {
    /** 流水线和外面的接口：落盘、切步骤、工具调用的进度、本步到目前的输入用量（给预算）、警告日志。 */
    class Hooks(
        val save: suspend (Run) -> Unit = {},
        val step: suspend (Step) -> Unit = {},
        val action: (Step, String, Run) -> Unit = { _, _, _ -> },
        val input: (Step) -> Int = { 0 },
        val warn: (String) -> Unit = {},
    )

    private var run = Run("")
    private lateinit var kit: WorkbenchTools
    private lateinit var shared: List<Agent.Tool>
    private var prefix = system

    private suspend fun save() = hooks.save(run)

    private suspend fun <T> work(
        step: Step, task: String, tools: List<Agent.Tool> = shared, base: String = prefix,
        maxCalls: Int = Agent.MAX_CALLS, budget: Int? = Workbench.STEP_BUDGET[step], parse: (String) -> T,
    ): T {
        hooks.step(step)
        // 这一次调用的输入用量到了预算就不再给工具，让它凭已有资料作答。
        val before = hooks.input(step)
        val result = agent.run(
            config, base, task, tools,
            onCall = { action ->
                run = run.copy(log = run.log + (step.name to (run.log[step.name].orEmpty() + action).takeLast(Workbench.LOG_LIMIT)))
                hooks.action(step, action, run)
            },
            maxCalls = maxCalls,
            stop = { budget != null && hooks.input(step) - before >= budget },
            onText = Workbench.KEEP_STREAMING,
            onRetry = { reason -> run = run.copy(issues = run.issues + (step.name to (run.issues[step.name] ?: Issues()).retry(reason))) },
            parse = parse,
        )
        run = run.copy(readEntries = run.readEntries + kit.readEntries)
        return result
    }

    /**
     * 产出步骤：校验几次都不过就记下这步失败、用原样接着跑（验收里列成未过项，回修能补）。[keys] 是这一步里还没成的几块
     * （同一步产出几样东西时，过了校验的那几样照常采纳，只把没成的记成失败）。网络 / 接口错误不算失败：照常抛出，「继续」时从这步重跑。
     */
    private suspend fun <T> attempt(step: Step, keys: () -> List<String> = { listOf(step.name) }, block: suspend () -> T): T? = try {
        block()
    } catch (e: CancellationException) {
        throw e
    } catch (e: IOException) {
        throw e
    } catch (e: Exception) {
        val message = e.message ?: e.javaClass.simpleName
        hooks.warn("工作台：${step.label}没成：$message")
        run = run.copy(errors = run.errors + keys().associateWith { message }, issues = run.issues + (step.name to (run.issues[step.name] ?: Issues()).error(message)))
        null
    }

    /** 从 [start] 接着跑到验收修正做完，返回要保存的进度。每步做完都落盘。 */
    suspend fun execute(start: Run): Run {
        run = start
        if (run.inventory == null) {
            hooks.step(Step.INVENTORY)
            run = run.copy(inventory = Workbench.inventory(card, preset))
            save()
        }
        val inventory = run.inventory!!
        kit = WorkbenchTools(card, parts, web, { run.regex }, { run.book }, run.readEntries, openingDraft = { run.openings })
        // 后面各步共用同一个前缀：工具全集 + 系统提示（带材料目录），提示词缓存跨步骤也能命中。工具都是只读的测试工具，多给无害。
        shared = kit.readCard + kit.webTools + listOf(kit.testRegex, kit.renderOpening, kit.checkDisplay, kit.checkSheet, kit.testBook)
        val sharedSystem = system + "\n\n【卡材料目录】（${Workbench.TRUST_NOTES}）\n" + kit.toc()
        val entries = card.book?.entries.orEmpty()

        // 1. 读卡分析：读卡和结构分析一次做完，同时定目标、红线和额外验收项。放得进上下文就一次全给，放不下给目录和必读全文。
        if (run.analysis == null || run.contract == null) {
            val whole = Workbench.fits(parts, config)
            val fixed = fixedAccept(card, preset, template)
            val task = if (whole) readTask(card, inventory, template, fixed, material = parts.joinToString("\n\n"))
            else readTask(card, inventory, template, fixed, catalog = Workbench.catalog(card, preset, parts, spans), given = Workbench.given(card, parts).joinToString("\n\n") { parts[it] })
            val result = work(Step.READ, task, kit.readCard + kit.webTools, system, maxCalls = Workbench.READ_CALLS) { reply -> read(reply, fixed) }
            val givenEntries = entries.indices.filter { entries[it].constant && entries[it].enabled }
            run = run.copy(
                total = 1, notes = emptyList(), readMode = if (whole) Workbench.READ_WHOLE else Workbench.READ_INDEX,
                readEntries = if (whole) entries.indices.toSet() else run.readEntries + givenEntries,
                analysis = result.analysis, contract = result.contract, dropped = result.dropped, words = result.words,
            )
            save()
        }
        val contract = run.contract!!
        // 结构分析和契约并进前缀：后面每步的系统提示一字不差，提示词缓存才能命中。
        prefix = sharedSystem + "\n\n【结构分析】\n" + run.analysis!! + "\n\n" + Workbench.describe(contract)

        // 2. 记录表与阶段要求：同一个 agent、同一份上下文一次交出，填表那段直接对着刚定的表写。
        if (!run.sheetsDone || run.guidance == null) {
            val checks = checksOn()
            var sheetsOk: Pair<List<SheetPlan>, List<Sheet>>? = null
            var guideOk: Guidance? = null
            val result = attempt(Step.SHEETS, { listOfNotNull(Step.SHEETS.name.takeIf { sheetsOk == null }, GUIDE_PART.takeIf { guideOk == null }) }) {
                work(Step.SHEETS, sheetsGuideTask(card, preset, template, checks)) { reply ->
                    sheetsAndGuide(parseJson(reply), template, { sheetsOk = it }, { guideOk = it })
                }
            }
            val design = result?.first ?: sheetsOk
            run = run.copy(sheetPlan = design?.first, sheetDraft = emptyMap(), sheets = design?.second, sheetsDone = true, guidance = result?.second ?: guideOk ?: Guidance())
            save()
        }

        // 3. 世界书：改动当场查读没读过、有没有旧标签、有没有条目读已经没人维护的变量。
        if (!run.bookDone) {
            hooks.step(Step.BOOK)
            val book = if (entries.isEmpty()) null else attempt(Step.BOOK) {
                work(Step.BOOK, Workbench.bookTask(card, run.sheets, entries)) { reply ->
                    BookEdits.parse(parseJson(reply), entries).also { edits ->
                        val problems = bookProblems(card, edits, if (run.readMode == Workbench.READ_INDEX) run.readEntries + kit.readEntries else null)
                        if (problems.isNotEmpty()) throw IllegalArgumentException(problems.joinToString("；"))
                    }
                }
            }
            run = run.copy(book = book, bookDone = true)
            save()
        }

        // 4. 正则、预设调整与开场白：一个 agent 一次交出，三块各自校验，过了的照常采纳。
        if (!run.regexDone || !run.openingsDone) {
            hooks.step(Step.REGEX)
            val original = card.extensions["regex_scripts"] as? JsonArray
            val drafts = Workbench.openingDrafts(card)
            val needOpenings = drafts.isNotEmpty() && !drafts.values.all { CONTENT_OPEN.containsMatchIn(it) }
            if (run.regexDone) {
                // 旧进度：正则做完了，开场白还没改写。只补开场白。
                val openings = if (!needOpenings) drafts.ifEmpty { null } else attempt(Step.REGEX, { listOf(OPENING_PART) }) {
                    work(Step.REGEX, Workbench.openingTask(card, run.guidance?.write.orEmpty(), drafts)) { reply ->
                        val errors = mutableListOf<String>()
                        finishOpenings(parseJson(reply) as? JsonObject, drafts, errors).also { if (errors.isNotEmpty()) throw IllegalArgumentException(errors.joinToString("；")) }
                    }
                } ?: drafts.ifEmpty { null }
                run = run.copy(openings = openings, openingsDone = true)
            } else {
                val needRegex = !original.isNullOrEmpty()
                val heuristic = preset?.let { PresetTune.derive(it, card) }
                if (!needRegex && preset == null && !needOpenings) {
                    run = run.copy(regex = null, tune = null, regexDone = true, openings = drafts.ifEmpty { null }, openingsDone = true)
                } else {
                    val ok = Salvage()
                    val renames = Tags.renames(parts.joinToString("\n"))
                    val missing = {
                        listOfNotNull(
                            Step.REGEX.name.takeIf { needRegex && ok.regex == null }, TUNE_STEP.takeIf { preset != null && ok.tune == null },
                            OPENING_PART.takeIf { needOpenings && ok.openings == null },
                        )
                    }
                    val result = attempt(Step.REGEX, missing) {
                        work(Step.REGEX, finishTask(card, original, renames, preset, heuristic, run.guidance?.write.orEmpty(), drafts.takeIf { needOpenings })) { reply ->
                            finish(parseJson(reply), card, original.takeIf { needRegex }, renames, preset, heuristic, drafts.takeIf { needOpenings }, ok)
                        }
                    }
                    run = run.copy(
                        regex = if (needRegex) result?.regex ?: ok.regex else null,
                        tune = result?.tune ?: ok.tune ?: heuristic,
                        openings = (result?.openings ?: ok.openings)?.let { drafts + it } ?: drafts.ifEmpty { null },
                        regexDone = true, openingsDone = true,
                    )
                }
            }
            run = run.copy(before = Workbench.before(card, run, template))
            save()
        }

        // 5. 验收修正：程序检查 + 模型评审（判不过要给出处），有未过项就逐项调工具回修、再验收。
        suspend fun verify(): List<Check> {
            hooks.step(Step.VERIFY)
            val checks = Workbench.checks(card, inventory, run, preset)
            val review = attempt(Step.VERIFY) {
                work(Step.VERIFY, Workbench.reviewTask(card, contract, run, checks, preset)) { reply -> review(parseJson(reply), evidence(card, run, parts, preset)) }
            }
            run = run.copy(errors = run.errors - Step.VERIFY.name)
            return checks + (review?.let { Workbench.dedupe(checks, it) } ?: listOf(Check("模型评审", true, "评审没给出可用结果，只有程序检查", advice = true)))
        }
        if (run.review == null) {
            run = run.copy(review = verify())
            save()
        }
        val originalRegex = card.extensions["regex_scripts"] as? JsonArray
        val originalOpenings = card.openings.associate { it.id to it.text }
        while (run.fixable) {
            val failed = run.review!!.filter { !it.pass }
            val targets = failed.map { it.item + it.note.takeIf(String::isNotBlank)?.let { note -> "：$note" }.orEmpty() }
            val best = run
            var current = best
            var regexAccepted = emptyList<JsonElement>()
            val applied = mutableListOf<String>()
            // 采纳了的每一步原样记下：复核冒出新问题时按步重放，只退回引出新问题的那几步。
            val steps = mutableListOf<JsonObject>()
            val tries = mutableListOf<FixTry>()
            // 目标（哪一类的哪一项）→ 最近一次没过校验的原因；后来改对了就去掉。
            val pending = linkedMapOf<String, Rejected>()
            // 每次调用当场校验：过了就套上，不过只把这一项的原因交回去。
            fun apply(target: String, patch: JsonObject): String {
                val result = Workbench.fix(patch, current, entries, originalRegex, best.regex ?: originalRegex, regexAccepted, preset, originalOpenings)
                tries += FixTry(result.changes, result.rejected)
                if (result.rejected.isNotEmpty() || result.changes.isEmpty()) {
                    val rejected = result.rejected.firstOrNull() ?: Rejected(target.substringBefore(' '), target.substringAfter(' '), "没有可套用的改动")
                    pending[target] = rejected
                    return "没采纳（${rejected.part} ${rejected.name}）：${rejected.error}。改好这一项再调一次；改不了就放下它，在最后的 note 里说明。"
                }
                current = result.run
                regexAccepted = result.regexDecisions
                applied += result.changes
                steps += patch
                pending -= target
                return "已采纳：" + result.changes.joinToString("；")
            }
            var note: String? = null
            var invalid: String? = null
            try {
                val (said, edits) = work(Step.VERIFY, Workbench.fixTask(card, contract, run, failed, entries, preset), shared + fixTools(::apply), maxCalls = Workbench.FIX_CALLS, budget = Workbench.FIX_BUDGET) { reply ->
                    val obj = runCatching { parseJson(reply) }.getOrNull() as? JsonObject
                    ((obj?.get("note") as? JsonPrimitive)?.contentOrNull ?: reply.trim().take(NOTE_LIMIT)) to (obj?.get("edits") as? JsonArray).orEmpty()
                }
                note = said.takeIf(String::isNotBlank)
                // 工具次数用完、还没来得及提交的改动写在最终 JSON 的 edits 里：照工具一样逐项校验、套上。
                edits.filterIsInstance<JsonObject>().forEach { apply("收尾 ${it.keys.firstOrNull().orEmpty()}", it) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: IOException) {
                throw e
            } catch (e: Exception) {
                invalid = e.message ?: e.javaClass.simpleName
            }
            val rejected = pending.values.toList()
            // 工具日志和出错记录在 run 上，后面无论采不采纳都留着。
            val trace = run
            if (applied.isEmpty()) {
                invalid?.let { hooks.warn("工作台：回修没成：$it") }
                val why = invalid?.let { "回修没成：$it" } ?: note?.let { "没有能改的：$it" } ?: "没有能改的"
                run = best.copy(log = trace.log, issues = trace.issues, fixStopped = true, fixes = best.fixes + Fix(failed.size, failed.size, why, kept = false, targets, targets, tries, rejected))
                save()
                break
            }
            run = current.copy(log = trace.log, issues = trace.issues)
            var review = verify()
            // 逐项保留：修好的项留着；复核冒出的新未过项里程序检查能复现的，按步重放、退回引出它的那几步，再复核一次。
            // 程序复现不了的（模型评审新提的）留给下一轮当目标。
            val reverted = mutableListOf<String>()
            val fresh = newlyFailing(failed, review)
            val watch = fresh intersect Workbench.checks(card, inventory, run, preset).filter { !it.pass }.map { it.item }.toSet()
            if (fixedItems(failed, review).isNotEmpty() && watch.isNotEmpty()) {
                data class State(val run: Run, val regex: List<JsonElement>, val changes: List<String>)
                val (replayed, dropped) = replay(
                    State(best.copy(log = trace.log, issues = trace.issues), emptyList(), emptyList()), steps,
                    apply = { state, step ->
                        val result = Workbench.fix(step, state.run, entries, originalRegex, best.regex ?: originalRegex, state.regex, preset, originalOpenings)
                        if (result.changes.isEmpty()) null else State(result.run, result.regexDecisions, state.changes + result.changes)
                    },
                    failing = { state -> Workbench.checks(card, inventory, state.run, preset).filter { !it.pass }.map { it.item }.toSet() },
                    watch = watch,
                )
                if (dropped.isNotEmpty()) {
                    reverted += dropped.map { step -> step.keys.joinToString("、") + "：" + step.toString().take(REVERT_PREVIEW) }
                    applied.clear()
                    applied += replayed.changes
                    run = replayed.run.copy(log = run.log, issues = run.issues)
                    review = verify()
                }
            }
            val after = review.count { !it.pass }
            val fixedNow = fixedItems(failed, review)
            val partial = Workbench.reworded(failed, review).takeIf { fixedNow.isEmpty() && newlyFailing(failed, review).isEmpty() }.orEmpty()
            val kept = Workbench.keepFix(failed, review)
            val changes = applied.joinToString("；") + note?.let { "\n$it" }.orEmpty() +
                fixedNow.takeIf { it.isNotEmpty() && after >= failed.size }?.let { "\n修好：" + it.joinToString("、") }.orEmpty() +
                partial.takeIf { kept && it.isNotEmpty() }?.let { "\n部分修复（同一项换了理由，留下这轮改动）：" + it.joinToString("、") }.orEmpty() +
                newlyFailing(failed, review).takeIf { it.isNotEmpty() }?.let { "\n新冒出（留给下一轮）：" + it.joinToString("、") }.orEmpty() +
                reverted.takeIf { it.isNotEmpty() }?.let { "\n退回（引出了新的未过项）：" + it.joinToString("；") }.orEmpty() +
                rejected.takeIf { it.isNotEmpty() }?.let { list -> "\n丢掉：" + list.joinToString("；") { "${it.part} ${it.name}（${it.error}）" } }.orEmpty()
            val record = Fix(
                failed.size, after, changes, kept,
                review.filter { !it.pass }.map { it.item + it.note.takeIf(String::isNotBlank)?.let { note -> "：$note" }.orEmpty() },
                targets, tries, rejected,
            )
            run = if (kept) run.copy(review = review, fixes = best.fixes + record)
            else best.copy(log = run.log, issues = run.issues, fixes = best.fixes + record, fixStopped = true)
            save()
        }
        // 回修可能改了别的条目、正则或开场白，改前快照重算一次。
        run = run.copy(before = Workbench.before(card, run, template))
        return run
    }

    /** 回修的逐项工具：每次调用就是一项改动，当场校验、套上或退回。 */
    private fun fixTools(apply: (String, JsonObject) -> String): List<Agent.Tool> {
        fun payload(args: JsonObject, key: String): JsonElement = (args[key] as? JsonObject) ?: (args[key] as? JsonArray) ?: parseJson(args.string(key))
        fun single(element: JsonElement): JsonObject = element as? JsonObject ?: (element as? JsonArray)?.singleOrNull() as? JsonObject ?: throw IllegalArgumentException("一次只改一项：给一个 JSON 对象")
        fun index(change: JsonObject) = (change["index"] as? JsonPrimitive)?.intOrNull?.toString() ?: "新增"
        return listOf(
            tool(
                "edit_guide", "改一段阶段要求，给整段新文字。当场校验，退回会说原因。",
                mapOf("field" to ("string" to "plan / write / update / summary / review"), "text" to ("string" to "改后的整段")),
                describe = { "改阶段要求：${it.optString("field")}" }, cached = false,
            ) { args -> apply("阶段要求 ${args.string("field")}", JsonObject(mapOf("guidance" to JsonObject(mapOf(args.string("field") to JsonPrimitive(args.string("text"))))))) },
            tool(
                "edit_sheet", "只改已有的非核心表，不能新增，也不能改主角/角色/全局/纪要/建议表：给整张表的 JSON（name、ddl、note、examples、periodic、keyed、index，同记录表那步），按 name 替换。",
                mapOf("sheet" to ("string" to "整张表的 JSON 对象")),
                describe = { "改记录表" }, cached = false,
            ) { args -> val sheet = single(payload(args, "sheet")); apply("记录表 " + ((sheet["name"] as? JsonPrimitive)?.contentOrNull ?: "?"), JsonObject(mapOf("sheets" to JsonArray(listOf(sheet))))) },
            tool(
                "edit_entry", "改一条世界书：给一个决定的 JSON（同世界书那步：{\"index\":3,\"action\":\"edit\",\"content\":\"…\",\"reason\":\"…\"}，drop 关闭，add 新增）；序号按改后的书算，同一条的字段会和之前的改动合并。",
                mapOf("change" to ("string" to "一条世界书决定的 JSON 对象")),
                describe = { "改世界书" }, cached = false,
            ) { args -> val change = single(payload(args, "change")); apply("世界书 " + index(change), JsonObject(mapOf("book" to JsonArray(listOf(change))))) },
            tool(
                "edit_regex", "改一条正则：给一个决定的 JSON（同正则那步：{\"index\":0,\"action\":\"edit\",\"findRegex\":\"/…/g\",\"reason\":\"…\"}，drop 删除；" +
                    "add 新增要给 scriptName、findRegex、replaceString，例如 {\"action\":\"add\",\"scriptName\":\"隐藏旁白\",\"findRegex\":\"/<aside>[\\\\s\\\\S]*?<\\\\/aside>/g\",\"replaceString\":\"\",\"reason\":\"…\"}）；序号按回修前的正则算。",
                mapOf("change" to ("string" to "一条正则决定的 JSON 对象")),
                describe = { "改正则" }, cached = false,
            ) { args -> val change = single(payload(args, "change")); apply("正则 " + index(change), JsonObject(mapOf("regex" to JsonArray(listOf(change))))) },
            tool(
                "edit_tune", "改预设调整：{\"style\":\"文风条目 id\",\"groups\":{\"互斥组名\":\"要开的条目 id\"},\"person\":\"第三人称\",\"think\":[\"旧标签名\"],\"why\":{\"文风\":\"理由\"}}，只写要改的项。" +
                    "某个组不该当互斥组（比如选项靠变量切换、没有对应正则可联动）就把它整组摘掉：groups 里这个组名给空字符串 \"\"。",
                mapOf("change" to ("string" to "预设调整的 JSON 对象")),
                describe = { "改预设调整" }, cached = false,
            ) { args -> apply("预设调整 tune", JsonObject(mapOf("tune" to single(payload(args, "change"))))) },
            tool(
                "edit_opening", "改一个开场白的格式，给整篇：只能加统一标签、调空行，剧情文字和原卡逐字一致，不能留旧标签，正文要有 <content> 块。",
                mapOf("id" to ("string" to "开场白 id"), "text" to ("string" to "整理后的整篇开场白")),
                describe = { "改开场白：${it.optString("id")}" }, cached = false,
            ) { args -> apply("开场白 ${args.string("id")}", JsonObject(mapOf("openings" to JsonObject(mapOf(args.string("id") to JsonPrimitive(args.string("text"))))))) },
        )
    }

    /** 读卡分析的产出：结构分析全文、契约、被程序丢掉的额外验收项。 */
    data class Reading(val analysis: String, val contract: Contract, val dropped: List<Dropped>, val words: CardSetups.Words? = null)

    /** 正则一步的产出；没要做的那块是 null。 */
    data class Finish(val regex: JsonArray?, val tune: PresetTune?, val openings: Map<String, String>?)

    /** 正则一步里已经过了校验的几块：整步没成时这几块照常采纳。 */
    class Salvage {
        var regex: JsonArray? = null
        var tune: PresetTune? = null
        var openings: Map<String, String>? = null
    }

    companion object {
        /** 阶段要求和记录表同一步出，没过校验时记在 [Run.errors] 里的名字。 */
        const val GUIDE_PART = "阶段要求"
        const val OPENING_PART = "开场白"
        const val TUNE_STEP = Workbench.TUNE_STEP
        /** 模型最多追加几条验收项。 */
        const val EXTRA_LIMIT = 8
        private const val ANALYSIS_MIN = 200
        private const val NOTE_LIMIT = 300
        private const val REVERT_PREVIEW = 120

        /** 回修前没过、复核后过了的项（按验收项名比）。 */
        fun fixedItems(before: List<Check>, after: List<Check>): Set<String> =
            before.filter { !it.pass }.map { it.item }.toSet() - after.filter { !it.pass }.map { it.item }.toSet()

        /** 回修前没有（或过了）、复核后没过的项。 */
        fun newlyFailing(before: List<Check>, after: List<Check>): Set<String> =
            after.filter { !it.pass }.map { it.item }.toSet() - before.filter { !it.pass }.map { it.item }.toSet()

        /**
         * 按顺序重放回修的每一步：某一步套上后 [failing] 多出了 [watch] 里的项，就跳过这一步（退回），其余照套。
         * [apply] 返回 null 表示这一步套不上，也算跳过。返回最后的状态和退回的步。
         */
        fun <T, S> replay(start: T, steps: List<S>, apply: (T, S) -> T?, failing: (T) -> Set<String>, watch: Set<String>): Pair<T, List<S>> {
            var state = start
            var base = failing(start) intersect watch
            val dropped = mutableListOf<S>()
            steps.forEach { step ->
                val next = apply(state, step)
                val now = next?.let { failing(it) intersect watch }
                if (next == null || now == null || (now - base).isNotEmpty()) dropped += step
                else { state = next; base = now }
            }
            return state to dropped
        }

        /** 固定验收清单：按卡的特征（世界书、MVU、正则、开场白、EJS、聊天预设）选，模型只能在这之外补本卡特有的。 */
        fun fixedAccept(card: CharacterCard, preset: Preset?, template: List<Sheet>): List<String> = buildList {
            val entries = card.book?.entries.orEmpty()
            add(Tags.ACCEPT)
            add("阶段要求五段（构思、正文、填表、总结、评审）写的都是本卡特有、能直接执行的要求，没有复述预设和表规则")
            add("记录表跟踪卡里会变的主要状态（主角、重要角色、全局进度、纪要、候选行动），每张表都有读它的地方" + if (template.isNotEmpty()) "，模板里的表没被随手删掉或改列" else "")
            add("填表要求（update）点名具体的表和列，和记录表的列名对得上")
            if (entries.isNotEmpty()) add("世界书只管不变的知识：会变的状态交给变量或记录表，改动的条目原有设定没丢")
            if (Mvu.enabled(card)) add("MVU 变量规则（[mvu_update]）和初值（[initvar]）都保留，没有条目读已经没人维护的变量")
            if ((card.extensions["regex_scripts"] as? JsonArray).orEmpty().isNotEmpty()) add("卡的正则各有去留，状态栏等显示标记仍能渲染")
            if (card.openings.isNotEmpty()) add("每个开场白都改成统一标签，剧情一个字没改")
            if (entries.any { "<%" in it.content } || card.openings.any { "<%" in it.text }) add("EJS 模板里有信息价值的动态文本和条件包保留，剥掉的内容改成了条件条目或常驻")
            if (preset != null) add("预设调整：文风只开一个、各互斥组恰好开一个且正则联动、默认人称已设置、思考块统一成 <think>")
        }

        private val VERB = "(?:改|删|重写|替换|移除|去掉|补|加|增|扩写|续写|丰富|润色)"
        /** 越界的追加项：开场白补剧情、改卡描述或系统提示、变量改名删字段、改聊天预设文件本身。 */
        private val OUT_OF_SCOPE: List<Pair<String, (String) -> Boolean>> = listOf(
            "开场白只改标签格式，不补剧情" to { item -> "开场白" in item && Regex("(?:补|加|增|扩写|续写|丰富|重写|改写|润色|新增)").containsMatchIn(item) && !Regex("标签|<|格式|空行").containsMatchIn(item) },
            "卡的描述和系统提示改不了" to { item -> Regex("(?:卡的?描述|角色描述|人设描述|系统提示|description|system.?prompt)", RegexOption.IGNORE_CASE).containsMatchIn(item) && Regex(VERB).containsMatchIn(item) },
            "已有变量不改名、不删字段" to { item -> Regex("变量|字段").containsMatchIn(item) && Regex("改名|重命名|删除|删掉|移除|去掉").containsMatchIn(item) },
            "聊天预设文件本身不改（只改本卡的开关覆盖）" to { item -> Regex("预设").containsMatchIn(item) && Regex("条目原文|预设文件|预设正则|预设的正则|预设条目").containsMatchIn(item) && Regex("(?:改写|修改|删|重写|替换|移除)").containsMatchIn(item) && !Regex("开关|开启|关闭|默认开").containsMatchIn(item) },
        )
        /** 点名具体对象：「名字」、#序号、<标签>、条目 N、某某表。 */
        private val NAMED = Regex("「[^」]+」|#\\d+|<[A-Za-z]|条目\\s*\\d+|\\S表|\\[[a-z_]+\\]", RegexOption.IGNORE_CASE)

        /** 模型追加的验收项：越界的、一条塞几件事的、不点名具体对象的、超过 [EXTRA_LIMIT] 条的直接丢掉，记下原因。 */
        fun extras(items: List<String>, fixed: List<String> = emptyList()): Pair<List<String>, List<Dropped>> {
            val kept = mutableListOf<String>()
            val dropped = mutableListOf<Dropped>()
            items.map(String::trim).filter(String::isNotEmpty).distinct().forEach { item ->
                val why = "固定验收项里已经有了".takeIf { item in fixed }
                    ?: OUT_OF_SCOPE.firstOrNull { it.second(item) }?.first
                    ?: "一条只管一件事".takeIf { Regex("[；;]").containsMatchIn(item) }
                    ?: "要点名具体对象（条目「名字」或 #序号、表名、正则「名字」）".takeIf { !NAMED.containsMatchIn(item) }
                    ?: "最多追加 $EXTRA_LIMIT 条".takeIf { kept.size >= EXTRA_LIMIT }
                if (why == null) kept += item else dropped += Dropped(item, why)
            }
            return kept to dropped
        }

        /**
         * 读卡分析的回复：先是结构分析正文，最后一个 ```json 代码块是 {"goal","keep","accept"}。分析太短、goal 空、keep 没有都交回去改；
         * accept 是额外验收项，按 [extras] 过滤，丢掉的不交回、只记下。
         */
        fun read(reply: String, fixed: List<String>): Reading {
            val fence = Regex("```(?:json)?\\s*\\n([\\s\\S]*?)```").findAll(reply).lastOrNull()
                ?: throw IllegalArgumentException("最后要单独给一个 ```json 代码块：{\"goal\":\"…\",\"keep\":[…],\"accept\":[…]}")
            val analysis = reply.substring(0, fence.range.first).trim()
            val obj = runCatching { parseJson(fence.value) }.getOrNull() as? JsonObject ?: throw IllegalArgumentException("最后的 json 代码块应是 JSON 对象")
            fun list(key: String) = (obj[key] as? JsonArray).orEmpty().mapNotNull { (it as? JsonPrimitive)?.contentOrNull?.trim()?.ifEmpty { null } }
            val goal = (obj["goal"] as? JsonPrimitive)?.contentOrNull?.trim().orEmpty()
            val keep = list("keep")
            // words 可以不写（不限）；写了就得是 [min, max] 两个整数、在范围内且 min < max，不然交回改。
            val wordsRaw = obj["words"] as? JsonArray
            val wordsGiven = obj["words"] != null && obj["words"] !is JsonNull
            val wordsPair = wordsRaw?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull?.toIntOrNull() }
            val words = wordsPair?.let { pair ->
                pair.takeIf { it.size == 2 && CardSetups.Words.valid(it[0], it[1]) }?.let { CardSetups.Words(it[0], it[1]) }
            }
            val errors = listOfNotNull(
                "结构分析写在 json 代码块前面，现在只有 ${analysis.length} 字".takeIf { analysis.length < ANALYSIS_MIN },
                "goal 是空的".takeIf { goal.isEmpty() },
                "keep 至少一条红线".takeIf { keep.isEmpty() },
            )
            if (errors.isNotEmpty()) throw IllegalArgumentException(errors.joinToString("；"))
            val (extra, dropped) = extras(list("accept"), fixed)
            // 字数区间写坏了不拦整次初始化：丢掉这一段（按不限处理）并记下来，玩家在卡设置里随时能改。
            val wordsProblem = Dropped("每轮字数区间", "words 格式不对，已按不限处理；要写成 [下限, 上限] 两个整数，下限 < 上限，各在 ${CardSetups.Words.LIMITS.first}–${CardSetups.Words.LIMITS.last} 之间")
                .takeIf { wordsGiven && words == null }
            return Reading(analysis, Contract(goal, keep.take(EXTRA_LIMIT), fixed + extra), dropped + listOfNotNull(wordsProblem), words)
        }

        internal fun readTask(
            card: CharacterCard, inventory: Workbench.Inventory, template: List<Sheet>, fixed: List<String>,
            material: String? = null, catalog: String? = null, given: String? = null,
        ) = buildString {
            if (material != null) append("以下是角色卡「${card.name}」的部件盘点和全部材料。")
            else {
                append("角色卡「${card.name}」材料太多，下面给部件盘点、目录和必读的全文（基本信息、第一个开场白、常驻条目）。\n")
                append("按目录挑要紧的用工具读：read_entries 按世界书序号（如 \"3,5-8\"）或关键词批量读条目，read_part 读开场白、正则、预设条目，search_card 搜原文。")
                append("机制相关的（变量规则、状态栏、输出格式、正则涉及的）、之后要改的、撑起世界观和主要人物的条目必须读到原文；标了「关闭」「重复」的可以跳过。先把要读的列全，用 read_entries 批量读，同一轮可以并排发多个工具调用。\n")
            }
            // 收口：实测联网开着时不加这句会反复查卡读卡（25 请求 / 54 次工具），分析迟迟不写。
            append("材料已经在这里，不要为了核对再逐部分重读；列全清单后最多两轮工具调用、一次批量读完，然后直接写分析和 json。读不下的用目录里的字数判断取舍，不要反复搜索同一个词。\n")
            append("读完一次交出两样：结构分析（后续改造的依据）和改造目标。\n\n")
            append("先写结构分析（3000 字以内，只写结论，不复述原文），分节：\n")
            append("1. 卡的类型与玩法；2. 世界观与人物要点；3. 输出格式约定（正文里要有哪些标记、状态栏/选项怎么出；列出旧标签到统一标签的改写表，以及卡里哪些地方用到它们）；\n")
            append("4. 变量系统（有无 MVU、结构、更新规则要点）；5. 正则与显示（每条正则的作用，哪些在新流程里多余或需要调整）；\n")
            append("6. 适合跟踪的状态（记录表）与纪要重点；7. EJS 模板盘点：`<% … %>` 出现在哪些条目、开场白或正则里，各自做什么，依赖哪些变量和条目，哪些必须保留；8. 改造建议。\n")
            append("世界书按序号点出关键条目。\n\n")
            append("分析写完，最后单独给一个 ```json 代码块：{\"goal\":\"…\",\"keep\":[\"…\"],\"accept\":[\"…\"],\"words\":[1500,2000]}\n")
            append("- goal：一两句话，这次改造要达成什么、明确不做什么；\n")
            append("- keep：红线 3-8 条，改造中绝不能破坏的东西（核心设定、人设锚点、关键的格式标记和显示效果、作者的明确要求），写出具体名字；\n")
            append("- accept：额外验收项，最多 $EXTRA_LIMIT 条，可以不写。下面【固定验收项】程序已经定好、会逐项验收，不用重复；只补本卡特有、固定项没覆盖的。")
            append("每条只管一件事，点名具体对象（世界书条目「名字」或 #序号、表名、正则「名字」）。")
            append("越界的会被程序直接丢掉：给开场白补剧情或叙事（开场白只改标签格式）；改卡的描述或系统提示；给已有变量改名、删字段；改聊天预设文件本身（条目原文、预设正则）。\n")
            append("- words：按这张卡的节奏、场景密度和开场白篇幅，定每轮正文的字数区间 [下限, 上限]，两个整数，各在 ${CardSetups.Words.LIMITS.first}–${CardSetups.Words.LIMITS.last} 之间，区间宽度 300–1500。慢节奏、重氛围的卡偏短，事件密集、多角色交锋的卡偏长；不写就按不限。这个区间会写进卡设置，玩家之后可以改。\n")
            append("\n【固定验收项】\n").append(fixed.joinToString("\n") { "- $it" })
            append("\n\n【盘点】\n").append(Workbench.describe(inventory))
            if (template.isNotEmpty()) {
                append("\n\n【用户已有的记录表模板】（第 6 节按它来写：这些表是他自己调的，默认沿用，只在卡确实需要、模板又没覆盖时才建议新增）\n")
                append(template.joinToString("\n") { "- ${it.name}（${it.schema.columns.drop(1).joinToString("、") { column -> column.label }}）" })
            }
            if (material != null) append("\n\n【材料】\n").append(material)
            else append("\n\n【目录】\n").append(catalog).append("\n\n【必读全文】\n").append(given)
        }

        /** 记录表与阶段要求一次交出：sheets 同记录表的规划格式，guidance 是五段要求，填表那段对着这里定下的表写。 */
        internal fun sheetsGuideTask(card: CharacterCard, preset: Preset?, template: List<Sheet>, checks: Boolean) = buildString {
            append("这一步一次交出两样：记录表（sheets）和五个阶段的本卡要求（guidance）。先定表，再按定下来的表写阶段要求——填表（update）那段要点名这里的表名和列名。\n\n")
            append("一、记录表\n")
            append(Workbench.sheetsTask(template).substringBefore("只输出 JSON 数组").trimEnd()).append('\n')
            append("\n二、阶段要求\n")
            val guide = Workbench.guideTask(card, preset, null, checks)
                .replace("没有记录表，候选行动写成 <options>…</options> 块，一行一条，界面会把它显示成输入框上方的按钮；", "候选行动整段由填表写进建议表（检定建议 / 选项）、界面直接显示成按钮，正文不要再输出选项块；")
            append(guide.substringBefore("只输出 JSON：").trimEnd()).append('\n')
            append("- update 里候选行动写进上面定的建议表（列名照表里的写），条数和检定分配是建议表 note 开头的${Checks.RULES_HEAD}（程序写的），这里不重复；")
            append(if (checks) "本卡有检定：写清候选行动检定时可用的属性名（用表里已有的）和难度尺度。\n" else "本卡默认不检定，属性和难度点到为止。\n")
            append("\n程序会当场校验：建表语句能解析、SQLite 能直接执行，索引列都在表里，每张新表或改过的表有填表规则，有候选行动表；阶段要求五段齐全、不超长，write 写明 <content>、人称写 ${PresetTune.PERSON_MACRO}，都用统一标签。不过会把原因交回给你改。\n")
            append("只输出 JSON 对象：{\"sheets\":[{\"name\":\"人物\",\"action\":\"keep\",\"why\":\"…\"},{\"name\":\"状态\",\"action\":\"new\",\"why\":\"…\",\"sheet\":{\"name\":\"状态\",\"ddl\":\"…\",\"note\":\"…\",\"examples\":\"…\",\"periodic\":false,\"keyed\":false,\"index\":[]}}],")
            append("\"guidance\":{\"plan\":\"…\",\"write\":\"…\",\"update\":\"…\",\"summary\":\"…\",\"review\":\"…\"}}\n")
        }

        /**
         * 记录表与阶段要求的校验。记录表：规划和建表（[Workbench.design]）、索引列、SQLite 能执行（只看新建和改过的表）、新表和改过的表有规则且没有旧标签、有候选行动表。
         * 阶段要求：[Workbench.guidance]、write 写明 <content>、五段没有旧标签。哪块过了就交给 [onSheets] / [onGuide]，都过才返回，否则抛出全部错误。
         */
        fun sheetsAndGuide(
            element: JsonElement, base: List<Sheet>,
            onSheets: (Pair<List<SheetPlan>, List<Sheet>>) -> Unit = {}, onGuide: (Guidance) -> Unit = {},
        ): Pair<Pair<List<SheetPlan>, List<Sheet>>, Guidance> {
            val obj = element as? JsonObject ?: throw IllegalArgumentException("应是 JSON 对象：{\"sheets\":[…],\"guidance\":{…}}")
            val errors = mutableListOf<String>()
            val design = obj["sheets"]?.let { raw ->
                runCatching { Workbench.design(raw, base) }.getOrElse { errors += "sheets：${it.message}"; null }
            } ?: run { if (obj["sheets"] == null) errors += "缺 sheets"; null }
            design?.let { (plan, sheets) ->
                val problems = sheetProblems(plan, sheets)
                if (problems.isEmpty()) onSheets(design) else errors += problems.map { "sheets：$it" }
            }
            val guidance = obj["guidance"]?.let { raw ->
                runCatching { Workbench.guidance(raw) }.getOrElse { errors += "guidance：${it.message}"; null }
            } ?: run { if (obj["guidance"] == null) errors += "缺 guidance"; null }
            guidance?.let {
                val problems = guideProblems(it)
                if (problems.isEmpty()) onGuide(it) else errors += problems.map { problem -> "guidance：$problem" }
            }
            if (errors.isNotEmpty()) throw IllegalArgumentException(errors.joinToString("；"))
            return design!! to guidance!!
        }

        /** 记录表的程序检查：索引列、SQLite、新表和改过的表有规则且没有旧标签、有候选行动表。 */
        fun sheetProblems(plan: List<SheetPlan>, sheets: List<Sheet>): List<String> = buildList {
            val changed = plan.filter { it.action == "edit" || it.action == "new" }.map { it.name }.toSet()
            sheets.filter { it.keyed }.forEach { sheet ->
                val labels = sheet.schema.columns.map { it.label }.toSet()
                sheet.index.filter { it !in labels }.forEach { add("「${sheet.name}」的索引列「$it」不在表里（index 写中文列名）") }
            }
            sheets.filter { it.name in changed && it.note.isBlank() }.forEach { add("「${it.name}」没写填表规则（note）") }
            sheets.filter { it.name in changed }.forEach { sheet ->
                Tags.leftovers(sheet.note + "\n" + sheet.examples).takeIf { it.isNotEmpty() }?.let { add("「${sheet.name}」的规则里还有旧标签：${it.joinToString(" ")}") }
            }
            if (sheets.none { Workbench.isOptionSheet(it) || DiceTables.kindOf(it) == DiceTables.Kind.CHECK }) add("缺候选行动表（表名带「检定建议」或「选项」）")
            // 模板里原样保留的表就算 SQLite 有意见也改不了，只查这次新建和改过的。
            TableSql.check(sheets).filter { warning -> changed.any { "「$it」" in warning } }.forEach { add(it) }
        }

        fun guideProblems(guidance: Guidance): List<String> = buildList {
            if ("<content>" !in guidance.write) add("write 要写明正文包在 <content>…</content> 里")
            val old = Tags.leftovers(listOf(guidance.plan, guidance.write, guidance.update, guidance.summary, guidance.review).joinToString("\n"))
            if (old.isNotEmpty()) add("还有旧标签：${old.joinToString(" ")}（说明性的「把 <game> 改写为 <content>」不算）")
        }

        private val VARIABLE_READ = listOf(
            { name: String -> Regex("getvar\\(\\s*['\"](?:stat_data\\.)?${Regex.escape(name)}(?:['\".\\[])") },
            { name: String -> Regex("stat_data\\s*(?:\\.\\s*${Regex.escape(name)}\\b|\\[\\s*['\"]${Regex.escape(name)}['\"])") },
            { name: String -> Regex("\\{\\{\\s*(?:getvar::)?${Regex.escape(name)}(?:[.\\}\\s])") },
        )

        /** 条目内容读不读这个顶层变量（getvar、stat_data.xxx、{{xxx}}）。 */
        fun readsVariable(text: String, name: String) = VARIABLE_READ.any { it(name).containsMatchIn(text) }

        /** 开场初值里的顶层变量名（stat_data 包着的取里面一层）。 */
        private fun variables(card: CharacterCard): Set<String> {
            val initial = Mvu.initial(card, card.openings.firstOrNull()?.text.orEmpty())?.let(Mvu::withoutMeta) ?: return emptySet()
            val stat = (initial["stat_data"] as? JsonObject) ?: initial
            return stat.keys.filter { !it.startsWith("$") }.toSet()
        }

        /** 改完世界书后初值里没了的变量：交给记录表或删掉了，已经没人维护。 */
        fun goneVariables(card: CharacterCard, edits: List<BookEdits.Edit>?): Set<String> =
            variables(card) - variables(card.copy(book = BookEdits.apply(card.book, edits)))

        /**
         * 世界书改动的程序检查：改了或关了的条目要读过原文（[read] 为 null 表示一次全给、都算读过），改写和新增的内容没有旧标签，
         * 改完的书里没有启用的条目还在读已经没人维护的变量（[goneVariables]）。
         */
        fun bookProblems(card: CharacterCard, edits: List<BookEdits.Edit>, read: Set<Int>?): List<String> = buildList {
            val entries = card.book?.entries.orEmpty()
            fun name(index: Int) = "#$index「${entries.getOrNull(index)?.comment.orEmpty()}」"
            read?.let { seen ->
                val unread = edits.filter { it.action != "add" }.mapNotNull { it.index }.distinct().filter { it !in seen }
                if (unread.isNotEmpty()) add("没读过原文就改了 ${unread.joinToString("、") { name(it) }}：先用 read_entries 读原文再改")
            }
            edits.filter { it.action == "add" || (it.action == "edit" && "content" in it.fields) }.forEach { edit ->
                val content = (edit.fields["content"] as? JsonPrimitive)?.contentOrNull.orEmpty()
                val old = Tags.leftovers(content)
                if (old.isNotEmpty()) add("${edit.index?.let(::name) ?: "新增「${(edit.fields["comment"] as? JsonPrimitive)?.contentOrNull}」"} 的内容还有旧标签：${old.joinToString(" ")}")
            }
            val gone = goneVariables(card, edits)
            if (gone.isNotEmpty()) {
                val book = BookEdits.apply(card.book, edits)?.entries.orEmpty()
                val changed = edits.filter { it.action == "edit" && "content" in it.fields }.mapNotNull { it.index }.toSet()
                book.forEachIndexed { index, entry ->
                    if (!entry.enabled) return@forEachIndexed
                    val names = gone.filter { readsVariable(entry.content, it) }
                    if (names.isEmpty()) return@forEachIndexed
                    val label = if (index < entries.size) name(index) else "新增「${entry.comment}」"
                    add("$label ${if (index in changed || index >= entries.size) "" else "没改，"}还在读变量 ${names.joinToString("、")}，但初值里已经没有它（交给记录表了）：一起改成不依赖它，或者保留这个变量")
                }
            }
        }

        /** 正则、预设调整、开场白一次交出的任务。没要做的那块不写。 */
        internal fun finishTask(
            card: CharacterCard, original: JsonArray?, renames: List<Tags.Rename>, preset: Preset?, heuristic: PresetTune?, write: String, drafts: Map<String, String>?,
        ) = buildString {
            val parts = listOfNotNull("regex".takeIf { !original.isNullOrEmpty() }, "tune".takeIf { preset != null }, "openings".takeIf { drafts != null })
            append("这一步一次交出 ${parts.joinToString("、")}，输出一个 JSON 对象：{${parts.joinToString(",") { "\"$it\":…" }}}。三块各自校验，过了的照常采纳，不过的把原因交回给你改。\n")
            if (!original.isNullOrEmpty()) {
                append("\n一、regex（正则决定数组）\n")
                append(Workbench.regexTask(original, renames).replace("只输出 JSON 数组：", "格式："))
                append("\n程序会查：每条原正则都有决定（keep 也要写）、查找式能编译、每处改名新旧标签都认。\n")
            }
            if (preset != null) {
                append("\n二、tune（预设调整对象）\n")
                append(Workbench.tuneTask(preset, heuristic, PresetTune.foreign(preset, card)).replace("只输出 JSON：", "格式："))
                append("程序会查：文风 1～3 个且默认开的在其中、每个互斥组至少两个选项且恰好开一个、正则跟着开关、人称已定。\n")
            }
            if (drafts != null) {
                append("\n三、openings（开场白，键是开场白 id，值是整理后的全文）\n")
                append(Workbench.openingTask(card, write, drafts).replace("只输出 JSON 对象，键是开场白 id，值是整理后的全文：", "格式："))
                append("程序会查：剧情文字和原卡逐字一致、没有旧标签、有 <content> 块；每个底稿都要给。\n")
            }
        }

        /**
         * 正则一步的校验：regex 每条原正则都要有决定、查找式能编译、改名新旧都认；tune 走 [PresetTune.decide]；openings 逐个验。
         * 哪块过了就记进 [salvage]，都过才返回，否则抛出全部错误。[original]、[preset]、[drafts] 为 null 表示这块不用做。
         */
        fun finish(
            element: JsonElement, card: CharacterCard, original: JsonArray?, renames: List<Tags.Rename>,
            preset: Preset?, heuristic: PresetTune?, drafts: Map<String, String>?, salvage: Salvage = Salvage(),
        ): Finish {
            val obj = element as? JsonObject ?: throw IllegalArgumentException("应是 JSON 对象")
            val errors = mutableListOf<String>()
            val regex = original?.let { base ->
                val items = obj["regex"] as? JsonArray ?: run { errors += "缺 regex 数组"; return@let null }
                val part = mutableListOf<String>()
                val decided = items.mapNotNull { ((it as? JsonObject)?.get("index") as? JsonPrimitive)?.intOrNull }.toSet()
                val missing = base.indices.filter { it !in decided }
                if (missing.isNotEmpty()) part += "这些原正则没给决定（keep 也要写）：" + missing.joinToString("、") { "#$it「${((base[it] as? JsonObject)?.get("scriptName") as? JsonPrimitive)?.contentOrNull.orEmpty()}」" }
                val out = runCatching { Workbench.regex(items, base) }.getOrElse { part += it.message ?: "正则不对"; null }
                if (out != null) part += regexProblems(card, out, renames)
                if (part.isEmpty()) out?.also { salvage.regex = it } else { errors += part.map { "regex：$it" }; null }
            }
            val tune = preset?.let { chat ->
                val raw = obj["tune"] ?: run { errors += "缺 tune"; return@let null }
                runCatching { PresetTune.decide(raw, chat, heuristic, PresetTune.foreign(chat, card)) }.onSuccess { salvage.tune = it }.getOrElse { errors += "tune：${it.message}"; null }
            }
            val openings = drafts?.let { all ->
                val part = mutableListOf<String>()
                val result = finishOpenings(obj["openings"] as? JsonObject, all, part)
                if (part.isEmpty()) result.also { salvage.openings = it } else { errors += part.map { "openings：$it" }; null }
            }
            if (errors.isNotEmpty()) throw IllegalArgumentException(errors.joinToString("；"))
            return Finish(regex, tune, openings)
        }

        /** 每处改名：原卡认旧标签的正则改完后要新旧都认，不能整条删掉没了下文。 */
        fun regexProblems(card: CharacterCard, regex: JsonArray, renames: List<Tags.Rename>): List<String> {
            val scripts = CardRegex.parse(regex)
            val original = CardRegex.scripts(card)
            return renames.mapNotNull { rename ->
                val wanted = original.filter { script -> CardRegex.compile(script.find)?.first?.containsMatchIn("<${rename.old}>\n样例\n</${rename.old}>") == true }
                if (wanted.isEmpty()) return@mapNotNull null
                val misses = Tags.regexMisses(scripts, rename)
                val covered = scripts.any { script -> CardRegex.compile(script.find)?.first?.containsMatchIn("<${rename.name}>\n样例\n</${rename.name}>") == true }
                when {
                    misses.isNotEmpty() -> misses.joinToString("、") { "「$it」" } + " 只认 <${rename.old}>，要改成新旧都认（<${rename.name}> 和 <${rename.old}>）"
                    !covered -> "原来认 <${rename.old}> 的 " + wanted.joinToString("、") { "「${it.name}」" } + " 被删了，没有正则认 <${rename.name}>"
                    else -> null
                }
            }
        }

        /** 开场白逐个验：每个底稿都要给（没给的底稿已有 <content> 就用底稿），剧情一字不差、没有旧标签、有 <content> 块。错误记进 [errors]。 */
        fun finishOpenings(obj: JsonObject?, drafts: Map<String, String>, errors: MutableList<String>): Map<String, String> = drafts.mapValues { (id, draft) ->
            val text = (obj?.get(id) as? JsonPrimitive)?.contentOrNull?.trim()
            val error = when {
                text == null -> if (CONTENT_OPEN.containsMatchIn(draft)) null else "缺开场白「$id」"
                !Tags.sameStory(draft, text) -> "开场白「$id」的剧情文字和原卡对不上（只能加统一标签、调空行）"
                Tags.renames(text).isNotEmpty() -> "开场白「$id」还有旧标签：" + Tags.aliases(text).joinToString(" ")
                !CONTENT_OPEN.containsMatchIn(text) -> "开场白「$id」没有 <content> 块"
                else -> null
            }
            if (error != null) errors += error
            text ?: draft
        }

        /** 评审的出处要能在这些文字里找到：改造产出（阶段要求、表、世界书、正则、开场白、预设调整）和卡的全部材料。 */
        fun evidence(card: CharacterCard, run: Run, parts: List<String>, preset: Preset?): String = buildString {
            run.guidance?.let { append(it.plan).append(it.write).append(it.update).append(it.summary).append(it.review) }
            run.sheets.orEmpty().forEach { append(it.name).append(it.ddl).append(it.note).append(it.examples) }
            BookEdits.apply(card.book, run.book)?.entries.orEmpty().forEach { append(it.comment).append(it.content).append(it.keys.joinToString(",")) }
            run.regex?.forEach { append(Workbench.describeRegex(it)).append(it.toString()) }
            run.openings?.values?.forEach { append(it) }
            append(Workbench.describeTune(run.tune, preset))
            parts.forEach { append(it) }
        }

        private fun squeeze(text: String) = text.filterNot { it.isWhitespace() || it in QUOTE_MARKS }.lowercase()
        private const val QUOTE_MARKS = "\"'“”‘’「」『』`"

        /** 出处能不能在 [haystack] 里找到：去掉空白和引号比，引文里用 … 省略的几段分别要找到。 */
        fun quoted(quote: String, haystack: String): Boolean {
            val pieces = quote.split("…", "...", "⋯").map(::squeeze).filter { it.length >= 2 }
            if (pieces.isEmpty()) return false
            val all = squeeze(haystack)
            return pieces.all { it in all }
        }

        /**
         * 评审结果：每项 item、pass、note，不过的还要 target（点名对象）和 quote（原文片段）。不过却没给出处、或引文在产出和卡里找不到的，
         * 降成灰色的「建议」（[Check.advice]）：不算未过，不触发回修。
         */
        fun review(element: JsonElement, haystack: String): List<Check> {
            val checks = Workbench.review(element)
            val items = element as JsonArray
            return checks.mapIndexed { index, check ->
                if (check.pass) return@mapIndexed check
                val obj = items[index] as JsonObject
                val target = (obj["target"] as? JsonPrimitive)?.contentOrNull?.trim().orEmpty()
                val quote = (obj["quote"] as? JsonPrimitive)?.contentOrNull?.trim().orEmpty()
                when {
                    target.isEmpty() || quote.isEmpty() -> check.copy(pass = true, advice = true, note = check.note + "（没给出处，只当建议）")
                    !quoted(quote, haystack) -> check.copy(pass = true, advice = true, note = check.note + "（引文在产出和卡里找不到，只当建议）")
                    else -> check.copy(note = "${check.note}（$target：「${quote.take(QUOTE_PREVIEW)}」）")
                }
            }
        }

        private const val QUOTE_PREVIEW = 80
    }
}
