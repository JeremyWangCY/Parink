package dev.gorp.app

import android.app.Application
import dev.gorp.app.chat.ChatEngine
import dev.gorp.app.chat.FrameCalls
import dev.gorp.app.data.card.Worldbooks
import dev.gorp.app.data.card.CardLibrary
import dev.gorp.app.data.card.CardSetups
import dev.gorp.app.chat.Workbench
import dev.gorp.app.data.card.CardProfiles
import dev.gorp.app.data.memory.MemoryStore
import dev.gorp.app.data.memory.SheetStore
import dev.gorp.app.data.db.GoRPDatabase
import dev.gorp.app.data.llm.LlmClient
import dev.gorp.app.data.llm.ModelSettings
import dev.gorp.app.data.preset.PresetStore
import dev.gorp.app.template.GlobalVariables
import dev.gorp.app.template.SandboxTemplateEngine
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import dev.gorp.app.data.web.Web
import dev.gorp.app.data.image.ImageSettings
import dev.gorp.app.data.image.Illustrations
import java.io.File

class GoRPApp : Application() {
    /** 崩溃记录与运行日志（filesDir/crash/），见 [dev.gorp.app.data.CrashLog]。 */
    val crashLog by lazy { dev.gorp.app.data.CrashLog(File(filesDir, "crash")) }

    /** 版本号，写进崩溃记录和导出的日志。 */
    val versionLabel get() = "${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})"

    val database by lazy { GoRPDatabase.open(this) }
    val cards by lazy { CardLibrary(File(filesDir, "cards"), database.cards()) }
    val settings by lazy { ModelSettings(this) }
    val presets by lazy { PresetStore(this) }
    val setups by lazy { CardSetups(File(filesDir, "setups")) }
    val profiles by lazy { CardProfiles(File(filesDir, "profiles")) }
    val sheets by lazy { SheetStore(this) }
    val memory by lazy { MemoryStore(File(filesDir, "memory")) }
    val branches by lazy { dev.gorp.app.chat.Branches(File(filesDir, "branches.json"), database.chats(), database.messages(), filesDir) }
    val appearance by lazy { dev.gorp.app.ui.theme.Appearance(this) }

    /** 生成任务的作用域：主线程调度，活得和进程一样长。 */
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val client by lazy { LlmClient() }
    private val templates by lazy { SandboxTemplateEngine(this) }
    private val globals by lazy { GlobalVariables(File(filesDir, "variables/global.json")) }
    val books by lazy { Worldbooks(File(filesDir, "worldbooks")) }
    private val web by lazy { Web() }
    val images by lazy { ImageSettings(this, settings) }
    val scripts by lazy { dev.gorp.app.data.story.StoryScripts(File(filesDir, "scripts")) }
    /** 各阶段一个目录；头一次用时把旧版放在根目录的 Skill 迁进正文，并清掉各卡阶段名单里对不上的名字。 */
    val skills by lazy { dev.gorp.app.data.story.StagePresets(File(filesDir, "skills")).also { store ->
        store.migrate(setups)
        // 旧「分镜指令」文本框转成插图阶段的 Skill，转完把预设里的字段清掉。
        store.migrateStoryboards(images.styles.value, setups).forEach { images.saveStyle(it.copy(storyboard = "")) }
    } }
    private val illustrations by lazy { Illustrations(File(filesDir, "illustrations")) }

    /** 掷骰与检定的流水。面板、正文注记和卡片脚本的 `AcuDice` 都读这一份。 */
    val dice by lazy { dev.gorp.app.chat.DiceService() }

    /** 联网搜索插件：每局的开关记在 plugins/web-chats.json，没拨过的局沿用卡设置的「联网」。 */
    val webSearch by lazy { dev.gorp.app.plugin.WebPlugin(web, File(filesDir, "plugins/web-chats.json")) }

    /**
     * 联网总闸：插件页把「联网搜索」停用后返回 false。
     * 前台本来就走插件通道（停用就不叫 [webSearch]），工作台原来绕过它、自己认「联网」按钮，
     * 现在两边都问这一个判断：关着就是真关，不是只藏图标。
     */
    fun webGateOn(): Boolean = plugins.store.isEnabled(dev.gorp.app.plugin.Builtins.WEB.id)

