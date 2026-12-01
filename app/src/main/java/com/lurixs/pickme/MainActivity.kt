package com.lurixs.pickme

import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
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
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class MainActivity : AppCompatActivity() {

    private lateinit var repo: FeedRepository
    private lateinit var rootContainer: FrameLayout
    private lateinit var viewPager: ViewPager2
    private lateinit var adapter: FeedAdapter
    private lateinit var loaderView: ProgressBar
    private lateinit var activeSearchBadge: TextView
    private lateinit var errorStateLayout: LinearLayout
    private lateinit var errorTitleText: TextView
    private lateinit var errorActionBtn: TextView
    private lateinit var errorSettingsBtn: TextView
    private var authOverlay: LinearLayout? = null

    private val posts = mutableListOf<PostItem>()
    private var isLoading = false
    private var loadJob: Job? = null
    private var authJob: Job? = null
    private var currentSearchQuery: String = ""
    private var currentPosition = -1
    private var postEnterTimeMs = 0L

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        repo = FeedRepository(this)
        repo.loadSeenHistory()

        val imageLoader = ImageLoader.Builder(this)
            .components {
                if (Build.VERSION.SDK_INT >= 28) add(ImageDecoderDecoder.Factory())
                else add(GifDecoder.Factory())
            }
            .build()

        rootContainer = FrameLayout(this).apply { setBackgroundColor(Color.BLACK) }

        viewPager = ViewPager2(this).apply {
            orientation = ViewPager2.ORIENTATION_VERTICAL
            offscreenPageLimit = 2
        }

        adapter = FeedAdapter(
            items = posts,
            imageLoader = imageLoader,
            onLikeClick = { post, pos -> toggleLike(post, pos, forceLike = false) },
            onDoubleTapLike = { post, pos -> if (!post.isLiked) toggleLike(post, pos, forceLike = true) },
            onSaveClick = { post -> downloadPost(post) },
            onSettingsClick = { showAuthScreen(isInitialSetup = false) }
        )
        viewPager.adapter = adapter

        viewPager.registerOnPageChangeCallback(object : ViewPager2.OnPageChangeCallback() {
            override fun onPageSelected(position: Int) {
                super.onPageSelected(position)
                evaluateEngagement()
                currentPosition = position
                postEnterTimeMs = SystemClock.elapsedRealtime()
                if (position >= posts.size - 5 && !isLoading) loadMore()
            }
        })

        rootContainer.addView(viewPager, FrameLayout.LayoutParams(-1, -1))
        setupErrorStateView()
        setupTopBar()

        loaderView = ProgressBar(this).apply { visibility = View.GONE }
        rootContainer.addView(loaderView, FrameLayout.LayoutParams(-2, -2, Gravity.CENTER))

        setContentView(rootContainer)

        val prefs = repo.getPrefs()
        if (prefs.getString("api_key", "").isNullOrEmpty() || prefs.getString("user_id", "").isNullOrEmpty()) {
            showAuthScreen(isInitialSetup = true)
        } else {
            loadMore()
        }
    }

    private fun setupErrorStateView() {
        errorStateLayout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(64, 48, 64, 48)
            visibility = View.GONE
        }

        errorTitleText = TextView(this).apply {
            textSize = 16f
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            setPadding(0, 0, 0, 32)
        }

        errorActionBtn = TextView(this).apply {
            text = "Повторить"
            textSize = 15f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            setPadding(56, 26, 56, 26)
            background = GradientDrawable().apply {
                cornerRadius = 32f
                setColor(Color.parseColor("#FF2E63"))
            }
            setOnClickListener { loadMore() }
        }

        errorSettingsBtn = TextView(this).apply {
            text = "Изменить User ID / API Key"
            textSize = 14f
            setTextColor(Color.parseColor("#A0A0AB"))
            gravity = Gravity.CENTER
            setPadding(32, 28, 32, 12)
            visibility = View.GONE
            setOnClickListener { showAuthScreen(isInitialSetup = false) }
        }

        errorStateLayout.addView(errorTitleText)
        errorStateLayout.addView(errorActionBtn)
        errorStateLayout.addView(errorSettingsBtn)
        rootContainer.addView(errorStateLayout, FrameLayout.LayoutParams(-2, -2, Gravity.CENTER))
    }

    private fun setupTopBar() {
        val topBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(40, 80, 32, 24)
        }

        val leftBox = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
        }

        val appTitle = TextView(this).apply {
            text = "PickMe"
            textSize = 24f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.WHITE)
            setShadowLayer(6f, 1f, 2f, Color.BLACK)
            setPadding(0, 4, 24, 4)
            isClickable = true
            isFocusable = true
            setOnClickListener { onLogoClick() }
        }

        activeSearchBadge = TextView(this).apply {
            textSize = 12f
            setTextColor(Color.parseColor("#FF4081"))
            visibility = View.GONE
            setShadowLayer(4f, 1f, 1f, Color.BLACK)
            setOnClickListener { applySearch("") }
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
        rootContainer.addView(topBar, FrameLayout.LayoutParams(-1, -2, Gravity.TOP))
    }

    private fun onLogoClick() {
        if (currentSearchQuery.isNotEmpty()) {
            applySearch("")
            Toast.makeText(this, "Поиск сброшен, обновляю ленту", Toast.LENGTH_SHORT).show()
        } else {
            resetAndReloadFeed()
            Toast.makeText(this, "Обновляю ленту...", Toast.LENGTH_SHORT).show()
        }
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
            text = "Пример: blue_eyes solo\nИсключить тег: -ai_generated"
            textSize = 12f
            setTextColor(Color.GRAY)
            setPadding(0, 16, 0, 0)
        }
        layout.addView(searchInput)
        layout.addView(hintText)

        AlertDialog.Builder(this)
            .setTitle("Поиск по тегам")
            .setView(layout)
            .setPositiveButton("Найти") { _, _ -> applySearch(searchInput.text.toString().trim()) }
            .setNeutralButton("Сбросить") { _, _ -> applySearch("") }
            .setNegativeButton("Отмена", null)
            .show()
    }

    private fun applySearch(query: String) {
        currentSearchQuery = query
        if (query.isNotEmpty()) {
            activeSearchBadge.text = "Поиск: $query  ✕"
            activeSearchBadge.visibility = View.VISIBLE
        } else {
            activeSearchBadge.visibility = View.GONE
        }
        resetAndReloadFeed()
    }

    private fun resetAndReloadFeed() {
        evaluateEngagement()
        repo.saveSeenHistory()
        posts.clear()
        currentPosition = -1
        postEnterTimeMs = 0L
        adapter.notifyDataSetChanged()
        loadMore()
    }

    private fun showAuthScreen(isInitialSetup: Boolean) {
        if (authOverlay != null) return
        val prefs = repo.getPrefs()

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

        fun styleField(hintStr: String, valStr: String, numeric: Boolean = false): EditText {
            return EditText(this).apply {
                hint = hintStr
                setText(valStr)
                setTextColor(Color.WHITE)
                setHintTextColor(Color.parseColor("#6E6E7A"))
                textSize = 16f
                setSingleLine(true)
                if (numeric) inputType = InputType.TYPE_CLASS_NUMBER
                setPadding(44, 38, 44, 38)
                background = GradientDrawable().apply {
                    cornerRadius = 32f
                    setColor(Color.parseColor("#1C1C24"))
                    setStroke(2, Color.parseColor("#2E2E3A"))
                }
                layoutParams = LinearLayout.LayoutParams(-1, -2).apply { setMargins(0, 0, 0, 32) }
            }
        }

        val userIdInput = styleField("User ID", prefs.getString("user_id", "") ?: "", numeric = true)
        val apiKeyInput = styleField("API Key", prefs.getString("api_key", "") ?: "")

        val authStatusText = TextView(this).apply {
            textSize = 13f
            setTextColor(Color.parseColor("#FF5252"))
            gravity = Gravity.CENTER
            visibility = View.GONE
            setPadding(0, 0, 0, 20)
        }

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
            layoutParams = LinearLayout.LayoutParams(-1, -2).apply { setMargins(0, 16, 0, 24) }
        }

        continueBtn.setOnClickListener {
            if (authJob?.isActive == true) return@setOnClickListener

            val uid = userIdInput.text.toString().trim()
            val key = apiKeyInput.text.toString().trim()
            if (uid.isEmpty() || key.isEmpty()) {
                authStatusText.text = "Заполните User ID и API Key"
                authStatusText.visibility = View.VISIBLE
                return@setOnClickListener
            }

            authStatusText.visibility = View.GONE
            continueBtn.text = "Проверка..."
            continueBtn.alpha = 0.7f

            authJob = lifecycleScope.launch(Dispatchers.IO) {
                try {
                    repo.verifyCredentials(uid, key)
                    withContext(Dispatchers.Main) {
                        prefs.edit().putString("user_id", uid).putString("api_key", key).apply()
                        rootContainer.removeView(overlay)
                        authOverlay = null
                        resetAndReloadFeed()
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    withContext(Dispatchers.Main) {
                        continueBtn.text = "Войти"
                        continueBtn.alpha = 1f
                        authStatusText.text = formatErrorMessage(e)
                        authStatusText.visibility = View.VISIBLE
                    }
                }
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
        overlay.addView(authStatusText)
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
                    authJob?.cancel()
                    rootContainer.removeView(overlay)
                    authOverlay = null
                }
            }
            overlay.addView(closeBtn)
        }

        authOverlay = overlay
        rootContainer.addView(overlay, FrameLayout.LayoutParams(-1, -1))
    }

    override fun onPause() {
        super.onPause()
        evaluateEngagement()
        postEnterTimeMs = 0L
        repo.saveSeenHistory()
    }

    override fun onResume() {
        super.onResume()
        if (currentPosition >= 0) postEnterTimeMs = SystemClock.elapsedRealtime()
    }

    private fun evaluateEngagement() {
        if (currentPosition !in posts.indices || postEnterTimeMs == 0L) return
        val elapsedMs = SystemClock.elapsedRealtime() - postEnterTimeMs
        val post = posts[currentPosition]
        repo.seenPostIds.add(post.id)
        if (post.isLiked) return

        val delta = when {
            elapsedMs < 1500L -> -2
            elapsedMs in 4000L..9999L -> 1
            elapsedMs >= 10000L -> 2
            else -> 0
        }
        if (delta != 0) repo.updateTagWeights(post.tags, delta)
    }

    private fun toggleLike(post: PostItem, position: Int, forceLike: Boolean) {
        if (position == RecyclerView.NO_POSITION) return
        if (forceLike && post.isLiked) return
        post.isLiked = if (forceLike) true else !post.isLiked
        adapter.notifyItemChanged(position, "LIKE_UPDATE")
        repo.updateTagWeights(post.tags, if (post.isLiked) 5 else -4)
    }

    private fun formatErrorMessage(e: Throwable): String {
        return when (e) {
            is AuthException -> e.message ?: "Неверный User ID или API Key"
            is NetworkException -> e.message ?: "Нет подключения к интернету"
            is ApiException -> e.message ?: "Ошибка сервера"
            else -> "Ошибка: ${e.message ?: "неизвестная ошибка"}"
        }
    }

    private fun loadMore() {
        val prefs = repo.getPrefs()
        val userId = prefs.getString("user_id", "") ?: ""
        val apiKey = prefs.getString("api_key", "") ?: ""
        if (userId.isEmpty() || apiKey.isEmpty()) return

        loadJob?.cancel()
        isLoading = true
        errorStateLayout.visibility = View.GONE
        if (posts.isEmpty()) loaderView.visibility = View.VISIBLE

        loadJob = lifecycleScope.launch(Dispatchers.IO) {
            try {
                val existingIds = posts.map { it.id }.toSet()
                val newItems = repo.loadPosts(userId, apiKey, currentSearchQuery, existingIds)
                withContext(Dispatchers.Main) {
                    loaderView.visibility = View.GONE
                    isLoading = false
                    if (newItems.isNotEmpty()) {
                        val start = posts.size
                        posts.addAll(newItems)
                        adapter.notifyItemRangeInserted(start, newItems.size)
                    } else if (posts.isEmpty()) {
                        errorTitleText.text = "Ничего не найдено"
                        errorActionBtn.text = "Обновить"
                        errorSettingsBtn.visibility = View.GONE
                        errorStateLayout.visibility = View.VISIBLE
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                withContext(Dispatchers.Main) {
                    loaderView.visibility = View.GONE
                    isLoading = false
                    val message = formatErrorMessage(e)
                    if (posts.isEmpty()) {
                        errorTitleText.text = message
                        errorActionBtn.text = "Повторить"
                        errorSettingsBtn.visibility = if (e is AuthException) View.VISIBLE else View.GONE
                        errorStateLayout.visibility = View.VISIBLE
                    } else {
                        Toast.makeText(this@MainActivity, message, Toast.LENGTH_LONG).show()
                    }
                }
            }
        }
    }

    private fun downloadPost(post: PostItem) {
        Toast.makeText(this, "Скачиваю...", Toast.LENGTH_SHORT).show()
        lifecycleScope.launch(Dispatchers.IO) {
            try {
                repo.saveImageToGallery(post)
                withContext(Dispatchers.Main) {
                    Toast.makeText(this@MainActivity, "Сохранено в Pictures/PickMe ✅", Toast.LENGTH_SHORT).show()
                }
            } catch (e: Exception) {
                withContext(Dispatchers.Main) {
                    Toast.makeText(this@MainActivity, formatErrorMessage(e), Toast.LENGTH_LONG).show()
                }
            }
        }
    }
}
