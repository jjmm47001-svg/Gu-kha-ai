package com.example.ui

import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import android.util.Log
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelProvider.AndroidViewModelFactory.Companion.APPLICATION_KEY
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.example.ai.ChatbotRolePreset
import com.example.ai.GeminiLiveVoiceManager
import com.example.ai.GeminiTextRepository
import com.example.ai.GeminiVideoRepository
import com.example.ai.GeminiVisionRepository
import com.example.ai.GroundingSource
import com.example.ai.ImageAspectOption
import com.example.ai.ImageResolutionOption
import com.example.ai.IntelligenceTaskMode
import com.example.ai.LiveVoiceOption
import com.example.ai.LiveVoiceUiState
import com.example.ai.StudioChatModel
import com.example.ai.VideoAspectOption
import com.example.ai.VideoProgress
import com.example.data.firestore.ChatMessageEntity
import com.example.data.firestore.ChatThread
import com.example.data.firestore.StudioCreation
import com.example.data.firestore.StudioRepository
import com.google.firebase.Firebase
import com.google.firebase.ai.type.QuotaExceededException
import com.google.firebase.ai.type.content
import com.google.firebase.auth.auth
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.FirebaseFirestoreException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.io.File

private const val TAG = "StudioViewModel"

sealed interface FirestoreUiState<out T> {
    data object Loading : FirestoreUiState<Nothing>
    data class Success<T>(val data: T) : FirestoreUiState<T>
    data class Error(val message: String) : FirestoreUiState<Nothing>
}

sealed interface StreamUiState {
    data object Idle : StreamUiState
    data object Loading : StreamUiState
    data class Streaming(val text: String) : StreamUiState
    data class Success(val text: String) : StreamUiState
    data class Error(val message: String) : StreamUiState
}

sealed interface SearchUiState {
    data object Idle : SearchUiState
    data object Loading : SearchUiState
    data class Result(
        val query: String,
        val text: String,
        val sources: List<GroundingSource>,
        val searchQueries: List<String>,
        val isStreaming: Boolean
    ) : SearchUiState
    data class Error(val message: String) : SearchUiState
}

sealed interface ImageGenUiState {
    data object Idle : ImageGenUiState
    data object Loading : ImageGenUiState
    data class Success(
        val bitmap: Bitmap,
        val prompt: String,
        val resolution: ImageResolutionOption,
        val aspectRatio: ImageAspectOption
    ) : ImageGenUiState
    data class Error(val message: String) : ImageGenUiState
}

sealed interface VideoUiState {
    data object Idle : VideoUiState
    data class Generating(val statusMessage: String, val interactionId: String? = null) : VideoUiState
    data class Success(
        val videoFile: File,
        val prompt: String,
        val aspectRatio: VideoAspectOption,
        val interactionId: String
    ) : VideoUiState
    data class Error(val message: String) : VideoUiState
}

