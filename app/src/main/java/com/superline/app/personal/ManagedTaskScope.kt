package com.superline.app.personal

/**
 * What a phone task takes from the managed installation. [medical] is the medical layer as the run captured it;
 * [delegated] marks a task the managed chat started with delegate_task.
 *
 * The server's tools, its medical skills and its persona are written for the conversation: the chat records results
 * and books afterwards (its server follow-up), with its own catalogue. A delegated phone task only operates the phone,
 * so it gets none of them; that is about 10k tokens per step it no longer re-reads, and a persona that sent it to
 * hospital apps and mini programs. Other managed tasks (scheduled, from a channel, from the ordinary chat) keep them.
 */
internal data class ManagedTaskScope(val medical: Boolean, val delegated: Boolean) {
    val serverTools: Boolean get() = medical && !delegated
    val medicalSkills: Boolean get() = medical && !delegated
    val persona: Boolean get() = medical && !delegated

    /**
     * The step budget of the run. Upstream runs without one unless the user set a limit, and with no budget the guards
     * against circling and revisiting the same screens never stop a task (their last rung scales with the budget).
     * Measured delegated tasks wandered for 40 to 145 steps at about 10 s each. A limit the user set still wins.
     */
    fun stepBudget(userLimit: Int?): Int? = userLimit ?: DELEGATED_STEP_BUDGET.takeIf { delegated }

    companion object {
        /** Upstream AgentLoop's own default (DEFAULT_MAX_STEPS), and the budget its guard ladders assume. */
        const val DELEGATED_STEP_BUDGET = 60
    }
}
