package com.ippa.ippabrowser

import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.ippa.ippabrowser.data.HistoryEntity
import com.ippa.ippabrowser.databinding.ItemHistoryBinding
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class HistoryAdapter(
    private val onClick: (HistoryEntity) -> Unit,
    private val onLongClick: (HistoryEntity) -> Unit
) : ListAdapter<HistoryEntity, HistoryAdapter.VH>(Diff) {

    private val timeFormat = SimpleDateFormat("dd/MM HH:mm", Locale.getDefault())

    object Diff : DiffUtil.ItemCallback<HistoryEntity>() {
        override fun areItemsTheSame(a: HistoryEntity, b: HistoryEntity) = a.id == b.id
        override fun areContentsTheSame(a: HistoryEntity, b: HistoryEntity) = a == b
    }

    class VH(val b: ItemHistoryBinding) : RecyclerView.ViewHolder(b.root)

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH =
        VH(ItemHistoryBinding.inflate(LayoutInflater.from(parent.context), parent, false))

    override fun onBindViewHolder(holder: VH, position: Int) {
        val e = getItem(position)
        holder.b.title.text = e.title
        holder.b.url.text = e.url
        holder.b.time.text = timeFormat.format(Date(e.visitedAt))
        holder.b.root.setOnClickListener { onClick(e) }
        holder.b.root.setOnLongClickListener { onLongClick(e); true }
    }
}
