package app.patches.nzbtarsier

import app.morphe.patcher.patch.resourcePatch
import org.w3c.dom.Element

/**
 * Adds the NZBKing credentials category to the app's main preferences screen
 * (`res/xml/preferences.xml`), right below "Suchmaschinen" (search engines),
 * so users can enter the username/password the NZBKing auth extension reads
 * from the default SharedPreferences (`nzbking_username` / `nzbking_password`).
 */
internal val nzbKingSettingsResourcePatch = resourcePatch {
    execute {
        document("res/xml/preferences.xml").use { doc ->
            val root = doc.documentElement

            fun pref(key: String, titleRef: String, icon: String, summary: String, password: Boolean): Element {
                val el = doc.createElement("EditTextPreference")
                el.setAttribute("android:icon", icon)
                el.setAttribute("android:title", titleRef)
                el.setAttribute("android:key", key)
                el.setAttribute("android:summary", summary)
                if (password) el.setAttribute("android:inputType", "textPassword")
                el.setAttribute("app:useSimpleSummaryProvider", "true")
                el.setAttribute("app:dialogLayout", "@layout/pref_edit")
                return el
            }

            val category = doc.createElement("PreferenceCategory")
            category.setAttribute("android:title", "NZBKing")
            category.appendChild(
                pref(
                    key = "nzbking_username",
                    titleRef = "@string/pref_server_user",
                    icon = "@drawable/ic_username",
                    summary = "NZBKing account username",
                    password = false,
                )
            )
            category.appendChild(
                pref(
                    key = "nzbking_password",
                    titleRef = "@string/pref_server_password",
                    icon = "@drawable/ic_password",
                    summary = "NZBKing account password",
                    password = true,
                )
            )

            // Insert directly after the dynamically filled search-engines category.
            var anchor: Element? = null
            val categories = root.getElementsByTagName("PreferenceCategory")
            for (i in 0 until categories.length) {
                val el = categories.item(i) as? Element ?: continue
                if (el.getAttribute("android:key") == "key_finders") {
                    anchor = el
                    break
                }
            }
            if (anchor != null) {
                root.insertBefore(category, anchor.nextSibling)
            } else {
                root.appendChild(category)
            }
        }
    }
}
