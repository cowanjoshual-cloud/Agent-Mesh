package com.example.ui.screens

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.AddComment
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.Forum
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.SwapHoriz
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import com.example.R
import com.example.data.cloud.DynamicWidgetCloud
import com.example.data.cloud.MeshMessageCloud
import com.example.data.cloud.MeshThreadCloud
import com.example.model.MessageType
import com.example.model.ThreadMode
import com.example.ui.DEFAULT_ALL_HANDS_THREAD_ID
import com.example.ui.DEFAULT_JARVIS_THREAD_ID
import com.example.ui.MeshUiState
import com.example.ui.components.AnimatedStatusDot
import com.example.ui.components.BootDiscoveryProgressCard
import com.example.ui.components.DynamicWidgetsStrip
import com.example.ui.components.JarvisVoiceOrbStrip
import com.example.ui.theme.JetBrainsMonoFamily
import com.example.ui.theme.LocalTokyoTokens
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.roundToInt

@Composable
fun RoomScreen(
    state: MeshUiState,
    onSelectThread: (String) -> Unit,
    onToggleTarget: (String) -> Unit,
    onCreateConversation: (title: String, mode: ThreadMode, participants: List<String>, turns: Int, starterPrompt: String) -> Unit,
    onToggleThreadPaused: (String) -> Unit,
    onDeleteThread: (String) -> Unit,
    onSendMessage: (String) -> Boolean,
    onStartVoiceCommand: () -> Unit,
    onStopVoiceCommand: () -> Unit,
    onStopSpeaking: () -> Unit,
    onRescanDiscovery: () -> Unit,
    onRunWidget: (DynamicWidgetCloud) -> Unit,
    onShowToast: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    val tokens = LocalTokyoTokens.current
    val context = LocalContext.current
    var draft by rememberSaveable { mutableStateOf("") }
    var showNewThreadDialog by remember { mutableStateOf(false) }
    var bootCardDismissed by rememberSaveable { mutableStateOf(false) }
    val listState = rememberLazyListState()

    val micPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) onStartVoiceCommand()
        else onShowToast("Microphone permission required for voice commands")
    }

    LaunchedEffect(state.activeThreadMessages.size, state.activeThreadId) {
        if (state.activeThreadMessages.isNotEmpty()) {
            listState.animateScrollToItem(state.activeThreadMessages.size - 1)
        }
    }

    val configuredAgents = remember(state.agentSlots) {
        state.agentSlots.filter { it.isConfigured && it.nickname.isNotBlank() }
    }
    val activeThread = state.activeThread

    Column(modifier = modifier.fillMaxSize()) {
        // 1. Thread Switcher (All Hands, Jarvis Command, Squads, Agent-to-Agent DMs) + New Context
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(MaterialTheme.colorScheme.surface)
                .border(1.dp, tokens.border)
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = 10.dp, vertical = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            val threadList = state.threads.ifEmpty {
                listOf(
                    MeshThreadCloud(id = DEFAULT_ALL_HANDS_THREAD_ID, title = "All Hands on Deck", mode = ThreadMode.ALL_HANDS.name),
                    MeshThreadCloud(id = DEFAULT_JARVIS_THREAD_ID, title = "Jarvis Command", mode = ThreadMode.JARVIS.name)
                )
            }
            threadList.forEach { thread ->
                val selected = thread.id == state.activeThreadId
                val isDm = thread.resolvedMode() == ThreadMode.AGENT_DM
                val isJarvis = thread.resolvedMode() == ThreadMode.JARVIS
                val pillColor = when {
                    isJarvis -> MaterialTheme.colorScheme.secondary
                    isDm -> tokens.working
                    else -> MaterialTheme.colorScheme.primary
                }
                Surface(
                    color = if (selected) pillColor.copy(alpha = 0.2f) else tokens.consoleSurface,
                    shape = RoundedCornerShape(999.dp),
                    modifier = Modifier
                        .minimumInteractiveComponentSize()
                        .border(
                            1.dp,
                            if (selected) pillColor else tokens.border,
                            RoundedCornerShape(999.dp)
                        )
                        .clip(RoundedCornerShape(999.dp))
                        .clickable { onSelectThread(thread.id) }
                        .testTag("thread_pill_${thread.id}")
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        if (isDm) {
                            Icon(
                                imageVector = Icons.Filled.SwapHoriz,
                                contentDescription = null,
                                tint = pillColor,
                                modifier = Modifier.size(14.dp)
                            )
                        } else if (isJarvis) {
                            Icon(
                                imageVector = Icons.Filled.AutoAwesome,
                                contentDescription = null,
                                tint = pillColor,
                                modifier = Modifier.size(14.dp)
                            )
                        }
                        Text(
                            text = thread.title,
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                            color = MaterialTheme.colorScheme.onSurface,
                            maxLines = 1
                        )
                    }
                }
            }

            Surface(
                color = MaterialTheme.colorScheme.primary.copy(alpha = 0.14f),
                shape = RoundedCornerShape(999.dp),
                modifier = Modifier
                    .minimumInteractiveComponentSize()
                    .border(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.5f), RoundedCornerShape(999.dp))
                    .clip(RoundedCornerShape(999.dp))
                    .clickable { showNewThreadDialog = true }
                    .testTag("new_context_button")
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(5.dp)
                ) {
                    Icon(
                        imageVector = Icons.Filled.AddComment,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(14.dp)
                    )
                    Text(
                        text = stringResource(R.string.action_new_chat),
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.primary,
                        fontWeight = FontWeight.SemiBold
                    )
                }
            }
        }

        // 2. Multi-Select Agent Target Chips (hidden inside Jarvis Command or DM banner)
        if (activeThread?.resolvedMode() != ThreadMode.JARVIS) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(MaterialTheme.colorScheme.surface.copy(alpha = 0.65f))
                    .border(1.dp, tokens.border)
                    .horizontalScroll(rememberScrollState())
                    .padding(horizontal = 12.dp, vertical = 6.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                TargetChip(
                    label = "All Hands",
                    selected = state.selectedTargets.isEmpty(),
                    isOnline = true,
                    isBusy = false,
                    accentColor = MaterialTheme.colorScheme.primary,
                    onClick = { onToggleTarget("@all") }
                )

                configuredAgents.forEach { slot ->
                    val runtime = state.runtimeStates[slot.slotIndex]
                    val accent = tokens.agentPalette[slot.colorIndex % tokens.agentPalette.size]
                    val isSelected = state.selectedTargets.any { it.equals(slot.nickname, ignoreCase = true) }
                    TargetChip(
                        label = slot.nickname,
                        selected = isSelected,
                        isOnline = runtime?.isOnline == true,
                        isBusy = runtime?.isWorking == true,
                        accentColor = accent,
                        onClick = { onToggleTarget(slot.nickname) }
                    )
                }
            }
        }

        // 3. Autonomous Agent-to-Agent DM Control Banner
        if (activeThread != null && activeThread.resolvedMode() == ThreadMode.AGENT_DM) {
            Surface(
                color = tokens.working.copy(alpha = 0.10f),
                modifier = Modifier
                    .fillMaxWidth()
                    .border(1.dp, tokens.working.copy(alpha = 0.4f))
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        text = "Agent DM (${activeThread.participants.joinToString(" ↔ ")}) · ${activeThread.autoRelayTurns} turns left",
                        style = MaterialTheme.typography.labelMedium,
                        color = tokens.working,
                        modifier = Modifier.weight(1f),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Row {
                        IconButton(
                            onClick = { onToggleThreadPaused(activeThread.id) },
                            modifier = Modifier.testTag("toggle_dm_pause_button")
                        ) {
                            Icon(
                                imageVector = if (activeThread.paused) Icons.Filled.PlayArrow else Icons.Filled.Pause,
                                contentDescription = if (activeThread.paused) "Resume DM" else "Pause DM",
                                tint = tokens.working
                            )
                        }
                        IconButton(onClick = { onDeleteThread(activeThread.id) }) {
                            Icon(
                                imageVector = Icons.Filled.DeleteOutline,
                                contentDescription = "Delete conversation",
                                tint = tokens.offline
                            )
                        }
                    }
                }
            }
        }

        // 4. Jarvis Voice Orb Strip + Boot Discovery Progress + Dynamic HUD Widgets
        if (state.blueprint.showJarvisOrb) {
            JarvisVoiceOrbStrip(
                isListening = state.jarvisListening,
                isSpeaking = state.jarvisSpeaking,
                isThinking = state.jarvisThinking,
                partialTranscript = state.partialVoiceTranscript,
                jarvisLastLine = state.jarvisLastLine,
                onStartListening = onStartVoiceCommand,
                onStopListening = onStopVoiceCommand,
                onStopSpeaking = onStopSpeaking,
                onShowToast = onShowToast
            )
        }

        if (!bootCardDismissed && state.bootSteps.isNotEmpty()) {
            BootDiscoveryProgressCard(
                steps = state.bootSteps,
                onRescan = onRescanDiscovery,
                onDismiss = { bootCardDismissed = true }
            )
        }

        DynamicWidgetsStrip(
            widgets = state.widgets,
            onRunWidget = onRunWidget
        )

        // 5. Chat Stream
        if (state.activeThreadMessages.isEmpty()) {
            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .padding(24.dp),
                contentAlignment = Alignment.Center
            ) {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    modifier = Modifier.widthIn(max = 380.dp)
                ) {
                    Icon(
                        imageVector = Icons.Filled.Forum,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary.copy(alpha = 0.7f),
                        modifier = Modifier.size(44.dp)
                    )
                    Spacer(modifier = Modifier.height(10.dp))
                    Text(
                        text = activeThread?.title ?: stringResource(R.string.room_empty_title),
                        style = MaterialTheme.typography.titleMedium
                    )
                    Spacer(modifier = Modifier.height(6.dp))
                    Text(
                        text = stringResource(R.string.room_empty_subtitle),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        } else {
            LazyColumn(
                state = listState,
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth(),
                contentPadding = PaddingValues(horizontal = 14.dp, vertical = 10.dp),
                verticalArrangement = Arrangement.spacedBy(tokens.itemSpacingDp)
            ) {
                items(state.activeThreadMessages, key = { it.id.ifBlank { "${it.timestampMs}_${it.sender}" } }) { msg ->
                    val slotColor = when (msg.messageType) {
                        MessageType.JARVIS.name -> MaterialTheme.colorScheme.secondary
                        MessageType.AGENT_DM.name -> tokens.working
                        else -> state.agentSlots
                            .firstOrNull { it.nickname.equals(msg.sender, ignoreCase = true) }
                            ?.let { tokens.agentPalette[it.colorIndex % tokens.agentPalette.size] }
                            ?: if (msg.fromMe) tokens.online else MaterialTheme.colorScheme.primary
                    }

                    CloudChatBubble(
                        message = msg,
                        operatorName = state.settings.operatorName,
                        senderColor = slotColor,
                        onCopy = {
                            val cb = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                            cb.setPrimaryClip(ClipData.newPlainText("Message", msg.body))
                            onShowToast("Copied")
                        }
                    )
                }
            }
        }

        // 6. Composer with Voice Mic + Send
        Surface(
            color = MaterialTheme.colorScheme.surface,
            tonalElevation = 3.dp,
            modifier = Modifier
                .fillMaxWidth()
                .border(1.dp, tokens.border)
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 10.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                val targetDisplay = when {
                    activeThread?.resolvedMode() == ThreadMode.JARVIS -> "Jarvis"
                    state.selectedTargets.isNotEmpty() -> state.selectedTargets.joinToString(", ")
                    else -> "all hands (or @jarvis)"
                }

                IconButton(
                    onClick = {
                        if (state.jarvisListening) {
                            onStopVoiceCommand()
                        } else {
                            val granted = ContextCompat.checkSelfPermission(
                                context,
                                Manifest.permission.RECORD_AUDIO
                            ) == PackageManager.PERMISSION_GRANTED
                            if (granted) onStartVoiceCommand()
                            else micPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
                        }
                    },
                    modifier = Modifier.testTag("composer_mic_button")
                ) {
                    Icon(
                        imageVector = Icons.Filled.Mic,
                        contentDescription = stringResource(R.string.action_jarvis_voice),
                        tint = if (state.jarvisListening) tokens.online else MaterialTheme.colorScheme.secondary
                    )
                }

                OutlinedTextField(
                    value = draft,
                    onValueChange = { draft = it },
                    placeholder = {
                        Text(
                            text = stringResource(R.string.composer_placeholder, targetDisplay),
                            style = MaterialTheme.typography.bodyMedium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    },
                    maxLines = 4,
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                    keyboardActions = KeyboardActions(
                        onSend = {
                            if (draft.isNotBlank()) {
                                onSendMessage(draft)
                                draft = ""
                            }
                        }
                    ),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = MaterialTheme.colorScheme.primary,
                        unfocusedBorderColor = tokens.border,
                        focusedContainerColor = tokens.consoleSurface,
                        unfocusedContainerColor = tokens.consoleSurface
                    ),
                    modifier = Modifier
                        .weight(1f)
                        .testTag("message_input")
                )

                Button(
                    onClick = {
                        if (draft.isNotBlank()) {
                            onSendMessage(draft)
                            draft = ""
                        }
                    },
                    enabled = draft.isNotBlank(),
                    contentPadding = PaddingValues(horizontal = 16.dp, vertical = 14.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.primary,
                        contentColor = MaterialTheme.colorScheme.onPrimary
                    ),
                    modifier = Modifier
                        .minimumInteractiveComponentSize()
                        .testTag("send_message_button")
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.Send,
                        contentDescription = stringResource(R.string.action_send),
                        modifier = Modifier.size(18.dp)
                    )
                }
            }
        }
    }

    if (showNewThreadDialog) {
        NewConversationDialog(
            availableAgents = configuredAgents.map { it.nickname },
            onDismiss = { showNewThreadDialog = false },
            onCreate = { title, mode, participants, turns, prompt ->
                onCreateConversation(title, mode, participants, turns, prompt)
                showNewThreadDialog = false
            }
        )
    }
}

