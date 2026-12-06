/**
 * Embedded JARVIS Self-Blueprint & Capability Manifest (Strictly Read-Only Reference)
 *
 * Embedded directly inside the application bundle so JARVIS retains accurate,
 * verified architectural self-awareness on Mobile APK and when the PC Bridge
 * or local dev server is offline. Every file path and tool entry here mirrors
 * real implemented files and registered function declarations.
 */

export type ToolPrerequisite =
  | 'works_offline'
  | 'internet'
  | 'gemini_api_key'
  | 'pc_bridge'
  | 'local_dev_or_pc_bridge'
  | 'android_apk'
  | 'android_accessibility'
  | 'android_phone_permission'
  | 'android_contacts_permission'
  | 'android_modify_settings'
  | 'camera_permission'
  | 'microphone_permission'
  | 'location_permission'
  | 'google_contacts_oauth';

export interface BlueprintModuleEntry {
  id: string;
  area:
    | 'ui_shell'
    | 'voice_pipeline'
    | 'vision'
    | 'chat_orchestrator'
    | 'self_awareness'
    | 'settings_memory'
    | 'pc_bridge'
    | 'android_native';
  name: string;
  paths: readonly string[];
  responsibility: string;
}

export interface BlueprintToolEntry {
  name: string;
  category:
    | 'self_diagnostics'
    | 'device_hardware'
    | 'android_automation'
    | 'pc_automation'
    | 'contacts'
    | 'memory_navigation'
    | 'assistant_core';
  readOnly: boolean;
  requiresConfirmation: boolean;
  prerequisites: readonly ToolPrerequisite[];
  purpose: string;
}

export interface PlatformBoundarySpec {
  platform: 'mobile_android_apk' | 'mobile_browser_pwa' | 'desktop_web_browser' | 'desktop_windows_pc_bridge';
  canDoNatively: readonly string[];
  cannotDoNatively: readonly string[];
}

export interface BlueprintParityReport {
  inSync: boolean;
  blueprintToolCount: number;
  registeredToolCount: number;
  missingFromBlueprint: string[];
  extraInBlueprint: string[];
}

export const JARVIS_BLUEPRINT_VERSION = '2.0.0-readonly-advisor';