    val plugins: dev.gorp.app.plugin.PluginHost by lazy {
        val host = dev.gorp.app.plugin.PluginHost(this, dev.gorp.app.plugin.PluginStore(File(filesDir, "plugins"), dev.gorp.app.plugin.Builtins.ALL), client, settings)
        // 骰子的属性从这一局的记录表读（和正文填表同一份），读不到才退回 MVU 变量；
        // 表驱动的行动选项走宿主已有的 Input 效果，和外部插件同一个通道。
        host.bind(
            dev.gorp.app.plugin.ScriptPlugin(scripts, memory),
            webSearch,
            dev.gorp.app.plugin.DicePlugin(
                dice,
                sheets = { chatId -> chats.sheetList(chatId) },
                tables = { chatId -> chats.latestTables(chatId) },
                bodyOptions = { chatId -> chats.options(chatId) },
                input = { chatId, text -> host.notify(chatId, "骰子", dev.gorp.app.plugin.PluginEffect.Input(text)) },
                hero = { settings.userName.value },
            ),
        )
        host
    }
    /** 插图的参考图库（vibe、角色参考）；编码过的 vibe 也缓存在这里。 */
    val imageReferences by lazy { dev.gorp.app.data.image.ImageReferences(File(filesDir, "image-refs")) }
    private val pictures by lazy {
        dev.gorp.app.plugin.ImagePlugin(images, illustrations, settings, client, dev.gorp.app.data.image.ImageClient(references = imageReferences), imageReferences, skills) { profiles.get(it)?.image }
    }
    val chats by lazy { ChatEngine(database.chats(), database.messages(), cards, books, settings, presets, setups, profiles, sheets, memory, client, templates, globals, web, pictures, illustrations, scripts, skills, scope, plugins, File(filesDir, "notes"), branches, filesDir).also { engine -> plugins.bind(pictures) } }
    val workbench by lazy { Workbench(File(filesDir, "workbench"), chats, profiles, setups, sheets, settings, client, web, scope, webGate = ::webGateOn) }
    val debugger by lazy { dev.gorp.app.chat.Debugger(chats, profiles, setups, settings, client) }
    // 卡片脚本的 AcuDice.* 要看骰子插件开没开：关掉之后脚本也掷不出骰子（不是只藏面板）。
    val frameCalls by lazy {
        FrameCalls(chats, books, settings, client, templates, globals, dice, { plugins.store.isEnabled(dev.gorp.app.plugin.Builtins.DICE.id) })
    }

    override fun onCreate() {
        super.onCreate()
        // 最先装：后面初始化崩了也能记下来。记完交回系统默认处理（弹「已停止」、结束进程）。
        crashLog.install { versionLabel }
        crashLog.note("app", "启动 $versionLabel")
        KeepAlive.watch(this, scope)
        // 上次进程被杀（覆盖安装、系统回收）时没跑完的初始化/改造，接着跑。
        // resume() 会触发 workbench → chats → plugins 整套 lazy 构建（读盘、开库、建对象图），
        // 放主线程会拖慢首帧；它内部只用 scope.launch 起任务，从后台调用一样安全。
        scope.launch(Dispatchers.Default) {
            runCatching { workbench.resume() }
                .onFailure { crashLog.note("resume", "续跑失败：${it.javaClass.simpleName}") }
        }
    }

    /** 导出日志的抬头：版本、系统、机型。 */
    fun logHeader() = buildString {
        append("GoRP 日志\n")
        append("版本：").append(versionLabel).append('\n')
        append("系统：Android ").append(android.os.Build.VERSION.RELEASE).append("（API ").append(android.os.Build.VERSION.SDK_INT).append("）\n")
        append("机型：").append(android.os.Build.MANUFACTURER).append(' ').append(android.os.Build.MODEL).append('\n')
    }

    /** 本进程最近的系统日志（logcat 只给自己进程的，不需要权限）；读不出就空着。 */
    fun processLogcat(): String = runCatching {
        val process = ProcessBuilder("logcat", "-d", "-t", "800", "--pid=${android.os.Process.myPid()}").redirectErrorStream(true).start()
        process.inputStream.bufferedReader().use { it.readText() }.also { process.destroy() }
    }.getOrDefault("")

    /** 导出日志（设置页和卡库提示共用）：抬头、崩溃记录、运行记录、本进程 logcat，全部脱敏；导出后崩溃提示算看过。 */
    fun exportLog(out: java.io.OutputStream) {
        crashLog.export(out, logHeader(), processLogcat())
        crashLog.acknowledge()
    }

    /** 某张插图的文件。 */
    fun illustrationFile(chatId: String, id: String) = File(File(filesDir, "illustrations/$chatId"), "$id.png")
}
