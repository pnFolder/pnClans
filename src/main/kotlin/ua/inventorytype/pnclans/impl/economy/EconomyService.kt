package ua.inventorytype.pnclans.impl.economy

import net.milkbowl.vault.economy.Economy
import org.bukkit.Bukkit
import org.bukkit.entity.Player
import ua.inventorytype.pnclans.impl.config.EconomyConfig
import ua.inventorytype.pnclans.impl.config.EconomyProvider
import java.util.UUID
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit

/**
 * Единая точка денег игрока: создание клана, вклады в казну, магазин.
 * Провайдер (Vault или ExcellentEconomy + id валюты) выбирается в config.yml и читается при каждом вызове,
 * поэтому /clan admin reload меняет его без перезапуска.
 */
class EconomyService(private val config: () -> EconomyConfig) {

    private val excellent = ExcellentEconomyBackend()

    val isEnabled: Boolean
        get() = when (config().provider) {
            EconomyProvider.VAULT -> vault() != null
            EconomyProvider.EXCELLENT -> excellent.isAvailable(config().excellentCurrency)
        }

    /** Человекочитаемое описание выбранной валюты для консоли и /pnlibrary. */
    fun describe(): String = when (config().provider) {
        EconomyProvider.VAULT -> "Vault"
        EconomyProvider.EXCELLENT -> "ExcellentEconomy (${config().excellentCurrency})"
    }

    /** Returns the player's balance, or null when the selected provider is unavailable. */
    fun balance(player: Player): Double? = when (config().provider) {
        EconomyProvider.VAULT -> vault()?.getBalance(player)
        EconomyProvider.EXCELLENT -> excellent.balance(player, config().excellentCurrency)
    }

    fun setup(): Boolean = isEnabled

    /** Почему выбранная экономика не работает, или null, если всё в порядке. */
    fun problem(): String? = when (config().provider) {
        EconomyProvider.VAULT ->
            if (vault() == null) "Vault или плагин экономики не найден." else null
        EconomyProvider.EXCELLENT -> when {
            !excellent.isInstalled() -> "ExcellentEconomy не установлен или не включён."
            !excellent.isAvailable(config().excellentCurrency) -> {
                val known = excellent.currencies()
                "Валюта '${config().excellentCurrency}' не найдена в ExcellentEconomy." +
                    if (known.isEmpty()) "" else " Доступны: ${known.joinToString()}."
            }
            else -> null
        }
    }

    /** ID валют ExcellentEconomy (пусто, если плагина нет или API не отдаёт список). */
    fun excellentCurrencies(): List<String> = excellent.currencies()

    /** Сумма с названием выбранной валюты: «1500 coins» или «1500» для Vault. */
    fun format(amount: Double): String {
        val number = if (amount % 1.0 == 0.0) amount.toLong().toString() else "%.2f".format(amount)
        return when (config().provider) {
            EconomyProvider.VAULT -> vault()?.format(amount) ?: number
            EconomyProvider.EXCELLENT -> "$number ${config().excellentCurrency}"
        }
    }

    fun has(player: Player, amount: Double): Boolean =
        amount.isFinite() && amount >= 0.0 && (balance(player)?.let { it >= amount } ?: false)

    fun withdraw(player: Player, amount: Double): Boolean {
        if (!amount.isFinite() || amount <= 0.0) return false
        return when (config().provider) {
            EconomyProvider.VAULT -> vault()?.withdrawPlayer(player, amount)?.transactionSuccess() ?: false
            EconomyProvider.EXCELLENT -> excellent.withdraw(player, config().excellentCurrency, amount)
        }
    }

    fun depositPlayer(player: Player, amount: Double): Boolean {
        if (!amount.isFinite() || amount <= 0.0) return false
        return when (config().provider) {
            EconomyProvider.VAULT -> vault()?.depositPlayer(player, amount)?.transactionSuccess() ?: false
            EconomyProvider.EXCELLENT -> excellent.deposit(player, config().excellentCurrency, amount)
        }
    }

    private fun vault(): Economy? {
        if (Bukkit.getPluginManager().getPlugin("Vault") == null) return null
        return Bukkit.getServicesManager().getRegistration(Economy::class.java)?.provider
    }
}

/** ExcellentEconomy API через рефлексию: плагин необязательный, сборка не зависит от его jar. */
private class ExcellentEconomyBackend {
    private val apiClass = "su.nightexpress.excellenteconomy.api.ExcellentEconomyAPI"

    @Suppress("UNCHECKED_CAST")
    private fun api(): Any? = runCatching {
        val type = Class.forName(apiClass) as Class<Any>
        Bukkit.getServicesManager().getRegistration(type)?.provider
    }.getOrNull()

    fun isAvailable(currency: String): Boolean {
        val api = api() ?: return false
        return call(api, "hasCurrency", arrayOf(String::class.java), currency) == true
    }

    fun balance(player: Player, currency: String): Double? {
        val api = api() ?: return null
        return (call(api, "getBalance", arrayOf(Player::class.java, String::class.java), player, currency) as? Number)?.toDouble()
    }

    fun withdraw(player: Player, currency: String, amount: Double): Boolean {
        val api = api() ?: return false
        return call(api, "withdraw", arrayOf(Player::class.java, String::class.java, Double::class.javaPrimitiveType!!), player, currency, amount) == true
    }

    fun isInstalled(): Boolean = api() != null

    /** Список ID валют, если API его отдаёт (пробуем несколько известных названий методов). */
    fun currencies(): List<String> {
        val api = api() ?: return emptyList()
        for (name in listOf("getCurrencyIds", "getCurrencies")) {
            val value = call(api, name, emptyArray()) as? Collection<*> ?: continue
            return value.mapNotNull { item ->
                item as? String ?: runCatching { item?.javaClass?.getMethod("getId")?.invoke(item) as? String }.getOrNull()
            }
        }
        return emptyList()
    }

    fun deposit(player: Player, currency: String, amount: Double): Boolean {
        val api = api() ?: return false
        // Сначала синхронный вызов: он не блокирует главный поток ожиданием future.
        val sync = call(api, "deposit", arrayOf(Player::class.java, String::class.java, Double::class.javaPrimitiveType!!), player, currency, amount)
        if (sync != null) return sync == true || successOf(sync)
        val playerId = player.uniqueId
        val future = call(api, "depositAsync", arrayOf(UUID::class.java, String::class.java, Double::class.javaPrimitiveType!!), playerId, currency, amount)
            as? CompletableFuture<*> ?: return false
        val result = runCatching { future.get(5, TimeUnit.SECONDS) }.getOrNull() ?: return false
        return successOf(result)
    }

    private fun successOf(result: Any): Boolean {
        if (result is Boolean) return result
        for (name in listOf("isSuccess", "isSuccessful", "success")) {
            val value = runCatching { result.javaClass.getMethod(name).invoke(result) }.getOrNull()
            if (value != null) return value == true
        }
        return result.toString().equals("SUCCESS", ignoreCase = true)
    }

    private fun call(api: Any, name: String, types: Array<Class<*>>, vararg args: Any): Any? =
        runCatching { api.javaClass.getMethod(name, *types).invoke(api, *args) }.getOrNull()
}
