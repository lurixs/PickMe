package com.lurixs.pickme

import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.text.InputType
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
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
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.abs

class MainActivity : AppCompatActivity() {

    private lateinit var repo: FeedRepository
    private lateinit var imageLoader: ImageLoader
    private lateinit var outerRoot: FrameLayout
    private lateinit var mainPager: ViewPager2

    private lateinit var feedViewPager: ViewPager2
    private lateinit var feedAdapter: FeedAdapter
    private lateinit var feedLoaderView: ProgressBar
    private lateinit var feedErrorViews: FeedErrorViews

    private lateinit var searchInput: EditText
    private lateinit var searchClearBtn: ImageView
    private lateinit var searchHistoryScroll: ScrollView
    private lateinit var recentSearchContainer: LinearLayout
    private lateinit var clearHistoryBtn: TextView
    private lateinit var searchResultsContainer: FrameLayout
    private lateinit var searchViewPager: ViewPager2
    private lateinit var searchAdapter: FeedAdapter
    private lateinit var searchLoaderView: ProgressBar
    private lateinit var searchErrorViews: FeedErrorViews

    private lateinit var accountUserIdInput: EditText
    private lateinit var accountApiKeyInput: EditText
    private lateinit var accountStatusText: TextView
    private lateinit var accountSaveBtn: TextView

    private val navIcons = mutableListOf<ImageView>()
    private val navLabels = mutableListOf<TextView>()
    private var authOverlay: LinearLayout? = null
    private var startupSplashOverlay: LinearLayout? = null
    private var isSplashActive = false
    private var splashTimeoutJob: Job? = null

    private val feedPosts = mutableListOf<PostItem>()
    private val searchPosts = mutableListOf<PostItem>()
    private var isFeedLoading = false
    private var isSearchLoading = false
    private var feedLoadJob: Job? = null
    private var searchLoadJob: Job? = null
    private var authJob: Job? = null
    private var currentSearchQuery: String = ""
    private var currentPosition = -1
    private var postEnterTimeMs = 0L

    private data class FeedErrorViews(
        val container: LinearLayout,
        val titleText: TextView,
        val actionBtn: TextView,
        val settingsBtn: TextView
    )

    private class IntentionalSwipeWrapper(context: Context) : FrameLayout(context) {
        private val verticalSlopPx = 12f * context.resources.displayMetrics.density
        private val horizontalCheckPx = 16f * context.resources.displayMetrics.density
        private var startX = 0f
        private var startY = 0f
        private var decided = false