export const JARVIS_ARCHITECTURE_MODULES: readonly BlueprintModuleEntry[] = [
  {
    id: 'app-shell',
    area: 'ui_shell',
    name: 'Core App Shell & Entry',
    paths: ['src/App.tsx', 'src/main.tsx', 'src/index.css', 'src/types.ts', 'index.html'],
    responsibility:
      'Main React SPA orchestrator managing Chat/VoiceHub/LiveVoice/LiveVision stages, tool execution loops, persistent memory/settings, and Warm Cotton / Warm Espresso theme tokens.',
  },
  {
    id: 'responsive-layouts',
    area: 'ui_shell',
    name: 'Mobile & Desktop Responsive Shells',
    paths: [
      'src/hooks/useViewport.ts',
      'src/hooks/useTheme.ts',
      'src/hooks/useOnlineStatus.ts',
      'src/components/GlassCottonDock.tsx',
      'src/components/DesktopSidebar.tsx',
      'src/components/DesktopTelemetryPanel.tsx',
      'src/components/VoiceHub.tsx',
      'src/components/ChatWorkspace.tsx',
      'src/components/CommandInputBar.tsx',
      'src/components/MobileBottomSheet.tsx',
    ],
    responsibility:
      'Viewport breakpoint switching (<768px Mobile Dock + visualViewport keyboard pinning vs >=768px Desktop Command Center sidebar, telemetry strip, and inline stages).',
  },
  {
    id: 'voice-pipeline',
    area: 'voice_pipeline',
    name: 'Live Voice, Dictation & Offline Piper TTS',
    paths: [
      'src/components/LiveVoiceMode.tsx',
      'src/lib/liveAudioEngine.ts',
      'src/hooks/useSpeechDictation.ts',
      'src/hooks/useWakeWord.ts',
      'src/lib/piperTts.ts',
      'src/lib/hinglishPhonetics.ts',
      'src/lib/indicToRomanScript.ts',
      'src/lib/speechConfidence.ts',
      'src/lib/audioUtils.ts',
      'src/lib/soundEffects.ts',
    ],
    responsibility:
      'Bi-directional Gemini Live PCM audio call, hands-free background listening with keyboard mic-yielding, Web + native Android SpeechRecognizer dictation, and offline ONNX Piper TTS.',
  },
  {
    id: 'vision-pipeline',
    area: 'vision',
    name: 'Live Camera Vision & Media Attachments',
    paths: [
      'src/components/LiveVisionMode.tsx',
      'src/components/ChatCameraCaptureModal.tsx',
      'src/lib/mediaAttachments.ts',
      'src/lib/deviceTools.ts',
    ],
    responsibility:
      'Real-time camera frame streaming with dark-frame pause, torch/lens switching, snapshot capture to Chat, and image/video attachment preparation.',
  },
  {
    id: 'chat-orchestrator',
    area: 'chat_orchestrator',
    name: 'AI Orchestrator, Tool Bridge & Verification',
    paths: [
      'server.ts',
      'api/chat.ts',
      'api/web-search.ts',
      'src/lib/webSearchFallback.ts',
      'src/services/jarvisApi.ts',
      'src/lib/directGemini.ts',
      'src/lib/apiConfig.ts',
      'src/lib/assistantPersonality.ts',
      'src/lib/automationBridge.ts',
      'src/lib/verificationEngine.ts',
    ],
    responsibility:
      'Server-side Express + Vercel serverless Gemini chat/live proxy, optional custom-key direct routing, 3-language butler persona, tool dispatching, and closed-loop post-action verification.',
  },
  {
    id: 'self-awareness',
    area: 'self_awareness',
    name: 'Read-Only Self-Awareness, Diagnostics & Code Inspector',
    paths: [
      'src/data/jarvisBlueprint.ts',
      'src/lib/diagnosticCollector.ts',
      'src/lib/selfInspector.ts',
    ],
    responsibility:
      'Embedded architectural manifest, persistent 100-event secret-scrubbed runtime error ring buffer, live blocker probes, and strictly read-only source inspection client with offline fallback.',
  },
  {
    id: 'settings-memory-contacts',
    area: 'settings_memory',
    name: 'Settings, Memory Bank, Playbooks & Contacts',
    paths: [
      'src/components/SettingsSheetContent.tsx',
      'src/components/MemoryBankCard.tsx',
      'src/components/NavigationGuidesCard.tsx',
      'src/components/GoogleContactsSheet.tsx',
      'src/components/DataBackupRestoreCard.tsx',
      'src/lib/memoryBank.ts',
      'src/lib/navigationGuides.ts',
      'src/lib/googleContacts.ts',
      'src/lib/contactMatcher.ts',
      'src/lib/firebaseAuth.ts',
    ],
    responsibility:
      'Persistent user memory recall, learned app navigation playbooks, phonetic contact matching across Android Phonebook/Google Contacts, and vault backup/restore.',
  },
  {
    id: 'pc-companion-bridge',
    area: 'pc_bridge',
    name: 'Desktop PC OS Companion Bridge (Python)',
    paths: [
      'companion/jarvis_os_bridge.py',
      'src/lib/pcBridgeScript.ts',
      'src/lib/pcInstallerScript.ts',
      'src/components/LocalBridgeCard.tsx',
    ],
    responsibility:
      'Local Windows/macOS/Linux HTTP & MCP bridge for desktop app launch, window/mouse/keyboard/file/screen automation, hardware stats, and sandboxed read-only codebase inspection.',
  },
  {
    id: 'android-capacitor-native',
    area: 'android_native',
    name: 'Native Android APK & Capacitor Engine',
    paths: [
      'capacitor.config.ts',
      'src/hooks/useNativeAndroid.ts',
      'src/components/MobileAutomationBridgeCard.tsx',
      'android/app/src/main/java/com/jarvis/assistant/MainActivity.java',
      'android/app/src/main/java/com/jarvis/assistant/JarvisAndroidAutomationPlugin.java',
      'android/app/src/main/java/com/jarvis/assistant/JarvisAccessibilityService.java',
      'android/app/src/main/java/com/jarvis/assistant/JarvisVoiceService.java',
      'android/app/src/main/java/com/jarvis/assistant/JarvisScreenShareService.java',
    ],
    responsibility:
      'Native Android Capacitor plugin providing PackageManager app control, Accessibility UI automation, live Screen Vision, persistent hands-free voice foreground service, native SpeechRecognizer, and system controls.',
  },
] as const;

