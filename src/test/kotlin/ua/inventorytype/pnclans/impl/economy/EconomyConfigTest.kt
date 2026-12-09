package ua.inventorytype.pnclans.impl.economy

import com.charleskorn.kaml.Yaml
import kotlin.test.Test
import kotlin.test.assertEquals
import ua.inventorytype.pnclans.impl.config.EconomyConfig
import ua.inventorytype.pnclans.impl.config.EconomyProvider

/** Выбор экономики в config.yml: по умолчанию Vault, ExcellentEconomy включается строкой в конфиге. */
class EconomyConfigTest {
    @Test
    fun `по умолчанию Vault`() {
        val config = Yaml.default.decodeFromString(EconomyConfig.serializer(), "{}")
        assertEquals(EconomyProvider.VAULT, config.provider)
        assertEquals("coins", config.excellentCurrency)
    }

    @Test
    fun `читает ExcellentEconomy и валюту`() {
        val config = Yaml.default.decodeFromString(
            EconomyConfig.serializer(),
            "provider: EXCELLENT\nexcellentCurrency: gems\n"
        )
        assertEquals(EconomyProvider.EXCELLENT, config.provider)
        assertEquals("gems", config.excellentCurrency)
    }

    @Test
    fun `без ExcellentEconomy на сервере экономика недоступна`() {
        val config = Yaml.default.decodeFromString(EconomyConfig.serializer(), "provider: EXCELLENT")
        val service = EconomyService { config }
        assertEquals(EconomyProvider.EXCELLENT, config.provider)
        assertEquals(false, runCatching { service.isEnabled }.getOrDefault(false))
    }
}
