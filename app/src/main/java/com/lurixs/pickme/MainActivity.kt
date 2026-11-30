package com.lurixs.pickme

import android.content.ContentValues
import android.content.Context
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.os.SystemClock
import android.provider.MediaStore
import android.text.TextUtils
import android.view.GestureDetector
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.*
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.RecyclerView
import androidx.viewpager2.widget.ViewPager2
import coil.ImageLoader
import coil.decode.GifDecoder
import coil.decode.ImageDecoderDecoder
import coil.load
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

    private lateinit var viewPager: ViewPager2
    private lateinit var adapter: FeedAdapter
    private lateinit var loaderView: ProgressBar
    private val posts = mutableListOf<PostItem>()
    private val seenPostIds = mutableSetOf<Long>()
    private var isLoading = false

    // Трекинг времени просмотра текущего поста
    private var currentPosition = -1
    private var postEnterTimeMs = 0L

    // Общие системные/базовые теги, которые не описывают конкретный сюжет или стиль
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

        val root = FrameLayout(this).apply {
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
            onSettingsClick = { showApiDialog() }
        )
        viewPager.adapter = adapter

        viewPager.registerOnPageChangeCallback(object : ViewPager2.OnPageChangeCallback() {
            override fun onPageSelected(position: Int) {
                super.onPageSelected(position)

                // Фиксируем время, проведенное на предыдущем фото, перед переходом на новое
                evaluatePreviousPostEngagement()

                currentPosition = position
                postEnterTimeMs = SystemClock.elapsedRealtime()

                if (position >= posts.size - 5 && !isLoading) {
                    loadMorePosts()
                }
            }
        })

        loaderView = ProgressBar(this).apply {
            visibility = View.GONE
        }

        root.addView(viewPager, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT,
            FrameLayout.LayoutParams.MATCH_PARENT
        ))
        root.addView(loaderView, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.WRAP_CONTENT,
            FrameLayout.LayoutParams.WRAP_CONTENT,
            Gravity.CENTER
        ))

        setContentView(root)

        val prefs = getPrefs()
        if (prefs.getString("api_key", "").isNullOrEmpty() || prefs.getString("user_id", "").isNullOrEmpty()) {
            showApiDialog()
        } else {
            loadMorePosts()
        }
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
        // Храним последние 1500 просмотренных ID, чтобы посты не повторялись
        val recent = seenPostIds.toList().takeLast(1500).joinToString(",")
        getPrefs().edit().putString("seen_ids", recent).apply()
    }

    // Оценка вовлеченности: долгий просмотр поднимает теги, быстрый пропуск — опускает
    private fun evaluatePreviousPostEngagement() {
        if (currentPosition !in posts.indices || postEnterTimeMs == 0L) return

        val elapsedMs = SystemClock.elapsedRealtime() - postEnterTimeMs
        val post = posts[currentPosition]
        seenPostIds.add(post.id)

        // Если пост лайкнули, баллы уже начислены при лайке
        if (post.isLiked) return

        val delta = when {
            elapsedMs < 1500L -> -2   // Быстро пролистнул (< 1.5 сек) — понижаем приоритет этих тегов
            elapsedMs in 4000L..9999L -> 1 // Задержался (4-10 сек) — легкий интерес
            elapsedMs >= 10000L -> 2  // Долго рассматривал (> 10 сек) — явный интерес
            else -> 0                 // Обычный беглый просмотр (1.5-4 сек) — нейтрально
        }

        if (delta != 0) {
            updateTagWeights(post.tags, delta)
        }
    }

    private fun updateTagWeights(tags: List<String>, delta: Int) {
        val prefs = getPrefs()
        val editor = prefs.edit()

        // Берем только содержательные теги (исключаем слишком короткие и общие)
        val meaningfulTags = tags.filter { it.length > 2 && it !in genericTags }
        // Ограничиваем до 12 случайных тегов поста, чтобы один пост не перекашивал весь профиль
        val targetTags = if (meaningfulTags.size > 12) meaningfulTags.shuffled().take(12) else meaningfulTags

        for (tag in targetTags) {
            val key = "tag_score_$tag"
            val current = prefs.getInt(key, 0)
            // Допускаем уход в небольшой минус (-10), чтобы нелюбимые теги подавлялись
            val updated = (current + delta).coerceIn(-10, 40)
            if (updated == 0) editor.remove(key) else editor.putInt(key, updated)
        }
        editor.apply()
    }

    private fun showApiDialog() {
        val prefs = getPrefs()
        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(50, 40, 50, 10)
        }

        val userIdInput = EditText(this).apply {
            hint = "User ID (например: 1234567)"
            setText(prefs.getString("user_id", ""))
        }

        val apiKeyInput = EditText(this).apply {
            hint = "API Key"
            setText(prefs.getString("api_key", ""))
        }

        val customTagsInput = EditText(this).apply {
            hint = "Обязательные теги (необязательно, например: -ai_generated)"
            setText(prefs.getString("base_tags", ""))
        }

        layout.addView(userIdInput)
        layout.addView(apiKeyInput)
        layout.addView(customTagsInput)

        AlertDialog.Builder(this)
            .setTitle("Настройки API")
            .setMessage("Данные и история просмотров хранятся только локально на телефоне.")
            .setView(layout)
            .setCancelable(false)
            .setPositiveButton("Сохранить и загрузить") { _, _ ->
                prefs.edit()
                    .putString("user_id", userIdInput.text.toString().trim())
                    .putString("api_key", apiKeyInput.text.toString().trim())
                    .putString("base_tags", customTagsInput.text.toString().trim())
                    .apply()
                posts.clear()
                adapter.notifyDataSetChanged()
                loadMorePosts()
            }
            .setNegativeButton("Отмена", null)
            .show()
    }

    private fun toggleLike(post: PostItem, position: Int, forceLike: Boolean) {
        if (position == RecyclerView.NO_POSITION) return
        if (forceLike && post.isLiked) return

        post.isLiked = if (forceLike) true else !post.isLiked
        adapter.notifyItemChanged(position)

        val delta = if (post.isLiked) 5 else -4
        updateTagWeights(post.tags, delta)
    }

    // Выбираем до 3 разных любимых тегов для микса в одной пачке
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

    // Получаем теги с отрицательным весом, чтобы исключать их из выдачи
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
        baseTags: String,
        targetTag: String?,
        negativeTags: List<String>,
        maxTake: Int
    ): List<PostItem> {
        val allTags = mutableListOf<String>()
        if (baseTags.isNotBlank()) allTags.add(baseTags)
        if (!targetTag.isNullOrBlank()) allTags.add(targetTag)
        allTags.addAll(negativeTags)

        val encodedTags = URLEncoder.encode(allTags.joinToString(" "), "UTF-8")
        // Берем более широкий разброс страниц, чтобы не застревать на свежих дублях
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

        // Фильтр разнообразия: не берем больше 2 постов одного автора/загрузчика в одну пачку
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

                // 1. Подтягиваем по 4 поста по разным понравившимся тегам (для разнообразия тем)
                for (tag in recommendedTags) {
                    runCatching {
                        fetchBatchFromApi(userId, apiKey, baseTags, tag, negativeTags, maxTake = 4)
                    }.onSuccess { batch ->
                        mixedBatch.addAll(batch)
                    }
                }

                // 2. Добиваем пачку случайными свежими постами из общей ленты (исследование нового)
                val discoveryCount = if (recommendedTags.isEmpty()) 15 else 6
                runCatching {
                    fetchBatchFromApi(userId, apiKey, baseTags, null, negativeTags, maxTake = discoveryCount)
                }.onSuccess { batch ->
                    mixedBatch.addAll(batch)
                }

                // Убираем возможные пересечения между запросами и перемешиваем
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

class FeedAdapter(
    private val items: List<PostItem>,
    private val imageLoader: ImageLoader,
    private val onLikeClick: (PostItem, Int) -> Unit,
    private val onDoubleTapLike: (PostItem, Int) -> Unit,
    private val onSaveClick: (PostItem) -> Unit,
    private val onSettingsClick: () -> Unit
) : RecyclerView.Adapter<FeedAdapter.PostViewHolder>() {

    class PostViewHolder(
        val container: FrameLayout,
        val imageView: ImageView,
        val tagsText: TextView,
        val likeBtn: TextView,
        val saveBtn: TextView,
        val settingsBtn: TextView
    ) : RecyclerView.ViewHolder(container)

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): PostViewHolder {
        val context = parent.context
        val container = FrameLayout(context).apply {
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
            setBackgroundColor(Color.BLACK)
        }

        val imageView = ImageView(context).apply {
            scaleType = ImageVie
