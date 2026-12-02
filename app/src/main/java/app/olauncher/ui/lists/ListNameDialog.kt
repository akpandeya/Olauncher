package app.olauncher.ui.lists

import android.content.Context
import android.view.LayoutInflater
import android.widget.TextView
import app.olauncher.R
import app.olauncher.databinding.DialogListNameBinding
import app.olauncher.helper.Haptics
import app.olauncher.helper.createDialog

/** One dialog for New list and Rename list; an empty name is rejected with a haptic and keeps the dialog open. */
internal fun showListNameDialog(
    context: Context,
    inflater: LayoutInflater,
    titleRes: Int,
    initial: String,
    onSave: (String) -> Unit,
) {
    val field = DialogListNameBinding.inflate(inflater)
    field.root.setText(initial)
    val dialog = context.createDialog(
        title = titleRes,
        action = R.string.save,
        content = { field.root },
    )
    // createDialog's own action listener always dismisses; replace it so an
    // empty name is rejected in place instead of closing the dialog.
    dialog.setOnShowListener {
        dialog.findViewById<TextView>(R.id.tvAction)?.setOnClickListener {
            val name = field.root.text?.toString().orEmpty().trim()
            if (name.isEmpty()) {
                Haptics.perform(field.root, Haptics.Kind.REJECT)
            } else {
                Haptics.perform(field.root, Haptics.Kind.MENU)
                onSave(name)
                dialog.dismiss()
            }
        }
    }
    dialog.showRespectingStatusBar()
    field.root.post {
        field.root.requestFocus()
        field.root.setSelection(field.root.text?.length ?: 0)
    }
}
