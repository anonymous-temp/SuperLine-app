package com.superline.app.progress

/**
 * Plain words for what a run did, used by the patient build only. Error codes, tool declarations and tool argument
 * values are closed vocabularies of this app, so they are looked up by exact match; nothing here reads what a person
 * wrote. A code without a row says [FAILED]: never the code itself, an English message or a blank.
 */
internal object ManagedStepWords {
    const val FAILED = "这一步没成功"

    fun reason(code: String?): String? = code?.let { REASONS[it] }

    /** What a failed step says, in the chat's step list and on the run page. */
    fun failureLine(code: String?): String = reason(code)?.let { "没成功：$it" } ?: FAILED

    /** The patient wording of a tool's declared label, or null to keep the label. */
    fun toolLabel(declared: String): String? = TOOL_WORDS[declared]

    /** A tool that declares no label, by its exact name: its plain words, or [SOME_STEP]; never the name itself. */
    fun unlabelledTool(tool: String): String = UNLABELLED_TOOLS[tool] ?: SOME_STEP

    const val SOME_STEP = "处理一下"

    private val UNLABELLED_TOOLS = mapOf(
        "phone_find_visually" to "在屏幕上找",
        "phone_describe" to "看屏幕",
        "web_find_visually" to "在网页上找",
        "web_describe" to "看网页",
    )

    /**
     * The one argument worth showing beside a step. Element numbers, key codes and internal names are dropped:
     * null means the step shows its tool label alone.
     */
    fun detail(key: String, value: String): String? = when (key) {
        "direction" -> DIRECTIONS[value]
        "key" -> KEYS[value.removePrefix("KEYCODE_").uppercase()]
        "ref", "package", "reason" -> null
        else -> value
    }

    /** What an activity acted on: a web address reads as its site; package names and file paths are not shown. */
    fun target(value: String?): String? {
        val text = value?.trim().orEmpty()
        return when {
            text.isEmpty() -> null
            text.startsWith("http://") || text.startsWith("https://") ->
                runCatching { java.net.URI(text).host }.getOrNull()?.removePrefix("www.")
            text.startsWith("@") || text.startsWith("/") || '/' in text -> null
            text.all { it.code < 128 } && '.' in text && ' ' !in text -> null
            else -> text
        }
    }

    /** The tag of a step the guard flagged; [what] is the already localised kind of loop, if the record names one. */
    fun guard(stopped: Boolean, what: String?): String = when {
        stopped -> what?.let { "停下了：$it" } ?: "试了几次没进展，先停下了"
        else -> what ?: "换个办法试试"
    }

    private val DIRECTIONS = mapOf("up" to "向上", "down" to "向下", "left" to "向左", "right" to "向右")

    private val KEYS = mapOf(
        "ENTER" to "确定", "66" to "确定", "NUMPAD_ENTER" to "确定", "DPAD_CENTER" to "确定",
        "BACK" to "返回", "4" to "返回",
        "DEL" to "删除", "67" to "删除", "FORWARD_DEL" to "删除",
        "SEARCH" to "搜索", "HOME" to "回到桌面", "SPACE" to "空格",
    )

    private val TOOL_WORDS = mapOf(
        "系统命令" to "在后台处理",
        "root 命令" to "在后台处理",
        "运行自带脚本" to "在后台处理",
        "查看后台命令" to "在后台处理",
        "读后台命令输出" to "在后台处理",
        "停止后台命令" to "在后台处理",
        "读取界面元素" to "看屏幕",
        "查找界面控件" to "在屏幕上找",
        "等待界面条件" to "等页面变化",
        "等待界面事件" to "等页面变化",
        "提取界面数据" to "记下页面内容",
        "多点手势" to "手势操作",
    )

    private fun say(sentence: String, vararg codes: String) = codes.map { it to sentence }

    private fun families(sentence: String, vararg prefixes: String) = prefixes.flatMap { prefix ->
        listOf(
            "failed", "auth_failed", "bad_response", "bad_audio", "bad_media", "key_invalid", "model_missing",
            "model_unavailable", "quota_exceeded", "server_error", "unavailable", "unsupported", "refused",
            "request_rejected", "generation_failed", "submit_unconfirmed",
        ).map { "${prefix}_$it" to sentence }
    }

