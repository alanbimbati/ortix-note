package com.omgodse.notally.room

import androidx.room.TypeConverter
import org.json.JSONArray
import org.json.JSONObject

object Converters {

    @TypeConverter
    fun labelsToJson(labels: List<String>) = JSONArray(labels).toString()

    @TypeConverter
    fun jsonToLabels(json: String) = JSONArray(json).let { array -> List(array.length()) { array.getString(it) } }


    @TypeConverter
    fun jsonToItems(json: String): List<ListItem> {
        val array = JSONArray(json)
        return List(array.length()) { index ->
            val jsonObject = array.getJSONObject(index)
            ListItem(jsonObject.getString("body"), jsonObject.getBoolean("checked"))
        }
    }

    @TypeConverter
    fun itemsToJson(list: List<ListItem>): String {
        val objects = list.map { item -> JSONObject().put("body", item.body).put("checked", item.checked) }
        return JSONArray(objects).toString()
    }
}
