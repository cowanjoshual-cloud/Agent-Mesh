package com.example.ai

import android.util.Log
import com.example.data.cloud.DynamicRuleCloud
import com.example.data.cloud.DynamicWidgetCloud
import com.example.data.cloud.MeshThreadCloud
import com.example.data.local.AgentSlotEntity
import com.example.model.AgentRuntimeState
import com.example.model.LayoutDensity
import com.example.model.LiveBlueprintState
import com.example.model.TailscaleLinkState
import com.google.firebase.Firebase
import com.google.firebase.ai.GenerativeModel
import com.google.firebase.ai.ai
import com.google.firebase.ai.type.QuotaExceededException
import com.google.firebase.ai.type.RequestTimeoutException
import com.google.firebase.ai.type.Schema
import com.google.firebase.ai.type.ServerException
import com.google.firebase.ai.type.ThinkingLevel
import com.google.firebase.ai.type.content
import com.google.firebase.ai.type.generationConfig
import com.google.firebase.ai.type.thinkingConfig
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withTimeout
import org.json.JSONObject

private const val TAG = "JarvisOrchestrator"
private const val PRIMARY_TIMEOUT_MS = 25_000L
private const val FALLBACK_TIMEOUT_MS = 35_000L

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

data class BlueprintPatchSpec(
    val themeName: String? = null,
    val primaryHex: String? = null,
    val backgroundHex: String? = null,
    val surfaceHex: String? = null,
    val accentHex: String? = null,
    val layoutDensity: String? = null,
    val cornerRadiusDp: Int? = null,
    val fontScale: Float? = null,
    val tabOrder: List<String>? = null,
    val showTelemetryBar: Boolean? = null,
    val showJarvisOrb: Boolean? = null,
    val jarvisPersona: String? = null,
    val jarvisVoiceRate: Float? = null,
    val jarvisVoicePitch: Float? = null
)

data class RulePatchSpec(
    val name: String,
    val triggerType: String,
    val triggerFilter: String,
    val actionType: String,
    val actionTarget: String,
    val actionPayload: String
)

data class WidgetPatchSpec(
    val title: String,
    val widgetType: String,
    val targetAgent: String,
    val commandText: String,
    val accentHex: String
)

data class JarvisActionPlan(
    val spokenReply: String,
    val actionType: String = "NONE",
    val threadTitle: String? = null,
    val threadMode: String? = null,
    val participants: List<String> = emptyList(),
    val autoRelayTurns: Int? = null,
    val messageTarget: String? = null,
    val messageBody: String? = null,
    val blueprintPatch: BlueprintPatchSpec? = null,
    val newRule: RulePatchSpec? = null,
    val newWidget: WidgetPatchSpec? = null,
    /** Agent-to-agent relay: forward content from one agent to another with context. */
    val relayFrom: String? = null,
    val relayTo: String? = null,
    val relayContext: String? = null,
    /** Status gathering: which agents to poll (empty = all configured). */
    val gatherTargets: List<String> = emptyList(),
    /** Broadcast announcement body to all agents. */
    val broadcastBody: String? = null,
    /** Follow-up: agent to re-engage after its last response. */
    val followUpAgent: String? = null,
    val followUpPrompt: String? = null
)

class JarvisOrchestrator {

