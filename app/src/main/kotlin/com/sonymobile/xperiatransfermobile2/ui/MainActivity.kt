package com.sonymobile.xperiatransfermobile2.ui

import android.Manifest
import android.animation.ValueAnimator
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.RenderEffect
import android.graphics.Shader
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Bundle
import android.view.View
import android.view.ViewOutlineProvider
import android.view.animation.PathInterpolator
import android.view.inputmethod.InputMethodManager
import android.widget.Toast
import androidx.annotation.DrawableRes
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.coordinatorlayout.widget.CoordinatorLayout
import androidx.core.content.ContextCompat
import androidx.core.graphics.ColorUtils
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.widget.doAfterTextChanged
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import com.sonyericsson.ui.XperiaChrome
import com.sonyericsson.ui.XperiaDrawer
import com.sonymobile.xperiatransfermobile2.R
import com.sonymobile.xperiatransfermobile2.databinding.ActivityMainBinding
import com.sonymobile.xperiatransfermobile2.databinding.DialogIncomingQuickShareBinding
import com.sonymobile.xperiatransfermobile2.model.TransferRole
import com.sonymobile.xperiatransfermobile2.model.formatBytes
import com.sonymobile.xperiatransfermobile2.quickshare.QuickShareManager
import com.sonymobile.xperiatransfermobile2.service.TransferCoordinator
import com.sonymobile.xperiatransfermobile2.ui.fragments.AboutFragment
import com.sonymobile.xperiatransfermobile2.ui.fragments.AppPickerFragment
import com.sonymobile.xperiatransfermobile2.ui.fragments.ContentSelectFragment
import com.sonymobile.xperiatransfermobile2.ui.fragments.HomePagerFragment
import com.sonymobile.xperiatransfermobile2.ui.fragments.OpenSourceFragment
import com.sonymobile.xperiatransfermobile2.ui.fragments.PrepareDevicesFragment
import com.sonymobile.xperiatransfermobile2.ui.fragments.SenderReceiverFragment
import com.sonymobile.xperiatransfermobile2.ui.fragments.ThrowIdFragment
import com.sonymobile.xperiatransfermobile2.ui.fragments.TransferProgressFragment
import com.sonymobile.xperiatransfermobile2.ui.fragments.TransferResultFragment
import com.sonymobile.xperiatransfermobile2.ui.fragments.WifiPairFragment
import kotlinx.coroutines.launch

class MainActivity : AppCompatActivity() {

    enum class Step {
        WELCOME,
        PICK_APPS,
        PREPARE,
        MODE,
        PAIR,
        SELECT_CONTENT,
        PROGRESS,
        RESULT,
        THROW_ID,
        ABOUT,
        OPEN_SOURCE
    }

