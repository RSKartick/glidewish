package com.glidewish.app.agent

import java.util.Locale

internal enum class PermissionChoice(val id: String, vararg val labels: String) {
    ONCE("permission_allow_one_time_button", "only this time", "allow once", "just this once"),
    WHILE_USING("permission_allow_foreground_only_button", "while using the app", "allow while using the app"),
    ALLOW("permission_allow_button", "allow"),
    DENY("permission_deny_button", "don't allow", "do not allow", "deny");

    companion object {
        fun forLabel(label: String) = entries.firstOrNull { normalized(label) in it.labels }
        fun forTool(value: String) = entries.firstOrNull { it.name.equals(value.trim(), true) }
        private fun normalized(text: String) = text.lowercase(Locale.ROOT).replace('’', '\'')
            .replace(Regex("[^\\p{L}\\p{N} ']+"), " ").trim().replace(Regex("\\s+"), " ")
    }
}

internal object RuntimePermission {
    val controllers = setOf(
        "com.android.permissioncontroller", "com.google.android.permissioncontroller",
        "com.android.packageinstaller", "com.google.android.packageinstaller",
    )

    fun matchesResource(owner: String, resource: String?, name: String): Boolean {
        if (owner !in controllers) return false
        val frameworkOwner = owner.replaceFirst("com.google.android.", "com.android.")
        return resource == "$owner:id/$name" || resource == "$frameworkOwner:id/$name"
    }
    private val pointer = Regex("""^(?:(?:please|can you|could you) )*(?:tap|press|choose|select) (?:the )?(.+?)(?: button)?$""")
    private val verb = Regex("""^(?:(?:please|can you|could you) )*(don't (?:allow|grant)|do not (?:allow|grant)|allow|grant|deny|decline|reject) (.+)$""")
    private val group = Regex("""\b(camera|microphone|location|notifications?|contacts|calendar|nearby devices|bluetooth|photos and videos|photos|videos|music and audio|phone calls|sms|physical activity)\b""")

    private fun permissionGroups(text: String) = group.findAll(text).map {
        if (it.value == "notification") "notifications" else it.value
    }.toSet()

    fun authorize(request: String, message: String, options: Set<PermissionChoice>): PermissionChoice? {
        val words = request.lowercase(Locale.ROOT).replace('’', '\'').replace(Regex("[^\\p{L}\\p{N} ']+"), " ")
            .trim().replace(Regex("\\s+"), " ")
        val exact = pointer.matchEntire(words)?.groupValues?.get(1)?.let(PermissionChoice::forLabel)
            ?: PermissionChoice.forLabel(words)
        if (exact != null) return exact.takeIf { it in options }
        val command = verb.matchEntire(words) ?: return null
        val named = permissionGroups(command.groupValues[2])
        val details = message.lowercase(Locale.ROOT).substringAfter(" to ")
            .replace("take pictures and record video", "camera")
            .replace("record audio", "microphone")
            .replace("send you notifications", "notifications")
        val visible = permissionGroups(details)
        if (named.size != 1 || visible != named) return null
        val scope = command.groupValues[2].replace(group, "").trim().replace(Regex("\\s+"), " ")
            .removePrefix("the ").takeUnless { it == "the" }.orEmpty()
        if (!Regex("""^(?:(?:permission|access)(?: (?:only this time|once|while using the app))?|only this time|once|while using the app)?$""")
                .matches(scope)) return null
        val choice = when {
            command.groupValues[1] !in setOf("allow", "grant") -> PermissionChoice.DENY
            scope.endsWith("while using the app") -> PermissionChoice.WHILE_USING
            scope.endsWith("once") || scope.endsWith("only this time") -> PermissionChoice.ONCE
            PermissionChoice.ONCE in options -> PermissionChoice.ONCE
            PermissionChoice.WHILE_USING in options -> null
            else -> PermissionChoice.ALLOW
        }
        return choice?.takeIf { it in options }
    }

    fun reviewOption(choice: PermissionChoice, options: Set<PermissionChoice>): Boolean =
        choice in options &&
            (choice == PermissionChoice.DENY || PermissionChoice.ONCE !in options || choice == PermissionChoice.ONCE)
}
