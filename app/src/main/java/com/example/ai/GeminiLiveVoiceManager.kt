package com.example.ai

import android.util.Log
import com.google.firebase.Firebase
import com.google.firebase.ai.ai
import com.google.firebase.ai.type.AudioTranscriptionConfig
import com.google.firebase.ai.type.LiveSession
import com.google.firebase.ai.type.PublicPreviewAPI
import com.google.firebase.ai.type.ResponseModality
import com.google.firebase.ai.type.SpeechConfig
import com.google.firebase.ai.type.Voice
import com.google.firebase.ai.type.content
import com.google.firebase.ai.type.liveAudioConversationConfig
import com.google.firebase.ai.type.liveGenerationConfig
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private const val TAG = "GeminiLiveVoice"
private const val LIVE_MODEL_ID = "gemini-4-live"

data class LiveTranscriptTurn(
    val id: Long,
    val speaker: String,
    val text: String
)

sealed interface LiveVoiceUiState {
    data object Idle : LiveVoiceUiState
    data object Connecting : LiveVoiceUiState
    data class Active(
        val liveInputText: String,
        val liveOutputText: String,
        val turns: List<LiveTranscriptTurn>,
        val goAwayNotice: String? = null
    ) : LiveVoiceUiState
    data class Error(val message: String) : LiveVoiceUiState
}

@OptIn(PublicPreviewAPI::class)
class GeminiLiveVoiceManager {
    private val _state = MutableStateFlow<LiveVoiceUiState>(LiveVoiceUiState.Idle)
    val state: StateFlow<LiveVoiceUiState> = _state.asStateFlow()

    private var activeSession: LiveSession? = null
    private var sessionJob: Job? = null
    private val turns = mutableListOf<LiveTranscriptTurn>()
    private var currentInput = StringBuilder()
    private var currentOutput = StringBuilder()
    private var turnCounter = 0L

    fun startSession(
        scope: CoroutineScope,
        voice: LiveVoiceOption,
        systemPrompt: String
    ) {
        if (_state.value is LiveVoiceUiState.Connecting || _state.value is LiveVoiceUiState.Active) {
            return
        }
        turns.clear()
        currentInput.clear()
        currentOutput.clear()
        _state.value = LiveVoiceUiState.Connecting

        sessionJob = scope.launch {
            try {
                val config = liveGenerationConfig {
                    responseModality = ResponseModality.AUDIO
                    speechConfig = SpeechConfig(voice = Voice(voice.voiceName))
                    inputAudioTranscription = AudioTranscriptionConfig()
                    outputAudioTranscription = AudioTranscriptionConfig()
                }
                val sysContent = content { text(withGuKhaIdentity(systemPrompt)) }
                val liveModel = Firebase.ai.liveModel(
                    modelName = LIVE_MODEL_ID,
                    generationConfig = config,
                    systemInstruction = sysContent
                )
                val session = liveModel.connect()
                activeSession = session
                _state.value = LiveVoiceUiState.Active(
                    liveInputText = "",
                    liveOutputText = "",
                    turns = emptyList()
                )

                val audioConfig = liveAudioConversationConfig {
                    enableInterruptions = true
                    transcriptHandler = { inputTx, outputTx ->
                        val inText = inputTx?.text.orEmpty()
                        val outText = outputTx?.text.orEmpty()
                        if (inText.isNotBlank()) {
                            if (currentOutput.isNotEmpty()) {
                                turns.add(
                                    LiveTranscriptTurn(
                                        id = ++turnCounter,
                                        speaker = "GU KHA AI",
                                        text = currentOutput.toString().trim()
                                    )
                                )
                                currentOutput.clear()
                            }
                            currentInput.append(inText)
                        }
                        if (outText.isNotBlank()) {
                            if (currentInput.isNotEmpty()) {
                                turns.add(
                                    LiveTranscriptTurn(
                                        id = ++turnCounter,
                                        speaker = "You",
                                        text = currentInput.toString().trim()
                                    )
                                )
                                currentInput.clear()
                            }
                            currentOutput.append(outText)
                        }
                        val currentActive = _state.value as? LiveVoiceUiState.Active
                        _state.value = LiveVoiceUiState.Active(
                            liveInputText = currentInput.toString(),
                            liveOutputText = currentOutput.toString(),
                            turns = turns.toList(),
                            goAwayNotice = currentActive?.goAwayNotice
                        )
                    }
                    goAwayHandler = { goAway ->
                        val currentActive = _state.value as? LiveVoiceUiState.Active
                        if (currentActive != null) {
                            _state.value = currentActive.copy(
                                goAwayNotice = "Live session wrapping up soon (${goAway.timeLeft ?: "reconnect ready"})."
                            )
                        }
                    }
                }

                try {
                    session.startAudioConversation(audioConfig)
                } catch (e: SecurityException) {
                    Log.e(TAG, "Microphone permission missing for live voice session", e)
                    _state.value = LiveVoiceUiState.Error(
                        "Microphone permission is required for live voice conversation."
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "Live voice session failed", e)
                _state.value = LiveVoiceUiState.Error(
                    e.localizedMessage ?: "Live voice conversation failed."
                )
            } finally {
                withContext(NonCancellable) {
                    closeInternal()
                }
            }
        }
    }

    fun sendTextPrompt(scope: CoroutineScope, message: String) {
        val trimmed = message.trim()
        if (trimmed.isEmpty()) return
        val session = activeSession ?: return
        scope.launch {
            try {
                turns.add(
                    LiveTranscriptTurn(
                        id = ++turnCounter,
                        speaker = "You",
                        text = trimmed
                    )
                )
                val currentActive = _state.value as? LiveVoiceUiState.Active
                if (currentActive != null) {
                    _state.value = currentActive.copy(turns = turns.toList())
                }
                session.send(trimmed)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "Failed sending text to live session", e)
            }
        }
    }

    fun stopSession(scope: CoroutineScope) {
        scope.launch {
            withContext(Dispatchers.IO) {
                closeInternal()
            }
            sessionJob?.cancel()
            sessionJob = null
            _state.value = LiveVoiceUiState.Idle
        }
    }

    fun getTranscriptSummary(): String {
        val all = buildList {
            addAll(turns)
            if (currentInput.isNotBlank()) add(LiveTranscriptTurn(0L, "You", currentInput.toString().trim()))
            if (currentOutput.isNotBlank()) add(LiveTranscriptTurn(0L, "GU KHA AI", currentOutput.toString().trim()))
        }
        return all.joinToString("\n") { "${it.speaker}: ${it.text}" }
    }

    private suspend fun closeInternal() {
        val session = activeSession ?: return
        activeSession = null
        try {
            if (session.isAudioConversationActive()) {
                session.stopAudioConversation()
            }
        } catch (e: Exception) {
            Log.w(TAG, "stopAudioConversation warning: ${e.message}")
        }
        try {
            if (!session.isClosed()) {
                session.close()
            }
        } catch (e: Exception) {
            Log.w(TAG, "session.close warning: ${e.message}")
        }
    }
}
