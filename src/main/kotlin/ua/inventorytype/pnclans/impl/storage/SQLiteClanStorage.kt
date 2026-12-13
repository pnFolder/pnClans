package ua.inventorytype.pnclans.impl.storage

import ua.inventorytype.pnclans.impl.integration.Log

import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.bukkit.Bukkit
import org.bukkit.Location
import org.bukkit.inventory.ItemStack
import ua.inventorytype.pnclans.BukkitPlugin
import ua.inventorytype.pnclans.api.clan.Clan
import ua.inventorytype.pnclans.api.clan.ClanHighlightColor
import ua.inventorytype.pnclans.api.clan.ClanHighlightType
import ua.inventorytype.pnclans.api.clan.ClanRole
import ua.inventorytype.pnclans.api.clan.ClanSetting
import ua.inventorytype.pnclans.impl.clan.ClanImpl
import ua.inventorytype.pnclans.impl.clan.ClanUser
import ua.inventorytype.pnclans.impl.clan.ClanDailyCombatStats
import java.io.File
import java.sql.DriverManager
import java.util.UUID
import ua.inventorytype.pnclans.api.clan.TreasuryTransaction
import ua.inventorytype.pnclans.api.clan.TreasuryTransactionType
import ua.inventorytype.pnclans.api.event.ClanPointsAntiFarmReason

/**
 * SQLite database storage implementation utilizing JDBC connection pooling and JSON payload fallback.
 */
class SQLiteClanStorage(private val plugin: BukkitPlugin) : IClanStorage {

    private val dbFile = File(plugin.dataFolder, "clans.db")
    private val json = Json {
        prettyPrint = false
        ignoreUnknownKeys = true
    }

    init {
        Class.forName("org.sqlite.JDBC")
        initDb()
    }

    @Volatile
    private var connection: java.sql.Connection? = null

    @Synchronized
    private fun getConnection(): java.sql.Connection {
        var conn = connection
        if (conn == null || conn.isClosed) {
            conn = DriverManager.getConnection("jdbc:sqlite:${dbFile.absolutePath}")
            connection = conn
        }
        return conn
    }

    override fun close() {
        synchronized(this) {
            runCatching { connection?.close() }
            connection = null
        }
    }

    private fun initDb() {
        val conn = getConnection()
        conn.createStatement().use { stmt ->
            // Enable WAL mode for high-concurrency performance and zero disk locks
            stmt.execute("PRAGMA journal_mode=WAL;")
            stmt.executeUpdate(
                """
                CREATE TABLE IF NOT EXISTS clans (
                    id TEXT PRIMARY KEY,
                    name TEXT NOT NULL,
                    level INTEGER NOT NULL,
                    mmr INTEGER NOT NULL,
                    kills INTEGER NOT NULL,
                    deaths INTEGER NOT NULL,
                    bank REAL NOT NULL,
                    points INTEGER NOT NULL DEFAULT 0,
                    highlight TEXT NOT NULL DEFAULT 'AQUA',
                    highlight_mode TEXT NOT NULL DEFAULT 'ALWAYS',
                    data TEXT NOT NULL
                );
                """.trimIndent()
            )

            stmt.executeUpdate(
                """
                CREATE TABLE IF NOT EXISTS chests (
                    clan_id TEXT PRIMARY KEY,
                    items TEXT NOT NULL
                );
                """.trimIndent()
            )

            runCatching {
                val existingCols = mutableSetOf<String>()
                val rs = stmt.executeQuery("PRAGMA table_info(clans)")
                while (rs.next()) {
                    existingCols.add(rs.getString("name").lowercase())
                }
                if (!existingCols.contains("id")) stmt.executeUpdate("ALTER TABLE clans ADD COLUMN id TEXT DEFAULT ''")
                if (!existingCols.contains("name")) stmt.executeUpdate("ALTER TABLE clans ADD COLUMN name TEXT DEFAULT ''")
                if (!existingCols.contains("level")) stmt.executeUpdate("ALTER TABLE clans ADD COLUMN level INTEGER DEFAULT 1")
                if (!existingCols.contains("mmr")) stmt.executeUpdate("ALTER TABLE clans ADD COLUMN mmr INTEGER DEFAULT 1000")
                if (!existingCols.contains("kills")) stmt.executeUpdate("ALTER TABLE clans ADD COLUMN kills INTEGER DEFAULT 0")
                if (!existingCols.contains("deaths")) stmt.executeUpdate("ALTER TABLE clans ADD COLUMN deaths INTEGER DEFAULT 0")
                if (!existingCols.contains("bank")) stmt.executeUpdate("ALTER TABLE clans ADD COLUMN bank REAL DEFAULT 0.0")
                if (!existingCols.contains("points")) stmt.executeUpdate("ALTER TABLE clans ADD COLUMN points INTEGER DEFAULT 0")
                if (!existingCols.contains("highlight")) stmt.executeUpdate("ALTER TABLE clans ADD COLUMN highlight TEXT DEFAULT 'AQUA'")
                if (!existingCols.contains("highlight_mode")) stmt.executeUpdate("ALTER TABLE clans ADD COLUMN highlight_mode TEXT DEFAULT 'ALWAYS'")
                if (!existingCols.contains("data")) stmt.executeUpdate("ALTER TABLE clans ADD COLUMN data TEXT DEFAULT ''")
            }
        }
    }

