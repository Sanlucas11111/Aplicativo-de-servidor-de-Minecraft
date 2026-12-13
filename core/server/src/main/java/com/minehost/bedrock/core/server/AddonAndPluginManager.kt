package com.minehost.bedrock.core.server

import com.minehost.bedrock.core.common.SafeZipUtils
import com.minehost.bedrock.core.model.AddonPackInfo
import com.minehost.bedrock.core.model.NativePluginsConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.File
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

@Serializable
data class OnlineAddonHit(
    val source: String, // "Modrinth" | "CurseForge"
    val id: String,
    val title: String,
    val summary: String,
    val author: String,
    val downloads: Long,
    val iconUrl: String? = null
)

@Serializable
private data class EnginePluginsWire(
    val friends_essentials: Boolean = true,
    val starter_kit: Boolean = true,
    val spawn_protection: Boolean = false,
    val spawn_protect_radius: Int = 12,
    val auto_broadcaster: Boolean = false,
    val broadcast_messages: List<String> = emptyList(),
    val welcome_motd: Boolean = true,
    val welcome_message: String = ""
)

object AddonManifestParser {
    private val json = Json { ignoreUnknownKeys = true }

    fun parseManifest(rawJson: String, folderName: String, enabled: Boolean, sizeBytes: Long): AddonPackInfo? {
        return runCatching {
            val root = json.parseToJsonElement(rawJson).jsonObject
            val header = root["header"]?.jsonObject ?: return null
            val name = header["name"]?.jsonPrimitive?.contentOrNull ?: folderName
            val desc = header["description"]?.jsonPrimitive?.contentOrNull ?: ""
            val uuid = header["uuid"]?.jsonPrimitive?.contentOrNull ?: folderName
            val verArr = header["version"] as? JsonArray
            val ver = verArr?.mapNotNull { it.jsonPrimitive.intOrNull }?.joinToString(".") ?: "1.0.0"
            val modules = root["modules"]?.jsonArray
            val type = modules?.firstOrNull()?.jsonObject?.get("type")?.jsonPrimitive?.contentOrNull ?: "resources"
            val deps = root["dependencies"]?.jsonArray?.mapNotNull { dep ->
                dep.jsonObject["uuid"]?.jsonPrimitive?.contentOrNull
            }.orEmpty()
            AddonPackInfo(
                id = uuid,
                name = name,
                description = desc,
                version = ver,
                type = type,
                folderName = folderName,
                enabled = enabled,
                dependencies = deps,
                sizeBytes = sizeBytes
            )
        }.getOrNull()
    }
}

class AddonAndPluginManager(private val layout: ServerStorageLayout) {
    private val json = Json { prettyPrint = true; ignoreUnknownKeys = true }

    fun writeNativePluginsConfig(cfg: NativePluginsConfig) {
        layout.ensureDirectories()
        val wire = EnginePluginsWire(
            friends_essentials = cfg.friendsEssentials,
            starter_kit = cfg.starterKit,
            spawn_protection = cfg.spawnProtection,
            spawn_protect_radius = cfg.spawnProtectRadius,
            auto_broadcaster = cfg.autoBroadcaster,
            broadcast_messages = cfg.broadcastMessages,
            welcome_motd = cfg.welcomeMotd,
            welcome_message = cfg.welcomeMessage
        )
        File(layout.pluginsDir, "plugins.json").writeText(json.encodeToString(wire))
    }

    fun listInstalledAddons(): List<AddonPackInfo> {
        layout.ensureDirectories()
        val out = mutableListOf<AddonPackInfo>()
        scanAddonDir(layout.resourcePacksDir, "resources", out)
        scanAddonDir(layout.behaviorPacksDir, "data", out)
        return out.sortedBy { it.name.lowercase() }
    }

    private fun scanAddonDir(base: File, defaultType: String, out: MutableList<AddonPackInfo>) {
        base.listFiles()?.forEach { entry ->
            if (!entry.isDirectory) return@forEach
            val disabled = entry.name.endsWith(".disabled")
            val manifest = File(entry, "manifest.json")
            if (!manifest.exists()) return@forEach
            val size = entry.walkTopDown().filter { it.isFile }.sumOf { it.length() }
            val parsed = AddonManifestParser.parseManifest(
                manifest.readText(),
                folderName = entry.name,
                enabled = !disabled,
                sizeBytes = size
            )
            if (parsed != null) {
                out += if (parsed.type.isBlank()) parsed.copy(type = defaultType) else parsed
            }
        }
    }

    fun importPack(fileName: String, input: InputStream): List<AddonPackInfo> {
        layout.ensureDirectories()
        val staging = File(layout.addonsDir, ".import_${System.currentTimeMillis()}")
        val installed = mutableListOf<AddonPackInfo>()
        try {
            SafeZipUtils.unzipSafely(input, staging)
            val manifestFiles = staging.walkTopDown().filter { it.isFile && it.name == "manifest.json" }.toList()
            if (manifestFiles.isEmpty()) {
                throw IllegalArgumentException("Nenhum manifest.json Bedrock válido encontrado em $fileName")
            }
            for (mf in manifestFiles) {
                val packRoot = mf.parentFile ?: continue
                val size = packRoot.walkTopDown().filter { it.isFile }.sumOf { it.length() }
                val info = AddonManifestParser.parseManifest(mf.readText(), packRoot.name, enabled = true, sizeBytes = size)
                    ?: continue
                val destBase = if (info.type == "data") layout.behaviorPacksDir else layout.resourcePacksDir
                val cleanFolder = info.name.lowercase().replace(Regex("[^a-z0-9_-]"), "_").ifBlank { "pack" }
                val destDir = File(destBase, cleanFolder)
                if (destDir.exists()) destDir.deleteRecursively()
                packRoot.copyRecursively(destDir, overwrite = true)
                installed += info.copy(folderName = cleanFolder)
            }
            return installed
        } finally {
            staging.deleteRecursively()
        }
    }

