package app.olauncher.ui.settings

import app.olauncher.helper.createChoiceDialog
import app.olauncher.lists.HomeListsLine
import app.olauncher.lists.ListsStore
import app.olauncher.lists.TodayListsChoice
import app.olauncher.ui.today.cards.ListsCardLines
import app.olauncher.ui.*
import app.olauncher.ui.SettingsFragment
import android.app.TimePickerDialog
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.os.Process
import android.graphics.Typeface
import android.provider.MediaStore
import android.provider.Settings
import android.text.Layout
import android.text.Spannable
import android.text.SpannableString
import android.text.format.DateFormat
import android.text.style.AlignmentSpan
import android.util.TypedValue
import androidx.annotation.FontRes
import androidx.core.content.res.ResourcesCompat
import android.view.Gravity
import android.view.LayoutInflater
import android.view.Menu
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.Toast
import android.Manifest
import android.content.pm.PackageManager
import android.text.InputType
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import androidx.core.view.isVisible
import androidx.core.widget.doAfterTextChanged
import android.view.WindowInsets
import android.widget.TextView
import app.olauncher.helper.DrawerScrollHelper
import app.olauncher.helper.MusicPulse
import app.olauncher.helper.HandSide
import app.olauncher.helper.HomeSet
import app.olauncher.helper.HomeSets
import app.olauncher.ui.settings.SettingsRow
import app.olauncher.ui.settings.SettingsRowAvailability
import app.olauncher.ui.settings.SettingsSearch
import app.olauncher.ui.settings.SettingsSection
import app.olauncher.ui.settings.SettingsSections
import app.olauncher.ui.today.cards.NextUpCard
import androidx.annotation.StringRes
import androidx.appcompat.app.AppCompatDelegate
import androidx.appcompat.widget.AppCompatEditText
import androidx.core.app.NotificationManagerCompat
import app.olauncher.glance.Place
import app.olauncher.glance.WeatherApi
import app.olauncher.glance.WeatherLocation
import app.olauncher.glance.WeatherWorker
import java.util.Locale
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.lifecycleScope
import androidx.navigation.fragment.findNavController
import app.olauncher.wellbeing.HealthRepository
import app.olauncher.wellbeing.NudgeFormatting
import app.olauncher.wellbeing.NudgeScheduler
import app.olauncher.wellbeing.Nudges
import app.olauncher.wellbeing.NotificationPermission
import androidx.work.ExistingWorkPolicy
import app.olauncher.quiet.QuietRelease
import app.olauncher.quiet.ReleaseWorker
import app.olauncher.data.store.AutoBackupStatus
import app.olauncher.data.store.AutoBackupWorker
import app.olauncher.data.store.Backup
import app.olauncher.data.store.BackupData
import app.olauncher.data.store.WordLookup
import app.olauncher.BuildConfig
import app.olauncher.MainViewModel
import app.olauncher.R
import app.olauncher.data.Accent
import android.util.Log
import app.olauncher.data.AppModel
import app.olauncher.data.Constants
import app.olauncher.data.FontFamilyResources
import app.olauncher.data.Prefs
import app.olauncher.data.SearchEngine
import app.olauncher.helper.RatesWorker
import app.olauncher.data.SlotCount
import app.olauncher.data.ShortcutOffset
import app.olauncher.data.ShortcutIconStyle
import app.olauncher.data.ShortcutSize
import app.olauncher.ui.today.TodayCards
import app.olauncher.databinding.DialogFontFamilyBinding
import app.olauncher.databinding.DialogTextSizeBinding
import app.olauncher.databinding.FragmentSettingsBinding
import app.olauncher.helper.PhotoSet
import app.olauncher.helper.PhotoWallpaper
import app.olauncher.helper.RotationInterval
import app.olauncher.helper.WallpaperRotateWorker
import app.olauncher.helper.appUsagePermissionGranted
import app.olauncher.helper.createDialog
import app.olauncher.helper.showMessageDialog
import app.olauncher.helper.getAppsList
import app.olauncher.helper.getColorFromAttr
import app.olauncher.helper.hideStatusBar
import app.olauncher.helper.isAccessServiceEnabled
import app.olauncher.helper.isEinkDisplay
import app.olauncher.helper.isOlauncherDefault
import app.olauncher.helper.isTablet
import app.olauncher.helper.openAppInfo
import app.olauncher.helper.openUrl
import app.olauncher.helper.setPlainWallpaperByTheme
import app.olauncher.wellbeing.SystemGrey
import app.olauncher.wellbeing.WindDownWorker
import app.olauncher.helper.WordCaptureActivity
import app.olauncher.helper.WordScreenService
import app.olauncher.helper.OlDialog
import app.olauncher.helper.showMessageDialog
import app.olauncher.helper.showPopupMenu
import app.olauncher.helper.showStatusBar
import app.olauncher.helper.copyToClipboard
import app.olauncher.helper.showToast
import app.olauncher.helper.showWaitDialog
import app.olauncher.wellbeing.CommitLock
import app.olauncher.wellbeing.DistractingApps
import app.olauncher.wellbeing.FrictionChange
import app.olauncher.wellbeing.FrictionSettings
import app.olauncher.wellbeing.PausePolicy
import app.olauncher.wellbeing.PauseSnooze
import java.time.ZoneId
import app.olauncher.wellbeing.ScreenTimeCue
import app.olauncher.wellbeing.restoreNeedsWait
import app.olauncher.wellbeing.UsageSnapshotWorker
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.Collator

