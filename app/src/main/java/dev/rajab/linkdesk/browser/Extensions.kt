package dev.rajab.linkdesk.browser

import android.content.Context
import android.graphics.Bitmap
import android.os.Handler
import android.os.Looper
import android.util.Log
import androidx.core.content.edit
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import org.mozilla.geckoview.AllowOrDeny
import org.mozilla.geckoview.GeckoResult
import org.mozilla.geckoview.GeckoRuntime
import org.mozilla.geckoview.GeckoSession
import org.mozilla.geckoview.Image
import org.mozilla.geckoview.WebExtension
import org.mozilla.geckoview.WebExtensionController

/**
 * The browser's Firefox extensions, from addons.mozilla.org: installed from a page ("Add to
 * Firefox", or any link to a signed .xpi) after the user agrees to what they ask for, listed in
 * the settings to turn off, open the options of, remove or update, and shown as toolbar buttons.
 * LinkDesk's own built-in extension is not among them.
 *
 * uBlock Origin comes preinstalled: bundled in assets/ublock as Mozilla signed it, installed on
 * the first start (from addons.mozilla.org should the bundled copy fail), and replaced when a
 * newer one is bundled. Its prompts are accepted without asking. Once removed, it stays removed.
 *
 * When the browser starts, at most once a day, Gecko asks addons.mozilla.org for updates.
 *
 * Threading: main thread.
 */
class Extensions(context: Context, private val host: Host) {
    /**
     * Where extensions' tabs, popups and questions go. With several windows on several monitors:
     * tabs and popups go to the window whose tab extensions act on (the focused one, or the one
     * whose toolbar button was clicked), questions to the focused window.
     */
    interface Host {
        /** Opens [url] in a new tab; false if there is no window for it. */
        fun openTab(url: String): Boolean

        /**
         * A new, unopened tab's session for [extension] to load, selected if [select], in a window
         * where it may run (never a private one it is not allowed in); null if there is nowhere.
         */
        fun newTab(extension: WebExtension, select: Boolean): GeckoSession?

        /** Shows [popup] over the page; false if it cannot. */
        fun showPopup(popup: GeckoSession): Boolean

        fun closePopup()

        /** Whether the popup shows in the window a new one would open in (the clicked or focused one). */
        fun popupInTargetWindow(): Boolean

        /** [extension] is installed and on: tabs follow its toolbar buttons from now on. */
        fun onReady(extension: WebExtension)

        /** [extension] was removed or turned off: tabs drop its toolbar buttons. */
        fun onGone(extension: WebExtension)

        /** Asks the user [request]; completes with whether they allowed it. */
        fun ask(request: PermissionRequest): GeckoResult<Boolean>

        /** Installing [name] (null if unknown) failed with an InstallException [code]. */
        fun onInstallFailed(name: String?, code: Int)
    }

    /** A question about an extension's permissions, with the lines to show. */
    data class PermissionRequest(val kind: Kind, val name: String, val icon: Image?, val lines: List<PermissionLine>) {
        enum class Kind { INSTALL, UPDATE, OPTIONAL }
    }

    /** An installed extension, for the settings and the toolbar. */
    data class Installed(
        val id: String,
        val name: String,
        val version: String,
        val enabled: Boolean,
        val icon: Bitmap?,
        val optionsUrl: String?,
        /** Its toolbar and address-bar buttons as the extension set them for every tab. */
        val browserAction: WebExtension.Action?,
        val pageAction: WebExtension.Action?,
        /** Runs in private windows too; extensions are off there unless allowed. */
        val allowedInPrivate: Boolean = false,
    )

    enum class BundledStatus { NOT_STARTED, INSTALLING, DONE, FAILED }

    sealed interface UpdateStatus {
        data object Checking : UpdateStatus

        data class Done(val updated: Int, val failed: Int) : UpdateStatus
    }

    data class State(
        /** By name. */
        val installed: List<Installed> = emptyList(),
        val bundled: BundledStatus = BundledStatus.NOT_STARTED,
        val update: UpdateStatus? = null,
    )

    private val preferences = context.getSharedPreferences("extensions", Context.MODE_PRIVATE)
    private val handler = Handler(Looper.getMainLooper())
    private val _state = MutableStateFlow(State())
    val state: StateFlow<State> = _state.asStateFlow()

