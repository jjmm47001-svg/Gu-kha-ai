package com.example.ui.screens

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Send
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Bolt
import androidx.compose.material.icons.rounded.ChatBubbleOutline
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Psychology
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.R
import com.example.ai.ChatbotRolePreset
import com.example.ai.IntelligenceTaskMode
import com.example.ai.StudioChatModel
import com.example.data.firestore.ChatMessageEntity
import com.example.data.firestore.ChatThread
import com.example.ui.FirestoreUiState
import com.example.ui.StreamUiState
import com.example.ui.StudioViewModel

@Composable
fun ChatAndIntelligenceScreen(
    viewModel: StudioViewModel,
    modifier: Modifier = Modifier
) {
    var modeTab by rememberSaveable { mutableIntStateOf(0) } // 0 = Chatbot, 1 = Intelligence Lab

    Column(
        modifier = modifier
            .fillMaxSize()
            .padding(horizontal = 16.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Column(modifier = Modifier.widthIn(max = 780.dp).fillMaxSize()) {
            SingleChoiceSegmentedButtonRow(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 8.dp, bottom = 10.dp)
            ) {
                SegmentedButton(
                    selected = modeTab == 0,
                    onClick = { modeTab = 0 },
                    shape = SegmentedButtonDefaults.itemShape(0, 2),
                    icon = { Icon(Icons.Rounded.ChatBubbleOutline, null, Modifier.size(18.dp)) },
                    modifier = Modifier.testTag("mode_chatbot_tab")
                ) {
                    Text("Multi-Turn Chat")
                }
                SegmentedButton(
                    selected = modeTab == 1,
                    onClick = { modeTab = 1 },
                    shape = SegmentedButtonDefaults.itemShape(1, 2),
                    icon = { Icon(Icons.Rounded.Psychology, null, Modifier.size(18.dp)) },
                    modifier = Modifier.testTag("mode_intelligence_tab")
                ) {
                    Text("Intelligence Lab")
                }
            }

            if (modeTab == 0) {
                ChatbotWorkspace(viewModel = viewModel, modifier = Modifier.weight(1f))
            } else {
                IntelligenceLabWorkspace(viewModel = viewModel, modifier = Modifier.weight(1f))
            }
        }
    }
}

