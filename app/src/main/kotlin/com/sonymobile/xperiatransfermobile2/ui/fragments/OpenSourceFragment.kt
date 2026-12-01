package com.sonymobile.xperiatransfermobile2.ui.fragments

import android.os.Bundle
import android.util.TypedValue
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.fragment.app.Fragment
import com.sonymobile.xperiatransfermobile2.R
import com.sonymobile.xperiatransfermobile2.databinding.FragmentOpenSourceBinding

/**
 * Displays complete open-source license notices for libraries included in
 * original Xperia Transfer 2 and the Kotlin/AndroidX stack.
 */
class OpenSourceFragment : Fragment() {
    private var _binding: FragmentOpenSourceBinding? = null
    private val binding get() = _binding!!

    private data class LicenseEntry(
        val name: String,
        val homepage: String,
        val licenseName: String,
        val notice: String
    )

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        _binding = FragmentOpenSourceBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        val ctx = requireContext()
        val dp = resources.displayMetrics.density
        val primaryColor = ContextCompat.getColor(ctx, R.color.primary_text_color)
        val secondaryColor = ContextCompat.getColor(ctx, R.color.secondary_text_color)
        val accentColor = ContextCompat.getColor(ctx, R.color.sony_blue)

        val entries = listOf(
            LicenseEntry(
                name = "dd-plist",
                homepage = "https://github.com/3breadt/dd-plist",
                licenseName = "MIT License",
                notice = "Copyright (c) 2012 Daniel Dreibrodt\n\n" +
                    "Permission is hereby granted, free of charge, to any person obtaining a copy " +
                    "of this software and associated documentation files (the \"Software\"), to deal " +
                    "in the Software without restriction, including without limitation the rights " +
                    "to use, copy, modify, merge, publish, distribute, sublicense, and/or sell " +
                    "copies of the Software, and to permit persons to whom the Software is " +
                    "furnished to do so, subject to the following conditions:\n\n" +
                    "The above copyright notice and this permission notice shall be included in all " +
                    "copies or substantial portions of the Software.\n\n" +
                    "THE SOFTWARE IS PROVIDED \"AS IS\", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR " +
                    "IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY, " +
                    "FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE " +
                    "AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER " +
                    "LIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM, " +
                    "OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN THE SOFTWARE."
            ),
            LicenseEntry(
                name = "The Legion of the Bouncy Castle",
                homepage = "https://www.bouncycastle.org/",
                licenseName = "MIT-style Bouncy Castle License",
                notice = "Copyright (c) 2000 - 2013 The Legion of the Bouncy Castle Inc.\n\n" +
                    "Permission is hereby granted, free of charge, to any person obtaining a copy " +
                    "of this software and associated documentation files (the \"Software\"), to deal " +
                    "in the Software without restriction, including without limitation the rights " +
                    "to use, copy, modify, merge, publish, distribute, sublicense, and/or sell " +
                    "copies of the Software, and to permit persons to whom the Software is " +
                    "furnished to do so, subject to the following conditions:\n\n" +
                    "The above copyright notice and this permission notice shall be included in all " +
                    "copies or substantial portions of the Software.\n\n" +
                    "THE SOFTWARE IS PROVIDED \"AS IS\", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR " +
                    "IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY, " +
                    "FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT."
            ),
            LicenseEntry(
                name = "Gson",
                homepage = "https://github.com/google/gson",
                licenseName = "Apache License, Version 2.0",
                notice = "Copyright (c) 2008 Google Inc.\n\n" +
                    "Licensed under the Apache License, Version 2.0 (the \"License\"); " +
                    "you may not use this file except in compliance with the License. " +
                    "You may obtain a copy of the License at http://www.apache.org/licenses/LICENSE-2.0\n\n" +
                    "Unless required by applicable law or agreed to in writing, software " +
                    "distributed under the License is distributed on an \"AS IS\" BASIS, " +
                    "WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied. " +
                    "See the License for the specific language governing permissions and " +
                    "limitations under the License."
            ),
            LicenseEntry(
                name = "AndroidX Libraries (AppCompat, Core KTX, Fragment, Lifecycle, RecyclerView, ViewPager2, DrawerLayout, ConstraintLayout)",
                homepage = "https://developer.android.com/jetpack/androidx",
                licenseName = "Apache License, Version 2.0",
                notice = "Copyright (c) The Android Open Source Project\n\n" +
                    "Licensed under the Apache License, Version 2.0 (the \"License\"); " +
                    "you may not use this file except in compliance with the License. " +
                    "You may obtain a copy of the License at http://www.apache.org/licenses/LICENSE-2.0\n\n" +
                    "Unless required by applicable law or agreed to in writing, software " +
                    "distributed under the License is distributed on an \"AS IS\" BASIS, " +
                    "WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied."
            ),
            LicenseEntry(
                name = "Material Components for Android",
                homepage = "https://github.com/material-components/material-components-android",
                licenseName = "Apache License, Version 2.0",
                notice = "Copyright (c) Google LLC\n\n" +
                    "Licensed under the Apache License, Version 2.0 (the \"License\"); " +
                    "you may not use this file except in compliance with the License. " +
                    "You may obtain a copy of the License at http://www.apache.org/licenses/LICENSE-2.0"
            ),
            LicenseEntry(
                name = "Kotlin Standard Library & Kotlinx Coroutines",
                homepage = "https://github.com/Kotlin/kotlinx.coroutines",
                licenseName = "Apache License, Version 2.0",
                notice = "Copyright (c) 2016-2024 JetBrains s.r.o. and Kotlin Programming Language contributors.\n\n" +
                    "Licensed under the Apache License, Version 2.0 (the \"License\"); " +
                    "you may not use this file except in compliance with the License. " +
                    "You may obtain a copy of the License at http://www.apache.org/licenses/LICENSE-2.0"
            )
        )

        binding.ossContainer.removeAllViews()
        entries.forEachIndexed { index, entry ->
            val card = LinearLayout(ctx).apply {
                orientation = LinearLayout.VERTICAL
                setBackgroundResource(R.drawable.bg_xperia_card)
                elevation = 2 * dp
                val pad = (16 * dp).toInt()
                setPadding(pad, pad, pad, pad)
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply {
                    topMargin = if (index == 0) 0 else (12 * dp).toInt()
                }
            }

            val titleTv = TextView(ctx).apply {
                text = entry.name
                setTextColor(primaryColor)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
                setTypeface(typeface, android.graphics.Typeface.BOLD)
            }

            val metaTv = TextView(ctx).apply {
                text = "${entry.licenseName} • ${entry.homepage}"
                setTextColor(accentColor)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                setPadding(0, (4 * dp).toInt(), 0, (8 * dp).toInt())
            }

            val bodyTv = TextView(ctx).apply {
                text = entry.notice
                setTextColor(secondaryColor)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                setLineSpacing(0f, 1.25f)
            }

            card.addView(titleTv)
            card.addView(metaTv)
            card.addView(bodyTv)
            binding.ossContainer.addView(card)
        }
    }

    override fun onDestroyView() {
        super.onDestroyView()
        _binding = null
    }
}
