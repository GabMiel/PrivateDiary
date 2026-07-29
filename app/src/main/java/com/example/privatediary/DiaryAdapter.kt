package com.example.privatediary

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

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): DiaryViewHolder {
        val view = LayoutInflater.from(parent.context)
            .inflate(R.layout.item_diary, parent, false)
        return DiaryViewHolder(view, onEntryClick, onMoreClick)
    }

    override fun onBindViewHolder(holder: DiaryViewHolder, position: Int) {
        holder.bind(getItem(position))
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

        fun bind(entry: DiaryEntry) {
            tvTitle.text = entry.title.ifEmpty { "Untitled" }
            val dateStr = dateFormat.format(Date(entry.timestamp))
            val timeStr = timeFormat.format(Date(entry.timestamp))
            
            tvSubtitle.text = "$dateStr • $timeStr"
            
            if (entry.isFolder) {
                ivIcon.setImageResource(android.R.drawable.ic_menu_view)
            } else {
                ivIcon.setImageResource(android.R.drawable.ic_menu_edit)
            }
            
            ivIcon.setColorFilter(entry.color)

            itemView.setOnClickListener { onClick(entry) }
            btnMore.setOnClickListener { onMore(it, entry) }
        }
    }

    class DiaryDiffCallback : DiffUtil.ItemCallback<DiaryEntry>() {
        override fun areItemsTheSame(oldItem: DiaryEntry, newItem: DiaryEntry): Boolean = oldItem.id == newItem.id
        override fun areContentsTheSame(oldItem: DiaryEntry, newItem: DiaryEntry): Boolean = oldItem == newItem
    }
}
