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

        val holder = PostViewHolder(container, imageView, tagsText, likeBtn, saveBtn, settingsBtn)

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

    // Частичное обновление: меняем только сердечко без перезагрузки картинки (убирает мигание)
    override fun onBindViewHolder(holder: PostViewHolder, position: Int, payloads: MutableList<Any>) {
        if (payloads.contains("LIKE_UPDATE")) {
            holder.likeBtn.text = if (items[position].isLiked) "❤️" else "🤍"
        } else {
            super.onBindViewHolder(holder, position, payloads)
        }
    }

    override fun onBindViewHolder(holder: PostViewHolder, position: Int) {
        val item = items[position]

        val urlToLoad = if (item.fileUrl.endsWith(".gif", ignoreCase = true)) item.fileUrl else item.sampleUrl
        holder.imageView.load(urlToLoad, imageLoader) {
            crossfade(false)
        }

        holder.tagsText.text = item.tags.take(8).joinToString("  ") { "#$it" }
        holder.likeBtn.text = if (item.isLiked) "❤️" else "🤍"

        holder.likeBtn.setOnClickListener { onLikeClick(item, holder.adapterPosition) }
        holder.saveBtn.setOnClickListener { onSaveClick(item) }
        holder.settingsBtn.setOnClickListener { onSettingsClick() }
    }

    override fun getItemCount(): Int = items.size
}
