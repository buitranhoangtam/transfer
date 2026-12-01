package com.sonymobile.xperiatransfermobile2.ui.fragments

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import com.google.android.material.button.MaterialButton
import com.sonymobile.xperiatransfermobile2.databinding.FragmentQuickShareBinding
import com.sonymobile.xperiatransfermobile2.model.formatBytes
import com.sonymobile.xperiatransfermobile2.quickshare.ApkInstallHelper
import com.sonymobile.xperiatransfermobile2.quickshare.QuickSendPayload
import com.sonymobile.xperiatransfermobile2.quickshare.QuickShareManager
import com.sonymobile.xperiatransfermobile2.ui.MainActivity
import com.sonymobile.xperiatransfermobile2.ui.PeerAdapter
import kotlinx.coroutines.launch

class QuickShareFragment : Fragment() {
    private var _binding: FragmentQuickShareBinding? = null
    private val binding get() = _binding!!

    private val filePickerLauncher = registerForActivityResult(
        ActivityResultContracts.OpenMultipleDocuments()
    ) { uris ->
        val ctx = context ?: return@registerForActivityResult
        if (uris.isEmpty()) return@registerForActivityResult
        val picked = uris.mapNotNull { QuickShareManager.resolveUriFile(ctx, it) }
        QuickShareManager.addQueuedPayloads(picked)
    }

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
        _binding = FragmentQuickShareBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        val ctx = requireContext()
        QuickShareManager.start(ctx)

        val peerAdapter = PeerAdapter { peer ->
            val currentQueue = QuickShareManager.queuedPayloads.value
            if (currentQueue.isEmpty()) {
                Toast.makeText(ctx, "Pick files or apps first, then tap a device", Toast.LENGTH_SHORT).show()
            } else {
                QuickShareManager.sendPayloads(ctx, peer, currentQueue)
            }
        }
        binding.quickPeersRecycler.layoutManager = LinearLayoutManager(ctx)
        binding.quickPeersRecycler.adapter = peerAdapter

        binding.btnPickFiles.setOnClickListener {
            filePickerLauncher.launch(arrayOf("*/*"))
        }
        binding.btnPickApps.setOnClickListener {
            (activity as? MainActivity)?.navigateTo(MainActivity.Step.PICK_APPS)
        }
        binding.btnClearQueue.setOnClickListener {
            QuickShareManager.clearQueuedPayloads()
        }
        binding.btnQuickSendIp.setOnClickListener {
            val ip = binding.quickManualIpInput.text?.toString()?.trim().orEmpty()
            val currentQueue = QuickShareManager.queuedPayloads.value
            if (ip.isEmpty()) {
                Toast.makeText(ctx, "Enter receiver IP address", Toast.LENGTH_SHORT).show()
            } else if (currentQueue.isEmpty()) {
                Toast.makeText(ctx, "Pick files or apps first", Toast.LENGTH_SHORT).show()
            } else {
                val peer = com.sonymobile.xperiatransfermobile2.model.PeerDevice(
                    id = "manual_$ip",
                    name = ip,
                    address = ip,
                    isWifiDirect = false,
                    port = 49154
                )
                QuickShareManager.sendPayloads(ctx, peer, currentQueue)
            }
        }

        viewLifecycleOwner.lifecycleScope.launch {
            QuickShareManager.queuedPayloads.collect { list ->
                updateQueueUi(list)
            }
        }

        viewLifecycleOwner.lifecycleScope.launch {
            QuickShareManager.nearbyPeers.collect { list ->
                peerAdapter.submitList(list)
                binding.quickEmptyPeers.visibility = if (list.isEmpty()) View.VISIBLE else View.GONE
            }
        }

        viewLifecycleOwner.lifecycleScope.launch {
            QuickShareManager.uiState.collect { st ->
                val ip = QuickShareManager.getLocalIpAddress()
                val ipSuffix = if (!ip.isNullOrBlank() && !st.isBusy) " • My IP: $ip" else ""
                binding.quickStatusText.text = "${st.statusMessage}$ipSuffix"
                binding.quickProgressContainer.visibility = if (st.isBusy) View.VISIBLE else View.GONE
                binding.quickProgressBar.setProgressCompat(st.progressPercent, true)
                binding.quickProgressPercent.text = "${st.progressPercent}%"

                binding.receivedApksContainer.removeAllViews()
                if (st.receivedAppBundles.isNotEmpty()) {
                    binding.receivedApksContainer.visibility = View.VISIBLE
                    st.receivedAppBundles.forEach { bundle ->
                        val btn = MaterialButton(ctx).apply {
                            text = "Install ${bundle.label}"
                            isAllCaps = false
                            setOnClickListener {
                                ApkInstallHelper.installApkFiles(ctx, bundle.apkFiles)
                            }
                        }
                        binding.receivedApksContainer.addView(btn)
                    }
                } else {
                    binding.receivedApksContainer.visibility = View.GONE
                }
            }
        }
    }

    private fun updateQueueUi(queuedPayloads: List<QuickSendPayload>) {
        if (queuedPayloads.isEmpty()) {
            binding.queueCard.visibility = View.GONE
        } else {
            binding.queueCard.visibility = View.VISIBLE
            val total = queuedPayloads.sumOf {
                when (it) {
                    is QuickSendPayload.UriFile -> it.size
                    is QuickSendPayload.AppBundle -> it.app.totalBytes
                }
            }
            binding.queueSummaryText.text = "${queuedPayloads.size} selected (${formatBytes(total)})"
        }
    }

    override fun onDestroyView() {
        super.onDestroyView()
        _binding = null
    }
}
