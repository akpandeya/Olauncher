package app.olauncher.ui.lists

import android.content.Context
import android.os.Build
import android.text.InputType
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.widget.AppCompatEditText
import androidx.core.view.isVisible
import androidx.core.widget.doAfterTextChanged
import kotlinx.coroutines.CoroutineScope
import app.olauncher.MainActivity
import app.olauncher.R
import app.olauncher.data.Prefs
import app.olauncher.data.store.ConnectResult
import app.olauncher.data.store.GermanWebBaseUrl
import app.olauncher.data.store.VikunjaApiConnect
import app.olauncher.data.store.VikunjaConnect
import app.olauncher.data.store.VikunjaConnectStorage
import app.olauncher.data.store.VikunjaCredential
import app.olauncher.data.store.VikunjaCredentialStore
import app.olauncher.helper.Haptics
import app.olauncher.helper.OlDialog
import app.olauncher.helper.createDialog
import app.olauncher.helper.getColorFromAttr
import app.olauncher.helper.showToast
import app.olauncher.lists.ListsStore
import app.olauncher.lists.ListsSync
import app.olauncher.lists.ListsSyncPlan
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * The [VikunjaConnectStorage] over the app's stores: the encrypted
 * credential file, the base-URL and lapsed prefs, and the lists state's
 * server key. Only ever called from a background thread (the sign-in runs
 * on `Dispatchers.IO`); the password never passes through here.
 */
private class ListsPairingStorage(private val context: Context) : VikunjaConnectStorage {

    override fun saveCredential(credential: VikunjaCredential) =
        VikunjaCredentialStore(context).save(credential)

    override fun saveBaseUrl(baseUrl: String) {
        Prefs(context).vikunjaBaseUrl = baseUrl
    }

    override fun clearLapsed() {
        Prefs(context).vikunjaLapsed = false
    }

    override fun onSignIn(serverKey: String) {
        ListsStore(context).update { ListsSyncPlan.onSignIn(it, serverKey) }
    }
}

/**
 * The "Connect to sync" dialog (Lists epic A6), following the German web
 * pairing dialog's style and password handling: borderless fields coloured
 * from the theme, a status line, the Connect button inside the content (a
 * failed attempt keeps the dialog open), one attempt at a time, and the
 * password masked by the keyboard and cleared as soon as an attempt starts —
 * it is never stored or logged, and it never leaves the sign-in call.
 *
 * A login that answers "two-factor required" (or rejects the code) reveals
 * a 'Two-factor code' field; the retry sends the code with the credentials.
 * A finished sign-in saves the pairing, resets the lists state for the
 * account, starts the periodic sync and asks for one run right away.
 */
