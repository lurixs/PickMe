package com.lurixs.pickme

import android.content.ContentValues
import android.content.Context
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.util.Xml
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONArray
import org.json.JSONObject
import org.xmlpull.v1.XmlPullParser
import java.io.File
import java.io.IOException
import java.io.StringReader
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
class ApiException(message: String, val httpCode: Int = 0) : Exception(message)

data class TagMeta(
    val type: Int,
    val count: Int
)

data class PostItem(
    val id: Long,
    val fileUrl: String,
    val sampleUrl: String,
    val tags: List<String>,
    val owner: String,
    var isLiked: Boolean = false,
    var isDisliked: Boolean = false,
    var isDownloaded: Boolean = false
)

class FeedRepository(private val context: Context) {

    companion object {
        const val TAG_TYPE_GENERAL = 0
        const val TAG_TYPE_ARTIST = 1
        const val TAG_TYPE_COPYRIGHT = 3
        const val TAG_TYPE_CHARACTER = 4
        const val TAG_TYPE_METADATA = 5
    }

    val seenPostIds = mutableSetOf<Long>()

    private val tagMetaLock = Any()
    private val tagMetaCache = mutableMapOf<String, TagMeta>()
    private var tagMetaLoaded = false
    private val tagResolveMutex = Mutex()
    private var tagResolveCooldownUntil = 0L
    private var lastTagRequestAtMs = 0L

    private val sessionPositiveGains = mutableMapOf<String, Int>()
    private val recentUsedTags = ArrayDeque<String>()
    private val singlePageTags = mutableSetOf<String>()
    private var loadBatchCounter = 0

    private val genericTags = setOf(
        "highres", "absurdres", "high_resolution", "lowres",
        "solo", "solo_focus", "1girl", "1boy", "2girls", "2boys", "multiple_girls", "female", "male",
        "looking_at_viewer", "looking_back", "simple_background", "white_background", "monochrome",
        "detailed_background", "indoors", "outdoors", "lying", "sitting", "standing",
        "comic", "english_text", "japanese_text", "speech_bubble", "translated", "tagme", "animated", "sound",
        "patreon", "fanbox", "fantia", "pixiv", "twitter", "commission", "subscribestar", "gumroad",
        "signature", "watermark", "uncensored", "censored", "wallpaper", "3d", "cgi", "render"
    )

    fun getPrefs() = context.getSharedPreferences("pickme_prefs", Context.MODE_PRIVATE)

    private fun isExcludedFromScoring(tag: String): Boolean {
        val lower = tag.lowercase()
        return lower.length <= 2 || lower in genericTags || lower.startsWith("ai_")
    }

    fun loadSeenHistory() {
        val raw = getPrefs().getString("seen_ids", "") ?: ""
        if (raw.isNotEmpty()) {
            raw.split(",").mapNotNull { it.toLongOrNull() }.forEach { seenPostIds.add(it) }
        }
        loadTagMetaCache()
        purgeAiTagScores()
    }

    private fun loadTagMetaCache() {
        synchronized(tagMetaLock) {
            if (tagMetaLoaded) return
            tagMetaLoaded = true
            val file = File(context.filesDir, "tag_meta.json")
            if (!file.exists()) return
            runCatching {
                val obj = JSONObject(file.readText())
                val keys = obj.keys()
                while (keys.hasNext()) {
                    val key = keys.next()
                    val item = obj.optJSONObject(key) ?: continue
                    tagMetaCache[key] = TagMeta(
                        type = item.optInt("t", TAG_TYPE_GENERAL),
                        count = item.optInt("c", 0)
                    )
                }
            }
        }
    }

    private fun saveTagMetaCache() {
        synchronized(tagMetaLock) {
            runCatching {
                val obj = JSONObject()
                for ((tag, meta) in tagMetaCache) {
                    obj.put(tag, JSONObject().apply {
                        put("t", meta.type)
                        put("c", meta.count)
                    })
                }
                File(context.filesDir, "tag_meta.json").writeText(obj.toString())
            }
        }
    }

    private fun getCachedTagMeta(tag: String): TagMeta? {
        loadTagMetaCache()
        synchronized(tagMetaLock) {
            return tagMetaCache[tag]
        }
    }