    override fun saveClan(clan: Clan): Boolean {
        return runCatching {
            val memberModels = clan.users.map { user ->
                ClanMemberModel(
                    uuid = user.uuid.toString(),
                    name = user.playerName,
                    role = clan.getUserRole(user).name,
                    kills = (user as? ClanUser)?.kills ?: 0,
                    deaths = (user as? ClanUser)?.deaths ?: 0,
                    playtimeSeconds = (user as? ClanUser)?.playtimeSeconds ?: 0L,
                    points = (user as? ClanUser)?.points ?: 0,
                    combatDays = (user as? ClanUser)?.dailyCombatStats.orEmpty().mapValues { (_, stats) ->
                        ClanDailyCombatStatsModel(stats.kills, stats.deaths)
                    }
                )
            }
            val settingModels = clan.settings.mapKeys { it.key.key }
            val homeModels = clan.homes.mapValues { (_, loc) ->
                ClanHomeModel(
                    world = loc.world?.name ?: "world",
                    x = loc.x, y = loc.y, z = loc.z, yaw = loc.yaw, pitch = loc.pitch
                )
            }
            val impl = clan as? ClanImpl

            val dataModel = ClanDataModel(
                id = clan.id,
                name = clan.name,
                level = clan.level,
                mmr = clan.mmr,
                kills = clan.kills,
                deaths = clan.deaths,
                battleWins = clan.battleWins,
                battleLosses = clan.battleLosses,
                bankBalance = clan.bankBalance,
                points = clan.points,
                activityPointsDate = clan.activityPointsDate,
                activityPointsAwardedToday = clan.activityPointsAwardedToday,
                highlightColor = clan.highlightColor.name,
                highlightEnabled = clan.highlightEnabled,
                highlightType = clan.highlightType.name,
                members = memberModels,
                settings = settingModels,
                homes = homeModels,
                treasuryLogs = clan.treasuryLogs.map { TreasuryLogModel(it.type.name, it.playerName, it.amount, it.timestamp) },
                pointsLogs = clan.pointsLogs.map {
                    ClanPointsLogModel(it.type.name, it.source.name, it.amount, it.balanceAfter, it.timestamp, it.id, it.actor, it.target, it.reason, it.relatedTransactionId)
                },
                pointKillRecords = impl?.pointKillRecords.orEmpty().map {
                    ClanPointKillRecordModel(
                        killerUuid = it.killerUuid.toString(),
                        victimUuid = it.victimUuid.toString(),
                        sameIp = it.sameIp,
                        baseAmount = it.baseAmount,
                        grantedAmount = it.grantedAmount,
                        reasons = it.reasons.map(ClanPointsAntiFarmReason::name).toSet(),
                        timestamp = it.timestamp
                    )
                },
                rolePermissions = impl?.rolePermissions.orEmpty()
                    .mapKeys { it.key.name }
                    .mapValues { (_, values) -> values.associate { it.first.node to it.second } },
                userPermissions = impl?.userPermissions.orEmpty()
                    .mapKeys { it.key.toString() }
                    .mapValues { (_, values) -> values.associate { it.first.node to it.second } },
                questProgress = clan.questProgress.mapValues { (_, value) ->
                    ClanQuestProgressModel(value.progress, value.completed, value.completedAt, value.completionCount, value.cycleKey)
                }
            )

            val jsonStr = json.encodeToString(dataModel)
            val sql = """
                    REPLACE INTO clans(id, name, level, mmr, kills, deaths, bank, points, highlight, highlight_mode, data)
                    VALUES(?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?);
            """.trimIndent()

            getConnection().prepareStatement(sql).use { pstmt ->
                pstmt.setString(1, clan.id)
                pstmt.setString(2, clan.name)
                pstmt.setInt(3, clan.level)
                pstmt.setInt(4, clan.mmr)
                pstmt.setInt(5, clan.kills)
                pstmt.setInt(6, clan.deaths)
                pstmt.setDouble(7, clan.bankBalance)
                pstmt.setLong(8, clan.points)
                pstmt.setString(9, clan.highlightColor.name)
                pstmt.setString(10, if (clan.highlightEnabled) "ON" else "OFF")
                pstmt.setString(11, jsonStr)
                pstmt.executeUpdate()
            }
            true
        }.onFailure { ex ->
            Log.error("SQLite: Failed to save clan ${clan.name}", ex)
        }.getOrDefault(false)
    }

