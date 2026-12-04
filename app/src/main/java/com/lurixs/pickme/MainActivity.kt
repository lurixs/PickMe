package com.lurixs.pickme

import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.text.InputType
import android.text.TextUtils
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
import androidx.coordinatorlayout.widget.CoordinatorLayout
import androidx.core.widget.NestedScrollView
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import androidx.viewpager2.widget.ViewPager2
import coil.ImageLoader
import coil.decode.GifDecoder
import coil.decode.ImageDecoderDecoder
import com.google.android.material.appbar.AppBarLayout
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.abs

class MainActivity : AppCompatActivity() {

    private val accentColor by lazy { Color.parseColor("#FF2E63") }
    private val avatarBgColor by lazy { Color.parseColor("#E1839D") }

    private lateinit var repo: FeedRepository
    private lateinit var imageLoader: ImageLoader
    private lateinit var outerRoot: FrameLayout
    private lateinit var mainPager: ViewPager2
    private lateinit var bottomBar: LinearLayout

    private lateinit var downloadProgressOverlay: LinearLayout
    private lateinit var downloadPercentText: TextView
    private lateinit var downloadTrack: FrameLayout
    private lateinit var downloadFillView: View
    private var downloadHideJob: Job? = null
    private var activeDownloadSessionId = 0L
    private val downloadingIds = mutableSetOf<Long>()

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

    private lateinit var accountAppBar: AppBarLayout
    private lateinit var accountUserIdLabel: TextView
    private lateinit var accountStatusBadge: TextView
    private lateinit var statViewsValue: TextView
    private lateinit var statLikesValue: TextView
    private lateinit var statDislikesValue: TextView
    private lateinit var statDownloadsValue: TextView
    private val accountSubtabLabels = mutableListOf<TextView>()
    private val accountSubtabBars = mutableListOf<View>()
    private lateinit var likesGridRecycler: RecyclerView
    private lateinit var likesEmptyText: TextView
    private lateinit var likesGridAdapter: PostGridAdapter
    private lateinit var downloadsGridRecycler: RecyclerView
    private lateinit var downloadsEmptyText: TextView
    private lateinit var downloadsGridAdapter: PostGridAdapter
    private lateinit var tastesScrollView: NestedScrollView
    private lateinit var franchiseTagsContainer: LinearLayout
    private lateinit var generalTagsContainer: LinearLayout
    private lateinit var topOwnersContainer: LinearLayout
    private lateinit var blacklistContainer: LinearLayout
    private var accountSubtabIndex = 0

    private var expandFranchiseTags = false
    private var expandGeneralTags = false
    private var expandOwners = false
    private var expandBlacklist = false

    private val navIcons = mutableListOf<ImageView>()
    private val navLabels = mutableListOf<TextView>()
    private var authOverlay: LinearLayout? = null
    private var settingsOverlay: FrameLayout? = null
    private var viewerOverlay: FrameLayout? = null
    private var startupSplashOverlay: LinearLayout? = null
    private var isSplashActive = false
    private var splashTimeoutJob: Job? = null
    private var tagResolveJob: Job? = null

    private val feedPosts = mutableListOf<PostItem>()
    private val searchPosts = mutableListOf<PostItem>()
    private val likedGridPosts = mutableListOf<PostItem>()
    private val downloadedGridPosts = mutableListOf<PostItem>()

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

