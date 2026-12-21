package com.example.ai

import android.content.Context
import android.util.Base64
import android.util.Log
import com.example.BuildConfig
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.concurrent.TimeUnit

private const val TAG = "GeminiVideoRepo"
private const val INTERACTIONS_BASE_URL = "https://generativelanguage.googleapis.com/v1beta/interactions"
private const val VIDEO_MODEL_ID = "gemini-omni-1.2-flash"
private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()

sealed interface VideoProgress {
    data class Status(val message: String, val interactionId: String? = null) : VideoProgress
    data class Completed(val videoFile: File, val interactionId: String) : VideoProgress
}

class GeminiVideoRepository {
    private val httpClient = OkHttpClient.Builder()
        .connectTimeout(30, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .writeTimeout(30, TimeUnit.SECONDS)
        .build()

    fun isApiKeyConfigured(): Boolean {
        val key = BuildConfig.GEMINI_API_KEY
        return key.isNotBlank() && key != "MY_GEMINI_API_KEY"
    }

    fun generateVideo(
        context: Context,
        prompt: String,
        aspectRatio: VideoAspectOption
    ): Flow<VideoProgress> = flow {
        val apiKey = BuildConfig.GEMINI_API_KEY
        if (apiKey.isBlank() || apiKey == "MY_GEMINI_API_KEY") {
            throw IllegalStateException(
                "GEMINI_API_KEY is not configured. Add GEMINI_API_KEY in the AI Studio Secrets panel to generate videos with $VIDEO_MODEL_ID."
            )
        }

        emit(VideoProgress.Status("Submitting video job to $VIDEO_MODEL_ID (${aspectRatio.apiValue})..."))

        val payload = JSONObject().apply {
            put("model", VIDEO_MODEL_ID)
            put("input", prompt)
            put("background", true)
            put(
                "generation_config",
                JSONObject().apply {
                    put("aspect_ratio", aspectRatio.apiValue)
                }
            )
        }

        val initialJson = withContext(Dispatchers.IO) {
            val request = Request.Builder()
                .url(INTERACTIONS_BASE_URL)
                .addHeader("x-goog-api-key", apiKey)
                .addHeader("Content-Type", "application/json")
                .post(payload.toString().toRequestBody(JSON_MEDIA_TYPE))
                .build()

            httpClient.newCall(request).execute().use { response ->
                val body = response.body?.string().orEmpty()
                if (!response.isSuccessful) {
                    throw IllegalStateException(parseApiError(response.code, body))
                }
                JSONObject(body)
            }
        }

        val interactionId = initialJson.optString("id", "").ifBlank {
            initialJson.optString("name", "").substringAfterLast('/')
        }
        var currentJson = initialJson
        var status = currentJson.optString("status", "in_progress").lowercase()

        var pollAttempt = 0
        val maxPolls = 60 // Up to ~5 minutes at 5s intervals
        while (status != "completed" && status != "succeeded" && status != "done") {
            if (status == "failed" || status == "cancelled" || status == "canceled") {
                val errMsg = currentJson.optJSONObject("error")?.optString("message")
                    ?: "Video generation $status."
                throw IllegalStateException(errMsg)
            }
            if (interactionId.isBlank()) {
                throw IllegalStateException("Interactions API did not return an interaction ID.")
            }
            if (pollAttempt >= maxPolls) {
                throw IllegalStateException("Video generation timed out while polling interaction $interactionId.")
            }

            pollAttempt++
            emit(
                VideoProgress.Status(
                    message = "Rendering video frames (poll $pollAttempt, status: $status)...",
                    interactionId = interactionId
                )
            )
            delay(5_000L)

            currentJson = withContext(Dispatchers.IO) {
                val pollRequest = Request.Builder()
                    .url("$INTERACTIONS_BASE_URL/$interactionId")
                    .addHeader("x-goog-api-key", apiKey)
                    .get()
                    .build()

                httpClient.newCall(pollRequest).execute().use { response ->
                    val body = response.body?.string().orEmpty()
                    if (!response.isSuccessful) {
                        throw IllegalStateException(parseApiError(response.code, body))
                    }
                    JSONObject(body)
                }
            }
            status = currentJson.optString("status", "in_progress").lowercase()
        }

        emit(VideoProgress.Status("Downloading generated video...", interactionId = interactionId))

        val outputFile = withContext(Dispatchers.IO) {
            extractAndSaveVideo(context, currentJson, apiKey, interactionId.ifBlank { "video_${System.currentTimeMillis()}" })
        }
        emit(VideoProgress.Completed(videoFile = outputFile, interactionId = interactionId))
    }

    private fun extractAndSaveVideo(
        context: Context,
        interactionJson: JSONObject,
        apiKey: String,
        fileId: String
    ): File {
        val outputs = interactionJson.optJSONArray("outputs") ?: JSONArray()
        var videoUri: String? = null
        var videoBase64: String? = null

        for (i in 0 until outputs.length()) {
            val item = outputs.optJSONObject(i) ?: continue
            val type = item.optString("type", "").lowercase()
            val mime = item.optString("mime_type", item.optString("mimeType", "")).lowercase()
            if (type == "video" || mime.startsWith("video/")) {
                val uri = item.optString("uri", item.optString("url", ""))
                val data = item.optString("data", "")
                if (uri.isNotBlank()) {
                    videoUri = uri
                    break
                }
                if (data.isNotBlank()) {
                    videoBase64 = data
                    break
                }
            }
            // Check nested content/parts if wrapped
            val contentObj = item.optJSONObject("content")
            val parts = contentObj?.optJSONArray("parts")
            if (parts != null) {
                for (p in 0 until parts.length()) {
                    val part = parts.optJSONObject(p) ?: continue
                    val fileData = part.optJSONObject("file_data") ?: part.optJSONObject("fileData")
                    val uri = fileData?.optString("file_uri", fileData.optString("fileUri", "")).orEmpty()
                    if (uri.isNotBlank()) {
                        videoUri = uri
                        break
                    }
                    val inlineData = part.optJSONObject("inline_data") ?: part.optJSONObject("inlineData")
                    val b64 = inlineData?.optString("data", "").orEmpty()
                    if (b64.isNotBlank()) {
                        videoBase64 = b64
                        break
                    }
                }
            }
            if (videoUri != null || videoBase64 != null) break
        }

        val targetDir = File(context.cacheDir, "generated_videos").apply { mkdirs() }
        val safeName = fileId.replace(Regex("[^a-zA-Z0-9_\\-]"), "_").take(40)
        val outFile = File(targetDir, "gemini_${safeName}_${System.currentTimeMillis()}.mp4")

        when {
            !videoBase64.isNullOrBlank() -> {
                val bytes = Base64.decode(videoBase64, Base64.DEFAULT)
                outFile.writeBytes(bytes)
            }
            !videoUri.isNullOrBlank() -> {
                val reqBuilder = Request.Builder().url(videoUri).get()
                if (videoUri.contains("generativelanguage.googleapis.com")) {
                    reqBuilder.addHeader("x-goog-api-key", apiKey)
                }
                httpClient.newCall(reqBuilder.build()).execute().use { resp ->
                    if (!resp.isSuccessful) {
                        throw IllegalStateException("Failed to download video (HTTP ${resp.code}).")
                    }
                    val stream = resp.body?.byteStream()
                        ?: throw IllegalStateException("Empty video download body.")
                    outFile.outputStream().use { out ->
                        stream.copyTo(out)
                    }
                }
            }
            else -> {
                Log.e(TAG, "No video output found in interaction response: $interactionJson")
                throw IllegalStateException("Interaction completed without a downloadable video output.")
            }
        }
        return outFile
    }

    private fun parseApiError(statusCode: Int, rawBody: String): String {
        return try {
            val err = JSONObject(rawBody).optJSONObject("error")
            val msg = err?.optString("message").orEmpty()
            if (msg.isNotBlank()) "Interactions API ($statusCode): $msg"
            else "Interactions API failed with HTTP $statusCode."
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            "Interactions API failed with HTTP $statusCode."
        }
    }
}
