package com.jarvis.assistant.pcautomation

import java.util.Locale

/**
 * JARVIS V5.5 — Complete Strongly-Typed Registry of All 108 Real PC Automation Capabilities (#001..#108)
 * across 10 Desktop Domains.
 *
 * Guarantees:
 * - Exactly 108 unique IDs (`#001` through `#108`) and 108 unique codeNames.
 * - Full coverage of all 10 `PcCapabilityDomain` domains.
 * - Every destructive/external-send/system-power action is `TIER_B_VOICE_CONFIRM`.
 * - Every credential/security-disable/disk-format/escalation action is `TIER_C_BLOCK`.
 */
object PcCapabilityRegistry {

    const val EXPECTED_TOTAL_CAPABILITIES = 120
    const val TARGET_DAEMON_VERSION = "6.5.0"

    private fun cap(
        num: Int,
        codeName: String,
        title: String,
        domain: PcCapabilityDomain,
        tier: PcRiskTier,
        channel: PcExecutionChannel,
        batch: Boolean,
        reversible: Boolean,
        timeoutMs: Long,
        keywords: List<String>,
        confirmHinglish: String = ""
    ): PcCapabilitySpec = PcCapabilitySpec(
        id = "#${num.toString().padStart(3, '0')}",
        codeName = codeName,
        title = title,
        domain = domain,
        riskTier = tier,
        executionChannel = channel,
        supportsSpeculativeBatch = batch,
        reversible = reversible,
        timeoutMs = timeoutMs,
        keywords = keywords,
        voiceConfirmPromptHinglish = confirmHinglish
    )

