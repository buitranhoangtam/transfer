package com.sonymobile.xperiatransfermobile2.ui.fragments

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.fragment.app.Fragment
import com.sonymobile.xperiatransfermobile2.BuildConfig
import com.sonymobile.xperiatransfermobile2.R
import com.sonymobile.xperiatransfermobile2.databinding.FragmentAboutBinding
import com.sonymobile.xperiatransfermobile2.ui.MainActivity

/**
 * Detailed About screen mirroring Sony Xperia Transfer 2 documentation,
 * supported content/methods/devices, notes, trademarks, and open-source licenses entry.
 */
class AboutFragment : Fragment() {
    private var _binding: FragmentAboutBinding? = null
    private val binding get() = _binding!!

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        _binding = FragmentAboutBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        binding.aboutVersionText.text = getString(
            R.string.about_version_fmt,
            BuildConfig.VERSION_NAME,
            BuildConfig.VERSION_CODE
        )
        binding.cardOpenSourceLicenses.setOnClickListener {
            (activity as? MainActivity)?.navigateTo(MainActivity.Step.OPEN_SOURCE)
        }
    }

    override fun onDestroyView() {
        super.onDestroyView()
        _binding = null
    }
}
