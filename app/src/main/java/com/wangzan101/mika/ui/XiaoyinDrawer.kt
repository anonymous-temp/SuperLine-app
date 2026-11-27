package com.wangzan101.mika.ui

import com.superline.core.personal.PersonalConversationRow
import com.wangzan101.mika.chat.ui.DrawerConversation
import com.wangzan101.mika.chat.ui.conversationTime

/** Drawer rows for the conversations with superline carry this prefix on their id, so the drawer's shared callbacks can tell them apart. */
internal const val XIAOYIN_ROW_PREFIX = "xy:"

internal fun xiaoyinConversationId(rowId: String): String? =
    rowId.takeIf { it.startsWith(XIAOYIN_ROW_PREFIX) }?.removePrefix(XIAOYIN_ROW_PREFIX)

/** What the drawer needs to list, open, rename and delete the patient's conversations with superline. */
class XiaoyinDrawer(
    val rows: List<PersonalConversationRow>,
    /** The conversation on screen; null while a task view is shown. */
    val current: String?,
    val onOpen: (String) -> Unit,
    val onRename: (String, String) -> Unit,
    val onDelete: (String) -> Unit,
    /** Ids of the conversations whose messages contain the search text. */
    val matching: (String) -> Set<String>,
)

/** The drawer's rows: all of them, or with a search text the ones that match it by title or by what was said. */
internal fun XiaoyinDrawer.drawerRows(query: String, now: Long): List<DrawerConversation> {
    val hits = if (query.isEmpty()) null else matching(query)
    return rows.filter { hits == null || it.title.contains(query, ignoreCase = true) || it.id in hits }.map { row ->
        DrawerConversation(
            id = XIAOYIN_ROW_PREFIX + row.id, title = row.title, subtitle = "", running = false,
            current = row.id == current, enabled = true,
            time = if (row.updatedAt != 0L) conversationTime(row.updatedAt, now) else "",
        )
    }
}
