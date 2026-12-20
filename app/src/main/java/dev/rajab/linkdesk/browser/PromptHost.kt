package dev.rajab.linkdesk.browser

import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.text.InputType
import android.util.TypedValue
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import dev.rajab.linkdesk.R
import org.mozilla.geckoview.AllowOrDeny
import org.mozilla.geckoview.GeckoResult
import org.mozilla.geckoview.GeckoSession
import org.mozilla.geckoview.GeckoSession.PermissionDelegate.ContentPermission
import org.mozilla.geckoview.GeckoSession.PromptDelegate
import org.mozilla.geckoview.GeckoSession.PromptDelegate.BasePrompt
import org.mozilla.geckoview.GeckoSession.PromptDelegate.ChoicePrompt
import org.mozilla.geckoview.GeckoSession.PromptDelegate.PromptResponse
import org.mozilla.geckoview.WebExtension

/**
 * Shows the page's dialogs (alerts, confirmations, text prompts, sign-in requests, "leave this
 * page?", "resend form?") and its dropdown lists as views in [BrowserWindow.dialogLayer], one
 * at a time. Dialogs name the site that opened them. Prompts this does not handle, such as file
 * and date pickers, are dismissed by GeckoView.
 *
 * Threading: main thread.
 */
internal class PromptHost(
    private val context: Context,
    private val layer: FrameLayout,
    private val currentUrl: () -> String,
    private val onClosed: () -> Unit,
    /** A dialog is about to show for [GeckoSession]'s page, e.g. to switch to its tab first. */
    private val onShowing: (GeckoSession) -> Unit = {},
) : PromptDelegate {
    /** A dialog, shown or waiting, answered with an [R]: a page prompt's response, or a permission. */
    private class Shown<R>(
        /** The page that asked, or null for the browser's own questions (extensions). */
        val session: GeckoSession?,
        /** Whether it no longer needs an answer, e.g. the page withdrew it. */
        val isComplete: () -> Boolean,
        val result: GeckoResult<R>,
        val cancel: () -> R,
    ) {
        // Keyboard behaviour, set while the dialog is built.
        var enter: (() -> R)? = null
        var fields: List<EditText> = emptyList()
        var list: ChoiceList? = null
        var chooser: (() -> (() -> R)?)? = null

        /** Answers as Esc does. */
        fun cancelAnswer(): () -> Unit = { result.complete(cancel()) }

        /** The answer Enter gives, if any: the highlighted list entry, or the main button. */
        fun enterAnswer(): (() -> Unit)? {
            val respond = chooser?.invoke() ?: enter ?: return null
            return { result.complete(respond()) }
        }
    }

    // Permission questions, shown or waiting, and the site each asks for.
    private val permissionQuestions = mutableMapOf<Shown<*>, String>()

    // Dialogs wait here while another one is shown.
    private val waiting = ArrayDeque<Pair<Shown<*>, () -> View>>()
    private var shown: Shown<*>? = null

    val isShowing: Boolean get() = shown != null

    // The key whose press closed a dialog; its repeats and release must not reach the page.
    private var releaseToSwallow: Int? = null

    /** Whether [event] repeats or releases the key that closed a dialog; it is then consumed. */
    fun swallowsRelease(event: KeyEvent): Boolean {
        if (event.keyCode != releaseToSwallow) return false
        if (event.action == KeyEvent.ACTION_UP) releaseToSwallow = null
        return true
    }

    /**
     * Keys for the shown dialog, handled here rather than through Android's focus, which the
     * injected input cannot move out of touch mode: Esc cancels, Enter confirms, Tab moves between
     * text fields, and the arrow keys move through a list. Returns false only for keys that should
     * go to the dialog's focused text field; no key may reach the page behind the dialog.
     */
    fun onKey(event: KeyEvent): Boolean {
        val current = shown ?: return false
        val down = event.action == KeyEvent.ACTION_DOWN
        // Holding Esc or Enter must not close the next dialog too.
        val firstPress = down && event.repeatCount == 0
        when (event.keyCode) {
            KeyEvent.KEYCODE_ESCAPE -> if (firstPress) closeByKey(current, current.cancelAnswer(), event.keyCode)
            KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER -> {
                val answer = current.enterAnswer()
                if (firstPress && answer != null) closeByKey(current, answer, event.keyCode)
            }
            KeyEvent.KEYCODE_TAB -> {
                val fields = current.fields
                if (down && fields.size > 1) {
                    val step = if (event.isShiftPressed) -1 else 1
                    val index = fields.indexOfFirst { it.hasFocus() }.coerceAtLeast(0)
                    fields[(index + step + fields.size) % fields.size].requestFocus()
                }
            }
            KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN -> {
                val list = current.list ?: return !current.fields.any { it.hasFocus() }
                if (down) list.move(if (event.keyCode == KeyEvent.KEYCODE_DPAD_UP) -1 else 1)
            }
            else -> return !current.fields.any { it.hasFocus() }
        }
        return true
    }

    private fun closeByKey(entry: Shown<*>, answer: () -> Unit, closingKey: Int) {
        releaseToSwallow = closingKey
        finish(entry, answer)
    }

    override fun onAlertPrompt(session: GeckoSession, prompt: PromptDelegate.AlertPrompt) =
        show(session, prompt, cancel = { prompt.dismiss() }) { entry, done ->
            card(siteTitle(prompt.title), prompt.message) {
                addButtons(entry, done, positive = context.getString(R.string.dialog_ok) to { prompt.dismiss() })
            }
        }

    override fun onButtonPrompt(session: GeckoSession, prompt: PromptDelegate.ButtonPrompt) =
        show(session, prompt, cancel = { prompt.confirm(PromptDelegate.ButtonPrompt.Type.NEGATIVE) }) { entry, done ->
            card(siteTitle(prompt.title), prompt.message) {
                addButtons(
                    entry,
                    done,
                    positive = context.getString(R.string.dialog_ok) to
                        { prompt.confirm(PromptDelegate.ButtonPrompt.Type.POSITIVE) },
                    negative = context.getString(R.string.dialog_cancel) to
                        { prompt.confirm(PromptDelegate.ButtonPrompt.Type.NEGATIVE) },
                )
            }
        }

    override fun onTextPrompt(session: GeckoSession, prompt: PromptDelegate.TextPrompt) =
        show(session, prompt, cancel = { prompt.dismiss() }) { entry, done ->
            card(siteTitle(prompt.title), prompt.message) {
                val field = textField(prompt.defaultValue.orEmpty(), password = false)
                addView(field)
                addButtons(
                    entry,
                    done,
                    positive = context.getString(R.string.dialog_ok) to { prompt.confirm(field.text.toString()) },
                    negative = context.getString(R.string.dialog_cancel) to { prompt.dismiss() },
                )
                entry.fields = listOf(field)
                field.requestFocus()
            }
        }

    override fun onAuthPrompt(session: GeckoSession, prompt: PromptDelegate.AuthPrompt) =
        show(session, prompt, cancel = { prompt.dismiss() }) { entry, done ->
            card(prompt.title ?: context.getString(R.string.dialog_sign_in), prompt.message) {
                val options = prompt.authOptions
                val onlyPassword = options.flags and PromptDelegate.AuthPrompt.AuthOptions.Flags.ONLY_PASSWORD != 0
                val username = textField(options.username.orEmpty(), password = false).apply {
                    hint = context.getString(R.string.dialog_username)
                }
                val password = textField(options.password.orEmpty(), password = true).apply {
                    hint = context.getString(R.string.dialog_password)
                }
                if (!onlyPassword) addView(username)
                addView(password)
                val ok = {
                    if (onlyPassword) {
                        prompt.confirm(password.text.toString())
                    } else {
                        prompt.confirm(username.text.toString(), password.text.toString())
                    }
                }
                addButtons(
                    entry,
                    done,
                    positive = context.getString(R.string.dialog_sign_in) to ok,
                    negative = context.getString(R.string.dialog_cancel) to { prompt.dismiss() },
                )
                entry.fields = if (onlyPassword) listOf(password) else listOf(username, password)
                (if (onlyPassword || username.text.isNotEmpty()) password else username).requestFocus()
            }
        }

    override fun onBeforeUnloadPrompt(session: GeckoSession, prompt: PromptDelegate.BeforeUnloadPrompt) =
        show(session, prompt, cancel = { prompt.confirm(AllowOrDeny.DENY) }) { entry, done ->
            card(context.getString(R.string.dialog_leave_title), context.getString(R.string.dialog_leave_message)) {
                addButtons(
                    entry,
                    done,
                    positive = context.getString(R.string.dialog_leave) to { prompt.confirm(AllowOrDeny.ALLOW) },
                    negative = context.getString(R.string.dialog_stay) to { prompt.confirm(AllowOrDeny.DENY) },
                )
            }
        }

    override fun onRepostConfirmPrompt(session: GeckoSession, prompt: PromptDelegate.RepostConfirmPrompt) =
        show(session, prompt, cancel = { prompt.confirm(AllowOrDeny.DENY) }) { entry, done ->
            card(context.getString(R.string.dialog_resend_title), context.getString(R.string.dialog_resend_message)) {
                addButtons(
                    entry,
                    done,
                    positive = context.getString(R.string.dialog_resend) to { prompt.confirm(AllowOrDeny.ALLOW) },
                    negative = context.getString(R.string.dialog_cancel) to { prompt.confirm(AllowOrDeny.DENY) },
                )
            }
        }

    /** A `<select>` list (single or multiple choice) or a page's own menu. */
    // The picker opens on the phone; the monitor says so until a file is chosen.
    override fun onFilePrompt(session: GeckoSession, prompt: PromptDelegate.FilePrompt) =
        show(session, prompt, cancel = { prompt.dismiss() }) { entry, done ->
            val onResult: (List<Uri>?) -> Unit = { uris ->
                if (!prompt.isComplete) done(if (uris.isNullOrEmpty()) prompt.dismiss() else prompt.confirm(context, uris.toTypedArray()))
            }
            FilePicker.pick(
                context,
                prompt.mimeTypes,
                multiple = prompt.type == PromptDelegate.FilePrompt.Type.MULTIPLE,
                onResult = onResult,
            )
            card(siteTitle(prompt.title), context.getString(R.string.file_prompt_on_phone)) {
                addButtons(
                    entry,
                    done,
                    positive = context.getString(R.string.dialog_cancel) to {
                        FilePicker.cancel(onResult)
                        prompt.dismiss()
                    },
                )
            }
        }

    override fun onChoicePrompt(session: GeckoSession, prompt: ChoicePrompt) =
        show(session, prompt, cancel = { prompt.dismiss() }, dismissOnOutsideClick = true) { entry, done ->
            val multiple = prompt.type == ChoicePrompt.Type.MULTIPLE
            val checked = mutableSetOf<ChoicePrompt.Choice>()
            val rows = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
            // The layer itself has no size while hidden; the window behind it does.
            val windowHeight = (layer.parent as? View)?.height ?: 0
            val scroll = BoundedScrollView(context, maxHeight = (windowHeight * MAX_LIST_HEIGHT_FRACTION).toInt()).apply {
                addView(rows)
            }
            val list = ChoiceList(scroll, respond = { choice -> prompt.confirm(choice) }, done = done)
            fun addChoices(choices: Array<ChoicePrompt.Choice>, depth: Int) {
                for (choice in choices) {
                    when {
                        choice.separator -> rows.addView(separator())
                        choice.items != null -> {
                            rows.addView(choiceRow(choice.label, depth, header = true))
                            addChoices(choice.items!!, depth + 1)
                        }
                        multiple -> {
                            if (choice.selected) checked += choice
                            rows.addView(
                                CheckBox(context).apply {
                                    text = choice.label
                                    isChecked = choice.selected
                                    isEnabled = !choice.disabled
                                    setTextColor(Color.WHITE)
                                    setTextSize(TypedValue.COMPLEX_UNIT_PX, BrowserStyle.TEXT_PX)
                                    setPadding(depth * INDENT_PX, ROW_PADDING_PX, ROW_PADDING_PX, ROW_PADDING_PX)
                                    setOnCheckedChangeListener { _, on -> if (on) checked += choice else checked -= choice }
                                },
                            )
                        }
                        else -> {
                            val row = choiceRow(choice.label, depth, header = false).apply { isEnabled = !choice.disabled }
                            rows.addView(row)
                            if (!choice.disabled) list.add(row, choice)
                        }
                    }
                }
            }
            addChoices(prompt.choices, depth = 0)
            card(prompt.title?.takeIf { it.isNotBlank() }, prompt.message?.takeIf { it.isNotBlank() }, width = LIST_WIDTH_PX) {
                addView(scroll, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
                if (multiple) {
                    addButtons(
                        entry,
                        done,
                        positive = context.getString(R.string.dialog_ok) to { prompt.confirm(checked.toTypedArray()) },
                        negative = context.getString(R.string.dialog_cancel) to { prompt.dismiss() },
                    )
                } else {
                    entry.list = list
                    entry.chooser = { list.chosen() }
                    list.highlightInitial()
                }
            }
        }

    private fun show(
        session: GeckoSession,
        prompt: BasePrompt,
        cancel: () -> PromptResponse,
        dismissOnOutsideClick: Boolean = false,
        build: (entry: Shown<PromptResponse>, done: (PromptResponse) -> Unit) -> View,
    ): GeckoResult<PromptResponse> {
        val result = GeckoResult<PromptResponse>()
        val entry = Shown(session, prompt::isComplete, result, cancel)
        prompt.setDelegate(
            object : PromptDelegate.PromptInstanceDelegate {
                // The page withdrew the prompt, e.g. by navigating away.
                override fun onPromptDismiss(prompt: BasePrompt) = withdraw(entry)
            },
        )
        enqueue(entry, dismissOnOutsideClick, build)
        return result
    }

    /**
     * Asks whether the site of [uri], shown in [session], may play DRM-controlled content (it uses
     * the phone's Widevine, which identifies the device to the site's licence server). Answers
     * with a [ContentPermission] value: allowed (Gecko remembers it for the site) or asked again
     * next time.
     */
    fun askDrm(session: GeckoSession, uri: String): GeckoResult<Int> {
        val result = GeckoResult<Int>()
        var answered = false
        val entry = Shown(session, { answered }, result, cancel = { ContentPermission.VALUE_PROMPT })
        result.accept { answered = true }
        val host = hostOf(uri) ?: uri
        permissionQuestions[entry] = host
        enqueue(entry, dismissOnOutsideClick = false) { shownEntry, done ->
            card(context.getString(R.string.drm_title, host), context.getString(R.string.drm_message)) {
                // A page may ask at any moment: a key or click meant for the page must not allow
                // it, so Enter means "Not now" and Allow takes clicks only after a moment.
                addButtons(
                    shownEntry,
                    done,
                    positive = context.getString(R.string.drm_allow) to { ContentPermission.VALUE_ALLOW },
                    negative = context.getString(R.string.drm_not_now) to { ContentPermission.VALUE_PROMPT },
                    enterIsNegative = true,
                    positiveDelayMs = PERMISSION_ALLOW_DELAY_MS,
                )
            }
        }
        return result
    }

    /**
     * Asks whether an extension may be added, updated or given more permissions, listing what it
     * asks for. It may come at any moment, e.g. an update: Enter cancels, and the button that
     * allows takes clicks only after a moment, as for DRM.
     */
    fun askExtension(request: Extensions.PermissionRequest): GeckoResult<Boolean> {
        val result = GeckoResult<Boolean>()
        var answered = false
        result.accept { answered = true }
        val entry = Shown(null, { answered }, result, cancel = { false })
        val lines = request.lines.map(::permissionText)
        val (title, message, buttons) = when (request.kind) {
            Extensions.PermissionRequest.Kind.INSTALL -> Triple(
                context.getString(R.string.ext_install_title, request.name),
                context.getString(if (lines.isEmpty()) R.string.ext_install_no_permissions else R.string.ext_install_message),
                R.string.ext_add to R.string.ext_cancel,
            )
            Extensions.PermissionRequest.Kind.UPDATE -> Triple(
                context.getString(R.string.ext_update_title, request.name),
                context.getString(R.string.ext_update_message),
                R.string.ext_update to R.string.ext_cancel,
            )
            Extensions.PermissionRequest.Kind.OPTIONAL -> Triple(
                context.getString(R.string.ext_optional_title, request.name),
                context.getString(R.string.ext_optional_message),
                R.string.ext_allow to R.string.ext_deny,
            )
        }
        enqueue(entry, dismissOnOutsideClick = false) { shownEntry, done ->
            card(title, message) {
                request.icon?.let { image ->
                    val icon = ImageView(context)
                    addView(icon, 0, LinearLayout.LayoutParams(EXTENSION_ICON_PX, EXTENSION_ICON_PX).apply { bottomMargin = ROW_PADDING_PX })
                    image.getBitmap(EXTENSION_ICON_PX).accept({ bitmap -> icon.setImageBitmap(bitmap) }, { })
                }
                for (line in lines) {
                    addView(
                        TextView(context).apply {
                            text = context.getString(R.string.ext_permission_line, line)
                            setTextColor(Color.WHITE)
                            setTextSize(TypedValue.COMPLEX_UNIT_PX, BrowserStyle.TEXT_PX)
                            setPadding(0, 0, 0, ROW_PADDING_PX / 2)
                        },
                    )
                }
                addButtons(
                    shownEntry,
                    done,
                    positive = context.getString(buttons.first) to { true },
                    negative = context.getString(buttons.second) to { false },
                    enterIsNegative = true,
                    positiveDelayMs = PERMISSION_ALLOW_DELAY_MS,
                )
            }
        }
        return result
    }

    /** Tells that an extension ([name], if known) could not be added, and why ([code], an InstallException code). */
    fun showExtensionInstallFailed(name: String?, code: Int) {
        val result = GeckoResult<Boolean>()
        var answered = false
        result.accept { answered = true }
        val entry = Shown(null, { answered }, result, cancel = { false })
        val title = if (name.isNullOrBlank()) context.getString(R.string.ext_failed_title_unknown) else context.getString(R.string.ext_failed_title, name)
        val message = when (code) {
            WebExtension.InstallException.ErrorCodes.ERROR_SIGNEDSTATE_REQUIRED -> context.getString(R.string.ext_failed_unsigned)
            Extensions.ERROR_INSECURE -> context.getString(R.string.ext_failed_insecure)
            WebExtension.InstallException.ErrorCodes.ERROR_INCOMPATIBLE,
            WebExtension.InstallException.ErrorCodes.ERROR_UNSUPPORTED_ADDON_TYPE,
            -> context.getString(R.string.ext_failed_incompatible)
            WebExtension.InstallException.ErrorCodes.ERROR_NETWORK_FAILURE -> context.getString(R.string.ext_failed_network)
            WebExtension.InstallException.ErrorCodes.ERROR_CORRUPT_FILE,
            WebExtension.InstallException.ErrorCodes.ERROR_INCORRECT_HASH,
            WebExtension.InstallException.ErrorCodes.ERROR_UNEXPECTED_ADDON_TYPE,
            -> context.getString(R.string.ext_failed_corrupt)
            WebExtension.InstallException.ErrorCodes.ERROR_BLOCKLISTED,
            WebExtension.InstallException.ErrorCodes.ERROR_SOFT_BLOCKED,
            -> context.getString(R.string.ext_failed_blocked)
            else -> context.getString(R.string.ext_failed_other, code)
        }
        enqueue(entry, dismissOnOutsideClick = true) { shownEntry, done ->
            card(title, message) {
                addButtons(shownEntry, done, positive = context.getString(R.string.dialog_ok) to { true })
            }
        }
    }

    private fun permissionText(line: PermissionLine): String = when (line) {
        PermissionLine.AllSites -> context.getString(R.string.ext_perm_all_sites)
        is PermissionLine.Site -> context.getString(R.string.ext_perm_site, line.host)
        is PermissionLine.Domain -> context.getString(R.string.ext_perm_domain, line.domain)
        is PermissionLine.OtherSites -> context.getString(R.string.ext_perm_other_sites, line.count)
        is PermissionLine.Api -> context.getString(line.message)
        is PermissionLine.Other -> context.getString(R.string.ext_perm_other, line.permission)
        is PermissionLine.DataCollection ->
            if (line.kinds.isEmpty()) context.getString(R.string.ext_data_none) else context.getString(R.string.ext_data_collected, line.kinds.joinToString(", "))
    }

    /**
     * Answers every dialog, shown or waiting, as Esc would, and clears them, e.g. when the window
     * closes: GeckoView, an extension install or an update check would otherwise wait for ever.
     */
    fun cancelAll() {
        val entries = listOfNotNull(shown) + waiting.map { it.first }
        waiting.clear()
        shown = null
        permissionQuestions.clear()
        layer.removeAllViews()
        layer.visibility = View.GONE
        for (entry in entries) {
            if (!entry.isComplete()) entry.cancelAnswer()()
        }
    }

    /**
     * Withdraws [session]'s permission questions (answered "Not now"): all of them if [url] is
     * null (its tab is closing), else those for another site than [url]'s.
     */
    fun withdrawPermissionQuestions(session: GeckoSession, url: String?) {
        val host = url?.let(::hostOf)
        permissionQuestions.entries
            .filter { (entry, asked) -> entry.session === session && (url == null || asked != host) }
            .map { it.key }
            .forEach(::withdraw)
    }

    private fun hostOf(uri: String): String? = runCatching { Uri.parse(uri).host }.getOrNull()?.takeIf { it.isNotBlank() }

    private fun <R> enqueue(
        entry: Shown<R>,
        dismissOnOutsideClick: Boolean,
        build: (entry: Shown<R>, done: (R) -> Unit) -> View,
    ) {
        val content = {
            build(entry) { response -> finish(entry) { entry.result.complete(response) } }.also { card ->
                if (dismissOnOutsideClick) layer.setOnClickListener { finish(entry, entry.cancelAnswer()) } else layer.setOnClickListener(null)
                // Clicks on the card must not reach the layer behind it.
                card.isClickable = true
            }
        }
        if (shown == null) present(entry, content) else waiting.addLast(entry to content)
    }

    private fun present(entry: Shown<*>, content: () -> View) {
        shown = entry
        entry.session?.let(onShowing)
        layer.removeAllViews()
        layer.setBackgroundColor(SCRIM_COLOR)
        // The scrim takes clicks, so the page behind the dialog cannot be used meanwhile.
        layer.isClickable = true
        layer.visibility = View.VISIBLE
        layer.addView(
            content(),
            FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER),
        )
    }

    private fun finish(entry: Shown<*>, answer: () -> Unit) {
        if (shown !== entry) return
        answer()
        close(entry)
    }

    // GeckoView no longer waits for the answer, but every result is still completed once. A
    // prompt must not be answered twice, which GeckoView treats as an error.
    private fun withdraw(entry: Shown<*>) {
        val answerable = !entry.isComplete()
        if (shown === entry) {
            if (answerable) finish(entry, entry.cancelAnswer()) else close(entry)
        } else if (waiting.removeAll { it.first === entry } && answerable) {
            entry.cancelAnswer()()
        }
        permissionQuestions.remove(entry)
    }

    private fun close(entry: Shown<*>) {
        permissionQuestions.remove(entry)
        if (shown !== entry) return
        shown = null
        layer.removeAllViews()
        layer.visibility = View.GONE
        val next = waiting.removeFirstOrNull()
        if (next != null) present(next.first, next.second) else onClosed()
    }

    /** A dialog title that names the site, e.g. "example.com says", so pages cannot impersonate it. */
    private fun siteTitle(pageTitle: String?): String {
        val host = runCatching { Uri.parse(currentUrl()).host }.getOrNull()
        return when {
            !host.isNullOrBlank() -> context.getString(R.string.dialog_site_says, host)
            !pageTitle.isNullOrBlank() -> pageTitle
            else -> ""
        }
    }

    private fun card(title: String?, message: String?, width: Int = CARD_WIDTH_PX, body: LinearLayout.() -> Unit) =
        LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            background = GradientDrawable().apply {
                setColor(CARD_COLOR)
                cornerRadius = CORNER_RADIUS_PX
            }
            setPadding(CARD_PADDING_PX, CARD_PADDING_PX, CARD_PADDING_PX, CARD_PADDING_PX)
            minimumWidth = width
            if (!title.isNullOrBlank()) {
                addView(
                    TextView(context).apply {
                        text = title
                        setTextColor(Color.WHITE)
                        setTypeface(typeface, Typeface.BOLD)
                        setTextSize(TypedValue.COMPLEX_UNIT_PX, TITLE_TEXT_PX)
                        setPadding(0, 0, 0, ROW_PADDING_PX)
                    },
                )
            }
            if (!message.isNullOrBlank()) {
                addView(
                    TextView(context).apply {
                        text = message
                        maxWidth = width
                        setTextColor(BrowserStyle.SECONDARY_TEXT_COLOR)
                        setTextSize(TypedValue.COMPLEX_UNIT_PX, BrowserStyle.TEXT_PX)
                        setPadding(0, 0, 0, ROW_PADDING_PX)
                    },
                )
            }
            body()
            layoutParams = FrameLayout.LayoutParams(width, ViewGroup.LayoutParams.WRAP_CONTENT)
        }

    /** Adds the dialog's buttons; Enter presses [positive]. */
    private fun <R> LinearLayout.addButtons(
        entry: Shown<R>,
        done: (R) -> Unit,
        positive: Pair<String, () -> R>,
        negative: Pair<String, () -> R>? = null,
        enterIsNegative: Boolean = false,
        positiveDelayMs: Long = 0,
    ) {
        val row = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.END
            setPadding(0, ROW_PADDING_PX, 0, 0)
        }
        negative?.let { (label, respond) -> row.addView(dialogButton(label) { done(respond()) }) }
        val positiveButton = dialogButton(positive.first) { done(positive.second()) }
        if (positiveDelayMs > 0) {
            positiveButton.isEnabled = false
            positiveButton.postDelayed({ positiveButton.isEnabled = true }, positiveDelayMs)
        }
        row.addView(positiveButton)
        addView(row, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        entry.enter = if (enterIsNegative) negative?.second else positive.second
    }

    private fun dialogButton(label: String, onClick: () -> Unit) = Button(context).apply {
        text = label
        isAllCaps = false
        setTextSize(TypedValue.COMPLEX_UNIT_PX, BrowserStyle.TEXT_PX)
        setOnClickListener { onClick() }
    }

    private fun textField(value: String, password: Boolean) = BrowserEditText(context).apply {
        setText(value)
        isSingleLine = true
        showSoftInputOnFocus = false
        setSelectAllOnFocus(true)
        inputType = if (password) {
            InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
        } else {
            InputType.TYPE_CLASS_TEXT
        }
        setTextSize(TypedValue.COMPLEX_UNIT_PX, BrowserStyle.TEXT_PX)
    }

    private fun choiceRow(label: String, depth: Int, header: Boolean) = TextView(context).apply {
        text = label
        setTextColor(if (header) BrowserStyle.SECONDARY_TEXT_COLOR else Color.WHITE)
        if (header) setTypeface(typeface, Typeface.BOLD)
        setTextSize(TypedValue.COMPLEX_UNIT_PX, BrowserStyle.TEXT_PX)
        setPadding(ROW_PADDING_PX + depth * INDENT_PX, ROW_PADDING_PX, ROW_PADDING_PX, ROW_PADDING_PX)
    }

    private fun separator() = View(context).apply {
        setBackgroundColor(BrowserStyle.DISABLED_ICON_COLOR)
        layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 1).apply {
            setMargins(0, ROW_PADDING_PX / 2, 0, ROW_PADDING_PX / 2)
        }
    }

    private companion object {
        const val PERMISSION_ALLOW_DELAY_MS = 1_000L
        const val EXTENSION_ICON_PX = 32
        const val CARD_WIDTH_PX = 480
        const val LIST_WIDTH_PX = 400
        const val CARD_PADDING_PX = 20
        const val ROW_PADDING_PX = 8
        const val INDENT_PX = 16
        const val TITLE_TEXT_PX = 17f
        const val MAX_LIST_HEIGHT_FRACTION = 0.7f
        const val CORNER_RADIUS_PX = 10f
        val CARD_COLOR = Color.rgb(0x2B, 0x2C, 0x30)
        val SCRIM_COLOR = Color.argb(0x80, 0, 0, 0)
    }
}
