package com.lurixs.pickme

import android.content.ContentValues
import android.content.Context
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import org.json.JSONArray
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import kotlin.random.Random

data class PostItem(
    val id: Long,
    val fileUrl: String,
    val sampleUrl: String,
    val tags: List<String>,
    val owner: String,
    var isLiked: Boolean = false
)

class FeedRepository(private val context: Context) {

    val seenPostIds = mutableSetOf<Long>()

    private val genericTags = setOf(
        "highres", "absurdres", "solo", "1girl", "1boy", "2girls", "female", "male",
        "looking_at_viewer", "simple_background", "white_background", "monochrome",
        "comic", "english_text", "translated", "tagme", "animated", "sound",
        "blush", "open_mouth", "long_hair", "short_hair", "breasts", "large_breasts",
        "nude", "completely_nude", "nipples", "pussy", "ass", "thighs", "navel"
    )

    fun getPrefs() = context.getSharedPreferences("pickme_prefs", Context.MODE_PRIVATE)

    fun loadSeenHistory() {
        val raw = getPrefs().getString("seen_ids", "") ?: ""
        if (raw.isNotEmpty()) {
            raw.split(",").mapNotNull { it.toLongOrNull() }.forEach { seenPostIds.add(it) }
        }
    }

    fun saveSeenHistory() {
        val recent = seenPostIds.toList().takeLast(1500).joinToString(",")
        getPrefs().edit().putString("seen_ids", recent).apply()
    }

    fun updateTagWeights(tags: List<String>, delta: Int) {
        val prefs = getPrefs()
        val editor = prefs.edit()
        val meaningfulTags = tags.filter { it.length > 2 && it !in genericTags }
        val targetTags = if (meaningfulTags.size > 12) meaningfulTags.shuffled().take(12) else meaningfulTags

        for (tag in targetTags) {
            val key = "tag_score_$tag"
            val current = prefs.getInt(key, 0)
            val updated = (current + delta).coerceIn(-10, 40)
            if (updated == 0) editor.remove(key) else editor.putInt(key, updated)
        }
        editor.apply()
    }

    private fun pickDiverseRecommendedTags(count: Int): List<String> {
        val positiveTags = mutableListOf<Pair<String, Int>>()
        for ((key, value) in getPrefs().all) {
            if (key.startsWith("tag_score_") && value is Int && value > 0) {
                positiveTags.add(key.removePrefix("tag_score_") to value)
            }
        }
        if (positiveTags.isEmpty()) return emptyList()

        val selected = mutableListOf<String>()
        val pool = positiveTags.toMutableList()

        repeat(count.coerceAtMost(pool.size)) {
            val totalWeight = pool.sumOf { it.second }
            if (totalWeight <= 0) return@repeat
            var point = Random.nextInt(totalWeight)
            val chosenIndex = pool.indexOfFirst { (_, weight) ->
                point -= weight
                point < 0
            }.coerceAtLeast(0)

            selected.add(pool[chosenIndex].first)
            pool.removeAt(chosenIndex)
        }
        return selected
    }

    private fun getDislikedTags(limit: Int = 5): List<String> {
        return getPrefs().all
            .filter { it.key.startsWith("tag_score_") && (it.value as? Int ?: 0) <= -4 }
            .entries
            .sortedBy { it.value as Int }
            .take(limit)
            .map { "-${it.key.removePrefix("tag_score_")}" }
    }

    fun loadPosts(
        userId: String,
        apiKey: String,
        searchQuery: String,
        existingIds: Set<Long>
    ): List<PostItem> {
        val mixedBatch = mutableListOf<PostItem>()

        if (searchQuery.isNotEmpty()) {
            runCatching {
                fetchBatch(userId, apiKey, searchQuery, emptyList(), existingIds, maxTake = 15, ignoreSeen = true)
            }.onSuccess { mixedBatch.addAll(it) }
        } else {
            val recommendedTags = pickDiverseRecommendedTags(3)
            val negativeTags = getDislikedTags(5)

            for (tag in recommendedTags) {
                runCatching {
                    fetchBatch(userId, apiKey, tag, negativeTags, existingIds, maxTake = 4, ignoreSeen = false)
                }.onSuccess { mixedBatch.addAll(it) }
            }

            val discoveryCount = if (recommendedTags.isEmpty()) 15 else 6
            runCatching {
                fetchBatch(userId, apiKey, null, negativeTags, existingIds, maxTake = discoveryCount, ignoreSeen = false)
            }.onSuccess { mixedBatch.addAll(it) }
        }

        return mixedBatch.distinctBy { it.id }.shuffled()
    }

