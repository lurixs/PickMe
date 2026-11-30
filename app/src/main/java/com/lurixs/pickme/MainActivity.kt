package com.lurixs.pickme

import android.content.ContentValues
import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.os.SystemClock
import android.provider.MediaStore
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.widget.*
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.RecyclerView
import androidx.viewpager2.widget.ViewPager2
import coil.ImageLoader
import coil.decode.GifDecoder
import coil.decode.ImageDecoderDecoder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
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

class MainActivity : AppCompatActivity() {

    private lateinit var rootContainer: FrameLayout
    private lateinit var viewPager: ViewPager2
    private lateinit var adapter: FeedAdapter
    private lateinit var loaderView: ProgressBar
    private lateinit var activeSearchBadge: TextView
    private var authOverlay: LinearLayout? = null

    private val posts = mutableListOf<PostItem>()
    private val seenPostIds = mutableSetOf<Long>()
    private var isLoading = false
    private var currentSearchQuery: String = ""

    private var currentPosition = -1
    private var postEnterTimeMs = 0L

    private val genericTags = setOf(
        "highres", "absurdres", "solo", "1girl", "1boy", "2girls", "female", "male",
        "looking_at_viewer", "simple_background", "white_background", "monochrome",
        "comic", "english_text", "translated", "tagme", "animated", "sound",
        "blush", "open_mouth", "long_hair", "short_hair", "breasts", "large_breasts",
        "nude", "completely_nude", "nipples", "pussy", "ass", "thighs", "navel"
    )

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        loadSeenHistory()

        val imageLoader = ImageLoader.Builder(this)
            .components {
                if (Build.VERSION.SDK_INT >= 28) {
                    add(ImageDecoderDecoder.Factory())
                } else {
                    add(GifDecoder.Factory())
                }
            }
            .build()

        rootContainer = FrameLayout(this).apply {
            setBackgroundColor(Color.BLACK)
        }

        viewPager = ViewPager2(this).apply {
            orientation = ViewPager2.ORIENTATION_VERTICAL
            offscreenPageLimit = 2
        }

        adapter = FeedAdapter(
            items = posts,
            imageLoader = imageLoader,
            onLikeClick = { post, position -> toggleLike(post, position, forceLike = false) },
            onDoubleTapLike = { post, position ->
                if (!post.isLiked) {
                    toggleLike(post, position, forceLike = true)
                }
            },
            onSaveClick = { post -> saveImageToGallery(post) },
            onSettingsClick = { showAuthScreen(isInitialSetup = false) }
        )
        viewPager.adapter = adapter

        viewPager.registerOnPageChangeCallback(object : ViewPager2.OnPageChangeCallback() {
            override fun onPageSelected(position: Int) {
                super.onPageSelected(position)
                evaluatePreviousPostEngagement()
                currentPosition = position
                postEnterTimeMs = SystemClock.elapsedRealtime()

                if (position >= posts.size - 5 && !isLoading) {
                    loadMorePosts()
                }
            }
        })

