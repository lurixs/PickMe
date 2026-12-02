package com.lurixs.pickme

import android.content.ContentValues
import android.content.Context
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.ConnectException
import java.net.HttpURLConnection
import java.net.NoRouteToHostException
import java.net.SocketTimeoutException
import java.net.URL
import java.net.URLEncoder
import java.net.UnknownHostException
import javax.net.ssl.SSLException
import kotlin.random.Random

class AuthException(message: String) : Exception(message)
class NetworkException(message: String, cause: Throwable? = null) : Exception(message, cause)
class ApiException(message: String) : Exception(message)

data class PostItem(
    val id: Long,
    val fileUrl: String,
    val sampleUrl: String,
    val tags: List<String>,
    val owner: String,
    var isLiked: Boolean = false,
    var isDisliked: Boolean = false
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

    fun applyDailyDecay() {
        val prefs = getPrefs()
        val now = System.currentTimeMillis()
        val lastDecay = prefs.getLong("last_decay_ts", 0L)
        val dayMs = 24L * 60L * 60L * 1000L

        if (lastDecay == 0L) {
            prefs.edit().putLong("last_decay_ts", now).apply()
            return
        }
        if (now - lastDecay < dayMs) return

        val editor = prefs.edit()
        for ((key, value) in prefs.all) {
            if ((key.startsWith("tag_score_") || key.startsWith("owner_score_")) && value is Int && value != 0) {
                var decayed = (value * 0.9f).toInt()
                if (decayed == value) {
                    decayed = if (value > 0) value - 1 else value + 1
                }
                if (decayed == 0) editor.remove(key) else editor.putInt(key, decayed)
            }
        }
        editor.putLong("last_decay_ts", now).apply()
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

    fun updateOwnerWeight(owner: String, delta: Int) {
        if (owner.isBlank() || owner == "unknown") return
        val prefs = getPrefs()
        val key = "owner_score_$owner"
        val current = prefs.getInt(key, 0)
        val updated = (current + delta).coerceIn(-10, 25)
        prefs.edit().apply {
            if (updated == 0) remove(key) else putInt(key, updated)
        }.apply()
    }

    fun recordSearchInterest(query: String) {
        val tokens = query.trim().split(Regex("\\s+")).filter { it.isNotBlank() }
        val positiveTags = mutableListOf<String>()
        val negativeTags = mutableListOf<String>()

        for (token in tokens) {
            if (token.contains(":")) continue
            if (token.startsWith("-")) {
                val clean = token.removePrefix("-").lowercase()
                if (clean.length > 2 && clean !in genericTags) negativeTags.add(clean)
            } else {
                val clean = token.lowercase()
                if (clean.length > 2 && clean !in genericTags) positiveTags.add(clean)
            }
        }

        if (positiveTags.isNotEmpty()) updateTagWeights(positiveTags, 4)
        if (negativeTags.isNotEmpty()) updateTagWeights(negativeTags, -3)
    }

    fun getSearchHistory(): List<String> {
        val raw = getPrefs().getString("recent_searches", "[]") ?: "[]"
        return runCatching {
            val arr = JSONArray(raw)
            (0 until arr.length()).map { arr.getString(it) }.filter { it.isNotBlank() }
        }.getOrDefault(emptyList())
    }

    fun addSearchHistory(query: String) {
        val clean = query.trim()
        if (clean.isEmpty()) return
        val updated = mutableListOf(clean)
        updated.addAll(getSearchHistory().filterNot { it.equals(clean, ignoreCase = true) })
        val arr = JSONArray(updated.take(8))
        getPrefs().edit().putString("recent_searches", arr.toString()).apply()
    }

    fun clearSearchHistory() {
        getPrefs().edit().remove("recent_searches").apply()
    }

    fun clearRecommendations() {
        val prefs = getPrefs()
        val editor = prefs.edit()
        for (key in prefs.all.keys) {
            if (key.startsWith("tag_score_") || key.startsWith("owner_score_")) {
                editor.remove(key)
            }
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

    fun verifyCredentials(userId: String, apiKey: String) {
        val encodedUser = URLEncoder.encode(userId, "UTF-8")
        val encodedKey = URLEncoder.encode(apiKey, "UTF-8")
        val urlString =
            "https://api.rule34.xxx/index.php?page=dapi&s=post&q=index&json=1&limit=1&user_id=$encodedUser&api_key=$encodedKey"
        executeApiRequest(urlString)
    }

    fun loadPosts(
        userId: String,
        apiKey: String,
        searchQuery: String,
        existingIds: Set<Long>
    ): List<PostItem> {
        val mixedBatch = mutableListOf<PostItem>()

        if (searchQuery.isNotEmpty()) {
            mixedBatch.addAll(
                fetchBatch(userId, apiKey, searchQuery, emptyList(), existingIds, maxTake = 15, ignoreSeen = true)
            )
        } else {
            val recommendedTags = pickDiverseRecommendedTags(3)
            val negativeTags = getDislikedTags(5)
            var successCount = 0
            var lastFailure: Throwable? = null

            for (tag in recommendedTags) {
                try {
                    mixedBatch.addAll(
                        fetchBatch(userId, apiKey, tag, negativeTags, existingIds, maxTake = 4, ignoreSeen = false)
                    )
                    successCount++
                } catch (e: AuthException) {
                    throw e
                } catch (e: Exception) {
                    lastFailure = e
                }
            }

            val discoveryCount = if (recommendedTags.isEmpty()) 15 else 6
            try {
                mixedBatch.addAll(
                    fetchBatch(userId, apiKey, null, negativeTags, existingIds, maxTake = discoveryCount, ignoreSeen = false)
                )
                successCount++
            } catch (e: AuthException) {
                throw e
            } catch (e: Exception) {
                lastFailure = e
            }

            if ((successCount == 0 || mixedBatch.isEmpty()) && lastFailure != null) {
                throw lastFailure
            }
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

        val encodedUser = URLEncoder.encode(userId, "UTF-8")
        val encodedKey = URLEncoder.encode(apiKey, "UTF-8")
        val encodedTags = URLEncoder.encode(allTags.joinToString(" "), "UTF-8")
        val initialPid = if (ignoreSeen) Random.nextInt(0, 15) else if (targetTag != null) Random.nextInt(0, 25) else Random.nextInt(0, 60)

        fun requestCandidates(pid: Int): MutableList<PostItem> {
            val urlString =
                "https://api.rule34.xxx/index.php?page=dapi&s=post&q=index&json=1&limit=25&pid=$pid&user_id=$encodedUser&api_key=$encodedKey&tags=$encodedTags"
            val responseText = executeApiRequest(urlString)
            if (responseText.isEmpty()) return mutableListOf()

            val jsonArray = JSONArray(responseText)
            val result = mutableListOf<PostItem>()

            for (i in 0 until jsonArray.length()) {
                val obj = jsonArray.getJSONObject(i)
                val id = obj.optLong("id")
                val fileUrl = obj.optString("file_url")
                val sampleUrl = obj.optString("sample_url").ifEmpty { fileUrl }
                val tagsRaw = obj.optString("tags")
                val owner = obj.optString("owner", "unknown")

                val lower = fileUrl.substringBefore('?').lowercase()
                val isImage = lower.endsWith(".jpg") || lower.endsWith(".jpeg") || lower.endsWith(".png") || lower.endsWith(".gif")
                val notSeen = ignoreSeen || (id !in seenPostIds)

                if (isImage && id !in existingIds && notSeen) {
                    result.add(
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
            return result
        }

        var candidates = requestCandidates(initialPid)
        if (candidates.isEmpty() && initialPid > 0) {
            candidates = requestCandidates(0)
        }
        if (candidates.isEmpty()) return emptyList()

        val allPrefs = getPrefs().all
        val scoredCandidates = candidates.map { item ->
            var score = 0
            for (tag in item.tags) {
                score += (allPrefs["tag_score_$tag"] as? Int) ?: 0
            }
            score += ((allPrefs["owner_score_${item.owner}"] as? Int) ?: 0) * 2
            score += Random.nextInt(-6, 7)
            item to score
        }.sortedByDescending { it.second }

        val ownerCounter = mutableMapOf<String, Int>()
        val diverseResult = mutableListOf<PostItem>()

        for ((item, _) in scoredCandidates) {
            val count = ownerCounter.getOrDefault(item.owner, 0)
            if (count < 2 || ignoreSeen) {
                diverseResult.add(item)
                ownerCounter[item.owner] = count + 1
                if (diverseResult.size >= maxTake) break
            }
        }
        return diverseResult
    }

    private fun executeApiRequest(urlString: String): String {
        val connection = (URL(urlString).openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            setRequestProperty("User-Agent", "PickMeAndroidApp/1.0")
            connectTimeout = 10000
            readTimeout = 10000
        }

        return try {
            val code = connection.responseCode
            val stream = if (code in 200..299) connection.inputStream else connection.errorStream
            val body = stream?.bufferedReader()?.use { it.readText() } ?: ""
            val trimmed = body.trim()

            if (code == HttpURLConnection.HTTP_UNAUTHORIZED || code == HttpURLConnection.HTTP_FORBIDDEN) {
                throw AuthException("Неверный User ID или API Key")
            }

            if (trimmed.startsWith("{")) {
                val obj = runCatching { JSONObject(trimmed) }.getOrNull()
                val msg = obj?.optString("message").orEmpty()
                    .ifEmpty { obj?.optString("error").orEmpty() }
                    .ifEmpty { obj?.optString("reason").orEmpty() }
                if (looksLikeAuthError(msg) || looksLikeAuthError(trimmed)) {
                    throw AuthException("Неверный User ID или API Key")
                }
                if (code !in 200..299 || obj?.optBoolean("success", true) == false) {
                    throw ApiException(msg.ifEmpty { "Ошибка сервера (HTTP $code)" })
                }
            }

            if (code !in 200..299) {
                if (looksLikeAuthError(trimmed)) {
                    throw AuthException("Неверный User ID или API Key")
                }
                throw ApiException("Ошибка сервера (HTTP $code)")
            }

            if (trimmed.isEmpty()) return ""
            if (trimmed.startsWith("[")) return trimmed

            if (looksLikeAuthError(trimmed)) {
                throw AuthException("Неверный User ID или API Key")
            }

            throw ApiException("Ошибка ответа API")
        } catch (e: AuthException) {
            throw e
        } catch (e: ApiException) {
            throw e
        } catch (e: SocketTimeoutException) {
            throw NetworkException("Превышено время ожидания сервера", e)
        } catch (e: UnknownHostException) {
            throw NetworkException("Нет подключения к интернету", e)
        } catch (e: ConnectException) {
            throw NetworkException("Нет подключения к интернету", e)
        } catch (e: NoRouteToHostException) {
            throw NetworkException("Нет подключения к интернету", e)
        } catch (e: SSLException) {
            throw NetworkException("Ошибка защищённого соединения", e)
        } catch (e: IOException) {
            throw NetworkException("Ошибка сети: проверьте интернет", e)
        } finally {
            connection.disconnect()
        }
    }

    private fun looksLikeAuthError(text: String): Boolean {
        val lower = text.lowercase()
        return lower.contains("missing authentication") ||
            lower.contains("authentication") ||
            lower.contains("unauthorized") ||
            lower.contains("invalid api") ||
            lower.contains("api_key") ||
            lower.contains("api key") ||
            lower.contains("user_id") ||
            lower.contains("user id") ||
            lower.contains("access denied") ||
            lower.contains("forbidden") ||
            lower.contains("credential")
    }

    fun saveImageToGallery(post: PostItem) {
        val connection = (URL(post.fileUrl).openConnection() as HttpURLConnection).apply {
            setRequestProperty("User-Agent", "PickMeAndroidApp/1.0")
            connectTimeout = 15000
            readTimeout = 15000
        }

        try {
            val code = connection.responseCode
            if (code !in 200..299) {
                throw ApiException("Не удалось скачать файл (HTTP $code)")
            }

            val ext = post.fileUrl.substringBefore('?').substringAfterLast('.', "jpg").lowercase()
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

            connection.inputStream.use { input ->
                context.contentResolver.openOutputStream(uri)?.use { out ->
                    input.copyTo(out)
                } ?: throw Exception("Не удалось открыть файл для записи")
            }

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                values.clear()
                values.put(MediaStore.Images.Media.IS_PENDING, 0)
                context.contentResolver.update(uri, values, null, null)
            }
        } catch (e: ApiException) {
            throw e
        } catch (e: SocketTimeoutException) {
            throw NetworkException("Превышено время ожидания при скачивании", e)
        } catch (e: UnknownHostException) {
            throw NetworkException("Нет подключения к интернету", e)
        } catch (e: ConnectException) {
            throw NetworkException("Нет подключения к интернету", e)
        } catch (e: IOException) {
            throw NetworkException("Ошибка сети при скачивании", e)
        } finally {
            connection.disconnect()
        }
    }
}