    private var runtime: GeckoRuntime? = null
    private val extensions = mutableMapOf<String, WebExtension>()
    private val icons = mutableMapOf<String, Pair<String, Bitmap?>>()
    private val browserActions = mutableMapOf<String, WebExtension.Action>()
    private val pageActions = mutableMapOf<String, WebExtension.Action>()
    private var refreshQueued = false

    // While LinkDesk installs its bundled uBlock Origin, whose prompt it accepts itself.
    private var installingBundled = false

    // Each update check, so a late answer to one that timed out is ignored.
    private var updateCheck = 0

    // The open popup and the extension it belongs to.
    private var popup: GeckoSession? = null
    private var popupOwner: String? = null

    private val prompts = object : WebExtensionController.PromptDelegate {
        override fun onInstallPromptRequest(
            extension: WebExtension,
            permissions: Array<String>,
            origins: Array<String>,
            dataCollectionPermissions: Array<String>,
        ): GeckoResult<WebExtension.PermissionPromptResponse> {
            // Only LinkDesk's own install of uBlock Origin goes without asking; a page offering
            // it asks like any other. Others start off in private windows (the phone's Extensions
            // card allows them there).
            if (installingBundled && extension.id == BUNDLED_ID) {
                // Ads and trackers are blocked in private windows too.
                return GeckoResult.fromValue(WebExtension.PermissionPromptResponse(true, true, false))
            }
            return ask(PermissionRequest.Kind.INSTALL, extension, permissions, origins, dataCollectionPermissions)
                .map { allowed -> WebExtension.PermissionPromptResponse(allowed == true, false, false) }
        }

        override fun onUpdatePrompt(
            extension: WebExtension,
            newPermissions: Array<String>,
            newOrigins: Array<String>,
            newDataCollectionPermissions: Array<String>,
        ): GeckoResult<AllowOrDeny> = askAllowOrDeny(PermissionRequest.Kind.UPDATE, extension, newPermissions, newOrigins, newDataCollectionPermissions)

        override fun onOptionalPrompt(
            extension: WebExtension,
            permissions: Array<String>,
            origins: Array<String>,
            dataCollectionPermissions: Array<String>,
        ): GeckoResult<AllowOrDeny> = askAllowOrDeny(PermissionRequest.Kind.OPTIONAL, extension, permissions, origins, dataCollectionPermissions)
    }

    // Installs, removals and switching on and off, wherever they come from.
    private val addons = object : WebExtensionController.AddonManagerDelegate {
        override fun onInstalled(extension: WebExtension) = queueRefresh()

        override fun onUninstalled(extension: WebExtension) = queueRefresh()

        override fun onEnabled(extension: WebExtension) = queueRefresh()

        override fun onDisabled(extension: WebExtension) = queueRefresh()

        override fun onReady(extension: WebExtension) = queueRefresh()

        // Every failed install is told here, once: from a page, a link or the bundled copy.
        override fun onInstallationFailed(extension: WebExtension?, installException: WebExtension.InstallException) {
            if (installException.code == WebExtension.InstallException.ErrorCodes.ERROR_USER_CANCELED) return
            // The bundled copy failing is shown in the settings, not as a dialog at startup; a
            // failure naming no extension at that time is taken to be it.
            val name = extension?.metaData?.name ?: installException.extensionName
            val bundled = extension?.id == BUNDLED_ID || (extension == null && (name == null || name == BUNDLED_NAME))
            if (installingBundled && bundled) return
            host.onInstallFailed(name, installException.code)
        }
    }

    private val actions = object : WebExtension.ActionDelegate {
        override fun onBrowserAction(extension: WebExtension, session: GeckoSession?, action: WebExtension.Action) {
            if (session != null) return
            browserActions[extension.id] = action
            publish()
        }

        override fun onPageAction(extension: WebExtension, session: GeckoSession?, action: WebExtension.Action) {
            if (session != null) return
            pageActions[extension.id] = action
            publish()
        }

        override fun onTogglePopup(extension: WebExtension, action: WebExtension.Action): GeckoResult<GeckoSession>? =
            openPopup(extension.id, toggle = true)

        override fun onOpenPopup(extension: WebExtension, action: WebExtension.Action): GeckoResult<GeckoSession>? =
            openPopup(extension.id, toggle = false)
    }

    private val tabs = object : WebExtension.TabDelegate {
        override fun onNewTab(extension: WebExtension, createDetails: WebExtension.CreateTabDetails): GeckoResult<GeckoSession>? =
            host.newTab(extension, select = createDetails.active != false)?.let { GeckoResult.fromValue(it) }

        override fun onOpenOptionsPage(extension: WebExtension) {
            openOptions(extension.id)
        }
    }

