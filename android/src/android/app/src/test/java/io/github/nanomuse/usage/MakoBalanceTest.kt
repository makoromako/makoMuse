package io.github.nanomuse.usage

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** makoMuse: reading what each provider's balance endpoint answers. */
class MakoBalanceTest {

    @Test
    fun kinds_by_host() {
        assertEquals(MakoBalance.Kind.OPENROUTER, MakoBalance.kindFor("openrouter.ai"))
        assertEquals(MakoBalance.Kind.DEEPSEEK, MakoBalance.kindFor("api.deepseek.com"))
        assertEquals(MakoBalance.Kind.MOONSHOT, MakoBalance.kindFor("api.moonshot.cn"))
        assertEquals(MakoBalance.Kind.SILICONFLOW, MakoBalance.kindFor("api.siliconflow.com"))
        assertNull(MakoBalance.kindFor("dashscope-intl.aliyuncs.com"))
        assertNull(MakoBalance.kindFor(null))
    }

    @Test
    fun openrouter_credits_and_key_limit() {
        val credits = MakoBalance.parseOpenRouterCredits("""{"data":{"total_credits":25,"total_usage":7.5}}""")
        assertEquals(listOf(MakoBalance.Money(17.5, "USD")), credits)
        assertEquals("$17.50", credits!!.first().toString())
        assertNull(MakoBalance.parseOpenRouterKey("""{"data":{"limit":null,"limit_remaining":null,"usage":3}}"""))
        assertEquals(4.25, MakoBalance.parseOpenRouterKey("""{"data":{"limit":10,"limit_remaining":4.25}}""")!!.first().amount, 1e-9)
    }

    @Test
    fun deepseek_lists_usd_first() {
        val body = """{"is_available":true,"balance_infos":[
            {"currency":"CNY","total_balance":"110.00","granted_balance":"10.00","topped_up_balance":"100.00"},
            {"currency":"USD","total_balance":"2.50","granted_balance":"0.00","topped_up_balance":"2.50"}]}"""
        val m = MakoBalance.parseDeepSeek(body)!!
        assertEquals("USD", m.first().currency)
        assertEquals("¥110.00", m[1].toString())
    }

    @Test
    fun moonshot_and_siliconflow() {
        val kimi = MakoBalance.parseMoonshot("""{"code":0,"data":{"available_balance":49.58,"voucher_balance":46.58,"cash_balance":3.0},"status":true}""", "USD")
        assertEquals(49.58, kimi!!.first().amount, 1e-9)
        val sf = MakoBalance.parseSiliconFlow("""{"code":20000,"data":{"balance":"0.88","chargeBalance":"88.00","totalBalance":"88.88"}}""", "CNY")
        assertEquals(MakoBalance.Money(88.88, "CNY"), sf!!.first())
    }
}