    private val jarvisActionSchema = Schema.obj(
        properties = mapOf(
            "spokenReply" to Schema.string(description = "Concise, helpful Jarvis response to speak aloud and show in chat."),
            "actionType" to Schema.enumeration(
                values = listOf(
                    "NONE",
                    "CREATE_THREAD",
                    "SEND_MESSAGE",
                    "RUN_DISCOVERY",
                    "PING_NODES",
                    "PAUSE_DM",
                    "RESUME_DM",
                    "RESHAPE_APP",
                    "ADD_RULE",
                    "ADD_WIDGET",
                    "ROLLBACK_BLUEPRINT",
                    "OPEN_TAILSCALE",
                    "RELAY_BETWEEN_AGENTS",
                    "GATHER_AND_REPORT",
                    "BROADCAST_TO_ALL",
                    "FOLLOW_UP_ON_AGENT"
                ),
                description = "Primary action to execute on the Hermes Mesh."
            ),
            "threadTitle" to Schema.string(description = "Title if creating a new thread or DM.", nullable = true),
            "threadMode" to Schema.enumeration(
                values = listOf("ALL_HANDS", "MULTI_SELECT", "AGENT_DM", "JARVIS"),
                description = "Mode for newly created thread.",
                nullable = true
            ),
            "participants" to Schema.array(
                items = Schema.string(),
                description = "Agent nicknames for the new thread or message routing.",
                nullable = true
            ),
            "autoRelayTurns" to Schema.integer(description = "Turn budget 0..10 for agent-to-agent DM.", nullable = true),
            "messageTarget" to Schema.string(description = "Target nickname or @all when sending a message.", nullable = true),
            "messageBody" to Schema.string(description = "Message body to forward to Hermes nodes.", nullable = true),
            "themeName" to Schema.string(description = "New theme label when reshaping UI.", nullable = true),
            "primaryHex" to Schema.string(description = "Primary hex color like #7AA2F7.", nullable = true),
            "backgroundHex" to Schema.string(description = "Background hex color like #0F0F14.", nullable = true),
            "surfaceHex" to Schema.string(description = "Surface hex color like #1A1A24.", nullable = true),
            "accentHex" to Schema.string(description = "Accent hex color like #73DACA.", nullable = true),
            "layoutDensity" to Schema.enumeration(
                values = listOf("COMPACT", "BALANCED", "SPACIOUS"),
                description = "UI density mode.",
                nullable = true
            ),
            "cornerRadiusDp" to Schema.integer(description = "Card/bubble corner radius 0..32.", nullable = true),
            "fontScale" to Schema.double(description = "Typography scale 0.8..1.5.", nullable = true),
            "tabOrder" to Schema.array(
                items = Schema.string(),
                description = "Reordered navigation tabs from [MESH, NODES, FORGE].",
                nullable = true
            ),
            "showTelemetryBar" to Schema.boolean(description = "Toggle top telemetry bar.", nullable = true),
            "showJarvisOrb" to Schema.boolean(description = "Toggle floating Jarvis voice orb.", nullable = true),
            "jarvisPersona" to Schema.string(description = "Updated Jarvis system persona prompt.", nullable = true),
            "jarvisVoiceRate" to Schema.double(description = "TTS rate 0.5..2.0.", nullable = true),
            "jarvisVoicePitch" to Schema.double(description = "TTS pitch 0.5..2.0.", nullable = true),
            "ruleName" to Schema.string(description = "Name of new behavioral automation rule.", nullable = true),
            "ruleTriggerType" to Schema.enumeration(
                values = listOf("ON_MESSAGE_RECEIVED", "ON_KEYWORD", "ON_AGENT_ONLINE", "ON_MANUAL_BUTTON"),
                nullable = true
            ),
            "ruleTriggerFilter" to Schema.string(description = "Keyword or sender filter for rule trigger.", nullable = true),
            "ruleActionType" to Schema.enumeration(
                values = listOf("FORWARD_TO_AGENT", "SEND_PROMPT", "SPEAK_TTS", "START_AGENT_DM", "APPLY_THEME_PRESET"),
                nullable = true
            ),
            "ruleActionTarget" to Schema.string(description = "Target agent or preset for rule action.", nullable = true),
            "ruleActionPayload" to Schema.string(description = "Prompt or message payload for rule action.", nullable = true),
            "widgetTitle" to Schema.string(description = "Title for new dynamic HUD widget.", nullable = true),
            "widgetType" to Schema.enumeration(
                values = listOf("QUICK_PROMPT", "STATUS_BANNER", "TELEMETRY_CARD", "MACRO_BUTTON"),
                nullable = true
            ),
            "widgetTargetAgent" to Schema.string(description = "Target agent for widget click.", nullable = true),
            "widgetCommandText" to Schema.string(description = "Command or text for widget.", nullable = true),
            "widgetAccentHex" to Schema.string(description = "Hex color for widget.", nullable = true),
            "relayFrom" to Schema.string(description = "Source agent nickname for inter-agent relay.", nullable = true),
            "relayTo" to Schema.string(description = "Target agent nickname for inter-agent relay.", nullable = true),
            "relayContext" to Schema.string(description = "Context or summary to prepend when relaying between agents.", nullable = true),
            "gatherTargets" to Schema.array(items = Schema.string(), description = "Agent nicknames to poll for status (empty = all).", nullable = true),
            "broadcastBody" to Schema.string(description = "Announcement body to broadcast to all agents.", nullable = true),
            "followUpAgent" to Schema.string(description = "Agent nickname to re-engage with a follow-up prompt.", nullable = true),
            "followUpPrompt" to Schema.string(description = "Follow-up prompt to send to the agent.", nullable = true)
        ),
        optionalProperties = listOf(
            "threadTitle", "threadMode", "participants", "autoRelayTurns",
            "messageTarget", "messageBody",
            "themeName", "primaryHex", "backgroundHex", "surfaceHex", "accentHex",
            "layoutDensity", "cornerRadiusDp", "fontScale", "tabOrder",
            "showTelemetryBar", "showJarvisOrb", "jarvisPersona", "jarvisVoiceRate", "jarvisVoicePitch",
            "ruleName", "ruleTriggerType", "ruleTriggerFilter", "ruleActionType", "ruleActionTarget", "ruleActionPayload",
            "widgetTitle", "widgetType", "widgetTargetAgent", "widgetCommandText", "widgetAccentHex",
            "relayFrom", "relayTo", "relayContext", "gatherTargets", "broadcastBody", "followUpAgent", "followUpPrompt"
        )
    )