    private lateinit var binding: ActivityMainBinding
    private var currentStep = Step.WELCOME
    private var homeTabIndex = 0
    private var selectedHost: String? = null
    private var selectedPort: Int = 49152
    private val morphInterpolator = PathInterpolator(0.2f, 0f, 0f, 1f)
    private var leftCircleAnimator: ValueAnimator? = null
    private var rightCircleAnimator: ValueAnimator? = null
    private var activeOfferDialog: AlertDialog? = null
    private var isPickerSearchExpanded = false
    private var pickerSelectedCount = 0
    private var currentBackdropRes: Int = 0
    private val legacyBlurredBackdropCache = mutableMapOf<Int, Bitmap>()

    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { results ->
        val denied = results.filterValues { !it }.keys
        if (denied.isEmpty()) {
            Toast.makeText(this, "All transfer permissions granted", Toast.LENGTH_SHORT).show()
        } else {
            Toast.makeText(this, "Some permissions were denied (${denied.size})", Toast.LENGTH_SHORT).show()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        setupInsets()
        setupBackdropBlur()
        setupPersistentChrome()
        setupDrawer()
        setupBackHandler()
        setupQuickShareObserver()

        if (savedInstanceState == null) {
            navigateTo(Step.WELCOME, addToBackStack = false)
        }
    }

    private fun setupQuickShareObserver() {
        QuickShareManager.start(this)
        lifecycleScope.launch {
            QuickShareManager.incomingOffer.collect { offer ->
                activeOfferDialog?.dismiss()
                activeOfferDialog = null
                if (offer != null) {
                    val dialogBinding = DialogIncomingQuickShareBinding.inflate(layoutInflater)
                    dialogBinding.incomingOfferHeader.text =
                        "${offer.senderName} wants to send ${offer.itemCount} items (${formatBytes(offer.totalBytes)})"
                    dialogBinding.incomingOfferSummary.text = offer.summary

                    val dialog = AlertDialog.Builder(this@MainActivity)
                        .setView(dialogBinding.root)
                        .setCancelable(false)
                        .create()
                    dialog.window?.setBackgroundDrawableResource(android.R.color.transparent)

                    dialogBinding.btnOfferDecline.setOnClickListener {
                        dialog.dismiss()
                        offer.decision.complete(false)
                    }
                    dialogBinding.btnOfferAccept.setOnClickListener {
                        dialog.dismiss()
                        offer.decision.complete(true)
                        if (currentStep == Step.WELCOME) {
                            selectHomeTab(1)
                        }
                    }
                    dialog.show()
                    activeOfferDialog = dialog
                }
            }
        }
    }

    private fun setupInsets() {
        val dp = resources.displayMetrics.density
        val baseBottom = (12 * dp).toInt()
        ViewCompat.setOnApplyWindowInsetsListener(binding.mainCoordinator) { _, insets ->
            val navBars = insets.getInsets(WindowInsetsCompat.Type.navigationBars())
            val imeInsets = insets.getInsets(WindowInsetsCompat.Type.ime())
            val bottomBars = maxOf(navBars.bottom, imeInsets.bottom)

            val params = binding.floatingChromeRow.layoutParams as CoordinatorLayout.LayoutParams
            params.bottomMargin = baseBottom + bottomBars
            binding.floatingChromeRow.layoutParams = params

            val top = insets.getInsets(WindowInsetsCompat.Type.statusBars()).top
            val imeVisible = insets.isVisible(WindowInsetsCompat.Type.ime())
            val containerBottom = if (imeVisible) imeInsets.bottom else 0
            binding.fragmentContainer.setPadding(0, top, 0, containerBottom)
            insets
        }
    }

    private fun setupPersistentChrome() {
        val surface = ContextCompat.getColor(this, R.color.surface_color)
        val textColor = ContextCompat.getColor(this, R.color.primary_text_color)
        val isLight = ColorUtils.calculateLuminance(surface) > 0.5

        XperiaChrome.initializeGlass(binding.centerPillGlass, binding.rightCircleGlass)
        XperiaChrome.initializeGlass(binding.leftCircleGlass, binding.rightCircleGlass)
        XperiaChrome.styleFloatingNavigation(
            binding.mainContentSource,
            binding.centerPillGlass,
            binding.centerPillShadow,
            binding.rightCircleGlass,
            surface
        )

        val leftMint = ColorUtils.setAlphaComponent(
            if (isLight) Color.rgb(184, 230, 201) else Color.rgb(28, 56, 39),
            217
        )
        binding.leftCircleGlass.apply {
            backdropSource = binding.mainContentSource
            enableAdaptiveTint = false
            glassTint = leftMint
            blurAmount = 0.08f
            cornerRadius = 999f
            bevelWidth = 0f
            refractionHeight = 0f
            enableEdgeHighlight = false
            outlineProvider = ViewOutlineProvider.BACKGROUND
            clipToOutline = true
        }
        binding.leftCircleIcon.setColorFilter(textColor)
        binding.rightCircleIcon.setColorFilter(Color.WHITE)
        binding.btnPillSearch.setColorFilter(textColor)
        binding.pillSearchIcon.setColorFilter(textColor)
        binding.btnPillSearchClose.setColorFilter(textColor)

        binding.leftCircleGlass.setOnClickListener {
            when (currentStep) {
                Step.WELCOME -> binding.mainDrawer.openDrawer(binding.mainDrawerGlass)
                Step.PROGRESS -> confirmCancelTransfer()
                else -> onBackPressedDispatcher.onBackPressed()
            }
        }

        binding.tabTransfer.setOnClickListener { selectHomeTab(0) }
        binding.tabQuickShare.setOnClickListener { selectHomeTab(1) }

        binding.btnPillSearch.setOnClickListener { enterPickerSearchMode() }
        binding.pillPickerSummary.setOnClickListener { enterPickerSearchMode() }
        binding.btnPillSearchClose.setOnClickListener {
            if (!binding.pillSearchInput.text.isNullOrEmpty()) {
                binding.pillSearchInput.setText("")
            } else {
                exitPickerSearchMode()
            }
        }
        binding.pillSearchInput.doAfterTextChanged { text ->
            val frag = supportFragmentManager.findFragmentById(R.id.fragment_container) as? AppPickerFragment
            frag?.updateSearchQuery(text?.toString().orEmpty())
        }

        binding.rightCircleGlass.setOnClickListener {
            when (currentStep) {
                Step.WELCOME -> navigateTo(Step.PREPARE)
                Step.PICK_APPS -> {
                    val frag = supportFragmentManager.findFragmentById(R.id.fragment_container) as? AppPickerFragment
                    frag?.confirmSelection()
                }
                Step.PREPARE -> navigateTo(Step.MODE)
                Step.SELECT_CONTENT -> {
                    val frag = supportFragmentManager.findFragmentById(R.id.fragment_container) as? ContentSelectFragment
                    frag?.triggerStartTransfer()
                }
                Step.RESULT -> navigateTo(Step.WELCOME, addToBackStack = false)
                Step.PROGRESS -> confirmCancelTransfer()
                else -> Unit
            }
        }
    }

    private fun setupDrawer() {
        val surface = ContextCompat.getColor(this, R.color.surface_color)
        val text = ContextCompat.getColor(this, R.color.primary_text_color)
        XperiaDrawer.bind(
            binding.mainDrawer,
            binding.mainDrawerGlass,
            binding.mainDrawerNavigation,
            binding.mainContentSource,
            binding.drawerHeaderAnchor,
            surface,
            text,
            getString(R.string.xperia_wordmark),
            getString(R.string.xperia_close_navigation)
        )

        binding.mainDrawerNavigation.setNavigationItemSelectedListener { item ->
            binding.mainDrawer.closeDrawer(binding.mainDrawerGlass)
            when (item.itemId) {
                R.id.nav_transfer -> navigateTo(Step.MODE)
                R.id.nav_throw_id -> navigateTo(Step.THROW_ID)
                R.id.nav_guide -> navigateTo(Step.PREPARE)
                R.id.nav_permissions -> requestAllTransferPermissions()
                R.id.nav_about -> navigateTo(Step.ABOUT)
                R.id.nav_open_source -> navigateTo(Step.OPEN_SOURCE)
            }
            true
        }
    }

    private fun setupBackHandler() {
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (binding.mainDrawer.isDrawerOpen(binding.mainDrawerGlass)) {
                    binding.mainDrawer.closeDrawer(binding.mainDrawerGlass)
                    return
                }
                if (currentStep == Step.PICK_APPS && isPickerSearchExpanded) {
                    exitPickerSearchMode()
                    return
                }
                if (supportFragmentManager.backStackEntryCount > 0) {
                    supportFragmentManager.popBackStack()
                    syncStepFromCurrentFragment()
                } else if (currentStep != Step.WELCOME) {
                    navigateTo(Step.WELCOME, addToBackStack = false)
                } else {
                    finish()
                }
            }
        })
    }

    fun navigateTo(step: Step, addToBackStack: Boolean = true) {
        if (isPickerSearchExpanded && step != Step.PICK_APPS) {
            exitPickerSearchMode(restoreCircles = false)
        }
        currentStep = step
        val fragment: Fragment = when (step) {
            Step.WELCOME -> HomePagerFragment()
            Step.PICK_APPS -> AppPickerFragment()
            Step.PREPARE -> PrepareDevicesFragment()
            Step.MODE -> SenderReceiverFragment()
            Step.PAIR -> WifiPairFragment()
            Step.SELECT_CONTENT -> ContentSelectFragment()
            Step.PROGRESS -> TransferProgressFragment()
            Step.RESULT -> TransferResultFragment()
            Step.THROW_ID -> ThrowIdFragment()
            Step.ABOUT -> AboutFragment()
            Step.OPEN_SOURCE -> OpenSourceFragment()
        }
        val tx = supportFragmentManager.beginTransaction()
            .setCustomAnimations(
                R.anim.xperia_slide_in_right,
                R.anim.xperia_slide_out_left,
                R.anim.xperia_slide_in_left,
                R.anim.xperia_slide_out_right
            )
            .replace(R.id.fragment_container, fragment, step.name)
        if (addToBackStack) tx.addToBackStack(step.name)
        tx.commit()
        updateChromeForStep(step)
    }

    fun onPeerSelectedForSending(host: String, port: Int) {
        selectedHost = host
        selectedPort = port
        navigateTo(Step.SELECT_CONTENT)
    }

    fun getSelectedHost(): String? = selectedHost
    fun getSelectedPort(): Int = selectedPort

    fun requestAllTransferPermissions() {
        val perms = mutableListOf(
            Manifest.permission.ACCESS_FINE_LOCATION,
            Manifest.permission.READ_CONTACTS,
            Manifest.permission.WRITE_CONTACTS,
            Manifest.permission.READ_CALL_LOG,
            Manifest.permission.WRITE_CALL_LOG,
            Manifest.permission.READ_SMS,
            Manifest.permission.READ_CALENDAR,
            Manifest.permission.WRITE_CALENDAR
        )
        if (Build.VERSION.SDK_INT >= 33) {
            perms.add(Manifest.permission.NEARBY_WIFI_DEVICES)
            perms.add(Manifest.permission.READ_MEDIA_IMAGES)
            perms.add(Manifest.permission.READ_MEDIA_VIDEO)
            perms.add(Manifest.permission.READ_MEDIA_AUDIO)
            perms.add(Manifest.permission.POST_NOTIFICATIONS)
        } else {
            perms.add(Manifest.permission.READ_EXTERNAL_STORAGE)
        }
        permissionLauncher.launch(perms.toTypedArray())
    }

    private fun syncStepFromCurrentFragment() {
        binding.fragmentContainer.post {
            val tag = supportFragmentManager.findFragmentById(R.id.fragment_container)?.tag
            val step = Step.entries.firstOrNull { it.name == tag } ?: Step.WELCOME
            currentStep = step
            updateChromeForStep(step)
        }
    }

    fun onHomeTabSelectedFromPager(index: Int) {
        homeTabIndex = index
        if (currentStep == Step.WELCOME) {
            updateHomeTabVisuals(index)
            animateRightCircle(visible = (index == 0), iconRes = R.drawable.ic_nav_next)
            updateBackdropForStep(Step.WELCOME)
        }
    }

    private fun selectHomeTab(index: Int) {
        homeTabIndex = index
        val pager = supportFragmentManager.findFragmentById(R.id.fragment_container) as? HomePagerFragment
        pager?.setCurrentPage(index)
        updateHomeTabVisuals(index)
        animateRightCircle(visible = (index == 0), iconRes = R.drawable.ic_nav_next)
        updateBackdropForStep(Step.WELCOME)
    }

    private fun updateHomeTabVisuals(selectedIndex: Int) {
        val surface = ContextCompat.getColor(this, R.color.surface_color)
        val isLight = ColorUtils.calculateLuminance(surface) > 0.5
        val activeBgColor = if (isLight) Color.argb(38, 28, 71, 131) else Color.argb(64, 255, 255, 255)
        val activeText = if (isLight) ContextCompat.getColor(this, R.color.sony_blue_dark) else Color.WHITE
        val inactiveText = ContextCompat.getColor(this, R.color.secondary_text_color)

        val tabs = listOf(binding.tabTransfer, binding.tabQuickShare)
        tabs.forEachIndexed { idx, tv ->
            if (idx == selectedIndex) {
                tv.background = GradientDrawable().apply {
                    shape = GradientDrawable.RECTANGLE
                    cornerRadius = 999f
                    setColor(activeBgColor)
                }
                tv.setTextColor(activeText)
            } else {
                tv.background = null
                tv.setTextColor(inactiveText)
            }
        }
    }

    private fun updateChromeForStep(step: Step) {
        updateBackdropForStep(step)

        val leftIcon = if (step == Step.WELCOME) {
            com.sonyericsson.ui.R.drawable.ic_xperia_hamburger
        } else {
            R.drawable.ic_nav_back
        }
        binding.leftCircleIcon.setImageResource(leftIcon)

        if (step != Step.PICK_APPS) {
            isPickerSearchExpanded = false
            setCenterPillHeightDp(66)
            animateLeftCircle(true)
        }

        if (step == Step.WELCOME) {
            binding.pillHomeTabs.visibility = View.VISIBLE
            binding.pillStepInfo.visibility = View.GONE
            binding.pillPickerSummary.visibility = View.GONE
            binding.pillPickerSearch.visibility = View.GONE
            updateHomeTabVisuals(homeTabIndex)
            animateRightCircle(visible = (homeTabIndex == 0), iconRes = R.drawable.ic_nav_next)
            return
        }

        if (step == Step.PICK_APPS) {
            binding.pillHomeTabs.visibility = View.GONE
            binding.pillStepInfo.visibility = View.GONE
            if (isPickerSearchExpanded) {
                binding.pillPickerSummary.visibility = View.GONE
                binding.pillPickerSearch.visibility = View.VISIBLE
                setCenterPillHeightDp(58)
                animateLeftCircle(false)
                animateRightCircle(visible = false, iconRes = R.drawable.ic_nav_check)
            } else {
                binding.pillPickerSummary.visibility = View.VISIBLE
                binding.pillPickerSearch.visibility = View.GONE
                setCenterPillHeightDp(66)
                animateLeftCircle(true)
                animateRightCircle(visible = pickerSelectedCount > 0, iconRes = R.drawable.ic_nav_check)
            }
            return
        }

        binding.pillHomeTabs.visibility = View.GONE
        binding.pillPickerSummary.visibility = View.GONE
        binding.pillPickerSearch.visibility = View.GONE
        binding.pillStepInfo.visibility = View.VISIBLE

        when (step) {
            Step.WELCOME, Step.PICK_APPS -> Unit
            Step.PREPARE -> {
                binding.pillTitleText.text = getString(R.string.prepare_title)
                binding.pillSubtitleText.text = "Step 1 of 4"
                animateRightCircle(visible = true, iconRes = R.drawable.ic_nav_next)
            }
            Step.MODE -> {
                binding.pillTitleText.text = getString(R.string.mode_title)
                binding.pillSubtitleText.text = "Step 2 of 4"
                animateRightCircle(visible = false, iconRes = R.drawable.ic_nav_next)
            }
            Step.PAIR -> {
                val roleLabel = if (TransferCoordinator.currentRole == TransferRole.SENDER) "Sender" else "Receiver"
                binding.pillTitleText.text = "Pairing ($roleLabel)"
                binding.pillSubtitleText.text = "Step 3 of 4"
                animateRightCircle(visible = false, iconRes = R.drawable.ic_nav_next)
            }
            Step.SELECT_CONTENT -> {
                binding.pillTitleText.text = getString(R.string.select_title)
                binding.pillSubtitleText.text = "Step 4 of 4"
                animateRightCircle(visible = true, iconRes = R.drawable.ic_nav_next)
            }
            Step.PROGRESS -> {
                binding.pillTitleText.text = "Transferring data"
                binding.pillSubtitleText.text = "Keep devices nearby"
                animateRightCircle(visible = true, iconRes = R.drawable.ic_nav_close)
            }
            Step.RESULT -> {
                binding.pillTitleText.text = getString(R.string.result_title)
                binding.pillSubtitleText.text = "Session finished"
                animateRightCircle(visible = true, iconRes = R.drawable.ic_nav_check)
            }
            Step.THROW_ID -> {
                binding.pillTitleText.text = getString(R.string.throwid_title)
                binding.pillSubtitleText.text = "Screen share & Remote"
                animateRightCircle(visible = false, iconRes = R.drawable.ic_nav_next)
            }
            Step.ABOUT -> {
                binding.pillTitleText.text = getString(R.string.about_screen_title)
                binding.pillSubtitleText.text = "App information"
                animateRightCircle(visible = false, iconRes = R.drawable.ic_nav_next)
            }
            Step.OPEN_SOURCE -> {
                binding.pillTitleText.text = getString(R.string.label_open_source_label)
                binding.pillSubtitleText.text = "Third-party notices"
                animateRightCircle(visible = false, iconRes = R.drawable.ic_nav_next)
            }
        }
    }

    private fun confirmCancelTransfer() {
        androidx.appcompat.app.AlertDialog.Builder(this)
            .setTitle("Cancel transfer?")
            .setMessage("Stopping now may leave some items incomplete.")
            .setNegativeButton("Continue", null)
            .setPositiveButton("Cancel transfer") { _, _ ->
                TransferCoordinator.cancelTransfer()
                navigateTo(Step.RESULT, addToBackStack = false)
            }
            .show()
    }

    private fun animateRightCircle(visible: Boolean, iconRes: Int) {
        binding.rightCircleIcon.setImageResource(iconRes)
        val dp = resources.displayMetrics.density
        val targetSize = if (visible) (66 * dp).toInt() else 0
        val targetMargin = if (visible) (12 * dp).toInt() else 0
        val view = binding.rightCircleGlass
        val startSize = view.layoutParams.width
        if (startSize == targetSize) {
            view.visibility = if (visible) View.VISIBLE else View.GONE
            return
        }
        rightCircleAnimator?.cancel()
        if (visible) view.visibility = View.VISIBLE
        rightCircleAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 260L
            interpolator = morphInterpolator
            addUpdateListener { anim ->
                val f = anim.animatedFraction
                val lp = view.layoutParams as android.widget.LinearLayout.LayoutParams
                lp.width = (startSize + (targetSize - startSize) * f).toInt()
                lp.marginStart = (if (visible) f else (1f - f)).let { (it * targetMargin).toInt() }
                view.layoutParams = lp
                view.alpha = if (visible) f else (1f - f)
                val s = if (visible) (0.7f + 0.3f * f) else (1f - 0.3f * f)
                view.scaleX = s
                view.scaleY = s
                if (!visible && f >= 1f) view.visibility = View.GONE
            }
            start()
        }
    }

    private fun animateLeftCircle(visible: Boolean) {
        val dp = resources.displayMetrics.density
        val targetSize = if (visible) (66 * dp).toInt() else 0
        val targetMargin = if (visible) (12 * dp).toInt() else 0
        val view = binding.leftCircleGlass
        val startSize = view.layoutParams.width
        if (startSize == targetSize) {
            view.visibility = if (visible) View.VISIBLE else View.GONE
            return
        }
        leftCircleAnimator?.cancel()
        if (visible) view.visibility = View.VISIBLE
        leftCircleAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 240L
            interpolator = morphInterpolator
            addUpdateListener { anim ->
                val f = anim.animatedFraction
                val lp = view.layoutParams as android.widget.LinearLayout.LayoutParams
                lp.width = (startSize + (targetSize - startSize) * f).toInt()
                lp.marginEnd = (if (visible) f else (1f - f)).let { (it * targetMargin).toInt() }
                view.layoutParams = lp
                view.alpha = if (visible) f else (1f - f)
                val s = if (visible) (0.7f + 0.3f * f) else (1f - 0.3f * f)
                view.scaleX = s
                view.scaleY = s
                if (!visible && f >= 1f) view.visibility = View.GONE
            }
            start()
        }
    }

    private fun setCenterPillHeightDp(heightDp: Int) {
        val px = (heightDp * resources.displayMetrics.density).toInt()
        val lp = binding.centerPillContainer.layoutParams
        if (lp.height != px) {
            lp.height = px
            binding.centerPillContainer.layoutParams = lp
        }
    }

    fun updatePickerChrome(selectedCount: Int, totalBytes: Long) {
        pickerSelectedCount = selectedCount
        if (currentStep != Step.PICK_APPS) return
        binding.pillPickerSubtitle.text = if (selectedCount > 0) {
            "$selectedCount selected • ${formatBytes(totalBytes)}"
        } else {
            "Tap search to filter"
        }
        if (!isPickerSearchExpanded) {
            animateRightCircle(visible = selectedCount > 0, iconRes = R.drawable.ic_nav_check)
        }
    }

    private fun enterPickerSearchMode() {
        if (currentStep != Step.PICK_APPS || isPickerSearchExpanded) return
        isPickerSearchExpanded = true
        binding.pillPickerSummary.visibility = View.GONE
        binding.pillPickerSearch.visibility = View.VISIBLE
        setCenterPillHeightDp(58)
        animateLeftCircle(false)
        animateRightCircle(visible = false, iconRes = R.drawable.ic_nav_check)
        binding.pillSearchInput.requestFocus()
        val imm = getSystemService(INPUT_METHOD_SERVICE) as? InputMethodManager
        imm?.showSoftInput(binding.pillSearchInput, InputMethodManager.SHOW_IMPLICIT)
    }

    private fun exitPickerSearchMode(restoreCircles: Boolean = true) {
        isPickerSearchExpanded = false
        binding.pillSearchInput.setText("")
        val imm = getSystemService(INPUT_METHOD_SERVICE) as? InputMethodManager
        imm?.hideSoftInputFromWindow(binding.pillSearchInput.windowToken, 0)
        binding.pillSearchInput.clearFocus()
        if (restoreCircles && currentStep == Step.PICK_APPS) {
            binding.pillPickerSearch.visibility = View.GONE
            binding.pillPickerSummary.visibility = View.VISIBLE
            setCenterPillHeightDp(66)
            animateLeftCircle(true)
            animateRightCircle(visible = pickerSelectedCount > 0, iconRes = R.drawable.ic_nav_check)
        }
    }

    private fun setupBackdropBlur() {
        val surface = ContextCompat.getColor(this, R.color.surface_color)
        val isLight = ColorUtils.calculateLuminance(surface) > 0.5
        if (isLight) {
            binding.mainContentSource.setBackgroundColor(surface)
            binding.backdropIllustration.alpha = 0.32f
            binding.backdropDarkScrim.setBackgroundColor(0xD9FAFAFA.toInt())
        } else {
            binding.mainContentSource.setBackgroundColor(Color.BLACK)
            binding.backdropIllustration.alpha = 0.72f
            binding.backdropDarkScrim.setBackgroundColor(0xCC000000.toInt())
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            binding.backdropIllustration.setRenderEffect(
                RenderEffect.createBlurEffect(45f, 45f, Shader.TileMode.CLAMP)
            )
        }
    }

    private fun updateBackdropForStep(step: Step) {
        @DrawableRes val resId = when (step) {
            Step.WELCOME -> if (homeTabIndex == 0) R.drawable.ill_transfer_hero else R.drawable.ill_quick_share_hero
            Step.PICK_APPS -> R.drawable.ill_quick_share_hero
            Step.PREPARE -> R.drawable.ill_prepare_devices
            Step.MODE -> R.drawable.ill_select_role
            Step.PAIR -> R.drawable.ill_find_device
            Step.SELECT_CONTENT -> R.drawable.ill_select_data
            Step.PROGRESS -> R.drawable.ill_android_transferring
            Step.RESULT -> R.drawable.ill_transfer_complete
            Step.THROW_ID -> R.drawable.ill_find_device
            Step.ABOUT -> R.drawable.ill_about_hero
            Step.OPEN_SOURCE -> R.drawable.ill_open_source_hero
        }
        if (resId == currentBackdropRes) return
        currentBackdropRes = resId

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            binding.backdropIllustration.setImageResource(resId)
        } else {
            val cached = legacyBlurredBackdropCache[resId] ?: run {
                val decoded = BitmapFactory.decodeResource(resources, resId) ?: return
                val scaled = Bitmap.createScaledBitmap(decoded, 24, 24, true)
                if (scaled !== decoded) decoded.recycle()
                legacyBlurredBackdropCache[resId] = scaled
                scaled
            }
            binding.backdropIllustration.setImageBitmap(cached)
        }
    }
}