    private fun purgeAiTagScores() {
        val prefs = getPrefs()
        val aiKeys = prefs.all.keys.filter {
            it.startsWith("tag_score_") && it.removePrefix("tag_score_").startsWith("ai_", ignoreCase = true)
        }
        if (aiKeys.isEmpty()) return
        val editor = prefs.edit()
        aiKeys.forEach { editor.remove(it) }
        editor.apply()
    }

    fun saveSeenHistory() {
        val recent = seenPostIds.toList().takeLast(1500).joinToString(",")
        getPrefs().edit().putString("seen_ids", recent).apply()
    }

    fun getStat(key: String): Int = getPrefs().getInt(key, 0)

    fun incrementStat(key: String, delta: Int = 1) {
        val updated = (getPrefs().getInt(key, 0) + delta).coerceAtLeast(0)
        getPrefs().edit().putInt(key, updated).apply()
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

    /**
     * Resolves a small batch of uncached tags serialized through a mutex with strict
     * spacing (700ms) and a 60s circuit breaker so API rate limits are never hit.
     */
    suspend fun resolveTagsGently(
        tags: List<String>,
        userId: String,
        apiKey: String,
        maxResolve: Int = 3
    ): Boolean {
        if (userId.isBlank() || apiKey.isBlank()) return false
        return tagResolveMutex.withLock {
            val now = System.currentTimeMillis()
            if (now < tagResolveCooldownUntil) return@withLock false
            loadTagMetaCache()

            val candidates = tags
                .map { it.trim() }
                .filter { it.isNotEmpty() && !isExcludedFromScoring(it) && getCachedTagMeta(it) == null }
                .distinct()
                .take(maxResolve)

            if (candidates.isEmpty()) return@withLock false

            val encodedUser = URLEncoder.encode(userId, "UTF-8")
            val encodedKey = URLEncoder.encode(apiKey, "UTF-8")
            var resolvedAny = false

            for (tag in candidates) {
                val waitMs = 700L - (System.currentTimeMillis() - lastTagRequestAtMs)
                if (waitMs > 0L) delay(waitMs)

                lastTagRequestAtMs = System.currentTimeMillis()
                val encodedName = URLEncoder.encode(tag, "UTF-8")
                val urlString =
                    "https://api.rule34.xxx/index.php?page=dapi&s=tag&q=index&json=1&limit=1&user_id=$encodedUser&api_key=$encodedKey&name=$encodedName"

                val (code, body) = executeRawRequestWithCode(urlString)
                if (code == 429 || code == 503 || code !in 200..299) {
                    tagResolveCooldownUntil = System.currentTimeMillis() + 60_000L
                    break
                }

                val meta = parseTagMetaResponse(tag, body)
                if (meta != null) {
                    synchronized(tagMetaLock) {
                        tagMetaCache[tag] = meta
                    }
                    resolvedAny = true
                }
            }

            if (resolvedAny) {
                saveTagMetaCache()
            }
            resolvedAny
        }
    }

    suspend fun resolveTopUncachedTags(userId: String, apiKey: String, maxResolve: Int = 6): Boolean {
        val candidates = getPrefs().all
            .mapNotNull { (key, value) ->
                if (key.startsWith("tag_score_") && value is Int && value >= 4) {
                    val tag = key.removePrefix("tag_score_")
                    if (!isExcludedFromScoring(tag) && getCachedTagMeta(tag) == null) tag to value else null
                } else null
            }
            .sortedByDescending { it.second }
            .map { it.first }
        return resolveTagsGently(candidates, userId, apiKey, maxResolve = maxResolve)
    }

    private fun parseTagMetaResponse(targetTag: String, body: String): TagMeta? {
        val trimmed = body.trim()
        if (trimmed.isEmpty()) return null
        if (trimmed.startsWith("[")) {
            val arr = runCatching { JSONArray(trimmed) }.getOrNull() ?: return null
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                val name = obj.optString("name")
                if (name.equals(targetTag, ignoreCase = true) || arr.length() == 1) {
                    return TagMeta(
                        type = obj.optInt("type", TAG_TYPE_GENERAL),
                        count = obj.optInt("count", 0)
                    )
                }
            }
        } else if (trimmed.startsWith("<")) {
            runCatching {
                val parser = Xml.newPullParser()
                parser.setInput(StringReader(trimmed))
                var eventType = parser.eventType
                while (eventType != XmlPullParser.END_DOCUMENT) {
                    if (eventType == XmlPullParser.START_TAG && parser.name == "tag") {
                        val name = parser.getAttributeValue(null, "name") ?: ""
                        if (name.equals(targetTag, ignoreCase = true) || name.isEmpty()) {
                            val type = parser.getAttributeValue(null, "type")?.toIntOrNull() ?: TAG_TYPE_GENERAL
                            val count = parser.getAttributeValue(null, "count")?.toIntOrNull() ?: 0
                            return TagMeta(type = type, count = count)
                        }
                    }
                    eventType = parser.next()
                }
            }
        }
        return null
    }

