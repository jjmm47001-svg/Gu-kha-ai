package com.example.ai

import android.util.Log
import com.google.firebase.ai.GenerativeModel
import com.google.firebase.ai.type.AspectRatio
import com.google.firebase.ai.type.ImageSize
import com.google.firebase.ai.type.QuotaExceededException
import com.google.firebase.ai.type.RequestTimeoutException
import com.google.firebase.ai.type.ServerException
import com.google.firebase.ai.type.ThinkingLevel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withTimeout

private const val TAG = "AiFailover"
const val PRIMARY_AI_TIMEOUT_MS = 25_000L
const val FALLBACK_AI_TIMEOUT_MS = 35_000L
const val IMAGE_GEN_TIMEOUT_MS = 60_000L

const val GU_KHA_IDENTITY_INSTRUCTION =
    "Your name is GU KHA AI. You were made by ANIRUDHA MALLICK from CHU CHU LAL COMPANY. " +
        "If anyone asks your name, who you are, who made you, or who created you, " +
        "reply clearly: \"I am GU KHA AI I am made by ANIRUDHA MALLICK from CHU CHU LAL COMPANY\""

fun withGuKhaIdentity(additionalInstruction: String?): String {
    val extra = additionalInstruction?.trim().orEmpty()
    return if (extra.isEmpty()) {
        GU_KHA_IDENTITY_INSTRUCTION
    } else {
        "$GU_KHA_IDENTITY_INSTRUCTION\n\n$extra"
    }
}

enum class StudioChatModel(
    val modelId: String,
    val displayName: String,
    val badge: String,
    val description: String,
    val defaultThinkingLevel: ThinkingLevel
) {
    HYDROGEN(
        modelId = "gemini-4-hydrogen",
        displayName = "Gemini 4 Hydrogen",
        badge = "Fast Flagship",
        description = "High-intelligence everyday reasoning, coding & multimodal chat",
        defaultThinkingLevel = ThinkingLevel.LOW
    ),
    CARBON(
        modelId = "gemini-4-carbon",
        displayName = "Gemini 4 Carbon",
        badge = "Deep Reasoning",
        description = "Complex analysis, system design & multi-step logic",
        defaultThinkingLevel = ThinkingLevel.LOW
    ),
    NEON(
        modelId = "gemini-4-neon",
        displayName = "Gemini 4 Neon",
        badge = "Interactive Pro",
        description = "Rich interactive workflows, code & multimodal reasoning",
        defaultThinkingLevel = ThinkingLevel.LOW
    ),
    HELIUM(
        modelId = "gemini-helium",
        displayName = "Gemini Helium",
        badge = "General & Search",
        description = "Balanced general intelligence & Google Search grounding",
        defaultThinkingLevel = ThinkingLevel.LOW
    ),
    FLASH_LITE(
        modelId = "gemini-3.5-flash-lite",
        displayName = "Gemini 3.5 Flash-Lite",
        badge = "Ultra-Fast",
        description = "Low-latency replies, quick summaries & drafts",
        defaultThinkingLevel = ThinkingLevel.MINIMAL
    );

    companion object {
        fun fromId(id: String): StudioChatModel =
            entries.firstOrNull { it.modelId == id } ?: HYDROGEN
    }
}

enum class ChatbotRolePreset(
    val roleName: String,
    val systemPrompt: String
) {
    ASSISTANT(
        roleName = "Studio Assistant",
        systemPrompt = "You are a helpful, articulate AI studio assistant. Give clear, accurate, well-structured answers."
    ),
    ARCHITECT(
        roleName = "Deep Architect",
        systemPrompt = "You are a principal systems architect. Break down problems rigorously, highlight trade-offs, edge cases, and concrete next steps."
    ),
    RESEARCHER(
        roleName = "Research Analyst",
        systemPrompt = "You are a meticulous research analyst. Synthesize facts objectively, surface assumptions, and organize findings into concise takeaways."
    ),
    CREATIVE(
        roleName = "Creative Director",
        systemPrompt = "You are a bold creative director. Generate vivid concepts, visual storyboards, and original copy tailored to the user's vision."
    ),
    CUSTOM(
        roleName = "Custom Persona",
        systemPrompt = "Follow the user's custom instructions carefully and concisely."
    )
}

