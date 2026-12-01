package com.sonymobile.xperiatransfermobile2.ui.fragments

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.fragment.app.Fragment
import com.sonymobile.xperiatransfermobile2.databinding.FragmentPrepareDevicesBinding
import com.sonymobile.xperiatransfermobile2.ui.MainActivity

class PrepareDevicesFragment : Fragment() {
    private var _binding: FragmentPrepareDevicesBinding? = null
    private val binding get() = _binding!!

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
        _binding = FragmentPrepareDevicesBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        binding.btnGrantPermissions.setOnClickListener {
            (activity as? MainActivity)?.requestAllTransferPermissions()
        }
        binding.btnPrepareContinue.setOnClickListener {
            (activity as? MainActivity)?.navigateTo(MainActivity.Step.MODE)
        }
    }

    override fun onDestroyView() {
        super.onDestroyView()
        _binding = null
    }
}
