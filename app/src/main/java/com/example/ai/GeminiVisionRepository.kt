package com.example.ai

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.util.Log
import com.google.firebase.Firebase
import com.google.firebase.ai.ai
import com.google.firebase.ai.type.ImageConfig
import com.google.firebase.ai.type.ImagePart
import com.google.firebase.ai.type.ResponseModality
import com.google.firebase.ai.type.ThinkingLevel
import com.google.firebase.ai.type.content
import com.google.firebase.ai.type.generationConfig
import com.google.firebase.ai.type.thinkingConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import java.io.ByteArrayOutputStream
import kotlin.math.max

private const val TAG = "GeminiVisionRepo"
private const val IMAGE_GEN_MODEL_PRIMARY = "gemini-nano-banana-3"

class GeminiVisionRepository {

    suspend fun generateOrEditImage(
        prompt: String,
        resolution: ImageResolutionOption,
        aspectRatio: ImageAspectOption,
        referenceBitmap: Bitmap? = null
    ): Bitmap = withTimeout(IMAGE_GEN_TIMEOUT_MS) {
        val config = generationConfig {
            responseModalities = listOf(ResponseModality.IMAGE)
            imageConfig = ImageConfig.builder()
                .setImageSize(resolution.sdkSize)
                .setAspectRatio(aspectRatio.sdkRatio)
                .build()
        }
        val model = Firebase.ai.generativeModel(
            modelName = IMAGE_GEN_MODEL_PRIMARY,
            generationConfig = config
        )

        val response = if (referenceBitmap != null) {
            val scaled = scaleBitmapSafely(referenceBitmap, 1536)
            model.generateContent(
                content {
                    image(scaled)
                    text(prompt)
                }
            )
        } else {
            model.generateContent(prompt)
        }

        val imagePart = response.candidates.firstOrNull()
            ?.content?.parts?.filterIsInstance<ImagePart>()
            ?.firstOrNull()

        imagePart?.image
            ?: throw IllegalStateException("No image was returned by $IMAGE_GEN_MODEL_PRIMARY.")
    }

    fun streamImageAnalysis(
        bitmap: Bitmap,
        prompt: String
    ): Flow<String> = flow {
        val safeBitmap = withContext(Dispatchers.Default) {
            scaleBitmapSafely(bitmap, 1536)
        }
        val sysContent = content { text(GU_KHA_IDENTITY_INSTRUCTION) }
        val primary = Firebase.ai.generativeModel(
            modelName = StudioChatModel.NEON.modelId,
            generationConfig = generationConfig {
                thinkingConfig = thinkingConfig {
                    thinkingLevel = ThinkingLevel.LOW
                }
            },
            systemInstruction = sysContent
        )
        val fallback = Firebase.ai.generativeModel(
            modelName = StudioChatModel.FLASH_LITE.modelId,
            generationConfig = generationConfig {
                thinkingConfig = thinkingConfig {
                    thinkingLevel = ThinkingLevel.MINIMAL
                }
            },
            systemInstruction = sysContent
        )

        val inputContent = content {
            image(safeBitmap)
            text(prompt)
        }

        val fullText = runAiWithFallback(primary = primary, fallback = fallback) { model ->
            val accumulated = StringBuilder()
            model.generateContentStream(inputContent).collect { chunk ->
                val delta = chunk.text
                if (!delta.isNullOrEmpty()) {
                    accumulated.append(delta)
                    emit(accumulated.toString())
                }
            }
            accumulated.toString()
        }

        if (fullText.isBlank()) {
            throw IllegalStateException("Image analysis returned an empty response.")
        }
    }

    suspend fun decodeUriToBitmap(context: Context, uri: Uri): Bitmap =
        withContext(Dispatchers.IO) {
            context.contentResolver.openInputStream(uri)?.use { stream ->
                val raw = BitmapFactory.decodeStream(stream)
                    ?: throw IllegalStateException("Unable to decode selected image.")
                scaleBitmapSafely(raw, 1536)
            } ?: throw IllegalStateException("Unable to open selected image.")
        }

    private fun scaleBitmapSafely(source: Bitmap, maxDimension: Int): Bitmap {
        val width = source.width
        val height = source.height
        val longest = max(width, height)
        if (longest <= maxDimension) return source
        val scale = maxDimension.toFloat() / longest.toFloat()
        val targetW = (width * scale).toInt().coerceAtLeast(1)
        val targetH = (height * scale).toInt().coerceAtLeast(1)
        val scaled = Bitmap.createScaledBitmap(source, targetW, targetH, true)

        // Ensure encoded payload stays well under 20MB inline limit
        val baos = ByteArrayOutputStream()
        scaled.compress(Bitmap.CompressFormat.JPEG, 90, baos)
        Log.d(TAG, "Scaled bitmap to ${targetW}x${targetH} (${baos.size() / 1024} KB)")
        return scaled
    }
}