export const JARVIS_TOOL_REGISTRY: readonly BlueprintToolEntry[] = [
  // Strictly Read-Only Self-Awareness & Diagnostics
  {
    name: 'get_self_diagnostics',
    category: 'self_diagnostics',
    readOnly: true,
    requiresConfirmation: false,
    prerequisites: ['works_offline'],
    purpose:
      'Returns live runtime error ring buffer, active platform/permission/bridge blockers, offline voice pack status, and embedded architecture blueprint summary.',
  },
  {
    name: 'inspect_own_codebase',
    category: 'self_diagnostics',
    readOnly: true,
    requiresConfirmation: false,
    prerequisites: ['local_dev_or_pc_bridge'],
    purpose:
      'Strictly read-only project tree listing, source code search (max 25 matches), or bounded line-slice reader (max 150 lines) with hard secret denylist and offline fallback.',
  },

  // Assistant Core & Language
  {
    name: 'set_assistant_language',
    category: 'assistant_core',
    readOnly: false,
    requiresConfirmation: false,
    prerequisites: ['works_offline'],
    purpose: 'Locks conversation language strictly to Hinglish (Hindi), English, or Benglish (Bengali).',
  },
  {
    name: 'save_navigation_guide',
    category: 'memory_navigation',
    readOnly: false,
    requiresConfirmation: false,
    prerequisites: ['works_offline'],
    purpose: 'Persists a learned step-by-step UI navigation playbook for an app.',
  },
  {
    name: 'get_navigation_guides',
    category: 'memory_navigation',
    readOnly: true,
    requiresConfirmation: false,
    prerequisites: ['works_offline'],
    purpose: 'Retrieves saved learned app navigation playbooks.',
  },
  {
    name: 'web_search',
    category: 'assistant_core',
    readOnly: true,
    requiresConfirmation: false,
    prerequisites: ['internet', 'gemini_api_key'],
    purpose:
      'Runs live grounded Google Web Search across Chat, Live Voice, Background Voice, and Live Vision strictly when the Web Search toggle is ON.',
  },
  {
    name: 'save_memory',
    category: 'memory_navigation',
    readOnly: false,
    requiresConfirmation: false,
    prerequisites: ['works_offline'],
    purpose:
      'Saves durable user facts, preferences, habits, routines, or important context into JARVIS persistent memory across all modes.',
  },
  {
    name: 'recall_memory',
    category: 'memory_navigation',
    readOnly: true,
    requiresConfirmation: false,
    prerequisites: ['works_offline'],
    purpose:
      'Searches persistent learned memories and timestamped conversation logs across Chat, Live Voice, Background Voice, and Live Vision.',
  },

  // Device Hardware & Browser Utilities
  {
    name: 'take_camera_snapshot',
    category: 'device_hardware',
    readOnly: true,
    requiresConfirmation: false,
    prerequisites: ['camera_permission'],
    purpose: 'Captures a single camera frame for visual inspection.',
  },
  {
    name: 'get_gps_location',
    category: 'device_hardware',
    readOnly: true,
    requiresConfirmation: false,
    prerequisites: ['location_permission'],
    purpose: 'Reads current GPS latitude, longitude, and accuracy.',
  },
  {
    name: 'get_sensor_data',
    category: 'device_hardware',
    readOnly: true,
    requiresConfirmation: false,
    prerequisites: ['works_offline'],
    purpose: 'Reads device accelerometer and gyroscope motion data.',
  },
  {
    name: 'open_url',
    category: 'device_hardware',
    readOnly: false,
    requiresConfirmation: false,
    prerequisites: ['internet'],
    purpose: 'Opens a web URL in the browser (never used for installed Android apps).',
  },
  {
    name: 'copy_to_clipboard',
    category: 'device_hardware',
    readOnly: false,
    requiresConfirmation: false,
    prerequisites: ['works_offline'],
    purpose: 'Copies text to the device clipboard.',
  },
  {
    name: 'set_timer_alarm',
    category: 'device_hardware',
    readOnly: false,
    requiresConfirmation: false,
    prerequisites: ['works_offline'],
    purpose: 'Schedules an in-app countdown timer with audible alert.',
  },
  {
    name: 'create_reminder',
    category: 'assistant_core',
    readOnly: false,
    requiresConfirmation: false,
    prerequisites: ['works_offline'],
    purpose: 'Creates and schedules a durable reminder, alarm, or recurring alert across Foreground, Android Native Notifications, and Windows PC Bridge.',
  },
  {
    name: 'list_reminders',
    category: 'assistant_core',
    readOnly: true,
    requiresConfirmation: false,
    prerequisites: ['works_offline'],
    purpose: 'Lists upcoming, today, missed, completed, or all durable reminders with local times and countdowns.',
  },
  {
    name: 'update_reminder',
    category: 'assistant_core',
    readOnly: false,
    requiresConfirmation: false,
    prerequisites: ['works_offline'],
    purpose: 'Reschedules, renames, updates recurrence, or snoozes a reminder by exact ID or fuzzy title query.',
  },
  {
    name: 'complete_or_delete_reminder',
    category: 'assistant_core',
    readOnly: false,
    requiresConfirmation: false,
    prerequisites: ['works_offline'],
    purpose: 'Marks a reminder complete (advancing recurring schedules without drift) or permanently deletes it.',
  },

  // Android Native Automation & Communication
  {
    name: 'open_android_app',
    category: 'android_automation',
    readOnly: false,
    requiresConfirmation: false,
    prerequisites: ['android_apk'],
    purpose: 'Launches an installed Android app via native PackageManager.',
  },
  {
    name: 'close_android_app',
    category: 'android_automation',
    readOnly: false,
    requiresConfirmation: true,
    prerequisites: ['android_apk', 'android_accessibility'],
    purpose: 'Closes a specific Android app from Recents after user confirmation.',
  },
  {
    name: 'clear_recent_apps',
    category: 'android_automation',
    readOnly: false,
    requiresConfirmation: true,
    prerequisites: ['android_apk', 'android_accessibility'],
    purpose: 'Clears other background Android apps while keeping JARVIS alive.',
  },
  {
    name: 'android_inspect_screen',
    category: 'android_automation',
    readOnly: true,
    requiresConfirmation: false,
    prerequisites: ['android_apk', 'android_accessibility'],
    purpose: 'Captures live Android screen screenshot and indexed UI accessibility tree.',
  },
  {
    name: 'android_ui_automation',
    category: 'android_automation',
    readOnly: false,
    requiresConfirmation: false,
    prerequisites: ['android_apk', 'android_accessibility'],
    purpose: 'Executes taps, clicks, long-press, text editing/clipboard actions, keyboard dismissal, scrolling, and Back/Home gestures on Android.',
  },
  {
    name: 'android_system_control',
    category: 'android_automation',
    readOnly: false,
    requiresConfirmation: false,
    prerequisites: ['android_apk', 'android_modify_settings'],
    purpose: 'Controls Android flashlight/torch intensity, volume, brightness, DND, clipboard, media, battery, keyboard dismissal, Notes, and lock screen.',
  },
  {
    name: 'save_note',
    category: 'android_automation',
    readOnly: false,
    requiresConfirmation: false,
    prerequisites: ['android_apk', 'android_accessibility'],
    purpose: 'Saves notes and diagnostic exports directly into the detected OEM Android Notes app via Accessibility.',
  },
  {
    name: 'search_youtube',
    category: 'android_automation',
    readOnly: false,
    requiresConfirmation: false,
    prerequisites: ['internet'],
    purpose: 'Searches and auto-plays a YouTube video on Android or web.',
  },
  {
    name: 'send_whatsapp',
    category: 'android_automation',
    readOnly: false,
    requiresConfirmation: false,
    prerequisites: ['android_apk', 'android_accessibility'],
    purpose: 'Sends a WhatsApp message via native Android automation.',
  },
  {
    name: 'whatsapp_video_call',
    category: 'android_automation',
    readOnly: false,
    requiresConfirmation: false,
    prerequisites: ['android_apk', 'android_accessibility'],
    purpose: 'Starts a WhatsApp video call to a matched contact.',
  },
  {
    name: 'view_whatsapp_status',
    category: 'android_automation',
    readOnly: false,
    requiresConfirmation: false,
    prerequisites: ['android_apk', 'android_accessibility'],
    purpose: 'Opens WhatsApp Status updates directly.',
  },
  {
    name: 'send_instagram',
    category: 'android_automation',
    readOnly: false,
    requiresConfirmation: false,
    prerequisites: ['android_apk', 'android_accessibility'],
    purpose: 'Sends an Instagram DM via Android automation.',
  },
  {
    name: 'view_instagram_stories',
    category: 'android_automation',
    readOnly: false,
    requiresConfirmation: false,
    prerequisites: ['android_apk', 'android_accessibility'],
    purpose: 'Opens Instagram Stories feed or a specific person’s story.',
  },
  {
    name: 'view_facebook_stories',
    category: 'android_automation',
    readOnly: false,
    requiresConfirmation: false,
    prerequisites: ['android_apk', 'android_accessibility'],
    purpose: 'Opens main Facebook Stories feed or a specific friend’s Facebook story (skipping Create story), with PC/Web fallback.',
  },
  {
    name: 'send_facebook',
    category: 'android_automation',
    readOnly: false,
    requiresConfirmation: false,
    prerequisites: ['android_apk', 'android_accessibility'],
    purpose: 'Sends or replies to Facebook messages inside the main Facebook app in-app chat (never standalone Messenger) with 4-Gate verification and safe stop on ambiguity/not-found, plus PC/Web fallback.',
  },
  {
    name: 'control_story_status',
    category: 'android_automation',
    readOnly: false,
    requiresConfirmation: false,
    prerequisites: ['android_apk', 'android_accessibility'],
    purpose: 'Plays, pauses, likes, mutes/unmutes, advances, rewinds, skips people, or closes WhatsApp Status, Instagram Stories, and Facebook Stories.',
  },
  {
    name: 'send_telegram',
    category: 'android_automation',
    readOnly: false,
    requiresConfirmation: false,
    prerequisites: ['android_apk', 'android_accessibility'],
    purpose: 'Sends or replies to Telegram messages after verified Main Chats -> Contacts -> Safe Personal Search & Header Lock on Android or PC.',
  },
  {
    name: 'make_call',
    category: 'android_automation',
    readOnly: false,
    requiresConfirmation: false,
    prerequisites: ['android_apk', 'android_phone_permission'],
    purpose: 'Places a native Android cellular phone call.',
  },
  {
    name: 'send_sms',
    category: 'android_automation',
    readOnly: false,
    requiresConfirmation: true,
    prerequisites: ['android_apk'],
    purpose: 'Prepares/sends an SMS message after confirmation.',
  },
  {
    name: 'set_alarm',
    category: 'android_automation',
    readOnly: false,
    requiresConfirmation: false,
    prerequisites: ['android_apk'],
    purpose: 'Sets a native Android system Clock alarm.',
  },

  // Contacts
  {
    name: 'search_contacts',
    category: 'contacts',
    readOnly: true,
    requiresConfirmation: false,
    prerequisites: ['android_contacts_permission'],
    purpose: 'Phonetic and fuzzy search across Android Phonebook, Local Vault, and Google Contacts.',
  },
  {
    name: 'list_contacts',
    category: 'contacts',
    readOnly: true,
    requiresConfirmation: false,
    prerequisites: ['android_contacts_permission'],
    purpose: 'Lists saved contacts from Android Phonebook / Google Contacts.',
  },
  {
    name: 'create_contact',
    category: 'contacts',
    readOnly: false,
    requiresConfirmation: true,
    prerequisites: ['google_contacts_oauth'],
    purpose: 'Creates a new Google Contact after user confirmation.',
  },
  {
    name: 'delete_contact',
    category: 'contacts',
    readOnly: false,
    requiresConfirmation: true,
    prerequisites: ['google_contacts_oauth'],
    purpose: 'Deletes a Google Contact after user confirmation.',
  },

  // Desktop PC OS Bridge Automation
  {
    name: 'open_pc_app',
    category: 'pc_automation',
    readOnly: false,
    requiresConfirmation: false,
    prerequisites: ['pc_bridge'],
    purpose: 'Launches an application or shortcut on the linked PC.',
  },
  {
    name: 'close_pc_app',
    category: 'pc_automation',
    readOnly: false,
    requiresConfirmation: true,
    prerequisites: ['pc_bridge'],
    purpose: 'Closes or terminates an application on the linked PC after confirmation.',
  },
  {
    name: 'window_control',
    category: 'pc_automation',
    readOnly: false,
    requiresConfirmation: false,
    prerequisites: ['pc_bridge'],
    purpose: 'Lists, focuses, snaps, minimizes, maximizes, pins, or closes desktop windows.',
  },
  {
    name: 'mouse_control',
    category: 'pc_automation',
    readOnly: false,
    requiresConfirmation: false,
    prerequisites: ['pc_bridge'],
    purpose: 'Moves, clicks, drags, or scrolls the PC mouse cursor.',
  },
  {
    name: 'system_control',
    category: 'pc_automation',
    readOnly: false,
    requiresConfirmation: false,
    prerequisites: ['pc_bridge'],
    purpose: 'Controls PC volume, mute, brightness, media transport, lock, or power actions.',
  },
  {
    name: 'type_text',
    category: 'pc_automation',
    readOnly: false,
    requiresConfirmation: false,
    prerequisites: ['pc_bridge'],
    purpose: 'Types Unicode/Hinglish text into the focused PC window.',
  },
  {
    name: 'press_hotkey',
    category: 'pc_automation',
    readOnly: false,
    requiresConfirmation: false,
    prerequisites: ['pc_bridge'],
    purpose: 'Presses a keyboard shortcut combination on the linked PC.',
  },
  {
    name: 'pc_clipboard',
    category: 'pc_automation',
    readOnly: false,
    requiresConfirmation: false,
    prerequisites: ['pc_bridge'],
    purpose: 'Reads or sets the linked PC clipboard text.',
  },
  {
    name: 'file_operation',
    category: 'pc_automation',
    readOnly: false,
    requiresConfirmation: true,
    prerequisites: ['pc_bridge'],
    purpose: 'Lists, searches, reads, or manages user files on the linked PC (mutations require confirmation).',
  },
  {
    name: 'pc_inspect_screen',
    category: 'pc_automation',
    readOnly: true,
    requiresConfirmation: false,
    prerequisites: ['pc_bridge'],
    purpose: 'Captures PC screen screenshot, resolution, cursor position, and open windows.',
  },
  {
    name: 'take_pc_screenshot',
    category: 'pc_automation',
    readOnly: true,
    requiresConfirmation: false,
    prerequisites: ['pc_bridge'],
    purpose: 'Captures a PC screenshot and optionally saves it to Desktop.',
  },
  {
    name: 'run_custom_script',
    category: 'pc_automation',
    readOnly: false,
    requiresConfirmation: true,
    prerequisites: ['pc_bridge'],
    purpose: 'Executes a user-confirmed shell command on the linked PC.',
  },
  {
    name: 'get_system_stats',
    category: 'pc_automation',
    readOnly: true,
    requiresConfirmation: false,
    prerequisites: ['pc_bridge'],
    purpose: 'Reads live PC CPU, GPU, RAM, disk, and battery telemetry.',
  },
] as const;

