package com.jarvis.assistant.automation

import android.content.Context
import com.jarvis.assistant.companion.PcCompanionClient
import com.jarvis.assistant.data.ContactResolver
import com.jarvis.assistant.data.JarvisAutoBackupWorker
import com.jarvis.assistant.data.JarvisSettingsStore
import com.jarvis.assistant.data.JarvisVaultDatabase
import com.jarvis.assistant.data.MemoryCategory
import com.jarvis.assistant.data.ReminderItem
import com.jarvis.assistant.vision.HardwareTorchController
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

/**
 * Direct Zero-Hop Native Tool Executor shared by `GeminiLiveClient` and `GeminiChatClient`.
 * Dispatches Android hardware tools, Accessibility automation, Smart Contact resolution,
 * Memory Bank CRUD, Reminders, and Local PC Companion MCP tools with zero JS/WebView overhead.
 */
class NativeToolExecutor(
    private val appContext: Context,
    private val settingsStore: JarvisSettingsStore,
    private val vault: JarvisVaultDatabase,
    private val deviceController: NativeDeviceController,
    private val torchController: HardwareTorchController,
    private val pcCompanionClient: PcCompanionClient
) {

    suspend fun execute(toolName: String, args: JSONObject): JSONObject {
        val cleanName = toolName.trim()

        // Direct prefixed PC Companion MCP tool
        if (cleanName.startsWith("pc_") && cleanName != "pc_companion_execute") {
            val s = settingsStore.current
            return pcCompanionClient.executeTool(
                baseUrl = s.pcBridgeUrl,
                token = s.pcBridgeToken,
                toolName = cleanName.removePrefix("pc_"),
                arguments = args
            )
        }

        return when (cleanName) {
            "open_app" -> {
                val (ok, msg) = deviceController.launchApp(args.optString("app_name", ""))
                JSONObject().put("ok", ok).put("message", msg)
            }

            "toggle_flashlight" -> {
                val enabled = args.optBoolean("enabled", true)
                val (ok, msg) = torchController.setTorch(enabled)
                JSONObject().put("ok", ok).put("enabled", enabled).put("message", msg)
            }

            "set_volume" -> {
                val stream = args.optString("stream", "media")
                val pct = args.optInt("level_percent", 60)
                val (ok, msg) = deviceController.setVolume(stream, pct)
                JSONObject().put("ok", ok).put("message", msg)
            }

            "set_brightness" -> {
                val pct = args.optInt("level_percent", 65)
                val (ok, msg) = deviceController.setBrightness(pct)
                JSONObject().put("ok", ok).put("message", msg)
            }

            "set_dnd" -> {
                val enabled = args.optBoolean("enabled", true)
                val (ok, msg) = deviceController.setDoNotDisturb(enabled)
                JSONObject().put("ok", ok).put("message", msg)
            }

            "set_alarm_or_timer" -> {
                val (ok, msg) = deviceController.setAlarmOrTimer(
                    mode = args.optString("mode", "timer"),
                    hour = args.optInt("hour", 7),
                    minute = args.optInt("minute", 0),
                    durationSeconds = args.optInt("duration_seconds", 0),
                    label = args.optString("label", "")
                )
                JSONObject().put("ok", ok).put("message", msg)
            }

            "resolve_contact" -> {
                val query = args.optString("query", "")
                val matches = ContactResolver.resolve(
                    query = query,
                    contacts = vault.contacts.value,
                    aliases = vault.contactAliases.value
                )
                val arr = JSONArray()
                matches.take(5).forEach { m ->
                    arr.put(
                        JSONObject().apply {
                            put("name", m.contact.name)
                            put("phone", m.contact.phone)
                            put("nickname", m.contact.nickname)
                            put("score", m.score)
                            put("reason", m.reason)
                        }
                    )
                }
                JSONObject().apply {
                    put("ok", matches.isNotEmpty())
                    put("matches", arr)
                    put(
                        "message",
                        if (matches.isNotEmpty()) {
                            "Matched ${matches.first().contact.name} (${matches.first().contact.phone})."
                        } else {
                            "No contact matched '$query' in vault. Ask user to sync contacts or share number."
                        }
                    )
                }
            }

            "make_phone_call" -> {
                val recipient = args.optString("recipient", "").trim()
                val simSlot = args.optInt("sim_slot", 1).coerceIn(1, 2)
                val resolvedPhone = resolvePhoneOrRaw(recipient)
                if (resolvedPhone.isEmpty()) {
                    JSONObject().put("ok", false).put("error", "Could not find phone number for '$recipient'.")
                } else {
                    val (ok, msg) = deviceController.placePhoneCall(resolvedPhone, simSlot)
                    JSONObject().put("ok", ok).put("phone", resolvedPhone).put("message", msg)
                }
            }

            "send_message" -> {
                val platform = args.optString("platform", "whatsapp")
                val recipient = args.optString("recipient", "").trim()
                val message = args.optString("message", "").trim()
                val matches = ContactResolver.resolve(recipient, vault.contacts.value, vault.contactAliases.value)
                val best = matches.firstOrNull()?.contact
                val targetName = best?.name ?: recipient
                val targetPhone = best?.phone ?: recipient.filter { it.isDigit() || it == '+' }
                val (ok, msg) = deviceController.sendPlatformMessage(platform, targetName, targetPhone, message)
                JSONObject().put("ok", ok).put("recipient", targetName).put("message", msg)
            }

            "screen_action" -> {
                deviceController.executeScreenAction(
                    action = args.optString("action", "inspect"),
                    target = args.optString("target", ""),
                    text = args.optString("text", ""),
                    x = args.optDouble("x", -1.0),
                    y = args.optDouble("y", -1.0)
                )
            }

            "get_device_status" -> deviceController.getDeviceStatusJson()

            "manage_reminder" -> handleReminderTool(args)

            "manage_memory" -> handleMemoryTool(args)

            "save_memory" -> {
                val content = args.optString("content", args.optString("fact", "")).trim()
                if (content.isEmpty()) return JSONObject().put("ok", false).put("error", "Missing content.")
                val cat = MemoryCategory.fromWire(args.optString("category", "facts"))
                val imp = args.optInt("importance", 3).coerceIn(1, 5)
                vault.upsertMemory(fact = content, category = cat, importance = imp)
                JarvisAutoBackupWorker.triggerDebouncedEditBackup(appContext, settingsStore, vault)
                JSONObject().put("ok", true).put("message", "Remembered: $content")
            }

            "delete_memory" -> {
                val query = args.optString("query", args.optString("fact", "")).trim()
                val deleted = vault.deleteMemoryByQuery(query)
                if (deleted > 0) {
                    JarvisAutoBackupWorker.triggerDebouncedEditBackup(appContext, settingsStore, vault)
                }
                JSONObject().put("ok", deleted > 0).put("message", "Removed $deleted matching memories.")
            }

            "pc_companion_execute" -> {
                val s = settingsStore.current
                val pcTool = args.optString("tool_name", "")
                val rawArgs = args.optString("arguments_json", "{}")
                val parsedArgs = try {
                    JSONObject(rawArgs.ifBlank { "{}" })
                } catch (_: Exception) {
                    JSONObject()
                }
                pcCompanionClient.executeTool(s.pcBridgeUrl, s.pcBridgeToken, pcTool, parsedArgs)
            }

            else -> JSONObject().put("ok", false).put("error", "Unknown tool: $cleanName")
        }
    }

    private fun resolvePhoneOrRaw(recipient: String): String {
        val digits = recipient.filter { it.isDigit() || it == '+' }
        if (digits.count { it.isDigit() } >= 7) return digits
        val match = ContactResolver.resolve(recipient, vault.contacts.value, vault.contactAliases.value)
            .firstOrNull()
        return match?.contact?.phone.orEmpty()
    }

    private fun handleReminderTool(args: JSONObject): JSONObject {
        return when (args.optString("action", "list").lowercase()) {
            "create", "add" -> {
                val title = args.optString("title", "").trim()
                if (title.isEmpty()) return JSONObject().put("ok", false).put("error", "Missing reminder title.")
                val mins = args.optInt("minutes_from_now", 0)
                val due = if (mins > 0) System.currentTimeMillis() + mins * 60_000L else null
                val item = vault.upsertReminder(
                    ReminderItem(
                        id = "rem_${UUID.randomUUID().toString().take(8)}",
                        title = title,
                        dueAtMs = due,
                        notes = args.optString("notes", "")
                    )
                )
                JarvisAutoBackupWorker.triggerDebouncedEditBackup(appContext, settingsStore, vault)
                JSONObject().put("ok", true).put("id", item.id).put("message", "Reminder saved: ${item.title}")
            }

            "complete" -> {
                val title = args.optString("title", "").trim().lowercase()
                val match = vault.reminders.value.firstOrNull {
                    !it.completed && it.title.lowercase().contains(title)
                }
                if (match != null) {
                    vault.toggleReminderCompleted(match.id)
                    JarvisAutoBackupWorker.triggerDebouncedEditBackup(appContext, settingsStore, vault)
                    JSONObject().put("ok", true).put("message", "Marked '${match.title}' complete.")
                } else {
                    JSONObject().put("ok", false).put("error", "No pending reminder matched '$title'.")
                }
            }

            "delete" -> {
                val title = args.optString("title", "").trim().lowercase()
                val match = vault.reminders.value.firstOrNull { it.title.lowercase().contains(title) }
                if (match != null) {
                    vault.deleteReminder(match.id)
                    JarvisAutoBackupWorker.triggerDebouncedEditBackup(appContext, settingsStore, vault)
                    JSONObject().put("ok", true).put("message", "Deleted reminder '${match.title}'.")
                } else {
                    JSONObject().put("ok", false).put("error", "No reminder matched '$title'.")
                }
            }

            else -> {
                val arr = JSONArray()
                vault.reminders.value.take(20).forEach { r ->
                    arr.put(JSONObject().put("title", r.title).put("completed", r.completed))
                }
                JSONObject()
                    .put("ok", true)
                    .put("reminders", arr)
                    .put("message", "Found ${vault.reminders.value.count { !it.completed }} pending reminders.")
            }
        }
    }

    private fun handleMemoryTool(args: JSONObject): JSONObject {
        return when (args.optString("action", "list").lowercase()) {
            "save", "remember" -> {
                val fact = args.optString("fact", args.optString("content", "")).trim()
                if (fact.isEmpty()) return JSONObject().put("ok", false).put("error", "Missing fact.")
                val cat = MemoryCategory.fromWire(args.optString("category", "facts"))
                val imp = args.optInt("importance", 3).coerceIn(1, 5)
                vault.upsertMemory(fact = fact, category = cat, importance = imp)
                JarvisAutoBackupWorker.triggerDebouncedEditBackup(appContext, settingsStore, vault)
                JSONObject().put("ok", true).put("message", "Remembered: $fact")
            }

            "update" -> {
                val matchQuery = args.optString("match_query", "").trim().lowercase()
                val newFact = args.optString("fact", args.optString("content", "")).trim()
                if (newFact.isEmpty()) return JSONObject().put("ok", false).put("error", "Missing updated fact.")
                val existing = if (matchQuery.isNotEmpty()) {
                    vault.memories.value.firstOrNull { it.fact.lowercase().contains(matchQuery) }
                } else null
                val cat = if (args.has("category")) {
                    MemoryCategory.fromWire(args.optString("category"))
                } else {
                    existing?.category ?: MemoryCategory.FACTS
                }
                val imp = args.optInt("importance", existing?.importance ?: 3).coerceIn(1, 5)
                vault.upsertMemory(fact = newFact, category = cat, id = existing?.id, importance = imp)
                JarvisAutoBackupWorker.triggerDebouncedEditBackup(appContext, settingsStore, vault)
                JSONObject().put("ok", true).put("message", "Updated memory: $newFact")
            }

            "delete", "forget" -> {
                val query = args.optString("fact", args.optString("query", "")).trim()
                val deleted = vault.deleteMemoryByQuery(query)
                if (deleted > 0) {
                    JarvisAutoBackupWorker.triggerDebouncedEditBackup(appContext, settingsStore, vault)
                }
                JSONObject().put("ok", deleted > 0).put("message", "Removed $deleted matching memories.")
            }

            "save_nickname" -> {
                val alias = args.optString("alias", "").trim()
                val targetName = args.optString("target_name", "").trim()
                val phone = args.optString("phone", "").trim()
                if (alias.isEmpty() || targetName.isEmpty()) {
                    return JSONObject().put("ok", false).put("error", "Provide both alias and target_name.")
                }
                vault.upsertAlias(alias = alias, targetName = targetName, phone = phone)
                JarvisAutoBackupWorker.triggerDebouncedEditBackup(appContext, settingsStore, vault)
                JSONObject().put("ok", true).put("message", "Saved nickname '$alias' -> '$targetName'.")
            }

            else -> {
                val arr = JSONArray()
                vault.memories.value.take(25).forEach { m ->
                    arr.put(
                        JSONObject()
                            .put("category", m.category.wireValue)
                            .put("content", m.fact)
                            .put("importance", m.importance)
                    )
                }
                JSONObject()
                    .put("ok", true)
                    .put("memories", arr)
                    .put("message", "Loaded ${vault.memories.value.size} memories.")
            }
        }
    }
}
