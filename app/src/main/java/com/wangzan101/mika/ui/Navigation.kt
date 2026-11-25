package com.wangzan101.mika.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue

/** App 里的页面。对话是根页面,其余都从它(或从设置)进去,返回时回到进来的那一页。 */
enum class Route { Chat, Personal, Settings, Memory, Plans, Browser, Files, Run, Source, PhoneSetup, Models, Usage, SpeechModel, Welcome, ModelSetup, About, License, Screens, Teach, Calls, Report, Playback }

/**
 * 页面栈:最底下永远是对话页。[push] 进一页,[back] 回上一页(已在对话页时返回 false,交给系统退出)。
 * 返回键和页面上的返回按钮走同一个 [back],所以两者总是一致。
 */
@Stable
class NavStack(initial: List<Route> = emptyList(), fromDrawer: Boolean = false, root: Route = Route.Chat) {
    /** The page at the bottom of the stack: the assistant's chat, or Mika's with the layer off. */
    var root: Route = root
        private set

    var stack: List<Route> by mutableStateOf(normalize(initial))
        private set

    /** The layer was switched: the stack's bottom page follows; the pages above it stay. */
    fun rootIs(route: Route) {
        if (root == route) return
        val above = stack.filter { it != root && it != route }
        root = route
        stack = normalize(above)
    }

    /** 这一串页面是从侧栏进去的:退回对话页时要回到打开的侧栏。 */
    private var fromDrawer = fromDrawer && stack.size > 1

    /** 刚从侧栏进去的页面退回到了对话页,侧栏该重新打开;打开后调 [drawerReopened]。 */
    var reopenDrawer: Boolean by mutableStateOf(false)
        private set

    /** 每次外部跳转或系统分享回到对话页时递增,让已展开的侧栏一并收起。 */
    var resetSerial: Int by mutableStateOf(0)
        private set

    val current: Route get() = stack.last()
    val canGoBack: Boolean get() = stack.size > 1

    /** 进一页;已经在这一页时不重复压栈。 */
    fun push(route: Route) {
        if (route == root) return reset()
        if (current != route) stack = stack + route
    }

    /** 从侧栏进一页:之后一路退回对话页时,侧栏是打开的。 */
    fun pushFromDrawer(route: Route) {
        fromDrawer = true
        push(route)
    }

    fun back(): Boolean {
        if (!canGoBack) return false
        stack = stack.dropLast(1)
        if (!canGoBack && fromDrawer) {
            fromDrawer = false
            reopenDrawer = true
        }
        return true
    }

    fun drawerReopened() {
        reopenDrawer = false
    }

    /** 只留对话页和 [route] 两层(首次上手的每一步用)。 */
    fun show(route: Route) {
        fromDrawer = false
        stack = normalize(listOf(route))
    }

    // Super-Line: All conversations, including ordinary chats and native reminders, can open from a link.
    internal fun openConversationEntry(id: String, open: (String) -> Unit) {
        if (id == "personal-main") show(Route.Personal)
        else {
            open(id)
            show(Route.Chat)
        }
    }

    /** 回到对话页(打开某个对话时)。 */
    fun reset() {
        fromDrawer = false
        reopenDrawer = false
        stack = listOf(root)
        resetSerial++
    }

    private fun normalize(list: List<Route>): List<Route> = listOf(root) + list.filter { it != root }

    companion object {
        private const val DRAWER_MARK = "fromDrawer"
        private const val PERSONAL_ROOT = "personalRoot"

        val Saver: Saver<NavStack, ArrayList<String>> = Saver(
            save = { nav ->
                ArrayList(nav.stack.map(Route::name) + listOfNotNull(
                    DRAWER_MARK.takeIf { nav.fromDrawer }, PERSONAL_ROOT.takeIf { nav.root == Route.Personal },
                ))
            },
            restore = { names ->
                NavStack(names.mapNotNull { n -> Route.entries.firstOrNull { it.name == n } },
                    fromDrawer = DRAWER_MARK in names, root = if (PERSONAL_ROOT in names) Route.Personal else Route.Chat)
            },
        )
    }
}

@Composable
fun rememberNavStack(first: Route = Route.Chat, root: Route = Route.Chat): NavStack =
    rememberSaveable(saver = NavStack.Saver) { NavStack(listOf(first), root = root) }