export const PLATFORM_BOUNDARIES: readonly PlatformBoundarySpec[] = [
  {
    platform: 'mobile_android_apk',
    canDoNatively: [
      'Direct Android app launch, Accessibility UI automation, live Screen Vision, and background/recent app closing',
      'Direct cellular calls, native Phonebook lookup, flashlight intensity, volume, brightness, DND, and media controls',
      'Persistent hands-free background Live Voice foreground service with automatic mic yield for Gboard voice typing',
      'Native Android SpeechRecognizer dictation and offline Piper ONNX TTS',
      'Remote PC automation and read-only codebase inspection over LAN when Local PC Bridge is reachable',
    ],
    cannotDoNatively: [
      'Read its own TypeScript/Java source files from the phone filesystem (APK bundles compiled assets only; live source reading requires PC Bridge or local desktop dev server)',
      'Modify, patch, compile, or hot-reload its own source code or APK binaries',
      'Bypass Android OEM battery optimization or disabled Accessibility Service without user granting OS permissions',
      'Hold hardware microphone simultaneously with Gboard voice typing (must yield background capture during IME input)',
    ],
  },
  {
    platform: 'mobile_browser_pwa',
    canDoNatively: [
      'Chat, Gemini Live Voice/Camera, offline Piper TTS, GPS, motion sensors, and browser speech recognition (where supported)',
      'Remote PC automation if connected to an HTTPS/LAN PC Bridge',
    ],
    cannotDoNatively: [
      'Native Android Accessibility automation, PackageManager app checks, direct background calling, or native flashlight dimming',
      'Persistent background audio recording after browser tab suspension',
      'Local filesystem or source code inspection without a reachable PC Bridge',
    ],
  },
  {
    platform: 'desktop_web_browser',
    canDoNatively: [
      'Full Desktop Command Center workspace (>=768px), Live Voice, Live Camera, Chat, and offline Piper TTS',
      'Read-only codebase inspection via Local PC Bridge or local Express dev server fallback when running locally',
    ],
    cannotDoNatively: [
      'Control OS windows, mouse, keyboard, or local files without the Python Local PC Bridge running',
      'Inspect live source files on hosted/cloud deployments when PC Bridge is offline',
      'Self-modify, write, or execute patches to JARVIS source code',
    ],
  },
  {
    platform: 'desktop_windows_pc_bridge',
    canDoNatively: [
      'Windows/macOS/Linux app launch/close, Win32 window management, mouse/keyboard/clipboard control, screenshots, and CPU/GPU/RAM telemetry',
      'Strictly read-only project tree, source search (<=25 matches), and bounded line-slice reads (<=150 lines) locked to the validated JARVIS project root',
    ],
    cannotDoNatively: [
      'Read blocked secret files (.env, .env.*, keystores, private keys, credentials), node_modules, .git, build outputs, or binary files via self-inspection endpoints',
      'Self-edit or auto-patch JARVIS source files through the self-inspection layer (strictly read-only)',
    ],
  },
] as const;

