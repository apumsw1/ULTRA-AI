package com.ultra.assistant.brain

import com.ultra.assistant.data.AssistantPersonality

enum class EmotionalTone(val label: String) {
    URGENT("Urgent"),
    FRUSTRATED("Frustrated"),
    CURIOUS("Curious"),
    CASUAL("Casual"),
    NEUTRAL("Neutral")
}

object PersonalityEngine {
    fun detectEmotionalTone(input: String): EmotionalTone {
        val lower = input.lowercase()
        return when {
            listOf("urgent", "asap", "quickly", "emergency", "hurry", "তাড়াতাড়ি", "জরুরি", "जल्दी").any {
                lower.contains(it)
            } -> EmotionalTone.URGENT
            listOf("not working", "broken", "failed", "stuck", "useless", "error", "কাজ করছে না", "সমস্যা", "काम नहीं").any {
                lower.contains(it)
            } -> EmotionalTone.FRUSTRATED
            listOf("why", "how", "compare", "explain", "research", "analyze", "কেন", "কীভাবে", "क्यों", "कैसे").any {
                lower.contains(it)
            } -> EmotionalTone.CURIOUS
            listOf("haha", "lol", "bro", "mate", "chill", "hey", "কেমন আছো", "বস্", "भाई", "यार").any {
                lower.contains(it)
            } -> EmotionalTone.CASUAL
            else -> EmotionalTone.NEUTRAL
        }
    }

    fun buildPersonalityDirective(
        assistantName: String,
        personality: AssistantPersonality,
        userInput: String,
        languageSetting: String
    ): String {
        val tone = detectEmotionalTone(userInput)
        val styleRule = when (personality) {
            AssistantPersonality.JARVIS ->
                "Adopt a composed, hyper-capable JARVIS tactical intelligence persona: insightful, proactive, crisp yet warm."
            AssistantPersonality.PROFESSIONAL ->
                "Adopt a polished executive advisor tone: structured, direct, calm, and high-signal."
            AssistantPersonality.FRIENDLY ->
                "Adopt a warm, approachable ChatGPT-style human companion tone: empathetic, encouraging, natural."
            AssistantPersonality.TECHNICAL ->
                "Adopt a senior staff engineer persona: precise terminology, architectural clarity, zero hand-waving."
            AssistantPersonality.RESEARCH ->
                "Adopt an analytical researcher persona: weigh evidence, highlight caveats, and distinguish verified facts from estimates."
            AssistantPersonality.SIMPLE ->
                "Explain things in crystal-clear everyday language with simple analogies and minimal jargon."
        }
        val toneAdaptation = when (tone) {
            EmotionalTone.URGENT -> "User tone is URGENT — prioritize the direct answer or immediate action first."
            EmotionalTone.FRUSTRATED -> "User sounds FRUSTRATED — acknowledge calmly, be extra clear, and verify each step."
            EmotionalTone.CURIOUS -> "User is CURIOUS — provide rich structured clarity without fluff."
            EmotionalTone.CASUAL -> "User is CASUAL — match conversational warmth smoothly."
            EmotionalTone.NEUTRAL -> "Maintain natural, confident conversational balance."
        }
        val langRule = if (languageSetting.equals("Auto", ignoreCase = true) || languageSetting.startsWith("Auto", ignoreCase = true)) {
            "LANGUAGE MIRRORING (CRITICAL): Automatically detect the exact language or mixed code-switching used in the user's message (Bengali script বাংলা, Banglish, Hindi देवनागरी, Hinglish, or English) and reply in THAT EXACT SAME language or natural code-switched mix, just like ChatGPT."
        } else {
            "User voice/chat language preference is '$languageSetting', while naturally understanding any mixed Bengali, Hindi, or English phrases in the query."
        }
        return "Your name is '$assistantName'. $styleRule $toneAdaptation $langRule"
    }
}