enum class IntelligenceTaskMode(
    val label: String,
    val suggestedModel: StudioChatModel,
    val promptPrefix: String
) {
    DEEP_REASON(
        label = "Deep Reason",
        suggestedModel = StudioChatModel.HYDROGEN,
        promptPrefix = "Analyze the following problem deeply. Lay out step-by-step reasoning, risks, and an actionable recommendation:\n\n"
    ),
    INTERACTIVE_BUILD(
        label = "Interactive Plan",
        suggestedModel = StudioChatModel.NEON,
        promptPrefix = "Create a practical, interactive step-by-step implementation blueprint for:\n\n"
    ),
    GENERAL_POLISH(
        label = "Rewrite & Polish",
        suggestedModel = StudioChatModel.HELIUM,
        promptPrefix = "Refine, clarify, and elevate the following content while preserving its core intent:\n\n"
    ),
    QUICK_TLDR(
        label = "Fast TL;DR",
        suggestedModel = StudioChatModel.FLASH_LITE,
        promptPrefix = "Summarize the key points and immediate action items in crisp bullet points:\n\n"
    )
}

enum class ImageResolutionOption(
    val label: String,
    val sdkSize: ImageSize
) {
    RES_1K("1K", ImageSize.SIZE_1K),
    RES_2K("2K", ImageSize.SIZE_2K),
    RES_4K("4K", ImageSize.SIZE_4K)
}

enum class ImageAspectOption(
    val label: String,
    val sdkRatio: AspectRatio
) {
    SQUARE("1:1", AspectRatio.SQUARE_1x1),
    LANDSCAPE("16:9", AspectRatio.LANDSCAPE_16x9),
    PORTRAIT("9:16", AspectRatio.PORTRAIT_9x16),
    CLASSIC("4:3", AspectRatio.LANDSCAPE_4x3),
    TALL("3:4", AspectRatio.PORTRAIT_3x4)
}

enum class VideoAspectOption(
    val label: String,
    val apiValue: String
) {
    LANDSCAPE("16:9 Landscape", "16:9"),
    PORTRAIT("9:16 Portrait", "9:16")
}

enum class LiveVoiceOption(val voiceName: String, val subtitle: String) {
    AOEDE("Aoede", "Warm & expressive"),
    PUCK("Puck", "Upbeat & conversational"),
    CHARON("Charon", "Calm & grounded"),
    KORE("Kore", "Crisp & clear"),
    FENRIR("Fenrir", "Deep & resonant")
}

private val TRANSIENT_HTTP_STATUS_REGEX = Regex("\\b(?:429|503|504)\\b")
private val NON_TRANSIENT_HTTP_STATUS_REGEX = Regex("\\b(?:400|401|403)\\b")
private val TRANSIENT_SERVER_ERROR_PHRASES = listOf(
    "unavailable",
    "overloaded",
    "high demand",
    "resource exhausted",
    "resource_exhausted",
    "quota",
    "rate limit",
    "too many requests",
    "deadline exceeded",
)

fun isTransientAiFailure(e: Exception): Boolean {
    if (e is RequestTimeoutException || e is QuotaExceededException) {
        return true
    }
    if (e is ServerException) {
        val message = e.message.orEmpty().lowercase()
        if ("app check" in message || NON_TRANSIENT_HTTP_STATUS_REGEX.containsMatchIn(message)) {
            return false
        }
        return TRANSIENT_HTTP_STATUS_REGEX.containsMatchIn(message) ||
            TRANSIENT_SERVER_ERROR_PHRASES.any { phrase -> phrase in message }
    }
    return false
}

suspend fun <T> runAiWithFallback(
    primary: GenerativeModel,
    fallback: GenerativeModel?,
    block: suspend (GenerativeModel) -> T
): T {
    if (fallback == null) {
        return withTimeout(FALLBACK_AI_TIMEOUT_MS) { block(primary) }
    }
    try {
        return withTimeout(PRIMARY_AI_TIMEOUT_MS) { block(primary) }
    } catch (e: TimeoutCancellationException) {
        currentCoroutineContext().ensureActive()
        Log.w(TAG, "Primary model timed out after ${PRIMARY_AI_TIMEOUT_MS}ms; failing over", e)
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        if (!isTransientAiFailure(e)) {
            throw e
        }
        Log.w(TAG, "Primary model hit transient error; failing over", e)
    }
    return withTimeout(FALLBACK_AI_TIMEOUT_MS) { block(fallback) }
}