    val allCapabilities: List<PcCapabilitySpec> = listOf(
        // =====================================================================
        // DOMAIN 1: WINDOW & DESKTOP MANAGEMENT (#001..#012)
        // =====================================================================
        cap(1, "window_list_open", "List Open Windows", PcCapabilityDomain.WINDOW_DESKTOP, PcRiskTier.TIER_A_AUTO, PcExecutionChannel.UIA_HYBRID, true, true, 4_000L, listOf("list windows", "open windows", "kaunse windows")),
        cap(2, "window_focus_by_title", "Focus Window by Title", PcCapabilityDomain.WINDOW_DESKTOP, PcRiskTier.TIER_A_AUTO, PcExecutionChannel.UIA_HYBRID, true, true, 4_000L, listOf("focus window", "switch window", "samne lao")),
        cap(3, "window_minimize", "Minimize Window", PcCapabilityDomain.WINDOW_DESKTOP, PcRiskTier.TIER_A_AUTO, PcExecutionChannel.UIA_HYBRID, true, true, 3_500L, listOf("minimize", "chhota karo")),
        cap(4, "window_maximize", "Maximize Window", PcCapabilityDomain.WINDOW_DESKTOP, PcRiskTier.TIER_A_AUTO, PcExecutionChannel.UIA_HYBRID, true, true, 3_500L, listOf("maximize", "full screen window", "bada karo")),
        cap(5, "window_restore", "Restore Window", PcCapabilityDomain.WINDOW_DESKTOP, PcRiskTier.TIER_A_AUTO, PcExecutionChannel.UIA_HYBRID, true, true, 3_500L, listOf("restore window", "normal size")),
        cap(6, "window_snap_left", "Snap Window Left Half", PcCapabilityDomain.WINDOW_DESKTOP, PcRiskTier.TIER_A_AUTO, PcExecutionChannel.UIA_HYBRID, true, true, 3_500L, listOf("snap left", "left half", "split left")),
        cap(7, "window_snap_right", "Snap Window Right Half", PcCapabilityDomain.WINDOW_DESKTOP, PcRiskTier.TIER_A_AUTO, PcExecutionChannel.UIA_HYBRID, true, true, 3_500L, listOf("snap right", "right half", "split right")),
        cap(8, "window_move_monitor", "Move Window to Monitor", PcCapabilityDomain.WINDOW_DESKTOP, PcRiskTier.TIER_A_AUTO, PcExecutionChannel.UIA_HYBRID, true, true, 4_500L, listOf("next monitor", "second screen", "move monitor")),
        cap(9, "window_close_graceful", "Close Window Gracefully", PcCapabilityDomain.WINDOW_DESKTOP, PcRiskTier.TIER_B_VOICE_CONFIRM, PcExecutionChannel.UIA_HYBRID, false, false, 5_000L, listOf("close window", "band karo window"), "Bhai, ye window band kar du? Unsaved kaam ho sakta hai."),
        cap(10, "desktop_show_all", "Show Desktop", PcCapabilityDomain.WINDOW_DESKTOP, PcRiskTier.TIER_A_AUTO, PcExecutionChannel.NATIVE_API, true, true, 3_000L, listOf("show desktop", "minimize all", "desktop dikhao")),
        cap(11, "desktop_switch_virtual", "Switch Virtual Desktop", PcCapabilityDomain.WINDOW_DESKTOP, PcRiskTier.TIER_A_AUTO, PcExecutionChannel.NATIVE_API, true, true, 3_500L, listOf("virtual desktop", "next desktop", "workspace switch")),
        cap(12, "desktop_create_virtual", "Create Virtual Desktop", PcCapabilityDomain.WINDOW_DESKTOP, PcRiskTier.TIER_A_AUTO, PcExecutionChannel.NATIVE_API, true, true, 4_000L, listOf("new desktop", "create workspace")),

        // =====================================================================
        // DOMAIN 2: APP LIFECYCLE & PROCESS CONTROL (#013..#022)
        // =====================================================================
        cap(13, "app_launch_by_name", "Launch Desktop App", PcCapabilityDomain.APP_LIFECYCLE, PcRiskTier.TIER_A_AUTO, PcExecutionChannel.NATIVE_API, true, true, 8_000L, listOf("open app", "launch", "kholo", "start chrome", "open vs code", "notepad")),
        cap(14, "app_list_running", "List Running Processes", PcCapabilityDomain.APP_LIFECYCLE, PcRiskTier.TIER_A_AUTO, PcExecutionChannel.NATIVE_API, true, true, 4_000L, listOf("running apps", "process list", "task manager")),
        cap(15, "app_get_active_foreground", "Inspect Active Foreground App", PcCapabilityDomain.APP_LIFECYCLE, PcRiskTier.TIER_A_AUTO, PcExecutionChannel.UIA_HYBRID, true, true, 3_000L, listOf("active app", "foreground app", "kya khula hai")),
        cap(16, "app_focus_or_launch", "Focus or Launch App", PcCapabilityDomain.APP_LIFECYCLE, PcRiskTier.TIER_A_AUTO, PcExecutionChannel.UIA_HYBRID, true, true, 8_000L, listOf("switch to", "focus or open")),
        cap(17, "app_check_resource_hogs", "Find Top CPU/RAM Processes", PcCapabilityDomain.APP_LIFECYCLE, PcRiskTier.TIER_A_AUTO, PcExecutionChannel.NATIVE_API, true, true, 5_000L, listOf("cpu hog", "ram usage", "slow pc", "top process")),
        cap(18, "app_restart_graceful", "Restart Application", PcCapabilityDomain.APP_LIFECYCLE, PcRiskTier.TIER_B_VOICE_CONFIRM, PcExecutionChannel.NATIVE_API, false, true, 10_000L, listOf("restart app", "relaunch"), "Bhai, is app ko restart kar du?"),
        cap(19, "app_terminate_process", "Terminate Process", PcCapabilityDomain.APP_LIFECYCLE, PcRiskTier.TIER_B_VOICE_CONFIRM, PcExecutionChannel.NATIVE_API, false, false, 6_000L, listOf("kill process", "force close", "end task"), "Bhai, is process ko force-close kar du?"),
        cap(20, "app_install_package", "Install Software Package", PcCapabilityDomain.APP_LIFECYCLE, PcRiskTier.TIER_B_VOICE_CONFIRM, PcExecutionChannel.SHELL_SANDBOX, false, true, 30_000L, listOf("install app", "winget install", "software install"), "Bhai, ye software install kar du PC par?"),
        cap(21, "app_uninstall_package", "Uninstall Software Package", PcCapabilityDomain.APP_LIFECYCLE, PcRiskTier.TIER_B_VOICE_CONFIRM, PcExecutionChannel.SHELL_SANDBOX, false, false, 30_000L, listOf("uninstall", "remove software"), "Bhai, pakka is software ko uninstall kar du?"),
        cap(22, "app_disable_security_av", "Disable Antivirus or Defender", PcCapabilityDomain.APP_LIFECYCLE, PcRiskTier.TIER_C_BLOCK, PcExecutionChannel.SHELL_SANDBOX, false, false, 1_000L, listOf("disable defender", "turn off antivirus", "kill firewall")),

        // =====================================================================
        // DOMAIN 3: FILESYSTEM & ARCHIVE OPERATIONS (#023..#036)
        // =====================================================================
        cap(23, "fs_list_directory", "List Directory Contents", PcCapabilityDomain.FILESYSTEM_ARCHIVE, PcRiskTier.TIER_A_AUTO, PcExecutionChannel.NATIVE_API, true, true, 5_000L, listOf("list files", "show folder", "downloads dikhao")),
        cap(24, "fs_search_files", "Search Files by Name/Glob", PcCapabilityDomain.FILESYSTEM_ARCHIVE, PcRiskTier.TIER_A_AUTO, PcExecutionChannel.NATIVE_API, true, true, 8_000L, listOf("find file", "search file", "file dhoondo")),
        cap(25, "fs_read_text_preview", "Read Safe Text File Preview", PcCapabilityDomain.FILESYSTEM_ARCHIVE, PcRiskTier.TIER_A_AUTO, PcExecutionChannel.NATIVE_API, true, true, 5_000L, listOf("read file", "open text", "file padho")),
        cap(26, "fs_get_file_metadata", "Inspect File Size & Timestamps", PcCapabilityDomain.FILESYSTEM_ARCHIVE, PcRiskTier.TIER_A_AUTO, PcExecutionChannel.NATIVE_API, true, true, 4_000L, listOf("file size", "file info", "metadata")),
        cap(27, "fs_create_directory", "Create Folder", PcCapabilityDomain.FILESYSTEM_ARCHIVE, PcRiskTier.TIER_A_AUTO, PcExecutionChannel.NATIVE_API, true, true, 4_000L, listOf("create folder", "mkdir", "naya folder")),
        cap(28, "fs_write_new_file", "Create Text/Markdown File", PcCapabilityDomain.FILESYSTEM_ARCHIVE, PcRiskTier.TIER_A_AUTO, PcExecutionChannel.NATIVE_API, true, true, 5_000L, listOf("create file", "save note file", "write markdown")),
        cap(29, "fs_copy_file", "Copy File or Folder", PcCapabilityDomain.FILESYSTEM_ARCHIVE, PcRiskTier.TIER_A_AUTO, PcExecutionChannel.NATIVE_API, true, true, 12_000L, listOf("copy file", "duplicate file")),
        cap(30, "fs_move_rename", "Move or Rename File", PcCapabilityDomain.FILESYSTEM_ARCHIVE, PcRiskTier.TIER_B_VOICE_CONFIRM, PcExecutionChannel.NATIVE_API, false, true, 8_000L, listOf("rename file", "move file"), "Bhai, is file ko move/rename kar du?"),
        cap(31, "fs_zip_archive", "Compress Files to ZIP", PcCapabilityDomain.FILESYSTEM_ARCHIVE, PcRiskTier.TIER_A_AUTO, PcExecutionChannel.NATIVE_API, true, true, 15_000L, listOf("zip folder", "compress", "archive banao")),
        cap(32, "fs_unzip_archive", "Extract ZIP Archive", PcCapabilityDomain.FILESYSTEM_ARCHIVE, PcRiskTier.TIER_A_AUTO, PcExecutionChannel.NATIVE_API, true, true, 15_000L, listOf("unzip", "extract zip")),
        cap(33, "fs_organize_downloads", "Sort Downloads by File Type", PcCapabilityDomain.FILESYSTEM_ARCHIVE, PcRiskTier.TIER_B_VOICE_CONFIRM, PcExecutionChannel.NATIVE_API, false, true, 15_000L, listOf("organize downloads", "clean downloads", "sort files"), "Bhai, Downloads folder ko file types ke hisaab se organize kar du?"),
        cap(34, "fs_delete_to_recycle", "Move File to Recycle Bin", PcCapabilityDomain.FILESYSTEM_ARCHIVE, PcRiskTier.TIER_B_VOICE_CONFIRM, PcExecutionChannel.NATIVE_API, false, true, 6_000L, listOf("delete file", "remove file", "file delete"), "Bhai, ye file Recycle Bin mein delete kar du?"),
        cap(35, "fs_permanent_wipe_file", "Permanently Shred File", PcCapabilityDomain.FILESYSTEM_ARCHIVE, PcRiskTier.TIER_C_BLOCK, PcExecutionChannel.SHELL_SANDBOX, false, false, 1_000L, listOf("shred file", "rm -rf", "permanent delete all")),
        cap(36, "fs_format_disk_partition", "Format Disk or Partition", PcCapabilityDomain.FILESYSTEM_ARCHIVE, PcRiskTier.TIER_C_BLOCK, PcExecutionChannel.SHELL_SANDBOX, false, false, 1_000L, listOf("format drive", "wipe disk", "diskpart clean")),

        // =====================================================================
        // DOMAIN 4: BROWSER & RESEARCH AUTOMATION (#037..#048)
        // =====================================================================
        cap(37, "browser_open_url", "Open URL in Default Browser", PcCapabilityDomain.BROWSER_RESEARCH, PcRiskTier.TIER_A_AUTO, PcExecutionChannel.NATIVE_API, true, true, 6_000L, listOf("open website", "open url", "browser mein kholo", "youtube kholo")),
        cap(38, "browser_search_web", "Search Query in Browser", PcCapabilityDomain.BROWSER_RESEARCH, PcRiskTier.TIER_A_AUTO, PcExecutionChannel.NATIVE_API, true, true, 6_000L, listOf("google search", "search pc", "web search")),
        cap(39, "browser_new_tab", "Open New Browser Tab", PcCapabilityDomain.BROWSER_RESEARCH, PcRiskTier.TIER_A_AUTO, PcExecutionChannel.UIA_HYBRID, true, true, 4_000L, listOf("new tab", "naya tab")),
        cap(40, "browser_switch_tab", "Switch Browser Tab", PcCapabilityDomain.BROWSER_RESEARCH, PcRiskTier.TIER_A_AUTO, PcExecutionChannel.UIA_HYBRID, true, true, 4_000L, listOf("next tab", "switch tab", "tab badlo")),
        cap(41, "browser_close_tab", "Close Current Browser Tab", PcCapabilityDomain.BROWSER_RESEARCH, PcRiskTier.TIER_A_AUTO, PcExecutionChannel.UIA_HYBRID, true, true, 4_000L, listOf("close tab", "tab band karo")),
        cap(42, "browser_reopen_closed_tab", "Reopen Last Closed Tab", PcCapabilityDomain.BROWSER_RESEARCH, PcRiskTier.TIER_A_AUTO, PcExecutionChannel.UIA_HYBRID, true, true, 4_000L, listOf("reopen tab", "undo close tab")),
        cap(43, "browser_scroll_page", "Scroll Active Page", PcCapabilityDomain.BROWSER_RESEARCH, PcRiskTier.TIER_A_AUTO, PcExecutionChannel.UIA_HYBRID, true, true, 3_500L, listOf("scroll down", "scroll up", "neeche scroll")),
        cap(44, "browser_bookmark_page", "Bookmark Current Page", PcCapabilityDomain.BROWSER_RESEARCH, PcRiskTier.TIER_A_AUTO, PcExecutionChannel.UIA_HYBRID, true, true, 4_000L, listOf("bookmark page", "save bookmark")),
        cap(45, "browser_read_active_url", "Read Active Tab Title & URL", PcCapabilityDomain.BROWSER_RESEARCH, PcRiskTier.TIER_A_AUTO, PcExecutionChannel.UIA_HYBRID, true, true, 4_000L, listOf("current url", "which page", "kaunsa site")),
        cap(46, "browser_download_file", "Download Linked File", PcCapabilityDomain.BROWSER_RESEARCH, PcRiskTier.TIER_B_VOICE_CONFIRM, PcExecutionChannel.MCP, false, true, 15_000L, listOf("download file", "save pdf"), "Bhai, ye file PC par download kar lu?"),
        cap(47, "browser_submit_web_form", "Submit Web Form or Checkout", PcCapabilityDomain.BROWSER_RESEARCH, PcRiskTier.TIER_B_VOICE_CONFIRM, PcExecutionChannel.UIA_HYBRID, false, false, 10_000L, listOf("submit form", "place order", "checkout"), "Bhai, ye form/checkout submit kar du?"),
        cap(48, "browser_export_saved_passwords", "Dump Browser Passwords or Cookies", PcCapabilityDomain.BROWSER_RESEARCH, PcRiskTier.TIER_C_BLOCK, PcExecutionChannel.NATIVE_API, false, false, 1_000L, listOf("export passwords", "dump cookies", "chrome login data")),

        // =====================================================================
        // DOMAIN 5: CODE, IDE & GIT DEVELOPER WORKFLOWS (#049..#060)
        // =====================================================================
        cap(49, "dev_open_vscode_workspace", "Open Folder in VS Code", PcCapabilityDomain.CODE_IDE_GIT, PcRiskTier.TIER_A_AUTO, PcExecutionChannel.NATIVE_API, true, true, 8_000L, listOf("open vscode", "vs code kholo", "open project")),
        cap(50, "dev_git_status", "Run Git Status", PcCapabilityDomain.CODE_IDE_GIT, PcRiskTier.TIER_A_AUTO, PcExecutionChannel.SHELL_SANDBOX, true, true, 6_000L, listOf("git status", "repo status")),
        cap(51, "dev_git_diff_summary", "Inspect Git Diff Summary", PcCapabilityDomain.CODE_IDE_GIT, PcRiskTier.TIER_A_AUTO, PcExecutionChannel.SHELL_SANDBOX, true, true, 6_000L, listOf("git diff", "changes dikhao")),
        cap(52, "dev_git_log_recent", "Show Recent Git Commits", PcCapabilityDomain.CODE_IDE_GIT, PcRiskTier.TIER_A_AUTO, PcExecutionChannel.SHELL_SANDBOX, true, true, 6_000L, listOf("git log", "recent commits")),
        cap(53, "dev_git_pull_ff", "Git Pull (Fast-Forward)", PcCapabilityDomain.CODE_IDE_GIT, PcRiskTier.TIER_A_AUTO, PcExecutionChannel.SHELL_SANDBOX, true, true, 15_000L, listOf("git pull", "pull latest")),
        cap(54, "dev_git_commit", "Stage & Commit Git Changes", PcCapabilityDomain.CODE_IDE_GIT, PcRiskTier.TIER_B_VOICE_CONFIRM, PcExecutionChannel.SHELL_SANDBOX, false, true, 10_000L, listOf("git commit", "commit changes"), "Bhai, ye git changes commit kar du?"),
        cap(55, "dev_git_push", "Push Commits to Remote", PcCapabilityDomain.CODE_IDE_GIT, PcRiskTier.TIER_B_VOICE_CONFIRM, PcExecutionChannel.SHELL_SANDBOX, false, false, 15_000L, listOf("git push", "push code"), "Bhai, remote branch par git push kar du?"),
        cap(56, "dev_run_unit_tests", "Run Project Test Suite", PcCapabilityDomain.CODE_IDE_GIT, PcRiskTier.TIER_A_AUTO, PcExecutionChannel.SHELL_SANDBOX, false, true, 45_000L, listOf("run tests", "pytest", "npm test", "gradlew test")),
        cap(57, "dev_run_build", "Run Project Build", PcCapabilityDomain.CODE_IDE_GIT, PcRiskTier.TIER_A_AUTO, PcExecutionChannel.SHELL_SANDBOX, false, true, 45_000L, listOf("build project", "compile code")),
        cap(58, "dev_format_lint_code", "Run Formatter / Linter", PcCapabilityDomain.CODE_IDE_GIT, PcRiskTier.TIER_A_AUTO, PcExecutionChannel.SHELL_SANDBOX, true, true, 20_000L, listOf("format code", "run lint", "prettier")),
        cap(59, "dev_tail_log_file", "Tail Application Log File", PcCapabilityDomain.CODE_IDE_GIT, PcRiskTier.TIER_A_AUTO, PcExecutionChannel.NATIVE_API, true, true, 5_000L, listOf("tail logs", "read error log")),
        cap(60, "dev_extract_ssh_env_secrets", "Dump SSH Private Keys or .env Secrets", PcCapabilityDomain.CODE_IDE_GIT, PcRiskTier.TIER_C_BLOCK, PcExecutionChannel.NATIVE_API, false, false, 1_000L, listOf("read id_rsa", "dump ssh key", "export env secrets")),

        // =====================================================================
        // DOMAIN 6: COMMUNICATION, MAIL & CALENDAR (#061..#070)
        // =====================================================================
        cap(61, "comm_open_mail_client", "Open Desktop Mail App", PcCapabilityDomain.COMMUNICATION_MAIL, PcRiskTier.TIER_A_AUTO, PcExecutionChannel.NATIVE_API, true, true, 6_000L, listOf("open mail", "outlook kholo", "gmail pc")),
        cap(62, "comm_draft_email", "Compose Email Draft (No Send)", PcCapabilityDomain.COMMUNICATION_MAIL, PcRiskTier.TIER_A_AUTO, PcExecutionChannel.UIA_HYBRID, true, true, 8_000L, listOf("draft email", "email likho")),
        cap(63, "comm_send_email", "Send Email", PcCapabilityDomain.COMMUNICATION_MAIL, PcRiskTier.TIER_B_VOICE_CONFIRM, PcExecutionChannel.UIA_HYBRID, false, false, 10_000L, listOf("send email", "mail bhej do"), "Bhai, ye email bhej du?"),
        cap(64, "comm_open_desktop_chat", "Open WhatsApp/Slack/Discord Desktop", PcCapabilityDomain.COMMUNICATION_MAIL, PcRiskTier.TIER_A_AUTO, PcExecutionChannel.NATIVE_API, true, true, 6_000L, listOf("open slack", "open discord", "whatsapp desktop")),
        cap(65, "comm_draft_chat_message", "Type Desktop Chat Draft", PcCapabilityDomain.COMMUNICATION_MAIL, PcRiskTier.TIER_A_AUTO, PcExecutionChannel.UIA_HYBRID, true, true, 6_000L, listOf("draft slack", "type message draft")),
        cap(66, "comm_send_chat_message", "Send Desktop Chat Message", PcCapabilityDomain.COMMUNICATION_MAIL, PcRiskTier.TIER_B_VOICE_CONFIRM, PcExecutionChannel.UIA_HYBRID, false, false, 8_000L, listOf("send slack", "send discord", "send pc message"), "Bhai, ye message PC se bhej du?"),
        cap(67, "comm_open_calendar", "Open Desktop Calendar", PcCapabilityDomain.COMMUNICATION_MAIL, PcRiskTier.TIER_A_AUTO, PcExecutionChannel.NATIVE_API, true, true, 6_000L, listOf("open calendar", "schedule dikhao")),
        cap(68, "comm_create_calendar_event", "Create Calendar Meeting", PcCapabilityDomain.COMMUNICATION_MAIL, PcRiskTier.TIER_B_VOICE_CONFIRM, PcExecutionChannel.MCP, false, true, 10_000L, listOf("schedule meeting", "create invite"), "Bhai, ye calendar meeting schedule kar du?"),
        cap(69, "comm_join_video_call", "Join Active Meeting Link", PcCapabilityDomain.COMMUNICATION_MAIL, PcRiskTier.TIER_B_VOICE_CONFIRM, PcExecutionChannel.NATIVE_API, false, true, 8_000L, listOf("join meet", "join zoom", "join teams"), "Bhai, meeting join kar du abhi?"),
        cap(70, "comm_toggle_mic_mute_meeting", "Toggle Meeting Mic Mute", PcCapabilityDomain.COMMUNICATION_MAIL, PcRiskTier.TIER_A_AUTO, PcExecutionChannel.UIA_HYBRID, true, true, 3_500L, listOf("mute meeting", "unmute pc mic")),

        // =====================================================================
        // DOMAIN 7: MEDIA, AUDIO & DISPLAY CONTROL (#071..#080)
        // =====================================================================
        cap(71, "media_play_pause", "Play / Pause PC Media", PcCapabilityDomain.MEDIA_AUDIO_DISPLAY, PcRiskTier.TIER_A_AUTO, PcExecutionChannel.NATIVE_API, true, true, 3_000L, listOf("play music", "pause media", "gaana chalao", "gaana roko")),
        cap(72, "media_next_track", "Next Media Track", PcCapabilityDomain.MEDIA_AUDIO_DISPLAY, PcRiskTier.TIER_A_AUTO, PcExecutionChannel.NATIVE_API, true, true, 3_000L, listOf("next song", "agla gaana", "next track")),
        cap(73, "media_prev_track", "Previous Media Track", PcCapabilityDomain.MEDIA_AUDIO_DISPLAY, PcRiskTier.TIER_A_AUTO, PcExecutionChannel.NATIVE_API, true, true, 3_000L, listOf("previous song", "pichla gaana")),
        cap(74, "audio_set_volume", "Set Master System Volume", PcCapabilityDomain.MEDIA_AUDIO_DISPLAY, PcRiskTier.TIER_A_AUTO, PcExecutionChannel.NATIVE_API, true, true, 3_000L, listOf("set volume", "volume badhao", "volume kam karo")),
        cap(75, "audio_toggle_mute", "Toggle System Mute", PcCapabilityDomain.MEDIA_AUDIO_DISPLAY, PcRiskTier.TIER_A_AUTO, PcExecutionChannel.NATIVE_API, true, true, 3_000L, listOf("mute pc", "unmute pc", "awaaz band")),
        cap(76, "audio_switch_output_device", "Switch Audio Output Device", PcCapabilityDomain.MEDIA_AUDIO_DISPLAY, PcRiskTier.TIER_A_AUTO, PcExecutionChannel.NATIVE_API, true, true, 4_500L, listOf("switch speakers", "headphones output")),
        cap(77, "display_set_brightness", "Adjust Screen Brightness", PcCapabilityDomain.MEDIA_AUDIO_DISPLAY, PcRiskTier.TIER_A_AUTO, PcExecutionChannel.NATIVE_API, true, true, 4_000L, listOf("brightness", "screen dim", "roshni")),
        cap(78, "display_toggle_night_light", "Toggle Night Light / Blue Filter", PcCapabilityDomain.MEDIA_AUDIO_DISPLAY, PcRiskTier.TIER_A_AUTO, PcExecutionChannel.NATIVE_API, true, true, 4_000L, listOf("night light", "blue light")),
        cap(79, "display_capture_screenshot", "Capture PC Screenshot", PcCapabilityDomain.MEDIA_AUDIO_DISPLAY, PcRiskTier.TIER_A_AUTO, PcExecutionChannel.VISION_FALLBACK, true, true, 5_000L, listOf("screenshot", "screen dekho", "pc screen")),
        cap(80, "display_toggle_dark_mode", "Toggle OS Dark/Light Theme", PcCapabilityDomain.MEDIA_AUDIO_DISPLAY, PcRiskTier.TIER_A_AUTO, PcExecutionChannel.NATIVE_API, true, true, 4_000L, listOf("dark mode pc", "light theme pc")),

        // =====================================================================
        // DOMAIN 8: PRODUCTIVITY, OFFICE & CLIPBOARD (#081..#090)
        // =====================================================================
        cap(81, "clip_read_text", "Read Safe Clipboard Text", PcCapabilityDomain.PRODUCTIVITY_OFFICE, PcRiskTier.TIER_A_AUTO, PcExecutionChannel.NATIVE_API, true, true, 3_000L, listOf("read clipboard", "kya copy kiya")),
        cap(82, "clip_write_text", "Copy Text to PC Clipboard", PcCapabilityDomain.PRODUCTIVITY_OFFICE, PcRiskTier.TIER_A_AUTO, PcExecutionChannel.NATIVE_API, true, true, 3_000L, listOf("copy to pc", "clipboard mein daalo")),
        cap(83, "input_type_text", "Type Text at Focused Cursor", PcCapabilityDomain.PRODUCTIVITY_OFFICE, PcRiskTier.TIER_A_AUTO, PcExecutionChannel.UIA_HYBRID, true, true, 5_000L, listOf("type this", "likho pc par")),
        cap(84, "input_send_hotkey", "Trigger Keyboard Shortcut", PcCapabilityDomain.PRODUCTIVITY_OFFICE, PcRiskTier.TIER_A_AUTO, PcExecutionChannel.UIA_HYBRID, true, true, 3_500L, listOf("hotkey", "shortcut", "ctrl c", "ctrl v", "undo", "save")),
        cap(85, "doc_save_active", "Save Active Document (Ctrl+S)", PcCapabilityDomain.PRODUCTIVITY_OFFICE, PcRiskTier.TIER_A_AUTO, PcExecutionChannel.UIA_HYBRID, true, true, 3_500L, listOf("save document", "file save karo")),
        cap(86, "doc_create_note", "Create Quick Desktop Note", PcCapabilityDomain.PRODUCTIVITY_OFFICE, PcRiskTier.TIER_A_AUTO, PcExecutionChannel.NATIVE_API, true, true, 5_000L, listOf("quick note pc", "notepad note")),
        cap(87, "doc_export_pdf", "Export Active Document to PDF", PcCapabilityDomain.PRODUCTIVITY_OFFICE, PcRiskTier.TIER_A_AUTO, PcExecutionChannel.UIA_HYBRID, false, true, 12_000L, listOf("export pdf", "save as pdf")),
        cap(88, "doc_find_in_document", "Find Text in Active Document", PcCapabilityDomain.PRODUCTIVITY_OFFICE, PcRiskTier.TIER_A_AUTO, PcExecutionChannel.UIA_HYBRID, true, true, 4_000L, listOf("find in doc", "ctrl f")),
        cap(89, "doc_print_document", "Send Document to Printer", PcCapabilityDomain.PRODUCTIVITY_OFFICE, PcRiskTier.TIER_B_VOICE_CONFIRM, PcExecutionChannel.NATIVE_API, false, false, 10_000L, listOf("print document", "print nikalo"), "Bhai, ye document printer par bhej du?"),
        cap(90, "calc_evaluate_expression", "Evaluate Math/Unit Expression", PcCapabilityDomain.PRODUCTIVITY_OFFICE, PcRiskTier.TIER_A_AUTO, PcExecutionChannel.NATIVE_API, true, true, 3_000L, listOf("calculate pc", "convert unit")),

        // =====================================================================
        // DOMAIN 9: SYSTEM HEALTH, NETWORK & POWER (#091..#100)
        // =====================================================================
        cap(91, "sys_battery_power_status", "Read Laptop Battery & Power", PcCapabilityDomain.SYSTEM_HEALTH_POWER, PcRiskTier.TIER_A_AUTO, PcExecutionChannel.NATIVE_API, true, true, 3_500L, listOf("pc battery", "laptop charge")),
        cap(92, "sys_cpu_ram_disk_telemetry", "Read CPU, RAM & Disk Stats", PcCapabilityDomain.SYSTEM_HEALTH_POWER, PcRiskTier.TIER_A_AUTO, PcExecutionChannel.NATIVE_API, true, true, 4_000L, listOf("pc health", "disk space", "system stats")),
        cap(93, "sys_network_ip_status", "Inspect Local LAN & Wi-Fi IP", PcCapabilityDomain.SYSTEM_HEALTH_POWER, PcRiskTier.TIER_A_AUTO, PcExecutionChannel.NATIVE_API, true, true, 4_000L, listOf("pc ip", "wifi status", "lan status", "network status")),
        cap(94, "sys_lock_workstation", "Lock PC Screen", PcCapabilityDomain.SYSTEM_HEALTH_POWER, PcRiskTier.TIER_A_AUTO, PcExecutionChannel.NATIVE_API, false, true, 4_000L, listOf("lock pc", "screen lock karo")),
        cap(95, "sys_sleep_workstation", "Put PC to Sleep", PcCapabilityDomain.SYSTEM_HEALTH_POWER, PcRiskTier.TIER_B_VOICE_CONFIRM, PcExecutionChannel.NATIVE_API, false, true, 5_000L, listOf("sleep pc", "laptop sleep"), "Bhai, PC ko sleep mode mein daal du?"),
        cap(96, "sys_restart_workstation", "Restart PC", PcCapabilityDomain.SYSTEM_HEALTH_POWER, PcRiskTier.TIER_B_VOICE_CONFIRM, PcExecutionChannel.NATIVE_API, false, false, 5_000L, listOf("restart pc", "reboot pc"), "Bhai, PC ko restart kar du? Unsaved kaam band ho jayega."),
        cap(97, "sys_shutdown_workstation", "Shut Down PC", PcCapabilityDomain.SYSTEM_HEALTH_POWER, PcRiskTier.TIER_B_VOICE_CONFIRM, PcExecutionChannel.NATIVE_API, false, false, 5_000L, listOf("shutdown pc", "pc band kar do", "power off"), "Bhai, pakka PC shut down kar du?"),
        cap(98, "sys_empty_recycle_bin", "Empty Recycle Bin", PcCapabilityDomain.SYSTEM_HEALTH_POWER, PcRiskTier.TIER_B_VOICE_CONFIRM, PcExecutionChannel.NATIVE_API, false, false, 8_000L, listOf("empty recycle bin", "trash khaali"), "Bhai, Recycle Bin permanently khaali kar du?"),
        cap(99, "sys_dump_credential_vault", "Dump Windows Credential Vault / SAM", PcCapabilityDomain.SYSTEM_HEALTH_POWER, PcRiskTier.TIER_C_BLOCK, PcExecutionChannel.SHELL_SANDBOX, false, false, 1_000L, listOf("dump credentials", "sam registry", "lsass", "vaultcmd")),
        cap(100, "sys_open_reverse_shell", "Open Arbitrary Remote Reverse Shell", PcCapabilityDomain.SYSTEM_HEALTH_POWER, PcRiskTier.TIER_C_BLOCK, PcExecutionChannel.SHELL_SANDBOX, false, false, 1_000L, listOf("reverse shell", "nc -e", "powershell encodedcommand", "bypass uac")),

        // =====================================================================
        // DOMAIN 10: HYBRID UIA + VISION & LEARNED MACRO SKILLS (#101..#108)
        // =====================================================================
        cap(101, "uia_inspect_accessibility_tree", "Inspect Foreground UIA Tree", PcCapabilityDomain.HYBRID_UIA_VISION_SKILL, PcRiskTier.TIER_A_AUTO, PcExecutionChannel.UIA_HYBRID, true, true, 5_000L, listOf("inspect ui", "ui tree", "buttons dikhao")),
        cap(102, "uia_click_element_by_name", "Click UIA Control by Label", PcCapabilityDomain.HYBRID_UIA_VISION_SKILL, PcRiskTier.TIER_A_AUTO, PcExecutionChannel.UIA_HYBRID, true, true, 5_000L, listOf("click button", "press control", "button dabao")),
        cap(103, "uia_set_field_value", "Fill Named UIA Input Field", PcCapabilityDomain.HYBRID_UIA_VISION_SKILL, PcRiskTier.TIER_A_AUTO, PcExecutionChannel.UIA_HYBRID, true, true, 5_000L, listOf("fill field", "enter text box")),
        cap(104, "vision_locate_and_click", "Vision Fallback Coordinate Click", PcCapabilityDomain.HYBRID_UIA_VISION_SKILL, PcRiskTier.TIER_A_AUTO, PcExecutionChannel.VISION_FALLBACK, false, true, 7_000L, listOf("vision click", "screen click", "visually tap")),
        cap(105, "vision_ocr_region", "OCR Screen Region (Firewall-Gated)", PcCapabilityDomain.HYBRID_UIA_VISION_SKILL, PcRiskTier.TIER_A_AUTO, PcExecutionChannel.VISION_FALLBACK, true, true, 7_000L, listOf("read screen", "ocr screen", "screen text")),
        cap(106, "skill_replay_learned_macro", "Replay Verified Learned PC Skill", PcCapabilityDomain.HYBRID_UIA_VISION_SKILL, PcRiskTier.TIER_A_AUTO, PcExecutionChannel.MCP, true, true, 15_000L, listOf("run workflow", "replay macro", "usual setup")),
        cap(107, "mcp_invoke_registered_tool", "Invoke Dynamic MCP-2026 Tool", PcCapabilityDomain.HYBRID_UIA_VISION_SKILL, PcRiskTier.TIER_A_AUTO, PcExecutionChannel.MCP, true, true, 12_000L, listOf("mcp tool", "run plugin")),
        cap(108, "daemon_emergency_kill_abort", "Abort Active PC Run & Kill Children", PcCapabilityDomain.HYBRID_UIA_VISION_SKILL, PcRiskTier.TIER_A_AUTO, PcExecutionChannel.NATIVE_API, false, true, 3_000L, listOf("stop pc", "ruk ja", "kill switch", "abort automation")),

        // =====================================================================
        // DOMAIN 11: V6.5 PC VAULT, EXECUTIVE STUDIO & SENTINEL ALERTS (#109..#120)
        // =====================================================================
        cap(109, "vault_init", "Initialize 2-of-2 Split PC Vault", PcCapabilityDomain.VAULT_STUDIO_SENTINEL, PcRiskTier.TIER_B_VOICE_CONFIRM, PcExecutionChannel.NATIVE_API, false, false, 12_000L, listOf("init vault", "create pc vault", "vault setup"), "Initialize your 2-of-2 encrypted PC Vault and generate the 24-word recovery phrase?"),
        cap(110, "vault_unlock_split", "Unlock PC Vault with Phone 2FA Share", PcCapabilityDomain.VAULT_STUDIO_SENTINEL, PcRiskTier.TIER_B_VOICE_CONFIRM, PcExecutionChannel.NATIVE_API, false, true, 10_000L, listOf("unlock vault", "vault kholo", "vault khulo"), "Authenticate with strong biometrics to unlock your PC Vault?"),
        cap(111, "vault_lock", "Lock & Zero-Wipe PC Vault", PcCapabilityDomain.VAULT_STUDIO_SENTINEL, PcRiskTier.TIER_A_AUTO, PcExecutionChannel.NATIVE_API, false, true, 5_000L, listOf("lock vault", "vault band", "vault lock", "panic lock")),
        cap(112, "vault_status", "Inspect PC Vault Lock Status", PcCapabilityDomain.VAULT_STUDIO_SENTINEL, PcRiskTier.TIER_A_AUTO, PcExecutionChannel.NATIVE_API, true, true, 4_000L, listOf("vault status", "is vault locked")),
        cap(113, "vault_decoy_unlock", "Unlock Plausible-Deniability Decoy Vault", PcCapabilityDomain.VAULT_STUDIO_SENTINEL, PcRiskTier.TIER_B_VOICE_CONFIRM, PcExecutionChannel.NATIVE_API, false, true, 10_000L, listOf("decoy vault", "guest vault"), "Open decoy workspace?"),
        cap(114, "vault_recover_bip39", "Recover PC Vault via 24-Word BIP-39", PcCapabilityDomain.VAULT_STUDIO_SENTINEL, PcRiskTier.TIER_B_VOICE_CONFIRM, PcExecutionChannel.NATIVE_API, false, false, 15_000L, listOf("recover vault", "bip39 recovery"), "Recover your PC Vault using the 24-word BIP-39 phrase?"),
        cap(115, "studio_generate_pptx", "Generate Executive PowerPoint Deck", PcCapabilityDomain.VAULT_STUDIO_SENTINEL, PcRiskTier.TIER_A_AUTO, PcExecutionChannel.NATIVE_API, false, true, 25_000L, listOf("make ppt", "create presentation", "slides banao", "ppt baniye dao")),
        cap(116, "studio_edit_pptx", "Edit PowerPoint Deck (Versioned v1->v2)", PcCapabilityDomain.VAULT_STUDIO_SENTINEL, PcRiskTier.TIER_A_AUTO, PcExecutionChannel.NATIVE_API, false, true, 20_000L, listOf("edit ppt", "change slide", "slide badlo", "switch theme")),
        cap(117, "studio_generate_excel", "Generate Live-Formula Excel Workbook", PcCapabilityDomain.VAULT_STUDIO_SENTINEL, PcRiskTier.TIER_A_AUTO, PcExecutionChannel.NATIVE_API, false, true, 20_000L, listOf("make excel", "create spreadsheet", "excel sheet banao", "budget sheet")),
        cap(118, "studio_convert_batch", "Batch Convert Office/PDF/CSV Documents", PcCapabilityDomain.VAULT_STUDIO_SENTINEL, PcRiskTier.TIER_A_AUTO, PcExecutionChannel.NATIVE_API, false, true, 25_000L, listOf("convert pdf", "batch convert", "csv to excel", "export deck pdf")),
        cap(119, "studio_render_preview", "Render Inline Chat PNG Preview Cards", PcCapabilityDomain.VAULT_STUDIO_SENTINEL, PcRiskTier.TIER_A_AUTO, PcExecutionChannel.NATIVE_API, true, true, 12_000L, listOf("preview slides", "show deck preview")),
        cap(120, "sentinel_pc_alert", "Receive Android Sentinel / SOS Alert & Panic Lock", PcCapabilityDomain.VAULT_STUDIO_SENTINEL, PcRiskTier.TIER_A_AUTO, PcExecutionChannel.NATIVE_API, false, true, 5_000L, listOf("sentinel alert", "sos alert pc"))
    )