@Composable
private fun ChatbotWorkspace(
    viewModel: StudioViewModel,
    modifier: Modifier = Modifier
) {
    val selectedModel by viewModel.selectedModel.collectAsStateWithLifecycle()
    val deepThinking by viewModel.deepThinking.collectAsStateWithLifecycle()
    val selectedRole by viewModel.selectedRole.collectAsStateWithLifecycle()
    val customPrompt by viewModel.customSystemPrompt.collectAsStateWithLifecycle()
    val activeThreadId by viewModel.activeThreadId.collectAsStateWithLifecycle()
    val threadsState by viewModel.threadsState.collectAsStateWithLifecycle()
    val messagesState by viewModel.messagesState.collectAsStateWithLifecycle()
    val pendingUserMessage by viewModel.pendingUserMessage.collectAsStateWithLifecycle()
    val streamState by viewModel.chatStreamState.collectAsStateWithLifecycle()

    var showConfigPanel by rememberSaveable { mutableStateOf(false) }
    var draftInput by rememberSaveable { mutableStateOf("") }
    val listState = rememberLazyListState()

    val savedMessages = (messagesState as? FirestoreUiState.Success)?.data.orEmpty()
    val isBusy = streamState is StreamUiState.Loading || streamState is StreamUiState.Streaming

    LaunchedEffect(savedMessages.size, streamState) {
        val target = savedMessages.size + if (pendingUserMessage != null) 1 else 0
        if (target > 0) {
            listState.animateScrollToItem((target - 1).coerceAtLeast(0))
        }
    }

    Column(modifier = modifier.fillMaxWidth()) {
        // Saved threads strip + New Thread + Config toggle
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            FilterChip(
                selected = activeThreadId == null,
                onClick = { viewModel.startNewThread() },
                label = { Text("New Chat") },
                leadingIcon = { Icon(Icons.Rounded.Add, contentDescription = stringResource(R.string.cd_new_thread), modifier = Modifier.size(18.dp)) },
                modifier = Modifier.testTag("new_thread_button")
            )

            LazyRow(
                modifier = Modifier.weight(1f),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                val threads = (threadsState as? FirestoreUiState.Success)?.data.orEmpty()
                items(threads, key = { it.id }) { thread ->
                    ThreadPill(
                        thread = thread,
                        selected = thread.id == activeThreadId,
                        onSelect = { viewModel.selectThread(thread) },
                        onDelete = { viewModel.deleteThread(thread.id) }
                    )
                }
            }

            IconButton(
                onClick = { showConfigPanel = !showConfigPanel },
                modifier = Modifier.testTag("toggle_chat_config_button")
            ) {
                Icon(
                    imageVector = if (showConfigPanel) Icons.Rounded.Close else Icons.Rounded.Tune,
                    contentDescription = "Configure model and chatbot role",
                    tint = if (showConfigPanel) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }

        // Active model + role badge
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Surface(
                shape = RoundedCornerShape(8.dp),
                color = MaterialTheme.colorScheme.primaryContainer
            ) {
                Text(
                    text = selectedModel.displayName,
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onPrimaryContainer,
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                )
            }
            Surface(
                shape = RoundedCornerShape(8.dp),
                color = MaterialTheme.colorScheme.secondaryContainer
            ) {
                Text(
                    text = selectedRole.roleName,
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSecondaryContainer,
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                )
            }
        }

        AnimatedVisibility(visible = showConfigPanel) {
            Surface(
                shape = RoundedCornerShape(18.dp),
                color = MaterialTheme.colorScheme.surface,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.6f)),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 6.dp)
            ) {
                Column(
                    modifier = Modifier.padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Text(
                        text = "Model Selection",
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.primary
                    )
                    Row(
                        modifier = Modifier.horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        StudioChatModel.entries.forEach { model ->
                            FilterChip(
                                selected = selectedModel == model,
                                onClick = { viewModel.selectModel(model) },
                                label = { Text(model.displayName) },
                                modifier = Modifier.testTag("model_chip_${model.modelId}")
                            )
                        }
                    }

                    if (selectedModel == StudioChatModel.CARBON || selectedModel == StudioChatModel.HYDROGEN) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text("Deep Reasoning Mode", style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold)
                                Text("Higher thinking budget on ${selectedModel.displayName}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                            Switch(
                                checked = deepThinking,
                                onCheckedChange = { viewModel.setDeepThinking(it) }
                            )
                        }
                    }

                    Text(
                        text = "Chatbot System Role",
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.secondary
                    )
                    Row(
                        modifier = Modifier.horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        ChatbotRolePreset.entries.forEach { preset ->
                            FilterChip(
                                selected = selectedRole == preset,
                                onClick = { viewModel.selectRole(preset) },
                                label = { Text(preset.roleName) },
                                modifier = Modifier.testTag("role_chip_${preset.name.lowercase()}")
                            )
                        }
                    }

                    OutlinedTextField(
                        value = customPrompt,
                        onValueChange = { viewModel.updateCustomSystemPrompt(it) },
                        label = { Text("System Instruction") },
                        minLines = 2,
                        maxLines = 4,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("system_instruction_input")
                    )
                }
            }
        }

        // Scrollable message thread
        Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
            if (savedMessages.isEmpty() && pendingUserMessage == null && streamState is StreamUiState.Idle) {
                EmptyChatPlaceholder(
                    model = selectedModel,
                    role = selectedRole,
                    onSuggestionClick = { suggestion ->
                        viewModel.sendChatMessage(suggestion)
                    }
                )
            } else {
                LazyColumn(
                    state = listState,
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(vertical = 10.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    items(savedMessages, key = { it.id }) { msg ->
                        ChatBubble(
                            isUser = msg.role == "user",
                            text = msg.text,
                            modelLabel = if (msg.role == "model") msg.modelUsed else null
                        )
                    }

                    if (pendingUserMessage != null) {
                        item(key = "pending_user") {
                            ChatBubble(
                                isUser = true,
                                text = pendingUserMessage.orEmpty(),
                                modelLabel = null
                            )
                        }
                    }

                    when (val s = streamState) {
                        is StreamUiState.Loading -> {
                            item(key = "streaming_loading") {
                                Surface(
                                    shape = RoundedCornerShape(16.dp),
                                    color = MaterialTheme.colorScheme.surfaceVariant,
                                    modifier = Modifier.padding(end = 48.dp)
                                ) {
                                    Row(
                                        modifier = Modifier.padding(14.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                                    ) {
                                        CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                                        Text("${selectedModel.displayName} is thinking...", style = MaterialTheme.typography.bodyMedium)
                                    }
                                }
                            }
                        }
                        is StreamUiState.Streaming -> {
                            item(key = "streaming_reply") {
                                ChatBubble(
                                    isUser = false,
                                    text = s.text,
                                    modelLabel = "${selectedModel.modelId} • streaming"
                                )
                            }
                        }
                        is StreamUiState.Error -> {
                            item(key = "stream_error") {
                                Surface(
                                    shape = RoundedCornerShape(14.dp),
                                    color = MaterialTheme.colorScheme.error.copy(alpha = 0.14f),
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Text(
                                        text = "Error: ${s.message}",
                                        color = MaterialTheme.colorScheme.error,
                                        style = MaterialTheme.typography.bodyMedium,
                                        modifier = Modifier.padding(14.dp)
                                    )
                                }
                            }
                        }
                        else -> Unit
                    }
                }
            }
        }

        // Composer row
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 8.dp, bottom = 10.dp),
            verticalAlignment = Alignment.Bottom,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            OutlinedTextField(
                value = draftInput,
                onValueChange = { draftInput = it },
                placeholder = { Text("Ask ${selectedModel.displayName}...") },
                maxLines = 4,
                shape = RoundedCornerShape(20.dp),
                modifier = Modifier
                    .weight(1f)
                    .testTag("chat_prompt_input")
            )
            Surface(
                shape = RoundedCornerShape(18.dp),
                color = if (draftInput.isNotBlank() && !isBusy) {
                    MaterialTheme.colorScheme.primary
                } else {
                    MaterialTheme.colorScheme.surfaceVariant
                }
            ) {
                IconButton(
                    onClick = {
                        val toSend = draftInput
                        draftInput = ""
                        viewModel.sendChatMessage(toSend)
                    },
                    enabled = draftInput.isNotBlank() && !isBusy,
                    modifier = Modifier
                        .size(52.dp)
                        .testTag("chat_send_button")
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Rounded.Send,
                        contentDescription = stringResource(R.string.cd_send_message),
                        tint = if (draftInput.isNotBlank() && !isBusy) {
                            MaterialTheme.colorScheme.onPrimary
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        }
                    )
                }
            }
        }
    }
}