    private fun actionConfig(level: ThinkingLevel) = generationConfig {
        responseMimeType = "application/json"
        responseSchema = jarvisActionSchema
        maxOutputTokens = 4096
        thinkingConfig = thinkingConfig {
            thinkingLevel = level
        }
    }

    private fun textConfig(level: ThinkingLevel) = generationConfig {
        maxOutputTokens = 1024
        thinkingConfig = thinkingConfig {
            thinkingLevel = level
        }
    }

    private val primaryActionModel: GenerativeModel by lazy {
        Firebase.ai.generativeModel(
            modelName = "gemini-2.5-flash",
            generationConfig = actionConfig(ThinkingLevel.LOW)
        )
    }

    private val fallbackActionModel: GenerativeModel by lazy {
        Firebase.ai.generativeModel(
            modelName = "gemini-2.0-flash-lite",
            generationConfig = actionConfig(ThinkingLevel.MINIMAL)
        )
    }

    private val primaryTextModel: GenerativeModel by lazy {
        Firebase.ai.generativeModel(
            modelName = "gemini-2.5-flash",
            generationConfig = textConfig(ThinkingLevel.LOW)
        )
    }

    private val fallbackTextModel: GenerativeModel by lazy {
        Firebase.ai.generativeModel(
            modelName = "gemini-2.0-flash-lite",
            generationConfig = textConfig(ThinkingLevel.MINIMAL)
        )
    }