internal fun SettingsFragment.toggleSwipeLeft() {
    prefs.swipeLeftEnabled = !prefs.swipeLeftEnabled
    if (prefs.swipeLeftEnabled) {
        binding.swipeLeftApp.setTextColor(requireContext().getColorFromAttr(R.attr.primaryColor))
        requireContext().showToast(getString(R.string.swipe_left_app_enabled))
    } else {
        binding.swipeLeftApp.setTextColor(requireContext().getColorFromAttr(R.attr.primaryColorTrans50))
        requireContext().showToast(getString(R.string.swipe_left_app_disabled))
    }
}

internal fun SettingsFragment.toggleSwipeRight() {
    prefs.swipeRightEnabled = !prefs.swipeRightEnabled
    if (prefs.swipeRightEnabled) {
        binding.swipeRightApp.setTextColor(requireContext().getColorFromAttr(R.attr.primaryColor))
        requireContext().showToast(getString(R.string.swipe_right_app_enabled))
    } else {
        binding.swipeRightApp.setTextColor(requireContext().getColorFromAttr(R.attr.primaryColorTrans50))
        requireContext().showToast(getString(R.string.swipe_right_app_disabled))
    }
}

internal fun SettingsFragment.toggleStatusBar() {
    prefs.showStatusBar = !prefs.showStatusBar
    populateStatusBar()
}

internal fun SettingsFragment.populateStatusBar() {
    if (prefs.showStatusBar) {
        requireActivity().window.showStatusBar()
        binding.statusBar.text = getString(R.string.on)
    } else {
        requireActivity().window.hideStatusBar()
        binding.statusBar.text = getString(R.string.off)
    }
}

internal fun SettingsFragment.toggleDateTime(selected: Int) {
    prefs.dateTimeVisibility = selected
    populateDateTime()
    viewModel.toggleDateTime()
}

internal fun SettingsFragment.populateDateTime() {
    binding.dateTime.text = getString(
        when (prefs.dateTimeVisibility) {
            Constants.DateTime.DATE_ONLY -> R.string.date
            Constants.DateTime.CLOCK_ONLY -> R.string.clock_only
            Constants.DateTime.ON -> R.string.on
            else -> R.string.off
        }
    )
}

internal fun SettingsFragment.showBatteryModeMenu(anchor: View) {
    val options = listOf(
        Prefs.BATTERY_MODE_AUTO to getString(R.string.auto),
        Prefs.BATTERY_MODE_ALWAYS to getString(R.string.always),
        Prefs.BATTERY_MODE_OFF to getString(R.string.off),
    )
    anchor.showPopupMenu(
        configure = { menu ->
            options.forEach { (id, label) ->
                menu.add(Menu.NONE, id, id, label)
            }
        }
    ) { item ->
        prefs.batteryMode = item.itemId
        populateBatteryMode()
        viewModel.toggleDateTime()
    }
}

