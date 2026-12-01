package com.ultra.assistant.ui

data class UiCopy(
    val tabChat: String,
    val tabBrain: String,
    val tabVoice: String,
    val tabControl: String,
    val tabAuto: String,
    val tabApps: String,
    val tabSettings: String,
    // Settings headings & labels
    val settingsAiBrainTitle: String,
    val settingsOperatingMode: String,
    val settingsSpeedProfile: String,
    val settingsGatewayRouting: String,
    val settingsGeminiModel: String,
    val settingsSaveAiConfig: String,
    val settingsTestCloudflare: String,
    val settingsLanguageSectionTitle: String,
    val settingsAppUiLanguageLabel: String,
    val settingsAppUiLanguageDesc: String,
    val settingsVoiceChatLanguageLabel: String,
    val settingsVoiceChatLanguageDesc: String,
    val settingsPersonalityTitle: String,
    val settingsAssistantNameLabel: String,
    val settingsVoiceControlsTitle: String,
    val settingsVoiceGenderLabel: String,
    val settingsAppearanceTitle: String,
    val settingsPermissionsTitle: String,
    val settingsDeviceAdminTitle: String,
    val settingsMemoryPrivacyTitle: String,
    // Brain / Intelligence Hub
    val brainHubTitle: String,
    val brainTabAgents: String,
    val brainTabResearch: String,
    val brainTabMemory: String,
    val brainTabAwareness: String
)

object AppStrings {
    fun forLanguage(appUiLanguage: String): UiCopy {
        val norm = appUiLanguage.trim().lowercase()
        return when {
            norm.contains("বাংলা") || norm == "bn" || norm == "bengali" -> bengali
            norm.contains("हिन्दी") || norm.contains("हिंदी") || norm == "hi" || norm == "hindi" -> hindi
            else -> english
        }
    }

    val english = UiCopy(
        tabChat = "Chat",
        tabBrain = "Brain",
        tabVoice = "Voice",
        tabControl = "Control",
        tabAuto = "Auto",
        tabApps = "Apps",
        tabSettings = "Settings",
        settingsAiBrainTitle = "AI Brain & Online/Offline Mode",
        settingsOperatingMode = "Operating Mode",
        settingsSpeedProfile = "AI Speed & Thinking Profile",
        settingsGatewayRouting = "AI Gateway Routing",
        settingsGeminiModel = "Gemini Model",
        settingsSaveAiConfig = "Save AI Config",
        settingsTestCloudflare = "Test Cloudflare",
        settingsLanguageSectionTitle = "App UI & Mix Language Controls",
        settingsAppUiLanguageLabel = "App Interface Language",
        settingsAppUiLanguageDesc = "Controls menus, buttons, and Settings labels (stays English unless changed here).",
        settingsVoiceChatLanguageLabel = "Voice & Chat Mix Language",
        settingsVoiceChatLanguageDesc = "Auto (Full Mix) accepts English, বাংলা, हिन्दी, Banglish, or Hinglish and replies in your spoken mix like ChatGPT.",
        settingsPersonalityTitle = "JARVIS Personality & Identity",
        settingsAssistantNameLabel = "Assistant Name",
        settingsVoiceControlsTitle = "Voice & Conversation Controls",
        settingsVoiceGenderLabel = "Voice Personality",
        settingsAppearanceTitle = "Background Images & UI Themes",
        settingsPermissionsTitle = "Permissions & System Access",
        settingsDeviceAdminTitle = "Device Management (DevicePolicyManager)",
        settingsMemoryPrivacyTitle = "Memory, Encryption & Privacy",
        brainHubTitle = "ULTRA Intelligence Core",
        brainTabAgents = "Agents",
        brainTabResearch = "Research",
        brainTabMemory = "Memory",
        brainTabAwareness = "System"
    )

