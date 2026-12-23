package com.example

import android.content.Context
import com.example.database.Category
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

data class QuickAddFavorite(val id: String, val name: String, val categoryUuid: String)

object QuickAddFavorites {
    const val EXTRA_ID = "quick_add_favorite"
    private fun prefs(context: Context) = context.getSharedPreferences("quick_add_favorites", Context.MODE_PRIVATE)

    fun list(context: Context): List<QuickAddFavorite> {
        val data = runCatching { JSONArray(prefs(context).getString("items", "[]")) }.getOrElse { return emptyList() }
        return buildList {
            for (i in 0 until data.length()) {
                val row = data.optJSONObject(i) ?: continue
                val id = row.optString("id")
                val name = row.optString("name")
                val category = row.optString("category")
                if (id.isNotBlank() && name.isNotBlank() && category.isNotBlank()) add(QuickAddFavorite(id, name, category))
            }
        }
    }

    @Synchronized
    fun pin(context: Context, name: String, category: Category) {
        val current = list(context)
        val label = name.trim()
        if (label.isBlank() || category.syncUuid.isBlank()) return
        if (current.any { it.name.equals(label, true) && it.categoryUuid == category.syncUuid }) return
        save(context, listOf(QuickAddFavorite(UUID.randomUUID().toString(), label, category.syncUuid)) + current)
    }

    @Synchronized
    fun remove(context: Context, id: String) = save(context, list(context).filter { it.id != id })

    private fun save(context: Context, favorites: List<QuickAddFavorite>) {
        val data = JSONArray()
        for (item in favorites) {
            data.put(JSONObject().put("id", item.id).put("name", item.name).put("category", item.categoryUuid))
        }
        prefs(context).edit().putString("items", data.toString()).apply()
        QuickAddWidgetProvider.refreshAll(context)
    }
}