@Composable
private fun ThreadPill(
    thread: ChatThread,
    selected: Boolean,
    onSelect: () -> Unit,
    onDelete: () -> Unit
) {
    FilterChip(
        selected = selected,
        onClick = onSelect,
        label = {
            Text(
                text = thread.title.ifBlank { "Chat" },
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.widthIn(max = 140.dp)
            )
        },
        trailingIcon = if (selected) {
            {
                IconButton(
                    onClick = onDelete,
                    modifier = Modifier.size(48.dp)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.DeleteOutline,
                        contentDescription = "Delete thread",
                        modifier = Modifier.size(16.dp)
                    )
                }
            }
        } else null
    )
}

@Composable
private fun ChatBubble(
    isUser: Boolean,
    text: String,
    modelLabel: String?
) {
    Column(
        modifier = Modifier.fillMaxWidth(),
        horizontalAlignment = if (isUser) Alignment.End else Alignment.Start
    ) {
        Surface(
            shape = RoundedCornerShape(
                topStart = 18.dp,
                topEnd = 18.dp,
                bottomStart = if (isUser) 18.dp else 4.dp,
                bottomEnd = if (isUser) 4.dp else 18.dp
            ),
            color = if (isUser) {
                MaterialTheme.colorScheme.primaryContainer
            } else {
                MaterialTheme.colorScheme.surface
            },
            border = if (isUser) null else BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.5f)),
            modifier = Modifier.widthIn(max = 560.dp)
        ) {
            Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                if (!modelLabel.isNullOrBlank()) {
                    Text(
                        text = modelLabel,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.primary
                    )
                }
                Text(
                    text = text,
                    style = MaterialTheme.typography.bodyLarge,
                    color = if (isUser) {
                        MaterialTheme.colorScheme.onPrimaryContainer
                    } else {
                        MaterialTheme.colorScheme.onSurface
                    }
                )
            }
        }
    }
}

