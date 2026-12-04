package com.ultra.assistant.brain

import kotlinx.coroutines.flow.first

/**
 * Deterministic rule-based fallback engine used when operating offline or when all LLM engines are unavailable.
 * Reuses [OfflineAssistantEngine] and [ReasoningEngine.buildLocalFastPath] without executing device side-effects
 * prematurely (planned tool calls are returned in [ReasoningDecision] for single-pass execution by [AgentManager]).
 */
class RuleBasedFallbackEngine(
    private val offlineAssistantEngine: OfflineAssistantEngine,
    private val localFastPathResolver: ((String, IntentAnalysis) -> ReasoningDecision?)? = null
) {
    suspend fun evaluate(
        userInput: String,
        intent: IntentAnalysis,
        isCompound: Boolean = IntentEngine.isCompoundAction(userInput),
        priorErrors: List<String> = emptyList(),
        languageLabel: String = intent.detectedLanguage
    ): Pair<String, ReasoningDecision> {
        if (!isCompound) {
            localFastPathResolver?.invoke(userInput, intent)?.let { fast ->
                return "Rule Engine • Local Action" to fast
            }
        }

        val offlineOutcome = offlineAssistantEngine.respond(userInput, intent, null)
        val usedLocalUtility = offlineOutcome.first.contains("Calculator") ||
            offlineOutcome.first.contains("Converter") ||
            offlineOutcome.first.contains("Clock") ||
            offlineOutcome.first.contains("Calendar") ||
            offlineOutcome.first.contains("Telemetry") ||
            offlineOutcome.first.contains("Profile") ||
            offlineOutcome.first.contains("Memory") ||
            offlineOutcome.first.contains("Local Agent") ||
            offlineOutcome.second.plannedTools.isNotEmpty()

        if (usedLocalUtility) {
            return offlineOutcome
        }

        if (priorErrors.isEmpty()) {
            return offlineOutcome
        }

        val compactSummary = BrainErrorClassifier.redactSensitive(priorErrors.take(3).joinToString(" | "))
        val honestReply = when (intent.detectedLanguage.lowercase()) {
            "bn" -> "কোনো অনলাইন বা লোকাল AI ইঞ্জিন এখন সাড়া দিতে পারেনি ($compactSummary)। তবুও আমি অফলাইনে অ্যাপ খোলা, ভলিউম, ফ্ল্যাশলাইট, রিমাইন্ডার বা হিসাব-নিকাশ করতে পারি—অথবা Settings > ULTRA Free Brain থেকে ইঞ্জিন পরীক্ষা করুন।"
            "hi" -> "अभी कोई भी AI इंजन उपलब्ध नहीं हो सका ($compactSummary)। मैं फिर भी ऐप खोलने, वॉल्यूम, फ्लैशलाइट, रिमाइंडर और गणित जैसे ऑफलाइन काम कर सकता हूँ।"
            else -> "No enabled AI model could answer right now ($compactSummary). Deterministic offline commands (open apps, volume, flashlight, reminders, math, time, battery) remain active, or check Settings > ULTRA Free Brain."
        }
        return "Rule Fallback • Honest Degraded Mode" to ReasoningDecision(
            thoughtSummary = "All enabled AI engines failed: $compactSummary",
            directReply = honestReply,
            plannedTools = emptyList(),
            nextActionNeeded = false
        )
    }
}