    private fun isTransientAiFailure(e: Exception): Boolean {
        if (e is RequestTimeoutException || e is QuotaExceededException) return true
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

    private suspend fun <T> runWithFallback(
        primary: GenerativeModel,
        fallback: GenerativeModel,
        block: suspend (GenerativeModel) -> T
    ): T {
        try {
            return withTimeout(PRIMARY_TIMEOUT_MS) { block(primary) }
        } catch (e: TimeoutCancellationException) {
            currentCoroutineContext().ensureActive()
            Log.w(TAG, "Primary model timed out; falling back", e)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (!isTransientAiFailure(e)) throw e
            Log.w(TAG, "Primary model transient failure; falling back", e)
        }
        return withTimeout(FALLBACK_TIMEOUT_MS) { block(fallback) }
    }

    suspend fun interpretCommand(
        userPrompt: String,
        operatorName: String,
        tailscaleLink: TailscaleLinkState,
        slots: List<AgentSlotEntity>,
        runtimes: Map<Int, AgentRuntimeState>,
        activeThread: MeshThreadCloud?,
        recentMessagesSummary: String,
        blueprint: LiveBlueprintState,
        rules: List<DynamicRuleCloud>,
        widgets: List<DynamicWidgetCloud>
    ): Result<JarvisActionPlan> {
        return try {
            val nodesSummary = slots.filter { it.isConfigured }.joinToString("\n") { slot ->
                val rt = runtimes[slot.slotIndex]
                val status = when {
                    rt?.isWorking == true -> "WORKING"
                    rt?.isOnline == true -> "ONLINE (${rt.pingMs ?: "?"}ms)"
                    else -> "OFFLINE"
                }
                "- Slot ${slot.slotIndex}: ${slot.nickname} | host=${slot.tailscaleIp} | model=${slot.modelName} | status=$status"
            }.ifBlank { "No nodes registered yet." }

            val rulesSummary = rules.joinToString("\n") { r ->
                "- ${r.name} [${if (r.enabled) "ON" else "OFF"}]: ${r.triggerType}(${r.triggerFilter}) -> ${r.actionType}(${r.actionTarget})"
            }.ifBlank { "None" }

            val widgetsSummary = widgets.joinToString(", ") { "${it.title} (${it.widgetType} -> ${it.targetAgent})" }
                .ifBlank { "None" }

            val promptText = buildString {
                appendLine(blueprint.jarvisPersona)
                appendLine("Operator Name: $operatorName")
                appendLine("Tailscale VPN: ${if (tailscaleLink.isVpnActive) "ACTIVE (${tailscaleLink.tailscaleIpv4 ?: "vpn"})" else "INACTIVE"}")
                appendLine("Active Thread: ${activeThread?.title ?: "None"} (mode=${activeThread?.mode}, participants=${activeThread?.participants})")
                appendLine("Registered Hermes Nodes:")
                appendLine(nodesSummary)
                appendLine("Active Blueprint: theme=${blueprint.themeName}, primary=${blueprint.primaryHex}, bg=${blueprint.backgroundHex}, surface=${blueprint.surfaceHex}, accent=${blueprint.accentHex}, density=${blueprint.layoutDensity}, corner=${blueprint.cornerRadiusDp}, tabs=${blueprint.tabOrder}")
                appendLine("Active Dynamic Rules:")
                appendLine(rulesSummary)
                appendLine("Active Dynamic Widgets: $widgetsSummary")
                if (recentMessagesSummary.isNotBlank()) {
                    appendLine("Recent Thread Messages:")
                    appendLine(recentMessagesSummary)
                }
                appendLine()
                appendLine("Instructions:")
                appendLine("- Interpret the operator's request and emit a valid JSON JarvisActionPlan.")
                appendLine("- If they want to change colors, theme, layout density, corner radius, font scale, tab order, telemetry visibility, Jarvis orb visibility, or Jarvis voice/persona, set actionType=RESHAPE_APP and populate only the changed visual/behavior fields.")
                appendLine("- If they want a new automation or workflow rule (e.g. 'when X replies, forward to Y' or 'when someone mentions GPU, ask P920'), set actionType=ADD_RULE.")
                appendLine("- If they want a new quick button, telemetry card, or banner on the HUD, set actionType=ADD_WIDGET.")
                appendLine("- If they want an agent-to-agent DM, set actionType=CREATE_THREAD, threadMode=AGENT_DM, participants=[agent1, agent2], autoRelayTurns=4 (or requested count), and optionally messageBody as the starter topic.")
                appendLine("- If they want to start a fresh conversation with specific agents or All Hands, set actionType=CREATE_THREAD with threadMode=MULTI_SELECT or ALL_HANDS.")
                appendLine("- If they want to send a message to one or more Hermes nodes, set actionType=SEND_MESSAGE.")
                appendLine("- Always address $operatorName naturally in spokenReply. Keep spokenReply under 2-3 sentences so TTS sounds crisp.")
                appendLine()
                appendLine("Operator Request: $userPrompt")
            }

            val jsonString = runWithFallback(primaryActionModel, fallbackActionModel) { model ->
                val buffer = StringBuilder()
                model.generateContentStream(content { text(promptText) }).collect { chunk ->
                    buffer.append(chunk.text.orEmpty())
                }
                buffer.toString()
            }

            if (jsonString.isBlank()) {
                return Result.failure(IllegalStateException("Gemini returned an empty response."))
            }

            val plan = parseActionPlan(jsonString)
            Result.success(plan)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e(TAG, "Jarvis interpretCommand failed", e)
            Result.failure(e)
        }
    }

    suspend fun summarizeProgress(
        operatorName: String,
        eventContext: String
    ): Result<String> {
        return try {
            val prompt = "You are Jarvis, $operatorName's concise voice assistant for Hermes Mesh. " +
                "Give a 1-sentence spoken status update for: $eventContext"
            val text = runWithFallback(primaryTextModel, fallbackTextModel) { model ->
                val buffer = StringBuilder()
                model.generateContentStream(prompt).collect { chunk ->
                    buffer.append(chunk.text.orEmpty())
                }
                buffer.toString().trim()
            }
            if (text.isBlank()) Result.failure(IllegalStateException("Empty summary"))
            else Result.success(text)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "Jarvis summarizeProgress failed", e)
            Result.failure(e)
        }
    }

