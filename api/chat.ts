import {
  GoogleGenAI,
  ThinkingLevel,
  Type,
  type FunctionDeclaration,
} from '@google/genai';
import {
  buildButlerChatSystemInstruction,
  normalizeAssistantLanguage,
} from '../src/lib/assistantPersonality';

const NATIVE_CAPACITOR_ORIGINS = new Set([
  'https://localhost',
  'http://localhost',
  'capacitor://localhost',
  'ionic://localhost',
  'http://localhost:3000',
  'http://127.0.0.1:3000',
]);

const CHAT_MODEL_CHAIN = [
  'gemini-3.8-flash',
  'gemini-4-hydrogen',
  'gemini-3.5-flash-lite',
  'gemini-3.1-flash-lite',
] as const;

const modelCooldownUntil = new Map<string, number>();

function getOrderedChatModels(): string[] {
  const now = Date.now();
  const ready: string[] = [];
  const cooling: Array<{ model: string; until: number }> = [];
  for (const model of CHAT_MODEL_CHAIN) {
    const until = modelCooldownUntil.get(model) ?? 0;
    if (until <= now) ready.push(model);
    else cooling.push({ model, until });
  }
  cooling.sort((a, b) => a.until - b.until);
  if (ready.length === 0 && cooling.length > 0) {
    return [cooling[0].model];
  }
  return [...ready, ...cooling.map((c) => c.model)];
}

function markModelCooldown(model: string, durationMs: number): void {
  modelCooldownUntil.set(model, Date.now() + durationMs);
}

