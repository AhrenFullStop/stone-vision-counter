package com.ahrenfullstop.stonevisioncounter.data

import android.content.Context
import android.graphics.Bitmap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream

data class CountEntry(
    val id: Long,
    val timestampMillis: Long,
    val count: Int,
    val label: String,
    val thumbnailFile: String,
)

/**
 * Local-only history of confirmed counts: a JSON index plus one JPEG
 * thumbnail per entry, both in app-private storage. No network, no
 * permissions beyond the camera the rest of the app already needs.
 */
class CountHistoryStore(context: Context) {
    private val dir = File(context.filesDir, "history").apply { mkdirs() }
    private val indexFile = File(dir, "index.json")

    suspend fun list(): List<CountEntry> = withContext(Dispatchers.IO) {
        readIndex().sortedByDescending { it.timestampMillis }
    }

    suspend fun add(count: Int, label: String, thumbnail: Bitmap): CountEntry =
        withContext(Dispatchers.IO) {
            val id = System.currentTimeMillis()
            val thumbFile = "thumb_$id.jpg"
            FileOutputStream(File(dir, thumbFile)).use { out ->
                thumbnail.compress(Bitmap.CompressFormat.JPEG, 85, out)
            }
            val entry = CountEntry(id, id, count, label, thumbFile)
            val entries = readIndex().toMutableList()
            entries.add(entry)
            writeIndex(entries)
            entry
        }

    suspend fun delete(entry: CountEntry) = withContext(Dispatchers.IO) {
        File(dir, entry.thumbnailFile).delete()
        val entries = readIndex().filterNot { it.id == entry.id }
        writeIndex(entries)
    }

    fun thumbnailFile(entry: CountEntry): File = File(dir, entry.thumbnailFile)

    private fun readIndex(): List<CountEntry> {
        if (!indexFile.exists()) return emptyList()
        val text = indexFile.readText()
        if (text.isBlank()) return emptyList()
        val arr = JSONArray(text)
        return (0 until arr.length()).map { i ->
            val o = arr.getJSONObject(i)
            CountEntry(
                id = o.getLong("id"),
                timestampMillis = o.getLong("timestampMillis"),
                count = o.getInt("count"),
                label = o.optString("label", ""),
                thumbnailFile = o.getString("thumbnailFile"),
            )
        }
    }

    private fun writeIndex(entries: List<CountEntry>) {
        val arr = JSONArray()
        for (e in entries) {
            arr.put(
                JSONObject()
                    .put("id", e.id)
                    .put("timestampMillis", e.timestampMillis)
                    .put("count", e.count)
                    .put("label", e.label)
                    .put("thumbnailFile", e.thumbnailFile)
            )
        }
        indexFile.writeText(arr.toString())
    }
}