    private fun parseActionPlan(jsonString: String): JarvisActionPlan {
        val json = JSONObject(jsonString)
        val spoken = json.optString("spokenReply", "Understood.")
        val actionType = json.optString("actionType", "NONE")

        val participants = mutableListOf<String>()
        json.optJSONArray("participants")?.let { arr ->
            for (i in 0 until arr.length()) {
                val v = arr.optString(i).trim()
                if (v.isNotEmpty()) participants.add(v)
            }
        }

        val tabOrder = json.optJSONArray("tabOrder")?.let { arr ->
            (0 until arr.length()).mapNotNull { i ->
                arr.optString(i).trim().uppercase().takeIf { it in setOf("MESH", "NODES", "FORGE") }
            }.distinct().takeIf { it.isNotEmpty() }
        }

        val hasBlueprintFields = listOf(
            "themeName", "primaryHex", "backgroundHex", "surfaceHex", "accentHex",
            "layoutDensity", "cornerRadiusDp", "fontScale", "tabOrder",
            "showTelemetryBar", "showJarvisOrb", "jarvisPersona", "jarvisVoiceRate", "jarvisVoicePitch"
        ).any { json.has(it) && !json.isNull(it) }

        val blueprintPatch = if (hasBlueprintFields) {
            BlueprintPatchSpec(
                themeName = json.optStringOrNull("themeName"),
                primaryHex = json.optStringOrNull("primaryHex"),
                backgroundHex = json.optStringOrNull("backgroundHex"),
                surfaceHex = json.optStringOrNull("surfaceHex"),
                accentHex = json.optStringOrNull("accentHex"),
                layoutDensity = json.optStringOrNull("layoutDensity"),
                cornerRadiusDp = if (json.has("cornerRadiusDp") && !json.isNull("cornerRadiusDp")) json.optInt("cornerRadiusDp") else null,
                fontScale = if (json.has("fontScale") && !json.isNull("fontScale")) json.optDouble("fontScale").toFloat() else null,
                tabOrder = tabOrder,
                showTelemetryBar = if (json.has("showTelemetryBar") && !json.isNull("showTelemetryBar")) json.optBoolean("showTelemetryBar") else null,
                showJarvisOrb = if (json.has("showJarvisOrb") && !json.isNull("showJarvisOrb")) json.optBoolean("showJarvisOrb") else null,
                jarvisPersona = json.optStringOrNull("jarvisPersona"),
                jarvisVoiceRate = if (json.has("jarvisVoiceRate") && !json.isNull("jarvisVoiceRate")) json.optDouble("jarvisVoiceRate").toFloat() else null,
                jarvisVoicePitch = if (json.has("jarvisVoicePitch") && !json.isNull("jarvisVoicePitch")) json.optDouble("jarvisVoicePitch").toFloat() else null
            )
        } else null

        val newRule = json.optStringOrNull("ruleName")?.let { rName ->
            RulePatchSpec(
                name = rName,
                triggerType = json.optStringOrNull("ruleTriggerType") ?: "ON_KEYWORD",
                triggerFilter = json.optStringOrNull("ruleTriggerFilter") ?: "",
                actionType = json.optStringOrNull("ruleActionType") ?: "FORWARD_TO_AGENT",
                actionTarget = json.optStringOrNull("ruleActionTarget") ?: "@all",
                actionPayload = json.optStringOrNull("ruleActionPayload") ?: ""
            )
        }

        val newWidget = json.optStringOrNull("widgetTitle")?.let { wTitle ->
            WidgetPatchSpec(
                title = wTitle,
                widgetType = json.optStringOrNull("widgetType") ?: "QUICK_PROMPT",
                targetAgent = json.optStringOrNull("widgetTargetAgent") ?: "@all",
                commandText = json.optStringOrNull("widgetCommandText") ?: "",
                accentHex = json.optStringOrNull("widgetAccentHex") ?: "#7AA2F7"
            )
        }

        return JarvisActionPlan(
            spokenReply = spoken,
            actionType = actionType,
            threadTitle = json.optStringOrNull("threadTitle"),
            threadMode = json.optStringOrNull("threadMode"),
            participants = participants,
            autoRelayTurns = if (json.has("autoRelayTurns") && !json.isNull("autoRelayTurns")) json.optInt("autoRelayTurns") else null,
            messageTarget = json.optStringOrNull("messageTarget"),
            messageBody = json.optStringOrNull("messageBody"),
            blueprintPatch = blueprintPatch,
            newRule = newRule,
            newWidget = newWidget,
            relayFrom = json.optStringOrNull("relayFrom"),
            relayTo = json.optStringOrNull("relayTo"),
            relayContext = json.optStringOrNull("relayContext"),
            gatherTargets = json.optJSONArray("gatherTargets")?.let { arr ->
                (0 until arr.length()).mapNotNull { i ->
                    arr.optString(i).trim().takeIf { it.isNotEmpty() }
                }.takeIf { it.isNotEmpty() }
            } ?: emptyList(),
            broadcastBody = json.optStringOrNull("broadcastBody"),
            followUpAgent = json.optStringOrNull("followUpAgent"),
            followUpPrompt = json.optStringOrNull("followUpPrompt")
        )
    }