@Composable
private fun NewConversationDialog(
    availableAgents: List<String>,
    onDismiss: () -> Unit,
    onCreate: (title: String, mode: ThreadMode, participants: List<String>, turns: Int, prompt: String) -> Unit
) {
    var mode by remember { mutableStateOf(ThreadMode.MULTI_SELECT) }
    var title by remember { mutableStateOf("") }
    var chosenAgents by remember { mutableStateOf<Set<String>>(emptySet()) }
    var turnBudget by remember { mutableFloatStateOf(4f) }
    var starterPrompt by remember { mutableStateOf("") }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Start Fresh Context / DM") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(
                    modifier = Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    FilterChip(
                        selected = mode == ThreadMode.ALL_HANDS,
                        onClick = { mode = ThreadMode.ALL_HANDS },
                        label = { Text("All Hands") }
                    )
                    FilterChip(
                        selected = mode == ThreadMode.MULTI_SELECT,
                        onClick = { mode = ThreadMode.MULTI_SELECT },
                        label = { Text("Squad") }
                    )
                    FilterChip(
                        selected = mode == ThreadMode.AGENT_DM,
                        onClick = { mode = ThreadMode.AGENT_DM },
                        label = { Text("Agent DM") }
                    )
                }

                OutlinedTextField(
                    value = title,
                    onValueChange = { title = it },
                    label = { Text("Context Name (optional)") },
                    placeholder = {
                        Text(
                            if (mode == ThreadMode.AGENT_DM) "e.g. P920 <-> Laptop Debug"
                            else "e.g. Fresh Refactor Session"
                        )
                    },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )

                if (mode != ThreadMode.ALL_HANDS) {
                    Text(
                        text = if (mode == ThreadMode.AGENT_DM) "Pick 2 Hermes nodes for direct DM:"
                        else "Select participating Hermes nodes:",
                        style = MaterialTheme.typography.labelMedium
                    )
                    if (availableAgents.isEmpty()) {
                        Text(
                            text = "No named nodes configured yet — add nodes on the Nodes tab or enter names later.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    } else {
                        Row(
                            modifier = Modifier.horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            availableAgents.forEach { nick ->
                                val selected = nick in chosenAgents
                                FilterChip(
                                    selected = selected,
                                    onClick = {
                                        chosenAgents = if (selected) {
                                            chosenAgents - nick
                                        } else if (mode == ThreadMode.AGENT_DM && chosenAgents.size >= 2) {
                                            (chosenAgents.drop(1) + nick).toSet()
                                        } else {
                                            chosenAgents + nick
                                        }
                                    },
                                    label = { Text(nick) }
                                )
                            }
                        }
                    }
                }

                if (mode == ThreadMode.AGENT_DM) {
                    Text(
                        text = "Auto-Relay Turn Budget: ${turnBudget.roundToInt()} turns",
                        style = MaterialTheme.typography.labelSmall
                    )
                    Slider(
                        value = turnBudget,
                        onValueChange = { turnBudget = it },
                        valueRange = 1f..10f
                    )
                }

                OutlinedTextField(
                    value = starterPrompt,
                    onValueChange = { starterPrompt = it },
                    label = { Text("Starter Prompt (optional)") },
                    placeholder = { Text("Kick off this fresh context…") },
                    maxLines = 3,
                    modifier = Modifier.fillMaxWidth()
                )
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    val participants = if (mode == ThreadMode.ALL_HANDS) emptyList() else chosenAgents.toList()
                    val resolvedTitle = title.trim().ifBlank {
                        when (mode) {
                            ThreadMode.ALL_HANDS -> "Fresh All Hands"
                            ThreadMode.AGENT_DM -> "DM: ${participants.joinToString(" ↔ ").ifBlank { "Agents" }}"
                            ThreadMode.MULTI_SELECT -> participants.joinToString(", ").ifBlank { "Squad Chat" }
                            ThreadMode.JARVIS -> "Jarvis"
                        }
                    }
                    onCreate(
                        resolvedTitle,
                        mode,
                        participants,
                        if (mode == ThreadMode.AGENT_DM) turnBudget.roundToInt() else 0,
                        starterPrompt.trim()
                    )
                },
                enabled = mode == ThreadMode.ALL_HANDS ||
                    (mode == ThreadMode.MULTI_SELECT && chosenAgents.isNotEmpty()) ||
                    (mode == ThreadMode.AGENT_DM && chosenAgents.size >= 2) ||
                    availableAgents.isEmpty()
            ) {
                Text("Start")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancel") }
        }
    )
}