    fun toggleAddon(addon: AddonPackInfo): Boolean {
        val base = if (addon.type == "data") layout.behaviorPacksDir else layout.resourcePacksDir
        val current = File(base, addon.folderName)
        if (!current.exists()) return false
        val nextName = if (addon.enabled) {
            "${addon.folderName.removeSuffix(".disabled")}.disabled"
        } else {
            addon.folderName.removeSuffix(".disabled")
        }
        return current.renameTo(File(base, nextName))
    }

    fun deleteAddon(addon: AddonPackInfo): Boolean {
        val base = if (addon.type == "data") layout.behaviorPacksDir else layout.resourcePacksDir
        return File(base, addon.folderName).deleteRecursively()
    }
}

class OnlineAddonCatalogClient {
    private val json = Json { ignoreUnknownKeys = true }

    suspend fun searchModrinthResourcePacks(query: String): List<OnlineAddonHit> = withContext(Dispatchers.IO) {
        val q = URLEncoder.encode(query.trim(), "UTF-8")
        val facets = URLEncoder.encode("[[\"project_type:resourcepack\"]]", "UTF-8")
        val url = "https://api.modrinth.com/v2/search?query=$q&facets=$facets&limit=20"
        val body = httpGet(url)
        val root = json.parseToJsonElement(body).jsonObject
        val hits = root["hits"]?.jsonArray ?: return@withContext emptyList()
        hits.mapNotNull { el ->
            val obj = el.jsonObject
            OnlineAddonHit(
                source = "Modrinth",
                id = obj["project_id"]?.jsonPrimitive?.contentOrNull ?: return@mapNotNull null,
                title = obj["title"]?.jsonPrimitive?.contentOrNull ?: "",
                summary = obj["description"]?.jsonPrimitive?.contentOrNull ?: "",
                author = obj["author"]?.jsonPrimitive?.contentOrNull ?: "",
                downloads = obj["downloads"]?.jsonPrimitive?.contentOrNull?.toLongOrNull() ?: 0L,
                iconUrl = obj["icon_url"]?.jsonPrimitive?.contentOrNull
            )
        }
    }

    suspend fun resolveAndDownloadModrinth(projectId: String, manager: AddonAndPluginManager): List<AddonPackInfo> =
        withContext(Dispatchers.IO) {
            val body = httpGet("https://api.modrinth.com/v2/project/$projectId/version")
            val versions = json.parseToJsonElement(body).jsonArray
            val first = versions.firstOrNull()?.jsonObject ?: error("Nenhuma versão disponível neste pacote")
            val files = first["files"]?.jsonArray ?: error("Nenhum arquivo disponível")
            val fileObj = files.firstOrNull()?.jsonObject ?: error("Arquivo ausente")
            val dlUrl = fileObj["url"]?.jsonPrimitive?.contentOrNull ?: error("URL ausente")
            val filename = fileObj["filename"]?.jsonPrimitive?.contentOrNull ?: "pack.zip"
            val conn = (URL(dlUrl).openConnection() as HttpURLConnection).apply {
                connectTimeout = 10_000
                readTimeout = 25_000
                setRequestProperty("User-Agent", "MineHost-Bedrock-Android/1.0")
            }
            conn.inputStream.use { inp -> manager.importPack(filename, inp) }
        }

    suspend fun searchCurseForgeBedrock(query: String, apiKey: String): List<OnlineAddonHit> =
        withContext(Dispatchers.IO) {
            if (apiKey.isBlank()) error("Configure sua CurseForge API Key para pesquisar no CurseForge.")
            val q = URLEncoder.encode(query.trim(), "UTF-8")
            val url = "https://api.curseforge.com/v1/mods/search?gameId=78022&searchFilter=$q&pageSize=20"
            val body = httpGet(url, mapOf("x-api-key" to apiKey.trim()))
            val data = json.parseToJsonElement(body).jsonObject["data"]?.jsonArray ?: return@withContext emptyList()
            data.mapNotNull { el ->
                val obj = el.jsonObject
                val id = obj["id"]?.jsonPrimitive?.contentOrNull ?: return@mapNotNull null
                val authors = (obj["authors"] as? JsonArray)?.firstOrNull()?.jsonObject?.get("name")?.jsonPrimitive?.contentOrNull ?: ""
                OnlineAddonHit(
                    source = "CurseForge",
                    id = id,
                    title = obj["name"]?.jsonPrimitive?.contentOrNull ?: id,
                    summary = obj["summary"]?.jsonPrimitive?.contentOrNull ?: "",
                    author = authors,
                    downloads = obj["downloadCount"]?.jsonPrimitive?.contentOrNull?.toLongOrNull() ?: 0L
                )
            }
        }

    private fun httpGet(url: String, headers: Map<String, String> = emptyMap()): String {
        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = 10_000
            readTimeout = 15_000
            setRequestProperty("User-Agent", "MineHost-Bedrock-Android/1.0")
            headers.forEach { (k, v) -> setRequestProperty(k, v) }
        }
        val code = conn.responseCode
        val stream = if (code in 200..299) conn.inputStream else conn.errorStream
        val text = stream?.bufferedReader()?.use { it.readText() }.orEmpty()
        if (code !in 200..299) {
            throw IllegalStateException("HTTP $code ao consultar catálogo: $text")
        }
        return text
    }
}
