package com.sonymobile.xperiatransfermobile2.ui.fragments

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.text.InputType
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.core.content.ContextCompat
import androidx.fragment.app.Fragment
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.sonymobile.xperiatransfermobile2.R
import com.sonymobile.xperiatransfermobile2.databinding.FragmentThrowIdBinding
import com.sonymobile.xperiatransfermobile2.databinding.ItemThrowPeerBinding
import com.sonymobile.xperiatransfermobile2.throwid.ThrowIdEngine
import com.sonymobile.xperiatransfermobile2.throwid.ThrowPeer
import com.sonymobile.xperiatransfermobile2.throwid.ThrowScreenCaptureService
import com.sonymobile.xperiatransfermobile2.ui.ThrowViewerActivity
import kotlinx.coroutines.launch

class ThrowIdFragment : Fragment() {

    private var _binding: FragmentThrowIdBinding? = null
    private val binding get() = _binding!!

    private val peerAdapter = ThrowPeerAdapter { peer ->
        promptPinAndLaunchViewer(peer)
    }

    private val screenCaptureLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == Activity.RESULT_OK && result.data != null) {
            val intent = Intent(requireContext(), ThrowScreenCaptureService::class.java).apply {
                putExtra(ThrowScreenCaptureService.EXTRA_RESULT_CODE, result.resultCode)
                putExtra(ThrowScreenCaptureService.EXTRA_RESULT_DATA, result.data)
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                requireContext().startForegroundService(intent)
            } else {
                requireContext().startService(intent)
            }
        } else {
            Toast.makeText(requireContext(), "Screen capture permission denied", Toast.LENGTH_SHORT).show()
        }
    }

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        _binding = FragmentThrowIdBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)

        binding.rvThrowPeers.layoutManager = LinearLayoutManager(requireContext())
        binding.rvThrowPeers.adapter = peerAdapter

        binding.btnRefreshPin.setOnClickListener {
            ThrowIdEngine.refreshPinNow()
        }

        binding.btnToggleShare.setOnClickListener {
            if (ThrowIdEngine.hostState.value.isHosting) {
                val stopIntent = Intent(requireContext(), ThrowScreenCaptureService::class.java).apply {
                    action = ThrowScreenCaptureService.ACTION_STOP
                }
                requireContext().startService(stopIntent)
            } else {
                val mgr = requireContext().getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
                screenCaptureLauncher.launch(mgr.createScreenCaptureIntent())
            }
        }

        binding.btnEnableRemote.setOnClickListener {
            Toast.makeText(
                requireContext(),
                "Enable 'Xperia ThrowID™ Remote Control' in Accessibility Settings",
                Toast.LENGTH_LONG
            ).show()
            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
        }

        ThrowIdEngine.ensurePinLoop(requireContext())
        ThrowIdEngine.startDiscovery(requireContext())

        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                launch {
                    ThrowIdEngine.hostState.collect { state ->
                        binding.tvThrowPinCode.text = state.pinCode
                        binding.tvPinCountdown.text = "${state.secondsRemaining}s"
                        binding.progressPinTimer.progress = state.secondsRemaining
                        binding.tvHostStatus.text = state.statusText
                        binding.btnToggleShare.text = if (state.isHosting) {
                            getString(R.string.throwid_stop_sharing)
                        } else {
                            getString(R.string.throwid_start_sharing)
                        }
                        val tintColor = if (state.isHosting) R.color.sony_red else R.color.sony_blue
                        binding.btnToggleShare.setBackgroundColor(ContextCompat.getColor(requireContext(), tintColor))

                        binding.btnEnableRemote.text = if (state.remoteControlEnabled) {
                            "Remote ON"
                        } else {
                            getString(R.string.throwid_remote_permission)
                        }
                    }
                }
                launch {
                    ThrowIdEngine.discoveredPeers.collect { peers ->
                        peerAdapter.submitList(peers)
                        binding.tvNoPeersHint.visibility = if (peers.isEmpty()) View.VISIBLE else View.GONE
                    }
                }
            }
        }
    }

    private fun promptPinAndLaunchViewer(peer: ThrowPeer) {
        val input = EditText(requireContext()).apply {
            hint = "6-digit ThrowID™ PIN"
            inputType = InputType.TYPE_CLASS_NUMBER
        }
        AlertDialog.Builder(requireContext())
            .setTitle("Connect to ${peer.deviceName}")
            .setMessage("Enter the 6-digit code shown on ${peer.deviceName}:")
            .setView(input)
            .setPositiveButton("Connect") { _, _ ->
                val pin = input.text.toString().trim()
                if (pin.length == 6) {
                    launchViewer(peer.hostAddress, peer.tcpPort, pin, peer.deviceName)
                } else {
                    Toast.makeText(requireContext(), "PIN must be 6 digits", Toast.LENGTH_SHORT).show()
                }
            }
            .setNegativeButton(R.string.btn_cancel, null)
            .show()
    }

    private fun launchViewer(host: String, port: Int, pin: String, peerName: String) {
        val intent = Intent(requireContext(), ThrowViewerActivity::class.java).apply {
            putExtra(ThrowViewerActivity.EXTRA_HOST, host)
            putExtra(ThrowViewerActivity.EXTRA_PORT, port)
            putExtra(ThrowViewerActivity.EXTRA_PIN, pin)
            putExtra(ThrowViewerActivity.EXTRA_PEER_NAME, peerName)
        }
        startActivity(intent)
    }

    override fun onDestroyView() {
        _binding = null
        super.onDestroyView()
    }

    private class ThrowPeerAdapter(
        private val onClick: (ThrowPeer) -> Unit
    ) : RecyclerView.Adapter<ThrowPeerAdapter.VH>() {

        private var items: List<ThrowPeer> = emptyList()

        fun submitList(newItems: List<ThrowPeer>) {
            items = newItems
            notifyDataSetChanged()
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
            val b = ItemThrowPeerBinding.inflate(LayoutInflater.from(parent.context), parent, false)
            return VH(b)
        }

        override fun onBindViewHolder(holder: VH, position: Int) {
            val item = items[position]
            holder.binding.tvPeerDeviceName.text = item.deviceName
            val remoteLabel = if (item.remoteControlReady) "Remote Control Ready" else "View Only"
            holder.binding.tvPeerMeta.text = "${item.hostAddress} • $remoteLabel"
            holder.binding.root.setOnClickListener { onClick(item) }
        }

        override fun getItemCount(): Int = items.size

        class VH(val binding: ItemThrowPeerBinding) : RecyclerView.ViewHolder(binding.root)
    }
}
