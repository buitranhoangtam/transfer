package com.sonymobile.xperiatransfermobile2.ui.fragments

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import com.sonymobile.xperiatransfermobile2.R
import com.sonymobile.xperiatransfermobile2.databinding.FragmentTransferProgressBinding
import com.sonymobile.xperiatransfermobile2.model.TransferPhase
import com.sonymobile.xperiatransfermobile2.model.TransferRole
import com.sonymobile.xperiatransfermobile2.model.formatBytes
import com.sonymobile.xperiatransfermobile2.service.TransferCoordinator
import com.sonymobile.xperiatransfermobile2.service.TransferForegroundService
import com.sonymobile.xperiatransfermobile2.ui.CategoryAdapter
import com.sonymobile.xperiatransfermobile2.ui.MainActivity
import kotlinx.coroutines.launch

class TransferProgressFragment : Fragment() {
    private var _binding: FragmentTransferProgressBinding? = null
    private val binding get() = _binding!!

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
        _binding = FragmentTransferProgressBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        val ctx = requireContext()
        val adapter = CategoryAdapter(selectable = false)
        binding.transferCategoriesRecycler.layoutManager = LinearLayoutManager(ctx)
        binding.transferCategoriesRecycler.adapter = adapter

        binding.transferTitle.setText(
            if (TransferCoordinator.currentRole == TransferRole.SENDER) {
                R.string.transfer_sending_title
            } else {
                R.string.transfer_receiving_title
            }
        )

        viewLifecycleOwner.lifecycleScope.launch {
            TransferCoordinator.state.collect { state ->
                binding.transferPeerText.text = if (state.peerName.isNotBlank()) "Device: ${state.peerName}" else ""
                binding.transferProgressBar.setProgressCompat(state.percent, true)
                binding.transferPercentText.text = "${state.percent}%"
                val speed = if (state.speedBytesPerSec > 0L) " • ${formatBytes(state.speedBytesPerSec)}/s" else ""
                binding.transferStatsText.text =
                    "${formatBytes(state.bytesTransferred)} / ${formatBytes(state.totalBytes)}$speed"
                binding.transferCurrentItem.text = state.currentItemName
                adapter.submitList(state.categories)

                if (state.phase == TransferPhase.COMPLETED ||
                    state.phase == TransferPhase.FAILED ||
                    state.phase == TransferPhase.CANCELLED
                ) {
                    TransferForegroundService.stop(ctx)
                    (activity as? MainActivity)?.navigateTo(MainActivity.Step.RESULT, addToBackStack = false)
                }
            }
        }
    }

    override fun onDestroyView() {
        super.onDestroyView()
        _binding = null
    }
}