internal fun SettingsFragment.populateBatteryMode() {
    binding.batteryMode.text = getString(
        when (prefs.batteryMode) {
            Prefs.BATTERY_MODE_ALWAYS -> R.string.always
            Prefs.BATTERY_MODE_OFF -> R.string.off
            else -> R.string.auto
        }
    )
}

internal fun SettingsFragment.populateHomeSets() {
    binding.homeSets.text = getString(if (prefs.homeSets) R.string.on else R.string.off)
    binding.morningStart.text = formatMinutes(prefs.homeSetMorningStart)
    binding.dayStart.text = formatMinutes(prefs.homeSetDayStart)
    binding.eveningStart.text = formatMinutes(prefs.homeSetEveningStart)
}

internal fun SettingsFragment.formatMinutes(minutes: Int): String =
    String.format("%02d:%02d", minutes / 60, minutes % 60)

internal fun SettingsFragment.toggleHomeSets() {
    prefs.homeSets = !prefs.homeSets
    populateHomeSets()
    viewModel.refreshHome(false)
}

internal fun SettingsFragment.showHomeSetStartPicker(set: HomeSet, @StringRes title: Int) {
    if (prefs.hasSavedProfileSchedule) {
        showToast(R.string.profile_schedule_use_rules)
        return
    }
    val current = prefs.homeSetStart(set)
    showTimePicker(title, current / 60, current % 60) { hour, minute ->
        prefs.setHomeSetStart(set, HomeSets.minutesOfDay(hour, minute))
        populateHomeSets()
        viewModel.refreshHome(false)
    }
}

internal fun SettingsFragment.showHomeSetSlotsDialog(set: HomeSet) {
    val num = prefs.homeAppsNum.coerceIn(0, HomeSets.MAX_SLOTS)
    if (num == 0) {
        requireContext().showToast(R.string.home_set_no_slots)
        return
    }
    val empty = getString(R.string.home_set_slot_empty)
    val labels = Array(num) { i ->
        val name = prefs.getAppName(i + 1, set)
        "${i + 1}. ${name.ifEmpty { empty }}"
    }
    requireContext().createChoiceDialog(
        title = if (set == HomeSet.MORNING) R.string.edit_morning_apps else R.string.edit_evening_apps,
        items = labels.toList(),
    ) { which -> showAppListIfEnabled(HomeSets.flagFor(set, which + 1)) }
        .showRespectingStatusBar()
}

internal fun SettingsFragment.toggleInfoLine() {
    prefs.homeInfoCombined = !prefs.homeInfoCombined
    populateInfoLine()
    viewModel.toggleDateTime()
}

internal fun SettingsFragment.populateInfoLine() {
    binding.infoLine.text = getString(
        if (prefs.homeInfoCombined) R.string.info_line_combined else R.string.info_line_separate
    )
}

internal fun SettingsFragment.toggleContextLine() {
    prefs.homeContextLine = !prefs.homeContextLine
    populateContextLine()
    viewModel.toggleDateTime()
    if (!prefs.homeContextLine) return
    // Permissions are asked only now, when the line is first switched on. Denial leaves it working.
    val calendarGranted = ContextCompat.checkSelfPermission(
        requireContext(), Manifest.permission.READ_CALENDAR
    ) == PackageManager.PERMISSION_GRANTED
    if (calendarGranted) {
        askContextLineNotificationAccess()
    } else {
        dialog?.dismiss()
        dialog = requireContext().showMessageDialog(
            title = R.string.context_line,
            message = R.string.calendar_permission_message,
            action = R.string.allow,
        ) {
            contextLineCalendarLauncher.launch(Manifest.permission.READ_CALENDAR)
        }
    }
}

internal fun SettingsFragment.askContextLineNotificationAccess() {
    if (isNotificationAccessGranted()) return
    dialog?.dismiss()
    dialog = requireContext().showMessageDialog(
        title = R.string.context_line,
        message = R.string.context_line_access_message,
        action = R.string.allow,
    ) {
        try {
            startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
        } catch (_: Exception) {
            requireContext().showToast(getString(R.string.unable_to_open_app))
        }
    }
}