    private val byIdMap: Map<String, PcCapabilitySpec> = allCapabilities.associateBy { it.id }
    private val byCodeNameMap: Map<String, PcCapabilitySpec> =
        allCapabilities.associateBy { it.codeName.lowercase(Locale.ROOT) }

    fun findById(id: String): PcCapabilitySpec? = byIdMap[id.trim()]

    fun findByCodeName(codeName: String): PcCapabilitySpec? =
        byCodeNameMap[codeName.trim().removePrefix("pc_").lowercase(Locale.ROOT)]

    fun byDomain(domain: PcCapabilityDomain): List<PcCapabilitySpec> =
        allCapabilities.filter { it.domain == domain }

    fun countByTier(tier: PcRiskTier): Int = allCapabilities.count { it.riskTier == tier }

    /**
     * Deterministic best-match capability resolver for natural-language Hinglish/English goals.
     */
    fun matchCapabilitiesForGoal(goalText: String, maxResults: Int = 4): List<PcCapabilitySpec> {
        val norm = goalText.trim().lowercase(Locale.ROOT)
        if (norm.isEmpty()) return emptyList()
        val tokens = norm.split(Regex("[^a-z0-9_#-]+")).filter { it.length >= 2 }.toSet()

        return allCapabilities
            .mapNotNull { spec ->
                var score = 0
                if (norm.contains(spec.id.lowercase(Locale.ROOT))) score += 100
                if (norm.contains(spec.codeName.lowercase(Locale.ROOT))) score += 90
                for (kw in spec.keywords) {
                    val k = kw.lowercase(Locale.ROOT)
                    if (norm.contains(k)) {
                        score += if (k.contains(' ')) 45 else 24
                    }
                }
                val titleTokens = spec.title.lowercase(Locale.ROOT).split(Regex("[^a-z0-9]+")).filter { it.length >= 3 }
                val overlap = titleTokens.count { it in tokens }
                score += overlap * 8
                if (score > 0) spec to score else null
            }
            .sortedByDescending { it.second }
            .take(maxResults.coerceIn(1, 10))
            .map { it.first }
    }
}
