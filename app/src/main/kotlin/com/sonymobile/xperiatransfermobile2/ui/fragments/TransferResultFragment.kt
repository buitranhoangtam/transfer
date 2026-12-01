package com.sonymobile.xperiatransfermobile2.ui.fragments

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.fragment.app.Fragment
import androidx.recyclerview.widget.LinearLayoutManager
import com.sonymobile.xperiatransfermobile2.databinding.FragmentTransferResultBinding
import com.sonymobile.xperiatransfermobile2.model.TransferPhase
import com.sonymobile.xperiatransfermobile2.service.TransferCoordinator
import com.sonymobile.xperiatransfermobile2.ui.CategoryAdapter
import com.sonymobile.xperiatransfermobile2.ui.MainActivity

class TransferResultFragment : Fragment() {
    private var _binding: FragmentTransferResultBinding? = null
    private val binding get() = _binding!!

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
        _binding = FragmentTransferResultBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        val state = TransferCoordinator.state.value
        when (state.phase) {
            TransferPhase.COMPLETED -> {
                binding.resultTitle.text = "Transfer complete"
                binding.resultSubtitle.text = "All selected categories have been processed."
            }
            TransferPhase.CANCELLED -> {
                binding.resultTitle.text = "Transfer cancelled"
                binding.resultSubtitle.text = "The transfer session was stopped."
            }
            TransferPhase.FAILED -> {
                binding.resultTitle.text = "Transfer interrupted"
                binding.resultSubtitle.text = state.errorMessage ?: "A connection error occurred."
            }
            else -> Unit
        }

        val adapter = CategoryAdapter(selectable = false)
        binding.resultRecycler.layoutManager = LinearLayoutManager(requireContext())
        binding.resultRecycler.adapter = adapter
        adapter.submitList(state.categories)

        binding.btnResultDone.setOnClickListener {
            (activity as? MainActivity)?.navigateTo(MainActivity.Step.WELCOME, addToBackStack = false)
        }
    }

    override fun onDestroyView() {
        super.onDestroyView()
        _binding = null
    }
}
