package com.sonymobile.xperiatransfermobile2.ui

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.recyclerview.widget.RecyclerView
import com.sonymobile.xperiatransfermobile2.databinding.ItemContentCategoryBinding
import com.sonymobile.xperiatransfermobile2.databinding.ItemPeerDeviceBinding
import com.sonymobile.xperiatransfermobile2.model.CategorySummary
import com.sonymobile.xperiatransfermobile2.model.PeerDevice
import com.sonymobile.xperiatransfermobile2.model.formatBytes

class PeerAdapter(
    private val onClick: (PeerDevice) -> Unit
) : RecyclerView.Adapter<PeerAdapter.VH>() {

    private var items: List<PeerDevice> = emptyList()

    fun submitList(list: List<PeerDevice>) {
        items = list
        notifyDataSetChanged()
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
        val binding = ItemPeerDeviceBinding.inflate(LayoutInflater.from(parent.context), parent, false)
        return VH(binding)
    }

    override fun onBindViewHolder(holder: VH, position: Int) {
        val item = items[position]
        holder.binding.peerName.text = item.name
        holder.binding.peerAddress.text = if (item.isWifiDirect) "Wi-Fi Direct • ${item.address}" else "Wi-Fi LAN • ${item.address}:${item.port}"
        holder.binding.root.setOnClickListener { onClick(item) }
    }

    override fun getItemCount(): Int = items.size

    class VH(val binding: ItemPeerDeviceBinding) : RecyclerView.ViewHolder(binding.root)
}

class CategoryAdapter(
    private val selectable: Boolean,
    private val onSelectionChanged: () -> Unit = {}
) : RecyclerView.Adapter<CategoryAdapter.VH>() {

    private var items: List<CategorySummary> = emptyList()

    fun submitList(list: List<CategorySummary>) {
        items = list
        notifyDataSetChanged()
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
        val binding = ItemContentCategoryBinding.inflate(LayoutInflater.from(parent.context), parent, false)
        return VH(binding)
    }

    override fun onBindViewHolder(holder: VH, position: Int) {
        val item = items[position]
        val b = holder.binding
        b.categoryIcon.setImageResource(item.category.iconRes)
        b.categoryTitle.text = item.category.displayName

        if (selectable) {
            b.categoryCheckbox.visibility = View.VISIBLE
            b.categoryDetail.text = "${item.itemCount} items • ${formatBytes(item.totalBytes)}"
            b.categoryCheckbox.setOnCheckedChangeListener(null)
            b.categoryCheckbox.isChecked = item.selected
            b.categoryCheckbox.setOnCheckedChangeListener { _, checked ->
                item.selected = checked
                onSelectionChanged()
            }
            b.root.setOnClickListener {
                item.selected = !item.selected
                b.categoryCheckbox.isChecked = item.selected
                onSelectionChanged()
            }
        } else {
            b.categoryCheckbox.visibility = View.GONE
            val status = item.statusText.ifBlank { "Pending" }
            b.categoryDetail.text = "${item.processedCount}/${item.itemCount} items • ${formatBytes(item.processedBytes)} • $status"
        }
    }

    override fun getItemCount(): Int = items.size

    class VH(val binding: ItemContentCategoryBinding) : RecyclerView.ViewHolder(binding.root)
}