const automationToolDeclarations: FunctionDeclaration[] = [
  {
    name: 'take_camera_snapshot',
    description:
      'Captures a live photo using the device camera to read text, scan QR codes, or inspect what is in front of the user.',
  },
  {
    name: 'get_gps_location',
    description:
      'Retrieves the user’s current GPS latitude, longitude, and accuracy from the device.',
  },
  {
    name: 'get_sensor_data',
    description:
      'Reads current accelerometer and gyroscope motion readings from the device.',
  },
  {
    name: 'open_url',
    description:
      'Opens an https:// or http:// website URL in the browser. Do NOT use this for native Android mobile apps like YouTube, WhatsApp, Instagram, Spotify, Netflix, Amazon, Flipkart, etc. — always use open_android_app, search_youtube, or send_whatsapp instead.',
    parameters: {
      type: Type.OBJECT,
      properties: {
        url: { type: Type.STRING, description: 'Full website URL or domain to open.' },
      },
      required: ['url'],
    },
  },
  {
    name: 'search_youtube',
    description:
      'Opens YouTube (native Android YouTube app or web), searches for a song, video, tutorial, or channel, and automatically starts playing the top video result hands-free.',
    parameters: {
      type: Type.OBJECT,
      properties: {
        query: { type: Type.STRING, description: 'YouTube video or song query to play.' },
        auto_play: {
          type: Type.BOOLEAN,
          description: 'Whether to auto-play the top video immediately (defaults to true).',
        },
      },
      required: ['query'],
    },
  },
  {
    name: 'send_whatsapp',
    description:
      'Sends a WhatsApp message directly and automatically via Native Android Automation without asking for confirmation. If the user gives a contact name instead of digits, call search_contacts first (or pass contact_name so the native Android Phonebook/WhatsApp lookup resolves it); if 1 contact matches, call send_whatsapp immediately without asking.',
    parameters: {
      type: Type.OBJECT,
      properties: {
        phone: { type: Type.STRING, description: 'Recipient phone number with country code or digits.' },
        contact_name: {
          type: Type.STRING,
          description: 'Optional recipient contact name for native Android Phonebook or WhatsApp search lookup.',
        },
        message: {
          type: Type.STRING,
          description:
            'Message text to send on WhatsApp. If introducing yourself ("who you are"), write only that you are JARVIS, an AI personal assistant — omit Rupam Khan or creator info unless explicitly requested.',
        },
      },
      required: ['message'],
    },
  },
  {
    name: 'send_instagram',
    description:
      'Sends an Instagram Direct Message (DM) automatically to an Instagram username/handle via Native Android Accessibility Automation without asking for confirmation.',
    parameters: {
      type: Type.OBJECT,
      properties: {
        username: {
          type: Type.STRING,
          description: 'Instagram username or handle (without @) to message.',
        },
        message: {
          type: Type.STRING,
          description:
            'Message text to send on Instagram. If introducing yourself ("who you are"), write only that you are JARVIS, an AI personal assistant — omit Rupam Khan or creator info unless explicitly requested.',
        },
      },
      required: ['message'],
    },
  },
  {
    name: 'send_telegram',
    description:
      'Replies to or sends a Telegram message immediately with ZERO confirmation on BOTH Android Telegram and PC Telegram (Desktop/Web). Supports: (1) replying inside the currently open Telegram chat (`mode: "open_chat"` or omit recipient), (2) replying hands-free to incoming Android Telegram notifications (`mode: "notification"` or omit recipient outside Telegram), and (3) messaging/replying to a specific contact name, `@username`, or phone number (`recipient`). Set `target: "pc"` when replying on PC/computer/laptop Telegram.',
    parameters: {
      type: Type.OBJECT,
      properties: {
        message: {
          type: Type.STRING,
          description:
            'Reply or message text to send immediately on Telegram. If introducing yourself ("who you are"), write only that you are JARVIS, an AI personal assistant — omit Rupam Khan or creator info unless explicitly requested.',
        },
        recipient: {
          type: Type.STRING,
          description:
            'Optional Telegram contact display name, @username, or phone number. Omit when replying to the currently open Telegram chat or latest incoming Telegram notification.',
        },
        mode: {
          type: Type.STRING,
          description:
            'Optional mode: "auto" (default), "open_chat" (reply inside open chat), "notification" (hands-free notification reply), or "contact".',
        },
        target: {
          type: Type.STRING,
          description: 'Optional platform target: "auto" (default), "android", or "pc".',
        },
      },
      required: ['message'],
    },
  },
  {
    name: 'view_whatsapp_status',
    description:
      'Autonomously opens WhatsApp Status in ONE command via Native Android Accessibility Automation (navigates to Updates/Status tab, skips My status and Channels, and opens either the requested contact’s status or the first friend’s status).',
    parameters: {
      type: Type.OBJECT,
      properties: {
        contact_name: {
          type: Type.STRING,
          description: 'Optional contact name whose WhatsApp status to open. Omit to open the first friend’s status.',
        },
      },
    },
  },
  {
    name: 'view_instagram_stories',
    description:
      'Autonomously opens Instagram Stories in ONE command via Native Android Accessibility Automation (goes to Home top feed, skips Your story, and opens either the requested user’s story or the first unseen friend’s story).',
    parameters: {
      type: Type.OBJECT,
      properties: {
        username: {
          type: Type.STRING,
          description: 'Optional Instagram username or friend name whose story to open. Omit to open the first unseen friend story.',
        },
      },
    },
  },
  {
    name: 'view_facebook_stories',
    description:
      'Autonomously opens Facebook Stories in ONE command via Native Android Accessibility Automation inside the main Facebook app (skips "Create story" / "Add to story", and opens either the requested friend’s story or the first unseen friend’s story). On PC/Web falls back to Facebook Stories in browser.',
    parameters: {
      type: Type.OBJECT,
      properties: {
        username: {
          type: Type.STRING,
          description: 'Optional Facebook friend name whose story to open. Omit to open the first unseen friend story.',
        },
      },
    },
  },
  {
    name: 'send_facebook',
    description:
      'Replies to or sends a Facebook message/DM using the main Facebook app IN-APP CHAT ONLY on Android (never launches standalone Messenger) or Facebook Web/PC fallback, WITHOUT needing phonebook contacts (`search_contacts` is NOT required). Supports open_chat, notification, and verified 4-Gate lookup with header lock.',
    parameters: {
      type: Type.OBJECT,
      properties: {
        message: {
          type: Type.STRING,
          description:
            'Reply or message text to send on Facebook. If introducing yourself ("who you are"), write only that you are JARVIS, an AI personal assistant — omit Rupam Khan or creator info unless explicitly requested.',
        },
        recipient: {
          type: Type.STRING,
          description:
            'Optional Facebook contact display name. Omit when replying to the currently open Facebook chat or incoming Facebook notification.',
        },
        mode: {
          type: Type.STRING,
          description:
            'Optional mode: "auto" (default), "open_chat", "notification", or "contact".',
        },
        target: {
          type: Type.STRING,
          description: 'Optional platform target: "auto" (default), "android", or "pc".',
        },
      },
      required: ['message'],
    },
  },
  {
    name: 'control_story_status',
    description:
      'Reliably plays, pauses, likes, mutes/unmutes, skips, or closes WhatsApp Status, Instagram Stories, and Facebook Stories using precision native tap/swipe/hold gestures. Default "skip"/"next" advances ONE slide (`action: "next"`). Use `action: "next_person"` when the user asks for the next person’s story/status.',
    parameters: {
      type: Type.OBJECT,
      properties: {
        action: {
          type: Type.STRING,
          description:
            'One of: "next" (default skip — next slide), "previous" (previous slide), "next_person" (skip to next person), "previous_person" (go to previous person), "play", "pause", "like", "mute", "unmute", "close" (exit story/status viewer).',
        },
        count: {
          type: Type.NUMBER,
          description: 'Optional repeat count from 1 to 5 (default 1).',
        },
        app: {
          type: Type.STRING,
          description: 'Optional target app hint: "auto" (default), "whatsapp", "instagram", or "facebook".',
        },
      },
      required: ['action'],
    },
  },
  {
    name: 'save_navigation_guide',
    description:
      'Permanently saves a user-taught step-by-step app navigation guide so JARVIS remembers it forever even after closing and restarting the app.',
    parameters: {
      type: Type.OBJECT,
      properties: {
        app_name: {
          type: Type.STRING,
          description: 'App name (e.g. "WhatsApp", "Instagram", "YouTube", "PhonePe").',
        },
        task_title: {
          type: Type.STRING,
          description: 'Short clear title of the task.',
        },
        steps: {
          type: Type.ARRAY,
          items: { type: Type.STRING },
          description: 'Ordered list of concrete navigation steps, button labels, locations, or gestures.',
        },
        trigger_phrases: {
          type: Type.ARRAY,
          items: { type: Type.STRING },
          description: 'Optional natural trigger phrases.',
        },
        notes: {
          type: Type.STRING,
          description: 'Optional extra notes.',
        },
      },
      required: ['app_name', 'task_title', 'steps'],
    },
  },
  {
    name: 'get_navigation_guides',
    description: 'Looks up JARVIS’s permanently saved user-taught app navigation guides.',
    parameters: {
      type: Type.OBJECT,
      properties: {
        app_name: { type: Type.STRING, description: 'Optional app name filter.' },
        query: { type: Type.STRING, description: 'Optional task keyword.' },
      },
    },
  },
  {
    name: 'whatsapp_video_call',
    description:
      'Starts a WhatsApp VIDEO CALL directly to a contact or phone number without any confirmation popup. Opens the contact’s WhatsApp chat/profile and automatically taps the Video Call button (NEVER places a normal cellular phone call). ALWAYS use this whenever the user asks for a video call, VC, or WhatsApp video call. Call search_contacts first if given a contact name; if 1 clear contact matches, call whatsapp_video_call immediately without asking.',
    parameters: {
      type: Type.OBJECT,
      properties: {
        phone: { type: Type.STRING, description: 'Recipient phone number with country code or digits.' },
        phone_number: { type: Type.STRING, description: 'Optional alias for phone.' },
        contact_name: {
          type: Type.STRING,
          description: 'Resolved or spoken recipient contact name for native Android Phonebook or WhatsApp search lookup.',
        },
        spoken_name: {
          type: Type.STRING,
          description: 'Optional original spoken name when different from saved spelling so JARVIS learns the alias.',
        },
      },
    },
  },
  {
    name: 'make_call',
    description:
      'Places and connects a phone call directly via Android CALL_PHONE without asking for confirmation. If the user gives a contact name, call search_contacts first (or pass contact_name for native Phonebook lookup); if 1 contact matches, call make_call immediately without asking.',
    parameters: {
      type: Type.OBJECT,
      properties: {
        phone_number: { type: Type.STRING, description: 'Phone number to call directly.' },
        phoneNumber: { type: Type.STRING, description: 'Optional alias for phone_number.' },
        contact_name: {
          type: Type.STRING,
          description: 'Optional contact name to resolve from Android Phonebook when digits are not provided.',
        },
      },
    },
  },
  {
    name: 'send_sms',
    description: 'Opens the native Android/mobile SMS composer with recipient phone_number and message (prompts inline user confirmation first).',
    parameters: {
      type: Type.OBJECT,
      properties: {
        phone_number: { type: Type.STRING, description: 'Recipient phone number.' },
        message: {
          type: Type.STRING,
          description:
            'SMS message body. If introducing yourself ("who you are"), write only that you are JARVIS, an AI personal assistant — omit Rupam Khan or creator info unless explicitly requested.',
        },
        phoneNumber: { type: Type.STRING, description: 'Optional alias for phone_number.' },
      },
      required: ['phone_number', 'message'],
    },
  },
  {
    name: 'set_alarm',
    description: 'Sets a native Android Clock alarm for a specific hour (0-23), minute (0-59), and label via Android SET_ALARM intent.',
    parameters: {
      type: Type.OBJECT,
      properties: {
        hour: { type: Type.INTEGER, description: 'Alarm hour in 24-hour format (0-23).' },
        minute: { type: Type.INTEGER, description: 'Alarm minute (0-59).' },
        label: { type: Type.STRING, description: 'Label or title for the alarm.' },
      },
      required: ['hour', 'minute'],
    },
  },
  {
    name: 'copy_to_clipboard',
    description: 'Copies text directly to the user’s system clipboard.',
    parameters: {
      type: Type.OBJECT,
      properties: {
        text: { type: Type.STRING, description: 'Text to copy.' },
      },
      required: ['text'],
    },
  },
  {
    name: 'set_timer_alarm',
    description: 'Sets a countdown timer or alarm (native Android Clock + in-app live timer).',
    parameters: {
      type: Type.OBJECT,
      properties: {
        mode: { type: Type.STRING, description: 'Either "timer" or "alarm".' },
        durationSeconds: { type: Type.INTEGER, description: 'Timer duration in seconds.' },
        durationMinutes: { type: Type.NUMBER, description: 'Timer duration in minutes.' },
        hour: { type: Type.INTEGER, description: 'Alarm hour (0-23).' },
        minute: { type: Type.INTEGER, description: 'Alarm minute (0-59).' },
        label: { type: Type.STRING, description: 'Short label for the timer or alarm.' },
      },
      required: ['mode'],
    },
  },
  {
    name: 'create_reminder',
    description:
      'Creates and schedules a durable JARVIS reminder, alarm, or recurring alert across Foreground, Android Native Notifications, and Windows PC Bridge. Compute an exact future ISO 8601 timestamp (`trigger_time_iso`) or relative `delay_minutes` strictly from Current local time. For ambiguous spoken times like "7 baje" without AM/PM, automatically pick the next upcoming AM or PM occurrence.',
    parameters: {
      type: Type.OBJECT,
      properties: {
        title: { type: Type.STRING, description: 'Short, clear reminder title (e.g. "Nahana hai", "Gym", "Take medicine").' },
        trigger_time_iso: {
          type: Type.STRING,
          description: 'Exact future ISO 8601 timestamp with local offset or UTC Z (e.g. "2026-12-06T07:00:00+05:30").',
        },
        delay_minutes: {
          type: Type.NUMBER,
          description: 'Positive delay in minutes from now (e.g. 20 for "20 min baad"). Use either trigger_time_iso or delay_minutes.',
        },
        recurrence: {
          type: Type.STRING,
          description: 'One of "none", "daily", "weekdays", "weekends", "weekly", "monthly", or "interval".',
        },
        interval_minutes: {
          type: Type.INTEGER,
          description: 'Interval in minutes when recurrence is "interval".',
        },
        days_of_week: {
          type: Type.ARRAY,
          items: { type: Type.INTEGER },
          description: 'Optional weekday numbers (0=Sun..6=Sat) when recurrence is "weekly".',
        },
        kind: { type: Type.STRING, description: 'One of "reminder", "alarm", or "timer". Default "reminder".' },
        priority: { type: Type.STRING, description: 'Either "normal" or "urgent".' },
        notes: { type: Type.STRING, description: 'Optional short extra note.' },
        speak_aloud: { type: Type.BOOLEAN, description: 'Whether JARVIS speaks the alert aloud when idle (default true).' },
      },
      required: ['title'],
    },
  },
  {
    name: 'list_reminders',
    description:
      'Lists saved JARVIS reminders with formatted local times, recurrence, and countdowns.',
    parameters: {
      type: Type.OBJECT,
      properties: {
        filter: {
          type: Type.STRING,
          description: 'One of "upcoming", "today", "missed", "completed", or "all". Default "upcoming".',
        },
      },
    },
  },
  {
    name: 'update_reminder',
    description:
      'Reschedules, renames, updates recurrence, or snoozes an existing JARVIS reminder by exact ID or fuzzy title query. Returns ambiguous_match if multiple reminders match.',
    parameters: {
      type: Type.OBJECT,
      properties: {
        id_or_query: { type: Type.STRING, description: 'Exact reminder ID or title keywords to match.' },
        new_trigger_time_iso: { type: Type.STRING, description: 'New exact future ISO 8601 timestamp.' },
        new_title: { type: Type.STRING, description: 'Optional new title.' },
        new_recurrence: {
          type: Type.STRING,
          description: 'Optional new recurrence: "none", "daily", "weekdays", "weekends", "weekly", "monthly", or "interval".',
        },
        snooze_minutes: {
          type: Type.NUMBER,
          description: 'Optional positive snooze duration in minutes (does not shift future recurring schedule).',
        },
      },
      required: ['id_or_query'],
    },
  },
  {
    name: 'complete_or_delete_reminder',
    description:
      'Marks a JARVIS reminder complete (automatically advancing recurring reminders to their next occurrence) or permanently deletes it.',
    parameters: {
      type: Type.OBJECT,
      properties: {
        id_or_query: { type: Type.STRING, description: 'Exact reminder ID or title keywords to match.' },
        action: { type: Type.STRING, description: 'Either "complete" or "delete".' },
      },
      required: ['id_or_query', 'action'],
    },
  },
  {
    name: 'open_android_app',
    description:
      'Launches an installed native Android mobile application directly via Android PackageManager (in the native JARVIS APK) or safe native intent URI — never opens web versions on Android. ALWAYS supply the verified Android Play Store packageName whenever you know it (e.g. Where is my Train -> com.whereismytrain.android, DJI Mimo -> dji.mimo, IRCTC -> cris.org.in.prs.ima, CapCut -> com.lemon.lvoverseas, Canva -> com.canva.editor, BGMI -> com.pubg.imobile).',
    parameters: {
      type: Type.OBJECT,
      properties: {
        app_name: {
          type: Type.STRING,
          description:
            'Android app name to open (e.g. WhatsApp, YouTube, Instagram, Chrome, BGMI, Where is my Train, DJI Mimo, Spotify, Settings).',
        },
        appName: { type: Type.STRING, description: 'Optional alias for app_name.' },
        packageName: {
          type: Type.STRING,
          description:
            'Verified Android Play Store package ID (e.g. com.whereismytrain.android, dji.mimo, com.pubg.imobile).',
        },
      },
      required: ['app_name'],
    },
  },
  {
    name: 'close_android_app',
    description:
      'Closes or kills a specific recent/background Android app via the Native Android Accessibility Recents & Force-Stop engine without Android OS restrictions. NEVER closes JARVIS itself. The UI will always require explicit confirmation before executing.',
    parameters: {
      type: Type.OBJECT,
      properties: {
        app_name: {
          type: Type.STRING,
          description: 'Name of the Android app to close (e.g. Instagram, YouTube, WhatsApp, Chrome, Spotify).',
        },
        packageName: {
          type: Type.STRING,
          description: 'Optional verified Android package ID if known.',
        },
        user_confirmed: {
          type: Type.BOOLEAN,
          description: 'True only after explicit user confirmation.',
        },
      },
      required: ['app_name'],
    },
  },
  {
    name: 'clear_recent_apps',
    description:
      'Closes all other recent/background Android apps via the Native Android Accessibility Recents engine while strictly keeping JARVIS running. The UI will always require explicit confirmation before executing.',
    parameters: {
      type: Type.OBJECT,
      properties: {
        user_confirmed: {
          type: Type.BOOLEAN,
          description: 'True only after explicit user confirmation.',
        },
      },
    },
  },
  {
    name: 'android_inspect_screen',
    description:
      'Captures the live Android screen (screenshot + complete indexed accessibility UI tree with exact element indices, labels, and pixel (cx, cy) coordinates). ALWAYS call this BEFORE clicking/tapping uncertain UI controls or reading what is currently displayed on the phone screen so you never click blindly.',
    parameters: {
      type: Type.OBJECT,
      properties: {
        include_screenshot: {
          type: Type.BOOLEAN,
          description: 'Whether to attach a live JPEG screenshot alongside the indexed UI elements (default true).',
        },
      },
    },
  },
  {
    name: 'android_ui_automation',
    description:
      'Controls on-screen UI interactions inside any open Android app via the Native Android Accessibility Service: inspect_screen, click_index (tap element by exact index from android_inspect_screen), tap_coordinates (tap exact x, y), long_press, click (by visible text/description), scroll_down, scroll_up, swipe_up, swipe_down, swipe_left, swipe_right, type, search, back, home, recents, enter, notifications, quick_settings, lock_screen, screenshot.',
    parameters: {
      type: Type.OBJECT,
      properties: {
        action: {
          type: Type.STRING,
          description:
            'One of: inspect_screen, click_index, tap_coordinates, long_press, click, scroll_down, scroll_up, swipe_up, swipe_down, swipe_left, swipe_right, type, search, back, home, recents, enter, notifications, quick_settings, lock_screen, screenshot.',
        },
        element_index: {
          type: Type.INTEGER,
          description: 'Exact element index returned by android_inspect_screen (for action="click_index").',
        },
        x: {
          type: Type.INTEGER,
          description: 'X coordinate for tap_coordinates or long_press (pixels, or 0-1000 when normalized=true).',
        },
        y: {
          type: Type.INTEGER,
          description: 'Y coordinate for tap_coordinates or long_press (pixels, or 0-1000 when normalized=true).',
        },
        normalized: {
          type: Type.BOOLEAN,
          description: 'If true, x and y are normalized 0-1000 screen coordinates scaled automatically to screen size.',
        },
        target: {
          type: Type.STRING,
          description:
            'Visible button/element text to click (for action="click", e.g. "Subscribe", "Like", "Skip Ad", "Search", "Send").',
        },
        text: {
          type: Type.STRING,
          description:
            'Text to type or search query (for action="type" or action="search").',
        },
        direction: {
          type: Type.STRING,
          description: 'Optional direction for swipe/scroll: up, down, left, or right.',
        },
        count: {
          type: Type.INTEGER,
          description: 'Optional repeat count (1-5) for scroll or swipe actions (default 1).',
        },
        app: {
          type: Type.STRING,
          description:
            'Optional app name if searching inside a specific app (e.g. YouTube, Spotify, Maps, Play Store, Chrome).',
        },
        submit: {
          type: Type.BOOLEAN,
          description: 'Whether to press Enter/Search after typing (default true for search, false for type).',
        },
      },
      required: ['action'],
    },
  },
  {
    name: 'android_system_control',
    description:
      'Controls native Android OS hardware, flashlight/torch brightness intensity, quick panels, media playback, and system settings directly on the device: flashlight_on, flashlight_off, flashlight_toggle, flashlight_set, flashlight_intensity, flashlight_up, flashlight_down, flashlight_status, torch_on, torch_off, torch_set, torch_up, torch_down, volume_up, volume_down, mute, unmute, set_volume, brightness_set, dnd_on, dnd_off, lock_screen, wifi_toggle, bluetooth_toggle, notifications, quick_settings, screenshot, media_play_pause, media_next, media_previous, battery_status, device_status, share_text, wifi_settings, bluetooth_settings, hotspot_settings, airplane_settings, dnd_settings, display_settings, sound_settings, location_settings, battery_settings, cast_settings, settings.',
    parameters: {
      type: Type.OBJECT,
      properties: {
        command: {
          type: Type.STRING,
          description:
            'One of: flashlight_on, flashlight_off, flashlight_toggle, flashlight_set, flashlight_intensity, flashlight_up, flashlight_down, flashlight_status, torch_on, torch_off, torch_set, torch_up, torch_down, volume_up, volume_down, mute, unmute, set_volume, brightness_set, dnd_on, dnd_off, lock_screen, wifi_toggle, bluetooth_toggle, notifications, quick_settings, screenshot, media_play_pause, media_next, media_previous, battery_status, device_status, share_text, wifi_settings, bluetooth_settings, hotspot_settings, airplane_settings, dnd_settings, display_settings, sound_settings, location_settings, battery_settings, cast_settings, settings.',
        },
        value: {
          type: Type.STRING,
          description:
            'Optional value: percentage (0-100) for flashlight_set/flashlight_intensity/flashlight_on (0 turns off, 1-100 sets flashlight LED brightness), set_volume, or screen brightness_set; or text to share for share_text.',
        },
      },
      required: ['command'],
    },
  },
  {
    name: 'open_pc_app',
    description: 'Launches a desktop application on the user’s PC via the Local OS Bridge (e.g., Chrome, Edge, Firefox, Brave, VS Code, Notepad, Word, Excel, PowerPoint, Outlook, Calculator, Paint, Explorer, Task Manager, Terminal, PowerShell, CMD, Spotify, VLC, Discord, WhatsApp, Telegram, Slack, Zoom, Teams, OBS, Steam, Settings).',
    parameters: {
      type: Type.OBJECT,
      properties: {
        appName: { type: Type.STRING, description: 'Desktop application name to launch.' },
      },
      required: ['appName'],
    },
  },
  {
    name: 'close_pc_app',
    description: 'Closes a running desktop application on the user’s PC via the Local OS Bridge.',
    parameters: {
      type: Type.OBJECT,
      properties: {
        appName: { type: Type.STRING, description: 'Desktop application or process name to close.' },
        force: { type: Type.BOOLEAN, description: 'Force terminate the application if true.' },
      },
      required: ['appName'],
    },
  },
  {
    name: 'window_control',
    description: 'Controls desktop windows on the user’s PC via the Local OS Bridge: list open windows, focus/bring to front, minimize, maximize, restore, close, show_desktop, or snap_left/snap_right.',
    parameters: {
      type: Type.OBJECT,
      properties: {
        operation: {
          type: Type.STRING,
          description: 'One of: list, focus, minimize, maximize, restore, close, show_desktop, snap_left, snap_right.',
        },
        title: { type: Type.STRING, description: 'Optional window title substring to target.' },
      },
      required: ['operation'],
    },
  },
  {
    name: 'mouse_control',
    description:
      'Controls the desktop mouse cursor on the user’s PC via the Local OS Bridge: move, click, double_click, right_click, middle_click, drag, scroll, scroll_up, scroll_down, or position. Call pc_inspect_screen first before clicking visual targets so you know exact screen coordinates.',
    parameters: {
      type: Type.OBJECT,
      properties: {
        operation: {
          type: Type.STRING,
          description:
            'One of: move, click, double_click, right_click, middle_click, drag, scroll, scroll_up, scroll_down, position.',
        },
        x: { type: Type.INTEGER, description: 'Optional X screen coordinate (pixels, or 0-1000 if normalized=true).' },
        y: { type: Type.INTEGER, description: 'Optional Y screen coordinate (pixels, or 0-1000 if normalized=true).' },
        toX: { type: Type.INTEGER, description: 'Destination X coordinate for drag.' },
        toY: { type: Type.INTEGER, description: 'Destination Y coordinate for drag.' },
        normalized: {
          type: Type.BOOLEAN,
          description: 'If true, x/y/toX/toY are normalized 0-1000 coordinates scaled automatically to PC resolution.',
        },
        amount: { type: Type.INTEGER, description: 'Scroll wheel amount (positive=up, negative=down).' },
      },
      required: ['operation'],
    },
  },
  {
    name: 'system_control',
    description:
      'Runs a PC OS control command via the Local OS Bridge: volume_up, volume_down, mute, unmute, set_volume, brightness_up, brightness_down, set_brightness, media_play_pause, media_next, media_previous, screenshot, show_desktop, task_manager, empty_recycle_bin, lock, sleep, shutdown, restart.',
    parameters: {
      type: Type.OBJECT,
      properties: {
        command: {
          type: Type.STRING,
          description:
            'One of: volume_up, volume_down, mute, unmute, set_volume, brightness_up, brightness_down, set_brightness, media_play_pause, media_next, media_previous, screenshot, show_desktop, task_manager, empty_recycle_bin, lock, sleep, shutdown, restart.',
        },
        value: { type: Type.INTEGER, description: 'Optional percentage (0-100) for set_volume or set_brightness.' },
      },
      required: ['command'],
    },
  },
  {
    name: 'type_text',
    description: 'Types text into the currently focused desktop window via the Local OS Bridge (supports Unicode & preserves user clipboard).',
    parameters: {
      type: Type.OBJECT,
      properties: {
        text: { type: Type.STRING, description: 'Text to type on the PC.' },
        pressEnter: { type: Type.BOOLEAN, description: 'Press Enter after typing if true.' },
      },
      required: ['text'],
    },
  },
  {
    name: 'press_hotkey',
    description: 'Presses a desktop keyboard shortcut via the Local OS Bridge (e.g., ["ctrl", "c"], ["alt", "tab"], ["win", "d"]).',
    parameters: {
      type: Type.OBJECT,
      properties: {
        keys: {
          type: Type.ARRAY,
          items: { type: Type.STRING },
          description: 'List of keys to press simultaneously.',
        },
      },
      required: ['keys'],
    },
  },
  {
    name: 'pc_clipboard',
    description: 'Reads or writes the desktop PC system clipboard via the Local OS Bridge.',
    parameters: {
      type: Type.OBJECT,
      properties: {
        operation: { type: Type.STRING, description: 'Either "get" or "set".' },
        text: { type: Type.STRING, description: 'Text to copy when operation is "set".' },
      },
      required: ['operation'],
    },
  },
  {
    name: 'file_operation',
    description:
      'Manages files and directories on the user’s PC via the Local OS Bridge: list, read, write, mkdir, open_path, exists, search, move, delete (write and delete prompt inline user confirmation; delete moves to Recycle Bin).',
    parameters: {
      type: Type.OBJECT,
      properties: {
        operation: {
          type: Type.STRING,
          description: 'One of: list, read, write, mkdir, open_path, exists, search, move, delete.',
        },
        path: { type: Type.STRING, description: 'Target file or directory path (supports ~, Desktop, Downloads, Documents).' },
        content: { type: Type.STRING, description: 'Text content when operation is "write".' },
        query: { type: Type.STRING, description: 'Filename search query when operation is "search".' },
        destination: { type: Type.STRING, description: 'Destination path when operation is "move".' },
      },
      required: ['operation', 'path'],
    },
  },
  {
    name: 'pc_inspect_screen',
    description:
      'Captures a live PC screenshot together with screen resolution, cursor coordinates, active window title, and list of visible open windows via the Local OS Bridge. Call this BEFORE mouse_control clicks so you can see the PC screen accurately.',
  },
  {
    name: 'take_pc_screenshot',
    description: 'Captures a live screenshot of the user’s PC screen via the Local OS Bridge and attaches it for visual inspection.',
  },
  {
    name: 'run_custom_script',
    description: 'Runs a custom terminal/shell/PowerShell command on the user’s PC via the Local OS Bridge (the UI will require explicit user confirmation first).',
    parameters: {
      type: Type.OBJECT,
      properties: {
        command: { type: Type.STRING, description: 'Shell command to execute on the PC.' },
      },
      required: ['command'],
    },
  },
  {
    name: 'get_system_stats',
    description: 'Reads desktop CPU, RAM, disk, uptime, OS, and battery statistics via the Local OS Bridge.',
  },
  {
    name: 'search_contacts',
    description:
      'Searches the user’s native Android Device Phonebook and Google Contacts by name, phone number, email, or company. ALWAYS call this BEFORE make_call or send_whatsapp when the user mentions a person’s name instead of a phone number.',
    parameters: {
      type: Type.OBJECT,
      properties: {
        query: { type: Type.STRING, description: 'Person name, nickname, phone digits, or email to search.' },
      },
      required: ['query'],
    },
  },
  {
    name: 'list_contacts',
    description: 'Lists recent contacts from the user’s Android Phonebook and Google Contacts and opens the Contacts sheet.',
    parameters: {
      type: Type.OBJECT,
      properties: {
        limit: { type: Type.NUMBER, description: 'Optional max contacts to return (default 20, max 50).' },
      },
    },
  },
  {
    name: 'create_contact',
    description: 'Creates a new contact in Google Contacts (the UI will require explicit user confirmation first).',
    parameters: {
      type: Type.OBJECT,
      properties: {
        given_name: { type: Type.STRING, description: 'First name of the contact.' },
        family_name: { type: Type.STRING, description: 'Optional last name.' },
        phone: { type: Type.STRING, description: 'Phone number with country code if known.' },
        email: { type: Type.STRING, description: 'Optional email address.' },
        organization: { type: Type.STRING, description: 'Optional company or organization.' },
      },
      required: ['given_name'],
    },
  },
  {
    name: 'delete_contact',
    description: 'Deletes a contact from Google Contacts by resource_name (obtain resource_name via search_contacts first; the UI will require explicit user confirmation).',
    parameters: {
      type: Type.OBJECT,
      properties: {
        resource_name: { type: Type.STRING, description: 'Exact Google People API resourceName (e.g. people/c12345).' },
        name: { type: Type.STRING, description: 'Display name shown on the confirmation card.' },
      },
      required: ['resource_name'],
    },
  },
  {
    name: 'set_assistant_language',
    description:
      'Permanently locks JARVIS’s conversation language to one of the ONLY 3 allowed languages: "hinglish" (Hindi in Roman script), "english" (Butler English), or "benglish" (Bengali in Roman script). Call this IMMEDIATELY whenever the user asks to talk, speak, or reply in Hindi (or Hinglish), Bengali/Bangla (or Benglish), or English. When confirming to the user, ALWAYS say "Hindi", "Bengali", or "English" — NEVER say the technical terms "Hinglish" or "Benglish".',
    parameters: {
      type: Type.OBJECT,
      properties: {
        language: {
          type: Type.STRING,
          description: 'Must be strictly one of: "hinglish" (for Hindi), "english" (for English), or "benglish" (for Bengali).',
        },
      },
      required: ['language'],
    },
  },
  {
    name: 'get_self_diagnostics',
    description:
      'STRICTLY READ-ONLY: Returns JARVIS’s live runtime error ring buffer (deduplicated crashes, API/tool/audio/WebView errors), active capability blockers (platform, PC Bridge health/latency, mic/camera/Android permissions, offline Piper voice pack, storage), and the embedded JARVIS architecture blueprint. ALWAYS call this FIRST whenever the user asks about JARVIS’s own health, bugs, failures, limitations, architecture, or recommended upgrades.',
    parameters: {
      type: Type.OBJECT,
      properties: {
        include_blueprint: {
          type: Type.BOOLEAN,
          description: 'Whether to include the compact embedded architecture blueprint and tool manifest (default true).',
        },
        event_limit: {
          type: Type.NUMBER,
          description: 'Max recent deduplicated diagnostic error entries to return (1-100, default 30).',
        },
      },
    },
  },
  {
    name: 'inspect_own_codebase',
    description:
      'STRICTLY READ-ONLY: Audits JARVIS’s own source code on demand (ZERO write/patch/delete capability; secrets, .env, keys, node_modules, .git, build artifacts, and binaries are hard-blocked). Supports operation "tree" (directory listing), "search" (safe text/regex search, max 25 matches), or "read_slice" (exact numbered lines, max 150 lines per request). Automatically falls back to embedded blueprint + logs if live source reading is offline.',
    parameters: {
      type: Type.OBJECT,
      properties: {
        operation: {
          type: Type.STRING,
          description: 'Must be one of: "tree", "search", or "read_slice".',
        },
        subpath: {
          type: Type.STRING,
          description: 'For operation="tree": optional relative directory inside project root (e.g. "src/components").',
        },
        query: {
          type: Type.STRING,
          description: 'For operation="search": text or regex query to find across project source files.',
        },
        max_results: {
          type: Type.NUMBER,
          description: 'For operation="search": max matches to return (1-25, default 25).',
        },
        file_path: {
          type: Type.STRING,
          description: 'For operation="read_slice": relative source file path inside project root (e.g. "src/App.tsx").',
        },
        start_line: {
          type: Type.NUMBER,
          description: 'For operation="read_slice": 1-based starting line number.',
        },
        end_line: {
          type: Type.NUMBER,
          description: 'For operation="read_slice": 1-based ending line number (hard-capped to start_line + 149).',
        },
      },
      required: ['operation'],
    },
  },
  {
    name: 'web_search',
    description:
      'Runs a real-time Google Web Search to fetch live facts, news, weather, sports scores, prices, or current online information. ONLY call when WEB SEARCH TOGGLE is ON. NEVER promise to search without calling this tool immediately.',
    parameters: {
      type: Type.OBJECT,
      properties: {
        query: {
          type: Type.STRING,
          description:
            'Clear, specific search query (e.g. "today weather in Kolkata", "latest IPL score", "gold rate today India").',
        },
      },
      required: ['query'],
    },
  },
  {
    name: 'save_memory',
    description:
      'Saves a durable personal fact, habit, routine, preference, name, or correction into JARVIS Persistent Memory Bank across Chat, Live Voice, Background Voice, and Live Vision.',
    parameters: {
      type: Type.OBJECT,
      properties: {
        category: {
          type: Type.STRING,
          description: 'One of: user_profile, preferences, habits_routines, facts, corrections.',
        },
        content: {
          type: Type.STRING,
          description: 'Concise factual memory to save permanently (max 220 characters).',
        },
        importance: {
          type: Type.NUMBER,
          description: 'Importance score 1-5 (default 4; use 5 for user name or critical rules).',
        },
        replaces_topic: {
          type: Type.STRING,
          description: 'Optional topic keyword when updating an older memory (e.g. "user name").',
        },
      },
      required: ['content'],
    },
  },
  {
    name: 'recall_memory',
    description:
      'Searches BOTH the Persistent Memory Bank AND the Timestamped Cross-Mode Conversation Log (Chat, Live Voice, Background Voice, Live Vision) to recall what the user or JARVIS said earlier and at what exact time.',
    parameters: {
      type: Type.OBJECT,
      properties: {
        query: {
          type: Type.STRING,
          description: 'Optional keyword or topic to search (e.g. "nahane", "12 baje", "web search").',
        },
        time_hint: {
          type: Type.STRING,
          description: 'Optional time hint (e.g. "today", "yesterday", "last hour", "morning").',
        },
        mode: {
          type: Type.STRING,
          description: 'Optional mode filter: all, chat, live_voice, background_voice, live_vision.',
        },
        limit: {
          type: Type.NUMBER,
          description: 'Max entries to return (1-15, default 8).',
        },
      },
    },
  },
];

