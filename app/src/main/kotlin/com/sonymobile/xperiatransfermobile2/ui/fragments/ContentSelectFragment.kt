package com.sonymobile.xperiatransfermobile2.ui.fragments

import android.os.Bundle
import android.os.Environment
import android.os.StatFs
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Toast
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import com.sonymobile.xperiatransfermobile2.R
import com.sonymobile.xperiatransfermobile2.databinding.FragmentContentSelectBinding
import com.sonymobile.xperiatransfermobile2.model.CategorySummary
import com.sonymobile.xperiatransfermobile2.model.formatBytes
import com.sonymobile.xperiatransfermobile2.service.TransferCoordinator
import com.sonymobile.xperiatransfermobile2.service.TransferForegroundService
import com.sonymobile.xperiatransfermobile2.ui.CategoryAdapter
import com.sonymobile.xperiatransfermobile2.ui.MainActivity
import kotlinx.coroutines.launch

class ContentSelectFragment : Fragment() {
    private var _binding: FragmentContentSelectBinding? = null
    private val binding get() = _binding!!
    private var currentList: List<CategorySummary> = emptyList()
    private lateinit var adapter: CategoryAdapter

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
        _binding = FragmentContentSelectBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        val ctx = requireContext()
        adapter = CategoryAdapter(selectable = true) { updateSummary() }
        binding.contentCategoriesRecycler.layoutManager = LinearLayoutManager(ctx)
        binding.contentCategoriesRecycler.adapter = adapter

        val stat = StatFs(Environment.getDataDirectory().path)
        binding.selectFreeSpaceText.text = "Available storage: ${formatBytes(stat.availableBytes)}"

        binding.selectAllRow.setOnClickListener {
            val newState = !binding.selectAllCheckbox.isChecked
            currentList.forEach { if (it.itemCount > 0) it.selected = newState }
            adapter.notifyDataSetChanged()
            updateSummary()
        }
        binding.selectAllCheckbox.setOnClickListener {
            val newState = binding.selectAllCheckbox.isChecked
            currentList.forEach { if (it.itemCount > 0) it.selected = newState }
            adapter.notifyDataSetChanged()
            updateSummary()
        }

        TransferCoordinator.scanDeviceContent(ctx)
        viewLifecycleOwner.lifecycleScope.launch {
            TransferCoordinator.scannedCategories.collect { list ->
                currentList = list.map { it.copy() }
                adapter.submitList(currentList)
                updateSummary()
            }
        }

        binding.btnStartTransfer.setOnClickListener {
            triggerStartTransfer()
        }
    }

    fun triggerStartTransfer() {
        val ctx = context ?: return
        val selected = currentList.filter { it.selected && it.itemCount > 0 }
        if (selected.isEmpty()) {
            Toast.makeText(ctx, "Please select at least 1 category with data", Toast.LENGTH_SHORT).show()
            return
        }
        val main = activity as? MainActivity ?: return
        val host = main.getSelectedHost()
        if (host.isNullOrBlank()) {
            Toast.makeText(ctx, "Receiver IP address is missing", Toast.LENGTH_SHORT).show()
            return
        }
        TransferForegroundService.start(ctx, "Sending data")
        TransferCoordinator.connectAndSend(ctx, host, main.getSelectedPort(), selected) {
            main.navigateTo(MainActivity.Step.PROGRESS)
        }
        main.navigateTo(MainActivity.Step.PROGRESS)
    }

    private fun updateSummary() {
        val selected = currentList.filter { it.selected }
        val total = selected.sumOf { it.totalBytes }
        binding.selectSummaryText.text = getString(R.string.select_summary_fmt, selected.size, formatBytes(total))
        val nonEmpty = currentList.filter { it.itemCount > 0 }
        binding.selectAllCheckbox.isChecked = nonEmpty.isNotEmpty() && nonEmpty.all { it.selected }
    }

    override fun onDestroyView() {
        super.onDestroyView()
        _binding = null
    }
}
