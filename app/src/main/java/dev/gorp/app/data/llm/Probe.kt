package dev.gorp.app.data.llm

/** 检测：用编辑中的服务配置真的调一次这个模型，返回一句结果，失败抛异常。生图不真出图，只看能不能列出模型。 */
object Probe {
    suspend fun check(service: Service, model: ServiceModel): String {
        val single = service.copy(models = listOf(model))
        val started = System.currentTimeMillis()
        val detail = when (model.kind) {
            ModelKind.CHAT -> {
                val config = single.text().singleOrNull() ?: throw LlmException("这个服务没有对话协议")
                val reply = LlmClient().complete(config.copy(maxTokens = 1024, contextSize = 0), Prompt("", listOf(PromptMessage("user", "Hi"))), emptyList(), emptyList())
                reply.text.trim().take(24).ifEmpty { "空回复（${reply.finish ?: "无结束原因"}）" }
            }
            ModelKind.IMAGE -> "地址通了，共 ${ModelCatalog.list(single).size} 个模型"
            ModelKind.EMBEDDING -> "${Retrieval().embed(single.retrieval(ModelKind.EMBEDDING).single(), listOf("hi")).firstOrNull()?.size ?: 0} 维"
            ModelKind.RERANK -> "排出 ${Retrieval().rerank(single.retrieval(ModelKind.RERANK).single(), "hi", listOf("hello", "world")).size} 条"
            ModelKind.TTS -> "${Speech().speak(single.retrieval(ModelKind.TTS).single(), "你好").bytes.size / 1024} KB 音频"
        }
        return "${System.currentTimeMillis() - started} ms · $detail"
    }
}