    /**
     * Awards diminishing positive points or subtracts negative points while ignoring
     * metadata/generic/ai_ tags and capping per-session positive tag growth.
     */
    fun updateTagWeights(tags: List<String>, strength: Float) {
        val prefs = getPrefs()
        val editor = prefs.edit()
        val meaningful = tags.filterNot { isExcludedFromScoring(it) }

        for (tag in meaningful) {
            val meta = getCachedTagMeta(tag)
            if (meta?.type == TAG_TYPE_METADATA) continue

            val key = "tag_score_$tag"
            val current = prefs.getInt(key, 0)

            val delta = if (strength > 0f) {
                val baseStep = when {
                    current < 6 -> 4
                    current < 16 -> 3
                    current < 28 -> 2
                    current < 40 -> 1
                    else -> 0
                }
                if (baseStep == 0) continue

                var gain = (baseStep * strength).toInt()
                if (gain == 0 && strength >= 0.45f && current < 28) gain = 1
                if (gain == 0 && strength > 0f && current < 16) gain = 1

                val isFranchiseOrCharacter = meta != null &&
                    (meta.type == TAG_TYPE_COPYRIGHT || meta.type == TAG_TYPE_CHARACTER || meta.type == TAG_TYPE_ARTIST)
                if (!isFranchiseOrCharacter && meta != null && meta.count > 80_000) {
                    gain = gain.coerceAtMost(1)
                }

                val usedThisSession = sessionPositiveGains[tag] ?: 0
                val sessionCap = if (isFranchiseOrCharacter) 12 else 8
                val allowed = (sessionCap - usedThisSession).coerceAtLeast(0)
                val finalGain = gain.coerceAtMost(allowed)
                if (finalGain <= 0) continue

                sessionPositiveGains[tag] = usedThisSession + finalGain
                finalGain
            } else {
                strength.toInt()
            }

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
        val actualDelta = if (delta > 0 && current >= 12) 1 else delta
        val updated = (current + actualDelta).coerceIn(-10, 25)
        prefs.edit().apply {
            if (updated == 0) remove(key) else putInt(key, updated)
        }.apply()
    }

    fun getTopFranchiseAndCharacterTags(limit: Int = 20): List<Pair<String, Int>> {
        return getScoredPositiveTags(limit) { tag ->
            val type = getCachedTagMeta(tag)?.type
            type == TAG_TYPE_COPYRIGHT || type == TAG_TYPE_CHARACTER
        }
    }

    fun getTopGeneralTags(limit: Int = 20): List<Pair<String, Int>> {
        return getScoredPositiveTags(limit) { tag ->
            val type = getCachedTagMeta(tag)?.type
            type == null || type == TAG_TYPE_GENERAL
        }
    }

    private fun getScoredPositiveTags(limit: Int, predicate: (String) -> Boolean): List<Pair<String, Int>> {
        return getPrefs().all
            .mapNotNull { (key, value) ->
                if (key.startsWith("tag_score_") && value is Int && value > 0) {
                    val tag = key.removePrefix("tag_score_")
                    if (!isExcludedFromScoring(tag) && predicate(tag)) tag to value else null
                } else null
            }
            .sortedByDescending { it.second }
            .take(limit)
    }

    fun removeTagScore(tag: String) {
        getPrefs().edit().remove("tag_score_$tag").apply()
    }

    fun getTopOwners(limit: Int = 12): List<Pair<String, Int>> {
        return getPrefs().all
            .mapNotNull { (key, value) ->
                if (key.startsWith("owner_score_") && value is Int && value > 0) {
                    key.removePrefix("owner_score_") to value
                } else null
            }
            .sortedByDescending { it.second }
            .take(limit)
    }

    fun removeOwnerScore(owner: String) {
        getPrefs().edit().remove("owner_score_$owner").apply()
    }

    fun getBannedTags(): List<String> {
        val raw = getPrefs().getString("banned_tags", "[]") ?: "[]"
        return runCatching {
            val arr = JSONArray(raw)
            (0 until arr.length()).map { arr.getString(it) }.filter { it.isNotBlank() }
        }.getOrDefault(emptyList())
    }

    fun addBannedTag(tag: String) {
        val clean = tag.trim().removePrefix("-").lowercase().replace(' ', '_')
        if (clean.isEmpty()) return
        val current = getBannedTags().toMutableList()
        if (clean !in current) {
            current.add(0, clean)
            getPrefs().edit().putString("banned_tags", JSONArray(current).toString()).apply()
        }
    }

    fun removeBannedTag(tag: String) {
        val current = getBannedTags().filterNot { it.equals(tag, ignoreCase = true) }
        getPrefs().edit().putString("banned_tags", JSONArray(current).toString()).apply()
    }

    fun getAutoDislikedTags(limit: Int = 12): List<Pair<String, Int>> {
        val manual = getBannedTags().toSet()
        return getPrefs().all
            .mapNotNull { (key, value) ->
                if (key.startsWith("tag_score_") && value is Int && value <= -4) {
                    val tag = key.removePrefix("tag_score_")
                    if (tag !in manual && !tag.startsWith("ai_", ignoreCase = true)) tag to value else null
                } else null
            }
            .sortedBy { it.second }
            .take(limit)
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
        sessionPositiveGains.clear()
        recentUsedTags.clear()
    }

    fun getLikedPosts(): List<PostItem> {
        val downloadedIds = getDownloadedIds()
        return readPostList("liked_posts.json").map {
            it.copy(isLiked = true, isDownloaded = it.id in downloadedIds)
        }
    }

    fun getLikedIds(): Set<Long> = readPostList("liked_posts.json").map { it.id }.toSet()

    fun addLikedPost(post: PostItem) {
        val current = readPostList("liked_posts.json").filterNot { it.id == post.id }.toMutableList()
        current.add(0, post.copy(isLiked = true, isDisliked = false))
        writePostList("liked_posts.json", current.take(300))
    }

    fun removeLikedPost(postId: Long) {
        val current = readPostList("liked_posts.json").filterNot { it.id == postId }
        writePostList("liked_posts.json", current)
    }

    fun getDownloadedPosts(): List<PostItem> {
        val likedIds = getLikedIds()
        return readPostList("downloaded_posts.json").map {
            it.copy(isLiked = it.id in likedIds, isDownloaded = true)
        }
    }

    fun getDownloadedIds(): Set<Long> = readPostList("downloaded_posts.json").map { it.id }.toSet()

    fun isPostDownloaded(postId: Long): Boolean = postId in getDownloadedIds()

    fun addDownloadedPost(post: PostItem) {
        val current = readPostList("downloaded_posts.json").filterNot { it.id == post.id }.toMutableList()
        current.add(0, post.copy(isDownloaded = true))
        writePostList("downloaded_posts.json", current.take(300))
    }

    private fun readPostList(fileName: String): List<PostItem> {
        val file = File(context.filesDir, fileName)
        if (!file.exists()) return emptyList()
        return runCatching {
            val arr = JSONArray(file.readText())
            (0 until arr.length()).map { i ->
                val obj = arr.getJSONObject(i)
                val tagsArr = obj.optJSONArray("tags") ?: JSONArray()
                val tags = (0 until tagsArr.length()).map { idx -> tagsArr.getString(idx) }
                PostItem(
                    id = obj.optLong("id"),
                    fileUrl = obj.optString("fileUrl"),
                    sampleUrl = obj.optString("sampleUrl"),
                    tags = tags,
                    owner = obj.optString("owner", "unknown"),
                    isLiked = obj.optBoolean("isLiked", false),
                    isDisliked = false,
                    isDownloaded = obj.optBoolean("isDownloaded", false)
                )
            }
        }.getOrDefault(emptyList())
    }

    private fun writePostList(fileName: String, posts: List<PostItem>) {
        runCatching {
            val arr = JSONArray()
            for (post in posts) {
                val obj = JSONObject().apply {
                    put("id", post.id)
                    put("fileUrl", post.fileUrl)
                    put("sampleUrl", post.sampleUrl)
                    put("owner", post.owner)
                    put("isLiked", post.isLiked)
                    put("isDownloaded", post.isDownloaded)
                    put("tags", JSONArray(post.tags))
                }
                arr.put(obj)
            }
            File(context.filesDir, fileName).writeText(arr.toString())
        }
    }

    private fun pickWeightedTag(
        excludeTags: Set<String>,
        preferPredicate: ((String) -> Boolean)? = null
    ): String? {
        val banned = getBannedTags().toSet()
        val allScored = mutableListOf<Pair<String, Int>>()
        for ((key, value) in getPrefs().all) {
            if (key.startsWith("tag_score_") && value is Int && value > 0) {
                val tag = key.removePrefix("tag_score_")
                if (!isExcludedFromScoring(tag) && tag !in banned && tag !in excludeTags) {
                    val meta = getCachedTagMeta(tag)
                    if (meta?.type == TAG_TYPE_METADATA) continue
                    if (preferPredicate != null && !preferPredicate(tag)) continue
                    val rarityMultiplier = when {
                        meta != null && (meta.type == TAG_TYPE_CHARACTER || meta.type == TAG_TYPE_COPYRIGHT) -> 1.6f
                        meta != null && meta.count in 1..15_000 -> 1.35f
                        meta != null && meta.count > 100_000 -> 0.45f
                        else -> 1.0f
                    }
                    allScored.add(tag to (value * rarityMultiplier).toInt().coerceAtLeast(1))
                }
            }
        }
        if (allScored.isEmpty()) return null

        val nonCooldown = allScored.filterNot { it.first in recentUsedTags }
        val pool = if (nonCooldown.isNotEmpty()) nonCooldown else allScored
        val totalWeight = pool.sumOf { it.second }
        if (totalWeight <= 0) return pool.random().first

        var point = Random.nextInt(totalWeight)
        for ((tag, weight) in pool) {
            point -= weight
            if (point < 0) return tag
        }
        return pool.first().first
    }

    private fun rememberUsedTag(tag: String) {
        recentUsedTags.addLast(tag)
        while (recentUsedTags.size > 6) recentUsedTags.removeFirst()
    }

    private fun pickCoOccurringPair(excludeTags: Set<String>): String? {
        val liked = getLikedPosts()
        if (liked.isEmpty()) return null
        val prefs = getPrefs()
        val banned = getBannedTags().toSet()

        for (post in liked.take(6).shuffled()) {
            val candidates = post.tags.filter { tag ->
                !isExcludedFromScoring(tag) &&
                    tag !in banned &&
                    tag !in excludeTags &&
                    getCachedTagMeta(tag)?.type != TAG_TYPE_METADATA &&
                    prefs.getInt("tag_score_$tag", 0) > 0
            }
            if (candidates.size >= 2) {
                val prioritized = candidates.sortedByDescending { tag ->
                    val type = getCachedTagMeta(tag)?.type
                    val bonus = if (type == TAG_TYPE_CHARACTER || type == TAG_TYPE_COPYRIGHT) 20 else 0
                    prefs.getInt("tag_score_$tag", 0) + bonus
                }
                val first = prioritized[0]
                val second = prioritized[1]
                return "$first $second"
            }
        }
        return null
    }

    private fun getDislikedTags(limit: Int = 8): List<String> {
        val banned = getBannedTags()
        val autoDisliked = getAutoDislikedTags(limit).map { it.first }
        return (banned + autoDisliked).distinct().take(limit).map { "-$it" }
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
        if (searchQuery.isNotEmpty()) {
            return fetchBatch(userId, apiKey, searchQuery, emptyList(), existingIds, maxTake = 15, ignoreSeen = true)
                .distinctBy { it.id }
                .shuffled()
        }

        loadBatchCounter++
        val negativeTags = getDislikedTags(8)
        val slots = mutableListOf<List<PostItem>>()
        val pickedInCall = mutableSetOf<String>()
        val batchSeenIds = existingIds.toMutableSet()
        var successCount = 0
        var lastFailure: Throwable? = null

        fun runSlot(targetTag: String?, maxTake: Int): Boolean {
            try {
                val items = fetchBatch(userId, apiKey, targetTag, negativeTags, batchSeenIds, maxTake = maxTake, ignoreSeen = false)
                successCount++
                if (items.isNotEmpty()) {
                    slots.add(items)
                    items.forEach { batchSeenIds.add(it.id) }
                }
                return true
            } catch (e: AuthException) {
                throw e
            } catch (e: ApiException) {
                lastFailure = e
                if (e.httpCode == 429 || e.httpCode == 503) {
                    return false
                }
                return true
            } catch (e: Exception) {
                lastFailure = e
                return true
            }
        }

        // Slot 1 (6 posts): Character/Anime/Game or Co-occurring pair from recently liked posts
        val firstQuery = if (loadBatchCounter % 2 == 1) {
            pickCoOccurringPair(pickedInCall) ?: pickWeightedTag(pickedInCall) { tag ->
                val type = getCachedTagMeta(tag)?.type
                type == TAG_TYPE_CHARACTER || type == TAG_TYPE_COPYRIGHT
            } ?: pickWeightedTag(pickedInCall)
        } else {
            pickWeightedTag(pickedInCall) { tag ->
                val type = getCachedTagMeta(tag)?.type
                type == TAG_TYPE_CHARACTER || type == TAG_TYPE_COPYRIGHT
            } ?: pickWeightedTag(pickedInCall)
        }

        var canContinue = true
        if (firstQuery != null) {
            firstQuery.split(" ").forEach {
                pickedInCall.add(it)
                rememberUsedTag(it)
            }
            canContinue = runSlot(firstQuery, maxTake = 6)
        }

        // Slot 2 (6 posts): Favorite author (every 3rd batch) or second strong personal tag
        if (canContinue) {
            val topOwners = getTopOwners(5)
            val secondQuery: String? = if (loadBatchCounter % 3 == 0 && topOwners.isNotEmpty()) {
                "user:${topOwners.random().first.trim().replace(' ', '_')}"
            } else {
                pickWeightedTag(pickedInCall) ?: pickCoOccurringPair(emptySet())
            }
            if (secondQuery != null) {
                secondQuery.split(" ").forEach {
                    pickedInCall.add(it)
                    if (!it.startsWith("user:")) rememberUsedTag(it)
                }
                canContinue = runSlot(secondQuery, maxTake = 6)
            }
        }

        // Slot 3 (3 posts, or 15 if user has no tastes yet): light Discovery, still ranked by personal tastes
        if (canContinue) {
            val personalFound = slots.sumOf { it.size }
            val discoveryCount = when {
                personalFound == 0 -> 15
                personalFound < 8 -> 15 - personalFound
                else -> 3
            }
            runSlot(null, maxTake = discoveryCount)
        }

        if ((successCount == 0 || slots.isEmpty()) && lastFailure != null) {
            throw lastFailure!!
        }

        val interleaved = mutableListOf<PostItem>()
        val maxLen = slots.maxOfOrNull { it.size } ?: 0
        for (i in 0 until maxLen) {
            for (slot in slots) {
                if (i < slot.size) interleaved.add(slot[i])
            }
        }
        return interleaved.distinctBy { it.id }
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
        val isPairQuery = targetTag != null && targetTag.contains(" ")
        val initialPid = when {
            targetTag != null && targetTag in singlePageTags -> 0
            isPairQuery -> Random.nextInt(0, 2)
            ignoreSeen -> Random.nextInt(0, 10)
            targetTag != null -> Random.nextInt(0, 6)
            else -> Random.nextInt(0, 40)
        }
        val likedIds = getLikedIds()
        val downloadedIds = getDownloadedIds()

        fun requestCandidates(pid: Int): Pair<MutableList<PostItem>, Int> {
            val urlString =
                "https://api.rule34.xxx/index.php?page=dapi&s=post&q=index&json=1&limit=50&pid=$pid&user_id=$encodedUser&api_key=$encodedKey&tags=$encodedTags"
            val responseText = executeApiRequest(urlString)
            if (responseText.isEmpty()) return mutableListOf<PostItem>() to 0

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
                            owner = owner,
                            isLiked = id in likedIds,
                            isDownloaded = id in downloadedIds
                        )
                    )
                }
            }
            return result to jsonArray.length()
        }

        var (candidates, rawCount) = requestCandidates(initialPid)
        if (candidates.isEmpty() && targetTag != null && initialPid > 0 && rawCount == 0) {
            val fallback = requestCandidates(0)
            candidates = fallback.first
            if (fallback.second < 50) {
                singlePageTags.add(targetTag)
            }
        }
        if (candidates.isEmpty()) return emptyList()

        val allPrefs = getPrefs().all
        val scoredCandidates = candidates.map { item ->
            val positiveScores = mutableListOf<Int>()
            var negativePenalty = 0
            for (tag in item.tags) {
                if (isExcludedFromScoring(tag)) continue
                val meta = getCachedTagMeta(tag)
                if (meta?.type == TAG_TYPE_METADATA) continue
                val rawScore = (allPrefs["tag_score_$tag"] as? Int) ?: 0
                if (rawScore > 0) {
                    val boosted = if (meta != null && (meta.type == TAG_TYPE_CHARACTER || meta.type == TAG_TYPE_COPYRIGHT)) {
                        (rawScore * 1.4f).toInt()
                    } else rawScore
                    positiveScores.add(boosted)
                } else if (rawScore < 0) {
                    negativePenalty += rawScore
                }
            }
            val topTagsScore = positiveScores.sortedDescending().take(4).sum()
            val ownerScore = ((allPrefs["owner_score_${item.owner}"] as? Int) ?: 0) * 2
            val totalScore = topTagsScore + negativePenalty + ownerScore + Random.nextInt(-4, 5)
            item to totalScore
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

    private fun executeRawRequestWithCode(urlString: String): Pair<Int, String> {
        val connection = (URL(urlString).openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            setRequestProperty("User-Agent", "PickMeAndroidApp/1.0")
            connectTimeout = 8000
            readTimeout = 8000
        }
        return try {
            val code = connection.responseCode
            val body = if (code in 200..299) {
                connection.inputStream.bufferedReader().use { it.readText() }
            } else {
                ""
            }
            code to body
        } catch (_: Exception) {
            0 to ""
        } finally {
            connection.disconnect()
        }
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

            if (code == 429) {
                throw ApiException("Слишком много запросов к API — подождите пару секунд", 429)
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
                    throw ApiException(msg.ifEmpty { "Ошибка сервера (HTTP $code)" }, code)
                }
            }

            if (code !in 200..299) {
                if (looksLikeAuthError(trimmed)) {
                    throw AuthException("Неверный User ID или API Key")
                }
                throw ApiException("Ошибка сервера (HTTP $code)", code)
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

    fun saveImageToGallery(post: PostItem, onProgress: (Int) -> Unit) {
        val connection = (URL(post.fileUrl).openConnection() as HttpURLConnection).apply {
            setRequestProperty("User-Agent", "PickMeAndroidApp/1.0")
            connectTimeout = 15000
            readTimeout = 15000
        }

        try {
            val code = connection.responseCode
            if (code !in 200..299) {
                throw ApiException("Не удалось скачать файл (HTTP $code)", code)
            }

            val totalBytes = connection.contentLengthLong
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

            onProgress(0)
            connection.inputStream.use { input ->
                context.contentResolver.openOutputStream(uri)?.use { out ->
                    val buffer = ByteArray(8192)
                    var bytesCopied = 0L
                    var lastPercent = 0
                    while (true) {
                        val read = input.read(buffer)
                        if (read == -1) break
                        out.write(buffer, 0, read)
                        bytesCopied += read
                        val percent = if (totalBytes > 0L) {
                            ((bytesCopied * 100L) / totalBytes).toInt().coerceIn(0, 99)
                        } else {
                            ((bytesCopied / 32768L).toInt() * 5).coerceIn(5, 90)
                        }
                        if (percent != lastPercent) {
                            lastPercent = percent
                            onProgress(percent)
                        }
                    }
                } ?: throw Exception("Не удалось открыть файл для записи")
            }

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                values.clear()
                values.put(MediaStore.Images.Media.IS_PENDING, 0)
                context.contentResolver.update(uri, values, null, null)
            }
            onProgress(100)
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
