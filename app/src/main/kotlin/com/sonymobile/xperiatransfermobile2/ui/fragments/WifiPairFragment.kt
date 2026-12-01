package com.sonymobile.xperiatransfermobile2.ui.fragments

import android.app.role.RoleManager
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.provider.Telephony
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import com.sonymobile.xperiatransfermobile2.R
import com.sonymobile.xperiatransfermobile2.communication.WifiDirectManager
import com.sonymobile.xperiatransfermobile2.databinding.FragmentWifiPairBinding
import com.sonymobile.xperiatransfermobile2.model.TransferRole
import com.sonymobile.xperiatransfermobile2.service.TransferCoordinator
import com.sonymobile.xperiatransfermobile2.service.TransferForegroundService
import com.sonymobile.xperiatransfermobile2.ui.MainActivity
import com.sonymobile.xperiatransfermobile2.ui.PeerAdapter
import kotlinx.coroutines.launch

class WifiPairFragment : Fragment() {
    private var _binding: FragmentWifiPairBinding? = null
    private val binding get() = _binding!!
    private var wifiDirectManager: WifiDirectManager? = null

    private val smsRoleLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) {
        Toast.makeText(requireContext(), "Default SMS role status updated", Toast.LENGTH_SHORT).show()
    }

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
        _binding = FragmentWifiPairBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        val ctx = requireContext()
        val mgr = WifiDirectManager(ctx, viewLifecycleOwner.lifecycleScope).also { wifiDirectManager = it }
        val isReceiver = TransferCoordinator.currentRole == TransferRole.RECEIVER

        if (isReceiver) {
            binding.pairTitle.setText(R.string.pair_title_receiver)
            binding.pairSubtitle.setText(R.string.pair_subtitle_receiver)
            binding.pairStatusText.setText(R.string.pair_status_listening)
            binding.receiverInfoCard.visibility = View.VISIBLE
            binding.senderPairContainer.visibility = View.GONE
            binding.receiverIpText.text = mgr.getLocalIpAddress() ?: "Waiting for Wi-Fi Direct..."

            binding.btnRequestSmsRole.setOnClickListener { requestDefaultSmsRole() }

            TransferForegroundService.start(ctx, "Waiting to receive data")
            TransferCoordinator.startReceiverServer(ctx) {
                (activity as? MainActivity)?.navigateTo(MainActivity.Step.PROGRESS)
            }
            mgr.start(isReceiver = true)
        } else {
            binding.pairTitle.setText(R.string.pair_title_sender)
            binding.pairSubtitle.setText(R.string.pair_subtitle_sender)
            binding.pairStatusText.setText(R.string.pair_status_searching)
            binding.receiverInfoCard.visibility = View.GONE
            binding.senderPairContainer.visibility = View.VISIBLE

            val adapter = PeerAdapter { peer ->
                if (peer.isWifiDirect) {
                    mgr.connectP2p(peer.address)
                } else {
                    (activity as? MainActivity)?.onPeerSelectedForSending(peer.address, peer.port)
                }
            }
            binding.peersRecycler.layoutManager = LinearLayoutManager(ctx)
            binding.peersRecycler.adapter = adapter

            binding.btnConnectManualIp.setOnClickListener {
                val ip = binding.manualIpInput.text?.toString()?.trim().orEmpty()
                if (ip.isEmpty()) {
                    Toast.makeText(ctx, "Please enter receiver IP address", Toast.LENGTH_SHORT).show()
                } else {
                    (activity as? MainActivity)?.onPeerSelectedForSending(ip, WifiDirectManager.TCP_PORT)
                }
            }

            viewLifecycleOwner.lifecycleScope.launch {
                mgr.peers.collect { adapter.submitList(it) }
            }
            viewLifecycleOwner.lifecycleScope.launch {
                mgr.statusText.collect { if (it.isNotBlank()) binding.pairStatusText.text = it }
            }
            viewLifecycleOwner.lifecycleScope.launch {
                mgr.p2pConnectedHost.collect { host ->
                    if (!host.isNullOrBlank()) {
                        (activity as? MainActivity)?.onPeerSelectedForSending(host, WifiDirectManager.TCP_PORT)
                    }
                }
            }
            mgr.start(isReceiver = false)
        }
    }

    private fun requestDefaultSmsRole() {
        val ctx = requireContext()
        if (Build.VERSION.SDK_INT >= 29) {
            val rm = ctx.getSystemService(RoleManager::class.java)
            if (rm != null && rm.isRoleAvailable(RoleManager.ROLE_SMS) && !rm.isRoleHeld(RoleManager.ROLE_SMS)) {
                smsRoleLauncher.launch(rm.createRequestRoleIntent(RoleManager.ROLE_SMS))
                return
            }
        }
        val intent = Intent(Telephony.Sms.Intents.ACTION_CHANGE_DEFAULT)
            .putExtra(Telephony.Sms.Intents.EXTRA_PACKAGE_NAME, ctx.packageName)
        smsRoleLauncher.launch(intent)
    }

    override fun onDestroyView() {
        super.onDestroyView()
        wifiDirectManager?.stop()
        wifiDirectManager = null
        _binding = null
    }
}