@Composable
private fun TargetChip(
    label: String,
    selected: Boolean,
    isOnline: Boolean,
    isBusy: Boolean,
    accentColor: Color,
    onClick: () -> Unit
) {
    val tokens = LocalTokyoTokens.current
    val bg = if (selected) accentColor.copy(alpha = 0.2f) else tokens.consoleSurface
    val border = if (selected) accentColor else tokens.border

    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        modifier = Modifier
            .minimumInteractiveComponentSize()
            .clip(RoundedCornerShape(999.dp))
            .background(bg)
            .border(1.dp, border, RoundedCornerShape(999.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 7.dp)
    ) {
        val dotColor = when {
            isBusy -> tokens.working
            isOnline -> tokens.online
            else -> MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.45f)
        }
        AnimatedStatusDot(color = dotColor, pulsing = isBusy)
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium,
            color = if (selected) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant,
            fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium
        )
    }
}

@Composable
private fun CloudChatBubble(
    message: MeshMessageCloud,
    operatorName: String,
    senderColor: Color,
    onCopy: () -> Unit
) {
    val tokens = LocalTokyoTokens.current
    val timeFormatter = remember { SimpleDateFormat("HH:mm", Locale.getDefault()) }
    val timeText = remember(message.timestampMs) {
        timeFormatter.format(Date(message.timestampMs.coerceAtLeast(0L)))
    }

    val bubbleBg = when {
        message.fromMe -> tokens.myMessageBg
        message.messageType == MessageType.JARVIS.name -> MaterialTheme.colorScheme.secondaryContainer
        else -> tokens.consoleSurface
    }
    val bubbleBorder = when {
        message.fromMe -> tokens.myMessageBorder
        message.messageType == MessageType.JARVIS.name -> MaterialTheme.colorScheme.secondary.copy(alpha = 0.55f)
        else -> tokens.border
    }

    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = if (message.fromMe) Arrangement.End else Arrangement.Start
    ) {
        Column(
            modifier = Modifier
                .widthIn(max = 350.dp)
                .clip(RoundedCornerShape(tokens.cornerRadiusDp))
                .background(bubbleBg)
                .border(1.dp, bubbleBorder, RoundedCornerShape(tokens.cornerRadiusDp))
                .clickable(onClick = onCopy)
                .padding(horizontal = tokens.cardPaddingDp, vertical = 10.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Text(
                    text = if (message.fromMe) operatorName else message.sender,
                    style = MaterialTheme.typography.labelMedium,
                    color = senderColor,
                    fontWeight = FontWeight.SemiBold
                )
                if (message.target != "@all" && message.target != "@room") {
                    Text(
                        text = "→ ${message.target}",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false)
                    )
                }
                Spacer(modifier = Modifier.weight(1f))
                Text(
                    text = timeText,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            Spacer(modifier = Modifier.height(4.dp))

            val formattedBody = remember(message.body) {
                buildAnnotatedString {
                    val parts = message.body.split("`")
                    parts.forEachIndexed { index, part ->
                        if (index % 2 == 1) {
                            pushStyle(
                                SpanStyle(
                                    fontFamily = JetBrainsMonoFamily,
                                    background = Color(0xFF15151E)
                                )
                            )
                            append(" $part ")
                            pop()
                        } else {
                            append(part)
                        }
                    }
                }
            }

            Text(
                text = formattedBody,
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurface
            )
        }
    }
}