internal fun showListsConnectDialog(
    context: Context,
    prefs: Prefs,
    scope: CoroutineScope,
    onConnected: () -> Unit,
) {
    var serverInput: AppCompatEditText? = null
    var usernameInput: AppCompatEditText? = null
    var passwordInput: AppCompatEditText? = null
    var totpField: AppCompatEditText? = null
    var status: TextView? = null
    var connectButton: TextView? = null
    var dialogRef: OlDialog? = null
    var requestInFlight = false
    var totpShown = false
    var lastError: CharSequence? = null
    val mainActivity = context as? MainActivity

    fun showDialogError(message: CharSequence) {
        lastError = message
        status?.text = message
    }

    fun serverAddress(): String? = GermanWebBaseUrl.normalize(serverInput?.text?.toString().orEmpty())

    fun fieldsReady(): Boolean {
        val totp = totpField?.text?.toString().orEmpty()
        return serverAddress() != null &&
            usernameInput?.text?.toString().orEmpty().isNotBlank() &&
            passwordInput?.text?.toString().orEmpty().isNotEmpty() &&
            (!totpShown || totp.isNotBlank())
    }

    fun refreshConnectState() {
        val enabled = !requestInFlight && fieldsReady()
        connectButton?.apply {
            isEnabled = enabled
            alpha = if (enabled) 1f else 0.5f
        }
        status?.text = when {
            requestInFlight -> context.getString(R.string.lists_connect_connecting)
            lastError != null -> lastError!!
            serverAddress() == null -> context.getString(R.string.lists_connect_address_invalid)
            !fieldsReady() && totpShown -> context.getString(R.string.lists_connect_totp_required)
            !fieldsReady() -> context.getString(R.string.lists_connect_credentials_required)
            else -> ""
        }
    }

    /** Editing any field clears the previous attempt's error (the old message must not linger). */
    fun clearErrorAndRefresh() {
        lastError = null
        refreshConnectState()
    }

    fun connect() {
        // One attempt at a time: a double tap must not sign in twice.
        if (requestInFlight) return
        if (!fieldsReady()) {
            // The action key can arrive early: say what is missing.
            clearErrorAndRefresh()
            return
        }
        val address = serverAddress() ?: return
        val username = usernameInput?.text?.toString().orEmpty()
        val password = passwordInput?.text?.toString().orEmpty()
        val totp = if (totpShown) totpField?.text?.toString() else null
        requestInFlight = true
        // The password leaves the field the moment the attempt starts.
        passwordInput?.setText("")
        refreshConnectState()
        scope.launch {
            val result = withContext(Dispatchers.IO) {
                VikunjaConnect(VikunjaApiConnect(), ListsPairingStorage(context)).connect(
                    serverAddress = address,
                    username = username,
                    password = password,
                    totpPasscode = totp?.takeIf { it.isNotBlank() },
                    deviceModel = Build.MODEL,
                    now = System.currentTimeMillis(),
                )
            }
            requestInFlight = false
            when (result) {
                is ConnectResult.Connected -> {
                    dialogRef?.dismiss()
                    ListsSync.startPeriodic(context)
                    ListsSync.requestSoon(context)
                    context.showToast(context.getString(R.string.lists_signed_in_toast, result.username))
                    onConnected()
                }
                ConnectResult.InvalidAddress -> showDialogError(context.getString(R.string.lists_connect_address_invalid))
                ConnectResult.InvalidCredentials -> showDialogError(context.getString(R.string.lists_connect_wrong_credentials))
                ConnectResult.TotpRequired -> {
                    // The credentials reached the server: ask for the second factor.
                    totpShown = true
                    totpField?.isVisible = true
                    passwordInput?.requestFocus()
                    showDialogError(context.getString(R.string.lists_connect_totp))
                }
                ConnectResult.RateLimited -> showDialogError(context.getString(R.string.lists_connect_rate_limited))
                ConnectResult.NoPermissions -> showDialogError(context.getString(R.string.lists_connect_no_permissions))
                is ConnectResult.ServerError -> showDialogError(context.getString(R.string.lists_connect_server_error))
                ConnectResult.NetworkError -> showDialogError(context.getString(R.string.lists_connect_network_error))
            }
            refreshConnectState()
        }
    }

    dialogRef = context.createDialog(
        title = R.string.lists_connect_title,
        // Connect lives in the content, not the action row: the dialog's own
        // action always closes it, and a failed sign-in must keep it open.
        action = 0,
    ) { container ->
        val dialogContext = container.context

        val hintView = TextView(dialogContext).apply {
            setTextColor(dialogContext.getColorFromAttr(R.attr.primaryColor))
            setText(R.string.lists_connect_hint)
        }

        val serverField = AppCompatEditText(dialogContext).apply {
            hint = dialogContext.getString(R.string.lists_connect_server_hint)
            // The last paired address, so signing in again starts with it.
            setText(if (prefs.vikunjaLapsed) prefs.vikunjaBaseUrl else "")
            setSingleLine(true)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
            setTextColor(dialogContext.getColorFromAttr(R.attr.primaryColor))
            setHintTextColor(dialogContext.getColorFromAttr(R.attr.primaryColorTrans80))
            background = null
        }
        serverInput = serverField

        val statusView = TextView(dialogContext).apply {
            setTextColor(dialogContext.getColorFromAttr(R.attr.primaryColor))
        }
        status = statusView

        val usernameField = AppCompatEditText(dialogContext).apply {
            hint = dialogContext.getString(R.string.lists_connect_username_hint)
            setSingleLine(true)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            setTextColor(dialogContext.getColorFromAttr(R.attr.primaryColor))
            setHintTextColor(dialogContext.getColorFromAttr(R.attr.primaryColorTrans80))
            background = null
        }
        usernameInput = usernameField

        val passwordField = AppCompatEditText(dialogContext).apply {
            hint = dialogContext.getString(R.string.lists_connect_password_hint)
            setSingleLine(true)
            // Masked: the password is never shown, and the keyboard never learns it.
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD or
                InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            setTextColor(dialogContext.getColorFromAttr(R.attr.primaryColor))
            setHintTextColor(dialogContext.getColorFromAttr(R.attr.primaryColorTrans80))
            background = null
        }
        passwordInput = passwordField

        val totpView = AppCompatEditText(dialogContext).apply {
            hint = dialogContext.getString(R.string.lists_connect_totp_hint)
            setSingleLine(true)
            inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            setTextColor(dialogContext.getColorFromAttr(R.attr.primaryColor))
            setHintTextColor(dialogContext.getColorFromAttr(R.attr.primaryColorTrans80))
            background = null
            visibility = View.GONE
        }
        totpField = totpView

        val connectView = TextView(dialogContext).apply {
            setText(R.string.lists_connect_connect)
            setTextColor(dialogContext.getColorFromAttr(R.attr.primaryColor))
            background = null
            setOnClickListener {
                Haptics.tick(it)
                connect()
            }
        }
        connectButton = connectView

        // The keyboard covers the Connect row, so its action key signs in too.
        listOf(passwordField, totpView).forEach { field ->
            field.imeOptions = EditorInfo.IME_ACTION_GO
            field.setOnEditorActionListener { _, actionId, event ->
                val hardwareEnter = event?.keyCode == KeyEvent.KEYCODE_ENTER && event.action == KeyEvent.ACTION_DOWN
                if (actionId == EditorInfo.IME_ACTION_GO || hardwareEnter) {
                    connect()
                    true
                } else {
                    false
                }
            }
        }

        serverField.doAfterTextChanged { clearErrorAndRefresh() }
        usernameField.doAfterTextChanged { clearErrorAndRefresh() }
        passwordField.doAfterTextChanged { clearErrorAndRefresh() }
        totpView.doAfterTextChanged { clearErrorAndRefresh() }

        LinearLayout(dialogContext).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            )
            addView(hintView)
            addView(serverField)
            addView(statusView)
            addView(usernameField)
            addView(passwordField)
            addView(totpView)
            addView(connectView)
        }
    }
    // Register with the activity: leaving the launcher keeps the screen (and the sign-in)
    // up, pressing Home still closes it, and any close clears the registration again.
    // The dialog itself identifies the registration: its dismiss can arrive late (the blur
    // fades out first), so a close plus reopen within that fade must not let the old
    // dialog's dismiss clear the new dialog's registration.
    val dialog = dialogRef!!
    mainActivity?.connectDialogOpened(dialog) {
        mainActivity.connectDialogClosed(dialog)
        dialog.dismiss()
    }
    dialog.setOnDismissListener { mainActivity?.connectDialogClosed(dialog) }
    dialog.showRespectingStatusBar()
    refreshConnectState()
}