    private val bengali = UiCopy(
        tabChat = "চ্যাট",
        tabBrain = "ব্রেইন",
        tabVoice = "ভয়েস",
        tabControl = "কন্ট্রোল",
        tabAuto = "অটো",
        tabApps = "অ্যাপস",
        tabSettings = "সেটিংস",
        settingsAiBrainTitle = "এআই ব্রেইন ও অনলাইন/অফলাইন মোড",
        settingsOperatingMode = "অপারেটিং মোড",
        settingsSpeedProfile = "স্পিড ও থিংকিং প্রোফাইল",
        settingsGatewayRouting = "এআই গেটওয়ে রাউটিং",
        settingsGeminiModel = "জেমিনি মডেল",
        settingsSaveAiConfig = "কনফিগ সেভ করুন",
        settingsTestCloudflare = "ক্লাউডফ্লেয়ার টেস্ট",
        settingsLanguageSectionTitle = "অ্যাপ UI এবং মিক্স ভাষা সেটিংস",
        settingsAppUiLanguageLabel = "অ্যাপ ইন্টারফেসের ভাষা",
        settingsAppUiLanguageDesc = "এটি শুধু অ্যাপের মেনু, বাটন ও সেটিংস টেক্সট পরিবর্তন করে।",
        settingsVoiceChatLanguageLabel = "ভয়েস ও চ্যাট মিক্স ভাষা",
        settingsVoiceChatLanguageDesc = "Auto (Full Mix) থাকলে বাংলা, ইংরেজি, হিন্দি, বাংলিশ বা হিংলিশ যেকোনো মিক্সে কথা বললে সেভাবেই উত্তর দেবে।",
        settingsPersonalityTitle = "পার্সোনালিটি ও সহকারী নাম",
        settingsAssistantNameLabel = "সহকারীর নাম",
        settingsVoiceControlsTitle = "ভয়েস ও কথোপকথন কন্ট্রোল",
        settingsVoiceGenderLabel = "ভয়েস ধরন",
        settingsAppearanceTitle = "ব্যাকগ্রাউন্ড ও UI থিম",
        settingsPermissionsTitle = "পারমিশন ও সিস্টেম অ্যাক্সেস",
        settingsDeviceAdminTitle = "ডিভাইস ম্যানেজমেন্ট (DevicePolicyManager)",
        settingsMemoryPrivacyTitle = "মেমোরি, এনক্রিপশন ও প্রাইভেসি",
        brainHubTitle = "আল্ট্রা ইন্টেলিজেন্স কোর",
        brainTabAgents = "এজেন্টস",
        brainTabResearch = "রিসার্চ",
        brainTabMemory = "মেমোরি",
        brainTabAwareness = "সিস্টেম"
    )

    private val hindi = UiCopy(
        tabChat = "चैट",
        tabBrain = "ब्रेन",
        tabVoice = "वॉइस",
        tabControl = "कंट्रोल",
        tabAuto = "ऑटो",
        tabApps = "ऐप्स",
        tabSettings = "सेटिंग्स",
        settingsAiBrainTitle = "AI ब्रेन और ऑनलाइन/ऑफलाइन मोड",
        settingsOperatingMode = "ऑपरेटिंग मोड",
        settingsSpeedProfile = "AI स्पीड और थिंकिंग प्रोफाइल",
        settingsGatewayRouting = "AI गेटवे रूटिंग",
        settingsGeminiModel = "जेमिनी मॉडल",
        settingsSaveAiConfig = "कॉन्फ़िग सेव करें",
        settingsTestCloudflare = "क्लाउडफ्लेयर टेस्ट",
        settingsLanguageSectionTitle = "ऐप UI और मिक्स भाषा कंट्रोल",
        settingsAppUiLanguageLabel = "ऐप इंटरफ़ेस भाषा",
        settingsAppUiLanguageDesc = "यह केवल ऐप के मेन्यू, बटन और सेटिंग्स लेबल बदलता है।",
        settingsVoiceChatLanguageLabel = "वॉइस और चैट मिक्स भाषा",
        settingsVoiceChatLanguageDesc = "Auto (Full Mix) से आप अंग्रेज़ी, हिन्दी, বাংলা या Hinglish मिक्स में बोल सकते हैं और वैसा ही जवाब पाएंगे।",
        settingsPersonalityTitle = "पर्सनैलिटी और असिस्टेंट नाम",
        settingsAssistantNameLabel = "असिस्टेंट का नाम",
        settingsVoiceControlsTitle = "वॉइस और बातचीत कंट्रोल",
        settingsVoiceGenderLabel = "वॉइस प्रकार",
        settingsAppearanceTitle = "बैकग्राउंड और UI थीम",
        settingsPermissionsTitle = "परमिशन और सिस्टम एक्सेस",
        settingsDeviceAdminTitle = "डिवाइस मैनेजमेंट (DevicePolicyManager)",
        settingsMemoryPrivacyTitle = "मेमोरी, एन्क्रिप्शन और प्राइवेसी",
        brainHubTitle = "अल्ट्रा इंटेलिजेंस कोर",
        brainTabAgents = "एजेंट्स",
        brainTabResearch = "रिसर्च",
        brainTabMemory = "मेमोरी",
        brainTabAwareness = "सिस्टम"
    )
}
