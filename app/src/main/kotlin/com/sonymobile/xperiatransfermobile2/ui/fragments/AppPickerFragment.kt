package com.sonymobile.xperiatransfermobile2.ui.fragments

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.sonymobile.xperiatransfermobile2.R
import com.sonymobile.xperiatransfermobile2.databinding.FragmentAppPickerBinding
import com.sonymobile.xperiatransfermobile2.databinding.ItemInstalledAppBinding
import com.sonymobile.xperiatransfermobile2.model.formatBytes
import com.sonymobile.xperiatransfermobile2.quickshare.ApkInstallHelper
import com.sonymobile.xperiatransfermobile2.quickshare.InstalledAppItem
import com.sonymobile.xperiatransfermobile2.quickshare.QuickSendPayload
import com.sonymobile.xperiatransfermobile2.quickshare.QuickShareManager
import com.sonymobile.xperiatransfermobile2.ui.MainActivity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class AppPickerFragment : Fragment() {
    private var _binding: FragmentAppPickerBinding? = null
    private val binding get() = _binding!!

    private enum class FilterMode { ALL, SPLIT, SELECTED }

    private var allApps: List<InstalledAppItem> = emptyList()
    private var queuedPackages: Set<String> = emptySet()
    private var searchQuery: String = ""
    private var filterMode: FilterMode = FilterMode.ALL
    private var adapter: InstalledAppAdapter? = null

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
        _binding = FragmentAppPickerBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        val ctx = requireContext()
        queuedPackages = QuickShareManager.getQueuedPackageNames()

        val appAdapter = InstalledAppAdapter(queuedPackages) {
            onSelectionChanged()
        }
        adapter = appAdapter
        binding.appPickerRecycler.layoutManager = LinearLayoutManager(ctx)
        binding.appPickerRecycler.adapter = appAdapter

        binding.pickerFilterChips.setOnCheckedStateChangeListener { _, checkedIds ->
            filterMode = when (checkedIds.firstOrNull()) {
                R.id.chip_filter_split -> FilterMode.SPLIT
                R.id.chip_filter_selected -> FilterMode.SELECTED
                else -> FilterMode.ALL
            }
            applyFilters()
        }

        binding.btnPickerClear.setOnClickListener {
            allApps.forEach { it.selected = false }
            appAdapter.notifyDataSetChanged()
            onSelectionChanged()
            if (filterMode == FilterMode.SELECTED) applyFilters()
        }

        binding.pickerLoading.visibility = View.VISIBLE
        viewLifecycleOwner.lifecycleScope.launch {
            val loaded = withContext(Dispatchers.IO) {
                ApkInstallHelper.loadInstalledUserApps(ctx)
            }
            if (_binding == null) return@launch
            allApps = loaded
            binding.pickerLoading.visibility = View.GONE
            applyFilters()
            onSelectionChanged()
        }
    }

    fun updateSearchQuery(query: String) {
        searchQuery = query.trim().lowercase()
        applyFilters()
    }

    fun confirmSelection() {
        val chosen = allApps.filter { it.selected }.map { QuickSendPayload.AppBundle(it) }
        QuickShareManager.addQueuedPayloads(chosen)
        (activity as? MainActivity)?.onBackPressedDispatcher?.onBackPressed()
    }

    private fun applyFilters() {
        val b = _binding ?: return
        val filtered = allApps.filter { item ->
            val matchesMode = when (filterMode) {
                FilterMode.ALL -> true
                FilterMode.SPLIT -> item.isSplit
                FilterMode.SELECTED -> item.selected
            }
            val matchesQuery = searchQuery.isEmpty() ||
                item.label.lowercase().contains(searchQuery) ||
                item.packageName.lowercase().contains(searchQuery)
            matchesMode && matchesQuery
        }
        adapter?.submitList(filtered)
        b.pickerEmptyText.visibility = if (filtered.isEmpty() && allApps.isNotEmpty()) View.VISIBLE else View.GONE
    }

    private fun onSelectionChanged() {
        val b = _binding ?: return
        val selected = allApps.filter { it.selected }
        val count = selected.size
        val totalBytes = selected.sumOf { it.totalBytes }
        b.btnPickerClear.visibility = if (count > 0) View.VISIBLE else View.GONE
        b.pickerSubtitle.text = if (count > 0) {
            "$count selected (${formatBytes(totalBytes)}) • ${allApps.size} user apps"
        } else {
            "${allApps.size} user apps • Tap to select"
        }
        (activity as? MainActivity)?.updatePickerChrome(count, totalBytes)
        if (filterMode == FilterMode.SELECTED) {
            applyFilters()
        }
    }

    override fun onDestroyView() {
        super.onDestroyView()
        adapter = null
        _binding = null
    }

    private class InstalledAppAdapter(
        private val queuedPackages: Set<String>,
        private val onToggle: () -> Unit
    ) : RecyclerView.Adapter<InstalledAppAdapter.VH>() {

        private var items: List<InstalledAppItem> = emptyList()

        fun submitList(newItems: List<InstalledAppItem>) {
            items = newItems
            notifyDataSetChanged()
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
            val b = ItemInstalledAppBinding.inflate(LayoutInflater.from(parent.context), parent, false)
            return VH(b)
        }

        override fun onBindViewHolder(holder: VH, position: Int) {
            val item = items[position]
            val b = holder.binding
            b.appIcon.setImageDrawable(item.icon)
            b.appLabel.text = item.label
            val splitTag = if (item.isSplit) " • Split APK" else ""
            val queueTag = if (queuedPackages.contains(item.packageName)) " • In queue" else ""
            b.appMeta.text = "${formatBytes(item.totalBytes)}$splitTag$queueTag"
            b.appCheckbox.setOnCheckedChangeListener(null)
            b.appCheckbox.isChecked = item.selected
            b.appCheckbox.setOnCheckedChangeListener { _, checked ->
                item.selected = checked
                onToggle()
            }
            b.root.setOnClickListener {
                item.selected = !item.selected
                b.appCheckbox.isChecked = item.selected
                onToggle()
            }
        }

        override fun getItemCount(): Int = items.size

        class VH(val binding: ItemInstalledAppBinding) : RecyclerView.ViewHolder(binding.root)
    }
}
