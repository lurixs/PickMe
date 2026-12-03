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
    private val onSaveClick: (PostItem) -> Unit,
    private val onFirstImageReady: (() -> Unit)? = null
) : RecyclerView.Adapter<FeedAdapter.PostViewHolder>() {

    class PostViewHolder(
        val container: FrameLayout,
        val imageView: ImageView,
        val tagsText: TextView,
        val likeBtn: TextView,
        val dislikeBtn: TextView,
        val dislikeBg: GradientDrawable,
        val saveBtn: TextView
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
            setMargins(36, 0, 180, 40)
        }
        container.addView(tagsText, tagsParams)

        val rightPanel = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
        }

        fun createCircleButton(iconText: String): Pair<TextView, GradientDrawable> {
            val bg = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.parseColor("#66000000"))
            }
            val btn = TextView(context).apply {
                text = iconText
                textSize = 24f
                gravity = Gravity.CENTER
                setTextColor(Color.WHITE)
                background = bg
                layoutParams = LinearLayout.LayoutParams(130, 130).apply {
                    setMargins(0, 14, 0, 14)
                }
            }
            return btn to bg
        }

        val (likeBtn, _) = createCircleButton("🤍")
        val (dislikeBtn, dislikeBg) = createCircleButton("👎")
        val (saveBtn, _) = createCircleButton("⬇️")

        rightPanel.addView(likeBtn)
        rightPanel.addView(dislikeBtn)
        rightPanel.addView(saveBtn)

        val panelParams = FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.WRAP_CONTENT,
            FrameLayout.LayoutParams.WRAP_CONTENT,
            Gravity.BOTTOM or Gravity.END
        ).apply {
            setMargins(0, 0, 28, 44)
        }
        container.addView(rightPanel, panelParams)

        val holder = PostViewHolder(container, imageView, tagsText, likeBtn, dislikeBtn, dislikeBg, saveBtn)

        val gestureDetector = GestureDetector(context, object : GestureDetector.SimpleOnGestureListener() {
            override fun onDown(e: MotionEvent): Boolean = true

            override fun onDoubleTap(e: MotionEvent): Boolean {
                val pos = holder.adapterPosition
                if (pos != RecyclerView.NO_POSITION) {
                    showHeartBurst(container, e.x, e.y)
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

    private fun showHeartBurst(container: FrameLayout, x: Float, y: Float) {
        val heart = TextView(container.context).apply {
            text = "❤️"
            textSize = 72f
            gravity = Gravity.CENTER
        }

        val size = 240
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
                    .translationYBy(-80f)
                    .setDuration(350)
                    .withEndAction { container.removeView(heart) }
                    .start()
            }
            .start()
    }

    private fun bindReactionState(holder: PostViewHolder, item: PostItem) {
        holder.likeBtn.text = if (item.isLiked) "❤️" else "🤍"
        holder.dislikeBg.setColor(
            if (item.isDisliked) Color.parseColor("#CCFF2E63") else Color.parseColor("#66000000")
        )
        holder.dislikeBtn.alpha = if (item.isDisliked) 1f else 0.85f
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
        holder.saveBtn.setOnClickListener { onSaveClick(item) }
    }

    override fun getItemCount(): Int = items.size
}