    private val REASONS: Map<String, String> = buildList {
        // Finding things on the screen
        addAll(say("页面变了，要重新看一下", "ref_expired", "no_snapshot", "tab_changed"))
        addAll(say("页面上没找到要点的地方", "element_not_found", "target_unresolved", "target_required", "dialog_not_found",
            "capture_not_found", "button_not_found", "target_not_found"))
        addAll(say("页面上有好几处很像，分不清是哪个", "element_ambiguous", "ambiguous_target", "match_not_unique", "ambiguous_button"))
        addAll(say("等的页面一直没出现", "condition_unmet"))
        addAll(say("没能从页面上找到内容", "query_failed", "read_failed", "script_error"))
        // Apps and pages
        addAll(say("还没打开要用的 App", "no_app_open", "no_app"))
        addAll(say("这个 App 已经退出了，要重新打开", "app_left_display", "app_closed"))
        addAll(say("这个 App 跑到你的屏幕上了", "app_on_user_screen"))
        addAll(say("手机上没找到这个 App", "app_not_found"))
        addAll(say("你正在用这个 App，先不打扰你", "app_in_use_by_user"))
        addAll(say("要用的 App 没在前面", "app_not_in_front"))
        addAll(say("App 没能打开", "launch_failed"))
        addAll(say("页面开到别的地方去了", "opened_elsewhere"))
        addAll(say("这个页面不能这样打开", "own_page_not_allowed", "wrong_surface"))
        addAll(say("链接打不开", "link_unresolved", "invalid_link", "invalid_url"))
        addAll(say("这个链接要跳到别的 App", "external_app_link"))
        addAll(say("网页没打开", "navigation_failed", "page_not_loaded", "tab_not_found", "tab_crashed"))
        addAll(say("这个 App 不让自动操作", "app_blocked", "app_access_protected"))
        addAll(say("没法确认现在是哪个 App", "app_access_unverified", "app_access_unavailable"))
        // Acting
        addAll(say("手机没能完成这个动作", "action_failed", "operation_failed"))
        addAll(say("刚才的操作没有生效", "action_not_applied"))
        addAll(say("这一下没有点上", "input_not_delivered"))
        addAll(say("返回没有成功", "back_failed"))
        addAll(say("滑不动了，可能已经到底", "scroll_not_possible"))
        addAll(say("字没有输进去", "input_not_sent", "paste_unavailable"))
        addAll(say("没法确认字有没有输进去", "key_input_unconfirmed", "input_uncertain"))
        addAll(say("等太久了，没有反应", "action_timeout", "timeout", "timed_out", "ai_timeout", "video_timeout"))
        addAll(say("这台手机不支持这样操作", "actions_unavailable", "unsupported", "not_supported", "double_click_unsupported",
            "root_unavailable", "root_no_answer"))
        addAll(say("看不到屏幕", "screen_unavailable", "screenshot_unavailable", "display_capture_unavailable",
            "screen_not_found", "screenshot_not_found", "screenshot_save_unavailable"))
        addAll(say("手机操作暂时连不上", "connect_failed", "shell_required", "phone_unavailable", "phone_failed",
            "helper_unavailable", "helper_error"))
        addAll(say("锁屏期间页面变了", "screen_changed_during_lock"))
        addAll(say("这一页内容受保护，看不到", "protected_content", "sms_login_private"))
        addAll(say("这一步的做法不对，要换个办法", "invalid_arguments", "invalid_direction", "invalid_gesture", "invalid_region",
            "invalid_selector", "invalid", "bad_params", "bad_request", "bad_value", "missing_value", "missing_key",
            "missing_host", "invalid_host", "invalid_path", "invalid_query", "invalid_task_progress", "since_invalid",
            "unknown_tool", "unknown_command", "unknown_method", "unknown_phone_command", "unknown_call", "not_a_read",
            "use_phone_tool", "unsupported_tool"))
        addAll(say("一次只能做一个操作", "parallel_tool_call_skipped"))
        // Stopping, asking and handing over
        addAll(say("要先经过你同意", "confirmation_required"))
        addAll(say("和你同意的内容对不上", "confirmation_mismatch"))
        addAll(say("你没有同意这一步", "confirmation_declined", "declined"))
        addAll(say("还有一个确认在等你", "confirmation_open"))
        addAll(say("现在没法请你确认", "approval_unavailable"))
        addAll(say("要先做完你同意的那一步", "approved_step_first"))
        addAll(say("付款要你自己来", "payment_requires_takeover"))
        addAll(say("这一步要你自己来", "needs_user", "needs_gesture"))
        addAll(say("这一步已经交给你了", "handed_over"))
        addAll(say("一直没有等到你的回答", "no_answer"))
        addAll(say("反复试没有进展，先停下了", "guard_stopped", "guard_warning"))
        addAll(say("前面的步骤停下了，这一步没做", "batch_stopped", "phone_run_stopped"))
        addAll(say("已经停下了", "cancelled", "paused"))
        addAll(say("还没法确认事情办成了", "finish_missing_evidence"))
        addAll(say("核对下来没办成", "verification_failed"))
        // Limits and the network
        addAll(say("这类操作的次数到上限了", "budget_exceeded", "mcp_cost_limit", "task_image_limit_reached",
            "task_video_limit_reached", "too_many_jobs", "sandbox_budget_exhausted", "terminal_limit"))
        addAll(say("正在忙，稍后再试", "busy", "device_busy", "sandbox_busy", "page_in_use"))
        addAll(say("请求太频繁，稍后再试", "rate_limited", "image_rate_limited", "audio_rate_limited", "video_rate_limited",
            "transcribe_rate_limited"))
        addAll(say("网络没连上", "request_failed", "download_failed", "image_network_failed", "audio_network_failed",
            "video_network_failed", "transcribe_network_failed", "mcp_package_network"))
        addAll(say("联网服务没连上", "session_closed", "mcp_package_unavailable", "mcp_package_unsupported",
            "mcp_package_install_failed", "mcp_package_consent", "mcp_tool_assembly_failed"))
        addAll(say("内容太大了，处理不了", "file_too_large", "too_large", "folder_too_large", "mcp_result_too_large", "too_long",
            "result_too_long", "image_too_large", "audio_too_large", "video_too_large", "transcribe_too_large"))
        // Phone functions
        addAll(say("还没有打开需要的权限", "calendar_permission_required", "permission_missing", "device_access_denied",
            "folder_access_denied", "root_denied"))
        addAll(say("手机里没有可以写入的日历", "calendar_unavailable", "no_writable_calendar"))
        addAll(say("没法确认日历写进去了没有", "calendar_write_unconfirmed"))
        addAll(say("指定日期的闹钟要在时钟里设", "dated_alarm_requires_clock_ui"))
        addAll(say("没读到手机里的数据", "phone_data_failed"))
        addAll(say("手机开着勿扰，音量调不了", "volume_dnd"))
        addAll(say("这台手机的音量调不了", "volume_fixed"))
        addAll(say("音量超出了可调范围", "volume_out_of_range"))
        addAll(say("音量没调成", "volume_restricted", "volume_unavailable"))
        addAll(say("读不到通知", "notices_unavailable"))
        addAll(say("没能分享过去", "cannot_share", "share_failed", "share_unavailable", "share_limit"))
        addAll(say("没能把 App 放回你的屏幕", "nothing_to_present", "present_failed", "no_user_app"))
        addAll(say("微信发不过去", "wechat_owner_unavailable"))
        addAll(say("电话操作没成功", "invalid_digits", "execution_uncertain", "stale_response"))
        addAll(say("暂时用不了", "unavailable"))
        // Files and background work
        addAll(say("没找到要的内容", "file_not_found", "not_found", "not_a_file", "not_a_directory", "turn_not_found",
            "step_not_found", "job_not_found"))
        addAll(say("内容中途被改过了", "file_changed", "changed_since_read", "folder_name_changed"))
        addAll(say("手机存储空间不够", "storage_low"))
        addAll(say("文件没处理成", "device_file_io", "folder_io", "folder_write_failed", "copy_failed", "record_error",
            "ambiguous_file", "invalid_folder", "invalid_folder_path", "path_outside_workspace", "provider_loading",
            "virtual_document", "not_text", "match_count_mismatch", "save_path_required", "files_not_ready",
            "files_unsupported"))
        addAll(say("后台处理没成功", "sandbox_unavailable", "sandbox_unsupported", "sandbox_shell_unsupported",
            "sandbox_stdio_unsupported", "sandbox_network_isolation_unavailable", "background_unsupported",
            "background_read_unavailable", "terminal_failed", "script_unavailable", "script_failed", "bad_output",
            "bad_token"))
        // Memory, saved ways of doing things and mini apps
        addAll(say("记忆已经存满了", "memory_full", "profile_full"))
        addAll(say("记忆暂时用不了", "memory_unavailable"))
        addAll(say("已经记过了", "duplicate", "exists"))
        addAll(say("这句话没能记下来", "invalid_sentence"))
        addAll(say("这不是你说过的话，没有记", "quote_not_from_user", "content_not_from_user", "source_not_from_user"))
        addAll(say("你没有要求这样做，所以没动", "inference_not_requested", "edit_not_requested"))
        addAll(say("内容涉及隐私，没有保存", "sensitive"))
        addAll(say("没能保存下来", "save_failed", "builtin_name", "draft_pending", "imported_skill", "no_skills",
            "unsupported_source", "personal_skill_invalid"))
        addAll(say("小应用没处理成", "miniapp_bad_package", "miniapp_conflict", "miniapp_invalid", "miniapp_needs_confirm",
            "miniapp_no_file", "miniapp_out_of_scope", "miniapp_probe_failed", "bad_manifest", "no_action", "no_row",
            "no_batch", "not_write", "not_query", "not_declared", "nothing_to_undo", "already_undone", "ask_from_mika",
            "no_sandbox", "script_bad_output", "script_undeclared_write", "sql_error", "ai_bad_output"))
        // Pictures, sound and video
        addAll(families("图片没处理成", "image"))
        addAll(families("声音没处理成", "audio"))
        addAll(families("视频没处理成", "video"))
        addAll(families("录音没转成文字", "transcribe"))
        addAll(say("内容没有通过审核", "image_content_filtered", "audio_content_filtered", "video_content_filtered"))
        addAll(say("暂时看不了图片", "vision_unavailable", "vision_failed"))
    }.toMap()
}
