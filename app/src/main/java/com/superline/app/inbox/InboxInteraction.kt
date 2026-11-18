package com.superline.app.inbox

import com.wangzan101.mika.core.agent.TaskState
import com.wangzan101.mika.task.TaskRun
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch

@OptIn(ExperimentalCoroutinesApi::class)
internal class InboxInteraction(
    scope: CoroutineScope, runs: Flow<List<TaskRun>>, nativeConfirmation: Flow<Boolean>, defer: (Boolean) -> Unit,
) {
    private val drafting = MutableStateFlow(false)

    init {
        val confirming = runs.flatMapLatest { active ->
            if (active.isEmpty()) flowOf(false)
            else combine(active.map { it.state }) { states -> states.any { it is TaskState.WaitingConfirmation } }
        }
        scope.launch {
            combine(drafting, confirming, nativeConfirmation) { draft, task, native -> draft || task || native }
                .distinctUntilChanged().collect(defer)
        }
    }

    fun setDraft(active: Boolean) { drafting.value = active }
}
