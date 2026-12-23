package com.kaitaz.app.data.repo

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.Serializable

@Serializable
data class AppSettings(
    val theme: String = "system", // system | light | dark
    /** Palet warna tema: terracotta | sky_blue | slate_gray | obsidian | sage_green | lavender */
    val themePalette: String = "terracotta",
    val reasoningEffort: String = "auto", // auto | none | low | medium | high
    val confirmPolicy: String = "read_only", // ask | read_only | auto_approve
    val toolCalculator: Boolean = true,
    val toolRunJs: Boolean = true,
    val toolRunPython: Boolean = true,
    val toolSearch: Boolean = true,
    val toolReadLink: Boolean = true,
    val toolDateTime: Boolean = true,
    val toolNotesMemory: Boolean = true,
    val allowWorkflowTools: Boolean = false,
    val allowCodeInternet: Boolean = false,
    val allowLocalNetwork: Boolean = false,
    val allowReadPdfLink: Boolean = true,
    val toolsInPrivate: Boolean = false,
    val kenariWebSearch: Boolean = false,
    val kenariWebFetch: Boolean = false,
    val kenariXSearch: Boolean = false,
    val kenariDatetime: Boolean = false,
    val contextBudget: Int = 24_000,
    val maxOutputTokens: Int = 16384,
    val autoTitle: Boolean = true,
    val autoSummary: Boolean = true, // 0 = default model; 4096 cegah hold saldo 402 di NusaGate
    val maxToolOutputChars: Int = 16_000,
    val maxAgentSteps: Int = 10,
    val searchResults: Int = 5,
    val searchSource: String = "ddg",
    val dailyLimitRp: Long = 0,
    val monthlyLimitRp: Long = 50_000,
    val scheduleMonthlyBudgetRp: Long = 15_000,
    val privateTimeoutMin: Int = 5,
    val usdToIdr: Double = 16_200.0,
    val googleAccountEmail: String? = null,
    val googleBackupEnabled: Boolean = false,
    val googleBackupScope: String = "appdata",
    val googleBackupWifiOnly: Boolean = true,
    val googleBackupIncludePrivate: Boolean = false,
    val lastCloudBackupAt: Long = 0L,
    val askedNotificationPermission: Boolean = false,
    /** Batas biaya satu jawaban (0 = tanpa batas). Mode Agent memakai 3x lipat. */
    val agentCostCapRp: Long = 2_000,
    val maxToolCalls: Int = 12,
    val toolImageGen: Boolean = true,
    val imageModelId: String = "",
    val ttsVoice: String = "alloy",
    val ttsSpeed: Float = 1f,
    val sttLanguage: String = "id"
)

class SettingsStore(context: Context) {
    private val prefs = context.getSharedPreferences("kaitaz_settings", Context.MODE_PRIVATE)
    private val _state = MutableStateFlow(load())
    val state: StateFlow<AppSettings> = _state.asStateFlow()

    private fun load(): AppSettings = AppSettings(
        theme = prefs.getString("theme", "system") ?: "system",
        themePalette = prefs.getString("themePalette", "terracotta") ?: "terracotta",
        reasoningEffort = prefs.getString("reasoningEffort", "auto") ?: "auto",
        confirmPolicy = prefs.getString("confirmPolicy", "read_only") ?: "read_only",
        toolCalculator = prefs.getBoolean("toolCalculator", true),
        toolRunJs = prefs.getBoolean("toolRunJs", true),
        toolRunPython = prefs.getBoolean("toolRunPython", true),
        toolSearch = prefs.getBoolean("toolSearch", true),
        toolReadLink = prefs.getBoolean("toolReadLink", true),
        toolDateTime = prefs.getBoolean("toolDateTime", true),
        toolNotesMemory = prefs.getBoolean("toolNotesMemory", true),
        allowWorkflowTools = prefs.getBoolean("allowWorkflowTools", false),
        allowCodeInternet = prefs.getBoolean("allowCodeInternet", false),
        allowLocalNetwork = prefs.getBoolean("allowLocalNetwork", false),
        allowReadPdfLink = prefs.getBoolean("allowReadPdfLink", true),
        toolsInPrivate = prefs.getBoolean("toolsInPrivate", false),
        kenariWebSearch = prefs.getBoolean("kenariWebSearch", false),
        kenariWebFetch = prefs.getBoolean("kenariWebFetch", false),
        kenariXSearch = prefs.getBoolean("kenariXSearch", false),
        kenariDatetime = prefs.getBoolean("kenariDatetime", false),
        contextBudget = prefs.getInt("contextBudget", 24_000),
        maxOutputTokens = prefs.getInt("maxOutputTokens", 16384),
        autoTitle = prefs.getBoolean("autoTitle", true),
        autoSummary = prefs.getBoolean("autoSummary", true),
        maxToolOutputChars = prefs.getInt("maxToolOutputChars", 16_000),
        maxAgentSteps = prefs.getInt("maxAgentSteps", 10),
        searchResults = prefs.getInt("searchResults", 5),
        searchSource = prefs.getString("searchSource", "ddg") ?: "ddg",
        dailyLimitRp = prefs.getLong("dailyLimitRp", 0),
        monthlyLimitRp = prefs.getLong("monthlyLimitRp", 50_000),
        scheduleMonthlyBudgetRp = prefs.getLong("scheduleMonthlyBudgetRp", 15_000),
        privateTimeoutMin = prefs.getInt("privateTimeoutMin", 5),
        usdToIdr = prefs.getFloat("usdToIdr", 16_200f).toDouble(),
        googleAccountEmail = prefs.getString("googleAccountEmail", null),
        googleBackupEnabled = prefs.getBoolean("googleBackupEnabled", false),
        googleBackupScope = prefs.getString("googleBackupScope", "appdata") ?: "appdata",
        googleBackupWifiOnly = prefs.getBoolean("googleBackupWifiOnly", true),
        googleBackupIncludePrivate = prefs.getBoolean("googleBackupIncludePrivate", false),
        lastCloudBackupAt = prefs.getLong("lastCloudBackupAt", 0L),
        askedNotificationPermission = prefs.getBoolean("askedNotificationPermission", false),
        agentCostCapRp = prefs.getLong("agentCostCapRp", 2_000),
        maxToolCalls = prefs.getInt("maxToolCalls", 12),
        toolImageGen = prefs.getBoolean("toolImageGen", true),
        imageModelId = prefs.getString("imageModelId", "") ?: "",
        ttsVoice = prefs.getString("ttsVoice", "alloy") ?: "alloy",
        ttsSpeed = prefs.getFloat("ttsSpeed", 1f),
        sttLanguage = prefs.getString("sttLanguage", "id") ?: "id"
    )

