package com.lurixs.pickme

import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.TextView
import androidx.recyclerview.widget.RecyclerView
import coil.ImageLoader
import coil.load

class PostGridAdapter(
    private val items: MutableList<PostItem>,
    private val imageLoader: ImageLoader,
    private val onItemClick: (Int) -> Unit
) : RecyclerView.Adapter<PostGridAdapter.GridViewHolder>() {

    class SquareFrameLayout(context: Context) : FrameLayout(context) {
        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            super.onMeasure(widthMeasureSpec, widthMeasureSpec)
        }
    }

    class GridViewHolder(
        val container: SquareFrameLayout,
        val imageView: ImageView,
        val gifBadge: TextView
    ) : RecyclerView.ViewHolder(container)

    fun submitList(newItems: List<PostItem>) {
        items.clear()
        items.addAll(newItems)
        notifyDataSetChanged()
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): GridViewHolder {
        val context = parent.context
        val density = context.resources.displayMetrics.density
        fun dp(value: Int): Int = (value * density).toInt()

        val container = SquareFrameLayout(context).apply {
            layoutParams = ViewGroup.MarginLayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                val gap = dp(1)
                setMargins(gap, gap, gap, gap)
            }
            setBackgroundColor(Color.parseColor("#181820"))
        }

        val imageView = ImageView(context).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
        }
        container.addView(
            imageView,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        )

        val gifBadge = TextView(context).apply {
            text = "GIF"
            textSize = 10f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.WHITE)
            setPadding(dp(6), dp(2), dp(6), dp(2))
            background = GradientDrawable().apply {
                cornerRadius = dp(4).toFloat()
                setColor(Color.parseColor("#B3000000"))
            }
            visibility = View.GONE
        }
        container.addView(
            gifBadge,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT,
                FrameLayout.LayoutParams.WRAP_CONTENT,
                Gravity.TOP or Gravity.END
            ).apply {
                setMargins(0, dp(6), dp(6), 0)
            }
        )

        val holder = GridViewHolder(container, imageView, gifBadge)
        container.setOnClickListener {
            val pos = holder.adapterPosition
            if (pos != RecyclerView.NO_POSITION) onItemClick(pos)
        }
        return holder
    }

    override fun onBindViewHolder(holder: GridViewHolder, position: Int) {
        val item = items[position]
        holder.imageView.load(item.sampleUrl, imageLoader) {
            crossfade(true)
        }
        val isGif = item.fileUrl.substringBefore('?').lowercase().endsWith(".gif")
        holder.gifBadge.visibility = if (isGif) View.VISIBLE else View.GONE
    }

    override fun getItemCount(): Int = items.size
}
