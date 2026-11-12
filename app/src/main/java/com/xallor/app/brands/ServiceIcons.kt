package com.xallor.app.brands

import com.xallor.app.R
import java.net.URI
import java.util.Locale

/** Local display metadata only. No account lookup or network request. */
internal object ServiceIcons {
    data class Mark(val id: String, val name: String, val resource: Int)
    val all = listOf(
        Mark("github", "GitHub", R.drawable.brand_github), Mark("dropbox", "Dropbox", R.drawable.brand_dropbox),
        Mark("notion", "Notion", R.drawable.brand_notion), Mark("proton", "Proton", R.drawable.brand_proton),
        Mark("gitlab", "GitLab", R.drawable.brand_gitlab), Mark("cloudflare", "Cloudflare", R.drawable.brand_cloudflare),
        Mark("google", "Google", R.drawable.brand_google), Mark("figma", "Figma", R.drawable.brand_figma),
        Mark("linear", "Linear", R.drawable.brand_linear), Mark("discord", "Discord", R.drawable.brand_discord),
        Mark("bitwarden", "Bitwarden", R.drawable.brand_bitwarden), Mark("slack", "Slack", R.drawable.brand_slack),
        Mark("amazonwebservices", "AWS", R.drawable.brand_amazonwebservices),
    )
    private val byId = all.associateBy { it.id }
    private val aliases = mapOf(
        "github.com" to "github", "www.github.com" to "github", "gitlab.com" to "gitlab", "www.gitlab.com" to "gitlab",
        "google.com" to "google", "accounts.google.com" to "google", "dropbox.com" to "dropbox",
        "notion.so" to "notion", "notion.com" to "notion", "proton.me" to "proton", "protonmail" to "proton",
        "proton mail" to "proton", "figma.com" to "figma", "linear.app" to "linear", "cloudflare.com" to "cloudflare",
        "aws" to "amazonwebservices", "amazon web services" to "amazonwebservices", "slack.com" to "slack",
        "discord.com" to "discord", "bitwarden.com" to "bitwarden",
    )
    fun match(issuer: String): Mark? {
        var key = issuer.trim().lowercase(Locale.ROOT)
        if (key.startsWith("http://") || key.startsWith("https://")) {
            key = runCatching { URI(key).host }.getOrNull() ?: return null
        }
        return byId[aliases[key] ?: key.replace(Regex("\\s+"), "")]
    }
    fun resolve(issuer: String, selected: String?): Mark? = when (selected) {
        null, "auto" -> match(issuer)
        else -> byId[selected] // "letter" and future unknown IDs safely fall back; never silently rebind.
    }
    fun label(selected: String?): String = when (selected) {
        null, "auto" -> "自动识别"
        "letter" -> "字母图标"
        else -> byId[selected]?.name ?: "保留现有图标"
    }
    fun letter(issuer: String): String = issuer.trim().let {
        if (it.isEmpty()) "#" else String(Character.toChars(it.codePointAt(0))).uppercase(Locale.ROOT)
    }
}