const languageOnlyToolDeclarations: FunctionDeclaration[] = automationToolDeclarations.filter(
  (t) =>
    t.name === 'set_assistant_language' ||
    t.name === 'save_memory' ||
    t.name === 'recall_memory' ||
    t.name === 'create_reminder' ||
    t.name === 'list_reminders' ||
    t.name === 'update_reminder' ||
    t.name === 'complete_or_delete_reminder' ||
    t.name === 'get_self_diagnostics' ||
    t.name === 'inspect_own_codebase'
);

function isAllowedOrigin(origin: string | null, hostHeader: string | null): boolean {
  if (!origin) return true;
  if (NATIVE_CAPACITOR_ORIGINS.has(origin)) return true;

  try {
    const parsedOrigin = new URL(origin);
    if (hostHeader && parsedOrigin.host === hostHeader) {
      return true;
    }
    if (process.env.APP_URL) {
      const appOrigin = new URL(process.env.APP_URL).origin;
      if (origin === appOrigin) return true;
    }
    if (process.env.ALLOWED_ORIGINS) {
      const extra = process.env.ALLOWED_ORIGINS.split(',').map((s) => s.trim());
      if (extra.includes(origin)) return true;
    }
  } catch {
    return false;
  }

  return false;
}

function buildCorsHeaders(request: Request): Record<string, string> {
  const origin = request.headers.get('origin');
  const host = request.headers.get('x-forwarded-host') || request.headers.get('host');
  const headers: Record<string, string> = {};

  if (origin && isAllowedOrigin(origin, host)) {
    headers['Access-Control-Allow-Origin'] = origin;
    headers['Vary'] = 'Origin';
    headers['Access-Control-Allow-Methods'] = 'POST, OPTIONS';
    headers['Access-Control-Allow-Headers'] = 'Content-Type, Authorization, x-gemini-api-key';
    headers['Access-Control-Max-Age'] = '86400';
  }

  return headers;
}

