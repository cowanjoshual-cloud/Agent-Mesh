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
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.isImeVisible
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Bolt
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.Forum
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Radar
import androidx.compose.material.icons.filled.SwapHoriz
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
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
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import com.example.R
import com.example.data.cloud.DynamicWidgetCloud
import com.example.data.cloud.MeshMessageCloud
import com.example.data.cloud.MeshThreadCloud
import com.example.data.local.AgentSlotEntity
import com.example.model.AgentRuntimeState
import com.example.model.MessageType
import com.example.model.ThreadMode
import com.example.ui.DEFAULT_ALL_HANDS_THREAD_ID
import com.example.ui.DEFAULT_JARVIS_THREAD_ID
import com.example.ui.MeshUiState
import com.example.ui.components.AnimatedStatusDot
import com.example.ui.components.BootDiagnosticsSheet
import com.example.ui.components.DynamicWidgetsSheet
import com.example.ui.components.JarvisActiveStatusBanner
import com.example.ui.components.ScanningProgressBanner
import com.example.ui.theme.JetBrainsMonoFamily
import com.example.ui.theme.LocalTokyoTokens
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.roundToInt

@OptIn(ExperimentalLayoutApi::class)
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
    val isImeVisible = WindowInsets.isImeVisible

    var draft by rememberSaveable { mutableStateOf("") }
    var showThreadsSheet by remember { mutableStateOf(false) }
    var showTargetsSheet by remember { mutableStateOf(false) }
    var showNewThreadDialog by remember { mutableStateOf(false) }
    var showDiagnosticsSheet by remember { mutableStateOf(false) }
    var showWidgetsSheet by remember { mutableStateOf(false) }
    var scanBannerDismissed by rememberSaveable { mutableStateOf(false) }

    val listState = rememberLazyListState()

    val micPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) onStartVoiceCommand()
        else onShowToast("Microphone permission required for voice commands")
    }

    LaunchedEffect(state.activeThreadMessages.size, state.activeThreadId, isImeVisible) {
        if (state.activeThreadMessages.isNotEmpty()) {
            listState.animateScrollToItem(state.activeThreadMessages.size - 1)
        }
    }

    LaunchedEffect(state.isScanning) {
        if (state.isScanning) {
            scanBannerDismissed = false
        }
    }

    val configuredAgents = remember(state.agentSlots) {
        state.agentSlots.filter { it.isConfigured && it.nickname.isNotBlank() }
    }
    val threadList = remember(state.threads) {
        state.threads.ifEmpty {
            listOf(
                MeshThreadCloud(id = DEFAULT_ALL_HANDS_THREAD_ID, title = "All Hands on Deck", mode = ThreadMode.ALL_HANDS.name),
                MeshThreadCloud(id = DEFAULT_JARVIS_THREAD_ID, title = "Jarvis Command", mode = ThreadMode.JARVIS.name)
            )
        }
    }
    val activeThread = state.activeThread ?: threadList.firstOrNull { it.id == state.activeThreadId }

    Column(modifier = modifier.fillMaxSize()) {
        // Single ultra-clean 48dp context & routing bar
        Surface(
            color = MaterialTheme.colorScheme.surface.copy(alpha = 0.72f),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 10.dp, end = 4.dp, top = 2.dp, bottom = 2.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    // Context / Thread selector pill
                    val isDm = activeThread?.resolvedMode() == ThreadMode.AGENT_DM
                    val isJarvis = activeThread?.resolvedMode() == ThreadMode.JARVIS
                    val threadAccent = when {
                        isJarvis -> MaterialTheme.colorScheme.secondary
                        isDm -> tokens.working
                        else -> MaterialTheme.colorScheme.primary
                    }

                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(5.dp),
                        modifier = Modifier
                            .weight(1f, fill = false)
                            .minimumInteractiveComponentSize()
                            .clip(RoundedCornerShape(999.dp))
                            .background(tokens.consoleSurface)
                            .border(1.dp, tokens.border, RoundedCornerShape(999.dp))
                            .clickable { showThreadsSheet = true }
                            .padding(horizontal = 11.dp, vertical = 7.dp)
                            .testTag("thread_switcher_button")
                    ) {
                        if (isDm) {
                            Icon(
                                imageVector = Icons.Filled.SwapHoriz,
                                contentDescription = null,
                                tint = threadAccent,
                                modifier = Modifier.size(14.dp)
                            )
                        } else if (isJarvis) {
                            Icon(
                                imageVector = Icons.Filled.AutoAwesome,
                                contentDescription = null,
                                tint = threadAccent,
                                modifier = Modifier.size(14.dp)
                            )
                        }
                        Text(
                            text = activeThread?.title ?: "All Hands",
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.onSurface,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Icon(
                            imageVector = Icons.Filled.KeyboardArrowDown,
                            contentDescription = "Switch context",
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(16.dp)
                        )
                    }

                    // Target node selector pill (hidden inside Jarvis Command)
                    if (!isJarvis) {
                        val anyBusy = configuredAgents.any { state.runtimeStates[it.slotIndex]?.isWorking == true }
                        val anyOnline = configuredAgents.any { state.runtimeStates[it.slotIndex]?.isOnline == true }
                        val targetDotColor = when {
                            anyBusy -> tokens.working
                            anyOnline -> tokens.online
                            else -> MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.55f)
                        }
                        val targetSummary = when {
                            state.selectedTargets.isEmpty() -> "To: All"
                            state.selectedTargets.size == 1 -> "To: ${state.selectedTargets.first()}"
                            else -> "To: ${state.selectedTargets.size} nodes"
                        }

                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(5.dp),
                            modifier = Modifier
                                .minimumInteractiveComponentSize()
                                .clip(RoundedCornerShape(999.dp))
                                .background(
                                    if (state.selectedTargets.isNotEmpty()) {
                                        MaterialTheme.colorScheme.primary.copy(alpha = 0.14f)
                                    } else {
                                        tokens.consoleSurface
                                    }
                                )
                                .border(
                                    1.dp,
                                    if (state.selectedTargets.isNotEmpty()) MaterialTheme.colorScheme.primary.copy(alpha = 0.5f)
                                    else tokens.border,
                                    RoundedCornerShape(999.dp)
                                )
                                .clickable { showTargetsSheet = true }
                                .padding(horizontal = 10.dp, vertical = 7.dp)
                                .testTag("target_picker_button")
                        ) {
                            AnimatedStatusDot(color = targetDotColor, pulsing = anyBusy)
                            Text(
                                text = targetSummary,
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurface,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Icon(
                                imageVector = Icons.Filled.KeyboardArrowDown,
                                contentDescription = "Choose recipient nodes",
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(15.dp)
                            )
                        }
                    }

                    Spacer(modifier = Modifier.weight(1f))

                    if (state.widgets.isNotEmpty()) {
                        IconButton(
                            onClick = { showWidgetsSheet = true },
                            modifier = Modifier.testTag("widgets_menu_button")
                        ) {
                            Icon(
                                imageVector = Icons.Filled.Bolt,
                                contentDescription = "Quick macros",
                                tint = MaterialTheme.colorScheme.secondary,
                                modifier = Modifier.size(19.dp)
                            )
                        }
                    }

                    if (state.bootSteps.isNotEmpty() || state.isScanning) {
                        IconButton(
                            onClick = { showDiagnosticsSheet = true },
                            modifier = Modifier.testTag("scan_diagnostics_button")
                        ) {
                            Icon(
                                imageVector = Icons.Filled.Radar,
                                contentDescription = "Discovery log",
                                tint = if (state.isScanning) tokens.working else MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(19.dp)
                            )
                        }
                    }

                    IconButton(
                        onClick = { showNewThreadDialog = true },
                        modifier = Modifier.testTag("new_context_button")
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Add,
                            contentDescription = stringResource(R.string.action_new_chat),
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(21.dp)
                        )
                    }
                }
                HorizontalDivider(thickness = 1.dp, color = tokens.border)
            }
        }

        // Ephemeral 1-line banners ONLY while active (0dp height when idle)
        JarvisActiveStatusBanner(
            isListening = state.jarvisListening,
            isSpeaking = state.jarvisSpeaking,
            isThinking = state.jarvisThinking,
            partialTranscript = state.partialVoiceTranscript,
            onStopListening = onStopVoiceCommand,
            onStopSpeaking = onStopSpeaking
        )

        if (!scanBannerDismissed) {
            ScanningProgressBanner(
                isScanning = state.isScanning,
                steps = state.bootSteps,
                onOpenDetails = { showDiagnosticsSheet = true },
                onDismiss = { scanBannerDismissed = true }
            )
        }

        if (activeThread != null && activeThread.resolvedMode() == ThreadMode.AGENT_DM) {
            Surface(
                color = tokens.working.copy(alpha = 0.10f),
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 14.dp, end = 4.dp, top = 2.dp, bottom = 2.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        text = "${activeThread.participants.joinToString(" ↔ ")} · ${activeThread.autoRelayTurns} turns left",
                        style = MaterialTheme.typography.labelSmall,
                        color = tokens.working,
                        modifier = Modifier.weight(1f),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    IconButton(
                        onClick = { onToggleThreadPaused(activeThread.id) },
                        modifier = Modifier.testTag("toggle_dm_pause_button")
                    ) {
                        Icon(
                            imageVector = if (activeThread.paused) Icons.Filled.PlayArrow else Icons.Filled.Pause,
                            contentDescription = if (activeThread.paused) "Resume DM" else "Pause DM",
                            tint = tokens.working,
                            modifier = Modifier.size(18.dp)
                        )
                    }
                }
            }
        }

        // Main Chat Viewport — owns the majority of the screen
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
                    modifier = Modifier.widthIn(max = 320.dp)
                ) {
                    Icon(
                        imageVector = Icons.Filled.Forum,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary.copy(alpha = 0.65f),
                        modifier = Modifier.size(38.dp)
                    )
                    Spacer(modifier = Modifier.height(10.dp))
                    Text(
                        text = activeThread?.title ?: stringResource(R.string.room_empty_title),
                        style = MaterialTheme.typography.titleMedium,
                        textAlign = TextAlign.Center
                    )
                    Spacer(modifier = Modifier.height(6.dp))
                    Text(
                        text = "Send a message below, tap the mic to talk to Jarvis, or switch nodes at the top.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center
                    )
                }
            }
        } else {
            LazyColumn(
                state = listState,
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth(),
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
                verticalArrangement = Arrangement.spacedBy(tokens.itemSpacingDp)
            ) {
                items(
                    state.activeThreadMessages,
                    key = { it.id.ifBlank { "${it.timestampMs}_${it.sender}" } }
                ) { msg ->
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

        // Clean, spacious, high-visibility message composer
        val targetDisplay = when {
            activeThread?.resolvedMode() == ThreadMode.JARVIS -> "Jarvis"
            state.selectedTargets.isNotEmpty() -> state.selectedTargets.joinToString(", ")
            else -> "all hands"
        }

        Surface(
            color = MaterialTheme.colorScheme.surface,
            modifier = Modifier.fillMaxWidth()
        ) {
            Column {
                HorizontalDivider(thickness = 1.dp, color = tokens.border)
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 10.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.Bottom,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Surface(
                        color = tokens.consoleSurface,
                        shape = RoundedCornerShape(24.dp),
                        modifier = Modifier
                            .weight(1f)
                            .border(
                                1.dp,
                                if (draft.isNotBlank()) MaterialTheme.colorScheme.primary.copy(alpha = 0.5f) else tokens.border,
                                RoundedCornerShape(24.dp)
                            )
                    ) {
                        Row(
                            verticalAlignment = Alignment.Bottom,
                            modifier = Modifier.fillMaxWidth()
                        ) {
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
                                modifier = Modifier
                                    .padding(start = 2.dp, bottom = 2.dp)
                                    .testTag("composer_mic_button")
                            ) {
                                Icon(
                                    imageVector = Icons.Filled.Mic,
                                    contentDescription = stringResource(R.string.action_jarvis_voice),
                                    tint = if (state.jarvisListening) tokens.online else MaterialTheme.colorScheme.secondary
                                )
                            }

                            TextField(
                                value = draft,
                                onValueChange = { draft = it },
                                placeholder = {
                                    Text(
                                        text = stringResource(R.string.composer_placeholder, targetDisplay),
                                        style = MaterialTheme.typography.bodyLarge,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                },
                                textStyle = MaterialTheme.typography.bodyLarge.copy(
                                    color = MaterialTheme.colorScheme.onSurface
                                ),
                                minLines = 1,
                                maxLines = 5,
                                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                                keyboardActions = KeyboardActions(
                                    onSend = {
                                        if (draft.isNotBlank()) {
                                            onSendMessage(draft)
                                            draft = ""
                                        }
                                    }
                                ),
                                colors = TextFieldDefaults.colors(
                                    focusedContainerColor = Color.Transparent,
                                    unfocusedContainerColor = Color.Transparent,
                                    disabledContainerColor = Color.Transparent,
                                    focusedIndicatorColor = Color.Transparent,
                                    unfocusedIndicatorColor = Color.Transparent,
                                    disabledIndicatorColor = Color.Transparent,
                                    cursorColor = MaterialTheme.colorScheme.primary
                                ),
                                modifier = Modifier
                                    .weight(1f)
                                    .testTag("message_input")
                            )
                        }
                    }

                    FilledIconButton(
                        onClick = {
                            if (draft.isNotBlank()) {
                                onSendMessage(draft)
                                draft = ""
                            }
                        },
                        enabled = draft.isNotBlank(),
                        colors = IconButtonDefaults.filledIconButtonColors(
                            containerColor = MaterialTheme.colorScheme.primary,
                            contentColor = MaterialTheme.colorScheme.onPrimary,
                            disabledContainerColor = tokens.consoleSurface,
                            disabledContentColor = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.5f)
                        ),
                        modifier = Modifier
                            .size(48.dp)
                            .testTag("send_message_button")
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.Send,
                            contentDescription = stringResource(R.string.action_send),
                            modifier = Modifier.size(20.dp)
                        )
                    }
                }
            }
        }
    }

    if (showThreadsSheet) {
        ConversationsBottomSheet(
            threads = threadList,
            activeThreadId = state.activeThreadId,
            onSelectThread = { id ->
                onSelectThread(id)
                showThreadsSheet = false
            },
            onTogglePaused = onToggleThreadPaused,
            onDeleteThread = onDeleteThread,
            onCreateNew = {
                showThreadsSheet = false
                showNewThreadDialog = true
            },
            onDismiss = { showThreadsSheet = false }
        )
    }

    if (showTargetsSheet) {
        TargetNodesBottomSheet(
            configuredAgents = configuredAgents,
            runtimeStates = state.runtimeStates,
            selectedTargets = state.selectedTargets,
            onToggleTarget = onToggleTarget,
            onDismiss = { showTargetsSheet = false }
        )
    }

    if (showDiagnosticsSheet) {
        BootDiagnosticsSheet(
            steps = state.bootSteps,
            isScanning = state.isScanning,
            onRescan = onRescanDiscovery,
            onDismiss = { showDiagnosticsSheet = false }
        )
    }

    if (showWidgetsSheet) {
        DynamicWidgetsSheet(
            widgets = state.widgets,
            onRunWidget = onRunWidget,
            onDismiss = { showWidgetsSheet = false }
        )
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

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ConversationsBottomSheet(
    threads: List<MeshThreadCloud>,
    activeThreadId: String,
    onSelectThread: (String) -> Unit,
    onTogglePaused: (String) -> Unit,
    onDeleteThread: (String) -> Unit,
    onCreateNew: () -> Unit,
    onDismiss: () -> Unit
) {
    val tokens = LocalTokyoTokens.current
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        containerColor = MaterialTheme.colorScheme.surface
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    text = "Contexts & DMs",
                    style = MaterialTheme.typography.titleLarge
                )
                Button(onClick = onCreateNew) {
                    Icon(Icons.Filled.Add, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(modifier = Modifier.width(4.dp))
                    Text("New Context")
                }
            }

            threads.forEach { thread ->
                val selected = thread.id == activeThreadId
                val isDm = thread.resolvedMode() == ThreadMode.AGENT_DM
                val isJarvis = thread.resolvedMode() == ThreadMode.JARVIS
                val isDefault = thread.id == DEFAULT_ALL_HANDS_THREAD_ID || thread.id == DEFAULT_JARVIS_THREAD_ID
                val accent = when {
                    isJarvis -> MaterialTheme.colorScheme.secondary
                    isDm -> tokens.working
                    else -> MaterialTheme.colorScheme.primary
                }

                Surface(
                    color = if (selected) accent.copy(alpha = 0.16f) else tokens.consoleSurface,
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .border(
                            1.dp,
                            if (selected) accent else tokens.border,
                            RoundedCornerShape(12.dp)
                        )
                        .clip(RoundedCornerShape(12.dp))
                        .clickable { onSelectThread(thread.id) }
                        .testTag("thread_pill_${thread.id}")
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 14.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = thread.title,
                                style = MaterialTheme.typography.titleSmall,
                                color = MaterialTheme.colorScheme.onSurface,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            val sub = when {
                                isDm -> "DM (${thread.participants.joinToString(" ↔ ")}) · ${thread.autoRelayTurns} turns left"
                                isJarvis -> "Direct Jarvis orchestration & live reshape"
                                thread.participants.isNotEmpty() -> "Squad: ${thread.participants.joinToString(", ")}"
                                else -> "Broadcast to all active nodes"
                            }
                            Text(
                                text = sub,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }

                        if (isDm) {
                            IconButton(onClick = { onTogglePaused(thread.id) }) {
                                Icon(
                                    imageVector = if (thread.paused) Icons.Filled.PlayArrow else Icons.Filled.Pause,
                                    contentDescription = if (thread.paused) "Resume DM" else "Pause DM",
                                    tint = tokens.working
                                )
                            }
                        }

                        if (!isDefault) {
                            IconButton(onClick = { onDeleteThread(thread.id) }) {
                                Icon(
                                    imageVector = Icons.Filled.DeleteOutline,
                                    contentDescription = "Delete conversation",
                                    tint = tokens.offline
                                )
                            }
                        } else if (selected) {
                            Icon(
                                imageVector = Icons.Filled.Check,
                                contentDescription = "Active",
                                tint = accent
                            )
                        }
                    }
                }
            }
            Spacer(modifier = Modifier.height(16.dp))
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun TargetNodesBottomSheet(
    configuredAgents: List<AgentSlotEntity>,
    runtimeStates: Map<Int, AgentRuntimeState>,
    selectedTargets: Set<String>,
    onToggleTarget: (String) -> Unit,
    onDismiss: () -> Unit
) {
    val tokens = LocalTokyoTokens.current
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        containerColor = MaterialTheme.colorScheme.surface
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Text(
                text = "Send Messages To",
                style = MaterialTheme.typography.titleLarge
            )

            val allSelected = selectedTargets.isEmpty()
            Surface(
                color = if (allSelected) MaterialTheme.colorScheme.primary.copy(alpha = 0.16f) else tokens.consoleSurface,
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .border(
                        1.dp,
                        if (allSelected) MaterialTheme.colorScheme.primary else tokens.border,
                        RoundedCornerShape(12.dp)
                    )
                    .clip(RoundedCornerShape(12.dp))
                    .clickable {
                        onToggleTarget("@all")
                        onDismiss()
                    }
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 14.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("All Hands", style = MaterialTheme.typography.titleSmall)
                        Text(
                            text = "Every connected Hermes node receives your prompt",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    if (allSelected) {
                        Icon(
                            imageVector = Icons.Filled.Check,
                            contentDescription = "Selected",
                            tint = MaterialTheme.colorScheme.primary
                        )
                    }
                }
            }

            if (configuredAgents.isEmpty()) {
                Text(
                    text = "No individual Hermes nodes discovered yet. Check the Nodes tab to auto-scan or add one.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            } else {
                configuredAgents.forEach { slot ->
                    val runtime = runtimeStates[slot.slotIndex]
                    val accent = tokens.agentPalette[slot.colorIndex % tokens.agentPalette.size]
                    val isSelected = selectedTargets.any { it.equals(slot.nickname, ignoreCase = true) }
                    val dotColor = when {
                        runtime?.isWorking == true -> tokens.working
                        runtime?.isOnline == true -> tokens.online
                        else -> MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.5f)
                    }

                    Surface(
                        color = if (isSelected) accent.copy(alpha = 0.16f) else tokens.consoleSurface,
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .border(
                                1.dp,
                                if (isSelected) accent else tokens.border,
                                RoundedCornerShape(12.dp)
                            )
                            .clip(RoundedCornerShape(12.dp))
                            .clickable { onToggleTarget(slot.nickname) }
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 14.dp, vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            AnimatedStatusDot(color = dotColor, pulsing = runtime?.isWorking == true)
                            Column(modifier = Modifier.weight(1f)) {
                                Text(slot.nickname, style = MaterialTheme.typography.titleSmall)
                                val hostText = runtime?.lastSeenHost ?: slot.tailscaleIp.ifBlank { "Tailscale node" }
                                val pingText = runtime?.pingMs?.let { " · ${it}ms" }.orEmpty()
                                Text(
                                    text = "$hostText$pingText",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            if (isSelected) {
                                Icon(
                                    imageVector = Icons.Filled.Check,
                                    contentDescription = "Selected",
                                    tint = accent
                                )
                            }
                        }
                    }
                }
            }
            Spacer(modifier = Modifier.height(16.dp))
        }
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
        message.messageType == MessageType.JARVIS.name -> MaterialTheme.colorScheme.secondary.copy(alpha = 0.45f)
        else -> tokens.border
    }

    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = if (message.fromMe) Arrangement.End else Arrangement.Start
    ) {
        Column(
            modifier = Modifier
                .widthIn(max = 320.dp)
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
