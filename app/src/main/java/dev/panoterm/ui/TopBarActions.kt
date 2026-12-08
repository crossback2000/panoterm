package dev.panoterm.ui

import dev.panoterm.str
import dev.panoterm.R
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AttachFile
import androidx.compose.material.icons.rounded.Bolt
import androidx.compose.material.icons.rounded.ContentPaste
import androidx.compose.material.icons.rounded.EditNote
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.Image
import androidx.compose.material.icons.rounded.Keyboard
import androidx.compose.material.icons.rounded.PowerSettingsNew
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.SpaceDashboard
import androidx.compose.material.icons.rounded.SwapHoriz
import androidx.compose.ui.graphics.vector.ImageVector

/** An action of the terminal's top bar: shown as [icon] there, as [icon] + [label] in the ⋮ menu. */
data class TopAction(val id: String, val icon: ImageVector, val label: String)

/** Every action that can be placed in the top bar (order here = order in the editor). */
val ALL_TOP_ACTIONS: List<TopAction> get() = listOf(
    TopAction("search", Icons.Rounded.Search, str(R.string.top_search)),
    TopAction("compose", Icons.Rounded.EditNote, str(R.string.top_compose)),
    TopAction("palette", Icons.Rounded.Bolt, str(R.string.top_palette)),
    TopAction("image", Icons.Rounded.Image, str(R.string.top_image)),
    TopAction("attach", Icons.Rounded.AttachFile, str(R.string.top_attach)),
    TopAction("files", Icons.Rounded.FolderOpen, str(R.string.top_files)),
    TopAction("ports", Icons.Rounded.SwapHoriz, str(R.string.top_ports)),
    TopAction("paste", Icons.Rounded.ContentPaste, str(R.string.key_paste)),
    TopAction("tmux", Icons.Rounded.SpaceDashboard, str(R.string.top_tmux)),
    TopAction("keyboard", Icons.Rounded.Keyboard, str(R.string.top_keyboard)),
    TopAction("close", Icons.Rounded.PowerSettingsNew, str(R.string.top_close)),
)

val DEFAULT_TOP_IDS = listOf("files", "compose", "palette")

fun topActionsFor(ids: List<String>): List<TopAction> {
    val byId = ALL_TOP_ACTIONS.associateBy { it.id }
    // Ids of actions that no longer exist are dropped; nothing left means the defaults.
    return ids.distinct().mapNotNull { byId[it] }.ifEmpty { DEFAULT_TOP_IDS.mapNotNull { byId[it] } }
}
