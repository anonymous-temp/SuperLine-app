package com.superline.app.personal

import com.wangzan101.mika.core.run.record.RunEvent

/** What the patient is told about a phone task whose process died before it finished. */
internal data class InterruptedTaskReport(val status: String, val text: String)

// Moving around the screen is how a task gets somewhere, not something it got done.
private val navigation = setOf(
    "phone_tap", "phone_back", "phone_scroll", "phone_swipe", "phone_gesture", "phone_launch_app", "phone_open_link",
    "phone_press_key", "phone_type_text", "phone_clear_text", "phone_set_wheel", "phone_wait", "phone_find", "phone_dialog",
    "phone_app_after_task", "wait", "do_steps",
)

/**
 * FX6C: The run log written before the process died is the evidence. A step that changed something on the phone (the
 * timer it set, the alarm it saved) was done, and is said so; the rest was not carried on. Nothing is guessed: a log with
 * no such step reads as not done. A step is named by its tool's title; a tool with no title (its label is its own
 * name) is not listed in the sentence.
 */
internal fun interruptedTaskReport(events: List<RunEvent>, label: (String) -> String): InterruptedTaskReport {
    val done = events.filterIsInstance<RunEvent.Activity>()
        .filter { it.kind == "act" && !it.failed && it.label !in navigation }
        .mapNotNull { step -> label(step.label).trim().takeIf { it.isNotEmpty() && it != step.label } }
        .distinct()
    // superline: The assistant itself was doing it on the phone, so it says so in the first person.
    if (done.isEmpty()) return InterruptedTaskReport("failed", "我在手机上办的时候中途断了，这件事还没办成。再跟我说一次，我重新办。")
    return InterruptedTaskReport("partial",
        "我在手机上办的时候中途断了。断之前已经做好的：${done.take(4).joinToString("、")}。后面的没接着做，要的话再跟我说一次。")
}