        bottomBar = buildBottomBar()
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
                if (position == 2) {
                    refreshAccountData()
                    resolveStoredTagsInBackground()
                }
                if (position != 0) {
                    hideKeyboard()
                }
            }
        })

        mainLayout.addView(mainPager, LinearLayout.LayoutParams(-1, 0, 1f))
        mainLayout.addView(bottomBar, LinearLayout.LayoutParams(-1, -2))
        outerRoot.addView(mainLayout, FrameLayout.LayoutParams(-1, -1))

        buildDownloadProgressOverlay()

        setContentView(outerRoot)

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (authOverlay != null || isSplashActive) return
                viewerOverlay?.let {
                    closeHistoryViewer()
                    return
                }
                settingsOverlay?.let {
                    closeSettingsOverlay()
                    return
                }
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
            resolveStoredTagsInBackground()
        }
    }

    private fun resolveStoredTagsInBackground() {
        val prefs = repo.getPrefs()
        val uid = prefs.getString("user_id", "") ?: ""
        val key = prefs.getString("api_key", "") ?: ""
        if (uid.isEmpty() || key.isEmpty() || tagResolveJob?.isActive == true) return

        tagResolveJob = lifecycleScope.launch(Dispatchers.IO) {
            val changed = repo.resolveStoredScoreTags(uid, key)
            if (changed) {
                withContext(Dispatchers.Main) {
                    if (mainPager.currentItem == 2) refreshTastesUi()
                }
            }
        }
    }

    private fun buildDownloadProgressOverlay() {
        downloadProgressOverlay = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
            setPadding(0, dp(4), 0, 0)
        }

        downloadPercentText = TextView(this).apply {
            text = "0%"
            textSize = 11f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(accentColor)
            gravity = Gravity.END
            setShadowLayer(4f, 0f, 1f, Color.BLACK)
            setPadding(0, 0, dp(12), dp(3))
            layoutParams = LinearLayout.LayoutParams(-1, -2)
        }

        downloadTrack = FrameLayout(this).apply {
            setBackgroundColor(Color.parseColor("#33FFFFFF"))
            layoutParams = LinearLayout.LayoutParams(-1, dp(3))
        }

        downloadFillView = View(this).apply {
            setBackgroundColor(accentColor)
        }
        downloadTrack.addView(downloadFillView, FrameLayout.LayoutParams(0, FrameLayout.LayoutParams.MATCH_PARENT))

        downloadProgressOverlay.addView(downloadPercentText)
        downloadProgressOverlay.addView(downloadTrack)

        outerRoot.addView(
            downloadProgressOverlay,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM
            )
        )
    }

    private fun showDownloadProgress(sessionId: Long, percent: Int) {
        if (sessionId != activeDownloadSessionId) return
        downloadHideJob?.cancel()
        downloadProgressOverlay.animate().cancel()
        downloadProgressOverlay.alpha = 1f

        val params = downloadProgressOverlay.layoutParams as FrameLayout.LayoutParams
        val targetBottomMargin = if (viewerOverlay != null) 0 else bottomBar.height
        if (params.bottomMargin != targetBottomMargin) {
            params.bottomMargin = targetBottomMargin
            downloadProgressOverlay.layoutParams = params
        }

        if (downloadProgressOverlay.visibility != View.VISIBLE) {
            downloadProgressOverlay.visibility = View.VISIBLE
        }
        outerRoot.bringChildToFront(downloadProgressOverlay)

        val clamped = percent.coerceIn(0, 100)
        downloadPercentText.text = "$clamped%"
        downloadTrack.post {
            if (sessionId != activeDownloadSessionId && downloadProgressOverlay.visibility != View.VISIBLE) return@post
            val w = (downloadTrack.width * (clamped / 100f)).toInt()
            val fillParams = downloadFillView.layoutParams
            if (fillParams.width != w) {
                fillParams.width = w
                downloadFillView.layoutParams = fillParams
            }
        }
    }

    private fun hideDownloadProgress(delayMs: Long = 450L) {
        downloadHideJob?.cancel()
        downloadHideJob = lifecycleScope.launch {
            if (delayMs > 0L) delay(delayMs)
            downloadProgressOverlay.animate().cancel()
            downloadProgressOverlay.animate()
                .alpha(0f)
                .setDuration(220L)
                .start()
            delay(240L)
            downloadProgressOverlay.visibility = View.GONE
            downloadProgressOverlay.alpha = 1f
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

    private fun createAppLogoIcon(sizeDp: Int, radiusDp: Int, circle: Boolean = false): ImageView {
        val sizePx = dp(sizeDp)
        return ImageView(this).apply {
            setImageResource(R.drawable.ic_app_logo)
            scaleType = ImageView.ScaleType.CENTER_CROP
            background = GradientDrawable().apply {
                if (circle) shape = GradientDrawable.OVAL
                else cornerRadius = dp(radiusDp).toFloat()
                setColor(avatarBgColor)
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
        allowRecUpdate: Boolean,
        onFirstImageReady: (() -> Unit)? = null
    ): FeedAdapter {
        return FeedAdapter(
            items = items,
            imageLoader = imageLoader,
            onLikeClick = { post, pos -> toggleLike(adapterProvider(), post, pos, forceLike = false, allowRecUpdate = allowRecUpdate) },
            onDoubleTapLike = { post, pos -> if (!post.isLiked) toggleLike(adapterProvider(), post, pos, forceLike = true, allowRecUpdate = allowRecUpdate) },
            onDislikeClick = { post, pos -> toggleDislike(adapterProvider(), post, pos, allowRecUpdate = allowRecUpdate) },
            onSaveClick = { post, pos -> downloadPost(adapterProvider(), post, pos, allowRecUpdate = allowRecUpdate) },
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
                setColor(accentColor)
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
            setOnClickListener { showSettingsOverlay() }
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
            allowRecUpdate = true,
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
                setColor(accentColor)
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

        searchAdapter = createFeedAdapter(searchPosts, { searchAdapter }, allowRecUpdate = false)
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

    private fun openSearchForQuery(query: String) {
        searchInput.setText(query)
        startSearch(query)
        navigateToTab(0)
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

    private fun buildAccountPage(): CoordinatorLayout {
        val coordinator = CoordinatorLayout(this).apply {
            setBackgroundColor(Color.parseColor("#0D0D10"))
        }

        accountAppBar = AppBarLayout(this).apply {
            setBackgroundColor(Color.parseColor("#0D0D10"))
            elevation = 0f
            stateListAnimator = null
        }

        val collapsibleProfile = FrameLayout(this).apply {
            layoutParams = AppBarLayout.LayoutParams(
                AppBarLayout.LayoutParams.MATCH_PARENT,
                AppBarLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                scrollFlags = AppBarLayout.LayoutParams.SCROLL_FLAG_SCROLL
            }
        }

        val settingsBtn = ImageView(this).apply {
            setImageResource(R.drawable.ic_settings)
            scaleType = ImageView.ScaleType.FIT_CENTER
            setColorFilter(Color.WHITE)
            setPadding(dp(10), dp(10), dp(10), dp(10))
            background = GradientDrawable().apply {
                cornerRadius = dp(12).toFloat()
                setColor(Color.parseColor("#1C1C24"))
                setStroke(2, Color.parseColor("#2E2E3A"))
            }
            setOnClickListener { showSettingsOverlay() }
        }

        val profileCenter = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dp(16), dp(26), dp(16), dp(16))
        }

        val avatar = createAppLogoIcon(sizeDp = 88, radiusDp = 44, circle = true)

        accountUserIdLabel = TextView(this).apply {
            text = "@user"
            textSize = 17f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            setPadding(0, dp(12), 0, 0)
        }

        accountStatusBadge = TextView(this).apply {
            textSize = 12f
            gravity = Gravity.CENTER
            setPadding(0, dp(3), 0, 0)
        }

        val statsRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            setPadding(0, dp(16), 0, dp(4))
        }

        fun createStatColumn(labelText: String): TextView {
            val col = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER_HORIZONTAL
                layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
            }
            val valueView = TextView(this).apply {
                text = "0"
                textSize = 17f
                typeface = Typeface.DEFAULT_BOLD
                setTextColor(Color.WHITE)
                gravity = Gravity.CENTER
            }
            val captionView = TextView(this).apply {
                text = labelText
                textSize = 12f
                setTextColor(Color.parseColor("#8E8E99"))
                gravity = Gravity.CENTER
                setPadding(0, dp(2), 0, 0)
            }
            col.addView(valueView)
            col.addView(captionView)
            statsRow.addView(col)
            return valueView
        }

        statViewsValue = createStatColumn("Просмотры")
        statLikesValue = createStatColumn("Лайки")
        statDislikesValue = createStatColumn("Дизлайки")
        statDownloadsValue = createStatColumn("Скачано")

        profileCenter.addView(avatar)
        profileCenter.addView(accountUserIdLabel)
        profileCenter.addView(accountStatusBadge)
        profileCenter.addView(statsRow, LinearLayout.LayoutParams(-1, -2))

        collapsibleProfile.addView(
            profileCenter,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.WRAP_CONTENT
            )
        )
        collapsibleProfile.addView(
            settingsBtn,
            FrameLayout.LayoutParams(dp(42), dp(42), Gravity.TOP or Gravity.END).apply {
                setMargins(0, dp(22), dp(16), 0)
            }
        )

        val subtabRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setBackgroundColor(Color.parseColor("#121218"))
            layoutParams = AppBarLayout.LayoutParams(
                AppBarLayout.LayoutParams.MATCH_PARENT,
                AppBarLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                scrollFlags = 0
            }
        }

        accountSubtabLabels.clear()
        accountSubtabBars.clear()

        listOf("Лайки", "Скачанное", "Вкусы").forEachIndexed { index, title ->
            val col = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER_HORIZONTAL
                layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
                setOnClickListener { selectAccountSubtab(index) }
            }
            val label = TextView(this).apply {
                text = title
                textSize = 14f
                gravity = Gravity.CENTER
                setPadding(0, dp(12), 0, dp(10))
            }
            val indicator = View(this).apply {
                layoutParams = LinearLayout.LayoutParams(-1, dp(2))
            }
            col.addView(label)
            col.addView(indicator)
            subtabRow.addView(col)
            accountSubtabLabels.add(label)
            accountSubtabBars.add(indicator)
        }

        accountAppBar.addView(collapsibleProfile)
        accountAppBar.addView(subtabRow)

        val accountBody = FrameLayout(this).apply {
            layoutParams = CoordinatorLayout.LayoutParams(
                CoordinatorLayout.LayoutParams.MATCH_PARENT,
                CoordinatorLayout.LayoutParams.MATCH_PARENT
            ).apply {
                behavior = AppBarLayout.ScrollingViewBehavior()
            }
        }

        likesGridAdapter = PostGridAdapter(likedGridPosts, imageLoader) { pos ->
            openHistoryViewer(likedGridPosts.toList(), pos)
        }
        likesGridRecycler = RecyclerView(this).apply {
            layoutManager = GridLayoutManager(this@MainActivity, 3)
            adapter = likesGridAdapter
            setPadding(dp(2), dp(2), dp(2), dp(2))
            clipToPadding = false
        }
        likesEmptyText = createEmptyPlaceholder("Здесь появятся лайкнутые посты")

        downloadsGridAdapter = PostGridAdapter(downloadedGridPosts, imageLoader) { pos ->
            openHistoryViewer(downloadedGridPosts.toList(), pos)
        }
        downloadsGridRecycler = RecyclerView(this).apply {
            layoutManager = GridLayoutManager(this@MainActivity, 3)
            adapter = downloadsGridAdapter
            setPadding(dp(2), dp(2), dp(2), dp(2))
            clipToPadding = false
        }
        downloadsEmptyText = createEmptyPlaceholder("Здесь появятся скачанные посты")

        tastesScrollView = buildTastesView()

        accountBody.addView(likesGridRecycler, FrameLayout.LayoutParams(-1, -1))
        accountBody.addView(likesEmptyText, FrameLayout.LayoutParams(-2, -2, Gravity.CENTER))
        accountBody.addView(downloadsGridRecycler, FrameLayout.LayoutParams(-1, -1))
        accountBody.addView(downloadsEmptyText, FrameLayout.LayoutParams(-2, -2, Gravity.CENTER))
        accountBody.addView(tastesScrollView, FrameLayout.LayoutParams(-1, -1))

        coordinator.addView(
            accountAppBar,
            CoordinatorLayout.LayoutParams(
                CoordinatorLayout.LayoutParams.MATCH_PARENT,
                CoordinatorLayout.LayoutParams.WRAP_CONTENT
            )
        )
        coordinator.addView(accountBody)

        selectAccountSubtab(0)
        refreshAccountData()
        return coordinator
    }

    private fun createEmptyPlaceholder(text: String): TextView {
        return TextView(this).apply {
            this.text = text
            textSize = 14f
            setTextColor(Color.parseColor("#6E6E7A"))
            gravity = Gravity.CENTER
            setPadding(dp(24), dp(24), dp(24), dp(24))
            visibility = View.INVISIBLE
        }
    }

    private fun buildTastesView(): NestedScrollView {
        val scroll = NestedScrollView(this).apply {
            setBackgroundColor(Color.parseColor("#0D0D10"))
            isFillViewport = true
            visibility = View.INVISIBLE
        }

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            minimumHeight = resources.displayMetrics.heightPixels
            setPadding(dp(16), dp(16), dp(16), dp(28))
        }

        fun sectionHeader(title: String, topPadDp: Int = 8): TextView {
            return TextView(this).apply {
                text = title
                textSize = 15f
                typeface = Typeface.DEFAULT_BOLD
                setTextColor(Color.parseColor("#E4E4EE"))
                setPadding(0, dp(topPadDp), 0, dp(10))
            }
        }

        franchiseTagsContainer = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        generalTagsContainer = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        topOwnersContainer = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        blacklistContainer = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }

        val blacklistHeader = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(18), 0, dp(10))
        }
        val blacklistTitle = TextView(this).apply {
            text = "Чёрный список тегов"
            textSize = 15f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.parseColor("#E4E4EE"))
            layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
        }
        val addBanBtn = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(12), dp(6), dp(12), dp(6))
            background = GradientDrawable().apply {
                cornerRadius = dp(10).toFloat()
                setColor(Color.parseColor("#1C1C24"))
                setStroke(2, Color.parseColor("#2E2E3A"))
            }
            setOnClickListener { showAddBlacklistDialog() }
        }
        val addIcon = ImageView(this).apply {
            setImageResource(R.drawable.ic_add)
            setColorFilter(accentColor)
            layoutParams = LinearLayout.LayoutParams(dp(16), dp(16)).apply {
                setMargins(0, 0, dp(4), 0)
            }
        }
        val addText = TextView(this).apply {
            text = "Добавить"
            textSize = 13f
            setTextColor(Color.WHITE)
        }
        addBanBtn.addView(addIcon)
        addBanBtn.addView(addText)
        blacklistHeader.addView(blacklistTitle)
        blacklistHeader.addView(addBanBtn)

        root.addView(sectionHeader("Персонажи и тайтлы (Аниме / Игры)", topPadDp = 4))
        root.addView(franchiseTagsContainer)
        root.addView(sectionHeader("Общие теги (нажми для поиска)", topPadDp = 18))
        root.addView(generalTagsContainer)
        root.addView(sectionHeader("Любимые авторы", topPadDp = 18))
        root.addView(topOwnersContainer)
        root.addView(blacklistHeader)
        root.addView(blacklistContainer)

        scroll.addView(root)
        return scroll
    }

    private fun selectAccountSubtab(index: Int) {
        accountSubtabIndex = index
        val inactiveColor = Color.parseColor("#8E8E99")

        accountSubtabLabels.forEachIndexed { i, label ->
            val selected = i == index
            label.setTextColor(if (selected) Color.WHITE else inactiveColor)
            label.typeface = if (selected) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
            accountSubtabBars[i].setBackgroundColor(if (selected) accentColor else Color.TRANSPARENT)
        }

        likesGridRecycler.visibility = if (index == 0) View.VISIBLE else View.INVISIBLE
        likesEmptyText.visibility = if (index == 0 && likedGridPosts.isEmpty()) View.VISIBLE else View.INVISIBLE
        downloadsGridRecycler.visibility = if (index == 1) View.VISIBLE else View.INVISIBLE
        downloadsEmptyText.visibility = if (index == 1 && downloadedGridPosts.isEmpty()) View.VISIBLE else View.INVISIBLE
        tastesScrollView.visibility = if (index == 2) View.VISIBLE else View.INVISIBLE
    }

    private fun refreshAccountData() {
        val prefs = repo.getPrefs()
        val uid = prefs.getString("user_id", "") ?: ""
        val key = prefs.getString("api_key", "") ?: ""
        if (uid.isNotEmpty() && key.isNotEmpty()) {
            accountUserIdLabel.text = "User ID: $uid"
            accountStatusBadge.text = "API подключён"
            accountStatusBadge.setTextColor(Color.parseColor("#4CAF50"))
        } else {
            accountUserIdLabel.text = "Профиль не настроен"
            accountStatusBadge.text = "Нажмите на шестерёнку, чтобы ввести ключи"
            accountStatusBadge.setTextColor(accentColor)
        }

        val liked = repo.getLikedPosts()
        val downloaded = repo.getDownloadedPosts()
        likesGridAdapter.submitList(liked)
        downloadsGridAdapter.submitList(downloaded)

        statViewsValue.text = repo.getStat("stat_views").toString()
        statLikesValue.text = liked.size.toString()
        statDislikesValue.text = repo.getStat("stat_dislikes").toString()
        statDownloadsValue.text = repo.getStat("stat_downloads").toString()

        refreshTastesUi()
        selectAccountSubtab(accountSubtabIndex)
    }

    private fun <T> populateExpandableSection(
        container: LinearLayout,
        items: List<T>,
        expanded: Boolean,
        emptyMessage: String,
        onToggleExpanded: () -> Unit,
        bindRow: (T) -> View
    ) {
        container.removeAllViews()
        if (items.isEmpty()) {
            container.addView(createEmptyTastesRow(emptyMessage))
            return
        }

        val visibleItems = if (expanded || items.size <= 3) items else items.take(3)
        for (item in visibleItems) {
            container.addView(bindRow(item))
        }

        if (items.size > 3) {
            val toggleBtn = TextView(this).apply {
                text = if (expanded) "Свернуть" else "Показать все (${items.size})"
                textSize = 13f
                typeface = Typeface.DEFAULT_BOLD
                setTextColor(accentColor)
                gravity = Gravity.CENTER
                setPadding(0, dp(8), 0, dp(10))
                background = GradientDrawable().apply {
                    cornerRadius = dp(10).toFloat()
                    setColor(Color.parseColor("#16161D"))
                }
                layoutParams = LinearLayout.LayoutParams(-1, -2).apply {
                    setMargins(0, 0, 0, dp(6))
                }
                setOnClickListener { onToggleExpanded() }
            }
            container.addView(toggleBtn)
        }
    }

    private fun refreshTastesUi() {
        val franchiseTags = repo.getTopFranchiseAndCharacterTags(20)
        val maxFranchise = franchiseTags.firstOrNull()?.second?.coerceAtLeast(1) ?: 1
        populateExpandableSection(
            container = franchiseTagsContainer,
            items = franchiseTags,
            expanded = expandFranchiseTags,
            emptyMessage = "Персонажи и тайтлы появятся после лайков",
            onToggleExpanded = {
                expandFranchiseTags = !expandFranchiseTags
                refreshTastesUi()
            }
        ) { (tag, score) ->
            createTasteRow(
                title = "#$tag",
                scoreText = "+$score",
                progressRatio = score.toFloat() / maxFranchise.toFloat(),
                barColor = accentColor,
                onRowClick = { openSearchForQuery(tag) },
                onRemoveClick = {
                    repo.removeTagScore(tag)
                    refreshTastesUi()
                }
            )
        }

        val generalTags = repo.getTopGeneralTags(20)
        val maxGeneral = generalTags.firstOrNull()?.second?.coerceAtLeast(1) ?: 1
        populateExpandableSection(
            container = generalTagsContainer,
            items = generalTags,
            expanded = expandGeneralTags,
            emptyMessage = "Пока недостаточно данных — лайкай и листай ленту",
            onToggleExpanded = {
                expandGeneralTags = !expandGeneralTags
                refreshTastesUi()
            }
        ) { (tag, score) ->
            createTasteRow(
                title = "#$tag",
                scoreText = "+$score",
                progressRatio = score.toFloat() / maxGeneral.toFloat(),
                barColor = accentColor,
                onRowClick = { openSearchForQuery(tag) },
                onRemoveClick = {
                    repo.removeTagScore(tag)
                    refreshTastesUi()
                }
            )
        }

        val topOwners = repo.getTopOwners(12)
        val maxOwner = topOwners.firstOrNull()?.second?.coerceAtLeast(1) ?: 1
        populateExpandableSection(
            container = topOwnersContainer,
            items = topOwners,
            expanded = expandOwners,
            emptyMessage = "Любимые авторы появятся после лайков и скачиваний",
            onToggleExpanded = {
                expandOwners = !expandOwners
                refreshTastesUi()
            }
        ) { (owner, score) ->
            val safeUser = owner.trim().replace(' ', '_')
            createTasteRow(
                title = owner,
                scoreText = "+$score",
                progressRatio = score.toFloat() / maxOwner.toFloat(),
                barColor = accentColor,
                onRowClick = { openSearchForQuery("user:$safeUser") },
                onRemoveClick = {
                    repo.removeOwnerScore(owner)
                    refreshTastesUi()
                }
            )
        }

        val manualBanned = repo.getBannedTags().map { Triple(it, "бан", true) }
        val autoDisliked = repo.getAutoDislikedTags(12).map { Triple(it.first, "${it.second}", false) }
        val allDisliked = manualBanned + autoDisliked
        populateExpandableSection(
            container = blacklistContainer,
            items = allDisliked,
            expanded = expandBlacklist,
            emptyMessage = "Скрытых тегов пока нет",
            onToggleExpanded = {
                expandBlacklist = !expandBlacklist
                refreshTastesUi()
            }
        ) { (tag, scoreLabel, isManual) ->
            createTasteRow(
                title = "-$tag",
                scoreText = scoreLabel,
                progressRatio = 0f,
                barColor = Color.TRANSPARENT,
                onRowClick = null,
                onRemoveClick = {
                    if (isManual) repo.removeBannedTag(tag) else repo.removeTagScore(tag)
                    refreshTastesUi()
                }
            )
        }
    }

    private fun createEmptyTastesRow(message: String): TextView {
        return TextView(this).apply {
            text = message
            textSize = 13f
            setTextColor(Color.parseColor("#6E6E7A"))
            setPadding(0, dp(4), 0, dp(8))
        }
    }

    private fun createTasteRow(
        title: String,
        scoreText: String,
        progressRatio: Float,
        barColor: Int,
        onRowClick: (() -> Unit)?,
        onRemoveClick: () -> Unit
    ): LinearLayout {
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), dp(10), dp(10), dp(10))
            background = GradientDrawable().apply {
                cornerRadius = dp(10).toFloat()
                setColor(Color.parseColor("#16161D"))
            }
            layoutParams = LinearLayout.LayoutParams(-1, -2).apply {
                setMargins(0, 0, 0, dp(8))
            }
            if (onRowClick != null) setOnClickListener { onRowClick() }
        }

        val topRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }

        val titleView = TextView(this).apply {
            text = title
            textSize = 14f
            setTextColor(Color.WHITE)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
        }

        val scoreView = TextView(this).apply {
            text = scoreText
            textSize = 12f
            setTextColor(Color.parseColor("#A0A0AB"))
            setPadding(dp(8), 0, dp(8), 0)
        }

        val removeBtn = ImageView(this).apply {
            setImageResource(R.drawable.ic_close)
            setColorFilter(Color.parseColor("#8E8E99"))
            setPadding(dp(6), dp(6), dp(6), dp(6))
            layoutParams = LinearLayout.LayoutParams(dp(26), dp(26))
            setOnClickListener { onRemoveClick() }
        }

        topRow.addView(titleView)
        topRow.addView(scoreView)
        topRow.addView(removeBtn)
        card.addView(topRow)

        if (progressRatio > 0f) {
            val barBg = FrameLayout(this).apply {
                background = GradientDrawable().apply {
                    cornerRadius = dp(3).toFloat()
                    setColor(Color.parseColor("#252530"))
                }
                layoutParams = LinearLayout.LayoutParams(-1, dp(4)).apply {
                    setMargins(0, dp(8), 0, 0)
                }
            }
            val fill = View(this).apply {
                background = GradientDrawable().apply {
                    cornerRadius = dp(3).toFloat()
                    setColor(barColor)
                }
            }
            barBg.post {
                val w = (barBg.width * progressRatio.coerceIn(0.08f, 1f)).toInt()
                fill.layoutParams = FrameLayout.LayoutParams(w, FrameLayout.LayoutParams.MATCH_PARENT)
            }
            barBg.addView(fill)
            card.addView(barBg)
        }

        return card
    }

    private fun showAddBlacklistDialog() {
        val input = EditText(this).apply {
            hint = "Например: ai_generated"
            setSingleLine(true)
        }
        val box = FrameLayout(this).apply {
            setPadding(dp(20), dp(12), dp(20), 0)
            addView(input)
        }
        AlertDialog.Builder(this)
            .setTitle("Скрыть тег из ленты")
            .setView(box)
            .setPositiveButton("Добавить") { _, _ ->
                val raw = input.text.toString().trim()
                if (raw.isNotEmpty()) {
                    repo.addBannedTag(raw)
                    refreshTastesUi()
                }
            }
            .setNegativeButton("Отмена", null)
            .show()
    }

    private fun createPasswordKeyField(hintText: String, initialValue: String): Pair<LinearLayout, EditText> {
        var isKeyVisible = false
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = GradientDrawable().apply {
                cornerRadius = dp(14).toFloat()
                setColor(Color.parseColor("#1C1C24"))
                setStroke(2, Color.parseColor("#2E2E3A"))
            }
            layoutParams = LinearLayout.LayoutParams(-1, -2).apply { setMargins(0, 0, 0, dp(14)) }
        }

        val input = EditText(this).apply {
            hint = hintText
            setText(initialValue)
            setTextColor(Color.WHITE)
            setHintTextColor(Color.parseColor("#6E6E7A"))
            textSize = 16f
            setSingleLine(true)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            setBackgroundColor(Color.TRANSPARENT)
            setPadding(dp(16), dp(14), dp(8), dp(14))
            layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
        }

        val toggleEyeBtn = ImageView(this).apply {
            setImageResource(R.drawable.ic_visibility_off)
            setColorFilter(Color.parseColor("#8E8E99"))
            setPadding(dp(12), dp(12), dp(14), dp(12))
            layoutParams = LinearLayout.LayoutParams(dp(46), dp(46))
            setOnClickListener {
                isKeyVisible = !isKeyVisible
                input.inputType = if (isKeyVisible) {
                    InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD
                } else {
                    InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
                }
                input.setSelection(input.text?.length ?: 0)
                setImageResource(if (isKeyVisible) R.drawable.ic_visibility else R.drawable.ic_visibility_off)
            }
        }

        row.addView(input)
        row.addView(toggleEyeBtn)
        return row to input
    }

    private fun showSettingsOverlay() {
        if (settingsOverlay != null) return
        val prefs = repo.getPrefs()

        val overlay = FrameLayout(this).apply {
            setBackgroundColor(Color.parseColor("#0D0D10"))
            isClickable = true
            isFocusable = true
        }

        val scroll = ScrollView(this).apply {
            isFillViewport = true
        }

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(28), dp(20), dp(32))
        }

        val topBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, 0, 0, dp(24))
        }

        val title = TextView(this).apply {
            text = "Настройки"
            textSize = 24f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.WHITE)
            layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
        }

        val closeBtn = ImageView(this).apply {
            setImageResource(R.drawable.ic_close)
            setColorFilter(Color.WHITE)
            setPadding(dp(10), dp(10), dp(10), dp(10))
            background = GradientDrawable().apply {
                cornerRadius = dp(12).toFloat()
                setColor(Color.parseColor("#1C1C24"))
            }
            layoutParams = LinearLayout.LayoutParams(dp(40), dp(40))
            setOnClickListener { closeSettingsOverlay() }
        }

        topBar.addView(title)
        topBar.addView(closeBtn)

        val apiTitle = TextView(this).apply {
            text = "Подключение API"
            textSize = 15f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.parseColor("#C8C8D4"))
            setPadding(0, 0, 0, dp(12))
        }

        val userIdInput = styleAuthField("User ID", prefs.getString("user_id", "") ?: "", numeric = true)
        val (apiKeyRow, apiKeyInput) = createPasswordKeyField("API Key", prefs.getString("api_key", "") ?: "")

        val statusText = TextView(this).apply {
            textSize = 13f
            visibility = View.GONE
            setPadding(0, 0, 0, dp(12))
        }

        val saveBtn = TextView(this).apply {
            text = "Сохранить и проверить"
            textSize = 16f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            setPadding(0, dp(14), 0, dp(14))
            background = GradientDrawable().apply {
                cornerRadius = dp(14).toFloat()
                setColor(accentColor)
            }
            layoutParams = LinearLayout.LayoutParams(-1, -2).apply { setMargins(0, dp(4), 0, dp(10)) }
        }

        saveBtn.setOnClickListener {
            if (authJob?.isActive == true) return@setOnClickListener
            val uid = userIdInput.text.toString().trim()
            val key = apiKeyInput.text.toString().trim()

            if (uid.isEmpty() || key.isEmpty()) {
                statusText.setTextColor(Color.parseColor("#FF5252"))
                statusText.text = "Заполните User ID и API Key"
                statusText.visibility = View.VISIBLE
                return@setOnClickListener
            }

            statusText.visibility = View.GONE
            saveBtn.text = "Проверка..."
            saveBtn.alpha = 0.7f
            hideKeyboard()

            authJob = lifecycleScope.launch(Dispatchers.IO) {
                try {
                    repo.verifyCredentials(uid, key)
                    withContext(Dispatchers.Main) {
                        prefs.edit().putString("user_id", uid).putString("api_key", key).apply()
                        saveBtn.text = "Сохранить и проверить"
                        saveBtn.alpha = 1f
                        statusText.setTextColor(Color.parseColor("#4CAF50"))
                        statusText.text = "Ключи сохранены и проверены"
                        statusText.visibility = View.VISIBLE
                        refreshAccountData()
                        resetAndReloadFeed()
                        if (currentSearchQuery.isNotEmpty()) {
                            startSearch(currentSearchQuery)
                        }
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    withContext(Dispatchers.Main) {
                        saveBtn.text = "Сохранить и проверить"
                        saveBtn.alpha = 1f
                        statusText.setTextColor(Color.parseColor("#FF5252"))
                        statusText.text = formatErrorMessage(e)
                        statusText.visibility = View.VISIBLE
                    }
                }
            }
        }

        val footerNote = TextView(this).apply {
            text = "Ключи сохраняются только локально на вашем устройстве"
            textSize = 12f
            setTextColor(Color.parseColor("#6E6E7A"))
            setPadding(0, 0, 0, dp(28))
        }

        val recsTitle = TextView(this).apply {
            text = "Рекомендации"
            textSize = 15f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.parseColor("#C8C8D4"))
            setPadding(0, 0, 0, dp(12))
        }

        val resetRecsBtn = TextView(this).apply {
            text = "Сбросить веса рекомендаций"
            textSize = 15f
            setTextColor(accentColor)
            gravity = Gravity.CENTER
            setPadding(0, dp(13), 0, dp(13))
            background = GradientDrawable().apply {
                cornerRadius = dp(14).toFloat()
                setColor(Color.parseColor("#1C1C24"))
                setStroke(2, Color.parseColor("#3A242D"))
            }
            setOnClickListener {
                AlertDialog.Builder(this@MainActivity)
                    .setTitle("Сбросить рекомендации?")
                    .setMessage("Оценки тегов и авторов будут очищены. Ключи API и история лайков сохранятся.")
                    .setPositiveButton("Сбросить") { _, _ ->
                        repo.clearRecommendations()
                        refreshAccountData()
                        resetAndReloadFeed()
                        Toast.makeText(this@MainActivity, "Рекомендации сброшены", Toast.LENGTH_SHORT).show()
                    }
                    .setNegativeButton("Отмена", null)
                    .show()
            }
        }

        root.addView(topBar)
        root.addView(apiTitle)
        root.addView(userIdInput)
        root.addView(apiKeyRow)
        root.addView(statusText)
        root.addView(saveBtn)
        root.addView(footerNote)
        root.addView(recsTitle)
        root.addView(resetRecsBtn)
        scroll.addView(root)
        overlay.addView(scroll, FrameLayout.LayoutParams(-1, -1))

        settingsOverlay = overlay
        outerRoot.addView(overlay, FrameLayout.LayoutParams(-1, -1))
    }

    private fun closeSettingsOverlay() {
        authJob?.cancel()
        hideKeyboard()
        settingsOverlay?.let { outerRoot.removeView(it) }
        settingsOverlay = null
    }

    private fun openHistoryViewer(items: List<PostItem>, startPosition: Int) {
        if (items.isEmpty() || viewerOverlay != null) return
        val viewerPosts = items.map { it.copy() }.toMutableList()

        val overlay = FrameLayout(this).apply {
            setBackgroundColor(Color.BLACK)
            isClickable = true
            isFocusable = true
        }

        val viewerPager = ViewPager2(this).apply {
            orientation = ViewPager2.ORIENTATION_VERTICAL
            offscreenPageLimit = 2
        }

        lateinit var viewerAdapter: FeedAdapter
        viewerAdapter = createFeedAdapter(viewerPosts, { viewerAdapter }, allowRecUpdate = false)
        viewerPager.adapter = viewerAdapter
        viewerPager.setCurrentItem(startPosition.coerceIn(0, viewerPosts.lastIndex), false)

        val topBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(16), dp(26), dp(16), dp(12))
        }

        val counterText = TextView(this).apply {
            text = "${startPosition + 1} / ${viewerPosts.size}"
            textSize = 15f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.WHITE)
            setShadowLayer(6f, 1f, 2f, Color.BLACK)
            layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
        }

        val closeBtn = ImageView(this).apply {
            setImageResource(R.drawable.ic_close)
            setColorFilter(Color.WHITE)
            setPadding(dp(10), dp(10), dp(10), dp(10))
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.parseColor("#80000000"))
            }
            layoutParams = LinearLayout.LayoutParams(dp(40), dp(40))
            setOnClickListener { closeHistoryViewer() }
        }

        viewerPager.registerOnPageChangeCallback(object : ViewPager2.OnPageChangeCallback() {
            override fun onPageSelected(position: Int) {
                super.onPageSelected(position)
                counterText.text = "${position + 1} / ${viewerPosts.size}"
            }
        })

        topBar.addView(counterText)
        topBar.addView(closeBtn)

        overlay.addView(viewerPager, FrameLayout.LayoutParams(-1, -1))
        overlay.addView(topBar, FrameLayout.LayoutParams(-1, -2, Gravity.TOP))

        viewerOverlay = overlay
        outerRoot.addView(overlay, FrameLayout.LayoutParams(-1, -1))
        if (downloadProgressOverlay.visibility == View.VISIBLE) {
            (downloadProgressOverlay.layoutParams as FrameLayout.LayoutParams).bottomMargin = 0
            outerRoot.bringChildToFront(downloadProgressOverlay)
        }
    }

    private fun closeHistoryViewer() {
        viewerOverlay?.let { outerRoot.removeView(it) }
        viewerOverlay = null
        if (downloadProgressOverlay.visibility == View.VISIBLE) {
            (downloadProgressOverlay.layoutParams as FrameLayout.LayoutParams).bottomMargin = bottomBar.height
            outerRoot.bringChildToFront(downloadProgressOverlay)
        }
        refreshAccountData()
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
        val inactiveColor = Color.parseColor("#8E8E99")
        navLabels.forEachIndexed { index, label ->
            val isSelected = index == selectedIndex
            val color = if (isSelected) accentColor else inactiveColor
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
            setPadding(dp(16), dp(14), dp(16), dp(14))
            background = GradientDrawable().apply {
                cornerRadius = dp(14).toFloat()
                setColor(Color.parseColor("#1C1C24"))
                setStroke(2, Color.parseColor("#2E2E3A"))
            }
            layoutParams = LinearLayout.LayoutParams(-1, -2).apply { setMargins(0, 0, 0, dp(12)) }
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
        val (apiKeyRow, apiKeyInput) = createPasswordKeyField("API Key", prefs.getString("api_key", "") ?: "")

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
                setColor(accentColor)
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
                        outerRoot.removeView(overlay)
                        authOverlay = null
                        hideKeyboard()
                        refreshAccountData()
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
        overlay.addView(apiKeyRow)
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

    private fun applyPositivePostSignal(post: PostItem, strength: Float) {
        val prefs = repo.getPrefs()
        val uid = prefs.getString("user_id", "") ?: ""
        val key = prefs.getString("api_key", "") ?: ""
        lifecycleScope.launch(Dispatchers.IO) {
            val resolved = repo.resolveTagMetadata(post.tags, uid, key)
            repo.updateTagWeights(post.tags, strength)
            if (resolved && mainPager.currentItem == 2 && viewerOverlay == null) {
                withContext(Dispatchers.Main) { refreshTastesUi() }
            }
        }
    }

    private fun evaluateEngagement() {
        if (currentPosition !in feedPosts.indices || postEnterTimeMs == 0L) return
        val elapsedMs = SystemClock.elapsedRealtime() - postEnterTimeMs
        val post = feedPosts[currentPosition]
        if (repo.seenPostIds.add(post.id)) {
            repo.incrementStat("stat_views")
        }
        if (post.isLiked || post.isDisliked) return

        when {
            elapsedMs < 1500L -> repo.updateTagWeights(post.tags, -2f)
            elapsedMs in 4000L..9999L -> applyPositivePostSignal(post, 0.25f)
            elapsedMs >= 10000L -> applyPositivePostSignal(post, 0.5f)
        }
    }

    private fun syncReactionAcrossFeeds(source: PostItem) {
        for ((list, adapter) in listOf(feedPosts to feedAdapter, searchPosts to searchAdapter)) {
            val idx = list.indexOfFirst { it.id == source.id }
            if (idx >= 0 && list[idx] !== source) {
                list[idx].isLiked = source.isLiked
                list[idx].isDisliked = source.isDisliked
                list[idx].isDownloaded = source.isDownloaded
                adapter.notifyItemChanged(idx, "REACTION_UPDATE")
            }
        }
    }

    private fun toggleLike(
        targetAdapter: FeedAdapter,
        post: PostItem,
        position: Int,
        forceLike: Boolean,
        allowRecUpdate: Boolean
    ) {
        if (position == RecyclerView.NO_POSITION) return
        if (forceLike && post.isLiked) return

        val turningOn = if (forceLike) true else !post.isLiked
        if (turningOn && post.isDisliked) {
            post.isDisliked = false
            repo.incrementStat("stat_dislikes", -1)
            if (allowRecUpdate) {
                repo.updateTagWeights(post.tags, 6f)
                repo.updateOwnerWeight(post.owner, 3)
            }
        }

        post.isLiked = turningOn
        targetAdapter.notifyItemChanged(position, "REACTION_UPDATE")
        if (allowRecUpdate) {
            if (post.isLiked) {
                applyPositivePostSignal(post, 1.0f)
            } else {
                repo.updateTagWeights(post.tags, -4f)
            }
            repo.updateOwnerWeight(post.owner, if (post.isLiked) 2 else -2)
        }
        if (post.isLiked) repo.addLikedPost(post) else repo.removeLikedPost(post.id)
        syncReactionAcrossFeeds(post)
        if (mainPager.currentItem == 2 && viewerOverlay == null) refreshAccountData()
    }

    private fun toggleDislike(
        targetAdapter: FeedAdapter,
        post: PostItem,
        position: Int,
        allowRecUpdate: Boolean
    ) {
        if (position == RecyclerView.NO_POSITION) return

        val turningOn = !post.isDisliked
        if (turningOn && post.isLiked) {
            post.isLiked = false
            repo.removeLikedPost(post.id)
            if (allowRecUpdate) {
                repo.updateTagWeights(post.tags, -5f)
                repo.updateOwnerWeight(post.owner, -2)
            }
        }

        post.isDisliked = turningOn
        targetAdapter.notifyItemChanged(position, "REACTION_UPDATE")
        repo.incrementStat("stat_dislikes", if (post.isDisliked) 1 else -1)
        if (allowRecUpdate) {
            repo.updateTagWeights(post.tags, if (post.isDisliked) -6f else 6f)
            repo.updateOwnerWeight(post.owner, if (post.isDisliked) -3 else 3)
        }
        syncReactionAcrossFeeds(post)
        if (mainPager.currentItem == 2 && viewerOverlay == null) refreshAccountData()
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

    private fun downloadPost(
        targetAdapter: FeedAdapter,
        post: PostItem,
        position: Int,
        allowRecUpdate: Boolean
    ) {
        if (post.id in downloadingIds) return
        if (post.isDownloaded || repo.isPostDownloaded(post.id)) {
            if (!post.isDownloaded) {
                post.isDownloaded = true
                if (position != RecyclerView.NO_POSITION) {
                    targetAdapter.notifyItemChanged(position, "REACTION_UPDATE")
                }
                syncReactionAcrossFeeds(post)
            }
            AlertDialog.Builder(this)
                .setTitle("Скачать повторно?")
                .setMessage("Это фото уже было скачано ранее. Точно хотите скачать его ещё раз?")
                .setPositiveButton("Скачать") { _, _ ->
                    startDownload(targetAdapter, post, position, isRedownload = true, allowRecUpdate = allowRecUpdate)
                }
                .setNegativeButton("Отмена", null)
                .show()
            return
        }
        startDownload(targetAdapter, post, position, isRedownload = false, allowRecUpdate = allowRecUpdate)
    }

    private fun startDownload(
        targetAdapter: FeedAdapter,
        post: PostItem,
        position: Int,
        isRedownload: Boolean,
        allowRecUpdate: Boolean
    ) {
        if (!downloadingIds.add(post.id)) return
        val sessionId = ++activeDownloadSessionId
        showDownloadProgress(sessionId, 0)
        val prefs = repo.getPrefs()
        val uid = prefs.getString("user_id", "") ?: ""
        val key = prefs.getString("api_key", "") ?: ""

        lifecycleScope.launch(Dispatchers.IO) {
            try {
                repo.saveImageToGallery(post) { percent ->
                    runOnUiThread { showDownloadProgress(sessionId, percent) }
                }
                if (!isRedownload) {
                    if (allowRecUpdate) {
                        repo.resolveTagMetadata(post.tags, uid, key)
                        repo.updateTagWeights(post.tags, 1.5f)
                        repo.updateOwnerWeight(post.owner, 3)
                    }
                    repo.incrementStat("stat_downloads")
                }
                post.isDownloaded = true
                repo.addDownloadedPost(post)
                withContext(Dispatchers.Main) {
                    downloadingIds.remove(post.id)
                    if (position != RecyclerView.NO_POSITION) {
                        targetAdapter.notifyItemChanged(position, "REACTION_UPDATE")
                    }
                    syncReactionAcrossFeeds(post)
                    if (mainPager.currentItem == 2 && viewerOverlay == null) refreshAccountData()
                    if (sessionId == activeDownloadSessionId) {
                        showDownloadProgress(sessionId, 100)
                        activeDownloadSessionId++
                        hideDownloadProgress(450L)
                    }
                }
            } catch (e: Exception) {
                withContext(Dispatchers.Main) {
                    downloadingIds.remove(post.id)
                    if (sessionId == activeDownloadSessionId) {
                        activeDownloadSessionId++
                        hideDownloadProgress(0L)
                    }
                    Toast.makeText(this@MainActivity, formatErrorMessage(e), Toast.LENGTH_LONG).show()
                }
            }
        }
    }
}