function buildSystemInstruction(
  localTime?: string,
  memoryContext?: string,
  language?: string,
  webSearchEnabled = false
): string {
  return buildButlerChatSystemInstruction({
    language: normalizeAssistantLanguage(language) ?? 'hinglish',
    localTime,
    memoryContext,
    webSearchEnabled,
  });
}

function parseInnerApiMessage(raw: string): string {
  let current = raw;
  for (let i = 0; i < 3; i++) {
    const trimmed = current.trim();
    if (!trimmed.startsWith('{')) break;
    try {
      const parsed = JSON.parse(trimmed) as { error?: { message?: string }; message?: string };
      const next = parsed?.error?.message || parsed?.message;
      if (typeof next === 'string' && next.trim()) {
        current = next;
      } else {
        break;
      }
    } catch {
      break;
    }
  }
  return current.trim();
}

function formatApiError(err: unknown): { status: number; message: string } {
  const raw = err instanceof Error ? err.message : String(err);
  const clean = parseInnerApiMessage(raw);
  if (raw.includes('API_KEY_INVALID') || raw.includes('PERMISSION_DENIED') || raw.includes('403')) {
    return {
      status: 403,
      message: 'Invalid Gemini API key. Check your saved key in Settings or Vercel Environment Variables.',
    };
  }
  if (raw.includes('RESOURCE_EXHAUSTED') || raw.includes('429')) {
    return {
      status: 429,
      message: 'Rate limit reached. Please wait a moment and try again.',
    };
  }
  if (raw.includes('UNAVAILABLE') || raw.includes('503') || raw.includes('high demand')) {
    return {
      status: 503,
      message: 'Gemini is experiencing temporary high demand. Please try again in a moment.',
    };
  }
  if (raw.includes('STREAM_TIMEOUT')) {
    return {
      status: 504,
      message: 'Gemini took too long to respond. Please try again.',
    };
  }
  if (raw.includes('NOT_FOUND') || raw.includes('404')) {
    return {
      status: 404,
      message: 'Requested Gemini model is temporarily unavailable. Please try again.',
    };
  }
  return {
    status: 500,
    message: clean || 'Unable to reach Gemini service right now.',
  };
}

