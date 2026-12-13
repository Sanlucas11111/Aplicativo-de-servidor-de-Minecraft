package com.minehost.bedrock.core.server

import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File

@Serializable
data class BanRecord(
    val name: String,
    val reason: String = ""
)

data class PlayerAdminLists(
    val ops: List<String> = emptyList(),
    val whitelist: List<String> = emptyList(),
    val bans: List<BanRecord> = emptyList()
)

class PlayerAdminManager(private val layout: ServerStorageLayout) {
    private val json = Json { prettyPrint = true; ignoreUnknownKeys = true }

    fun loadAll(): PlayerAdminLists {
        layout.ensureDirectories()
        val ops = readStringList(File(layout.configDir, "ops.json"))
        val wl = readStringList(File(layout.configDir, "whitelist.json"))
        val bans = readBansList(File(layout.configDir, "bans.json"))
        return PlayerAdminLists(ops = ops, whitelist = wl, bans = bans)
    }

    fun addOp(name: String): PlayerAdminLists {
        val cur = loadAll()
        val next = (cur.ops + name.trim().lowercase()).filter { it.isNotBlank() }.distinct()
        File(layout.configDir, "ops.json").writeText(json.encodeToString(next))
        return cur.copy(ops = next)
    }

    fun removeOp(name: String): PlayerAdminLists {
        val cur = loadAll()
        val next = cur.ops.filterNot { it.equals(name.trim(), ignoreCase = true) }
        File(layout.configDir, "ops.json").writeText(json.encodeToString(next))
        return cur.copy(ops = next)
    }

    fun addWhitelist(name: String): PlayerAdminLists {
        val cur = loadAll()
        val next = (cur.whitelist + name.trim().lowercase()).filter { it.isNotBlank() }.distinct()
        File(layout.configDir, "whitelist.json").writeText(json.encodeToString(next))
        return cur.copy(whitelist = next)
    }

    fun removeWhitelist(name: String): PlayerAdminLists {
        val cur = loadAll()
        val next = cur.whitelist.filterNot { it.equals(name.trim(), ignoreCase = true) }
        File(layout.configDir, "whitelist.json").writeText(json.encodeToString(next))
        return cur.copy(whitelist = next)
    }

    fun ban(name: String, reason: String): PlayerAdminLists {
        val cur = loadAll()
        val clean = name.trim()
        if (clean.isBlank()) return cur
        val next = cur.bans.filterNot { it.name.equals(clean, ignoreCase = true) } +
            BanRecord(clean, reason.ifBlank { "Banido pelo administrador." })
        File(layout.configDir, "bans.json").writeText(json.encodeToString(next))
        return cur.copy(bans = next)
    }

    fun pardon(name: String): PlayerAdminLists {
        val cur = loadAll()
        val next = cur.bans.filterNot { it.name.equals(name.trim(), ignoreCase = true) }
        File(layout.configDir, "bans.json").writeText(json.encodeToString(next))
        return cur.copy(bans = next)
    }

    private fun readStringList(file: File): List<String> {
        if (!file.exists()) return emptyList()
        return runCatching { json.decodeFromString<List<String>>(file.readText()) }.getOrDefault(emptyList())
    }

    private fun readBansList(file: File): List<BanRecord> {
        if (!file.exists()) return emptyList()
        return runCatching { json.decodeFromString<List<BanRecord>>(file.readText()) }.getOrDefault(emptyList())
    }
}