internal fun SettingsFragment.populateContextLine() {
    binding.contextLineValue.text = getString(if (prefs.homeContextLine) R.string.on else R.string.off)
}

internal fun SettingsFragment.toggleHomeNextEvent() {
    prefs.homeNextEvent = !prefs.homeNextEvent
    populateHomeNextEvent()
    if (!prefs.homeNextEvent) return
    // Permission is asked only now, when the line is switched on. Denial leaves it on.
    val calendarGranted = ContextCompat.checkSelfPermission(
        requireContext(), Manifest.permission.READ_CALENDAR
    ) == PackageManager.PERMISSION_GRANTED
    if (calendarGranted) return
    dialog?.dismiss()
    dialog = requireContext().showMessageDialog(
        title = R.string.home_next_event,
        message = R.string.calendar_permission_message,
        action = R.string.allow,
    ) {
        homeNextEventCalendarLauncher.launch(Manifest.permission.READ_CALENDAR)
    }
}

internal fun SettingsFragment.toggleHomeNotes() {
    prefs.homeNotes = !prefs.homeNotes
    populateHomeNotes()
}

internal fun SettingsFragment.populateHomeNotes() {
    binding.homeNotesValue.text = getString(if (prefs.homeNotes) R.string.on else R.string.off)
}

/** The value is the effective list, including the fallback when the stored choice is gone. */
internal fun SettingsFragment.populateHomeListsChoice() {
    homeListsChoiceJob?.cancel()
    homeListsChoiceJob = viewLifecycleOwner.lifecycleScope.launch {
        val store = ListsStore(requireContext())
        val state = withContext(Dispatchers.IO) { store.read() }
        if (_binding == null) return@launch
        val effective = HomeListsLine.select(state, prefs.homeListsId, getString(R.string.lists_title))
        binding.homeListsChoice.text = HomeListsLine.label(state, effective)
    }
}

/** Picks the list for the home line. A missing choice is never written back on fallback. */
internal fun SettingsFragment.showHomeListsChoiceDialog() {
    viewLifecycleOwner.lifecycleScope.launch {
        val store = ListsStore(requireContext())
        val state = withContext(Dispatchers.IO) { store.read() }
        if (_binding == null) return@launch
        val choices = HomeListsLine.choices(state)
        if (choices.isEmpty()) {
            requireContext().showToast(R.string.home_lists_no_lists)
            return@launch
        }
        val effective = HomeListsLine.select(state, prefs.homeListsId, getString(R.string.lists_title))
        val checked = choices.indexOfFirst { it.listId == effective.listId }
        requireContext().createChoiceDialog(
            title = R.string.home_lists_choice,
            items = choices.map { it.label },
            checkedIndex = checked,
        ) { index ->
            prefs.homeListsId = choices[index].listId
            populateHomeListsChoice()
        }.showRespectingStatusBar()
    }
}

/**
 * The row value is the effective choice in the user's order, including the
 * Shopping fallback. A missing or deleted choice is never written back here.
 */
internal fun SettingsFragment.populateTodayListsChoice() {
    todayListsChoiceJob?.cancel()
    todayListsChoiceJob = viewLifecycleOwner.lifecycleScope.launch {
        val store = ListsStore(requireContext())
        val state = withContext(Dispatchers.IO) { store.read() }
        if (_binding == null) return@launch
        val effective = ListsCardLines.effectiveLists(state, TodayListsChoice.decode(prefs.todayListsChoice))
        val labels = HomeListsLine.choices(state).associate { it.listId to it.label }
        binding.todayListsChoice.text = if (effective.isEmpty()) {
            getString(R.string.lists_title)
        } else {
            effective.joinToString(", ") { chosen ->
                val label = labels[chosen.listId] ?: chosen.title
                getString(R.string.today_lists_choice_value, label, chosen.count)
            }
        }
    }
}

