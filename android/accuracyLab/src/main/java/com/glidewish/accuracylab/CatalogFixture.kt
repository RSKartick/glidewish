package com.glidewish.accuracylab

import android.annotation.SuppressLint
import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.text.Editable
import android.text.TextWatcher
import android.view.KeyEvent
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

// Fixed fixture labels keep manual scenarios reproducible across device locales.
@SuppressLint("SetTextI18n")
internal class CatalogFixture(
    private val activity: Activity,
    status: TextView,
    private val searchInDialog: Boolean,
    private val catalog: LabCatalog,
    private val record: (String) -> Unit,
) {
    private val views = WorkflowViews(activity, status, LabSkin.STORE)
    private val content = column()
    private val keyboard = activity.getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
    private var category: String? = null

    init {
        views.page("App catalog", scrollable = false).apply {
            addView(content, LinearLayout.LayoutParams(-1, 0, 1f))
        }
        showHome()
    }

    private fun showHome() {
        content.removeAllViews()
        content.addView(views.card(LabSkin.STORE.tint).apply {
            addView(title("Discover apps"))
            addView(views.label("Search listings, compare publishers, and manage sample installs.", 14f))
        })
        content.addView(button("Search apps") {
            record("catalog search opened")
            if (searchInDialog) showSearchDialog() else showSearch(focus = true)
        })
        content.addView(button("Installed apps", ::showInstalled))
        content.addView(button(category?.let { "Category: $it" } ?: "Browse categories") {
            val categories = listOf("All apps") + catalog.categories()
            views.choose("App categories", categories) { index ->
                category = categories[index].takeUnless { index == 0 }
                showHome()
            }
        })
        val listings = column()
        for (entry in catalog.discover(category)) {
            listings.addView(views.tile(entry.title, "${entry.publisher} · ${entry.category}",
                art = appMark(entry), note = "Browse listing") {
                record("catalog opened ${entry.id}")
                showDetails(entry, "Catalog home", ::showHome)
            })
        }
        content.addView(ScrollView(activity).apply { addView(listings) }, LinearLayout.LayoutParams(-1, 0, 1f))
    }

    private fun showInstalled() {
        content.removeAllViews()
        content.addView(title("Installed apps"))
        val entries = catalog.installedEntries()
        if (entries.isEmpty()) content.addView(title("No installed apps"))
        val listings = column()
        for (entry in entries) {
            listings.addView(views.tile(entry.title, entry.publisher, art = appMark(entry),
                note = "Version ${catalog.version(entry)}") {
                record("catalog opened ${entry.id}")
                showDetails(entry, "Back to installed apps", ::showInstalled)
            })
        }
        content.addView(ScrollView(activity).apply { addView(listings) }, LinearLayout.LayoutParams(-1, 0, 1f))
        content.addView(button("Catalog home", ::showHome))
    }

    private fun showSearch(previousQuery: String? = null, focus: Boolean = false) {
        content.removeAllViews()
        content.addView(title("Catalog search"))
        val field = searchField(previousQuery.orEmpty())
        val resultRows = column()
        val scroll = ScrollView(activity).apply { addView(resultRows) }
        val submit = bindSearch(field) { query, source ->
            val matches = catalog.search(query)
            record("catalog submit $source ${matches.size}")
            showResults(resultRows, query, matches)
            scroll.scrollTo(0, 0)
        }
        content.addView(field)
        content.addView(button("Search") { submit("button") })
        content.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))
        content.addView(button("Catalog home", ::showHome))
        if (previousQuery != null) showResults(resultRows, previousQuery, catalog.search(previousQuery))
        if (focus) openKeyboard(field)
    }

    private fun showSearchDialog() {
        val field = searchField("")
        val dialog = AlertDialog.Builder(activity)
            .setTitle("Catalog search")
            .setView(field)
            .setNegativeButton("Cancel") { _, _ -> record("catalog search cancelled") }
            .setPositiveButton("Search", null)
            .create()
        val submit = bindSearch(field) { query, source ->
            record("catalog submit dialog-$source ${catalog.search(query).size}")
            dialog.dismiss()
            showSearch(previousQuery = query)
        }
        dialog.setOnCancelListener { record("catalog search cancelled") }
        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener { submit("button") }
            openKeyboard(field)
        }
        dialog.show()
    }

    private fun searchField(query: String) = views.input("Search apps", query).apply {
        imeOptions = EditorInfo.IME_ACTION_SEARCH
    }

    private fun bindSearch(field: EditText, onSubmit: (query: String, source: String) -> Unit): (String) -> Unit {
        var editLogged = false
        field.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                if (!editLogged && !s.isNullOrBlank()) {
                    editLogged = true
                    record("catalog query entered")
                }
            }
            override fun afterTextChanged(s: Editable?) = Unit
        })

        fun submit(source: String) {
            keyboard.hideSoftInputFromWindow(field.windowToken, 0)
            editLogged = false
            onSubmit(field.text.toString().trim(), source)
        }

        field.setOnEditorActionListener { _, action, event ->
            when {
                event?.keyCode == KeyEvent.KEYCODE_ENTER -> {
                    if (event.action == KeyEvent.ACTION_UP && !event.isCanceled) submit("enter")
                    true
                }
                action == EditorInfo.IME_ACTION_SEARCH -> {
                    submit("ime")
                    true
                }
                else -> false
            }
        }
        return ::submit
    }

    private fun openKeyboard(field: EditText) {
        field.requestFocus()
        field.post { keyboard.showSoftInput(field, 0) }
    }

    private fun showResults(rows: LinearLayout, query: String, matches: List<LabCatalog.Entry>) {
        rows.removeAllViews()
        rows.addView(title(when {
            query.isEmpty() -> "Enter an app name"
            matches.isEmpty() -> "No matching apps"
            matches.size == 1 -> "1 result"
            else -> "${matches.size} results"
        }))
        for (entry in matches) {
            val version = catalog.version(entry)
            val note = when {
                version == null -> "Available"
                version < entry.latest -> "Update available"
                else -> "Installed"
            }
            rows.addView(views.tile(entry.title, entry.publisher, art = appMark(entry), note = note) {
                record("catalog opened ${entry.id}")
                showDetails(entry, "Back to results") { showSearch(previousQuery = query) }
            })
        }
    }

    private fun showDetails(entry: LabCatalog.Entry, backLabel: String, back: () -> Unit) {
        content.removeAllViews()
        val version = catalog.version(entry)
        content.addView(views.card().apply {
            addView(appMark(entry), LinearLayout.LayoutParams(views.dp(64), views.dp(64)))
            addView(title(entry.title))
            addView(views.label(entry.publisher))
            addView(views.label(if (version == null) "Available version: ${entry.latest}"
                else "Installed version: $version · Available version: ${entry.latest}", 14f))
        })
        if (version == null) {
            content.addView(button("Install") {
                if (catalog.install(entry)) record("catalog installed ${entry.id}")
                showDetails(entry, backLabel, back)
            })
        } else {
            if (version < entry.latest) {
                content.addView(button("Update") {
                    if (catalog.update(entry)) record("catalog updated ${entry.id} version=${entry.latest}")
                    showDetails(entry, backLabel, back)
                })
            } else {
                content.addView(button("Installed") {}.apply { isEnabled = false })
            }
            content.addView(button("Uninstall") {
                AlertDialog.Builder(activity).setTitle("Uninstall ${entry.title}?")
                    .setMessage(entry.publisher)
                    .setPositiveButton("Uninstall") { _, _ ->
                        if (catalog.uninstall(entry)) record("catalog uninstalled ${entry.id}")
                        showDetails(entry, backLabel, back)
                    }.setNegativeButton("Cancel", null).show()
            })
        }
        content.addView(button(backLabel, back))
    }

    private fun column() = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }

    private fun title(label: String) = views.label(label, 20f).apply {
        typeface = LabVisuals.heading
    }

    private fun appMark(entry: LabCatalog.Entry): android.view.View {
        val palette = when (entry.publisher) {
            "North Studio" -> LabSkin.MAIL
            "South Studio" -> LabSkin.CHAT
            "Paper Atlas" -> LabSkin.SHOP
            else -> LabSkin.STORE
        }
        val icon = if (entry.id.startsWith("orbit-") || entry.id == "memo") LabIcon.DOCUMENT else LabIcon.GRID
        return LabVisuals.icon(activity, icon, palette.accent, palette.tint)
    }

    private fun button(label: String, action: () -> Unit) = views.button(label, action)
}
