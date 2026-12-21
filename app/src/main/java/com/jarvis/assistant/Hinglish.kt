package com.jarvis.assistant

import java.util.Locale

/**
 * Hindi speech recognition returns Devanagari ("यूट्यूब खोलो"), but the command patterns are written
 * in Roman letters ("youtube kholo"). This turns the common command words and app names into
 * Roman letters. Other words (song names, message text) are left as they are.
 */
object Hinglish {
    private val words = mapOf(
        // verbs / fillers
        "खोलो" to "kholo", "खोल" to "khol", "खोलिए" to "kholo", "खोलना" to "kholo", "ओपन" to "open", "चालू" to "chalu",
        "शुरू" to "chalu", "चलाओ" to "chalao", "चलाइए" to "chalao", "चला" to "chala", "चलाना" to "chalao", "बजाओ" to "bajao",
        "बजा" to "baja", "बजाइए" to "bajao", "सुनाओ" to "sunao", "सुना" to "suna", "सुनाइए" to "sunao", "लगाओ" to "lagao",
        "लगा" to "laga", "लगाइए" to "lagao", "प्ले" to "play", "दिखाओ" to "dikhao", "दिखा" to "dikha",
        "करो" to "karo", "कर" to "kar", "करना" to "karo", "कीजिए" to "karo", "दो" to "do", "दे" to "do", "भेजो" to "bhejo",
        "भेज" to "bhejo", "भेजना" to "bhejo", "बंद" to "band", "रुको" to "ruko", "रुक" to "ruk", "स्टॉप" to "stop",
        "बताओ" to "batao", "बता" to "bata", "बोलो" to "bolo", "ढूंढो" to "dhundo", "ढूँढो" to "dhundo", "खोजो" to "dhundo",
        "सर्च" to "search", "कॉल" to "call", "फोन" to "phone", "मैसेज" to "message", "एसएमएस" to "sms", "टेक्स्ट" to "text",
        "पर" to "par", "पे" to "pe", "में" to "mein", "मे" to "me", "को" to "ko", "की" to "ki", "कि" to "ki", "से" to "se",
        "हाँ" to "haan", "हां" to "haan", "नहीं" to "nahi", "नही" to "nahi", "ठीक" to "theek", "है" to "hai",
        "मुझे" to "mujhe", "जरा" to "zara", "ज़रा" to "zara", "प्लीज" to "please", "प्लीज़" to "please", "एक" to "ek",
        "जार्विस" to "jarvis", "जारविस" to "jarvis", "गाना" to "gana", "गाने" to "gaane", "गीत" to "gana",
        // phone things
        "टॉर्च" to "torch", "टार्च" to "torch", "फ्लैशलाइट" to "torch", "ऑन" to "on", "ऑफ" to "off", "बैटरी" to "battery",
        "टाइमर" to "timer", "अलार्म" to "alarm", "रिमाइंडर" to "reminder", "मौसम" to "mausam", "खबरें" to "khabrein",
        "खबर" to "khabar", "समय" to "time", "टाइम" to "time", "वॉल्यूम" to "volume", "आवाज" to "awaaz", "आवाज़" to "awaaz",
        "वाईफाई" to "wifi", "वाईफ़ाई" to "wifi", "ब्लूटूथ" to "bluetooth", "नोट" to "note", "नोट्स" to "notes",
        "मिनट" to "minute", "घंटे" to "ghante", "घंटा" to "ghanta", "सेकंड" to "second", "बाद" to "baad", "बजे" to "baje",
        "सुबह" to "subah", "शाम" to "shaam", "रात" to "raat", "याद" to "yaad", "रखो" to "rakho", "दिलाना" to "dilana",
        "दिलाओ" to "dilao", "यूट्यूब" to "youtube", "यूटयूब" to "youtube", "यूट्यूबे" to "youtube", "यूटूब" to "youtube",
        "व्हाट्सएप" to "whatsapp", "वाट्सएप" to "whatsapp", "व्हाट्सऐप" to "whatsapp", "व्हाट्सअप" to "whatsapp",
        "वॉट्सऐप" to "whatsapp", "वाट्सऐप" to "whatsapp", "व्हाट्सप" to "whatsapp", "व्हाट्स" to "whatsapp",
        // app names
        "रील" to "reel", "रील्स" to "reels", "पोस्ट" to "post", "लाइक" to "like", "कमेंट" to "comment", "कमेन्ट" to "comment", "शेयर" to "share", "स्टोरी" to "story", "फॉलो" to "follow", "स्क्रॉल" to "scroll", "डिलीट" to "delete", "डाउनलोड" to "download", "अपलोड" to "upload", "चेक" to "check", "देखना" to "dekho", "पढ़ो" to "padho", "पढ़" to "padho", "लिखो" to "likho", "टाइप" to "type", "रेडिट" to "reddit", "लिंक्डइन" to "linkedin", "पिनटेरेस्ट" to "pinterest", "रिप्लाई" to "reply", "जवाब" to "jawab", "फॉरवर्ड" to "forward", "ब्लॉक" to "block", "म्यूट" to "mute", "लॉक" to "lock", "पीछे" to "peeche", "होम" to "home", "रीसेंट" to "recent", "नोटिफिकेशन" to "notification", "नोटिफिकेशंस" to "notifications", "और" to "aur", "फोटो" to "photos", "फोटोज" to "photos", "चैट" to "chat",
        "कैमरा" to "camera", "गैलरी" to "gallery", "सेटिंग्स" to "settings", "सेटिंग" to "settings", "क्रोम" to "chrome",
        "गूगल" to "google", "कैलकुलेटर" to "calculator", "घड़ी" to "clock", "इंस्टाग्राम" to "instagram",
        "फेसबुक" to "facebook", "टेलीग्राम" to "telegram", "स्पॉटिफाई" to "spotify", "मैप्स" to "maps", "मैप" to "maps",
        "जीमेल" to "gmail", "स्टोर" to "store", "म्यूजिक" to "music", "म्यूज़िक" to "music", "फाइल्स" to "files",
        "कॉन्टैक्ट्स" to "contacts", "कैलेंडर" to "calendar", "ट्विटर" to "twitter", "स्नैपचैट" to "snapchat",
        "स्क्रीन" to "screen", "देखो" to "dekho", "नेटफ्लिक्स" to "netflix", "हॉटस्टार" to "hotstar", "अमेज़न" to "amazon", "अमेजन" to "amazon", "फ्लिपकार्ट" to "flipkart"
    )

