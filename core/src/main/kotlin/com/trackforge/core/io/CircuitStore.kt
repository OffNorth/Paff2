package com.trackforge.core.io

import com.trackforge.core.model.Circuit
import kotlinx.serialization.json.Json
import java.io.File

/** Local library: one JSON file per circuit, atomic writes. Works fully offline. */
class CircuitStore(private val dir: File) {
    private val json = Json { prettyPrint = false; encodeDefaults = true; ignoreUnknownKeys = true }

    init { dir.mkdirs() }

    private fun file(id: String) = File(dir, "${id.filter { it.isLetterOrDigit() || it == '-' }}.json")

    fun save(c: Circuit) {
        val tmp = File(dir, "${c.id}.tmp")
        tmp.writeText(json.encodeToString(Circuit.serializer(), c))
        if (!tmp.renameTo(file(c.id))) { file(c.id).writeText(tmp.readText()); tmp.delete() }
    }

    fun load(id: String): Circuit? = file(id).takeIf { it.exists() }?.let { runCatching { json.decodeFromString(Circuit.serializer(), it.readText()) }.getOrNull() }

    fun list(): List<Circuit> = (dir.listFiles { f -> f.extension == "json" } ?: emptyArray())
        .mapNotNull { f -> runCatching { json.decodeFromString(Circuit.serializer(), f.readText()) }.getOrNull() }
        .sortedByDescending { it.updatedAt }

    fun delete(id: String) = file(id).delete()

    fun rename(id: String, name: String) = load(id)?.let { save(it.copy(name = name, updatedAt = System.currentTimeMillis())) }

    fun duplicate(id: String): Circuit? = load(id)?.let {
        val now = System.currentTimeMillis()
        it.copy(id = java.util.UUID.randomUUID().toString(), name = it.name + " (copie)", createdAt = now, updatedAt = now).also(::save)
    }
}