        override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    startX = ev.rawX
                    startY = ev.rawY
                    decided = false
                    parent?.requestDisallowInterceptTouchEvent(false)
                }
                MotionEvent.ACTION_MOVE -> {
                    if (!decided) {
                        val dx = abs(ev.rawX - startX)
                        val dy = abs(ev.rawY - startY)
                        if (dy > verticalSlopPx && dy > dx) {
                            decided = true
                            parent?.requestDisallowInterceptTouchEvent(true)
                        } else if (dx > horizontalCheckPx) {
                            decided = true
                            if (dx <= dy * 1.6f) {
                                parent?.requestDisallowInterceptTouchEvent(true)
                            }
                        }
                    }
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    decided = false
                    parent?.requestDisallowInterceptTouchEvent(false)
                }
            }
            return super.dispatchTouchEvent(ev)
        }
    }

    private class MainPagerAdapter(private val pages: List<View>) :
        RecyclerView.Adapter<MainPagerAdapter.PageViewHolder>() {

        class PageViewHolder(view: View) : RecyclerView.ViewHolder(view)

        override fun getItemCount(): Int = pages.size

        override fun getItemViewType(position: Int): Int = position

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): PageViewHolder {
            val wrapper = IntentionalSwipeWrapper(parent.context).apply {
                layoutParams = ViewGroup.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT
                )
                val page = pages[viewType]
                (page.parent as? ViewGroup)?.removeView(page)
                addView(
                    page,
                    FrameLayout.LayoutParams(
                        FrameLayout.LayoutParams.MATCH_PARENT,
                        FrameLayout.LayoutParams.MATCH_PARENT
                    )
                )
            }
            return PageViewHolder(wrapper)
        }

        override fun onBindViewHolder(holder: PageViewHolder, position: Int) = Unit
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        repo = FeedRepository(this)
        repo.loadSeenHistory()
        repo.applyDailyDecay()

        imageLoader = ImageLoader.Builder(this)
            .components {
                if (Build.VERSION.SDK_INT >= 28) add(ImageDecoderDecoder.Factory())
                else add(GifDecoder.Factory())
            }
            .build()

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
        configureIntentionalHorizontalSwipe(mainPager)

        val bottomBar = buildBottomBar()
        updateBottomBarSelection(1)

        mainPager.registerOnPageChangeCallback(object : ViewPager2.OnPageChangeCallback() {
            override fun onPageSelected(position: Int) {
                super.onPageSelected(position)
                updateBottomBarSelection(position)
                if (position == 1) {
                    if (!isSplashActive && currentPosition >= 0) {
                        postEnterTimeMs = SystemClock.elapsedRealtime()
                    }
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
                if (authOverlay != null || isSplashActive) return
                if (mainPager.currentItem == 0 && currentSearchQuery.isNotEmpty()) {
                    clearSearch()
                } else if (mainPager.currentItem != 1) {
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
            showStartupSplash()
            loadMoreFeed()
        }
    }

    private fun configureIntentionalHorizontalSwipe(pager: ViewPager2) {
        runCatching {
            val rv = pager.getChildAt(0) as? RecyclerView ?: return
            val field = RecyclerView::class.java.getDeclaredField("mTouchSlop")
            field.isAccessible = true
            field.setInt(rv, dp(36))
        }
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    private fun createAppLogoIcon(sizeDp: Int, radiusDp: Int): ImageView {
        val sizePx = dp(sizeDp)
        return ImageView(this).apply {
            setImageResource(R.drawable.ic_app_logo)
            scaleType = ImageView.ScaleType.CENTER_CROP
            background = GradientDrawable().apply {
                cornerRadius = dp(radiusDp).toFloat()
                setColor(Color.parseColor("#E1839D"))
            }
            clipToOutline = true
            layoutParams = LinearLayout.LayoutParams(sizePx, sizePx)
        }
    }

    private fun showStartupSplash() {
        if (startupSplashOverlay != null) return
        isSplashActive = true

        val splash = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setBackgroundColor(Color.parseColor("#0D0D10"))
            isClickable = true
            isFocusable = true
        }

        val iconView = createAppLogoIcon(sizeDp = 120, radiusDp = 28).apply {
            (layoutParams as LinearLayout.LayoutParams).setMargins(0, 0, 0, dp(20))
        }

        val titleView = TextView(this).apply {
            text = "PickMe"
            textSize = 28f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
        }

        val spinner = ProgressBar(this).apply {
            alpha = 0.75f
            layoutParams = LinearLayout.LayoutParams(-2, -2).apply {
                setMargins(0, dp(28), 0, 0)
            }
        }

        splash.addView(iconView)
        splash.addView(titleView)
        splash.addView(spinner)

        startupSplashOverlay = splash
        outerRoot.addView(splash, FrameLayout.LayoutParams(-1, -1))

        splashTimeoutJob?.cancel()
        splashTimeoutJob = lifecycleScope.launch {
            delay(12000L)
            dismissStartupSplash()
        }
    }

    private fun dismissStartupSplash() {
        if (!isSplashActive) return
        isSplashActive = false
        splashTimeoutJob?.cancel()
        splashTimeoutJob = null

        val splash = startupSplashOverlay ?: return
        if (mainPager.currentItem == 1 && currentPosition >= 0) {
            postEnterTimeMs = SystemClock.elapsedRealtime()
        }

        splash.animate()
            .alpha(0f)
            .setDuration(260)
            .withEndAction {
                outerRoot.removeView(splash)
                if (startupSplashOverlay === splash) {
                    startupSplashOverlay = null
                }
            }
            .start()
    }

    private fun createFeedAdapter(
        items: MutableList<PostItem>,
        adapterProvider: () -> FeedAdapter,
        onFirstImageReady: (() -> Unit)? = null
    ): FeedAdapter {
        return FeedAdapter(
            items = items,
            imageLoader = imageLoader,
            onLikeClick = { post, pos -> toggleLike(adapterProvider(), post, pos, forceLike = false) },
            onDoubleTapLike = { post, pos -> if (!post.isLiked) toggleLike(adapterProvider(), post, pos, forceLike = true) },
            onDislikeClick = { post, pos -> toggleDislike(adapterProvider(), post, pos) },
            onSaveClick = { post -> downloadPost(post) },
            onFirstImageReady = onFirstImageReady
        )
    }

    private fun createErrorViews(parent: FrameLayout, onRetry: () -> Unit): FeedErrorViews {
        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(64, 48, 64, 48)
            visibility = View.GONE
        }

        val titleText = TextView(this).apply {
            textSize = 16f
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            setPadding(0, 0, 0, 32)
        }

        val actionBtn = TextView(this).apply {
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
            setOnClickListener { onRetry() }
        }

        val settingsBtn = TextView(this).apply {
            text = "Изменить User ID / API Key"
            textSize = 14f
            setTextColor(Color.parseColor("#A0A0AB"))
            gravity = Gravity.CENTER
            setPadding(32, 28, 32, 12)
            visibility = View.GONE
            setOnClickListener { navigateToTab(2) }
        }

        container.addView(titleText)
        container.addView(actionBtn)
        container.addView(settingsBtn)
        parent.addView(container, FrameLayout.LayoutParams(-2, -2, Gravity.CENTER))

        return FeedErrorViews(container, titleText, actionBtn, settingsBtn)
    }

    private fun buildFeedPage(): FrameLayout {
        val feedContainer = FrameLayout(this).apply {
            setBackgroundColor(Color.BLACK)
        }

        feedViewPager = ViewPager2(this).apply {
            orientation = ViewPager2.ORIENTATION_VERTICAL
            offscreenPageLimit = 2
        }

        feedAdapter = createFeedAdapter(
            items = feedPosts,
            adapterProvider = { feedAdapter },
            onFirstImageReady = { dismissStartupSplash() }
        )
        feedViewPager.adapter = feedAdapter

        feedViewPager.registerOnPageChangeCallback(object : ViewPager2.OnPageChangeCallback() {
            override fun onPageSelected(position: Int) {
                super.onPageSelected(position)
                evaluateEngagement()
                currentPosition = position
                postEnterTimeMs = if (isSplashActive) 0L else SystemClock.elapsedRealtime()
                if (position >= feedPosts.size - 5 && !isFeedLoading) loadMoreFeed()
            }
        })

        feedContainer.addView(feedViewPager, FrameLayout.LayoutParams(-1, -1))
        feedErrorViews = createErrorViews(feedContainer) { loadMoreFeed() }
        setupTopBar(feedContainer)

        feedLoaderView = ProgressBar(this).apply { visibility = View.GONE }
        feedContainer.addView(feedLoaderView, FrameLayout.LayoutParams(-2, -2, Gravity.CENTER))

        return feedContainer
    }

    private fun buildSearchPage(): LinearLayout {
        val pageRoot = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.parseColor("#0D0D10"))
        }

        val searchTopBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(Color.parseColor("#121218"))
            setPadding(dp(14), dp(22), dp(14), dp(10))
        }

        searchInput = EditText(this).apply {
            hint = "Теги (например: solo -ai_generated)"
            setTextColor(Color.WHITE)
            setHintTextColor(Color.parseColor("#6E6E7A"))
            textSize = 15f
            setSingleLine(true)
            imeOptions = EditorInfo.IME_ACTION_SEARCH
            setPadding(dp(14), dp(10), dp(14), dp(10))
            background = GradientDrawable().apply {
                cornerRadius = dp(12).toFloat()
                setColor(Color.parseColor("#1C1C24"))
                setStroke(2, Color.parseColor("#2E2E3A"))
            }
            layoutParams = LinearLayout.LayoutParams(0, -2, 1f).apply { setMargins(0, 0, dp(8), 0) }
            setOnEditorActionListener { _, actionId, _ ->
                if (actionId == EditorInfo.IME_ACTION_SEARCH) {
                    submitSearchFromInput()
                    true
                } else {
                    false
                }
            }
        }

        val searchGoBtn = TextView(this).apply {
            text = "Найти"
            textSize = 14f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            setPadding(dp(14), dp(10), dp(14), dp(10))
            background = GradientDrawable().apply {
                cornerRadius = dp(12).toFloat()
                setColor(Color.parseColor("#FF2E63"))
            }
            setOnClickListener { submitSearchFromInput() }
        }

        val clearSize = dp(40)
        val clearPad = dp(10)
        searchClearBtn = ImageView(this).apply {
            setImageResource(R.drawable.ic_close)
            scaleType = ImageView.ScaleType.FIT_CENTER
            setPadding(clearPad, clearPad, clearPad, clearPad)
            visibility = View.GONE
            background = GradientDrawable().apply {
                cornerRadius = dp(12).toFloat()
                setColor(Color.parseColor("#1C1C24"))
                setStroke(2, Color.parseColor("#2E2E3A"))
            }
            layoutParams = LinearLayout.LayoutParams(clearSize, clearSize).apply { setMargins(dp(8), 0, 0, 0) }
            setOnClickListener { clearSearch() }
        }

        searchTopBar.addView(searchInput)
        searchTopBar.addView(searchGoBtn)
        searchTopBar.addView(searchClearBtn)

        val searchBody = FrameLayout(this).apply {
            layoutParams = LinearLayout.LayoutParams(-1, 0, 1f)
        }

        searchHistoryScroll = ScrollView(this).apply {
            setBackgroundColor(Color.parseColor("#0D0D10"))
            isFillViewport = true
        }

        val historyRoot = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(48, 32, 48, 48)
        }

        val hint = TextView(this).apply {
            text = "Вводите теги через пробел. Для исключения используйте минус.\nПример: blue_eyes solo -ai_generated"
            textSize = 13f
            setTextColor(Color.parseColor("#9A9AA6"))
            setPadding(0, 0, 0, 32)
        }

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

        historyRoot.addView(hint)
        historyRoot.addView(recentHeader)
        historyRoot.addView(recentSearchContainer)
        searchHistoryScroll.addView(historyRoot)

        searchResultsContainer = FrameLayout(this).apply {
            setBackgroundColor(Color.BLACK)
            visibility = View.GONE
        }

        searchViewPager = ViewPager2(this).apply {
            orientation = ViewPager2.ORIENTATION_VERTICAL
            offscreenPageLimit = 2
        }

        searchAdapter = createFeedAdapter(searchPosts, { searchAdapter })
        searchViewPager.adapter = searchAdapter

        searchViewPager.registerOnPageChangeCallback(object : ViewPager2.OnPageChangeCallback() {
            override fun onPageSelected(position: Int) {
                super.onPageSelected(position)
                if (position >= searchPosts.size - 5 && !isSearchLoading && currentSearchQuery.isNotEmpty()) {
                    loadMoreSearch()
                }
            }
        })

        searchResultsContainer.addView(searchViewPager, FrameLayout.LayoutParams(-1, -1))
        searchErrorViews = createErrorViews(searchResultsContainer) { loadMoreSearch() }

        searchLoaderView = ProgressBar(this).apply { visibility = View.GONE }
        searchResultsContainer.addView(searchLoaderView, FrameLayout.LayoutParams(-2, -2, Gravity.CENTER))

        searchBody.addView(searchHistoryScroll, FrameLayout.LayoutParams(-1, -1))
        searchBody.addView(searchResultsContainer, FrameLayout.LayoutParams(-1, -1))

        pageRoot.addView(searchTopBar, LinearLayout.LayoutParams(-1, -2))
        pageRoot.addView(searchBody)

        refreshSearchHistoryUi()
        return pageRoot
    }

    private fun submitSearchFromInput() {
        val query = searchInput.text.toString().trim()
        hideKeyboard()
        if (query.isEmpty()) {
            clearSearch()
        } else {
            startSearch(query)
        }
    }

    private fun startSearch(query: String) {
        currentSearchQuery = query
        searchClearBtn.visibility = View.VISIBLE
        searchHistoryScroll.visibility = View.GONE
        searchResultsContainer.visibility = View.VISIBLE

        searchLoadJob?.cancel()
        searchPosts.clear()
        searchAdapter.notifyDataSetChanged()
        loadMoreSearch()
    }

    private fun clearSearch() {
        searchLoadJob?.cancel()
        isSearchLoading = false
        currentSearchQuery = ""
        searchInput.setText("")
        searchClearBtn.visibility = View.GONE
        searchLoaderView.visibility = View.GONE
        searchErrorViews.container.visibility = View.GONE
        searchPosts.clear()
        searchAdapter.notifyDataSetChanged()
        searchResultsContainer.visibility = View.GONE
        searchHistoryScroll.visibility = View.VISIBLE
        hideKeyboard()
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
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(14), dp(12), dp(14), dp(12))
                background = GradientDrawable().apply {
                    cornerRadius = dp(10).toFloat()
                    setColor(Color.parseColor("#16161D"))
                }
                layoutParams = LinearLayout.LayoutParams(-1, -2).apply { setMargins(0, 0, 0, dp(6)) }
                setOnClickListener {
                    searchInput.setText(item)
                    hideKeyboard()
                    startSearch(item)
                }
            }

            val icon = ImageView(this).apply {
                setImageResource(R.drawable.ic_search)
                setColorFilter(Color.parseColor("#8E8E99"))
                layoutParams = LinearLayout.LayoutParams(dp(18), dp(18)).apply {
                    setMargins(0, 0, dp(10), 0)
                }
            }

            val label = TextView(this).apply {
                text = item
                textSize = 15f
                setTextColor(Color.WHITE)
            }

            row.addView(icon)
            row.addView(label)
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
                    if (currentSearchQuery.isNotEmpty()) {
                        startSearch(currentSearchQuery)
                    }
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

    private fun navigateToTab(index: Int) {
        val current = mainPager.currentItem
        if (current == index) return
        val smooth = abs(current - index) == 1
        mainPager.setCurrentItem(index, smooth)
    }

    private fun buildBottomBar(): LinearLayout {
        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setBackgroundColor(Color.parseColor("#121218"))
            setPadding(0, dp(7), 0, dp(9))
        }

        val tabs = listOf(
            R.drawable.ic_search to "Поиск",
            R.drawable.ic_feed to "Лента",
            R.drawable.ic_person to "Аккаунт"
        )

        navIcons.clear()
        navLabels.clear()

        tabs.forEachIndexed { index, (iconRes, label) ->
            val iconView = ImageView(this).apply {
                setImageResource(iconRes)
                scaleType = ImageView.ScaleType.FIT_CENTER
                layoutParams = LinearLayout.LayoutParams(dp(22), dp(22))
            }
            val labelView = TextView(this).apply {
                text = label
                textSize = 12f
                gravity = Gravity.CENTER
                setPadding(0, dp(3), 0, 0)
            }
            val item = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER
                layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
                setPadding(0, dp(4), 0, dp(4))
                addView(iconView)
                addView(labelView)
                setOnClickListener { navigateToTab(index) }
            }

            navIcons.add(iconView)
            navLabels.add(labelView)
            bar.addView(item)
        }

        return bar
    }

    private fun updateBottomBarSelection(selectedIndex: Int) {
        val activeColor = Color.parseColor("#FF2E63")
        val inactiveColor = Color.parseColor("#8E8E99")
        navLabels.forEachIndexed { index, label ->
            val isSelected = index == selectedIndex
            val color = if (isSelected) activeColor else inactiveColor
            label.setTextColor(color)
            label.typeface = if (isSelected) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
            navIcons[index].setColorFilter(color)
            navIcons[index].alpha = if (isSelected) 1f else 0.75f
        }
    }

    private fun setupTopBar(parent: FrameLayout) {
        val topBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(16), dp(28), dp(16), dp(8))
        }

        val logoRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(4), dp(4), dp(12), dp(4))
            isClickable = true
            isFocusable = true
            setOnClickListener { resetAndReloadFeed() }
        }

        val miniLogo = createAppLogoIcon(sizeDp = 32, radiusDp = 9).apply {
            (layoutParams as LinearLayout.LayoutParams).setMargins(0, 0, dp(10), 0)
        }

        val appTitle = TextView(this).apply {
            text = "PickMe"
            textSize = 22f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.WHITE)
            setShadowLayer(6f, 1f, 2f, Color.BLACK)
        }

        logoRow.addView(miniLogo)
        logoRow.addView(appTitle)
        topBar.addView(logoRow)
        parent.addView(topBar, FrameLayout.LayoutParams(-1, -2, Gravity.TOP))
    }

    private fun resetAndReloadFeed() {
        evaluateEngagement()
        repo.saveSeenHistory()
        feedPosts.clear()
        currentPosition = -1
        postEnterTimeMs = 0L
        feedAdapter.notifyDataSetChanged()
        loadMoreFeed()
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
        if (!isSplashActive && mainPager.currentItem == 1 && currentPosition >= 0) {
            postEnterTimeMs = SystemClock.elapsedRealtime()
        }
    }

    private fun hideKeyboard() {
        val imm = getSystemService(INPUT_METHOD_SERVICE) as? InputMethodManager
        val token = currentFocus?.windowToken ?: outerRoot.windowToken
        imm?.hideSoftInputFromWindow(token, 0)
    }

    private fun evaluateEngagement() {
        if (currentPosition !in feedPosts.indices || postEnterTimeMs == 0L) return
        val elapsedMs = SystemClock.elapsedRealtime() - postEnterTimeMs
        val post = feedPosts[currentPosition]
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

    private fun toggleLike(targetAdapter: FeedAdapter, post: PostItem, position: Int, forceLike: Boolean) {
        if (position == RecyclerView.NO_POSITION) return
        if (forceLike && post.isLiked) return

        val turningOn = if (forceLike) true else !post.isLiked
        if (turningOn && post.isDisliked) {
            post.isDisliked = false
            repo.updateTagWeights(post.tags, 6)
            repo.updateOwnerWeight(post.owner, 3)
        }

        post.isLiked = turningOn
        targetAdapter.notifyItemChanged(position, "REACTION_UPDATE")
        repo.updateTagWeights(post.tags, if (post.isLiked) 5 else -4)
        repo.updateOwnerWeight(post.owner, if (post.isLiked) 2 else -2)
    }

    private fun toggleDislike(targetAdapter: FeedAdapter, post: PostItem, position: Int) {
        if (position == RecyclerView.NO_POSITION) return

        val turningOn = !post.isDisliked
        if (turningOn && post.isLiked) {
            post.isLiked = false
            repo.updateTagWeights(post.tags, -5)
            repo.updateOwnerWeight(post.owner, -2)
        }

        post.isDisliked = turningOn
        targetAdapter.notifyItemChanged(position, "REACTION_UPDATE")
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

    private fun loadMoreFeed() {
        feedLoadJob?.cancel()
        feedLoadJob = performFeedLoad(
            items = feedPosts,
            targetAdapter = feedAdapter,
            loader = feedLoaderView,
            errorViews = feedErrorViews,
            query = "",
            setLoading = { isFeedLoading = it },
            onEmptyOrError = { dismissStartupSplash() }
        )
    }

    private fun loadMoreSearch() {
        if (currentSearchQuery.isEmpty()) return
        searchLoadJob?.cancel()
        searchLoadJob = performFeedLoad(
            items = searchPosts,
            targetAdapter = searchAdapter,
            loader = searchLoaderView,
            errorViews = searchErrorViews,
            query = currentSearchQuery,
            setLoading = { isSearchLoading = it },
            onInitialSearchSuccess = { refreshSearchHistoryUi() }
        )
    }

    private fun performFeedLoad(
        items: MutableList<PostItem>,
        targetAdapter: FeedAdapter,
        loader: ProgressBar,
        errorViews: FeedErrorViews,
        query: String,
        setLoading: (Boolean) -> Unit,
        onInitialSearchSuccess: (() -> Unit)? = null,
        onEmptyOrError: (() -> Unit)? = null
    ): Job? {
        val prefs = repo.getPrefs()
        val userId = prefs.getString("user_id", "") ?: ""
        val apiKey = prefs.getString("api_key", "") ?: ""
        if (userId.isEmpty() || apiKey.isEmpty()) {
            onEmptyOrError?.invoke()
            return null
        }

        setLoading(true)
        errorViews.container.visibility = View.GONE
        if (items.isEmpty() && !isSplashActive) loader.visibility = View.VISIBLE

        val isInitialPage = items.isEmpty()

        return lifecycleScope.launch(Dispatchers.IO) {
            try {
                val existingIds = items.map { it.id }.toSet()
                val newItems = repo.loadPosts(userId, apiKey, query, existingIds)
                if (newItems.isNotEmpty() && query.isNotEmpty() && isInitialPage) {
                    repo.recordSearchInterest(query)
                    repo.addSearchHistory(query)
                }
                withContext(Dispatchers.Main) {
                    loader.visibility = View.GONE
                    setLoading(false)
                    if (query.isNotEmpty() && newItems.isNotEmpty() && isInitialPage) {
                        onInitialSearchSuccess?.invoke()
                    }
                    if (newItems.isNotEmpty()) {
                        val start = items.size
                        items.addAll(newItems)
                        targetAdapter.notifyItemRangeInserted(start, newItems.size)
                    } else if (items.isEmpty()) {
                        onEmptyOrError?.invoke()
                        errorViews.titleText.text = "Ничего не найдено"
                        errorViews.actionBtn.text = "Обновить"
                        errorViews.settingsBtn.visibility = View.GONE
                        errorViews.container.visibility = View.VISIBLE
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                withContext(Dispatchers.Main) {
                    loader.visibility = View.GONE
                    setLoading(false)
                    val message = formatErrorMessage(e)
                    if (items.isEmpty()) {
                        onEmptyOrError?.invoke()
                        errorViews.titleText.text = message
                        errorViews.actionBtn.text = "Повторить"
                        errorViews.settingsBtn.visibility = if (e is AuthException) View.VISIBLE else View.GONE
                        errorViews.container.visibility = View.VISIBLE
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
                    Toast.makeText(this@MainActivity, "Сохранено в Pictures/PickMe", Toast.LENGTH_SHORT).show()
                }
            } catch (e: Exception) {
                withContext(Dispatchers.Main) {
                    Toast.makeText(this@MainActivity, formatErrorMessage(e), Toast.LENGTH_LONG).show()
                }
            }
        }
    }
}