    fun update(block: (AppSettings) -> AppSettings) {
        val s = block(_state.value)
        _state.value = s
        prefs.edit()
            .putString("theme", s.theme)
            .putString("themePalette", s.themePalette)
            .putString("reasoningEffort", s.reasoningEffort)
            .putString("confirmPolicy", s.confirmPolicy)
            .putBoolean("toolCalculator", s.toolCalculator)
            .putBoolean("toolRunJs", s.toolRunJs)
            .putBoolean("toolRunPython", s.toolRunPython)
            .putBoolean("toolSearch", s.toolSearch)
            .putBoolean("toolReadLink", s.toolReadLink)
            .putBoolean("toolDateTime", s.toolDateTime)
            .putBoolean("toolNotesMemory", s.toolNotesMemory)
            .putBoolean("allowWorkflowTools", s.allowWorkflowTools)
            .putBoolean("allowCodeInternet", s.allowCodeInternet)
            .putBoolean("allowLocalNetwork", s.allowLocalNetwork)
            .putBoolean("allowReadPdfLink", s.allowReadPdfLink)
            .putBoolean("toolsInPrivate", s.toolsInPrivate)
            .putBoolean("kenariWebSearch", s.kenariWebSearch)
            .putBoolean("kenariWebFetch", s.kenariWebFetch)
            .putBoolean("kenariXSearch", s.kenariXSearch)
            .putBoolean("kenariDatetime", s.kenariDatetime)
            .putInt("contextBudget", s.contextBudget)
            .putInt("maxOutputTokens", s.maxOutputTokens)
            .putBoolean("autoTitle", s.autoTitle)
            .putBoolean("autoSummary", s.autoSummary)
            .putInt("maxToolOutputChars", s.maxToolOutputChars)
            .putInt("maxAgentSteps", s.maxAgentSteps)
            .putInt("searchResults", s.searchResults)
            .putString("searchSource", s.searchSource)
            .putLong("dailyLimitRp", s.dailyLimitRp)
            .putLong("monthlyLimitRp", s.monthlyLimitRp)
            .putLong("scheduleMonthlyBudgetRp", s.scheduleMonthlyBudgetRp)
            .putInt("privateTimeoutMin", s.privateTimeoutMin)
            .putFloat("usdToIdr", s.usdToIdr.toFloat())
            .putString("googleAccountEmail", s.googleAccountEmail)
            .putBoolean("googleBackupEnabled", s.googleBackupEnabled)
            .putString("googleBackupScope", s.googleBackupScope)
            .putBoolean("googleBackupWifiOnly", s.googleBackupWifiOnly)
            .putBoolean("googleBackupIncludePrivate", s.googleBackupIncludePrivate)
            .putLong("lastCloudBackupAt", s.lastCloudBackupAt)
            .putBoolean("askedNotificationPermission", s.askedNotificationPermission)
            .putLong("agentCostCapRp", s.agentCostCapRp)
            .putInt("maxToolCalls", s.maxToolCalls)
            .putBoolean("toolImageGen", s.toolImageGen)
            .putString("imageModelId", s.imageModelId)
            .putString("ttsVoice", s.ttsVoice)
            .putFloat("ttsSpeed", s.ttsSpeed)
            .putString("sttLanguage", s.sttLanguage)
            .apply()
    }
}