        rootContainer.addView(viewPager, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT,
            FrameLayout.LayoutParams.MATCH_PARENT
        ))

        // Верхняя панель: слева название PickMe, справа поиск
        setupTopBar()

        loaderView = ProgressBar(this).apply {
            visibility = View.GONE
        }
        rootContainer.addView(loaderView, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.WRAP_CONTENT,
            FrameLayout.LayoutParams.WRAP_CONTENT,
            Gravity.CENTER
        ))

        setContentView(rootContainer)

        val prefs = getPrefs()
        if (prefs.getString("api_key", "").isNullOrEmpty() || prefs.getString("user_id", "").isNullOrEmpty()) {
            showAuthScreen(isInitialSetup = true)
        } else {
            loadMorePosts()
        }
    }

    private fun setupTopBar() {
        val topBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(40, 80, 32, 24)
        }

        val leftBox = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }

        val appTitle = TextView(this).apply {
            text = "PickMe"
            textSize = 24f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.WHITE)
            setShadowLayer(6f, 1f, 2f, Color.BLACK)
        }

        activeSearchBadge = TextView(this).apply {
            textSize = 12f
            setTextColor(Color.parseColor("#FF4081"))
            visibility = View.GONE
            setShadowLayer(4f, 1f, 1f, Color.BLACK)
            setOnClickListener {
                // Нажатие на активный фильтр сбрасывает поиск обратно в рекомендации
                applySearchQuery("")
            }
        }

        leftBox.addView(appTitle)
        leftBox.addView(activeSearchBadge)

        val searchBtn = TextView(this).apply {
            text = "🔍"
            textSize = 20f
            gravity = Gravity.CENTER
            setTextColor(Color.WHITE)
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.parseColor("#66000000"))
            }
            layoutParams = LinearLayout.LayoutParams(116, 116)
            setOnClickListener { showSearchDialog() }
        }

        topBar.addView(leftBox)
        topBar.addView(searchBtn)

        rootContainer.addView(topBar, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT,
            FrameLayout.LayoutParams.WRAP_CONTENT,
            Gravity.TOP
        ))
    }

    private fun showSearchDialog() {
        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(50, 36, 50, 12)
        }

        val searchInput = EditText(this).apply {
            hint = "Введите теги (через пробел)"
            setText(currentSearchQuery)
            setSingleLine(true)
        }

        val hintText = TextView(this).apply {
            text = "Пример: blue_eyes solo\nЧтобы исключить тег, поставьте минус: -ai_generated"
            textSize = 12f
            setTextColor(Color.GRAY)
            setPadding(0, 16, 0, 0)
        }

        layout.addView(searchInput)
        layout.addView(hintText)

        AlertDialog.Builder(this)
            .setTitle("Поиск по тегам")
            .setView(layout)
            .setPositiveButton("Найти") { _, _ ->
                applySearchQuery(searchInput.text.toString().trim())
            }
            .setNeutralButton("Сбросить (Рекомендации)") { _, _ ->
                applySearchQuery("")
            }
            .setNegativeButton("Отмена", null)
            .show()
    }

    private fun applySearchQuery(query: String) {
        currentSearchQuery = query
        if (query.isNotEmpty()) {
            activeSearchBadge.text = "Поиск: $query  ✕"
            activeSearchBadge.visibility = View.VISIBLE
        } else {
            activeSearchBadge.visibility = View.GONE
        }

        posts.clear()
        currentPosition = -1
        adapter.notifyDataSetChanged()
        loadMorePosts()
    }

    // Полноэкранное окно входа/подключения аккаунта без лишних полей
    private fun showAuthScreen(isInitialSetup: Boolean) {
        if (authOverlay != null) return
        val prefs = getPrefs()

        val overlay = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setBackgroundColor(Color.parseColor("#F50D0D10"))
            setPadding(64, 64, 64, 64)
            isClickable = true
            isFocusable = true
        }

        val logoText = TextView(this).apply {
            text = "PickMe"
            textSize = 42f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
        }

        val subtitleText = TextView(this).apply {
            text = "Вход в персональную ленту"
            textSize = 15f
            setTextColor(Color.parseColor("#A0A0AB"))
            gravity = Gravity.CENTER
            setPadding(0, 12, 0, 64)
        }

        fun styleInputField(hintStr: String, initialValue: String, isNumeric: Boolean = false): EditText {
            return EditText(this).apply {
                hint = hintStr
                setText(initialValue)
                setTextColor(Color.WHITE)
                setHintTextColor(Color.parseColor("#6E6E7A"))
                textSize = 16f
                setSingleLine(true)
                if (isNumeric) inputType = InputType.TYPE_CLASS_NUMBER
                setPadding(44, 38, 44, 38)
                background = GradientDrawable().apply {
                    cornerRadius = 32f
                    setColor(Color.parseColor("#1C1C24"))
                    setStroke(2, Color.parseColor("#2E2E3A"))
                }
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply {
                    setMargins(0, 0, 0, 32)
                }
            }
        }

        val userIdInput = styleInputField("User ID", prefs.getString("user_id", "") ?: "", isNumeric = true)
        val apiKeyInput = styleInputField("API Key", prefs.getString("api_key", "") ?: "")

        val continueBtn = TextView(this).apply {
            text = "Войти"
            textSize = 17f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            setPadding(0, 38, 0, 38)
            background = GradientDrawable().apply {
                cornerRadius = 32f
                setColor(Color.parseColor("#FF2E63"))
            }
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                setMargins(0, 16, 0, 24)
            }
            setOnClickListener {
                val uid = userIdInput.text.toString().trim()
                val key = apiKeyInput.text.toString().trim()
                if (uid.isEmpty() || key.isEmpty()) {
                    Toast.makeText(this@MainActivity, "Заполните User ID и API Key", Toast.LENGTH_SHORT).show()
                    return@setOnClickListener
                }
                prefs.edit()
                    .putString("user_id", uid)
                    .putString("api_key", key)
                    .apply()

                rootContainer.removeView(overlay)
                authOverlay = null
                posts.clear()
                adapter.notifyDataSetChanged()
                loadMorePosts()
            }
        }

        val footerNote = TextView(this).apply {
            text = "Ключи сохраняются только локально на вашем устройстве"
            textSize = 12f
            setTextColor(Color.parseColor("#6E6E7A"))
            gravity = Gravity.CENTER
        }

        overlay.addView(logoText)
        overlay.addView(subtitleText)
        overlay.addView(userIdInput)
        overlay.addView(apiKeyInput)
        overlay.addView(continueBtn)
        overlay.addView(footerNote)

        if (!isInitialSetup) {
            val closeBtn = TextView(this).apply {
                text = "Закрыть"
                textSize = 14f
                setTextColor(Color.parseColor("#A0A0AB"))
                gravity = Gravity.CENTER
                setPadding(0, 36, 0, 0)
                setOnClickListener {
                    rootContainer.removeView(overlay)
                    authOverlay = null
                }
            }
            overlay.addView(closeBtn)
        }

        authOverlay = overlay
        rootContainer.addView(overlay, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT,
            FrameLayout.LayoutParams.MATCH_PARENT
        ))
    }

    override fun onPause() {
        super.onPause()
        evaluatePreviousPostEngagement()
        postEnterTimeMs = 0L
        saveSeenHistory()
    }

    override fun onResume() {
        super.onResume()
        if (currentPosition >= 0) {
            postEnterTimeMs = SystemClock.elapsedRealtime()
        }
    }

    private fun getPrefs() = getSharedPreferences("pickme_prefs", Context.MODE_PRIVATE)

    private fun loadSeenHistory() {
        val raw = getPrefs().getString("seen_ids", "") ?: ""
        if (raw.isNotEmpty()) {
            raw.split(",").mapNotNull { it.toLongOrNull() }.forEach { seenPostIds.add(it) }
        }
    }

    private fun saveSeenHistory() {
        val recent = seenPostIds.toList().takeLast(1500).joinToString(",")
        getPrefs().edit().putString("seen_ids", recent).apply()
    }

    private fun evaluatePreviousPostEngagement() {
        if (currentPosition !in posts.indices || postEnterTimeMs == 0L) return

        val elapsedMs = SystemClock.elapsedRealtime() - postEnterTimeMs
        val post = posts[currentPosition]
        seenPostIds.add(post.id)

        if (post.isLiked) return

        val delta = when {
            elapsedMs < 1500L -> -2
            elapsedMs in 4000L..9999L -> 1
            elapsedMs >= 10000L -> 2
            else -> 0
        }

        if (delta != 0) {
            updateTagWeights(post.tags, delta)
        }
    }

    private fun updateTagWeights(tags: List<String>, delta: Int) {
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

    private fun toggleLike(post: PostItem, position: Int, forceLike: Boolean) {
        if (position == RecyclerView.NO_POSITION) return
        if (forceLike && post.isLiked) return

        post.isLiked = if (forceLike) true else !post.isLiked
        // Передаем payload "LIKE_UPDATE", чтобы не перерисовывать картинку и избежать мигания
        adapter.notifyItemChanged(position, "LIKE_UPDATE")

        val delta = if (post.isLiked) 5 else -4
        updateTagWeights(post.tags, delta)
    }

    private fun pickDiverseRecommendedTags(count: Int): List<String> {
        val all = getPrefs().all
        val positiveTags = mutableListOf<Pair<String, Int>>()

        for ((key, value) in all) {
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

    private fun fetchBatchFromApi(
        userId: String,
        apiKey: String,
        targetTag: String?,
        negativeTags: List<String>,
        maxTake: Int,
        ignoreSeenHistory: Boolean = false
    ): List<PostItem> {
        val allTags = mutableListOf<String>()
        if (!targetTag.isNullOrBlank()) allTags.add(targetTag)
        allTags.addAll(negativeTags)

        val encodedTags = URLEncoder.encode(allTags.joinToString(" "), "UTF-8")
        val pid = if (ignoreSeenHistory) Random.nextInt(0, 15) else if (targetTag != null) Random.nextInt(0, 25) else Random.nextInt(0, 60)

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
        val existingIds = posts.map { it.id }.toSet()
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
            val notSeen = ignoreSeenHistory || (id !in seenPostIds)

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
            if (count < 2 || ignoreSeenHistory) {
                diverseResult.add(item)
                ownerCounter[item.owner] = count + 1
                if (diverseResult.size >= maxTake) break
            }
        }

        return diverseResult
    }

    private fun loadMorePosts() {
        val prefs = getPrefs()
        vtem> {
        val allTags = mutableListOf<String>()
        if (baseTags.isNotBlank()) allTags.add(baseTags)
        if (!targetTag.isNullOrBlank()) allTags.add(targetTag)
        allTags.addAll(negativeTags)

        val encodedTags = URLEncoder.encode(allTags.joinToString(" "), "UTF-8")
        val pid = if (targetTag != null) Random.nextInt(0, 25) else Random.nextInt(0, 60)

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
        val existingIds = posts.map { it.id }.toSet()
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

            if (isImage && id !in existingIds && id !in seenPostIds) {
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
            if (count < 2) {
                diverseResult.add(item)
                ownerCounter[item.owner] = count + 1
                if (diverseResult.size >= maxTake) break
            }
        }

        return diverseResult
    }

    private fun loadMorePosts() {
        val prefs = getPrefs()
        val userId = prefs.getString("user_id", "") ?: ""
        val apiKey = prefs.getString("api_key", "") ?: ""
        val baseTags = prefs.getString("base_tags", "") ?: ""

        if (userId.isEmpty() || apiKey.isEmpty()) return

        isLoading = true
        if (posts.isEmpty()) loaderView.visibility = View.VISIBLE

        lifecycleScope.launch(Dispatchers.IO) {
            try {
                val recommendedTags = pickDiverseRecommendedTags(3)
                val negativeTags = getDislikedTags(5)
                val mixedBatch = mutableListOf<PostItem>()

                for (tag in recommendedTags) {
                    runCatching {
                        fetchBatchFromApi(userId, apiKey, baseTags, tag, negativeTags, maxTake = 4)
                    }.onSuccess { batch ->
                        mixedBatch.addAll(batch)
                    }
                }

                val discoveryCount = if (recommendedTags.isEmpty()) 15 else 6
                runCatching {
                    fetchBatchFromApi(userId, apiKey, baseTags, null, negativeTags, maxTake = discoveryCount)
                }.onSuccess { batch ->
                    mixedBatch.addAll(batch)
                }

                val uniqueFinal = mixedBatch
                    .distinctBy { it.id }
                    .shuffled()

                withContext(Dispatchers.Main) {
                    loaderView.visibility = View.GONE
                    isLoading = false
                    if (uniqueFinal.isNotEmpty()) {
                        val startPos = posts.size
                        posts.addAll(uniqueFinal)
                        adapter.notifyItemRangeInserted(startPos, uniqueFinal.size)
                    } else if (posts.isEmpty()) {
                        Toast.makeText(this@MainActivity, "Ничего не найдено. Проверь ключ или теги.", Toast.LENGTH_LONG).show()
                    }
                }
            } catch (e: Exception) {
                withContext(Dispatchers.Main) {
                    loaderView.visibility = View.GONE
                    isLoading = false
                    Toast.makeText(this@MainActivity, "Ошибка загрузки: ${e.message}", Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    private fun saveImageToGallery(post: PostItem) {
        Toast.makeText(this, "Скачиваю оригинал...", Toast.LENGTH_SHORT).show()
        lifecycleScope.launch(Dispatchers.IO) {
            try {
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

                val uri = contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
                    ?: throw Exception("Не удалось создать файл")

                contentResolver.openOutputStream(uri)?.use { out ->
                    inputStream.copyTo(out)
                }

                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    values.clear()
                    values.put(MediaStore.Images.Media.IS_PENDING, 0)
                    contentResolver.update(uri, values, null, null)
                }

                withContext(Dispatchers.Main) {
                    Toast.makeText(this@MainActivity, "Сохранено в Pictures/PickMe ✅", Toast.LENGTH_SHORT).show()
                }
            } catch (e: Exception) {
                withContext(Dispatchers.Main) {
                    Toast.makeText(this@MainActivity, "Ошибка сохранения: ${e.message}", Toast.LENGTH_SHORT).show()
                }
            }
        }
    }
}
