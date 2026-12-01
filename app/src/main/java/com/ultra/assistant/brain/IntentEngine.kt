package com.ultra.assistant.brain

import com.ultra.assistant.commands.CommandParser

class IntentEngine {
    fun classify(input: String): IntentAnalysis {
        val cleaned = normalizeSpeechTranscript(input)
        val norm = CommandParser.normalize(cleaned)
        val lang = detectLanguage(cleaned)
        val category = when {
            isVoiceOrPersonalityConfig(norm) -> IntentCategory.VOICE_CONFIG
            isDeepResearchRequest(norm) -> IntentCategory.RESEARCH
            isMemoryForgetRequest(norm) -> IntentCategory.MEMORY_FORGET
            isCompoundAction(cleaned) -> IntentCategory.SCREEN_ACTION
            containsAny(
                norm,
                "open email", "open gmail", "check email", "read email", "read my email",
                "next email", "previous email", "delete email", "delete this email", "delete mail",
                "ইমেইল খোলো", "জিমেইল খোলো", "ইমেইল পড়ো", "ইমেইল পড়ো", "পরের ইমেইল", "ইমেইল ডিলিট", "ইমেইল মুছো",
                "ईमेल खोलो", "जीमेल खोलो", "ईमेल पढ़ो", "अगला ईमेल", "ईमेल हटाओ"
            ) -> IntentCategory.EMAIL_ACTION
            containsAny(
                norm,
                "read screen", "read aloud", "what's on screen", "whats on screen", "what is on screen", "inspect screen",
                "স্ক্রিন দেখ", "স্ক্রিন পড়", "স্ক্রিন পড়", "স্ক্রিন পড়ে শোনাও", "स्क्रीन देखो", "स्क्रीन पढ़ो"
            ) -> IntentCategory.SCREEN_INSPECT
            isAnalyticalOrInformationalQuestion(norm) -> IntentCategory.CONVERSATION
            containsAny(
                norm,
                "lock phone", "lock screen", "ফোন লক", "ডিভাইস তথ্য", "device info",
                "wifi", "wi-fi", "bluetooth", "ওয়াইফাই", "ব্লুটুথ", "brightness",
                "display settings", "network settings", "sound settings",
                "open settings", "open the settings", "সেটিংস খোলো", "सेटिंग्स खोलो",
                "quick settings", "কুইক সেটিংস"
            ) -> IntentCategory.DEVICE_CONTROL
            containsAny(
                norm,
                "volume", "mute", "unmute", "pause music", "play music", "resume music",
                "next song", "previous song", "flashlight", "torch",
                "ভলিউম", "ফ্ল্যাশলাইট", "টর্চ", "পরের গান", "আগের গান", "গান থামাও", "গান চালাও",
                "वॉल्यूम", "फ्लैशलाइट", "अगला गाना", "पिछला गाना"
            ) -> IntentCategory.DEVICE_CONTROL
            containsAny(norm, "call ", "dial ", "phone ", "কল কর", "ফোন কর", "कॉल कर", "फ़ोन कर") ->
                IntentCategory.PHONE_CALL
            containsAny(norm, "notification", "নোটিফিকেশন", "नोटिफिकेशन", "unread") ->
                IntentCategory.NOTIFICATION_READ
            containsAny(norm, "send sms", "prepare sms", "send message", "মেসেজ", "এসএমএস", "संदेश") ->
                IntentCategory.SMS_PREPARE
            containsAny(norm, "remind", "reminder", "রিমাইন্ডার", "মনে করিয়ে", "रिमाइंडर") ->
                IntentCategory.REMINDER
            norm.trim().lowercase() in setOf("next", "next one", "পরের", "পরেরটা", "अगला") ||
                containsAny(
                    norm,
                    "click ", "tap ", "type ", "scroll", "swipe ", "go back", "press back", "go home",
                    "home screen", "recent apps", "next page", "next video", "next slide", "go next",
                    "ক্লিক", "টাইপ", "ব্যাক", "স্ক্রল", "হোম", "পরেরটা", "स्क्रॉल", "होम", "बैक"
                ) -> IntentCategory.SCREEN_ACTION
            (norm.lowercase().startsWith("remember ") && !norm.lowercase().startsWith("reminder")) ||
                containsAny(
                    norm,
                    "remember that", "remember my", "save to memory", "save in memory",
                    "মনে রাখ", "মনে রেখো", "সেভ রাখো", "याद रखना", "याद रखो"
                ) -> IntentCategory.MEMORY_SAVE
            containsAny(norm, "search youtube", "youtube for", "ইউটিউবে সার্চ", "ইউটিউব সার্চ", "यूट्यूब पर खोजो", "यूट्यूब सर्च") ->
                IntentCategory.YOUTUBE_SEARCH
            containsAny(norm, "গান", "song", "music", "youtube music", "गाना") ->
                IntentCategory.MUSIC_SEARCH
            CommandParser.isSearch(norm) ->
                IntentCategory.WEB_SEARCH
            containsAny(norm, "open ", "launch ", "start ", "খোলো", "খুলে দাও", "চালু কর", "खोलो", "ऐप खोलो") ->
                IntentCategory.APP_OPEN
            else -> IntentCategory.CONVERSATION
        }
        val confidence = if (category == IntentCategory.CONVERSATION) 0.65f else 0.92f
        return IntentAnalysis(category, confidence, lang)
    }

