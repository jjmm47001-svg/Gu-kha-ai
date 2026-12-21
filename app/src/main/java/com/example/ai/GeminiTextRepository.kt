package com.example.ai

import com.google.firebase.Firebase
import com.google.firebase.ai.GenerativeModel
import com.google.firebase.ai.ai
import com.google.firebase.ai.type.Content
import com.google.firebase.ai.type.ThinkingLevel
import com.google.firebase.ai.type.Tool
import com.google.firebase.ai.type.content
import com.google.firebase.ai.type.generationConfig
import com.google.firebase.ai.type.thinkingConfig
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow

data class GroundingSource(
    val title: String,
    val uri: String,
    val domain: String
)

data class GroundedSearchChunk(
    val text: String,
    val sources: List<GroundingSource>,
    val searchQueries: List<String>,
    val isDone: Boolean = false
)

class GeminiTextRepository {

    private fun buildTextModel(
        modelId: String,
        thinkingLevel: ThinkingLevel,
        systemInstructionText: String?,
        useGoogleSearch: Boolean = false
    ): GenerativeModel {
        val sysContent = systemInstructionText?.trim()?.takeIf { it.isNotEmpty() }?.let {
            content { text(it) }
        }
        val tools = if (useGoogleSearch) listOf(Tool.googleSearch()) else null
        return Firebase.ai.generativeModel(
            modelName = modelId,
            generationConfig = generationConfig {
                thinkingConfig = thinkingConfig {
                    this.thinkingLevel = thinkingLevel
                }
            },
            tools = tools,
            systemInstruction = sysContent
        )
    }

    private fun buildFallbackModel(
        systemInstructionText: String?,
        useGoogleSearch: Boolean = false
    ): GenerativeModel = buildTextModel(
        modelId = StudioChatModel.FLASH_LITE.modelId,
        thinkingLevel = ThinkingLevel.MINIMAL,
        systemInstructionText = systemInstructionText,
        useGoogleSearch = useGoogleSearch
    )

    fun streamChatTurn(
        modelSpec: StudioChatModel,
        systemInstruction: String,
        history: List<Content>,
        userMessage: String,
        deepThinking: Boolean = false
    ): Flow<String> = flow {
        val level = if ((modelSpec == StudioChatModel.CARBON || modelSpec == StudioChatModel.HYDROGEN) && deepThinking) {
            ThinkingLevel.MEDIUM
        } else {
            modelSpec.defaultThinkingLevel
        }
        val effectiveSystem = withGuKhaIdentity(systemInstruction)
        val primary = buildTextModel(
            modelId = modelSpec.modelId,
            thinkingLevel = level,
            systemInstructionText = effectiveSystem
        )
        val fallback = if (modelSpec == StudioChatModel.FLASH_LITE) {
            null
        } else {
            buildFallbackModel(systemInstructionText = effectiveSystem)
        }

        val fullText = runAiWithFallback(primary = primary, fallback = fallback) { model ->
            val chat = model.startChat(history = history)
            val accumulated = StringBuilder()
            chat.sendMessageStream(userMessage).collect { chunk ->
                val delta = chunk.text
                if (!delta.isNullOrEmpty()) {
                    accumulated.append(delta)
                    emit(accumulated.toString())
                }
            }
            accumulated.toString()
        }
        if (fullText.isBlank()) {
            throw IllegalStateException("Model returned an empty response.")
        }
    }

    fun streamIntelligenceTask(
        modelSpec: StudioChatModel,
        prompt: String,
        deepThinking: Boolean = false
    ): Flow<String> = flow {
        val level = if (modelSpec == StudioChatModel.CARBON && deepThinking) {
            ThinkingLevel.MEDIUM
        } else {
            modelSpec.defaultThinkingLevel
        }
        val systemText = withGuKhaIdentity(
            "You are GU KHA AI Intelligence. Provide high-signal, well-formatted responses."
        )
        val primary = buildTextModel(
            modelId = modelSpec.modelId,
            thinkingLevel = level,
            systemInstructionText = systemText
        )
        val fallback = if (modelSpec == StudioChatModel.FLASH_LITE) {
            null
        } else {
            buildFallbackModel(systemInstructionText = systemText)
        }
        val fullText = runAiWithFallback(primary = primary, fallback = fallback) { model ->
            val accumulated = StringBuilder()
            model.generateContentStream(prompt).collect { chunk ->
                val delta = chunk.text
                if (!delta.isNullOrEmpty()) {
                    accumulated.append(delta)
                    emit(accumulated.toString())
                }
            }
            accumulated.toString()
        }
        if (fullText.isBlank()) {
            throw IllegalStateException("Model returned an empty response.")
        }
    }

    fun streamGroundedSearch(query: String): Flow<GroundedSearchChunk> = flow {
        val systemText = withGuKhaIdentity(
            "You are a real-time research assistant grounded with Google Search. " +
                "Provide accurate, up-to-date answers with clear facts, dates, and structured sections."
        )
        val primary = buildTextModel(
            modelId = StudioChatModel.HELIUM.modelId,
            thinkingLevel = ThinkingLevel.LOW,
            systemInstructionText = systemText,
            useGoogleSearch = true
        )
        val fallback = buildFallbackModel(
            systemInstructionText = systemText,
            useGoogleSearch = true
        )

        var collectedSources = emptyList<GroundingSource>()
        var collectedQueries = emptyList<String>()
        val accumulated = StringBuilder()

        runAiWithFallback(primary = primary, fallback = fallback) { model ->
            accumulated.clear()
            collectedSources = emptyList()
            collectedQueries = emptyList()

            model.generateContentStream(query).collect { chunk ->
                val delta = chunk.text
                if (!delta.isNullOrEmpty()) {
                    accumulated.append(delta)
                }
                val grounding = chunk.candidates.firstOrNull()?.groundingMetadata
                if (grounding != null) {
                    val webSources = grounding.groundingChunks.mapNotNull { gChunk ->
                        val web = gChunk.web ?: return@mapNotNull null
                        val uri = web.uri ?: return@mapNotNull null
                        GroundingSource(
                            title = web.title?.ifBlank { null } ?: web.domain ?: uri,
                            uri = uri,
                            domain = web.domain ?: ""
                        )
                    }.distinctBy { it.uri }
                    if (webSources.isNotEmpty()) {
                        collectedSources = (collectedSources + webSources).distinctBy { it.uri }
                    }
                    if (grounding.webSearchQueries.isNotEmpty()) {
                        collectedQueries = (collectedQueries + grounding.webSearchQueries).distinct()
                    }
                }
                if (accumulated.isNotEmpty() || collectedSources.isNotEmpty()) {
                    emit(
                        GroundedSearchChunk(
                            text = accumulated.toString(),
                            sources = collectedSources,
                            searchQueries = collectedQueries,
                            isDone = false
                        )
                    )
                }
            }
        }

        if (accumulated.isBlank()) {
            throw IllegalStateException("Search grounding returned an empty response.")
        }
        emit(
            GroundedSearchChunk(
                text = accumulated.toString(),
                sources = collectedSources,
                searchQueries = collectedQueries,
                isDone = true
            )
        )
    }
}