    /** Lists the extensions, installs uBlock Origin if needed and checks for updates, once the browser engine runs. */
    fun start(runtime: GeckoRuntime) {
        if (this.runtime != null) return
        this.runtime = runtime
        val controller = runtime.webExtensionController
        controller.promptDelegate = prompts
        controller.setAddonManagerDelegate(addons)
        refresh { installed ->
            val bundled = installed[BUNDLED_ID]
            when {
                bundled != null -> {
                    preferences.edit { remove(KEY_BUNDLED_REMOVED) }
                    if (ExtensionVersion.isNewer(BUNDLED_VERSION, bundled.metaData.version)) installBundled(controller) else bundledDone()
                }
                preferences.getBoolean(KEY_BUNDLED_REMOVED, false) -> bundledDone()
                else -> installBundled(controller)
            }
            if (ExtensionUpdates.isDue(preferences.getLong(KEY_LAST_UPDATE_CHECK, 0), System.currentTimeMillis())) checkForUpdates()
        }
    }

    /** The extensions installed and on, for a new tab to follow their buttons. */
    fun enabledExtensions(): List<WebExtension> = extensions.values.filter { it.metaData.enabled }

    /**
     * Installs the extension at [url], a link to a .xpi file, after asking the user; only over
     * https, so no one on the way can swap the file. Failures are told by [addons].
     */
    fun install(url: String) {
        val controller = runtime?.webExtensionController ?: return
        if (!url.startsWith("https://", ignoreCase = true)) {
            host.onInstallFailed(null, ERROR_INSECURE)
            return
        }
        // Not its address: the link may come from a private window, and diagnostics include the log.
        controller.install(url).accept({ queueRefresh() }, { error -> Log.w(TAG, "Could not install an extension from a link", error) })
    }

    /** Lets [id] run in private windows, or not. Other than uBlock Origin, extensions are off there at first. */
    fun setAllowedInPrivate(id: String, allowed: Boolean) {
        val extension = extensions[id] ?: return
        val controller = runtime?.webExtensionController ?: return
        // The user's choice, also for uBlock Origin: not changed again on the next start.
        if (id == BUNDLED_ID) preferences.edit { putBoolean(KEY_BUNDLED_PRIVATE_SET, true) }
        controller.setAllowedInPrivateBrowsing(extension, allowed).accept({ queueRefresh() }, { error -> Log.w(TAG, "Could not change $id in private windows", error) })
    }

    // uBlock Origin runs in private windows, also one installed before they existed; once, so
    // the user can turn that off.
    private fun allowBundledInPrivateOnce() {
        if (preferences.getBoolean(KEY_BUNDLED_PRIVATE_SET, false)) return
        val bundled = extensions[BUNDLED_ID] ?: return
        val controller = runtime?.webExtensionController ?: return
        preferences.edit { putBoolean(KEY_BUNDLED_PRIVATE_SET, true) }
        if (bundled.metaData.allowedInPrivateBrowsing) return
        controller.setAllowedInPrivateBrowsing(bundled, true).accept({ queueRefresh() }, { error -> Log.w(TAG, "Could not allow uBlock Origin in private windows", error) })
    }

    fun setEnabled(id: String, enabled: Boolean) {
        val extension = extensions[id] ?: return
        val controller = runtime?.webExtensionController ?: return
        if (!enabled && popupOwner == id) host.closePopup()
        val source = WebExtensionController.EnableSource.USER
        val change = if (enabled) controller.enable(extension, source) else controller.disable(extension, source)
        change.accept({ queueRefresh() }, { error -> Log.w(TAG, "Could not switch $id", error) })
    }

    fun remove(id: String) {
        val extension = extensions[id] ?: return
        val controller = runtime?.webExtensionController ?: return
        if (popupOwner == id) host.closePopup()
        // The user chose to be without it: not installed again on the next start.
        if (id == BUNDLED_ID) preferences.edit { putBoolean(KEY_BUNDLED_REMOVED, true) }
        controller.uninstall(extension).accept({ queueRefresh() }, { error -> Log.w(TAG, "Could not remove $id", error) })
    }

    /** Opens [id]'s options page in a new tab; false if it has none. */
    fun openOptions(id: String): Boolean {
        val extension = extensions[id]?.takeIf { it.metaData.enabled } ?: return false
        val url = extension.metaData.optionsPageUrl ?: return false
        return host.openTab(url)
    }