/**
 * Picks up to three lists one slot at a time, then the item count for each.
 * Slot order is the order the card uses; later slots offer "None" to stop,
 * so the first list always stays chosen and a fourth is never offered.
 */
internal fun SettingsFragment.showTodayListsChoiceDialog() {
    // A double tap must not start a second read or leave a second dialog behind.
    if (todayListsChoiceJob?.isActive == true || dialog?.isShowing == true) return
    todayListsChoiceJob = viewLifecycleOwner.lifecycleScope.launch {
        val store = ListsStore(requireContext())
        val state = withContext(Dispatchers.IO) { store.read() }
        if (_binding == null) return@launch
        val choices = HomeListsLine.choices(state)
        if (choices.isEmpty()) {
            requireContext().showToast(R.string.home_lists_no_lists)
            return@launch
        }
        val effective = ListsCardLines.effectiveLists(state, TodayListsChoice.decode(prefs.todayListsChoice))
        askTodayListsSlot(choices, effective, 0, ArrayList(), LinkedHashMap())
    }
}

private fun SettingsFragment.askTodayListsSlot(
    choices: List<HomeListsLine.Choice>,
    effective: List<ListsCardLines.ChosenList>,
    index: Int,
    chosen: MutableList<HomeListsLine.Choice>,
    counts: MutableMap<String, Int>,
) {
    if (_binding == null) return
    if (index >= TodayListsChoice.MAX_LISTS) {
        saveTodayListsChoice(chosen, counts)
        return
    }
    val available = choices.filterNot { list -> chosen.any { it.listId == list.listId } }
    val current = effective.getOrNull(index)
    val optional = index > 0
    val labels = if (optional) {
        listOf(getString(R.string.today_lists_none)) + available.map { it.label }
    } else {
        available.map { it.label }
    }
    val currentIndex = available.indexOfFirst { it.listId == current?.listId }
    val checkedIndex = when {
        currentIndex < 0 -> -1
        optional -> currentIndex + 1
        else -> currentIndex
    }
    val alert = requireContext().createChoiceDialog(
        titleText = getString(R.string.today_lists_slot, index + 1),
        items = labels,
        checkedIndex = checkedIndex,
    ) { picked ->
        if (_binding == null) return@createChoiceDialog
        if (optional && picked == 0) {
            saveTodayListsChoice(chosen, counts)
            return@createChoiceDialog
        }
        val list = available[picked - if (optional) 1 else 0]
        chosen.add(list)
        val defaultCount = effective.firstOrNull { it.listId == list.listId }?.count
            ?: TodayListsChoice.DEFAULT_COUNT
        val countAlert = requireContext().createChoiceDialog(
            titleText = getString(R.string.today_lists_items_for, list.label),
            items = (TodayListsChoice.MIN_COUNT..TodayListsChoice.MAX_COUNT).map { it.toString() },
            checkedIndex = (defaultCount - TodayListsChoice.MIN_COUNT).coerceIn(
                0,
                TodayListsChoice.MAX_COUNT - TodayListsChoice.MIN_COUNT,
            ),
        ) { countIndex ->
            if (_binding == null) return@createChoiceDialog
            counts[list.listId] = countIndex + TodayListsChoice.MIN_COUNT
            askTodayListsSlot(choices, effective, index + 1, chosen, counts)
        }
        dialog?.dismiss()
        dialog = countAlert
        countAlert.showRespectingStatusBar()
    }
    dialog?.dismiss()
    dialog = alert
    alert.showRespectingStatusBar()
}

private fun SettingsFragment.saveTodayListsChoice(
    chosen: List<HomeListsLine.Choice>,
    counts: Map<String, Int>,
) {
    if (_binding == null) return
    prefs.todayListsChoice = TodayListsChoice.encode(
        TodayListsChoice.of(chosen.map {
            TodayListsChoice.entry(it.listId, counts[it.listId] ?: TodayListsChoice.DEFAULT_COUNT)
        })
    )
    populateTodayListsChoice()
}

internal fun SettingsFragment.populateHomeNextEvent() {
    binding.homeNextEventValue.text = getString(if (prefs.homeNextEvent) R.string.on else R.string.off)
}