    private fun fetchBatch(
        userId: String,
        apiKey: String,
        targetTag: String?,
        negativeTags: List<String>,
        existingIds: Set<Long>,
        maxTake: Int,
        ignoreSeen: Boolean
    ): List<PostItem> {
        val allTags = mutableListOf<String>()
        if (!targetTag.isNullOrBlank()) allTags.add(targetTag)
        allTags.addAll(negativeTags)

        val encodedTags = URLEncoder.encode(allTags.joinToString(" "), "UTF-8")
        val pid = if (ignoreSeen) Random.nextInt(0, 15) else if (targetTag != null) Random.nextInt(0, 25) else Random.nextInt(0, 60)

        val urlString = "https://api.rule34.xxx/index.php?page=dapi&s=post&q=index&json=1&limit=25&pid=$pid&user_id=$userId&api_key=$apiKey&tags=$encodedTags"
        val connection = (URL(urlString).openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            setRequestProperty("User-Agent", "PickMeAndroidApp/1.0")
            connectTimeout = 10000
            readTimeout = 10000
        }

        val responseText = connection.inputStream.bufferedReader().use { it.readText() }
        if (!responseText.trim().startsWith("[")) return emptyList()

        val jsonArray = JSONArray(responseText)
        val candidates = mutableListOf<PostItem>()

        for (i in 0 until jsonArray.length()) {
            val obj = jsonArray.getJSONObject(i)
            val id = obj.optLong("id")
            val fileUrl = obj.optString("file_url")
            val sampleUrl = obj.optString("sample_url").ifEmpty { fileUrl }
            val tagsRaw = obj.optString("tags")
            val owner = obj.optString("owner", "unknown")

            val lower = fileUrl.lowercase()
            val isImage = lower.endsWith(".jpg") || lower.endsWith(".jpeg") || lower.endsWith(".png") || lower.endsWith(".gif")
            val notSeen = ignoreSeen || (id !in seenPostIds)

            if (isImage && id !in existingIds && notSeen) {
                candidates.add(
                    PostItem(
                        id = id,
                        fileUrl = fileUrl,
                        sampleUrl = sampleUrl,
                        tags = tagsRaw.split(" ").filter { it.isNotBlank() },
                        owner = owner
                    )
                )
            }
        }

        candidates.shuffle()

        val ownerCounter = mutableMapOf<String, Int>()
        val diverseResult = mutableListOf<PostItem>()

        for (item in candidates) {
            val count = ownerCounter.getOrDefault(item.owner, 0)
            if (count < 2 || ignoreSeen) {
                diverseResult.add(item)
                ownerCounter[item.owner] = count + 1
                if (diverseResult.size >= maxTake) break
            }
        }
        return diverseResult
    }

    fun saveImageToGallery(post: PostItem) {
        val url = URL(post.fileUrl)
        val connection = url.openConnection() as HttpURLConnection
        connection.setRequestProperty("User-Agent", "PickMeAndroidApp/1.0")
        val inputStream = connection.inputStream

        val ext = post.fileUrl.substringAfterLast('.', "jpg").lowercase()
        val mimeType = when (ext) {
            "png" -> "image/png"
            "gif" -> "image/gif"
            else -> "image/jpeg"
        }

        val values = ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, "PickMe_${post.id}.$ext")
            put(MediaStore.Images.Media.MIME_TYPE, mimeType)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                put(MediaStore.Images.Media.RELATIVE_PATH, Environment.DIRECTORY_PICTURES + "/PickMe")
                put(MediaStore.Images.Media.IS_PENDING, 1)
            }
        }

        val uri = context.contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
            ?: throw Exception("Не удалось создать файл")

        context.contentResolver.openOutputStream(uri)?.use { out ->
            inputStream.copyTo(out)
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            values.clear()
            values.put(MediaStore.Images.Media.IS_PENDING, 0)
            context.contentResolver.update(uri, values, null, null)
        }
    }
}
