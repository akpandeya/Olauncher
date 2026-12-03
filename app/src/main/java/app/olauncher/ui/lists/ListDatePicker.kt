package app.olauncher.ui.lists

import android.app.DatePickerDialog
import android.content.Context
import app.olauncher.R
import java.time.LocalDate

/**
 * The due-date picker for Lists item sheets. It starts on the current date and
 * offers "No date" to clear the choice.
 */
internal object ListDatePicker {

    fun pick(context: Context, current: LocalDate?, onPicked: (LocalDate?) -> Unit) {
        val start = current ?: LocalDate.now()
        val picker = DatePickerDialog(
            context,
            { _, year, month, day -> onPicked(LocalDate.of(year, month + 1, day)) },
            start.year, start.monthValue - 1, start.dayOfMonth,
        )
        picker.setButton(DatePickerDialog.BUTTON_NEUTRAL, context.getString(R.string.lists_item_no_date)) { _, _ -> onPicked(null) }
        picker.show()
    }
}
