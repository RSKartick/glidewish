package com.glidewish.app.access

/**
 * English and Hindi names for SystemUI quick-settings toggles. The accessibility service
 * matches tile labels against the aliases returned for the user's spoken query, so a Hindi
 * query finds an English-labeled tile and vice versa.
 */
internal object ToggleNames {

    private data class Group(val keys: Set<String>, val aliases: Set<String>)

    /**
     * Keys are the spoken query variants that name a toggle group; aliases are every tile
     * label the group should match. Members are compared through [LabelMatch.normalize], so
     * case, accents, punctuation and compatibility forms (Wi‑Fi vs WiFi) do not matter while
     * Indic nukta differences stay distinct.
     */
    private val groups = listOf(
        Group(
            keys = setOf("wifi", "wi", "internet", "wlan", "wifiinternet",
                "वाईफ़ाई", "वाईफाई", "वाई-फ़ाई", "वाई-फाई", "इंटरनेट", "वाईफाइ"),
            aliases = setOf("wifi", "internet", "wlan",
                "वाईफ़ाई", "वाईफाई", "इंटरनेट", "वाईफाइ"),
        ),
        Group(
            keys = setOf("torch", "flashlight", "टॉर्च", "फ़्लैशलाइट", "फ्लैशलाइट"),
            aliases = setOf("torch", "flashlight", "टॉर्च", "फ़्लैशलाइट", "फ्लैशलाइट"),
        ),
        Group(
            keys = setOf("bluetooth", "ब्लूटूथ"),
            aliases = setOf("bluetooth", "ब्लूटूथ"),
        ),
        Group(
            keys = setOf("dnd", "donotdisturb", "donotdisturbmode", "डीएनडी", "परेशान न करें"),
            aliases = setOf("dnd", "donotdisturb", "डीएनडी", "परेशान न करें"),
        ),
        Group(
            keys = setOf("airplane", "airplanemode", "flightmode",
                "हवाई जहाज़ मोड", "हवाई जहाज मोड", "फ्लाइट मोड"),
            aliases = setOf("airplane", "airplanemode", "flightmode",
                "हवाई जहाज़ मोड", "हवाई जहाज मोड", "फ्लाइट मोड"),
        ),
        Group(
            keys = setOf("hotspot", "wifihotspot", "personaphotspot", "tethering",
                "हॉटस्पॉट", "वाईफ़ाई हॉटस्पॉट", "वाईफाई हॉटस्पॉट"),
            aliases = setOf("hotspot", "tethering",
                "हॉटस्पॉट", "वाईफ़ाई हॉटस्पॉट", "वाईफाई हॉटस्पॉट"),
        ),
        Group(
            keys = setOf("mobiledata", "cellular", "celldata", "data",
                "मोबाइल डेटा", "सेलुलर डेटा"),
            aliases = setOf("mobiledata", "cellular", "मोबाइल डेटा", "सेलुलर डेटा"),
        ),
        Group(
            keys = setOf("autorotate", "autoorientation", "rotate", "ऑटो-रोटेट", "ऑटो रोटेट"),
            aliases = setOf("autorotate", "autoorientation", "ऑटो-रोटेट", "ऑटो रोटेट"),
        ),
    )

    private val lookup: Map<String, Set<String>> = buildMap {
        for (group in groups) {
            val aliases = group.aliases.map { LabelMatch.normalize(it) }.toSet()
            for (key in group.keys) put(LabelMatch.normalize(key), aliases)
        }
    }

    /** Normalized aliases for a toggle query, including English and Hindi variants. */
    fun aliases(query: String): Set<String> {
        val q = LabelMatch.normalize(query)
        if (q.isEmpty()) return emptySet()
        val group = lookup[q] ?: return setOf(q)
        return buildSet { add(q); addAll(group) }
    }

    /** 1000 exact, 800 startsWith alias (alias length >= 4), 600 contains alias (alias length >= 5), else 0. */
    fun labelScore(label: String, aliases: Set<String>): Int {
        val l = LabelMatch.normalize(label)
        if (l.isEmpty()) return 0
        var best = 0
        for (alias in aliases) {
            val score = when {
                l == alias -> 1000
                alias.length >= 4 && l.startsWith(alias) -> 800
                alias.length >= 5 && l.contains(alias) -> 600
                else -> 0
            }
            if (score > best) best = score
        }
        return best
    }
}