export function verifyBlueprintToolParity(
  registeredToolNames: readonly string[]
): BlueprintParityReport {
  const blueprintSet = new Set(JARVIS_TOOL_REGISTRY.map((t) => t.name));
  const registeredSet = new Set(registeredToolNames);

  const missingFromBlueprint: string[] = [];
  for (const name of registeredSet) {
    if (!blueprintSet.has(name)) {
      missingFromBlueprint.push(name);
    }
  }

  const extraInBlueprint: string[] = [];
  for (const name of blueprintSet) {
    if (!registeredSet.has(name)) {
      extraInBlueprint.push(name);
    }
  }

  return {
    inSync: missingFromBlueprint.length === 0 && extraInBlueprint.length === 0,
    blueprintToolCount: blueprintSet.size,
    registeredToolCount: registeredSet.size,
    missingFromBlueprint: missingFromBlueprint.sort(),
    extraInBlueprint: extraInBlueprint.sort(),
  };
}

export function getCompactBlueprintSummary() {
  return {
    blueprintVersion: JARVIS_BLUEPRINT_VERSION,
    securityBoundary: 'STRICTLY_READ_ONLY_NO_SELF_EDIT_NO_SECRET_ACCESS',
    moduleCount: JARVIS_ARCHITECTURE_MODULES.length,
    toolCount: JARVIS_TOOL_REGISTRY.length,
    modules: JARVIS_ARCHITECTURE_MODULES.map((m) => ({
      id: m.id,
      area: m.area,
      name: m.name,
      paths: m.paths,
      responsibility: m.responsibility,
    })),
    toolCategories: {
      self_diagnostics: JARVIS_TOOL_REGISTRY.filter((t) => t.category === 'self_diagnostics').map(
        (t) => ({ name: t.name, readOnly: t.readOnly, prerequisites: t.prerequisites })
      ),
      android_automation: JARVIS_TOOL_REGISTRY.filter((t) => t.category === 'android_automation').map(
        (t) => ({ name: t.name, requiresConfirmation: t.requiresConfirmation, prerequisites: t.prerequisites })
      ),
      pc_automation: JARVIS_TOOL_REGISTRY.filter((t) => t.category === 'pc_automation').map((t) => ({
        name: t.name,
        requiresConfirmation: t.requiresConfirmation,
        prerequisites: t.prerequisites,
      })),
      device_hardware: JARVIS_TOOL_REGISTRY.filter((t) => t.category === 'device_hardware').map(
        (t) => ({ name: t.name, prerequisites: t.prerequisites })
      ),
      contacts: JARVIS_TOOL_REGISTRY.filter((t) => t.category === 'contacts').map((t) => ({
        name: t.name,
        requiresConfirmation: t.requiresConfirmation,
        prerequisites: t.prerequisites,
      })),
      memory_navigation: JARVIS_TOOL_REGISTRY.filter((t) => t.category === 'memory_navigation').map(
        (t) => ({ name: t.name, prerequisites: t.prerequisites })
      ),
      assistant_core: JARVIS_TOOL_REGISTRY.filter((t) => t.category === 'assistant_core').map(
        (t) => ({ name: t.name, prerequisites: t.prerequisites })
      ),
    },
    platformBoundaries: PLATFORM_BOUNDARIES,
  };
}