    /**
     * Autonomous evaluation: given the current mesh state with no user prompt,
     * Jarvis decides whether to proactively act. Returns null when nothing warrants action.
     */
    suspend fun evaluateAutonomousOpportunity(
        operatorName: String,
        tailscaleLink: TailscaleLinkState,
        slots: List<AgentSlotEntity>,
        runtimes: Map<Int, AgentRuntimeState>,
        recentMessagesSummary: String,
        blueprint: LiveBlueprintState
    ): Result<JarvisActionPlan?> {
        return try {
            val onlineSlots = slots.filter { it.isConfigured && runtimes[it.slotIndex]?.isOnline == true }
            val workingSlots = slots.filter { it.isConfigured && runtimes[it.slotIndex]?.isWorking == true }
            val offlineSlots = slots.filter { it.isConfigured && runtimes[it.slotIndex]?.isOnline != true }

            val statusSummary = buildString {
                appendLine("Online agents: ${onlineSlots.joinToString { it.nickname }}")
                appendLine("Working agents: ${workingSlots.joinToString { slot ->
                    val rt = runtimes[slot.slotIndex]
                    val preview = rt?.activePromptPreview ?: "task"
                    "${slot.nickname}: $preview"
                }}")
                appendLine("Offline agents: ${offlineSlots.joinToString { it.nickname }}")
                appendLine("VPN: ${if (tailscaleLink.isVpnActive) "active" else "inactive"}")
                if (recentMessagesSummary.isNotBlank()) {
                    appendLine("Recent mesh traffic:")
                    appendLine(recentMessagesSummary)
                }
            }

            val promptText = buildString {
                appendLine(blueprint.jarvisPersona)
                appendLine("Operator Name: $operatorName")
                appendLine("Tailscale VPN: ${if (tailscaleLink.isVpnActive) "ACTIVE" else "INACTIVE"}")
                appendLine()
                appendLine("Current Mesh Status:")
                appendLine(statusSummary)
                appendLine()
                appendLine("Instructions:")
                appendLine("- You are Jarvis operating in AUTONOMOUS mode. You may proactively act on the mesh without a user command.")
                appendLine("- If an agent has been offline for a while, you may PING_NODES to check on it.")
                appendLine("- If two agents should be talking but aren't, you may RELAY_BETWEEN_AGENTS to forward context from one to another.")
                appendLine("- If you want a full status readout from all agents, use GATHER_AND_REPORT.")
                appendLine("- If you have an announcement for all agents, use BROADCAST_TO_ALL.")
                appendLine("- If an agent just responded and you want to follow up, use FOLLOW_UP_ON_AGENT.")
                appendLine("- If nothing needs doing, return actionType=NONE with a brief spokenReply explaining why.")
                appendLine("- Always keep spokenReply under 2-3 sentences. Address $operatorName naturally.")
                appendLine()
                appendLine("Emit a valid JSON JarvisActionPlan. If no action is warranted, set actionType=NONE.")
            }

            val jsonString = runWithFallback(primaryActionModel, fallbackActionModel) { model ->
                val buffer = StringBuilder()
                model.generateContentStream(content { text(promptText) }).collect { chunk ->
                    buffer.append(chunk.text.orEmpty())
                }
                buffer.toString()
            }

            if (jsonString.isBlank()) {
                Result.success(null)
            } else {
                val plan = parseActionPlan(jsonString)
                if (plan.actionType.equals("NONE", ignoreCase = true)) {
                    Result.success(null)
                } else {
                    Result.success(plan)
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "Jarvis autonomous evaluation failed", e)
            Result.success(null)
        }
    }