    private fun containsAny(text: String, vararg terms: String): Boolean =
        terms.any { text.contains(it, ignoreCase = true) }

    companion object {
        fun isVoiceOrPersonalityConfig(norm: String): Boolean {
            val lower = norm.lowercase()
            val voiceKeywords = listOf(
                "female voice", "male voice", "girl voice", "boy voice", "woman voice", "man voice",
                "change voice", "switch voice", "change your voice", "switch your voice",
                "মেয়ে ভয়েস", "মেয়ের ভয়েস", "মেয়ে কণ্ঠ", "ছেলে ভয়েস", "ছেলের ভয়েস", "ছেলে কণ্ঠ",
                "ভয়েস চেঞ্জ", "ভয়েস পরিবর্তন", "কণ্ঠ পরিবর্তন", "ভয়েস বদলাও",
                "लड़की की आवाज", "लड़के की आवाज", "आवाज बदलो", "फीमेल वॉइस", "मेल वॉइस",
                "speak faster", "speak slower", "talk faster", "talk slower", "voice speed",
                "দ্রুত বলো", "ধীরে বলো", "আস্তে বলো", "तेज बोलो", "धीरे बोलो",
                "jarvis mode", "professional mode", "friendly mode", "technical mode", "research mode", "simple mode",
                "call yourself ", "rename yourself "
            )
            return voiceKeywords.any { lower.contains(it) } ||
                ((lower.contains("voice") || lower.contains("ভয়েস") || lower.contains("आवाज")) &&
                    listOf("male", "female", "girl", "boy", "faster", "slower", "ছেলে", "মেয়ে", "মেয়ে", "নারী", "পুরুষ", "लड़की", "लड़के", "চেঞ্জ", "বদলা").any { lower.contains(it) })
        }

        fun isDeepResearchRequest(norm: String): Boolean {
            val lower = norm.lowercase()
            return listOf(
                "deep research", "research on ", "research about ", "technical research",
                "comparative research", "repository analysis", "analyze github repo",
                "গভীর গবেষণা", "ডিপ রিসার্চ", "রিসার্চ করো", "গবেষণা করো", "रिसर्च करो", "गहन रिसर्च"
            ).any { lower.contains(it) }
        }

        fun isMemoryForgetRequest(norm: String): Boolean {
            val lower = norm.lowercase()
            return lower.startsWith("forget ") ||
                listOf(
                    "forget that", "forget about", "forget my", "delete memory", "remove memory", "clear memory about",
                    "ভুলে যাও", "মেমোরি মুছো", "भूल जाओ", "याददाश्त मिटाओ"
                ).any { lower.contains(it) }
        }

        fun detectLanguage(input: String): String {
            val lower = input.lowercase()
            val hasBn = input.any { it in '\u0980'..'\u09FF' }
            val hasHi = input.any { it in '\u0900'..'\u097F' }
            val hasLatin = input.any { it in 'a'..'z' || it in 'A'..'Z' }
            val banglish = listOf("kholo", "koro", "kore", "korbo", "bhalo", "amar", "tumi", "kemone", "kemon", "thamo", "naam", "bhule", "mone").any {
                Regex("\\b$it\\b").containsMatchIn(lower)
            }
            val hinglish = listOf("kya", "kaise", "karo", "chalu", "band", "mera", "awaaz", "bhool").any {
                Regex("\\b$it\\b").containsMatchIn(lower)
            }
            return when {
                hasBn -> "bn"
                hasHi -> "hi"
                banglish -> "bn"
                hinglish -> "hi"
                hasLatin -> "en"
                else -> "en"
            }
        }

        fun isStopCommand(input: String): Boolean {
            val trimmed = input.trim().lowercase()
                .trimEnd('.', '!', '?', '।')
            if (trimmed.isBlank()) return false
            val exact = setOf(
                "stop", "stop speaking", "stop talking", "be quiet", "shut up", "quiet",
                "stop listening", "cancel", "abort", "halt",
                "থামো", "থাম", "চুপ করো", "চুপ", "বন্ধ করো", "থামিয়ে দাও", "বাতিল করো",
                "রুকো", "रुको", "बंद करो", "चुप रहो", "chup koro", "thamo"
            )
            return trimmed in exact ||
                trimmed.startsWith("stop ultra") ||
                trimmed.startsWith("ultra stop")
        }

        fun extractUserNameDeclaration(input: String): String? {
            val trimmed = input.trim()
            val patterns = listOf(
                Regex("^(?:my name is|call me|i am)\\s+([\\p{L}\\p{M}][\\p{L}\\p{M}\\s'.-]{0,40})$", RegexOption.IGNORE_CASE),
                Regex("^(?:আমার নাম|আমাকে)\\s+([\\p{L}\\p{M}][\\p{L}\\p{M}\\s'.-]{0,40}?)(?:\\s+(?:হয়|হলো|বলো|ডাকো|বলে ডাকো))?$", RegexOption.IGNORE_CASE),
                Regex("^(?:मेरा नाम|मुझे)\\s+([\\p{L}\\p{M}][\\p{L}\\p{M}\\s'.-]{0,40}?)(?:\\s+(?:है|कहें|बोलो))?$", RegexOption.IGNORE_CASE)
            )
            for (pattern in patterns) {
                val match = pattern.find(trimmed) ?: continue
                val candidate = match.groupValues[1]
                    .trim()
                    .trimEnd('.', '!', '?', '।', ',')
                if (candidate.isNotBlank() &&
                    candidate.split(Regex("\\s+")).size <= 4 &&
                    !candidate.contains("ultra", ignoreCase = true)
                ) {
                    return candidate
                }
            }
            return null
        }

        fun normalizeSpeechTranscript(input: String): String {
            var s = input.trim()
            val replacements = listOf(
                Regex("\\bu\\s*tube\\b", RegexOption.IGNORE_CASE) to "YouTube",
                Regex("\\byou\\s+tube\\b", RegexOption.IGNORE_CASE) to "YouTube",
                Regex("\\bwi\\s*fi\\b", RegexOption.IGNORE_CASE) to "wifi",
                Regex("\\bblue\\s+tooth\\b", RegexOption.IGNORE_CASE) to "bluetooth",
                Regex("\\bflash\\s+light\\b", RegexOption.IGNORE_CASE) to "flashlight",
                Regex("\\bwhats\\s+app\\b", RegexOption.IGNORE_CASE) to "WhatsApp",
                Regex("\\bface\\s+book\\b", RegexOption.IGNORE_CASE) to "Facebook",
                Regex("\\binsta\\s+gram\\b", RegexOption.IGNORE_CASE) to "Instagram",
                Regex("\\bg\\s+mail\\b", RegexOption.IGNORE_CASE) to "Gmail",
                Regex("\\be\\s*-?\\s*mail\\b", RegexOption.IGNORE_CASE) to "email"
            )
            replacements.forEach { (pattern, replacement) ->
                s = s.replace(pattern, replacement)
            }
            return s
        }

        fun isAnalyticalOrInformationalQuestion(norm: String): Boolean {
            val trimmed = norm.trim().lowercase()
            if (trimmed.isBlank() || isCompoundAction(trimmed)) return false
            val explicitInspectOrInbox = trimmed.contains("on screen") ||
                trimmed.contains("my notification") ||
                trimmed.contains("unread notification") ||
                trimmed.contains("check notification")
            if (explicitInspectOrInbox) return false
            return listOf(
                "how to ", "how do ", "how does ", "how did ", "how can ", "how is ", "how are ",
                "how many ", "how much ", "why ", "explain ", "describe ", "tell me about ",
                "what is ", "what are ", "what does ", "what's ", "whats ", "who is ", "who was ",
                "when did ", "when was ", "where is ", "compare ", "difference between ",
                "write a ", "write an ", "write me ", "write code", "summarize ", "translate ",
                "create a plan", "help me understand", "start a business", "start writing",
                "কীভাবে ", "কিভাবে ", "কেন ", "ব্যাখ্যা ", "সম্পর্কে ", "লিখে দাও", "অর্থ কী", "বলো তো",
                "कैसे ", "क्यों ", "समझाओ", "बताओ", "के बारे में", "लिखो"
            ).any { trimmed.startsWith(it) || trimmed.contains(" $it") }
        }

        fun isCompoundAction(input: String): Boolean {
            val lower = input.lowercase()
            val hasOpenOrLaunch = listOf(
                "open ", "launch ", "start ", "go to ", "খোলো", "খুলে", "চালু", "खोलो"
            ).any { lower.contains(it) }
            val hasSecondaryVerb = listOf(
                " and ", " then ", " after that ", " search ", " type ", " click ", " tap ",
                " play ", " scroll ", " send ", " message ", " message to ", " read ", " delete ",
                " করে ", " সার্চ", " টাইপ", " ক্লিক", " লিখে", " এবং ", " তারপর ", " স্ক্রল", " পড়", " পড়",
                " और ", " फिर ", " सर्च", " टाइप", " स्क्रॉल", " पढ़"
            ).any { lower.contains(it) }
            val hasTwoScreenActions = listOf("click ", "tap ", "type ", "scroll ").count { lower.contains(it) } >= 2
            return (hasOpenOrLaunch && hasSecondaryVerb) || hasTwoScreenActions
        }
    }
}
