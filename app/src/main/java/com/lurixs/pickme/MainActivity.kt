package com.lurixs.pickme

import android.content.ContentValues
import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.provider.MediaStore
import android.text.TextUtils
import android.view.Gravity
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
    var isLiked: Boolean = false
)

class MainActivity : AppCompatActivity() {

    private lateinit var viewPager: ViewPager2
    private lateinit var adapter: FeedAdapter
    private lateinit var loaderView: ProgressBar
    private val posts = mutableListOf<PostItem>()
    private var isLoading = false

    // Базовые служебные теги, которые не стоит учитывать в рекомендациях
    private val ignoredTags = setOf(
        "highres", "absurdres", "solo", "1girl", "1boy", "female", "male",
        "looking_at_viewer", "simple_background", "white_background", "monochrome",
        "comic", "english_text", "translated", "tagme", "animated", "sound"
    )

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        // Настройка Coil с поддержкой GIF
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
            onLikeClick = { post, position -> toggleLike(post, position) },
            onSaveClick = { post -> saveImageToGallery(post) },
            onSettingsClick = { showApiDialog() }
        )
        viewPager.adapter = adapter

        viewPager.registerOnPageChangeCallback(object : ViewPager2.OnPageChangeCallback() {
            override fun onPageSelected(position: Int) {
                super.onPageSelected(position)
                // Подгружаем новую пачку, когда до конца осталось 4 картинки
                if (position >= posts.size - 4 && !isLoading) {
                    loadMorePosts()
                }
            }
        })

        loaderView = ProgressBar(this).apply {
            visibility = View.GONE
        }

        val loaderParams = FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.WRAP_CONTENT,
            FrameLayout.LayoutParams.WRAP_CONTENT,
            Gravity.CENTER
        )

        root.addView(viewPager, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT,
            FrameLayout.LayoutParams.MATCH_PARENT
        ))
        root.addView(loaderView, loaderParams)

        setContentView(root)

        val prefs = getPrefs()
        if (prefs.getString("api_key", "").isNullOrEmpty() || prefs.getString("user_id", "").isNullOrEmpty()) {
            showApiDialog()
        } else {
            loadMorePosts()
        }
    }

    private fun getPrefs() = getSharedPreferences("pickme_prefs", Context.MODE_PRIVATE)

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
            .setMessage("Данные сохраняются только локально на твоем телефоне.")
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

    private fun toggleLike(post: PostItem, position: Int) {
        post.isLiked = !post.isLiked
        adapter.notifyItemChanged(position)

        val prefs = getPrefs()
        val editor = prefs.edit()
        val delta = if (post.isLiked) 2 else -1

        for (tag in post.tags) {
            if (tag.length > 2 && tag !in ignoredTags) {
                val key = "tag_score_$tag"
                val current = prefs.getInt(key, 0)
                val updated = (current + delta).coerceAtLeast(0)
                if (updated == 0) editor.remove(key) else editor.putInt(key, updated)
            }
        }
        editor.apply()

        if (post.isLiked) {
            Toast.makeText(this, "Учтено в рекомендациях ❤️", Toast.LENGTH_SHORT).show()
        }
    }

    private fun pickRecommendedTag(): String? {
        val all = getPrefs().all
        val weightedTags = mutableListOf<Pair<String, Int>>()

        for ((key, value) in all) {
            if (key.startsWith("tag_score_") && value is Int && value > 0) {
                val tag = key.removePrefix("tag_score_")
                weightedTags.add(tag to value)
            }
        }

        if (weightedTags.isEmpty()) return null

        // С вероятностью 75% выбираем тег из понравившихся, 25% — исследование нового
        if (Random.nextInt(100) >= 75) return null

        val totalWeight = weightedTags.sumOf { it.second }
        var randomPoint = Random.nextInt(totalWeight)
        for ((tag, weight) in weightedTags) {
            randomPoint -= weight
            if (randomPoint < 0) return tag
        }
        return weightedTags.first().first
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
                val recommendedTag = pickRecommendedTag()
                val queryTags = listOfNotNull(
                    baseTags.takeIf { it.isNotBlank() },
                    recommendedTag
                ).joinToString(" ")

                val encodedTags = URLEncoder.encode(queryTags, "UTF-8")
                // Берем случайную из первых 15 страниц по тегу, чтобы лента не повторялась
                val pid = if (recommendedTag != null) Random.nextInt(0, 10) else Random.nextInt(0, 30)

                val urlString = "https://api.rule34.xxx/index.php?page=dapi&s=post&q=index&json=1&limit=20&pid=$pid&user_id=$userId&api_key=$apiKey&tags=$encodedTags"
                val connection = (URL(urlString).openConnection() as HttpURLConnection).apply {
                    requestMethod = "GET"
                    setRequestProperty("User-Agent", "PickMeAndroidApp/1.0")
                    connectTimeout = 10000
                    readTimeout = 10000
                }

                val responseText = connection.inputStream.bufferedReader().use { it.readText() }
                val newItems = mutableListOf<PostItem>()

                if (responseText.trim().startsWith("[")) {
                    val jsonArray = JSONArray(responseText)
                    val existingIds = posts.map { it.id }.toSet()

                    for (i in 0 until jsonArray.length()) {
                        val obj = jsonArray.getJSONObject(i)
                        val id = obj.optLong("id")
                        val fileUrl = obj.optString("file_url")
                        val sampleUrl = obj.optString("sample_url").ifEmpty { fileUrl }
                        val tagsRaw = obj.optString("tags")

                        // Фильтруем видео (mp4/webm), оставляем картинки и gif
                        val lower = fileUrl.lowercase()
                        if (id !in existingIds && (lower.endsWith(".jpg") || lower.endsWith(".jpeg") || lower.endsWith(".png") || lower.endsWith(".gif"))) {
                            newItems.add(
                                PostItem(
                                    id = id,
                                    fileUrl = fileUrl,
                                    sampleUrl = sampleUrl,
                                    tags = tagsRaw.split(" ").filter { it.isNotBlank() }
                                )
                            )
                        }
                    }
                }

                newItems.shuffle()

                withContext(Dispatchers.Main) {
                    loaderView.visibility = View.GONE
                    isLoading = false
                    if (newItems.isNotEmpty()) {
                        val startPos = posts.size
                        posts.addAll(newItems)
                        adapter.notifyItemRangeInserted(startPos, newItems.size)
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
            scaleType = ImageView.ScaleType.FIT_CENTER
        }
        container.addView(imageView, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT,
            FrameLayout.LayoutParams.MATCH_PARENT
        ))

        // Подпись с тегами внизу слева
        val tagsText = TextView(context).apply {
            setTextColor(Color.WHITE)
            textSize = 13f
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
            setShadowLayer(4f, 1f, 1f, Color.BLACK)
        }
        val tagsParams = FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT,
            FrameLayout.LayoutParams.WRAP_CONTENT,
            Gravity.BOTTOM or Gravity.START
        ).apply {
            setMargins(36, 0, 180, 64)
        }
        container.addView(tagsText, tagsParams)

        // Правая панель кнопок в стиле TikTok
        val rightPanel = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
        }

        fun createCircleButton(iconText: String): TextView {
            return TextView(context).apply {
                text = iconText
                textSize = 24f
                gravity = Gravity.CENTER
                setTextColor(Color.WHITE)
                background = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setColor(Color.parseColor("#66000000"))
                }
                layoutParams = LinearLayout.LayoutParams(130, 130).apply {
                    setMargins(0, 16, 0, 16)
                }
            }
        }

        val likeBtn = createCircleButton("🤍")
        val saveBtn = createCircleButton("⬇️")
        val settingsBtn = createCircleButton("⚙️")

        rightPanel.addView(likeBtn)
        rightPanel.addView(saveBtn)
        rightPanel.addView(settingsBtn)

        val panelParams = FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.WRAP_CONTENT,
            FrameLayout.LayoutParams.WRAP_CONTENT,
            Gravity.BOTTOM or Gravity.END
        ).apply {
            setMargins(0, 0, 28, 72)
        }
        container.addView(rightPanel, panelParams)

        return PostViewHolder(container, imageView, tagsText, likeBtn, saveBtn, settingsBtn)
    }

    override fun onBindViewHolder(holder: PostViewHolder, position: Int) {
        val item = items[position]

        // Грузим превью/оригинал (для GIF берем сразу fileUrl)
        val urlToLoad = if (item.fileUrl.endsWith(".gif", ignoreCase = true)) item.fileUrl else item.sampleUrl
        holder.imageView.load(urlToLoad, imageLoader) {
            crossfade(true)
        }

        holder.tagsText.text = item.tags.take(8).joinToString("  ") { "#$it" }
        holder.likeBtn.text = if (item.isLiked) "❤️" else "🤍"

        holder.likeBtn.setOnClickListener { onLikeClick(item, holder.bindingAdapterPosition) }
        holder.saveBtn.setOnClickListener { onSaveClick(item) }
        holder.settingsBtn.setOnClickListener { onSettingsClick() }
    }

    override fun getItemCount(): Int = items.size
}