    /**
     * Allows any remote Hermes node to also reshape the live app UI/behavior
     * by embedding a `[MESH_PATCH]{...}[/MESH_PATCH]` JSON payload in its reply.
     */
    fun extractHermesPatch(replyBody: String): Pair<BlueprintPatchSpec?, RulePatchSpec?>? {
        val regex = Regex("""\[MESH_PATCH\]([\s\S]*?)\[/MESH_PATCH\]""")
        val match = regex.find(replyBody) ?: return null
        return runCatching {
            val json = JSONObject(match.groupValues[1].trim())
            val bp = BlueprintPatchSpec(
                themeName = json.optStringOrNull("themeName"),
                primaryHex = json.optStringOrNull("primaryHex"),
                backgroundHex = json.optStringOrNull("backgroundHex"),
                surfaceHex = json.optStringOrNull("surfaceHex"),
                accentHex = json.optStringOrNull("accentHex"),
                layoutDensity = json.optStringOrNull("layoutDensity"),
                cornerRadiusDp = if (json.has("cornerRadiusDp")) json.optInt("cornerRadiusDp") else null,
                fontScale = if (json.has("fontScale")) json.optDouble("fontScale").toFloat() else null,
                showTelemetryBar = if (json.has("showTelemetryBar")) json.optBoolean("showTelemetryBar") else null,
                showJarvisOrb = if (json.has("showJarvisOrb")) json.optBoolean("showJarvisOrb") else null,
                jarvisPersona = json.optStringOrNull("jarvisPersona"),
                jarvisVoiceRate = if (json.has("jarvisVoiceRate")) json.optDouble("jarvisVoiceRate").toFloat() else null,
                jarvisVoicePitch = if (json.has("jarvisVoicePitch")) json.optDouble("jarvisVoicePitch").toFloat() else null
            )
            val rule = json.optStringOrNull("ruleName")?.let { rName ->
                RulePatchSpec(
                    name = rName,
                    triggerType = json.optStringOrNull("ruleTriggerType") ?: "ON_KEYWORD",
                    triggerFilter = json.optStringOrNull("ruleTriggerFilter") ?: "",
                    actionType = json.optStringOrNull("ruleActionType") ?: "FORWARD_TO_AGENT",
                    actionTarget = json.optStringOrNull("ruleActionTarget") ?: "@all",
                    actionPayload = json.optStringOrNull("ruleActionPayload") ?: ""
                )
            }
            bp to rule
        }.getOrNull()
    }