    /** Opens addons.mozilla.org's extensions in a new tab; false if there is no window for it. */
    fun openAddonsSite(): Boolean = host.openTab(ADDONS_SITE)

    /** Asks addons.mozilla.org for newer versions of every extension. */
    fun checkForUpdates() {
        val controller = runtime?.webExtensionController ?: return
        if (_state.value.update == UpdateStatus.Checking) return
        preferences.edit { putLong(KEY_LAST_UPDATE_CHECK, System.currentTimeMillis()) }
        val all = extensions.values.toList()
        if (all.isEmpty()) {
            _state.update { it.copy(update = UpdateStatus.Done(0, 0)) }
            return
        }
        _state.update { it.copy(update = UpdateStatus.Checking) }
        val check = ++updateCheck
        var waiting = all.size
        var updated = 0
        var failed = 0
        val finish = {
            if (check == updateCheck && --waiting == 0) {
                _state.update { it.copy(update = UpdateStatus.Done(updated, failed)) }
                queueRefresh()
            }
        }
        // An answer that never comes (e.g. an update waiting on a dialog that went) must not
        // leave the check running for ever and block the next ones.
        handler.postDelayed({
            if (check == updateCheck && _state.value.update == UpdateStatus.Checking) {
                updateCheck++
                _state.update { it.copy(update = UpdateStatus.Done(updated, failed + waiting)) }
                queueRefresh()
            }
        }, UPDATE_TIMEOUT_MS)
        for (extension in all) {
            controller.update(extension).accept(
                { result ->
                    if (result != null) updated++
                    finish()
                },
                { error ->
                    Log.w(TAG, "Could not check ${extension.id} for an update", error)
                    failed++
                    finish()
                },
            )
        }
    }

    /** A toolbar button: opens [action]'s popup, or closes it if it is open; or tells the extension it was clicked. */
    fun click(id: String, action: WebExtension.Action) {
        if (popup?.isOpen == true) {
            // Only a click in the popup's own window closes it; elsewhere it moves there.
            val toggledOff = popupOwner == id && host.popupInTargetWindow()
            host.closePopup()
            if (toggledOff) return
        }
        action.click()
    }

    /** The popup was closed (a click elsewhere, Esc, or the popup closed itself). */
    fun onPopupClosed(session: GeckoSession) {
        if (session.isOpen) session.close()
        if (popup === session) {
            popup = null
            popupOwner = null
        }
    }

    private fun ask(
        kind: PermissionRequest.Kind,
        extension: WebExtension,
        permissions: Array<String>,
        origins: Array<String>,
        dataCollection: Array<String>,
    ): GeckoResult<Boolean> {
        val lines = ExtensionPermissions.describe(permissions.toList(), origins.toList(), dataCollection.toList())
        val name = extension.metaData.name?.takeIf { it.isNotBlank() } ?: extension.id
        return host.ask(PermissionRequest(kind, name, extension.metaData.icon, lines))
    }

    private fun askAllowOrDeny(
        kind: PermissionRequest.Kind,
        extension: WebExtension,
        permissions: Array<String>,
        origins: Array<String>,
        dataCollection: Array<String>,
    ): GeckoResult<AllowOrDeny> {
        if (kind == PermissionRequest.Kind.UPDATE && extension.id == BUNDLED_ID) return GeckoResult.fromValue(AllowOrDeny.ALLOW)
        return ask(kind, extension, permissions, origins, dataCollection).map { allowed -> if (allowed == true) AllowOrDeny.ALLOW else AllowOrDeny.DENY }
    }

    private fun installBundled(controller: WebExtensionController, uri: String = BUNDLED_URI) {
        installingBundled = true
        _state.update { it.copy(bundled = BundledStatus.INSTALLING) }
        controller.install(uri).accept(
            { installed ->
                if (installed == null) bundledFailed(null) else bundledDone()
                queueRefresh()
            },
            { error ->
                if (uri == BUNDLED_URI) {
                    Log.w(TAG, "Could not install the bundled uBlock Origin; trying addons.mozilla.org", error)
                    installBundled(controller, AMO_BUNDLED_URI)
                } else {
                    bundledFailed(error)
                }
            },
        )
    }

    private fun bundledDone() {
        endBundledInstall()
        _state.update { it.copy(bundled = BundledStatus.DONE) }
    }

