package com.example.privatediary

import android.graphics.Color
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.TextView
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class DiaryAdapter(
    private val onEntryClick: (DiaryEntry) -> Unit,
    private val onMoreClick: (View, DiaryEntry) -> Unit
) : ListAdapter<DiaryEntry, DiaryAdapter.DiaryViewHolder>(DiaryDiffCallback()) {

    private var primaryTextColor: Int = Color.WHITE
    private var secondaryTextColor: Int = Color.parseColor("#AAAAAA")

    fun updateTextColor(primary: Int, secondary: Int) {
        this.primaryTextColor = primary
        this.secondaryTextColor = secondary
        notifyDataSetChanged()
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): DiaryViewHolder {
        val view = LayoutInflater.from(parent.context)
            .inflate(R.layout.item_diary, parent, false)
        return DiaryViewHolder(view, onEntryClick, onMoreClick)
    }

    override fun onBindViewHolder(holder: DiaryViewHolder, position: Int) {
        holder.bind(getItem(position), primaryTextColor, secondaryTextColor)
    }

    class DiaryViewHolder(
        itemView: View,
        private val onClick: (DiaryEntry) -> Unit,
        private val onMore: (View, DiaryEntry) -> Unit
    ) : RecyclerView.ViewHolder(itemView) {
        private val ivIcon: ImageView = itemView.findViewById(R.id.iv_icon)
        private val tvTitle: TextView = itemView.findViewById(R.id.tv_title)
        private val tvSubtitle: TextView = itemView.findViewById(R.id.tv_subtitle)
        private val btnMore: ImageButton = itemView.findViewById(R.id.btn_more)
        private val dateFormat = SimpleDateFormat("MMM dd, yyyy", Locale.getDefault())
        private val timeFormat = SimpleDateFormat("h:mm a", Locale.getDefault())

        fun bind(entry: DiaryEntry, primaryColor: Int, secondaryColor: Int) {
            tvTitle.text = entry.title.ifEmpty { "Untitled" }
            tvTitle.setTextColor(primaryColor)
            
            val dateStr = dateFormat.format(Date(entry.timestamp))
            val timeStr = timeFormat.format(Date(entry.timestamp))
            
            tvSubtitle.text = "$dateStr • $timeStr"
            tvSubtitle.setTextColor(secondaryColor)
            
            if (entry.isFolder) {
                ivIcon.setImageResource(R.drawable.ic_folder)
            } else {
                ivIcon.setImageResource(R.drawable.ic_document)
            }
            
            // Fix: If the entry color is white and the theme text is black (White theme),
            // use the primary text color (black) for visibility.
            val finalIconColor = if (entry.color == Color.WHITE && primaryColor == Color.BLACK) {
                primaryColor
            } else {
                entry.color
            }
            
            ivIcon.setColorFilter(finalIconColor)
            btnMore.setColorFilter(secondaryColor)

            itemView.setOnClickListener { onClick(entry) }
            btnMore.setOnClickListener { onMore(it, entry) }
        }
    }

    class DiaryDiffCallback : DiffUtil.ItemCallback<DiaryEntry>() {
        override fun areItemsTheSame(oldItem: DiaryEntry, newItem: DiaryEntry): Boolean = oldItem.id == newItem.id
        override fun areContentsTheSame(oldItem: DiaryEntry, newItem: DiaryEntry): Boolean = oldItem == newItem
    }
}