@Composable
private fun EmptyChatPlaceholder(
    model: StudioChatModel,
    role: ChatbotRolePreset,
    onSuggestionClick: (String) -> Unit
) {
    val suggestions = listOf(
        "Design an offline-first sync architecture with conflict resolution.",
        "Compare tradeoffs between Kotlin Flow and Channels for live streams.",
        "Write a crisp 5-point launch checklist for a creative AI app."
    )
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(vertical = 20.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Surface(
            shape = RoundedCornerShape(22.dp),
            color = MaterialTheme.colorScheme.surface,
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.5f)),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(
                modifier = Modifier.padding(18.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Icon(Icons.Rounded.AutoAwesome, null, tint = MaterialTheme.colorScheme.primary)
                    Text(
                        text = "${model.displayName} • ${role.roleName}",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold
                    )
                }
                Text(
                    text = model.description,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }

        suggestions.forEach { prompt ->
            Surface(
                onClick = { onSuggestionClick(prompt) },
                shape = RoundedCornerShape(16.dp),
                color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.7f),
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    modifier = Modifier.padding(14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Icon(Icons.Rounded.Bolt, null, tint = MaterialTheme.colorScheme.secondary, modifier = Modifier.size(18.dp))
                    Text(prompt, style = MaterialTheme.typography.bodyMedium)
                }
            }
        }
    }
}

@Composable
private fun IntelligenceLabWorkspace(
    viewModel: StudioViewModel,
    modifier: Modifier = Modifier
) {
    val intelligenceState by viewModel.intelligenceState.collectAsStateWithLifecycle()
    var selectedTask by rememberSaveable { mutableStateOf(IntelligenceTaskMode.DEEP_REASON) }
    var inputText by rememberSaveable { mutableStateOf("") }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .padding(bottom = 16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Text(
            text = "Specialized Gemini Routing",
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.Bold
        )
        Text(
            text = "Route tasks automatically to Hydrogen (deep reasoning), Neon (interactive plans), Helium (editorial polish), or 3.5 Flash-Lite (instant TL;DR).",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )

        Row(
            modifier = Modifier.horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            IntelligenceTaskMode.entries.forEach { mode ->
                FilterChip(
                    selected = selectedTask == mode,
                    onClick = { selectedTask = mode },
                    label = { Text("${mode.label} (${mode.suggestedModel.displayName})") },
                    modifier = Modifier.testTag("intelligence_mode_${mode.name.lowercase()}")
                )
            }
        }

        OutlinedTextField(
            value = inputText,
            onValueChange = { inputText = it },
            label = { Text("Paste text, problem statement, or draft") },
            minLines = 4,
            maxLines = 8,
            shape = RoundedCornerShape(16.dp),
            modifier = Modifier
                .fillMaxWidth()
                .testTag("intelligence_input")
        )

        Button(
            onClick = { viewModel.runIntelligenceTask(selectedTask, inputText) },
            enabled = inputText.isNotBlank() && intelligenceState !is StreamUiState.Loading && intelligenceState !is StreamUiState.Streaming,
            shape = RoundedCornerShape(14.dp),
            modifier = Modifier
                .fillMaxWidth()
                .height(50.dp)
                .testTag("intelligence_run_button")
        ) {
            Icon(Icons.Rounded.Psychology, null, modifier = Modifier.size(18.dp))
            Spacer(modifier = Modifier.width(8.dp))
            Text("Run ${selectedTask.label}")
        }

        when (val s = intelligenceState) {
            is StreamUiState.Loading -> {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    modifier = Modifier.padding(vertical = 8.dp)
                ) {
                    CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.dp)
                    Text("Processing with ${selectedTask.suggestedModel.displayName}...")
                }
            }
            is StreamUiState.Streaming -> {
                ResultCard(title = "${selectedTask.suggestedModel.displayName} • Streaming", body = s.text)
            }
            is StreamUiState.Success -> {
                ResultCard(title = "${selectedTask.suggestedModel.displayName} • Complete", body = s.text)
            }
            is StreamUiState.Error -> {
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = MaterialTheme.colorScheme.error.copy(alpha = 0.14f),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        text = s.message,
                        color = MaterialTheme.colorScheme.error,
                        style = MaterialTheme.typography.bodyMedium,
                        modifier = Modifier.padding(14.dp)
                    )
                }
            }
            StreamUiState.Idle -> Unit
        }
    }
}

@Composable
private fun ResultCard(title: String, body: String) {
    Surface(
        shape = RoundedCornerShape(18.dp),
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.55f)),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(title, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
            Text(body, style = MaterialTheme.typography.bodyLarge)
        }
    }
}