    private val digits = mapOf(
        '०' to '0', '१' to '1', '२' to '2', '३' to '3', '४' to '4', '५' to '5', '६' to '6', '७' to '7', '८' to '8', '९' to '9'
    )

    fun normalize(raw: String): String {
        var t = raw.trim()
        if (t.none { it in 'ऀ'..'ॿ' }) return t
        // joined spellings the recognizer sometimes splits
        t = t.replace("यू ट्यूब", "यूट्यूब").replace("व्हाट्स ऐप", "व्हाट्सऐप").replace("वाट्स ऐप", "वाट्सऐप")
        t = t.replace("प्ले स्टोर", "playstore")
        val sb = StringBuilder()
        for (c in t) sb.append(digits[c] ?: c)
        val out = sb.toString().replace("।", " ").replace(",", " ,").split(Regex("\\s+")).filter { it.isNotEmpty() }.map { w ->
            words[w] ?: words[w.trimEnd('.', '!', '?')] ?: w
        }
        return out.joinToString(" ").replace(" ,", ",").replace("playstore", "play store")
            .lowercase(Locale.ROOT).let { fixCase(it, t) }
    }

    // keep Devanagari content words untouched (lowercase only affects Latin letters)
    private fun fixCase(lower: String, @Suppress("UNUSED_PARAMETER") orig: String) = lower
}
