import {
  GoogleGenAI,
  Modality,
  StartSensitivity,
  ThinkingLevel,
  Type,
  type FunctionDeclaration,
  type LiveServerMessage,
} from '@google/genai';
import type { AssistantLanguage, ChatContentTurn, GroundingSource, ToolCallItem } from '../types';
import type { LearnedMemoryCandidate } from './memoryBank';
import {
  buildButlerChatSystemInstruction,
  buildButlerLiveSystemInstruction,
  getLockedAssistantLanguage,
} from './assistantPersonality';
import { buildRichLocalTimeContext } from './reminderStore';

const CHAT_MODEL_CHAIN = [
  'gemini-4-hydrogen',
  'gemini-3.1-flash-lite',
] as const;

const directModelCooldownUntil = new Map<string, number>();

function getOrderedDirectModels(): string[] {
  const now = Date.now();
  const ready: string[] = [];
  const cooling: string[] = [];
  for (const model of CHAT_MODEL_CHAIN) {
    const until = directModelCooldownUntil.get(model) ?? 0;
    if (until > now) cooling.push(model);
    else ready.push(model);
  }
  return [...ready, ...cooling];
}

function markDirectModelFailure(model: string, rawErr: string): void {
  if (rawErr.includes('404') || rawErr.includes('NOT_FOUND')) {
    directModelCooldownUntil.set(model, Date.now() + 10 * 60_000);
  } else if (rawErr.includes('429') || rawErr.includes('RESOURCE_EXHAUSTED')) {
    directModelCooldownUntil.set(model, Date.now() + parseDirectRetrySeconds(rawErr, 20) * 1000);
  } else if (rawErr.includes('503') || rawErr.includes('UNAVAILABLE')) {
    directModelCooldownUntil.set(model, Date.now() + 20_000);
  }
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
      'Sends or replies to a WhatsApp message directly and automatically via Native Android Automation without asking for confirmation. Supports phonetic/spelling-tolerant contact resolution (e.g. spoken "Prabhat" matching saved "Provat") AND direct in-place reply if a WhatsApp chat is already open on screen. Call search_contacts first when given a person’s name; when resolutionMode is "auto_proceed", call send_whatsapp immediately without asking.',
    parameters: {
      type: Type.OBJECT,
      properties: {
        phone: { type: Type.STRING, description: 'Recipient phone number with country code or digits.' },
        contact_name: {
          type: Type.STRING,
          description: 'Resolved or spoken recipient contact name for native Android Phonebook or WhatsApp search lookup.',
        },
        spoken_name: {
          type: Type.STRING,
          description: 'Optional original name spoken by the user (e.g. "Prabhat") when different from the saved contact spelling (e.g. "Provat") so JARVIS remembers the alias.',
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
      'Replies to or sends a Telegram message on BOTH Android Telegram and PC Telegram (Desktop/Web) without needing phonebook contacts (`search_contacts` is NOT required). When `recipient` is provided, JARVIS runs a strict 4-Gate verified lookup: (1) checks active open chat header, (2) scans and scrolls Main Chats preferring the most recent matching chat, (3) navigates to Telegram Contacts and scrolls across contacts if not in Main Chats, and (4) falls back to Telegram Personal Search ONLY (ignoring Global Search strangers/channels and message-text hits), then verifies the opened chat header before typing/sending. If multiple similar contacts tie (`status: "ambiguous"`), stop and ask the user which exact contact they meant. If no verified match is found (`status: "not_found"`), inform the user safely that no message was sent (NEVER claim it succeeded). Also supports `mode: "open_chat"` (omit `recipient`) and `mode: "notification"`. Set `target: "pc"` for PC/laptop Telegram.',
    parameters: {
      type: Type.OBJECT,
      properties: {
        message: {
          type: Type.STRING,
          description:
            'Reply or message text to send on Telegram. If introducing yourself ("who you are"), write only that you are JARVIS, an AI personal assistant — omit Rupam Khan or creator info unless explicitly requested.',
        },
        recipient: {
          type: Type.STRING,
          description:
            'Optional Telegram contact display name (verified against Main Chats first, then Telegram Contacts, then Safe Personal Search), @username, or phone number. Omit when replying to the currently open Telegram chat or latest incoming Telegram notification.',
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
      'Autonomously opens WhatsApp Status in ONE command via Native Android Accessibility Automation (navigates to Updates/Status tab, skips My status and Channels, and opens either the requested contact’s status or the first friend’s status). ALWAYS call this whenever the user asks to see WhatsApp status ("WhatsApp status dikhao", "status dikhao", "Rahul ka status dikhao").',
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
      'Autonomously opens Instagram Stories in ONE command via Native Android Accessibility Automation (goes to Home top feed, skips Your story, and opens either the requested user’s story or the first unseen friend’s story). ALWAYS call this whenever the user asks to see Instagram stories ("Instagram stories dikhao", "Insta story kholo", "Rahul ki story dikhao").',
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
      'Autonomously opens Facebook Stories in ONE command via Native Android Accessibility Automation inside the main Facebook app (skips "Create story" / "Add to story", and opens either the requested friend’s story or the first unseen friend’s story). On PC/Web falls back to Facebook Stories in browser. ALWAYS call this whenever the user asks to see Facebook stories ("Facebook stories dikhao", "FB story kholo", "Rahul ki Facebook story dikhao").',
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
      'Replies to or sends a Facebook message/DM using the main Facebook app IN-APP CHAT ONLY on Android (never launches standalone Messenger) or Facebook Web/PC fallback, WITHOUT needing phonebook contacts (`search_contacts` is NOT required). Supports `mode: "open_chat"` (omit `recipient` to reply inside the open Facebook chat), `mode: "notification"` (hands-free notification reply), and verified 4-Gate lookup when `recipient` is provided (active open chat -> in-app Facebook Chats list -> People search & Profile Message -> verified chat header lock before typing/sending). If `status` is `"ambiguous"`, `"not_found"`, `"header_mismatch"`, or `"messenger_redirect_blocked"`, stop safely and inform the user without claiming the message was sent.',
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
            'Optional Facebook contact display name (verified against open chat, in-app Facebook Chats list, and People search). Omit when replying to the currently open Facebook chat or incoming Facebook notification.',
        },
        mode: {
          type: Type.STRING,
          description:
            'Optional mode: "auto" (default), "open_chat" (reply inside open Facebook chat), "notification" (hands-free notification reply), or "contact".',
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
      'Reliably plays, pauses, likes, mutes/unmutes, skips, or closes WhatsApp Status, Instagram Stories, and Facebook Stories using precision native tap/swipe/hold gestures. Default "skip"/"next" advances ONE slide (`action: "next"`). Use `action: "next_person"` when the user says "next person" / "skip person" / "agle bande ka status/story". Also supports `play`, `pause`, `like`, `mute`, `unmute`, `previous`, `previous_person`, and `close`. Pass `app: "whatsapp" | "instagram" | "facebook"` when specified.',
    parameters: {
      type: Type.OBJECT,
      properties: {
        action: {
          type: Type.STRING,
          description:
            'One of: "next" (default skip — next slide/photo), "previous" (previous slide), "next_person" (jump to next person’s story/status), "previous_person" (jump to previous person’s story/status), "play" (open/resume story playback), "pause" (pause/hold story), "like" (like story), "mute" / "unmute" (toggle story audio), "close" (exit story/status viewer).',
        },
        count: {
          type: Type.NUMBER,
          description: 'Optional repeat count from 1 to 5 (default 1, e.g. "2 status skip karo" -> count: 2).',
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
      'Permanently saves a user-taught step-by-step app navigation guide so JARVIS remembers it forever even after closing and restarting the app. Automatically call this whenever the user guides you on where a button/tab/menu is or how to do a task inside any app, OR when the user says "yaad rakhna" / "remember this".',
    parameters: {
      type: Type.OBJECT,
      properties: {
        app_name: {
          type: Type.STRING,
          description: 'App name (e.g. "WhatsApp", "Instagram", "YouTube", "PhonePe", "Settings").',
        },
        task_title: {
          type: Type.STRING,
          description: 'Short clear title of the task (e.g. "Open Saved Reels", "Check Bank Balance").',
        },
        steps: {
          type: Type.ARRAY,
          items: { type: Type.STRING },
          description: 'Ordered list of concrete navigation steps, button labels, locations, or gestures the user taught.',
        },
        trigger_phrases: {
          type: Type.ARRAY,
          items: { type: Type.STRING },
          description: 'Optional natural phrases in Hindi/Hinglish/Bengali/English that should trigger this guide.',
        },
        notes: {
          type: Type.STRING,
          description: 'Optional extra tip or what to avoid tapping.',
        },
      },
      required: ['app_name', 'task_title', 'steps'],
    },
  },
  {
    name: 'get_navigation_guides',
    description:
      'Looks up JARVIS’s permanently saved user-taught app navigation guides by app name or task query.',
    parameters: {
      type: Type.OBJECT,
      properties: {
        app_name: {
          type: Type.STRING,
          description: 'Optional app name filter.',
        },
        query: {
          type: Type.STRING,
          description: 'Optional task keyword to search saved guides.',
        },
      },
    },
  },
  {
    name: 'whatsapp_video_call',
    description:
      'Starts a WhatsApp VIDEO CALL directly to a contact or phone number without any confirmation popup. Opens the contact’s WhatsApp chat/profile and automatically taps the Video Call button (NEVER places a regular cellular phone call). ALWAYS use this whenever the user asks for a video call, VC, or WhatsApp video call. Call search_contacts first when given a person’s name; when resolutionMode is "auto_proceed", call whatsapp_video_call immediately without asking.',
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
          description: 'Optional original name spoken by the user when different from saved spelling so JARVIS learns the alias.',
        },
      },
    },
  },
  {
    name: 'make_call',
    description:
      'Places a standard cellular VOICE phone call directly via Android CALL_PHONE without asking for confirmation. NEVER use make_call for video calls or WhatsApp calls — ALWAYS use whatsapp_video_call for any video call request! Supports phonetic/spelling-tolerant contact resolution (e.g. spoken "Prabhat" matching saved "Provat"). Call search_contacts first (or pass contact_name); when resolutionMode is "auto_proceed", call make_call immediately without asking.',
    parameters: {
      type: Type.OBJECT,
      properties: {
        phone_number: { type: Type.STRING, description: 'Phone number to call directly.' },
        phoneNumber: { type: Type.STRING, description: 'Optional alias for phone_number.' },
        contact_name: {
          type: Type.STRING,
          description: 'Resolved or spoken contact name to look up when digits are not provided.',
        },
        spoken_name: {
          type: Type.STRING,
          description: 'Optional original spoken name (e.g. "Prabhat") when different from saved spelling (e.g. "Provat") so JARVIS learns the alias.',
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
    description:
      'Copies text directly to the device system clipboard (native Android ClipboardManager in APK, audited browser clipboard or PC Bridge on web/desktop).',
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
      'Closes or kills a specific recent/background Android app via the Native Android Accessibility Recents & Force-Stop engine (bypasses standard Android background-kill restrictions without root). NEVER closes JARVIS itself. ALWAYS requires explicit user confirmation before executing (spoken voice confirmation in Live Voice / Background Voice, or Confirm button in Chat).',
    parameters: {
      type: Type.OBJECT,
      properties: {
        app_name: {
          type: Type.STRING,
          description:
            'Name of the Android app to close (e.g. Instagram, YouTube, WhatsApp, Chrome, Spotify, BGMI).',
        },
        packageName: {
          type: Type.STRING,
          description: 'Optional verified Android package ID if known (e.g. com.instagram.android).',
        },
        user_confirmed: {
          type: Type.BOOLEAN,
          description:
            'Set to true ONLY AFTER the user explicitly confirmed closing this app in the immediately preceding turn.',
        },
      },
      required: ['app_name'],
    },
  },
  {
    name: 'clear_recent_apps',
    description:
      'Closes all other recent/background Android apps via the Native Android Accessibility Recents engine while strictly keeping JARVIS running in the background. ALWAYS requires explicit user confirmation before executing (spoken voice confirmation in Live Voice / Background Voice, or Confirm button in Chat).',
    parameters: {
      type: Type.OBJECT,
      properties: {
        user_confirmed: {
          type: Type.BOOLEAN,
          description:
            'Set to true ONLY AFTER the user explicitly confirmed clearing all recent apps in the immediately preceding turn.',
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
      'Controls on-screen UI interactions inside any open Android app via the Native Android Accessibility Service: inspect_screen, click_index (tap element by exact index from android_inspect_screen), tap_coordinates (tap exact x, y), double_tap, long_press (by x/y or target label), drag, zoom_in, zoom_out, toggle_quick_tile, read_notifications, clear_notifications, click (by visible text/description), scroll_down, scroll_up, scroll_left, scroll_right, scroll_to_top, scroll_to_bottom, swipe_up, swipe_down, swipe_left, swipe_right, type, search, select_all, copy, cut, paste, clear_text, backspace, dismiss_keyboard, back, home, recents, enter, notifications, quick_settings, lock_screen, screenshot, split_screen, power_dialog.',
    parameters: {
      type: Type.OBJECT,
      properties: {
        action: {
          type: Type.STRING,
          description:
            'One of: inspect_screen, click_index, tap_coordinates, double_tap, long_press, drag, zoom_in, zoom_out, toggle_quick_tile, read_notifications, clear_notifications, click, scroll_down, scroll_up, scroll_left, scroll_right, scroll_to_top, scroll_to_bottom, swipe_up, swipe_down, swipe_left, swipe_right, type, search, select_all, copy, cut, paste, clear_text, backspace, dismiss_keyboard, back, home, recents, enter, notifications, quick_settings, lock_screen, screenshot, split_screen, power_dialog.',
        },
        element_index: {
          type: Type.INTEGER,
          description: 'Exact element index returned by android_inspect_screen (for action="click_index").',
        },
        x: {
          type: Type.INTEGER,
          description: 'X coordinate for tap_coordinates, double_tap, long_press, or drag (pixels, or 0-1000 when normalized=true).',
        },
        y: {
          type: Type.INTEGER,
          description: 'Y coordinate for tap_coordinates, double_tap, long_press, or drag (pixels, or 0-1000 when normalized=true).',
        },
        toX: {
          type: Type.INTEGER,
          description: 'Destination X coordinate for drag (pixels, or 0-1000 when normalized=true).',
        },
        toY: {
          type: Type.INTEGER,
          description: 'Destination Y coordinate for drag (pixels, or 0-1000 when normalized=true).',
        },
        normalized: {
          type: Type.BOOLEAN,
          description: 'If true, x/y/toX/toY are normalized 0-1000 screen coordinates scaled automatically to screen size.',
        },
        target: {
          type: Type.STRING,
          description:
            'Visible button/element text to click or long-press (for action="click", "double_tap", or "long_press", e.g. "Subscribe", "Like", "Skip Ad", "Search", "Send") or Quick Settings tile name (for action="toggle_quick_tile", e.g. "Wi-Fi", "Bluetooth", "Hotspot", "Dark mode").',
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
      'Controls native Android OS hardware, flashlight/torch brightness intensity, hands-free Quick Settings tiles, notifications, clipboard, keyboard dismissal, external Notes, ringer modes, media playback, and system settings directly on the device: flashlight_on, flashlight_off, flashlight_toggle, flashlight_set, flashlight_intensity, flashlight_up, flashlight_down, flashlight_status, torch_on, torch_off, torch_set, torch_up, torch_down, volume_up, volume_down, mute, unmute, set_volume, ringer_silent, ringer_vibrate, ringer_normal, brightness_set, brightness_up, brightness_down, dnd_on, dnd_off, lock_screen, wifi_toggle, bluetooth_toggle, hotspot_toggle, mobile_data_toggle, airplane_toggle, auto_rotate_toggle, dark_mode_toggle, battery_saver_toggle, location_toggle, notifications, read_notifications, clear_notifications, quick_settings, screenshot, split_screen, power_dialog, clipboard_get, clipboard_set, dismiss_keyboard, open_notes, save_note, media_play_pause, media_next, media_previous, battery_status, device_status, share_text, wifi_settings, bluetooth_settings, hotspot_settings, airplane_settings, dnd_settings, display_settings, sound_settings, location_settings, battery_settings, cast_settings, settings.',
    parameters: {
      type: Type.OBJECT,
      properties: {
        command: {
          type: Type.STRING,
          description:
            'One of: flashlight_on, flashlight_off, flashlight_toggle, flashlight_set, flashlight_intensity, flashlight_up, flashlight_down, flashlight_status, torch_on, torch_off, torch_set, torch_up, torch_down, volume_up, volume_down, mute, unmute, set_volume, ringer_silent, ringer_vibrate, ringer_normal, brightness_set, brightness_up, brightness_down, dnd_on, dnd_off, lock_screen, wifi_toggle, bluetooth_toggle, hotspot_toggle, mobile_data_toggle, airplane_toggle, auto_rotate_toggle, dark_mode_toggle, battery_saver_toggle, location_toggle, notifications, read_notifications, clear_notifications, quick_settings, screenshot, split_screen, power_dialog, clipboard_get, clipboard_set, dismiss_keyboard, open_notes, save_note, media_play_pause, media_next, media_previous, battery_status, device_status, share_text, wifi_settings, bluetooth_settings, hotspot_settings, airplane_settings, dnd_settings, display_settings, sound_settings, location_settings, battery_settings, cast_settings, settings.',
        },
        value: {
          type: Type.STRING,
          description:
            'Optional value: percentage (0-100) for flashlight_set/flashlight_intensity/flashlight_on (0 turns off, 1-100 sets flashlight LED brightness), set_volume, or screen brightness_set; or text to share for share_text.',
        },
        text: {
          type: Type.STRING,
          description: 'Optional text payload when command is "clipboard_set", "share_text", or "save_note".',
        },
        title: {
          type: Type.STRING,
          description: 'Optional title when command is "share_text" or "save_note".',
        },
      },
      required: ['command'],
    },
  },
  {
    name: 'save_note',
    description:
      'Saves a note directly into the user’s installed external Android Notes app (auto-detects Google Keep, Samsung Notes, Xiaomi Notes, OnePlus/ColorOS/Vivo Notes, etc.) via the Native Android Accessibility Service.',
    parameters: {
      type: Type.OBJECT,
      properties: {
        title: { type: Type.STRING, description: 'Optional short note title.' },
        content: { type: Type.STRING, description: 'Note body text to save.' },
        background: {
          type: Type.BOOLEAN,
          description: 'If true, returns automatically back to JARVIS after saving in the external Notes app.',
        },
      },
      required: ['content'],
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
    description: 'Controls desktop windows on the user’s PC via the Local OS Bridge: list open windows, focus/bring to front, minimize, maximize, restore, close, show_desktop, snap_left, snap_right, switch_window, always_on_top, or unpin.',
    parameters: {
      type: Type.OBJECT,
      properties: {
        operation: {
          type: Type.STRING,
          description: 'One of: list, focus, minimize, maximize, restore, close, show_desktop, snap_left, snap_right, switch_window, always_on_top, unpin.',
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
      'Runs a PC OS control command via the Local OS Bridge: volume_up, volume_down, mute, unmute, set_volume, brightness_up, brightness_down, set_brightness, media_play_pause, media_next, media_previous, screenshot, show_desktop, task_manager, list_processes, kill_process, network_info, empty_recycle_bin, lock, sleep, hibernate, shutdown, restart.',
    parameters: {
      type: Type.OBJECT,
      properties: {
        command: {
          type: Type.STRING,
          description:
            'One of: volume_up, volume_down, mute, unmute, set_volume, brightness_up, brightness_down, set_brightness, media_play_pause, media_next, media_previous, screenshot, show_desktop, task_manager, list_processes, kill_process, network_info, empty_recycle_bin, lock, sleep, hibernate, shutdown, restart.',
        },
        value: { type: Type.INTEGER, description: 'Optional percentage (0-100) for set_volume or set_brightness.' },
        target: { type: Type.STRING, description: 'Optional process name or PID when command is "kill_process".' },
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
      'Searches Android Device Phonebook, On-Device Vault, and Google Contacts with smart Indic/English phonetic & spelling-tolerant matching (e.g. "Prabhat" automatically matches "Provat", "Shubham" matches "Subham", "Bikash" matches "Vikas"). Returns `resolutionMode` ("auto_proceed" | "disambiguate" | "none") and `autoProceedContact`. ALWAYS call this BEFORE make_call, whatsapp_video_call, or send_whatsapp when the user mentions a person’s name.',
    parameters: {
      type: Type.OBJECT,
      properties: {
        query: { type: Type.STRING, description: 'Person name, spoken spelling, nickname, phone digits, or email to search.' },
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
  {
    name: 'autonomous_ai_call',
    description:
      'Places an autonomous outbound AI phone call internally whenever the user asks JARVIS to call someone (with or without a specific topic). JARVIS dials the contact, pre-determines the opening language BEFORE the call connects using the phone number’s Indian Telecom Circle / Geo-Location (or explicit user override / learned contact preference), waits for the call to be answered (STATE_ACTIVE), and talks autonomously in JARVIS’s original AI voice. Also supports controlling an active inbound or outbound AI call (let_jarvis_handle, take_over, end_call).',
    parameters: {
      type: Type.OBJECT,
      properties: {
        action: {
          type: Type.STRING,
          description:
            'One of: start_outbound (default whenever user asks to call someone), let_jarvis_handle (hand incoming call to JARVIS), take_over (silence AI and hand call back to user), end_call.',
        },
        target_contact: {
          type: Type.STRING,
          description: 'Contact name or phone number spoken by the user.',
        },
        phone_number: {
          type: Type.STRING,
          description: 'Optional resolved phone number if already known.',
        },
        conversation_goal: {
          type: Type.STRING,
          description:
            'Optional topic, message, question, or objective JARVIS should discuss on the call if the user specified one.',
        },
        explicit_language_override: {
          type: Type.STRING,
          description:
            'Optional BCP-47 language code ONLY if the user explicitly requested a specific language for the call (e.g. "bn-IN", "hi-IN", "en-IN", "mr-IN", "ta-IN"). Leave empty to use Pre-Call Geo-Location & Telecom Circle auto-detection.',
        },
      },
      required: ['action'],
    },
  },
];

export const REGISTERED_DIRECT_TOOL_NAMES: readonly string[] = automationToolDeclarations
  .map((t) => t.name || '')
  .filter(Boolean);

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

const liveVisionToolDeclarations: FunctionDeclaration[] = automationToolDeclarations.filter(
  (t) =>
    t.name === 'set_assistant_language' ||
    t.name === 'web_search' ||
    t.name === 'save_memory' ||
    t.name === 'recall_memory' ||
    t.name === 'create_reminder' ||
    t.name === 'list_reminders' ||
    t.name === 'update_reminder' ||
    t.name === 'complete_or_delete_reminder' ||
    t.name === 'get_self_diagnostics' ||
    t.name === 'inspect_own_codebase'
);

function buildChatSystemInstruction(
  memoryContext?: string,
  language?: AssistantLanguage,
  webSearchEnabled = false
): string {
  return buildButlerChatSystemInstruction({
    language: language ?? getLockedAssistantLanguage(),
    localTime: buildRichLocalTimeContext(),
    memoryContext,
    webSearchEnabled,
  });
}

function parseDirectRetrySeconds(err: unknown, fallback = 15): number {
  const raw = err instanceof Error ? err.message : String(err);
  const match = raw.match(/retryDelay["']?\s*[:=]\s*["']?(\d+(?:\.\d+)?)s/i);
  if (match) {
    const secs = Number(match[1]);
    if (Number.isFinite(secs) && secs > 0) {
      return Math.min(90, Math.max(5, Math.ceil(secs)));
    }
  }
  return fallback;
}

function createDirectError(err: unknown): Error & { status?: number; retryAfterSeconds?: number } {
  const raw = err instanceof Error ? err.message : String(err);
  let message = raw || 'Unable to reach Gemini right now.';
  let status: number | undefined;
  let retryAfterSeconds: number | undefined;

  if (raw.includes('API_KEY_INVALID') || raw.includes('PERMISSION_DENIED') || raw.includes('403')) {
    status = 403;
    message = 'Invalid Gemini API key. Please check your saved key in Settings.';
  } else if (raw.includes('RESOURCE_EXHAUSTED') || raw.includes('429')) {
    status = 429;
    retryAfterSeconds = parseDirectRetrySeconds(err, 15);
    message = 'Rate limit reached. Please wait a moment and try again.';
  } else if (raw.includes('UNAVAILABLE') || raw.includes('503') || raw.includes('high demand')) {
    status = 503;
    message = 'Gemini is experiencing temporary high demand. Please try again in a moment.';
  }

  const typedErr = new Error(message) as Error & {
    status?: number;
    retryAfterSeconds?: number;
  };
  if (status !== undefined) typedErr.status = status;
  if (retryAfterSeconds !== undefined) typedErr.retryAfterSeconds = retryAfterSeconds;
  return typedErr;
}

function formatDirectError(err: unknown): string {
  return createDirectError(err).message;
}

export interface DirectStreamChatOptions {
  contents: ChatContentTurn[];
  enableSearch: boolean;
  enableHardwareTools: boolean;
  memoryContext?: string;
  language?: AssistantLanguage;
  signal?: AbortSignal;
  onDelta: (textChunk: string) => void;
  onGrounding?: (urls: GroundingSource[]) => void;
  onToolCall?: (calls: ToolCallItem[], modelContent: ChatContentTurn | null) => void;
}

/**
 * Direct browser fallback used when /api/chat returns 404 and the user has saved
 * their own Gemini API key in Settings.
 */
export async function streamChatDirect(
  apiKey: string,
  options: DirectStreamChatOptions
): Promise<void> {
  const ai = new GoogleGenAI({ apiKey, apiVersion: 'v1beta' });

  const executeAttempt = async (model: string, attemptSearch: boolean): Promise<void> => {
    const attemptAbort = new AbortController();
    const onExternalAbort = () => attemptAbort.abort();
    if (options.signal) {
      if (options.signal.aborted) {
        attemptAbort.abort();
        throw new DOMException('Aborted', 'AbortError');
      }
      options.signal.addEventListener('abort', onExternalAbort, { once: true });
    }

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

    const isHydrogen = model === 'gemini-4-hydrogen';
    const isFlashLite = model === 'gemini-3.1-flash-lite';
    const tools: Array<Record<string, unknown>> = [];
    if (options.enableSearch && attemptSearch) tools.push({ googleSearch: {} });

    const baseDeclarations = options.enableHardwareTools
      ? automationToolDeclarations
      : languageOnlyToolDeclarations;
    const activeDeclarations = options.enableSearch
      ? baseDeclarations.some((t) => t.name === 'web_search')
        ? baseDeclarations
        : [
            ...baseDeclarations,
            ...automationToolDeclarations.filter((t) => t.name === 'web_search'),
          ]
      : baseDeclarations.filter((t) => t.name !== 'web_search');
    tools.push({ functionDeclarations: activeDeclarations });

    const cfg: Record<string, unknown> = {
      systemInstruction: buildChatSystemInstruction(
        options.memoryContext,
        options.language,
        options.enableSearch
      ),
      abortSignal: attemptAbort.signal,
    };
    if (isFlashLite) {
      cfg.thinkingConfig = { thinkingLevel: ThinkingLevel.MINIMAL };
    } else if (isHydrogen) {
      cfg.thinkingConfig = { thinkingLevel: ThinkingLevel.LOW };
    }
    if (tools.length > 0) cfg.tools = tools;
    if (options.enableSearch && attemptSearch) {
      cfg.toolConfig = { includeServerSideToolInvocations: true };
    }

    let emittedAnyDelta = false;
    const groundingUrls: GroundingSource[] = [];
    const seenUris = new Set<string>();
    const pendingCalls: ToolCallItem[] = [];
    const seenCallKeys = new Set<string>();
    const accumulatedModelParts: unknown[] = [];

    try {
      const responseStream = await raceWithTimeout(
        ai.models.generateContentStream({
          model,
          contents: options.contents as any,
          config: cfg,
        }),
        15000,
        `${model} connect`
      );

      const iterator = responseStream[Symbol.asyncIterator]();
      while (true) {
        if (options.signal?.aborted) {
          attemptAbort.abort();
          throw new DOMException('Aborted', 'AbortError');
        }

        const timeoutMs = emittedAnyDelta ? 20000 : 15000;
        const nextResult = await raceWithTimeout(iterator.next(), timeoutMs, `${model} chunk`);
        if (nextResult.done) break;
        const chunk = nextResult.value;

        if (options.signal?.aborted) {
          attemptAbort.abort();
          throw new DOMException('Aborted', 'AbortError');
        }

        if (chunk.text) {
          emittedAnyDelta = true;
          options.onDelta(chunk.text);
        }

        const candidateParts = chunk.candidates?.[0]?.content?.parts;
        if (Array.isArray(candidateParts) && candidateParts.length > 0) {
          for (const part of candidateParts) {
            const p = part as Record<string, unknown>;
            const hasPayload =
              (typeof p.text === 'string' && p.text.length > 0) ||
              Boolean(p.functionCall) ||
              Boolean(p.thoughtSignature) ||
              Boolean(p.inlineData) ||
              Boolean(p.executableCode) ||
              Boolean(p.codeExecutionResult);
            if (hasPayload) {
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

        const chunks = chunk.candidates?.[0]?.groundingMetadata?.groundingChunks;
        if (Array.isArray(chunks)) {
          for (const c of chunks) {
            const web = (c as { web?: { uri?: string; title?: string } }).web;
            if (web?.uri && !seenUris.has(web.uri)) {
              seenUris.add(web.uri);
              groundingUrls.push({ uri: web.uri, title: web.title || web.uri });
            }
          }
        }
      }

      if (groundingUrls.length > 0) {
        options.onGrounding?.(groundingUrls);
      }
      if (pendingCalls.length > 0) {
        options.onToolCall?.(
          pendingCalls,
          accumulatedModelParts.length > 0
            ? ({ role: 'model', parts: accumulatedModelParts } as ChatContentTurn)
            : null
        );
      }
    } catch (err) {
      if (emittedAnyDelta && err && typeof err === 'object') {
        (err as { __emittedDelta?: boolean }).__emittedDelta = true;
      }
      throw err;
    } finally {
      if (options.signal) {
        options.signal.removeEventListener('abort', onExternalAbort);
      }
    }
  };

  let lastErr: unknown;
  let lastViableModel: string | null = null;
  const baseOrdered = getOrderedDirectModels();
  const orderedModels = options.enableSearch
    ? [
        ...baseOrdered.filter((m) => m === 'gemini-4-hydrogen'),
        ...baseOrdered.filter((m) => m !== 'gemini-4-hydrogen'),
      ]
    : baseOrdered;

  // Phase 1: Try built-in Google Search + tools across all models when search is enabled.
  // Phase 2 (fallback if combined tools fail with 400): Keep web_search tool active without built-in collision.
  const searchPhases: boolean[] = options.enableSearch ? [true, false] : [false];

  for (const attemptSearch of searchPhases) {
    for (const model of orderedModels) {
      if (options.signal?.aborted) {
        throw new DOMException('Aborted', 'AbortError');
      }

      try {
        await executeAttempt(model, attemptSearch);
        return;
      } catch (err) {
        if ((err as Error)?.name === 'AbortError' || options.signal?.aborted) {
          throw err;
        }
        if ((err as { __emittedDelta?: boolean })?.__emittedDelta) {
          throw createDirectError(err);
        }
        lastErr = err;
        const raw = err instanceof Error ? err.message : String(err);
        const isNotFound = raw.includes('404') || raw.includes('NOT_FOUND');
        if (!isNotFound) {
          lastViableModel = lastViableModel ?? model;
        }
        const isInvalidArg = raw.includes('400') || raw.includes('INVALID_ARGUMENT');
        if (isInvalidArg && attemptSearch) {
          continue;
        }
        if (
          isInvalidArg ||
          isNotFound ||
          raw.includes('STREAM_TIMEOUT') ||
          raw.includes('429') ||
          raw.includes('RESOURCE_EXHAUSTED') ||
          raw.includes('503') ||
          raw.includes('UNAVAILABLE')
        ) {
          markDirectModelFailure(model, raw);
          continue;
        }
        throw createDirectError(err);
      }
    }
  }

  const lastRaw = lastErr instanceof Error ? lastErr.message : String(lastErr ?? '');
  if (
    lastViableModel &&
    !options.signal?.aborted &&
    (lastRaw.includes('503') ||
      lastRaw.includes('UNAVAILABLE') ||
      lastRaw.includes('429') ||
      lastRaw.includes('RESOURCE_EXHAUSTED') ||
      lastRaw.includes('STREAM_TIMEOUT'))
  ) {
    await new Promise((resolve) => setTimeout(resolve, 1100));
    if (!options.signal?.aborted) {
      try {
        await executeAttempt(lastViableModel, false);
        return;
      } catch (retryErr) {
        lastErr = retryErr;
      }
    }
  }

  throw createDirectError(lastErr);
}

/**
 * Uploads videos larger than Vercel's serverless body limit directly to the
 * Gemini Files API using the user's saved Gemini API key, then polls until ACTIVE.
 */
export async function uploadVideoToGeminiFiles(
  apiKey: string,
  file: File,
  onStatus?: (label: string) => void,
  signal?: AbortSignal
): Promise<{ fileUri: string; mimeType: string }> {
  const mimeType = ((file.type || 'video/mp4').split(';')[0] || 'video/mp4').trim();
  const safeName = file.name || 'jarvis-video.mp4';

  onStatus?.('Uploading video to Gemini...');

  const startRes = await fetch(
    `https://generativelanguage.googleapis.com/upload/v1beta/files?key=${encodeURIComponent(apiKey)}`,
    {
      method: 'POST',
      signal,
      headers: {
        'X-Goog-Upload-Protocol': 'resumable',
        'X-Goog-Upload-Command': 'start',
        'X-Goog-Upload-Header-Content-Length': String(file.size),
        'X-Goog-Upload-Header-Content-Type': mimeType,
        'Content-Type': 'application/json',
      },
      body: JSON.stringify({
        file: { display_name: safeName },
      }),
    }
  );

  if (!startRes.ok) {
    const errText = await startRes.text().catch(() => '');
    throw createDirectError(new Error(`${startRes.status}: ${errText || 'Video upload init failed.'}`));
  }

  const uploadUrl = startRes.headers.get('x-goog-upload-url');
  if (!uploadUrl) {
    throw new Error('Gemini Files API did not return an upload URL.');
  }

  const uploadRes = await fetch(uploadUrl, {
    method: 'POST',
    signal,
    headers: {
      'X-Goog-Upload-Offset': '0',
      'X-Goog-Upload-Command': 'upload, finalize',
      'Content-Type': mimeType,
    },
    body: file,
  });

  if (!uploadRes.ok) {
    const errText = await uploadRes.text().catch(() => '');
    throw createDirectError(new Error(`${uploadRes.status}: ${errText || 'Video upload failed.'}`));
  }

  const uploadJson = (await uploadRes.json()) as {
    file?: { name?: string; uri?: string; state?: string; mimeType?: string };
  };
  let fileInfo = uploadJson.file;
  if (!fileInfo?.uri || !fileInfo?.name) {
    throw new Error('Gemini Files API returned an incomplete file response.');
  }

  // Wait for Gemini to finish indexing the video (state === 'ACTIVE')
  const deadline = Date.now() + 50_000;
  while (fileInfo.state === 'PROCESSING') {
    if (signal?.aborted) {
      throw new DOMException('Aborted', 'AbortError');
    }
    if (Date.now() > deadline) {
      throw new Error('Video processing took too long on Gemini. Please try a shorter clip.');
    }
    onStatus?.('Processing video on Gemini...');
    await new Promise((resolve) => setTimeout(resolve, 1500));

    const pollRes = await fetch(
      `https://generativelanguage.googleapis.com/v1beta/${fileInfo.name}?key=${encodeURIComponent(apiKey)}`,
      { signal }
    );
    if (!pollRes.ok) {
      break;
    }
    const polled = (await pollRes.json()) as {
      name?: string;
      uri?: string;
      state?: string;
      mimeType?: string;
    };
    fileInfo = {
      name: polled.name || fileInfo.name,
      uri: polled.uri || fileInfo.uri,
      state: polled.state || fileInfo.state,
      mimeType: polled.mimeType || fileInfo.mimeType,
    };
  }

  if (fileInfo.state === 'FAILED') {
    throw new Error('Gemini could not process this video format. Try MP4 or WebM.');
  }

  return {
    fileUri: fileInfo.uri!,
    mimeType: fileInfo.mimeType || mimeType,
  };
}

export interface DirectLiveCallbacks {
  onConnected: () => void;
  onAudio: (base64Pcm24k: string) => void;
  onInterrupted: () => void;
  onInputTranscript?: (text: string) => void;
  onOutputTranscript?: (text: string) => void;
  onTurnComplete?: () => void;
  onToolCall?: (calls: ToolCallItem[]) => void;
  onError: (message: string) => void;
  onClose: (reason?: string) => void;
}

export interface DirectLiveController {
  sendAudio: (base64Pcm16k: string) => void;
  sendVideo: (base64Jpeg: string) => void;
  sendText: (text: string) => void;
  updateContext: (params: {
    memoryContext?: string;
    webSearchEnabled?: boolean;
    language?: AssistantLanguage;
    localTime?: string;
  }) => void;
  sendToolResponse: (
    functionResponses: Array<{
      id?: string;
      name: string;
      response: Record<string, unknown>;
    }>
  ) => void;
  close: () => void;
}

export interface DirectWebSearchResult {
  ok: boolean;
  query: string;
  answer: string;
  sources: GroundingSource[];
  grounded: boolean;
  error?: string;
  model?: string;
}

/**
 * Isolated client-side grounded Google Web Search using ONLY { googleSearch: {} }
 * (zero custom functionDeclarations collision). Used when a custom Gemini API key is saved.
 */
export async function runDirectWebSearch(
  apiKey: string,
  query: string,
  localTime?: string
): Promise<DirectWebSearchResult> {
  const cleanQuery = query.trim().slice(0, 400);
  if (!cleanQuery) {
    return {
      ok: false,
      query: cleanQuery,
      answer: '',
      sources: [],
      grounded: false,
      error: 'Missing search query.',
    };
  }

  const ai = new GoogleGenAI({ apiKey, apiVersion: 'v1beta' });
  const searchModels = ['gemini-4-hydrogen', 'gemini-3.1-flash-lite'] as const;
  const nowStr = localTime || new Date().toLocaleString();
  let lastError = 'Web search failed across available models.';

  for (const model of searchModels) {
    const abortCtrl = new AbortController();
    const timer = window.setTimeout(() => abortCtrl.abort(), 14000);
    try {
      const cfg: Record<string, unknown> = {
        tools: [{ googleSearch: {} }],
        abortSignal: abortCtrl.signal,
        systemInstruction: [
          `Current local time: ${nowStr}.`,
          'You are a factual real-time Google Web Search engine helper for JARVIS.',
          'ALWAYS use Google Search to verify live information for the query.',
          'Return a crisp, accurate, high-signal summary (max 6 short sentences or bullet points) with concrete facts, dates, figures, and live details.',
          'NEVER fabricate facts. If Google Search returns no relevant live result, state that clearly.',
        ].join('\n'),
      };
      if (model === 'gemini-3.1-flash-lite') {
        cfg.thinkingConfig = { thinkingLevel: ThinkingLevel.MINIMAL };
      } else if (model === 'gemini-4-hydrogen') {
        cfg.thinkingConfig = { thinkingLevel: ThinkingLevel.LOW };
      }

      const response = await ai.models.generateContent({
        model,
        contents: cleanQuery,
        config: cfg,
      });
      window.clearTimeout(timer);

      const answer = (response.text || '').trim();
      const sources: GroundingSource[] = [];
      const seen = new Set<string>();
      const chunks = response.candidates?.[0]?.groundingMetadata?.groundingChunks;
      if (Array.isArray(chunks)) {
        for (const c of chunks) {
          const web = (c as { web?: { uri?: string; title?: string } }).web;
          if (web?.uri && !seen.has(web.uri)) {
            seen.add(web.uri);
            sources.push({ uri: web.uri, title: web.title || web.uri });
          }
        }
      }

      if (answer) {
        return {
          ok: true,
          query: cleanQuery,
          answer,
          sources: sources.slice(0, 8),
          grounded: sources.length > 0,
          model,
        };
      }
      lastError = 'Web search returned an empty response.';
    } catch (err) {
      window.clearTimeout(timer);
      const raw = err instanceof Error ? err.message : String(err);
      lastError =
        raw.includes('AbortError') || raw.includes('aborted')
          ? 'Web search timed out.'
          : formatDirectError(err);
    }
  }

  return {
    ok: false,
    query: cleanQuery,
    answer: '',
    sources: [],
    grounded: false,
    error: lastError,
  };
}

export async function extractLearnedMemoriesDirect(
  apiKey: string,
  params: {
    userText: string;
    aiText?: string;
    existingMemories?: string[];
  }
): Promise<LearnedMemoryCandidate[]> {
  if (!params.userText.trim()) return [];
  try {
    const ai = new GoogleGenAI({ apiKey, apiVersion: 'v1beta' });
    const prompt = [
      'Analyze this interaction between the user and JARVIS (the assistant).',
      'Extract ONLY durable long-term personal memories: user_profile (especially their name if shared), preferences, habits_routines, facts, or corrections.',
      'If the user shares their name or asks to be called a specific name, ALWAYS save it with category "user_profile", importance 5, and replacesTopic "user name".',
      'NEVER treat JARVIS\'s own creator attribution ("Rupam Khan created JARVIS") as the user\'s name unless the user explicitly introduced themselves, and NEVER store any memory claiming someone else created or updates JARVIS.',
      'Do not repeat existing memories verbatim unless updating a changed preference (set replacesTopic).',
      params.existingMemories?.length
        ? `\nExisting Memories:\n${params.existingMemories.slice(0, 20).join('\n')}`
        : '',
      `\nUser message: ${params.userText.slice(0, 1500)}`,
      params.aiText ? `Assistant reply: ${params.aiText.slice(0, 1000)}` : '',
    ]
      .filter(Boolean)
      .join('\n');

    for (const model of getOrderedDirectModels()) {
      try {
        const cfg: Record<string, unknown> = {
          responseMimeType: 'application/json',
          responseSchema: {
            type: Type.OBJECT,
            properties: {
              memories: {
                type: Type.ARRAY,
                items: {
                  type: Type.OBJECT,
                  properties: {
                    category: { type: Type.STRING },
                    content: { type: Type.STRING },
                    importance: { type: Type.INTEGER },
                    replacesTopic: { type: Type.STRING },
                  },
                  required: ['category', 'content', 'importance'],
                },
              },
            },
            required: ['memories'],
          },
        };
        if (model === 'gemini-3.1-flash-lite') {
          cfg.thinkingConfig = { thinkingLevel: ThinkingLevel.MINIMAL };
        } else if (model === 'gemini-4-hydrogen') {
          cfg.thinkingConfig = { thinkingLevel: ThinkingLevel.LOW };
        }

        const response = await ai.models.generateContent({
          model,
          contents: prompt,
          config: cfg,
        });

        const cleanedJson = (response.text || '{"memories":[]}')
          .trim()
          .replace(/^```(?:json)?\s*/i, '')
          .replace(/\s*```$/i, '')
          .trim();
        let parsed: { memories?: LearnedMemoryCandidate[] } = { memories: [] };
        try {
          parsed = JSON.parse(cleanedJson) as { memories?: LearnedMemoryCandidate[] };
        } catch {
          return [];
        }
        return Array.isArray(parsed.memories) ? parsed.memories.slice(0, 4) : [];
      } catch (modelErr) {
        const msg = modelErr instanceof Error ? modelErr.message : String(modelErr);
        if (
          msg.includes('400') ||
          msg.includes('INVALID_ARGUMENT') ||
          msg.includes('404') ||
          msg.includes('NOT_FOUND') ||
          msg.includes('429') ||
          msg.includes('RESOURCE_EXHAUSTED') ||
          msg.includes('503') ||
          msg.includes('UNAVAILABLE')
        ) {
          markDirectModelFailure(model, msg);
          continue;
        }
        return [];
      }
    }
    return [];
  } catch {
    return [];
  }
}

/**
 * Direct client-side Gemini Live API session (gemini-3.8-live) used whenever the
 * user has saved a custom Gemini API key in Settings — enables Live Voice Call
 * and Live Camera natively on Vercel without a persistent WebSocket backend.
 */
export async function connectDirectLiveSession(params: {
  apiKey: string;
  mode: 'voice' | 'camera';
  memoryContext?: string;
  language?: AssistantLanguage;
  webSearchEnabled?: boolean;
  localTime?: string;
  callbacks: DirectLiveCallbacks;
}): Promise<DirectLiveController> {
  const { apiKey, mode, callbacks } = params;
  const ai = new GoogleGenAI({ apiKey, apiVersion: 'v1beta' });

  let currentMemory = params.memoryContext || '';
  let currentLanguage = params.language ?? getLockedAssistantLanguage();
  let currentWebSearch = Boolean(params.webSearchEnabled);
  let currentLocalTime = params.localTime || new Date().toLocaleString();

  const systemInstruction = buildButlerLiveSystemInstruction({
    mode,
    language: currentLanguage,
    memoryContext: currentMemory,
    webSearchEnabled: currentWebSearch,
    localTime: currentLocalTime,
  });

  let closed = false;
  let session: Awaited<ReturnType<GoogleGenAI['live']['connect']>> | null = null;

  const JARVIS_LOCKED_LIVE_VOICE = 'Puck';

  try {
    session = await ai.live.connect({
      model: 'gemini-4-live',
      config: {
        responseModalities: [Modality.AUDIO],
        speechConfig: {
          voiceConfig: { prebuiltVoiceConfig: { voiceName: JARVIS_LOCKED_LIVE_VOICE } },
        },
        realtimeInputConfig: {
          automaticActivityDetection: {
            disabled: false,
            startOfSpeechSensitivity: StartSensitivity.START_SENSITIVITY_LOW,
            prefixPaddingMs: 120,
            silenceDurationMs: 650,
          },
        },
        inputAudioTranscription: {},
        outputAudioTranscription: {},
        systemInstruction,
        tools:
          mode === 'voice'
            ? [{ functionDeclarations: automationToolDeclarations }]
            : [{ functionDeclarations: liveVisionToolDeclarations }],
      },
      callbacks: {
        onopen: () => {
          // Signal ready once session reference is assigned below
        },
        onmessage: (message: LiveServerMessage) => {
          if (closed) return;
          if (message.toolCall?.functionCalls && message.toolCall.functionCalls.length > 0) {
            callbacks.onToolCall?.(
              message.toolCall.functionCalls.map((fc) => ({
                id: fc.id,
                name: fc.name,
                args: (fc.args as Record<string, unknown>) ?? {},
              }))
            );
          }

          const content = message.serverContent;
          if (!content) return;

          if (content.interrupted) {
            callbacks.onInterrupted();
          }
          if (content.inputTranscription?.text) {
            callbacks.onInputTranscript?.(content.inputTranscription.text);
          }
          if (content.outputTranscription?.text) {
            callbacks.onOutputTranscript?.(content.outputTranscription.text);
          }
          for (const part of content.modelTurn?.parts ?? []) {
            if (part.inlineData?.data) {
              callbacks.onAudio(part.inlineData.data);
            }
          }
          if (content.turnComplete) {
            callbacks.onTurnComplete?.();
          }
        },
        onerror: (event: unknown) => {
          if (closed) return;
          const msg =
            event instanceof Error
              ? formatDirectError(event)
              : event &&
                  typeof event === 'object' &&
                  'message' in event &&
                  typeof (event as { message?: unknown }).message === 'string'
                ? formatDirectError((event as { message: string }).message)
                : 'Live Gemini connection encountered an error.';
          callbacks.onError(msg);
        },
        onclose: (event: unknown) => {
          if (closed) return;
          const reason =
            event &&
            typeof event === 'object' &&
            'reason' in event &&
            typeof (event as { reason?: unknown }).reason === 'string'
              ? (event as { reason: string }).reason.trim()
              : '';
          callbacks.onClose(reason || undefined);
        },
      },
    });
  } catch (err) {
    throw new Error(formatDirectError(err));
  }

  if (closed) {
    try {
      session.close();
    } catch {
      // ignore
    }
    return {
      sendAudio: () => {},
      sendVideo: () => {},
      sendText: () => {},
      updateContext: () => {},
      sendToolResponse: () => {},
      close: () => {},
    };
  }

  callbacks.onConnected();

  return {
    sendAudio: (base64Pcm16k: string) => {
      if (closed || !session || !base64Pcm16k) return;
      try {
        session.sendRealtimeInput({
          audio: { data: base64Pcm16k, mimeType: 'audio/pcm;rate=16000' },
        });
      } catch {
        // ignore transient send errors during disconnect
      }
    },
    sendVideo: (base64Jpeg: string) => {
      if (closed || !session || !base64Jpeg) return;
      try {
        session.sendRealtimeInput({
          video: { data: base64Jpeg, mimeType: 'image/jpeg' },
        });
      } catch {
        // ignore transient send errors during disconnect
      }
    },
    sendText: (text: string) => {
      if (closed || !session || !text.trim()) return;
      try {
        session.sendRealtimeInput({
          text: text.trim(),
        });
      } catch {
        // ignore transient send errors during disconnect
      }
    },
    updateContext: (ctx) => {
      if (closed || !session) return;
      if (typeof ctx.memoryContext === 'string') currentMemory = ctx.memoryContext;
      if (typeof ctx.webSearchEnabled === 'boolean') currentWebSearch = ctx.webSearchEnabled;
      if (ctx.language) currentLanguage = ctx.language;
      if (typeof ctx.localTime === 'string' && ctx.localTime.trim()) {
        currentLocalTime = ctx.localTime.trim();
      }
      const nextInstruction = buildButlerLiveSystemInstruction({
        mode,
        language: currentLanguage,
        memoryContext: currentMemory,
        webSearchEnabled: currentWebSearch,
        localTime: currentLocalTime,
      });
      try {
        session.sendContextUpdate({ systemInstruction: nextInstruction });
      } catch {
        // Keep active call alive if model rejects context update
      }
    },
    sendToolResponse: (functionResponses) => {
      if (closed || !session || !functionResponses.length) return;
      try {
        session.sendToolResponse({ functionResponses });
      } catch {
        // ignore transient send errors during disconnect
      }
    },
    close: () => {
      if (closed) return;
      closed = true;
      try {
        session?.close();
      } catch {
        // ignore
      }
      session = null;
    },
  };
}

export interface DirectVisionStoryResult {
  screenState?:
    | 'viewer_open'
    | 'stories_visible'
    | 'wrong_tab'
    | 'scrolled_down'
    | 'popup_blocking'
    | 'app_lock'
    | 'login_required'
    | 'loading'
    | 'no_friend_stories'
    | 'contact_not_found';
  hasPlayableTarget?: boolean;
  isUnseen?: boolean;
  matchedLabel?: string;
  xNorm?: number;
  yNorm?: number;
  pixelX?: number;
  pixelY?: number;
  recoveryType?: 'none' | 'tap_tab' | 'dismiss_popup' | 'scroll_up' | 'expand_viewed';
  observedSummary?: string;
}

/**
 * Direct client-side Gemini Vision story/status locator fallback used on standalone
 * Android APK devices when `/api/vision/locate-story` is unreachable or unconfigured.
 */
export async function locateStoryDirect(
  apiKey: string,
  params: {
    app: 'whatsapp' | 'instagram' | 'facebook';
    targetPerson?: string;
    imageBase64: string;
    mimeType?: string;
    screenWidth: number;
    screenHeight: number;
    elements?: Array<{ text?: string; desc?: string; id?: string; cx?: number; cy?: number }>;
  }
): Promise<DirectVisionStoryResult | null> {
  const cleanB64 = params.imageBase64.replace(/^data:image\/[a-z0-9.+-]+;base64,/i, '').trim();
  if (!cleanB64 || !apiKey.trim()) return null;

  const sw = Math.max(320, Math.min(4000, Number(params.screenWidth) || 1080));
  const sh = Math.max(480, Math.min(4000, Number(params.screenHeight) || 2400));
  const targetPerson = (params.targetPerson || '').trim().slice(0, 80);
  const appLabel =
    params.app === 'instagram' ? 'Instagram' : params.app === 'facebook' ? 'Facebook' : 'WhatsApp';

  const compactElements = (params.elements || [])
    .slice(0, 45)
    .map((el, idx) => {
      const label = [el.text || '', el.desc || ''].map((s) => s.trim()).filter(Boolean).join(' / ');
      const id = (el.id || '').trim();
      if (!label && !id) return '';
      const cx = typeof el.cx === 'number' ? Math.round((el.cx / sw) * 1000) : -1;
      const cy = typeof el.cy === 'number' ? Math.round((el.cy / sh) * 1000) : -1;
      return `[#${idx} xNorm=${cx} yNorm=${cy} label="${label.slice(0, 70)}" id="${id.slice(-32)}"]`;
    })
    .filter(Boolean)
    .join('\n');

  const visionPrompt = `You are JARVIS's See-Before-Decide Android Screen Vision inspector.
Inspect the attached live Android screenshot for ${appLabel} (${sw}x${sh}px).
User goal: ${
    targetPerson
      ? `Open and play the status/story of "${targetPerson}" on ${appLabel}.`
      : `Open and play a friend's status/story on ${appLabel} (prioritize UNSEEN / ringed statuses or stories first; if only already-viewed friend statuses/stories exist, pick the first VIEWED friend status/story).`
  }

STRICT RULES:
1. NEVER select self-creation tiles ("My status", "Add status", "Tap to add status update", "Your story", "Add to story", "Create story", "Create a story") or WhatsApp "Channels" / "Find channels" / "Follow" items.
2. Recognize ALL WhatsApp Status layouts automatically:
   - 2025/2026 Portrait Card Carousel under "Status": Card #1 on the far left is "Add status" / "My status"; cards #2, #3, #4 to its right (vertical rectangular preview cards with a contact avatar & name) ARE friend statuses — pick the first UNSEEN friend card (green/teal ring) or the first VIEWED friend card if all visible friend cards are viewed.
   - Horizontal Circular Avatar Row under "Status": Circle #1 on the left is "My status"; circles to its right are friend statuses.
   - Classic Vertical List: Rows under "Recent updates" or "Viewed updates". If "Viewed updates" is collapsed with a chevron and no unseen statuses exist, set screenState="scrolled_down", recoveryType="expand_viewed" and return that toggle's xNorm, yNorm.
3. Return the exact live screenState, hasPlayableTarget, xNorm (0..1000), yNorm (0..1000), recoveryType, and a 1-sentence factual observedSummary.

Accessibility tree elements reported by Android (may be incomplete on custom OEM skins):
${compactElements || '(none exposed by OEM skin)'}`;

  const schema = {
    type: Type.OBJECT,
    properties: {
      screenState: {
        type: Type.STRING,
        enum: [
          'viewer_open',
          'stories_visible',
          'wrong_tab',
          'scrolled_down',
          'popup_blocking',
          'app_lock',
          'login_required',
          'loading',
          'no_friend_stories',
          'contact_not_found',
        ],
      },
      hasPlayableTarget: { type: Type.BOOLEAN },
      isUnseen: { type: Type.BOOLEAN },
      matchedLabel: { type: Type.STRING },
      xNorm: { type: Type.NUMBER },
      yNorm: { type: Type.NUMBER },
      recoveryType: {
        type: Type.STRING,
        enum: ['none', 'tap_tab', 'dismiss_popup', 'scroll_up', 'expand_viewed'],
      },
      observedSummary: { type: Type.STRING },
    },
    required: [
      'screenState',
      'hasPlayableTarget',
      'isUnseen',
      'matchedLabel',
      'xNorm',
      'yNorm',
      'recoveryType',
      'observedSummary',
    ],
  };

  const ai = new GoogleGenAI({ apiKey: apiKey.trim(), apiVersion: 'v1beta' });
  const visionModels = ['gemini-4-hydrogen', 'gemini-3.1-flash-lite'] as const;

  for (const model of visionModels) {
    try {
      const response = await ai.models.generateContent({
        model,
        contents: [
          {
            role: 'user',
            parts: [
              {
                inlineData: {
                  mimeType: params.mimeType || 'image/jpeg',
                  data: cleanB64,
                },
              },
              { text: visionPrompt },
            ],
          },
        ],
        config: {
          thinkingConfig: {
            thinkingLevel:
              model === 'gemini-4-hydrogen' ? ThinkingLevel.LOW : ThinkingLevel.MINIMAL,
          },
          responseMimeType: 'application/json',
          responseSchema: schema,
        },
      });
      const rawText = (response.text || '').trim();
      if (!rawText) continue;
      const parsed = JSON.parse(rawText) as DirectVisionStoryResult;
      const xNorm = Number(parsed.xNorm ?? -1);
      const yNorm = Number(parsed.yNorm ?? -1);
      return {
        ...parsed,
        pixelX: xNorm >= 0 && xNorm <= 1000 ? Math.round((xNorm / 1000) * sw) : -1,
        pixelY: yNorm >= 0 && yNorm <= 1000 ? Math.round((yNorm / 1000) * sh) : -1,
      };
    } catch {
      continue;
    }
  }
  return null;
}