    private fun bundledFailed(error: Throwable?) {
        endBundledInstall()
        Log.w(TAG, "Could not install uBlock Origin", error)
        _state.update { it.copy(bundled = BundledStatus.FAILED) }
    }

    // After Gecko's events about the install that may still be on their way.
    private fun endBundledInstall() {
        handler.post { installingBundled = false }
    }

    // Several events often come at once, e.g. on install.
    private fun queueRefresh() {
        if (refreshQueued) return
        refreshQueued = true
        handler.post {
            refreshQueued = false
            refresh()
        }
    }

    /** Lists the installed extensions anew, then runs [then] with them by ID. */
    private fun refresh(then: (Map<String, WebExtension>) -> Unit = {}) {
        val controller = runtime?.webExtensionController ?: return
        controller.list().accept(
            { list ->
                val current = list.orEmpty().filter { !it.isBuiltIn }.associateBy { it.id }
                for ((id, gone) in extensions) {
                    if (id !in current) {
                        host.onGone(gone)
                        browserActions.remove(id)
                        pageActions.remove(id)
                        icons.remove(id)
                    }
                }
                extensions.clear()
                extensions.putAll(current)
                for (extension in current.values) {
                    extension.setActionDelegate(actions)
                    extension.setTabDelegate(tabs)
                    if (extension.metaData.enabled) host.onReady(extension) else host.onGone(extension)
                    loadIcon(extension)
                }
                publish()
                allowBundledInPrivateOnce()
                then(current)
            },
            { error -> Log.w(TAG, "Could not list extensions", error) },
        )
    }

    private fun loadIcon(extension: WebExtension) {
        val version = extension.metaData.version
        if (icons[extension.id]?.first == version) return
        icons[extension.id] = version to null
        extension.metaData.icon?.getBitmap(ICON_SIZE_PX)?.accept(
            { bitmap ->
                if (icons[extension.id]?.first != version) return@accept
                icons[extension.id] = version to bitmap
                publish()
            },
            { error -> Log.w(TAG, "No icon for ${extension.id}", error) },
        )
    }

    private fun publish() {
        val installed = extensions.values.map { extension ->
            val meta = extension.metaData
            Installed(
                id = extension.id,
                name = meta.name?.takeIf { it.isNotBlank() } ?: extension.id,
                version = meta.version,
                enabled = meta.enabled,
                icon = icons[extension.id]?.second,
                optionsUrl = meta.optionsPageUrl,
                browserAction = browserActions[extension.id],
                pageAction = pageActions[extension.id],
                allowedInPrivate = meta.allowedInPrivateBrowsing,
            )
        }.sortedBy { it.name.lowercase() }
        _state.update { it.copy(installed = installed) }
    }

    private fun openPopup(id: String, toggle: Boolean): GeckoResult<GeckoSession>? {
        if (popup?.isOpen == true) {
            val sameOwner = popupOwner == id && host.popupInTargetWindow()
            host.closePopup()
            if (toggle && sameOwner) return null
        }
        val runtime = runtime ?: return null
        val session = GeckoSession()
        session.contentDelegate = object : GeckoSession.ContentDelegate {
            override fun onCloseRequest(session: GeckoSession) = host.closePopup()
        }
        session.open(runtime)
        if (!host.showPopup(session)) {
            session.close()
            return null
        }
        popup = session
        popupOwner = id
        return GeckoResult.fromValue(session)
    }

    companion object {
        /** An install refused because its address is not https, for [Host.onInstallFailed]. */
        const val ERROR_INSECURE = -1000

        private const val TAG = "Extensions"
        private const val BUNDLED_ID = "uBlock0@raymondhill.net"
        private const val BUNDLED_NAME = "uBlock Origin"

        /** The uBlock Origin version in assets/ublock; update both together. */
        private const val BUNDLED_VERSION = "1.77.4"
        private const val BUNDLED_URI = "resource://android/assets/ublock/ublock-origin.xpi"
        private const val AMO_BUNDLED_URI = "https://addons.mozilla.org/firefox/downloads/latest/ublock-origin/latest.xpi"
        private const val ADDONS_SITE = "https://addons.mozilla.org/firefox/extensions/"
        private const val ICON_SIZE_PX = 48
        private const val KEY_LAST_UPDATE_CHECK = "last_update_check"
        private const val KEY_BUNDLED_REMOVED = "bundled_removed"
        private const val KEY_BUNDLED_PRIVATE_SET = "bundled_private_set"
        private const val UPDATE_TIMEOUT_MS = 2 * 60 * 1000L
    }
}