    override fun loadAllClans(): List<Clan> {
        val loaded = mutableListOf<Clan>()
        runCatching {
            getConnection().createStatement().use { stmt ->
                val rs = stmt.executeQuery("SELECT data FROM clans")
                while (rs.next()) {
                    val jsonStr = rs.getString("data")
                    val model = json.decodeFromString<ClanDataModel>(jsonStr)

                    val members = model.members.mapNotNull { m ->
                        val uuid = runCatching { UUID.fromString(m.uuid) }.getOrNull() ?: return@mapNotNull null
                        val role = runCatching { ClanRole.valueOf(m.role) }.getOrDefault(ClanRole.MEMBER)
                        ClanUser(
                            uuid = uuid,
                            playerName = m.name,
                            kills = m.kills,
                            deaths = m.deaths,
                            playtimeSeconds = m.playtimeSeconds,
                            points = m.points,
                            initialCombatHistory = m.combatDays.mapValues { (_, stats) ->
                                ClanDailyCombatStats(stats.kills, stats.deaths)
                            }
                        ) to role
                    }.toSet()

                    val clan = ClanImpl(
                        id = model.id,
                        name = model.name,
                        initialUsers = members
                    ).apply {
                        level = model.level
                        mmr = model.mmr
                        kills = model.kills
                        deaths = model.deaths
                        battleWins = model.battleWins
                        battleLosses = model.battleLosses
                        bankBalance = model.bankBalance
                        points = model.points
                        activityPointsDate = model.activityPointsDate
                        activityPointsAwardedToday = model.activityPointsAwardedToday
                        highlightColor = ClanHighlightColor.fromKey(model.highlightColor) ?: ClanHighlightColor.AQUA
                        highlightEnabled = model.highlightEnabled ?: (model.highlightMode != null && !model.highlightMode.equals("OFF", true))
                        highlightType = ClanHighlightType.fromKey(model.highlightType) ?: ClanHighlightType.ARMOR
                        model.treasuryLogs.forEach { entry ->
                            runCatching { addTreasuryLog(TreasuryTransaction(TreasuryTransactionType.valueOf(entry.type), entry.playerName, entry.amount, entry.timestamp)) }
                        }
                        restorePointsLogs(model.pointsLogs.mapNotNull(::decodePointsLog))
                        restorePointKillRecords(model.pointKillRecords.mapNotNull(::decodePointKillRecord))
                        restorePermissionOverrides(this, model.rolePermissions, model.userPermissions)
                        model.questProgress.forEach { (questId, value) ->
                            setQuestProgress(questId, ua.inventorytype.pnclans.api.clan.ClanQuestProgress(value.progress, value.completed, value.completedAt, value.completionCount, value.cycleKey))
                        }
                    }

                    model.settings.forEach { (key, valBool) ->
                        ClanSetting.fromKey(key)?.let { setting ->
                            clan.setSetting(setting, valBool)
                        }
                    }

                    model.homes.forEach { (name, h) ->
                        val world = Bukkit.getWorld(h.world) ?: Bukkit.getWorlds().firstOrNull()
                        if (world != null) {
                            clan.setHome(name, Location(world, h.x, h.y, h.z, h.yaw, h.pitch))
                        }
                    }

                    loaded.add(clan)
                }
            }
        }.onFailure { ex ->
            Log.error("SQLite: Failed to load clans", ex)
        }
        return loaded
    }

    override fun deleteClan(clan: Clan): Boolean {
        return runCatching {
            val conn = getConnection()
            conn.prepareStatement("DELETE FROM chests WHERE clan_id = ?").use { pstmt ->
                pstmt.setString(1, clan.id)
                pstmt.executeUpdate()
            }
            conn.prepareStatement("DELETE FROM clans WHERE id = ?").use { pstmt ->
                pstmt.setString(1, clan.id)
                pstmt.executeUpdate()
            }
        }.onFailure { error ->
            Log.error("[pnClans] Не удалось удалить клан «${clan.name}» из SQLite: ${error.message}")
        }.isSuccess
    }

    override fun saveChest(clanId: String, items: Array<ItemStack?>) {
        runCatching {
            val base64 = ClanItems.encode(items)
            val sql = "REPLACE INTO chests(clan_id, items) VALUES(?, ?);"
            getConnection().prepareStatement(sql).use { pstmt ->
                pstmt.setString(1, clanId)
                pstmt.setString(2, base64)
                pstmt.executeUpdate()
            }
        }.onFailure { ex ->
            Log.error("SQLite: Failed to save chest for $clanId", ex)
        }
    }

    override fun loadChest(clanId: String): Array<ItemStack?> {
        return runCatching {
            getConnection().prepareStatement("SELECT items FROM chests WHERE clan_id = ?").use { pstmt ->
                pstmt.setString(1, clanId)
                val rs = pstmt.executeQuery()
                if (rs.next()) {
                    val base64 = rs.getString("items")
                    return@runCatching ClanItems.decode(base64)
                }
            }
            arrayOfNulls<ItemStack>(54)
        }.getOrDefault(arrayOfNulls(54))
    }
}