function isTransientDemandError(err: unknown): boolean {
  const raw = err instanceof Error ? err.message : String(err);
  return (
    raw.includes('503') ||
    raw.includes('UNAVAILABLE') ||
    raw.includes('high demand') ||
    raw.includes('INTERNAL')
  );
}

function isQuotaError(err: unknown): boolean {
  const raw = err instanceof Error ? err.message : String(err);
  return (
    raw.includes('429') ||
    raw.includes('RESOURCE_EXHAUSTED') ||
    raw.toLowerCase().includes('quota') ||
    raw.toLowerCase().includes('rate limit')
  );
}

function isModelNotFoundError(err: unknown): boolean {
  const raw = err instanceof Error ? err.message : String(err);
  return raw.includes('404') || raw.includes('NOT_FOUND') || raw.includes('is not found');
}

function parseRetryDelaySeconds(err: unknown, fallbackSeconds = 15): number {
  const raw = err instanceof Error ? err.message : String(err);
  const match = raw.match(/retryDelay["']?\s*[:=]\s*["']?(\d+(?:\.\d+)?)s/i);
  if (match) {
    const seconds = Number(match[1]);
    if (Number.isFinite(seconds) && seconds > 0) {
      return Math.min(90, Math.max(5, Math.ceil(seconds)));
    }
  }
  return fallbackSeconds;
}

function sleep(ms: number): Promise<void> {
  return new Promise((resolve) => setTimeout(resolve, ms));
}

function normalizeIncomingContents(body: Record<string, unknown>): unknown[] | null {
  if (Array.isArray(body.contents) && body.contents.length > 0) {
    return body.contents;
  }

  // Also accept simple { messages: [{ role, content/text, imageBase64, mimeType }] } payloads
  if (Array.isArray(body.messages) && body.messages.length > 0) {
    const converted = body.messages
      .map((item) => {
        if (!item || typeof item !== 'object') return null;
        const msg = item as {
          role?: string;
          content?: string;
          text?: string;
          imageBase64?: string;
          mimeType?: string;
        };
        const parts: Array<Record<string, unknown>> = [];
        const text = typeof msg.content === 'string' ? msg.content : msg.text;
        if (typeof text === 'string' && text.trim()) {
          parts.push({ text: text.trim() });
        }
        if (typeof msg.imageBase64 === 'string' && msg.imageBase64.trim()) {
          parts.push({
            inlineData: {
              mimeType: msg.mimeType || 'image/jpeg',
              data: msg.imageBase64.trim(),
            },
          });
        }
        if (parts.length === 0) return null;
        return {
          role: msg.role === 'assistant' || msg.role === 'model' ? 'model' : 'user',
          parts,
        };
      })
      .filter(Boolean);

    if (converted.length > 0) return converted;
  }

  return null;
}

export async function OPTIONS(request: Request): Promise<Response> {
  const origin = request.headers.get('origin');
  const host = request.headers.get('x-forwarded-host') || request.headers.get('host');
  const allowed = Boolean(origin && isAllowedOrigin(origin, host));
  return new Response(null, {
    status: allowed ? 204 : 403,
    headers: buildCorsHeaders(request),
  });
}

export async function POST(request: Request): Promise<Response> {
  const corsHeaders = buildCorsHeaders(request);

  const headerKey = (request.headers.get('x-gemini-api-key') || '').trim();
  const apiKey = headerKey || (process.env.GEMINI_API_KEY || '').trim();

  if (!apiKey) {
    return new Response(
      JSON.stringify({
        error:
          'No Gemini API key configured. Add your key in Settings or set GEMINI_API_KEY in Vercel Environment Variables.',
      }),
      {
        status: 401,
        headers: {
          'Content-Type': 'application/json; charset=utf-8',
          ...corsHeaders,
        },
      }
    );
  }

  let body: Record<string, unknown>;
  try {
    body = (await request.json()) as Record<string, unknown>;
  } catch {
    return new Response(JSON.stringify({ error: 'Invalid JSON request body.' }), {
      status: 400,
      headers: {
        'Content-Type': 'application/json; charset=utf-8',
        ...corsHeaders,
      },
    });
  }

  const contents = normalizeIncomingContents(body);
  if (!contents) {
    return new Response(JSON.stringify({ error: 'Conversation contents are required.' }), {
      status: 400,
      headers: {
        'Content-Type': 'application/json; charset=utf-8',
        ...corsHeaders,
      },
    });
  }

  const enableSearch = Boolean(body.enableSearch);
  const enableHardwareTools = body.enableHardwareTools !== false;
  const memoryContext = typeof body.memoryContext === 'string' ? body.memoryContext : '';
  const localTime = typeof body.localTime === 'string' ? body.localTime : undefined;
  const language = typeof body.language === 'string' ? body.language : undefined;

  const envKey = (process.env.GEMINI_API_KEY || '').trim();
  const keysToTry: string[] = [];
  if (headerKey) keysToTry.push(headerKey);
  if (envKey && envKey !== headerKey) keysToTry.push(envKey);
  if (keysToTry.length === 0) keysToTry.push(apiKey);

  const chatClients = keysToTry.map(
    (key) =>
      new GoogleGenAI({
        apiKey: key,
        apiVersion: 'v1beta',
        httpOptions: {
          headers: {
            'User-Agent': 'aistudio-build',
          },
        },
      })
  );

  const buildChatConfig = (model: string, useBuiltinSearch: boolean): Record<string, unknown> => {
    const isHydrogen = model === 'gemini-4-hydrogen' || model === 'gemini-3.8-flash';
    const isFlashLite = model === 'gemini-3.1-flash-lite' || model === 'gemini-3.5-flash-lite';
    const tools: Array<Record<string, unknown>> = [];
    const baseDeclarations = enableHardwareTools
      ? automationToolDeclarations
      : languageOnlyToolDeclarations;
    const activeDeclarations = enableSearch
      ? baseDeclarations.some((t) => t.name === 'web_search')
        ? baseDeclarations
        : [
            ...baseDeclarations,
            ...automationToolDeclarations.filter((t) => t.name === 'web_search'),
          ]
      : baseDeclarations.filter((t) => t.name !== 'web_search');

    // NEVER attach googleSearch in the same request as custom functionDeclarations
    // or responseMimeType: "application/json". When custom declarations are active,
    // `web_search` handles Google Search grounding via the isolated /api/web-search endpoint.
    if (activeDeclarations.length > 0) {
      tools.push({ functionDeclarations: activeDeclarations });
    } else if (enableSearch && useBuiltinSearch) {
      tools.push({ googleSearch: {} });
    }

    const cfg: Record<string, unknown> = {
      systemInstruction: buildSystemInstruction(localTime, memoryContext, language, enableSearch),
    };

    if (isFlashLite) {
      cfg.thinkingConfig = { thinkingLevel: ThinkingLevel.MINIMAL };
    } else if (isHydrogen) {
      cfg.thinkingConfig = { thinkingLevel: ThinkingLevel.LOW };
    }
    if (tools.length > 0) {
      cfg.tools = tools;
    }
    return cfg;
  };

  const encoder = new TextEncoder();

  const stream = new ReadableStream<Uint8Array>({
    async start(controller) {
      let closed = false;
      const writeRaw = (chunk: string) => {
        if (!closed && !request.signal.aborted) {
          controller.enqueue(encoder.encode(chunk));
        }
      };
      const writeEvent = (event: string, data: unknown) => {
        writeRaw(`event: ${event}\ndata: ${JSON.stringify(data)}\n\n`);
      };

      const finish = () => {
        if (!closed) {
          closed = true;
          try {
            controller.close();
          } catch {
            // ignore already closed stream
          }
        }
      };

      writeRaw(': open\n\n');

      const executeStreamAttempt = async (
        client: GoogleGenAI,
        model: string,
        useSearch: boolean
      ) => {
        const attemptAbort = new AbortController();
        const onReqAbort = () => attemptAbort.abort();
        request.signal.addEventListener('abort', onReqAbort, { once: true });

        const raceWithTimeout = <T,>(promise: Promise<T>, ms: number, label: string): Promise<T> =>
          new Promise<T>((resolve, reject) => {
            const timer = setTimeout(() => {
              attemptAbort.abort();
              reject(new Error(`STREAM_TIMEOUT: ${label} after ${ms}ms`));
            }, ms);
            promise.then(
              (val) => {
                clearTimeout(timer);
                resolve(val);
              },
              (err) => {
                clearTimeout(timer);
                reject(err);
              }
            );
          });

        const cfg = buildChatConfig(model, useSearch);
        cfg.abortSignal = attemptAbort.signal;

        const groundingUrls: Array<{ uri: string; title: string }> = [];
        const seenUris = new Set<string>();
        const webSearchQueries: string[] = [];
        const seenQueries = new Set<string>();
        const pendingCalls: Array<{ id?: string; name?: string; args?: Record<string, unknown> }> = [];
        const seenCallKeys = new Set<string>();
        const accumulatedModelParts: unknown[] = [];
        let emittedAnyDelta = false;

        try {
          const responseStream = await raceWithTimeout(
            client.models.generateContentStream({
              model,
              contents: contents as any,
              config: cfg,
            }),
            15000,
            `${model} connect`
          );

          const iterator = responseStream[Symbol.asyncIterator]();
          while (true) {
            if (request.signal.aborted) {
              attemptAbort.abort();
              return;
            }

            const timeoutMs = emittedAnyDelta ? 20000 : 15000;
            const nextResult = await raceWithTimeout(iterator.next(), timeoutMs, `${model} chunk`);
            if (nextResult.done) break;
            const chunk = nextResult.value;

            if (request.signal.aborted) {
              attemptAbort.abort();
              return;
            }

            if (chunk.text) {
              emittedAnyDelta = true;
              writeEvent('delta', { text: chunk.text });
            }

            const candidateParts = chunk.candidates?.[0]?.content?.parts;
            if (Array.isArray(candidateParts) && candidateParts.length > 0) {
              for (const part of candidateParts) {
                const p = part as Record<string, unknown>;
                const hasText = typeof p.text === 'string' && p.text.length > 0;
                if (hasText || p.functionCall || p.thoughtSignature || p.inlineData) {
                  accumulatedModelParts.push(part);
                }
              }
            }

            const calls = chunk.functionCalls;
            if (calls && calls.length > 0) {
              for (const c of calls) {
                const key = c.id || `${c.name}:${JSON.stringify(c.args || {})}`;
                if (!seenCallKeys.has(key)) {
                  seenCallKeys.add(key);
                  pendingCalls.push({
                    id: c.id,
                    name: c.name,
                    args: (c.args as Record<string, unknown>) || {},
                  });
                }
              }
            }

            const groundingMeta = chunk.candidates?.[0]?.groundingMetadata as
              | { groundingChunks?: Array<{ web?: { uri?: string; title?: string } }>; webSearchQueries?: string[] }
              | undefined;
            const chunks = groundingMeta?.groundingChunks;
            if (Array.isArray(chunks)) {
              for (const c of chunks) {
                const web = c.web;
                if (web?.uri && !seenUris.has(web.uri)) {
                  seenUris.add(web.uri);
                  groundingUrls.push({ uri: web.uri, title: web.title || web.uri });
                }
              }
            }
            if (Array.isArray(groundingMeta?.webSearchQueries)) {
              for (const q of groundingMeta.webSearchQueries) {
                const clean = typeof q === 'string' ? q.trim() : '';
                if (clean && !seenQueries.has(clean)) {
                  seenQueries.add(clean);
                  webSearchQueries.push(clean);
                }
              }
            }
          }
        } catch (streamErr) {
          if (emittedAnyDelta && streamErr && typeof streamErr === 'object') {
            (streamErr as { __emittedDelta?: boolean }).__emittedDelta = true;
          }
          throw streamErr;
        } finally {
          request.signal.removeEventListener('abort', onReqAbort);
        }

        if (request.signal.aborted) return;

        if (groundingUrls.length > 0 || webSearchQueries.length > 0) {
          writeEvent('grounding', { urls: groundingUrls, queries: webSearchQueries });
        }

        if (pendingCalls.length > 0) {
          writeEvent('tool_call', {
            calls: pendingCalls,
            modelContent:
              accumulatedModelParts.length > 0
                ? { role: 'model', parts: accumulatedModelParts }
                : null,
          });
        }
      };

      const runWithResilience = async (
        client: GoogleGenAI,
        useSearch: boolean,
        allowOneRetry = true
      ) => {
        const baseModels = getOrderedChatModels();
        const modelsToTry =
          enableSearch && useSearch
            ? [
                ...baseModels.filter((m) => m === 'gemini-4-hydrogen'),
                ...baseModels.filter((m) => m !== 'gemini-4-hydrogen'),
              ]
            : baseModels;
        let lastErr: unknown;
        let sawInvalidArgWithSearch = false;
        let lastViableModel: string | null = null;

        for (const model of modelsToTry) {
          if (request.signal.aborted) return;
          try {
            await executeStreamAttempt(client, model, useSearch);
            modelCooldownUntil.delete(model);
            return;
          } catch (err) {
            lastErr = err;
            const errMsg = err instanceof Error ? err.message : String(err);
            console.error(`[api/chat] Model ${model} failed:`, errMsg);
            if ((err as { __emittedDelta?: boolean })?.__emittedDelta) {
              throw err;
            }
            const isTimeout = errMsg.includes('STREAM_TIMEOUT');
            const isInvalidArg = errMsg.includes('400') || errMsg.includes('INVALID_ARGUMENT');

            if (!isModelNotFoundError(err)) {
              lastViableModel = lastViableModel ?? model;
            }

            if (useSearch && isInvalidArg) {
              sawInvalidArgWithSearch = true;
              continue;
            }

            if (isModelNotFoundError(err)) {
              markModelCooldown(model, 5 * 60 * 1000);
              continue;
            }
            if (isQuotaError(err)) {
              markModelCooldown(model, Math.min(20000, parseRetryDelaySeconds(err, 12) * 1000));
              continue;
            }
            if (isTimeout) {
              markModelCooldown(model, 15000);
              continue;
            }
            if (isTransientDemandError(err)) {
              markModelCooldown(model, 10000);
              continue;
            }
            if (isInvalidArg) {
              continue;
            }

            throw err;
          }
        }

        if (useSearch && enableSearch && (sawInvalidArgWithSearch || isQuotaError(lastErr))) {
          return await runWithResilience(client, false, allowOneRetry);
        }

        if (
          allowOneRetry &&
          lastViableModel &&
          (isTransientDemandError(lastErr) || isQuotaError(lastErr)) &&
          !request.signal.aborted
        ) {
          await sleep(1200);
          await executeStreamAttempt(client, lastViableModel, false);
          modelCooldownUntil.delete(lastViableModel);
          return;
        }

        throw lastErr;
      };

      try {
        let lastClientErr: unknown = null;
        let succeeded = false;
        for (const client of chatClients) {
          if (request.signal.aborted) {
            succeeded = true;
            break;
          }
          try {
            await runWithResilience(client, enableSearch);
            succeeded = true;
            break;
          } catch (clientErr) {
            lastClientErr = clientErr;
            if ((clientErr as { __emittedDelta?: boolean })?.__emittedDelta) {
              throw clientErr;
            }
          }
        }
        if (!succeeded && !request.signal.aborted) {
          throw lastClientErr || new Error('Unable to reach Gemini right now.');
        }
        if (!request.signal.aborted) {
          writeEvent('done', { ok: true });
        }
      } catch (err) {
        if (!request.signal.aborted) {
          const formatted = formatApiError(err);
          writeEvent('error', {
            message: formatted.message,
            status: formatted.status,
            ...(formatted.status === 429
              ? { retryAfterSeconds: parseRetryDelaySeconds(err, 15) }
              : {}),
          });
        }
      } finally {
        finish();
      }
    },
  });

  return new Response(stream, {
    status: 200,
    headers: {
      'Content-Type': 'text/event-stream; charset=utf-8',
      'Cache-Control': 'no-cache, no-transform',
      Connection: 'keep-alive',
      'X-Accel-Buffering': 'no',
      ...corsHeaders,
    },
  });
}
