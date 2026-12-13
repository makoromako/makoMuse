package io.github.nanomuse.usage

import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.util.Locale
import java.util.concurrent.TimeUnit

/**
 * makoMuse: what is left on a provider account, asked with the person's own key. Only providers
 * that publish a balance endpoint are asked; for the rest the answer is null and the page leaves
 * the value blank.
 *
 * - OpenRouter: `GET /api/v1/credits` (credits bought minus used); when that key may not read
 *   it, `GET /api/v1/key` (what is left of this key's own limit).
 * - DeepSeek: `GET /user/balance`.
 * - Moonshot (Kimi): `GET /v1/users/me/balance`; USD on api.moonshot.ai, CNY on api.moonshot.cn.
 * - SiliconFlow: `GET /v1/user/info`; USD on api.siliconflow.com, CNY on api.siliconflow.cn.
 */
object MakoBalance {

    /** One amount, in the currency the provider reports. */
    data class Money(val amount: Double, val currency: String) {
        override fun toString(): String = when (currency) {
            "USD" -> "$" + String.format(Locale.US, "%,.2f", amount)
            "CNY" -> "¥" + String.format(Locale.US, "%,.2f", amount)
            else -> String.format(Locale.US, "%,.2f", amount) + " " + currency
        }
    }

    enum class Kind { OPENROUTER, DEEPSEEK, MOONSHOT, SILICONFLOW }

    /** Which balance endpoint answers for an API host; null when none is known. */
    fun kindFor(host: String?): Kind? = when {
        host == null -> null
        host == "openrouter.ai" -> Kind.OPENROUTER
        host == "api.deepseek.com" -> Kind.DEEPSEEK
        host == "api.moonshot.ai" || host == "api.moonshot.cn" -> Kind.MOONSHOT
        host == "api.siliconflow.com" || host == "api.siliconflow.cn" -> Kind.SILICONFLOW
        else -> null
    }

    private val client by lazy {
        OkHttpClient.Builder()
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(10, TimeUnit.SECONDS)
            .build()
    }

    /** Asks the provider; null when it has no endpoint, the key may not read it, or it fails. Blocking. */
    fun fetch(host: String, key: String): List<Money>? {
        val kind = kindFor(host) ?: return null
        return runCatching {
            when (kind) {
                Kind.OPENROUTER -> get("https://openrouter.ai/api/v1/credits", key)?.let(::parseOpenRouterCredits)
                    ?: get("https://openrouter.ai/api/v1/key", key)?.let(::parseOpenRouterKey)
                Kind.DEEPSEEK -> get("https://api.deepseek.com/user/balance", key)?.let(::parseDeepSeek)
                Kind.MOONSHOT -> get("https://$host/v1/users/me/balance", key)
                    ?.let { parseMoonshot(it, if (host.endsWith(".cn")) "CNY" else "USD") }
                Kind.SILICONFLOW -> get("https://$host/v1/user/info", key)
                    ?.let { parseSiliconFlow(it, if (host.endsWith(".cn")) "CNY" else "USD") }
            }
        }.getOrNull()?.takeIf { it.isNotEmpty() }
    }

    private fun get(url: String, key: String): String? {
        val req = Request.Builder().url(url).header("Authorization", "Bearer $key").get().build()
        client.newCall(req).execute().use { r -> return if (r.isSuccessful) r.body?.string() else null }
    }

    private fun num(o: JSONObject, name: String): Double? =
        o.opt(name)?.toString()?.toDoubleOrNull()

    fun parseOpenRouterCredits(body: String): List<Money>? {
        val d = JSONObject(body).optJSONObject("data") ?: return null
        val total = num(d, "total_credits") ?: return null
        val used = num(d, "total_usage") ?: 0.0
        return listOf(Money(total - used, "USD"))
    }

    /** Only a key with its own spending limit says what is left; an unlimited key says nothing. */
    fun parseOpenRouterKey(body: String): List<Money>? {
        val d = JSONObject(body).optJSONObject("data") ?: return null
        if (d.isNull("limit_remaining")) return null
        return num(d, "limit_remaining")?.let { listOf(Money(it, "USD")) }
    }

    fun parseDeepSeek(body: String): List<Money>? {
        val infos = JSONObject(body).optJSONArray("balance_infos") ?: return null
        return (0 until infos.length()).mapNotNull { i ->
            val o = infos.optJSONObject(i) ?: return@mapNotNull null
            val amount = num(o, "total_balance") ?: return@mapNotNull null
            Money(amount, o.optString("currency").ifBlank { "CNY" })
        }.sortedBy { if (it.currency == "USD") 0 else 1 }
    }

    fun parseMoonshot(body: String, currency: String): List<Money>? {
        val d = JSONObject(body).optJSONObject("data") ?: return null
        return num(d, "available_balance")?.let { listOf(Money(it, currency)) }
    }

    fun parseSiliconFlow(body: String, currency: String): List<Money>? {
        val d = JSONObject(body).optJSONObject("data") ?: return null
        return (num(d, "totalBalance") ?: num(d, "balance"))?.let { listOf(Money(it, currency)) }
    }
}