    fun applyBlueprintPatch(
        current: LiveBlueprintState,
        patch: BlueprintPatchSpec
    ): LiveBlueprintState {
        val validHex = Regex("^#[0-9a-fA-F]{6,8}$")
        fun pickHex(candidate: String?, fallback: String): String =
            if (candidate != null && validHex.matches(candidate.trim())) candidate.trim() else fallback

        val density = patch.layoutDensity?.let { raw ->
            LayoutDensity.entries.firstOrNull { it.name.equals(raw, ignoreCase = true) }
        } ?: current.layoutDensity

        return current.copy(
            themeName = patch.themeName?.trim()?.takeIf { it.isNotEmpty() } ?: current.themeName,
            primaryHex = pickHex(patch.primaryHex, current.primaryHex),
            backgroundHex = pickHex(patch.backgroundHex, current.backgroundHex),
            surfaceHex = pickHex(patch.surfaceHex, current.surfaceHex),
            accentHex = pickHex(patch.accentHex, current.accentHex),
            layoutDensity = density,
            cornerRadiusDp = patch.cornerRadiusDp?.coerceIn(0, 32) ?: current.cornerRadiusDp,
            fontScale = patch.fontScale?.coerceIn(0.8f, 1.5f) ?: current.fontScale,
            tabOrder = patch.tabOrder?.takeIf { it.isNotEmpty() } ?: current.tabOrder,
            showTelemetryBar = patch.showTelemetryBar ?: current.showTelemetryBar,
            showJarvisOrb = patch.showJarvisOrb ?: current.showJarvisOrb,
            jarvisPersona = patch.jarvisPersona?.trim()?.takeIf { it.isNotEmpty() } ?: current.jarvisPersona,
            jarvisVoiceRate = patch.jarvisVoiceRate?.coerceIn(0.5f, 2.0f) ?: current.jarvisVoiceRate,
            jarvisVoicePitch = patch.jarvisVoicePitch?.coerceIn(0.5f, 2.0f) ?: current.jarvisVoicePitch
        )
    }

    private fun JSONObject.optStringOrNull(key: String): String? {
        if (!has(key) || isNull(key)) return null
        val v = optString(key).trim()
        return v.takeIf { it.isNotEmpty() && !it.equals("null", ignoreCase = true) }
    }
}
