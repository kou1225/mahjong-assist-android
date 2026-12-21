package com.mahjongassist.data

import android.content.Context
import com.mahjongassist.vision.ScanRegion
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.UUID

data class GameProfile(
    val id: String,
    val name: String,
    val templatesDir: File,
    val scanRegionFile: File,
)

/**
 * 麻雀ゲームごとに牌画像・鳴きボタン・読み取り範囲を分けて保存する管理クラス。
 */
class GameProfileStore(context: Context) {
    private val dataRoot = File(context.filesDir, "data").apply { mkdirs() }
    private val configFile = File(dataRoot, "games.json")
    private val defaultTemplatesDir = File(dataRoot, "templates").apply { mkdirs() }
    private val defaultRegionFile = File(dataRoot, "scan_region.json")

    companion object {
        const val DEFAULT_PROFILE_ID = "default"
        const val DEFAULT_PROFILE_NAME = "デフォルト"
    }

    private data class RawEntry(val id: String, val name: String)

    private fun loadState(): Pair<String, MutableList<RawEntry>> {
        if (!configFile.isFile) {
            val initial = mutableListOf(RawEntry(DEFAULT_PROFILE_ID, DEFAULT_PROFILE_NAME))
            saveState(DEFAULT_PROFILE_ID, initial)
            return DEFAULT_PROFILE_ID to initial
        }
        return try {
            val obj = JSONObject(configFile.readText(Charsets.UTF_8))
            val arr = obj.optJSONArray("profiles") ?: JSONArray()
            val list = mutableListOf<RawEntry>()
            for (i in 0 until arr.length()) {
                val p = arr.getJSONObject(i)
                val id = p.optString("id")
                val name = p.optString("name")
                if (id.isNotBlank() && name.isNotBlank()) list.add(RawEntry(id, name))
            }
            if (list.none { it.id == DEFAULT_PROFILE_ID }) {
                list.add(0, RawEntry(DEFAULT_PROFILE_ID, DEFAULT_PROFILE_NAME))
            }
            val currentId = obj.optString("current_id", DEFAULT_PROFILE_ID)
                .takeIf { id -> list.any { it.id == id } } ?: DEFAULT_PROFILE_ID
            currentId to list
        } catch (_: Exception) {
            val fallback = mutableListOf(RawEntry(DEFAULT_PROFILE_ID, DEFAULT_PROFILE_NAME))
            DEFAULT_PROFILE_ID to fallback
        }
    }

    private fun saveState(currentId: String, entries: List<RawEntry>) {
        val arr = JSONArray()
        for (e in entries) {
            arr.put(JSONObject().put("id", e.id).put("name", e.name))
        }
        val obj = JSONObject()
            .put("current_id", currentId)
            .put("profiles", arr)
        configFile.writeText(obj.toString(2), Charsets.UTF_8)
    }

    private fun toProfile(entry: RawEntry): GameProfile {
        return if (entry.id == DEFAULT_PROFILE_ID) {
            defaultTemplatesDir.mkdirs()
            GameProfile(entry.id, entry.name, defaultTemplatesDir, defaultRegionFile)
        } else {
            val dir = File(dataRoot, "games/${entry.id}")
            val tpl = File(dir, "templates").apply { mkdirs() }
            GameProfile(entry.id, entry.name, tpl, File(dir, "scan_region.json"))
        }
    }

    fun listProfiles(): List<GameProfile> = loadState().second.map(::toProfile)

    fun getCurrent(): GameProfile {
        val (curId, list) = loadState()
        val entry = list.firstOrNull { it.id == curId } ?: list.first()
        return toProfile(entry)
    }

    fun selectProfile(id: String): GameProfile {
        val (_, list) = loadState()
        val entry = list.firstOrNull { it.id == id } ?: error("指定したゲームが見つかりません。")
        saveState(entry.id, list)
        return toProfile(entry)
    }

    fun addProfile(rawName: String): GameProfile {
        val name = rawName.trim()
        require(name.isNotEmpty()) { "ゲーム名を入力してください。" }
        val (_, list) = loadState()
        require(list.none { it.name == name }) { "同じ名前のゲームがすでにあります。" }
        val id = UUID.randomUUID().toString().replace("-", "").take(12)
        val entry = RawEntry(id, name)
        list.add(entry)
        saveState(id, list)
        return toProfile(entry)
    }

    fun renameProfile(id: String, rawNewName: String): GameProfile {
        val newName = rawNewName.trim()
        require(newName.isNotEmpty()) { "ゲーム名を入力してください。" }
        val (curId, list) = loadState()
        val idx = list.indexOfFirst { it.id == id }
        require(idx >= 0) { "ゲームが見つかりません。" }
        require(list.none { it.id != id && it.name == newName }) { "同じ名前のゲームがすでにあります。" }
        val updated = RawEntry(id, newName)
        list[idx] = updated
        saveState(curId, list)
        return toProfile(updated)
    }

    fun deleteProfile(id: String): GameProfile {
        require(id != DEFAULT_PROFILE_ID) { "最初の枠は削除できません。" }
        val (curId, list) = loadState()
        val removed = list.removeAll { it.id == id }
        require(removed) { "ゲームが見つかりません。" }
        File(dataRoot, "games/$id").deleteRecursively()
        val nextId = if (curId == id) DEFAULT_PROFILE_ID else curId
        saveState(nextId, list)
        return getCurrent()
    }

    fun loadScanRegion(file: File): ScanRegion? {
        if (!file.isFile) return null
        return try {
            val obj = JSONObject(file.readText(Charsets.UTF_8))
            val w = obj.getInt("width")
            val h = obj.getInt("height")
            if (w <= 0 || h <= 0) null else ScanRegion(obj.getInt("x"), obj.getInt("y"), w, h)
        } catch (_: Exception) {
            null
        }
    }

    fun saveScanRegion(file: File, region: ScanRegion?) {
        if (region == null) {
            if (file.exists()) file.delete()
            return
        }
        file.parentFile?.mkdirs()
        val obj = JSONObject()
            .put("x", region.x)
            .put("y", region.y)
            .put("width", region.width)
            .put("height", region.height)
        file.writeText(obj.toString(2), Charsets.UTF_8)
    }
}
