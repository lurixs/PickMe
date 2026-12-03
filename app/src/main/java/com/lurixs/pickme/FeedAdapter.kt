package com.lurixs.pickme

import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.view.GestureDetector
import android.view.Gravity
import android.view.MotionEvent
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.recyclerview.widget.RecyclerView
import coil.ImageLoader
import coil.load

class FeedAdapter(
    private val items: List<PostItem>,
    private val imageLoader: ImageLoader,
    private val onLikeClick: (PostItem, Int) -> Unit,
    private val onDoubleTapLike: (PostItem, Int) -> Unit,
    private val onDislikeClick: (PostItem, Int) -> Unit,
    private val onSaveClick: (PostItem, Int) -> Unit,
    private val onFirstImageReady: (() -> Unit)? = null
) : RecyclerView.Adapter<FeedAdapter.PostViewHolder>() {

    class PostViewHolder(
        val container: FrameLayout,
        val imageView: ImageView,
        val tagsText: TextView,
        val likeBtn: ImageView,
        val dislikeBtn: ImageView,
        val dislikeBg: GradientDrawable,
        val saveBtn: ImageView,
        val saveBg: GradientDrawable
    ) : RecyclerView.ViewHolder(container)

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): PostViewHolder {
        val context = parent.context
        val density = context.resources.displayMetrics.density
        fun dp(value: Int): Int = (value * density).toInt()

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
            setMargins(dp(16), 0, dp(16), dp(16))
        }
        container.addView(tagsText, tagsParams)

        val rightPanel = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
        }

        val btnSize = dp(48)
        val btnPad = dp(12)
        fun createCircleButton(iconRes: Int): Pair<ImageView, GradientDrawable> {
            val bg = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.parseColor("#66000000"))
            }
            val btn = ImageView(context).apply {
                setImageResource(iconRes)
                scaleType = ImageView.ScaleType.FIT_CENTER
                setPadding(btnPad, btnPad, btnPad, btnPad)
                background = bg
                layoutParams = LinearLayout.LayoutParams(btnSize, btnSize).apply {
                    setMargins(0, dp(6), 0, dp(6))
                }
            }
            return btn to bg
        }

        val (likeBtn, _) = createCircleButton(R.drawable.ic_heart_outline)
        val (dislikeBtn, dislikeBg) = createCircleButton(R.drawable.ic_thumb_down)
        val (saveBtn, saveBg) = createCircleButton(R.drawable.ic_download)

        rightPanel.addView(likeBtn)
        rightPanel.addView(dislikeBtn)
        rightPanel.addView(saveBtn)

        val panelParams = FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.WRAP_CONTENT,
            FrameLayout.LayoutParams.WRAP_CONTENT,
            Gravity.BOTTOM or Gravity.END
        ).apply {
            setMargins(0, 0, dp(12), dp(72))
        }
        container.addView(rightPanel, panelParams)

        val holder = PostViewHolder(container, imageView, tagsText, likeBtn, dislikeBtn, dislikeBg, saveBtn, saveBg)

        val gestureDetector = GestureDetector(context, object : GestureDetector.SimpleOnGestureListener() {
            override fun onDown(e: MotionEvent): Boolean = true

            override fun onDoubleTap(e: MotionEvent): Boolean {
                val pos = holder.adapterPosition
                if (pos != RecyclerView.NO_POSITION) {
                    showHeartBurst(container, e.x, e.y, dp(88), dp(32).toFloat())
                    onDoubleTapLike(items[pos], pos)
                }
                return true
            }
        })

        imageView.setOnTouchListener { _, event ->
            gestureDetector.onTouchEvent(event)
            true
        }

        return holder
    }

    private fun showHeartBurst(container: FrameLayout, x: Float, y: Float, size: Int, liftPx: Float) {
        val heart = ImageView(container.context).apply {
            setImageResource(R.drawable.ic_heart_filled)
            scaleType = ImageView.ScaleType.FIT_CENTER
        }

        val params = FrameLayout.LayoutParams(size, size).apply {
            leftMargin = (x - size / 2f).toInt()
            topMargin = (y - size / 2f).toInt()
        }
        container.addView(heart, params)

        heart.scaleX = 0.3f
        heart.scaleY = 0.3f
        heart.alpha = 1f

        heart.animate()
            .scaleX(1.3f)
            .scaleY(1.3f)
            .setDuration(180)
            .withEndAction {
                heart.animate()
                    .alpha(0f)
                    .translationYBy(-liftPx)
                    .setDuration(350)
                    .withEndAction { container.removeView(heart) }
                    .start()
            }
            .start()
    }

    private fun bindReactionState(holder: PostViewHolder, item: PostItem) {
        holder.likeBtn.setImageResource(
            if (item.isLiked) R.drawable.ic_heart_filled else R.drawable.ic_heart_outline
        )
        holder.dislikeBg.setColor(
            if (item.isDisliked) Color.parseColor("#CCFF2E63") else Color.parseColor("#66000000")
        )
        holder.dislikeBtn.alpha = if (item.isDisliked) 1f else 0.9f
        holder.saveBg.setColor(
            if (item.isDownloaded) Color.parseColor("#CCFF2E63") else Color.parseColor("#66000000")
        )
        holder.saveBtn.alpha = if (item.isDownloaded) 1f else 0.9f
    }

    override fun onBindViewHolder(holder: PostViewHolder, position: Int, payloads: MutableList<Any>) {
        if (payloads.contains("REACTION_UPDATE")) {
            bindReactionState(holder, items[position])
        } else {
            super.onBindViewHolder(holder, position, payloads)
        }
    }

    override fun onBindViewHolder(holder: PostViewHolder, position: Int) {
        val item = items[position]

        val urlToLoad = if (item.fileUrl.endsWith(".gif", ignoreCase = true)) item.fileUrl else item.sampleUrl
        holder.imageView.load(urlToLoad, imageLoader) {
            crossfade(false)
            if (position == 0 && onFirstImageReady != null) {
                listener(
                    onSuccess = { _, _ -> onFirstImageReady.invoke() },
                    onError = { _, _ -> onFirstImageReady.invoke() }
                )
            }
        }

        holder.tagsText.text = item.tags.take(8).joinToString("  ") { "#$it" }
        bindReactionState(holder, item)

        holder.likeBtn.setOnClickListener { onLikeClick(item, holder.adapterPosition) }
        holder.dislikeBtn.setOnClickListener { onDislikeClick(item, holder.adapterPosition) }
        holder.saveBtn.setOnClickListener { onSaveClick(item, holder.adapterPosition) }
    }

    override fun getItemCount(): Int = items.size
}
