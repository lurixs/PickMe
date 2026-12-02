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
import android.view.ViewGroup
import android.view.inputmethod.InputMethodManager
import android.widget.*
import androidx.activity.OnBackPressedCallback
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
    private lateinit var outerRoot: FrameLayout
    private lateinit var mainPager: ViewPager2
    private lateinit var feedViewPager: ViewPager2
    private lateinit var adapter: FeedAdapter
    private lateinit var loaderView: ProgressBar
    private lateinit var activeSearchBadge: TextView
    private lateinit var errorStateLayout: LinearLayout
    private lateinit var errorTitleText: TextView
    private lateinit var errorActionBtn: TextView
    private lateinit var errorSettingsBtn: TextView

    private lateinit var searchInput: EditText
    private lateinit var recentSearchContainer: LinearLayout
    private lateinit var clearHistoryBtn: TextView

    private lateinit var accountUserIdInput: EditText
    private lateinit var accountApiKeyInput: EditText
    private lateinit var accountStatusText: TextView
    private lateinit var accountSaveBtn: TextView

    private val navButtons = mutableListOf<LinearLayout>()
    private val navIcons = mutableListOf<TextView>()
    private val navLabels = mutableListOf<TextView>()
    private var authOverlay: LinearLayout? = null

    private val posts = mutableListOf<PostItem>()
    private var isLoading = false
    private var loadJob: Job? = null
    private var authJob: Job? = null
    private var currentSearchQuery: String = ""
    private var currentPosition = -1
    private var postEnterTimeMs = 0L

    private class MainPagerAdapter(private val pages: List<View>) :
        RecyclerView.Adapter<MainPagerAdapter.PageViewHolder>() {

        class PageViewHolder(view: View) : RecyclerView.ViewHolder(view)

        override fun getItemCount(): Int = pages.size

        override fun getItemViewType(position: Int): Int = position

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): PageViewHolder {
            val page = pages[viewType]
            page.layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
            return PageViewHolder(page)
        }

        override fun onBindViewHolder(holder: PageViewHolder, position: Int) = Unit
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        repo = FeedRepository(this)
        repo.loadSeenHistory()
        repo.applyDailyDecay()

        outerRoot = FrameLayout(this).apply {
            setBackgroundColor(Color.parseColor("#0D0D10"))
        }

        val mainLayout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }

        val searchPage = buildSearchPage()
        val feedPage = buildFeedPage()
        val accountPage = buildAccountPage()

        mainPager = ViewPager2(this).apply {
            orientation = ViewPager2.ORIENTATION_HORIZONTAL
            offscreenPageLimit = 2
            this.adapter = MainPagerAdapter(listOf(searchPage, feedPage, accountPage))
            setCurrentItem(1, false)
        }

        val bottomBar = buildBottomBar()
        updateBottomBarSelection(1)

        mainPager.registerOnPageChangeCallback(object : ViewPager2.OnPageChangeCallback() {
            override fun onPageSelected(position: Int) {
                super.onPageSelected(position)
                updateBottomBarSelection(position)
                if (position == 1) {
                    if (currentPosition >= 0) postEnterTimeMs = SystemClock.elapsedRealtime()
                } else {
                    evaluateEngagement()
                    postEnterTimeMs = 0L
                    repo.saveSeenHistory()
                }
                if (position != 0 && position != 2) {
                    hideKeyboard()
                }
            }
        })

        mainLayout.addView(mainPager, LinearLayout.LayoutParams(-1, 0, 1f))
        mainLayout.addView(bottomBar, LinearLayout.LayoutParams(-1, -2))
        outerRoot.addView(mainLayout, FrameLayout.LayoutParams(-1, -1))

        setContentView(outerRoot)

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (authOverlay != null) return
                if (mainPager.currentItem != 1) {
                    mainPager.setCurrentItem(1, true)
                } else {
                    isEnabled = false
                    onBackPressedDispatcher.onBackPressed()
                }
            }
        })

        val prefs = repo.getPrefs()
        if (prefs.getString("api_key", "").isNullOrEmpty() || prefs.getString("user_id", "").isNullOrEmpty()) {
            showInitialAuthOverlay()
        } else {
            loadMore()
        }
    }

    private fun buildFeedPage(): FrameLayout {
        val feedContainer = FrameLayout(this).apply {
            setBackgroundColor(Color.BLACK)
        }

        val imageLoader = ImageLoader.Builder(this)
            .components {
                if (Build.VERSION.SDK_INT >= 28) add(ImageDecoderDecoder.Factory())
                else add(GifDecoder.Factory())
            }
            .build()

        feedViewPager = ViewPager2(this).apply {
            orientation = ViewPager2.ORIENTATION_VERTICAL
            offscreenPageLimit = 2
        }

        adapter = FeedAdapter(
            items = posts,
            imageLoader = imageLoader,
            onLikeClick = { post, pos -> toggleLike(post, pos, forceLike = false) },
            onDoubleTapLike = { post, pos -> if (!post.isLiked) toggleLike(post, pos, forceLike = true) },
            onDislikeClick = { post, pos -> toggleDislike(post, pos) },
            onSaveClick = { post -> downloadPost(post) }
        )
        feedViewPager.adapter = adapter

        feedViewPager.registerOnPageChangeCallback(object : ViewPager2.OnPageChangeCallback() {
            override fun onPageSelected(position: Int) {
                super.onPageSelected(position)
                evaluateEngagement()
                currentPosition = position
                postEnterTimeMs = SystemClock.elapsedRealtime()
                if (position >= posts.size - 5 && !isLoading) loadMore()
            }
        })

        feedContainer.addView(feedViewPager, FrameLayout.LayoutParams(-1, -1))
        setupErrorStateView(feedContainer)
        setupTopBar(feedContainer)

        loaderView = ProgressBar(this).apply { visibility = View.GONE }
        feedContainer.addView(loaderView, FrameLayout.LayoutParams(-2, -2, Gravity.CENTER))

        return feedContainer
    }

    private fun buildSearchPage(): ScrollView {
        val scroll = ScrollView(this).apply {
            setBackgroundColor(Color.parseColor("#0D0D10"))
            isFillViewport = true
        }

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(56, 96, 56, 48)
        }

        val title = TextView(this).apply {
            text = "Поиск по тегам"
            textSize = 26f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.WHITE)
            setPadding(0, 0, 0, 12)
        }

        val hint = TextView(this).apply {
            text = "Вводите теги через пробел. Для исключения используйте минус.\nПример: blue_eyes solo -ai_generated"
            textSize = 13f
            setTextColor(Color.parseColor("#9A9AA6"))
            setPadding(0, 0, 0, 32)
        }

        searchInput = EditText(this).apply {
            this.hint = "Введите теги..."
            setText(currentSearchQuery)
            setTextColor(Color.WHITE)
            setHintTextColor(Color.parseColor("#6E6E7A"))
            textSize = 16f
            setSingleLine(true)
            setPadding(40, 34, 40, 34)
            background = GradientDrawable().apply {
                cornerRadius = 28f
                setColor(Color.parseColor("#1C1C24"))
                setStroke(2, Color.parseColor("#2E2E3A"))
            }
            layoutParams = LinearLayout.LayoutParams(-1, -2).apply { setMargins(0, 0, 0, 24) }
        }

        val buttonsRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(-1, -2).apply { setMargins(0, 0, 0, 40) }
        }

        val searchBtn = TextView(this).apply {
            text = "Найти"
            textSize = 16f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            setPadding(0, 32, 0, 32)
            background = GradientDrawable().apply {
                cornerRadius = 28f
                setColor(Color.parseColor("#FF2E63"))
            }
            layoutParams = LinearLayout.LayoutParams(0, -2, 1f).apply { setMargins(0, 0, 16, 0) }
            setOnClickListener {
                val query = searchInput.text.toString().trim()
                hideKeyboard()
                applySearch(query)
                mainPager.setCurrentItem(1, true)
            }
        }

        val resetBtn = TextView(this).apply {
            text = "Сбросить"
            textSize = 15f
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            setPadding(36, 32, 36, 32)
            background = GradientDrawable().apply {
                cornerRadius = 28f
                setColor(Color.parseColor("#1C1C24"))
                setStroke(2, Color.parseColor("#2E2E3A"))
            }
            setOnClickListener {
                searchInput.setText("")
                hideKeyboard()
                applySearch("")
                mainPager.setCurrentItem(1, true)
            }
        }

        buttonsRow.addView(searchBtn)
        buttonsRow.addView(resetBtn)

        val recentHeader = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, 8, 0, 16)
        }

        val recentTitle = TextView(this).apply {
            text = "Недавние запросы"
            textSize = 15f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.parseColor("#C8C8D4"))
            layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
        }

        clearHistoryBtn = TextView(this).apply {
            text = "Очистить"
            textSize = 13f
            setTextColor(Color.parseColor("#8E8E99"))
            setPadding(16, 8, 0, 8)
            setOnClickListener {
                repo.clearSearchHistory()
                refreshSearchHistoryUi()
            }
        }

        recentHeader.addView(recentTitle)
        recentHeader.addView(clearHistoryBtn)

        recentSearchContainer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }

        root.addView(title)
        root.addView(hint)
        root.addView(searchInput)
        root.addView(buttonsRow)
        root.addView(recentHeader)
        root.addView(recentSearchContainer)
        scroll.addView(root)

        refreshSearchHistoryUi()
        return scroll
    }

    private fun refreshSearchHistoryUi() {
        recentSearchContainer.removeAllViews()
        val history = repo.getSearchHistory()
        clearHistoryBtn.visibility = if (history.isEmpty()) View.GONE else View.VISIBLE

        if (history.isEmpty()) {
            val emptyText = TextView(this).apply {
                text = "История поиска пока пуста"
                textSize = 13f
                setTextColor(Color.parseColor("#6E6E7A"))
                setPadding(0, 8, 0, 8)
            }
            recentSearchContainer.addView(emptyText)
            return
        }

        for (item in history) {
            val row = TextView(this).apply {
                text = "🔍  $item"
                textSize = 15f
                setTextColor(Color.WHITE)
                setPadding(36, 28, 36, 28)
                background = GradientDrawable().apply {
                    cornerRadius = 22f
                    setColor(Color.parseColor("#16161D"))
                }
                layoutParams = LinearLayout.LayoutParams(-1, -2).apply { setMargins(0, 0, 0, 14) }
                setOnClickListener {
                    searchInput.setText(item)
                    hideKeyboard()
                    applySearch(item)
                    mainPager.setCurrentItem(1, true)
                }
            }
            recentSearchContainer.addView(row)
        }
    }

    private fun buildAccountPage(): ScrollView {
        val prefs = repo.getPrefs()
        val scroll = ScrollView(this).apply {
            setBackgroundColor(Color.parseColor("#0D0D10"))
            isFillViewport = true
        }

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(56, 96, 56, 48)
        }

        val title = TextView(this).apply {
            text = "Аккаунт"
            textSize = 26f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.WHITE)
            setPadding(0, 0, 0, 8)
        }

        val subtitle = TextView(this).apply {
            text = "Настройки доступа к API и персонализации"
            textSize = 13f
            setTextColor(Color.parseColor("#9A9AA6"))
            setPadding(0, 0, 0, 40)
        }

        val apiSectionTitle = TextView(this).apply {
            text = "Подключение API"
            textSize = 15f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.parseColor("#C8C8D4"))
            setPadding(0, 0, 0, 18)
        }

        accountUserIdInput = styleAuthField("User ID", prefs.getString("user_id", "") ?: "", numeric = true)
        accountApiKeyInput = styleAuthField("API Key", prefs.getString("api_key", "") ?: "")

        accountStatusText = TextView(this).apply {
            textSize = 13f
            setTextColor(Color.parseColor("#FF5252"))
            visibility = View.GONE
            setPadding(0, 0, 0, 20)
        }

        accountSaveBtn = TextView(this).apply {
            text = "Сохранить и проверить"
            textSize = 16f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            setPadding(0, 34, 0, 34)
            background = GradientDrawable().apply {
                cornerRadius = 28f
                setColor(Color.parseColor("#FF2E63"))
            }
            layoutParams = LinearLayout.LayoutParams(-1, -2).apply { setMargins(0, 8, 0, 20) }
            setOnClickListener { saveAccountCredentials() }
        }

        val footerNote = TextView(this).apply {
            text = "Ключи сохраняются только локально на вашем устройстве"
            textSize = 12f
            setTextColor(Color.parseColor("#6E6E7A"))
            setPadding(0, 0, 0, 48)
        }

        val recsTitle = TextView(this).apply {
            text = "Рекомендации"
            textSize = 15f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.parseColor("#C8C8D4"))
            setPadding(0, 0, 0, 18)
        }

        val resetRecsBtn = TextView(this).apply {
            text = "Сбросить веса рекомендаций"
            textSize = 15f
            setTextColor(Color.parseColor("#FF7A99"))
            gravity = Gravity.CENTER
            setPadding(0, 30, 0, 30)
            background = GradientDrawable().apply {
                cornerRadius = 28f
                setColor(Color.parseColor("#1C1C24"))
                setStroke(2, Color.parseColor("#3A242D"))
            }
            setOnClickListener {
                AlertDialog.Builder(this@MainActivity)
                    .setTitle("Сбросить рекомендации?")
                    .setMessage("Оценки тегов и авторов будут очищены. Ключи API сохранятся.")
                    .setPositiveButton("Сбросить") { _, _ ->
                        repo.clearRecommendations()
                        Toast.makeText(this@MainActivity, "Рекомендации сброшены", Toast.LENGTH_SHORT).show()
                        resetAndReloadFeed()
                    }
                    .setNegativeButton("Отмена", null)
                    .show()
            }
        }

        root.addView(title)
        root.addView(subtitle)
        root.addView(apiSectionTitle)
        root.addView(accountUserIdInput)
        root.addView(accountApiKeyInput)
        root.addView(accountStatusText)
        root.addView(accountSaveBtn)
        root.addView(footerNote)
        root.addView(recsTitle)
        root.addView(resetRecsBtn)

        scroll.addView(root)
        return scroll
    }

    private fun saveAccountCredentials() {
        if (authJob?.isActive == true) return
        val uid = accountUserIdInput.text.toString().trim()
        val key = accountApiKeyInput.text.toString().trim()

        if (uid.isEmpty() || key.isEmpty()) {
            accountStatusText.setTextColor(Color.parseColor("#FF5252"))
            accountStatusText.text = "Заполните User ID и API Key"
            accountStatusText.visibility = View.VISIBLE
            return
        }

        accountStatusText.visibility = View.GONE
        accountSaveBtn.text = "Проверка..."
        accountSaveBtn.alpha = 0.7f
        hideKeyboard()

        authJob = lifecycleScope.launch(Dispatchers.IO) {
            try {
                repo.verifyCredentials(uid, key)
                withContext(Dispatchers.Main) {
                    repo.getPrefs().edit().putString("user_id", uid).putString("api_key", key).apply()
                    accountSaveBtn.text = "Сохранить и проверить"
                    accountSaveBtn.alpha = 1f
                    accountStatusText.setTextColor(Color.parseColor("#4CAF50"))
                    accountStatusText.text = "Ключи сохранены и проверены"
                    accountStatusText.visibility = View.VISIBLE
                    resetAndReloadFeed()
                    mainPager.setCurrentItem(1, true)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                withContext(Dispatchers.Main) {
                    accountSaveBtn.text = "Сохранить и проверить"
                    accountSaveBtn.alpha = 1f
                    accountStatusText.setTextColor(Color.parseColor("#FF5252"))
                    accountStatusText.text = formatErrorMessage(e)
                    accountStatusText.visibility = View.VISIBLE
                }
            }
        }
    }

    private fun buildBottomBar(): LinearLayout {
        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setBackgroundColor(Color.parseColor("#121218"))
            setPadding(0, 14, 0, 18)
        }

        val tabs = listOf(
            "🔍" to "Поиск",
            "🔥" to "Лента",
            "👤" to "Аккаунт"
        )

        navButtons.clear()
        navIcons.clear()
        navLabels.clear()

        tabs.forEachIndexed { index, (icon, label) ->
            val iconView = TextView(this).apply {
                text = icon
                textSize = 18f
                gravity = Gravity.CENTER
            }
            val labelView = TextView(this).apply {
                text = label
                textSize = 12f
                gravity = Gravity.CENTER
                setPadding(0, 4, 0, 0)
            }
            val item = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER
                layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
                setPadding(0, 8, 0, 8)
                addView(iconView)
                addView(labelView)
                setOnClickListener { mainPager.setCurrentItem(index, true) }
            }

            navButtons.add(item)
            navIcons.add(iconView)
            navLabels.add(labelView)
            bar.addView(item)
        }

        return bar
    }

    private fun updateBottomBarSelection(selectedIndex: Int) {
        navLabels.forEachIndexed { index, label ->
            val isSelected = index == selectedIndex
            label.setTextColor(
                if (isSelected) Color.parseColor("#FF2E63") else Color.parseColor("#8E8E99")
            )
            label.typeface = if (isSelected) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
            navIcons[index].alpha = if (isSelected) 1f else 0.55f
        }
    }

    private fun setupErrorStateView(parent: FrameLayout) {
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
            setOnClickListener { mainPager.setCurrentItem(2, true) }
        }

        errorStateLayout.addView(errorTitleText)
        errorStateLayout.addView(errorActionBtn)
        errorStateLayout.addView(errorSettingsBtn)
        parent.addView(errorStateLayout, FrameLayout.LayoutParams(-2, -2, Gravity.CENTER))
    }

    private fun setupTopBar(parent: FrameLayout) {
        val topBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(40, 72, 32, 20)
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
            setOnClickListener {
                searchInput.setText("")
                applySearch("")
            }
        }

        leftBox.addView(appTitle)
        leftBox.addView(activeSearchBadge)
        topBar.addView(leftBox)
        parent.addView(topBar, FrameLayout.LayoutParams(-1, -2, Gravity.TOP))
    }

    private fun onLogoClick() {
        if (currentSearchQuery.isNotEmpty()) {
            searchInput.setText("")
            applySearch("")
        } else {
            resetAndReloadFeed()
        }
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

    private fun styleAuthField(hintStr: String, valStr: String, numeric: Boolean = false): EditText {
        return EditText(this).apply {
            hint = hintStr
            setText(valStr)
            setTextColor(Color.WHITE)
            setHintTextColor(Color.parseColor("#6E6E7A"))
            textSize = 16f
            setSingleLine(true)
            if (numeric) inputType = InputType.TYPE_CLASS_NUMBER
            setPadding(44, 36, 44, 36)
            background = GradientDrawable().apply {
                cornerRadius = 28f
                setColor(Color.parseColor("#1C1C24"))
                setStroke(2, Color.parseColor("#2E2E3A"))
            }
            layoutParams = LinearLayout.LayoutParams(-1, -2).apply { setMargins(0, 0, 0, 28) }
        }
    }

    private fun showInitialAuthOverlay() {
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

        val userIdInput = styleAuthField("User ID", prefs.getString("user_id", "") ?: "", numeric = true)
        val apiKeyInput = styleAuthField("API Key", prefs.getString("api_key", "") ?: "")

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
                        accountUserIdInput.setText(uid)
                        accountApiKeyInput.setText(key)
                        outerRoot.removeView(overlay)
                        authOverlay = null
                        hideKeyboard()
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

        authOverlay = overlay
        outerRoot.addView(overlay, FrameLayout.LayoutParams(-1, -1))
    }

    override fun onPause() {
        super.onPause()
        evaluateEngagement()
        postEnterTimeMs = 0L
        repo.saveSeenHistory()
    }

    override fun onResume() {
        super.onResume()
        if (mainPager.currentItem == 1 && currentPosition >= 0) {
            postEnterTimeMs = SystemClock.elapsedRealtime()
        }
    }

    private fun hideKeyboard() {
        val imm = getSystemService(INPUT_METHOD_SERVICE) as? InputMethodManager
        val token = currentFocus?.windowToken ?: outerRoot.windowToken
        imm?.hideSoftInputFromWindow(token, 0)
    }

    private fun evaluateEngagement() {
        if (currentPosition !in posts.indices || postEnterTimeMs == 0L) return
        val elapsedMs = SystemClock.elapsedRealtime() - postEnterTimeMs
        val post = posts[currentPosition]
        repo.seenPostIds.add(post.id)
        if (post.isLiked || post.isDisliked) return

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

        val turningOn = if (forceLike) true else !post.isLiked
        if (turningOn && post.isDisliked) {
            post.isDisliked = false
            repo.updateTagWeights(post.tags, 6)
            repo.updateOwnerWeight(post.owner, 3)
        }

        post.isLiked = turningOn
        adapter.notifyItemChanged(position, "REACTION_UPDATE")
        repo.updateTagWeights(post.tags, if (post.isLiked) 5 else -4)
        repo.updateOwnerWeight(post.owner, if (post.isLiked) 2 else -2)
    }

    private fun toggleDislike(post: PostItem, position: Int) {
        if (position == RecyclerView.NO_POSITION) return

        val turningOn = !post.isDisliked
        if (turningOn && post.isLiked) {
            post.isLiked = false
            repo.updateTagWeights(post.tags, -5)
            repo.updateOwnerWeight(post.owner, -2)
        }

        post.isDisliked = turningOn
        adapter.notifyItemChanged(position, "REACTION_UPDATE")
        repo.updateTagWeights(post.tags, if (post.isDisliked) -6 else 6)
        repo.updateOwnerWeight(post.owner, if (post.isDisliked) -3 else 3)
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

        val querySnapshot = currentSearchQuery
        val isInitialPage = posts.isEmpty()

        loadJob = lifecycleScope.launch(Dispatchers.IO) {
            try {
                val existingIds = posts.map { it.id }.toSet()
                val newItems = repo.loadPosts(userId, apiKey, querySnapshot, existingIds)
                if (newItems.isNotEmpty() && querySnapshot.isNotEmpty() && isInitialPage) {
                    repo.recordSearchInterest(querySnapshot)
                    repo.addSearchHistory(querySnapshot)
                }
                withContext(Dispatchers.Main) {
                    loaderView.visibility = View.GONE
                    isLoading = false
                    if (querySnapshot.isNotEmpty() && newItems.isNotEmpty() && isInitialPage) {
                        refreshSearchHistoryUi()
                    }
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
                repo.updateTagWeights(post.tags, 8)
                repo.updateOwnerWeight(post.owner, 3)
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