@OptIn(ExperimentalCoroutinesApi::class)
class StudioViewModel(
    private val studioRepository: StudioRepository,
    val currentUserId: String,
    private val textRepository: GeminiTextRepository = GeminiTextRepository(),
    private val visionRepository: GeminiVisionRepository = GeminiVisionRepository(),
    private val liveVoiceManager: GeminiLiveVoiceManager = GeminiLiveVoiceManager(),
    private val videoRepository: GeminiVideoRepository = GeminiVideoRepository()
) : ViewModel() {

    private val _selectedModel = MutableStateFlow(StudioChatModel.HYDROGEN)
    val selectedModel: StateFlow<StudioChatModel> = _selectedModel.asStateFlow()

    private val _deepThinking = MutableStateFlow(false)
    val deepThinking: StateFlow<Boolean> = _deepThinking.asStateFlow()

    private val _selectedRole = MutableStateFlow(ChatbotRolePreset.ASSISTANT)
    val selectedRole: StateFlow<ChatbotRolePreset> = _selectedRole.asStateFlow()

    private val _customSystemPrompt = MutableStateFlow(ChatbotRolePreset.ASSISTANT.systemPrompt)
    val customSystemPrompt: StateFlow<String> = _customSystemPrompt.asStateFlow()

    private val _activeThreadId = MutableStateFlow<String?>(null)
    val activeThreadId: StateFlow<String?> = _activeThreadId.asStateFlow()

    private val _pendingUserMessage = MutableStateFlow<String?>(null)
    val pendingUserMessage: StateFlow<String?> = _pendingUserMessage.asStateFlow()

    private val _chatStreamState = MutableStateFlow<StreamUiState>(StreamUiState.Idle)
    val chatStreamState: StateFlow<StreamUiState> = _chatStreamState.asStateFlow()

    private val _intelligenceState = MutableStateFlow<StreamUiState>(StreamUiState.Idle)
    val intelligenceState: StateFlow<StreamUiState> = _intelligenceState.asStateFlow()

    private val _searchState = MutableStateFlow<SearchUiState>(SearchUiState.Idle)
    val searchState: StateFlow<SearchUiState> = _searchState.asStateFlow()

    private val _imageResolution = MutableStateFlow(ImageResolutionOption.RES_1K)
    val imageResolution: StateFlow<ImageResolutionOption> = _imageResolution.asStateFlow()

    private val _imageAspect = MutableStateFlow(ImageAspectOption.SQUARE)
    val imageAspect: StateFlow<ImageAspectOption> = _imageAspect.asStateFlow()

    private val _referenceBitmap = MutableStateFlow<Bitmap?>(null)
    val referenceBitmap: StateFlow<Bitmap?> = _referenceBitmap.asStateFlow()

    private val _imageGenState = MutableStateFlow<ImageGenUiState>(ImageGenUiState.Idle)
    val imageGenState: StateFlow<ImageGenUiState> = _imageGenState.asStateFlow()

    private val _analysisBitmap = MutableStateFlow<Bitmap?>(null)
    val analysisBitmap: StateFlow<Bitmap?> = _analysisBitmap.asStateFlow()

    private val _imageAnalysisState = MutableStateFlow<StreamUiState>(StreamUiState.Idle)
    val imageAnalysisState: StateFlow<StreamUiState> = _imageAnalysisState.asStateFlow()

    private val _selectedVoice = MutableStateFlow(LiveVoiceOption.AOEDE)
    val selectedVoice: StateFlow<LiveVoiceOption> = _selectedVoice.asStateFlow()

    val liveVoiceState: StateFlow<LiveVoiceUiState> = liveVoiceManager.state

    private val _videoAspect = MutableStateFlow(VideoAspectOption.LANDSCAPE)
    val videoAspect: StateFlow<VideoAspectOption> = _videoAspect.asStateFlow()

    private val _videoState = MutableStateFlow<VideoUiState>(VideoUiState.Idle)
    val videoState: StateFlow<VideoUiState> = _videoState.asStateFlow()

    val isVideoApiKeyConfigured: Boolean
        get() = videoRepository.isApiKeyConfigured()

    private val _statusBanner = MutableStateFlow<String?>(null)
    val statusBanner: StateFlow<String?> = _statusBanner.asStateFlow()

    val threadsState: StateFlow<FirestoreUiState<List<ChatThread>>> =
        studioRepository.observeThreads(currentUserId)
            .map<List<ChatThread>, FirestoreUiState<List<ChatThread>>> { FirestoreUiState.Success(it) }
            .catch { error ->
                val fsErr = generateSequence(error) { it.cause }
                    .filterIsInstance<FirebaseFirestoreException>()
                    .firstOrNull()
                if (fsErr == null && error is CancellationException) throw error
                val root = fsErr ?: error
                Log.w(TAG, "Failed observing threads", root)
                emit(FirestoreUiState.Error(root.message ?: "Failed to load chat threads"))
            }
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000L), FirestoreUiState.Loading)

    val messagesState: StateFlow<FirestoreUiState<List<ChatMessageEntity>>> =
        _activeThreadId.flatMapLatest { tid ->
            if (tid == null) {
                flowOf(FirestoreUiState.Success(emptyList()))
            } else {
                studioRepository.observeMessages(currentUserId, tid)
                    .map<List<ChatMessageEntity>, FirestoreUiState<List<ChatMessageEntity>>> {
                        FirestoreUiState.Success(it)
                    }
                    .catch { error ->
                        val fsErr = generateSequence(error) { it.cause }
                            .filterIsInstance<FirebaseFirestoreException>()
                            .firstOrNull()
                        if (fsErr == null && error is CancellationException) throw error
                        val root = fsErr ?: error
                        Log.w(TAG, "Failed observing messages", root)
                        emit(FirestoreUiState.Error(root.message ?: "Failed to load messages"))
                    }
            }
        }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000L), FirestoreUiState.Success(emptyList()))

    val creationsState: StateFlow<FirestoreUiState<List<StudioCreation>>> =
        studioRepository.observeCreations(currentUserId)
            .map<List<StudioCreation>, FirestoreUiState<List<StudioCreation>>> { FirestoreUiState.Success(it) }
            .catch { error ->
                val fsErr = generateSequence(error) { it.cause }
                    .filterIsInstance<FirebaseFirestoreException>()
                    .firstOrNull()
                if (fsErr == null && error is CancellationException) throw error
                val root = fsErr ?: error
                Log.w(TAG, "Failed observing creations", root)
                emit(FirestoreUiState.Error(root.message ?: "Failed to load studio history"))
            }
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000L), FirestoreUiState.Loading)

    init {
        viewModelScope.launch {
            val user = Firebase.auth.currentUser
            if (user != null && user.uid == currentUserId) {
                studioRepository.ensureUserProfile(
                    displayName = user.displayName ?: "Studio Creator",
                    email = user.email
                )
            }
        }
    }

    fun clearStatusBanner() {
        _statusBanner.value = null
    }

    fun selectModel(model: StudioChatModel) {
        _selectedModel.value = model
        _activeThreadId.value?.let { tid ->
            viewModelScope.launch {
                studioRepository.updateThreadConfig(
                    threadId = tid,
                    modelId = model.modelId,
                    roleName = _selectedRole.value.roleName,
                    systemPrompt = _customSystemPrompt.value
                )
            }
        }
    }

    fun setDeepThinking(enabled: Boolean) {
        _deepThinking.value = enabled
    }

    fun selectRole(role: ChatbotRolePreset) {
        _selectedRole.value = role
        if (role != ChatbotRolePreset.CUSTOM) {
            _customSystemPrompt.value = role.systemPrompt
        }
        _activeThreadId.value?.let { tid ->
            viewModelScope.launch {
                studioRepository.updateThreadConfig(
                    threadId = tid,
                    modelId = _selectedModel.value.modelId,
                    roleName = role.roleName,
                    systemPrompt = _customSystemPrompt.value
                )
            }
        }
    }

    fun updateCustomSystemPrompt(prompt: String) {
        _customSystemPrompt.value = prompt.take(2000)
        _selectedRole.value = ChatbotRolePreset.CUSTOM
    }

    fun startNewThread() {
        _activeThreadId.value = null
        _chatStreamState.value = StreamUiState.Idle
        _pendingUserMessage.value = null
    }

    fun selectThread(thread: ChatThread) {
        _activeThreadId.value = thread.id
        _selectedModel.value = StudioChatModel.fromId(thread.modelId)
        val matchedRole = ChatbotRolePreset.entries.firstOrNull { it.roleName == thread.roleName }
            ?: ChatbotRolePreset.CUSTOM
        _selectedRole.value = matchedRole
        _customSystemPrompt.value = thread.systemPrompt
        _chatStreamState.value = StreamUiState.Idle
    }

    fun deleteThread(threadId: String) {
        viewModelScope.launch {
            val result = studioRepository.deleteThread(threadId)
            if (result.isSuccess && _activeThreadId.value == threadId) {
                startNewThread()
            } else if (result.isFailure) {
                _statusBanner.value = result.exceptionOrNull()?.localizedMessage ?: "Failed to delete thread"
            }
        }
    }

    fun sendChatMessage(rawPrompt: String) {
        val prompt = rawPrompt.trim()
        if (prompt.isEmpty() || _chatStreamState.value is StreamUiState.Loading || _chatStreamState.value is StreamUiState.Streaming) {
            return
        }
        viewModelScope.launch {
            _pendingUserMessage.value = prompt
            _chatStreamState.value = StreamUiState.Loading
            try {
                val model = _selectedModel.value
                val role = _selectedRole.value
                val sysPrompt = _customSystemPrompt.value
                val currentMessages = (messagesState.value as? FirestoreUiState.Success)?.data.orEmpty()
                val history = currentMessages.map { msg ->
                    content(if (msg.role == "model") "model" else "user") {
                        text(msg.text)
                    }
                }

                var threadId = _activeThreadId.value
                var isFirstTurn = false
                if (threadId == null) {
                    val created = studioRepository.createThread(
                        title = prompt.take(48),
                        modelId = model.modelId,
                        roleName = role.roleName,
                        systemPrompt = sysPrompt
                    )
                    threadId = created.getOrThrow()
                    _activeThreadId.value = threadId
                    isFirstTurn = true
                }

                var finalReply = ""
                textRepository.streamChatTurn(
                    modelSpec = model,
                    systemInstruction = sysPrompt,
                    history = history,
                    userMessage = prompt,
                    deepThinking = _deepThinking.value
                ).collect { accumulated ->
                    finalReply = accumulated
                    _chatStreamState.value = StreamUiState.Streaming(accumulated)
                }

                val saveResult = studioRepository.appendTurn(
                    threadId = threadId,
                    threadTitleIfFirst = if (isFirstTurn) prompt.take(60) else null,
                    modelId = model.modelId,
                    userText = prompt,
                    modelText = finalReply
                )
                if (saveResult.isFailure) {
                    _statusBanner.value = "Reply generated, but cloud sync failed: ${saveResult.exceptionOrNull()?.localizedMessage}"
                }
                _pendingUserMessage.value = null
                _chatStreamState.value = StreamUiState.Idle
            } catch (e: TimeoutCancellationException) {
                Log.e(TAG, "Chat turn timed out", e)
                _pendingUserMessage.value = null
                _chatStreamState.value = StreamUiState.Error("Request timed out. Please try again.")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "Chat turn failed", e)
                _pendingUserMessage.value = null
                _chatStreamState.value = StreamUiState.Error(e.localizedMessage ?: "Failed to generate reply.")
            }
        }
    }

    fun runIntelligenceTask(mode: IntelligenceTaskMode, rawInput: String) {
        val input = rawInput.trim()
        if (input.isEmpty()) return
        val model = mode.suggestedModel
        _selectedModel.value = model
        viewModelScope.launch {
            _intelligenceState.value = StreamUiState.Loading
            try {
                var finalOutput = ""
                textRepository.streamIntelligenceTask(
                    modelSpec = model,
                    prompt = mode.promptPrefix + input,
                    deepThinking = model == StudioChatModel.CARBON
                ).collect { accumulated ->
                    finalOutput = accumulated
                    _intelligenceState.value = StreamUiState.Streaming(accumulated)
                }
                _intelligenceState.value = StreamUiState.Success(finalOutput)
            } catch (e: TimeoutCancellationException) {
                Log.e(TAG, "Intelligence task timed out", e)
                _intelligenceState.value = StreamUiState.Error("Intelligence task timed out.")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "Intelligence task failed", e)
                _intelligenceState.value = StreamUiState.Error(e.localizedMessage ?: "Intelligence task failed.")
            }
        }
    }

    fun runGroundedSearch(rawQuery: String) {
        val query = rawQuery.trim()
        if (query.isEmpty()) return
        viewModelScope.launch {
            _searchState.value = SearchUiState.Loading
            try {
                var lastResult: SearchUiState.Result? = null
                textRepository.streamGroundedSearch(query).collect { chunk ->
                    val state = SearchUiState.Result(
                        query = query,
                        text = chunk.text,
                        sources = chunk.sources,
                        searchQueries = chunk.searchQueries,
                        isStreaming = !chunk.isDone
                    )
                    lastResult = state
                    _searchState.value = state
                }
                lastResult?.let { finalState ->
                    val sourcesBlock = if (finalState.sources.isNotEmpty()) {
                        "\n\nSources:\n" + finalState.sources.joinToString("\n") { "- ${it.title}: ${it.uri}" }
                    } else ""
                    studioRepository.saveCreation(
                        kind = "search",
                        prompt = query,
                        modelId = StudioChatModel.HELIUM.modelId,
                        summary = (finalState.text + sourcesBlock).take(20000),
                        status = "completed"
                    )
                }
            } catch (e: TimeoutCancellationException) {
                Log.e(TAG, "Grounded search timed out", e)
                _searchState.value = SearchUiState.Error("Search timed out. Please try again.")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "Grounded search failed", e)
                _searchState.value = SearchUiState.Error(e.localizedMessage ?: "Search grounding failed.")
            }
        }
    }

    fun setImageResolution(res: ImageResolutionOption) {
        _imageResolution.value = res
    }

    fun setImageAspect(aspect: ImageAspectOption) {
        _imageAspect.value = aspect
    }

    fun setReferenceImageFromUri(context: Context, uri: Uri) {
        viewModelScope.launch {
            try {
                _referenceBitmap.value = visionRepository.decodeUriToBitmap(context, uri)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _statusBanner.value = e.localizedMessage ?: "Failed to load reference image."
            }
        }
    }

    fun clearReferenceImage() {
        _referenceBitmap.value = null
    }

    fun generateImage(rawPrompt: String) {
        val prompt = rawPrompt.trim()
        if (prompt.isEmpty()) return
        val resolution = _imageResolution.value
        val aspect = _imageAspect.value
        val ref = _referenceBitmap.value
        viewModelScope.launch {
            _imageGenState.value = ImageGenUiState.Loading
            try {
                val bitmap = visionRepository.generateOrEditImage(
                    prompt = prompt,
                    resolution = resolution,
                    aspectRatio = aspect,
                    referenceBitmap = ref
                )
                _imageGenState.value = ImageGenUiState.Success(
                    bitmap = bitmap,
                    prompt = prompt,
                    resolution = resolution,
                    aspectRatio = aspect
                )
                studioRepository.saveCreation(
                    kind = "image",
                    prompt = prompt,
                    modelId = "gemini-nano-banana-3",
                    summary = "Generated ${resolution.label} (${aspect.label}) image${if (ref != null) " from reference photo" else ""}.",
                    aspectRatio = aspect.label,
                    resolution = resolution.label,
                    status = "completed"
                )
            } catch (e: TimeoutCancellationException) {
                Log.e(TAG, "Image generation timed out", e)
                _imageGenState.value = ImageGenUiState.Error("Image generation timed out after 60 seconds.")
            } catch (e: QuotaExceededException) {
                Log.e(TAG, "Image generation quota exceeded", e)
                _imageGenState.value = ImageGenUiState.Error("Quota exceeded. Ensure Firebase Blaze billing is active or retry shortly.")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "Image generation failed", e)
                _imageGenState.value = ImageGenUiState.Error(e.localizedMessage ?: "Image generation failed.")
            }
        }
    }

    fun setAnalysisImageFromUri(context: Context, uri: Uri) {
        viewModelScope.launch {
            try {
                _analysisBitmap.value = visionRepository.decodeUriToBitmap(context, uri)
                _imageAnalysisState.value = StreamUiState.Idle
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _imageAnalysisState.value = StreamUiState.Error(e.localizedMessage ?: "Failed to decode photo.")
            }
        }
    }

    fun analyzeSelectedImage(rawPrompt: String) {
        val bitmap = _analysisBitmap.value ?: run {
            _imageAnalysisState.value = StreamUiState.Error("Select a photo first.")
            return
        }
        val prompt = rawPrompt.trim().ifBlank {
            "Analyze this image thoroughly: describe the scene, key subjects, visible text, colors, and notable details."
        }
        viewModelScope.launch {
            _imageAnalysisState.value = StreamUiState.Loading
            try {
                var finalAnalysis = ""
                visionRepository.streamImageAnalysis(bitmap, prompt).collect { accumulated ->
                    finalAnalysis = accumulated
                    _imageAnalysisState.value = StreamUiState.Streaming(accumulated)
                }
                _imageAnalysisState.value = StreamUiState.Success(finalAnalysis)
                studioRepository.saveCreation(
                    kind = "analysis",
                    prompt = prompt,
                    modelId = StudioChatModel.NEON.modelId,
                    summary = finalAnalysis.take(20000),
                    status = "completed"
                )
            } catch (e: TimeoutCancellationException) {
                Log.e(TAG, "Image analysis timed out", e)
                _imageAnalysisState.value = StreamUiState.Error("Image analysis timed out.")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "Image analysis failed", e)
                _imageAnalysisState.value = StreamUiState.Error(e.localizedMessage ?: "Image analysis failed.")
            }
        }
    }

    fun selectVoiceOption(option: LiveVoiceOption) {
        _selectedVoice.value = option
    }

    fun startLiveVoice() {
        liveVoiceManager.startSession(
            scope = viewModelScope,
            voice = _selectedVoice.value,
            systemPrompt = _customSystemPrompt.value
        )
    }

    fun sendLiveTextNudge(text: String) {
        liveVoiceManager.sendTextPrompt(viewModelScope, text)
    }

    fun stopLiveVoice() {
        val transcript = liveVoiceManager.getTranscriptSummary()
        liveVoiceManager.stopSession(viewModelScope)
        if (transcript.isNotBlank()) {
            viewModelScope.launch {
                studioRepository.saveCreation(
                    kind = "voice",
                    prompt = "Live Voice (${_selectedVoice.value.voiceName})",
                    modelId = "gemini-4-live",
                    summary = transcript.take(20000),
                    status = "completed"
                )
            }
        }
    }

    fun setVideoAspect(aspect: VideoAspectOption) {
        _videoAspect.value = aspect
    }

    fun generateVideo(context: Context, rawPrompt: String) {
        val prompt = rawPrompt.trim()
        if (prompt.isEmpty()) return
        val aspect = _videoAspect.value
        viewModelScope.launch {
            _videoState.value = VideoUiState.Generating("Initializing Gemini omni video generation...")
            val creationId = studioRepository.saveCreation(
                kind = "video",
                prompt = prompt,
                modelId = "gemini-omni-1.2-flash",
                summary = "Queued video generation (${aspect.apiValue})",
                aspectRatio = aspect.apiValue,
                status = "pending"
            ).getOrNull()

            try {
                videoRepository.generateVideo(
                    context = context.applicationContext,
                    prompt = prompt,
                    aspectRatio = aspect
                ).collect { progress ->
                    when (progress) {
                        is VideoProgress.Status -> {
                            _videoState.value = VideoUiState.Generating(
                                statusMessage = progress.message,
                                interactionId = progress.interactionId
                            )
                        }
                        is VideoProgress.Completed -> {
                            _videoState.value = VideoUiState.Success(
                                videoFile = progress.videoFile,
                                prompt = prompt,
                                aspectRatio = aspect,
                                interactionId = progress.interactionId
                            )
                            if (creationId != null) {
                                studioRepository.updateCreationStatus(
                                    creationId = creationId,
                                    summary = "Completed video (${aspect.apiValue}) • Interaction ${progress.interactionId}",
                                    status = "completed"
                                )
                            }
                        }
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "Video generation failed", e)
                val msg = e.localizedMessage ?: "Video generation failed."
                _videoState.value = VideoUiState.Error(msg)
                if (creationId != null) {
                    studioRepository.updateCreationStatus(
                        creationId = creationId,
                        summary = msg.take(500),
                        status = "failed"
                    )
                }
            }
        }
    }

    fun deleteCreation(creationId: String) {
        viewModelScope.launch {
            val res = studioRepository.deleteCreation(creationId)
            if (res.isFailure) {
                _statusBanner.value = res.exceptionOrNull()?.localizedMessage ?: "Failed to delete creation."
            }
        }
    }

    override fun onCleared() {
        super.onCleared()
        liveVoiceManager.stopSession(viewModelScope)
    }

    companion object {
        fun provideFactory(currentUserId: String): ViewModelProvider.Factory = viewModelFactory {
            initializer {
                val app = checkNotNull(this[APPLICATION_KEY]) {
                    "APPLICATION_KEY missing from CreationExtras"
                }
                val databaseId = app.getString(com.example.R.string.firestore_database_id)
                val db = FirebaseFirestore.getInstance(databaseId)
                StudioViewModel(
                    studioRepository = StudioRepository(db),
                    currentUserId = currentUserId
                )
            }
        }
    }
}
