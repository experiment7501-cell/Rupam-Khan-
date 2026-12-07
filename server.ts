import 'dotenv/config';
import express from 'express';
import fs from 'fs';
import http from 'http';
import path from 'path';
import { fileURLToPath } from 'url';
import { WebSocketServer, WebSocket } from 'ws';
import {
  GoogleGenAI,
  Modality,
  StartSensitivity,
  ThinkingLevel,
  Type,
  type FunctionDeclaration,
  type LiveServerMessage,
} from '@google/genai';
import {
  buildButlerChatSystemInstruction,
  buildButlerLiveSystemInstruction,
  buildJarvisCallTtsStylePrompt,
  buildJarvisTtsStylePrompt,
  normalizeAssistantLanguage,
} from './src/lib/assistantPersonality';
import {
  inspectProjectTree,
  readCodeSlice,
  searchProjectCode,
} from './src/lib/serverReadOnlyInspector';
import {
  buildFallbackPlainAnswer,
  fetchLiveWebSearchSnippets,
  formatSnippetsForSynthesis,
} from './src/lib/webSearchFallback';

const __filename = fileURLToPath(import.meta.url);
const __dirname = path.dirname(__filename);

const PORT = Number(process.env.PORT) || 3000;
const isProd = process.env.NODE_ENV === 'production';

let cachedAiClient: GoogleGenAI | null = null;
let cachedAiKey = '';

function extractHeaderApiKey(req: express.Request): string {
  const raw = req.headers['x-gemini-api-key'];
  if (typeof raw === 'string') return raw.trim();
  if (Array.isArray(raw) && typeof raw[0] === 'string') return raw[0].trim();
  return '';
}

function createGeminiClient(overrideKey?: string): GoogleGenAI {
  const customKey = (overrideKey || '').trim();
  if (customKey) {
    // Do not retain user-supplied keys in long-lived server memory
    return new GoogleGenAI({
      apiKey: customKey,
      apiVersion: 'v1beta',
      httpOptions: {
        headers: {
          'User-Agent': 'aistudio-build',
        },
      },
    });
  }

  const apiKey = (process.env.GEMINI_API_KEY || '').trim();
  if (!apiKey) {
    throw new Error(
      'NO_GEMINI_KEY: No Gemini API key configured. Add your key in Settings or set GEMINI_API_KEY in environment variables.'
    );
  }
  if (!cachedAiClient || cachedAiKey !== apiKey) {
    cachedAiClient = new GoogleGenAI({
      apiKey,
      apiVersion: 'v1beta',
      httpOptions: {
        headers: {
          'User-Agent': 'aistudio-build',
        },
      },
    });
    cachedAiKey = apiKey;
  }
  return cachedAiClient;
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
      'Autonomously opens Facebook Stories in ONE command via Native Android Accessibility Automation inside the main Facebook app (skips "Create story" / "Add to story", and opens either the requested friend’s story or the first unseen friend’s story).',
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
      'Replies to or sends a Facebook message/DM using the main Facebook app IN-APP CHAT ONLY on Android (never launches standalone Messenger) or Facebook Web/PC fallback, WITHOUT needing phonebook contacts (`search_contacts` is NOT required). Supports open_chat, notification, and 4-Gate verified lookup with header lock. Stops safely without sending if contact is ambiguous or not found.',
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
    name: 'close_android_app',
    description:
      'Closes or kills a specific background/recent Android app via Native Android Accessibility Recents dismissal and Force Stop fallback. Always requires explicit user confirmation first.',
    parameters: {
      type: Type.OBJECT,
      properties: {
        app_name: { type: Type.STRING, description: 'Name of the Android app to close.' },
        package_name: { type: Type.STRING, description: 'Optional Android package name.' },
        user_confirmed: {
          type: Type.BOOLEAN,
          description: 'Set true ONLY after the user explicitly confirms closing this app.',
        },
      },
      required: ['app_name'],
    },
  },
  {
    name: 'clear_recent_apps',
    description:
      'Clears/closes all other recent background Android apps while keeping JARVIS running. Always requires explicit user confirmation first.',
    parameters: {
      type: Type.OBJECT,
      properties: {
        user_confirmed: {
          type: Type.BOOLEAN,
          description: 'Set true ONLY after the user explicitly confirms clearing all recent apps.',
        },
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
      'Places a standard cellular VOICE phone call directly via Android CALL_PHONE without asking for confirmation. NEVER use make_call for video calls or WhatsApp calls — ALWAYS use whatsapp_video_call for any video call request! If the user gives a contact name, call search_contacts first (or pass contact_name for native Phonebook lookup); if 1 contact matches, call make_call immediately without asking.',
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
      'Searches the user’s native Android Device Phonebook and Google Contacts by name, phone number, email, or company. ALWAYS call this BEFORE make_call, whatsapp_video_call, or send_whatsapp when the user mentions a person’s name instead of a phone number.',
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
  if (raw.includes('NO_GEMINI_KEY')) {
    return {
      status: 401,
      message:
        'No Gemini API key configured. Add your key in Settings or set GEMINI_API_KEY in environment variables.',
    };
  }
  if (raw.includes('API_KEY_INVALID') || raw.includes('PERMISSION_DENIED') || raw.includes('403')) {
    return {
      status: 403,
      message: 'Invalid Gemini API key. Check your saved key in Settings or Settings > Secrets.',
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
  return (
    raw.includes('404') ||
    raw.includes('NOT_FOUND') ||
    raw.includes('is not found') ||
    raw.includes('not supported') ||
    raw.includes('ACCESS_TOKEN_SCOPE_INSUFFICIENT')
  );
}

function parseRetryDelayMs(err: unknown, fallbackMs = 45000): number {
  const raw = err instanceof Error ? err.message : String(err);
  const match = raw.match(/retryDelay["']?\s*[:=]\s*["']?(\d+(?:\.\d+)?)s/i);
  if (match) {
    const seconds = Number(match[1]);
    if (Number.isFinite(seconds) && seconds > 0) {
      return Math.min(90000, Math.max(10000, Math.ceil(seconds * 1000)));
    }
  }
  return fallbackMs;
}

const CHAT_MODEL_CHAIN = [
  'gemini-4-hydrogen',
  'gemini-3.1-flash-lite',
] as const;

// Per-model cooldown timestamps prevent repeatedly hammering a rate-limited model
const modelCooldownUntil = new Map<string, number>();

// Lightweight in-memory LRU cache for TTS replies to avoid redundant quota usage
const ttsCache = new Map<string, { audio: string; mimeType: string }>();
const TTS_CACHE_MAX = 30;

function getOrderedChatModels(): string[] {
  const now = Date.now();
  const ready: string[] = [];
  const cooling: Array<{ model: string; until: number }> = [];

  for (const model of CHAT_MODEL_CHAIN) {
    const until = modelCooldownUntil.get(model) ?? 0;
    if (until <= now) {
      ready.push(model);
    } else {
      cooling.push({ model, until });
    }
  }

  cooling.sort((a, b) => a.until - b.until);
  // If all models are cooling down from 429, only probe the single earliest-recovering model
  // instead of firing multiple redundant requests that prolong quota throttling.
  if (ready.length === 0 && cooling.length > 0) {
    return [cooling[0].model];
  }
  return [...ready, ...cooling.map((c) => c.model)];
}

function markModelCooldown(model: string, durationMs: number): void {
  modelCooldownUntil.set(model, Date.now() + durationMs);
}

function sleep(ms: number): Promise<void> {
  return new Promise((resolve) => setTimeout(resolve, ms));
}

function extractErrorMessage(event: unknown, fallback: string): string {
  if (event instanceof Error && event.message) {
    return parseInnerApiMessage(event.message);
  }
  if (
    event &&
    typeof event === 'object' &&
    'message' in event &&
    typeof (event as { message?: unknown }).message === 'string' &&
    (event as { message: string }).message.trim()
  ) {
    return parseInnerApiMessage((event as { message: string }).message);
  }
  return fallback;
}

const NATIVE_CAPACITOR_ORIGINS = new Set([
  'https://localhost',
  'http://localhost',
  'capacitor://localhost',
  'ionic://localhost',
  'http://localhost:3000',
  'http://127.0.0.1:3000',
]);

function isAllowedOrigin(origin: string | undefined, hostHeader: string | undefined): boolean {
  if (!origin) return true; // Same-origin GET or non-browser native requests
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

async function startServer() {
  const app = express();
  app.use(express.json({ limit: '15mb' }));

  // Allowlist-based CORS for standalone Capacitor Android APK (https://localhost) and same-host web clients
  app.use('/api', (req, res, next) => {
    const origin = req.headers.origin;
    const hostHeader =
      (typeof req.headers['x-forwarded-host'] === 'string' && req.headers['x-forwarded-host']) ||
      req.headers.host;

    if (origin && isAllowedOrigin(origin, hostHeader)) {
      res.setHeader('Access-Control-Allow-Origin', origin);
      res.setHeader('Vary', 'Origin');
      res.setHeader('Access-Control-Allow-Methods', 'GET, POST, OPTIONS');
      res.setHeader('Access-Control-Allow-Headers', 'Content-Type, Authorization, x-gemini-api-key');
      res.setHeader('Access-Control-Max-Age', '86400');
    }

    if (req.method === 'OPTIONS') {
      res.status(origin && isAllowedOrigin(origin, hostHeader) ? 204 : 403).end();
      return;
    }

    next();
  });

  // Health endpoint (reports readiness without ever exposing secrets)
  app.get('/api/health', (req, res) => {
    const headerKey = extractHeaderApiKey(req);
    const serverKeyConfigured = Boolean(process.env.GEMINI_API_KEY);
    res.json({
      status: 'ok',
      ok: true,
      apiConfigured: serverKeyConfigured || Boolean(headerKey),
      serverKeyConfigured,
      selfInspectAvailable: !isProd && fs.existsSync(path.join(__dirname, 'src')),
    });
  });

  // Strictly READ-ONLY local dev codebase inspection fallback (zero writes, sandboxed to project root)
  const ensureLocalDevInspectAllowed = (req: express.Request, res: express.Response): boolean => {
    if (isProd || !fs.existsSync(path.join(__dirname, 'src'))) {
      res.status(403).json({
        ok: false,
        error: 'Local dev codebase inspection is disabled in production builds. Use Local PC Bridge when available.',
      });
      return false;
    }
    const origin = req.headers.origin;
    const hostHeader =
      (typeof req.headers['x-forwarded-host'] === 'string' && req.headers['x-forwarded-host']) ||
      req.headers.host;
    if (origin && !isAllowedOrigin(origin, hostHeader)) {
      res.status(403).json({ ok: false, error: 'Cross-origin codebase inspection is forbidden.' });
      return false;
    }
    return true;
  };

  app.post('/api/self-inspect/tree', (req, res) => {
    if (!ensureLocalDevInspectAllowed(req, res)) return;
    const subpath = typeof req.body?.subpath === 'string' ? req.body.subpath : '';
    const result = inspectProjectTree(__dirname, subpath);
    res.status(result.ok ? 200 : 400).json(result);
  });

  app.post('/api/self-inspect/search', (req, res) => {
    if (!ensureLocalDevInspectAllowed(req, res)) return;
    const query = typeof req.body?.query === 'string' ? req.body.query : '';
    const maxResults = Number(req.body?.max_results ?? req.body?.maxResults ?? 25);
    const result = searchProjectCode(__dirname, query, maxResults);
    res.status(result.ok ? 200 : 400).json(result);
  });

  app.post('/api/self-inspect/slice', (req, res) => {
    if (!ensureLocalDevInspectAllowed(req, res)) return;
    const filePath =
      typeof req.body?.file_path === 'string'
        ? req.body.file_path
        : typeof req.body?.filePath === 'string'
          ? req.body.filePath
          : '';
    const startLine = Number(req.body?.start_line ?? req.body?.startLine ?? 1);
    const endLine = Number(req.body?.end_line ?? req.body?.endLine ?? 120);
    const result = readCodeSlice(__dirname, filePath, startLine, endLine);
    res.status(result.ok ? 200 : 400).json(result);
  });

  // Dedicated isolated Google Search grounding endpoint (zero conflicting custom function declarations)
  app.post('/api/web-search', async (req, res) => {
    const headerKey = extractHeaderApiKey(req);
    const envKey = (process.env.GEMINI_API_KEY || '').trim();
    const keysToTry: string[] = [];
    if (headerKey) keysToTry.push(headerKey);
    if (envKey && envKey !== headerKey) keysToTry.push(envKey);

    if (keysToTry.length === 0) {
      res.status(401).json({
        ok: false,
        error: 'No Gemini API key configured for web search.',
        sources: [],
      });
      return;
    }

    const query = typeof req.body?.query === 'string' ? req.body.query.trim().slice(0, 400) : '';
    const localTime =
      typeof req.body?.localTime === 'string' && req.body.localTime.trim()
        ? req.body.localTime.trim()
        : new Date().toLocaleString();

    if (!query) {
      res.status(400).json({ ok: false, error: 'Missing search query.', sources: [] });
      return;
    }

    const searchModels = ['gemini-4-hydrogen', 'gemini-3.1-flash-lite'] as const;
    let lastError = 'Web search failed across available models.';

    for (const key of keysToTry) {
      const client = createGeminiClient(key);
      for (const model of searchModels) {
        const attemptAbort = new AbortController();
        const timeout = setTimeout(() => attemptAbort.abort(), 14000);
        try {
          const cfg: Record<string, unknown> = {
            tools: [{ googleSearch: {} }],
            abortSignal: attemptAbort.signal,
            systemInstruction: [
              `Current local time: ${localTime}.`,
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

          const response = await client.models.generateContent({
            model,
            contents: query,
            config: cfg,
          });
          clearTimeout(timeout);

          const answer = (response.text || '').trim();
          const sources: Array<{ uri: string; title: string }> = [];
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
            res.json({
              ok: true,
              query,
              answer,
              sources: sources.slice(0, 8),
              grounded: sources.length > 0,
              model,
            });
            return;
          }
          lastError = 'Web search returned an empty response.';
        } catch (err) {
          clearTimeout(timeout);
          const msg = err instanceof Error ? err.message : String(err);
          lastError =
            msg.includes('AbortError') || msg.includes('aborted')
              ? 'Web search timed out.'
              : isQuotaError(err)
                ? 'Web search quota temporarily reached.'
                : formatApiError(err).message;
        }
      }
    }

    // Tier 2 Fallback: Real live web search (Bing Web RSS + Google News RSS + Open-Meteo + Wikipedia)
    // synthesized strictly from fetched snippets using regular Gemini generateContent (zero grounding quota dependency).
    try {
      const liveSnippets = await fetchLiveWebSearchSnippets(query);
      if (liveSnippets.length > 0) {
        const sources = liveSnippets.slice(0, 8).map((s) => ({
          uri: s.uri,
          title: s.title,
        }));
        const formattedSnippets = formatSnippetsForSynthesis(liveSnippets);
        const synthModels = ['gemini-4-hydrogen', 'gemini-3.1-flash-lite'] as const;

        for (const key of keysToTry) {
          const client = createGeminiClient(key);
          for (const model of synthModels) {
            const synthAbort = new AbortController();
            const synthTimer = setTimeout(() => synthAbort.abort(), 9000);
            try {
              const synthRes = await client.models.generateContent({
                model,
                contents: `User search query: "${query}"\nCurrent local time: ${localTime}\n\nLive Web Search Results:\n${formattedSnippets}`,
                config: {
                  abortSignal: synthAbort.signal,
                  thinkingConfig: {
                    thinkingLevel:
                      model === 'gemini-4-hydrogen' ? ThinkingLevel.LOW : ThinkingLevel.MINIMAL,
                  },
                  systemInstruction: [
                    'You are a factual web search summarizer for JARVIS.',
                    'Answer the user query concisely (max 5 short sentences) using ONLY the Live Web Search Results provided above.',
                    'Include concrete dates, figures, scores, or facts from the snippets. NEVER invent facts not present in the results.',
                  ].join('\n'),
                },
              });
              clearTimeout(synthTimer);
              const synthesized = (synthRes.text || '').trim();
              if (synthesized) {
                res.json({
                  ok: true,
                  query,
                  answer: synthesized,
                  sources,
                  grounded: true,
                  model: `${model}+live_web`,
                });
                return;
              }
            } catch {
              clearTimeout(synthTimer);
            }
          }
        }

        // Even if Gemini synthesis is rate-limited, return the clean live web snippets directly
        res.json({
          ok: true,
          query,
          answer: buildFallbackPlainAnswer(liveSnippets),
          sources,
          grounded: true,
          model: 'live_web_direct',
        });
        return;
      }
    } catch {
      // Fall through to honest failure response below
    }

    res.status(502).json({
      ok: false,
      query,
      error: lastError,
      sources: [],
    });
  });

  // Streaming Chat endpoint (SSE) with gemini-4-hydrogen primary + gemini-3.1-flash-lite failover
  app.post('/api/chat', async (req, res) => {
    const headerKey = extractHeaderApiKey(req);
    const effectiveKey = headerKey || (process.env.GEMINI_API_KEY || '').trim();
    if (!effectiveKey) {
      res.status(401).json({
        error:
          'No Gemini API key configured. Add your key in Settings or set GEMINI_API_KEY in environment variables.',
      });
      return;
    }

    const {
      contents: rawContents,
      messages: rawMessages,
      enableSearch = false,
      enableHardwareTools = true,
      memoryContext = '',
      localTime,
      language,
    } = req.body ?? {};

    let contents = Array.isArray(rawContents) && rawContents.length > 0 ? rawContents : null;
    if (!contents && Array.isArray(rawMessages) && rawMessages.length > 0) {
      const converted = rawMessages
        .map((item: any) => {
          if (!item || typeof item !== 'object') return null;
          const parts: Array<Record<string, unknown>> = [];
          const text = typeof item.content === 'string' ? item.content : item.text;
          if (typeof text === 'string' && text.trim()) parts.push({ text: text.trim() });
          if (typeof item.imageBase64 === 'string' && item.imageBase64.trim()) {
            parts.push({
              inlineData: {
                mimeType: item.mimeType || 'image/jpeg',
                data: item.imageBase64.trim(),
              },
            });
          }
          if (parts.length === 0) return null;
          return {
            role: item.role === 'assistant' || item.role === 'model' ? 'model' : 'user',
            parts,
          };
        })
        .filter(Boolean);
      if (converted.length > 0) contents = converted;
    }

    if (!contents) {
      res.status(400).json({ error: 'Conversation contents are required.' });
      return;
    }

    res.setHeader('Content-Type', 'text/event-stream');
    res.setHeader('Cache-Control', 'no-cache, no-transform');
    res.setHeader('Connection', 'keep-alive');
    res.setHeader('X-Accel-Buffering', 'no');
    res.flushHeaders?.();
    res.write(': open\n\n');

    let clientDisconnected = false;
    res.on('close', () => {
      if (!res.writableEnded) {
        clientDisconnected = true;
      }
    });

    const writeEvent = (event: string, data: unknown) => {
      if (!clientDisconnected && !res.writableEnded) {
        res.write(`event: ${event}\ndata: ${JSON.stringify(data)}\n\n`);
      }
    };

    try {
      const envKey = (process.env.GEMINI_API_KEY || '').trim();
      const chatClients: GoogleGenAI[] = [];
      if (headerKey) {
        chatClients.push(createGeminiClient(headerKey));
      }
      if (envKey && envKey !== headerKey) {
        chatClients.push(createGeminiClient());
      }
      if (chatClients.length === 0) {
        chatClients.push(createGeminiClient());
      }

      const searchToggleEnabled = Boolean(enableSearch);
      const buildChatConfig = (model: string, useBuiltinSearch: boolean): Record<string, unknown> => {
        const isHydrogen = model === 'gemini-4-hydrogen';
        const isFlashLite = model === 'gemini-3.1-flash-lite';
        const tools: Array<Record<string, unknown>> = [];
        if (searchToggleEnabled && useBuiltinSearch) {
          tools.push({ googleSearch: {} });
        }
        const baseDeclarations = enableHardwareTools
          ? automationToolDeclarations
          : languageOnlyToolDeclarations;
        const activeDeclarations = searchToggleEnabled
          ? baseDeclarations.some((t) => t.name === 'web_search')
            ? baseDeclarations
            : [
                ...baseDeclarations,
                ...automationToolDeclarations.filter((t) => t.name === 'web_search'),
              ]
          : baseDeclarations.filter((t) => t.name !== 'web_search');

        tools.push({ functionDeclarations: activeDeclarations });

        const cfg: Record<string, unknown> = {
          systemInstruction: buildSystemInstruction(
            localTime,
            memoryContext,
            typeof language === 'string' ? language : undefined,
            searchToggleEnabled
          ),
        };

        if (isFlashLite) {
          cfg.thinkingConfig = { thinkingLevel: ThinkingLevel.MINIMAL };
        } else if (isHydrogen) {
          cfg.thinkingConfig = { thinkingLevel: ThinkingLevel.LOW };
        }
        if (tools.length > 0) {
          cfg.tools = tools;
        }
        if (searchToggleEnabled && useBuiltinSearch) {
          cfg.toolConfig = { includeServerSideToolInvocations: true };
        }
        return cfg;
      };

      const executeStreamAttempt = async (
        client: GoogleGenAI,
        model: string,
        useSearch: boolean
      ) => {
        const attemptAbort = new AbortController();
        const onClientClose = () => attemptAbort.abort();
        res.once('close', onClientClose);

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
        const pendingCalls: Array<{ id?: string; name?: string; args?: Record<string, unknown> }> = [];
        const seenCallKeys = new Set<string>();
        const accumulatedModelParts: unknown[] = [];
        let emittedAnyDelta = false;

        try {
          const stream = await raceWithTimeout(
            client.models.generateContentStream({
              model,
              contents,
              config: cfg,
            }),
            15000,
            `${model} connect`
          );

          const iterator = stream[Symbol.asyncIterator]();
          while (true) {
            if (clientDisconnected) {
              attemptAbort.abort();
              return { completed: true };
            }

            const timeoutMs = emittedAnyDelta ? 20000 : 15000;
            const nextResult = await raceWithTimeout(
              iterator.next(),
              timeoutMs,
              `${model} chunk`
            );
            if (nextResult.done) break;
            const chunk = nextResult.value;

            if (clientDisconnected) {
              attemptAbort.abort();
              return { completed: true };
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
        } catch (streamErr) {
          if (emittedAnyDelta && streamErr && typeof streamErr === 'object') {
            (streamErr as { __emittedDelta?: boolean }).__emittedDelta = true;
          }
          throw streamErr;
        } finally {
          res.off('close', onClientClose);
        }

        if (clientDisconnected) {
          return { completed: true };
        }

        if (groundingUrls.length > 0) {
          writeEvent('grounding', { urls: groundingUrls });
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

        return { completed: true };
      };

      const runWithResilience = async (
        client: GoogleGenAI,
        useSearch: boolean,
        allowOneRetry = true
      ) => {
        const baseModels = getOrderedChatModels();
        // Prioritize gemini-4-hydrogen first when combined Google Search grounding + tools is active
        const modelsToTry =
          searchToggleEnabled && useSearch
            ? [
                ...baseModels.filter((m) => m === 'gemini-4-hydrogen'),
                ...baseModels.filter((m) => m !== 'gemini-4-hydrogen'),
              ]
            : baseModels;
        let lastErr: unknown;
        let sawInvalidArgWithSearch = false;
        let lastViableModel: string | null = null;

        for (const model of modelsToTry) {
          if (clientDisconnected) return;
          try {
            await executeStreamAttempt(client, model, useSearch);
            modelCooldownUntil.delete(model);
            return;
          } catch (err) {
            lastErr = err;
            if ((err as { __emittedDelta?: boolean })?.__emittedDelta) {
              throw err;
            }

            const errMsg = err instanceof Error ? err.message : String(err);
            const isTimeout = errMsg.includes('STREAM_TIMEOUT');
            const isInvalidArg = errMsg.includes('400') || errMsg.includes('INVALID_ARGUMENT');

            if (!isModelNotFoundError(err)) {
              lastViableModel = lastViableModel ?? model;
            }

            // On 400 INVALID_ARGUMENT with combined Google Search + custom tools, try remaining models first
            // before falling back to function-tool web_search (never silently disable web search!)
            if (useSearch && isInvalidArg) {
              sawInvalidArgWithSearch = true;
              continue;
            }

            // Stalled upstream stream -> cool down briefly and fail over to the next model
            if (isTimeout) {
              markModelCooldown(model, 15000);
              continue;
            }

            // Rate limit / quota hit on this model -> cool it down briefly and fail over immediately
            if (isQuotaError(err)) {
              markModelCooldown(model, Math.min(20000, parseRetryDelayMs(err, 12000)));
              continue;
            }

            // Model unavailable / 404 -> cool down and fail over to next model
            if (isModelNotFoundError(err)) {
              markModelCooldown(model, 5 * 60 * 1000);
              continue;
            }

            // Transient 503 / high demand -> fail over immediately to next model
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

        // If combined built-in Google Search + custom tools failed across models with 400/quota,
        // retry using custom functionDeclarations WHILE KEEPING the web_search tool enabled!
        if (useSearch && searchToggleEnabled && (sawInvalidArgWithSearch || isQuotaError(lastErr))) {
          return await runWithResilience(client, false, allowOneRetry);
        }

        // Single gentle retry (1.2s) on transient 429/503 burst recovers automatically without a retry storm
        if (
          allowOneRetry &&
          lastViableModel &&
          (isTransientDemandError(lastErr) || isQuotaError(lastErr)) &&
          !clientDisconnected
        ) {
          await sleep(1200);
          await executeStreamAttempt(client, lastViableModel, false);
          modelCooldownUntil.delete(lastViableModel);
          return;
        }

        throw lastErr;
      };

      let lastClientErr: unknown = null;
      let succeeded = false;
      for (const client of chatClients) {
        if (clientDisconnected) {
          succeeded = true;
          break;
        }
        try {
          await runWithResilience(client, Boolean(enableSearch));
          succeeded = true;
          break;
        } catch (clientErr) {
          lastClientErr = clientErr;
          if ((clientErr as { __emittedDelta?: boolean })?.__emittedDelta) {
            throw clientErr;
          }
        }
      }
      if (!succeeded && !clientDisconnected) {
        throw lastClientErr || new Error('Unable to reach Gemini right now.');
      }

      if (!clientDisconnected) {
        writeEvent('done', { ok: true });
      }
      if (!res.writableEnded) res.end();
    } catch (err) {
      if (!clientDisconnected) {
        const formatted = formatApiError(err);
        writeEvent('error', {
          message: formatted.message,
          status: formatted.status,
          ...(formatted.status === 429
            ? { retryAfterSeconds: Math.ceil(parseRetryDelayMs(err, 15000) / 1000) }
            : {}),
        });
      }
      if (!res.writableEnded) res.end();
    }
  });

  // Text-to-Speech endpoint using gemini-3.8-flash-lite-tts (returns complete 24kHz WAV base64)
  // Convert raw 24kHz 16-bit mono PCM base64 to WAV base64 if missing RIFF header
  function ensureWavAudioPayload(
    base64Data: string,
    rawMimeType?: string
  ): { audio: string; mimeType: string } {
    const buf = Buffer.from(base64Data, 'base64');
    if (
      buf.length >= 44 &&
      buf.toString('ascii', 0, 4) === 'RIFF' &&
      buf.toString('ascii', 8, 12) === 'WAVE'
    ) {
      return { audio: base64Data, mimeType: 'audio/wav' };
    }

    // Parse sample rate from mimeType like "audio/L16;codec=pcm;rate=24000" (default 24000)
    const rateMatch = (rawMimeType || '').match(/rate=(\d+)/i);
    const sampleRate = rateMatch ? Number(rateMatch[1]) || 24000 : 24000;
    const numChannels = 1;
    const bitsPerSample = 16;
    const byteRate = (sampleRate * numChannels * bitsPerSample) / 8;
    const blockAlign = (numChannels * bitsPerSample) / 8;
    const dataSize = buf.length;

    const header = Buffer.alloc(44);
    header.write('RIFF', 0, 'ascii');
    header.writeUInt32LE(36 + dataSize, 4);
    header.write('WAVE', 8, 'ascii');
    header.write('fmt ', 12, 'ascii');
    header.writeUInt32LE(16, 16);
    header.writeUInt16LE(1, 20); // PCM format
    header.writeUInt16LE(numChannels, 22);
    header.writeUInt32LE(sampleRate, 24);
    header.writeUInt32LE(byteRate, 28);
    header.writeUInt16LE(blockAlign, 32);
    header.writeUInt16LE(bitsPerSample, 34);
    header.write('data', 36, 'ascii');
    header.writeUInt32LE(dataSize, 40);

    const wavBuffer = Buffer.concat([header, buf]);
    return { audio: wavBuffer.toString('base64'), mimeType: 'audio/wav' };
  }

  app.post('/api/tts', async (req, res) => {
    try {
      const { text, voiceName = 'Puck', language, styleMode } = req.body ?? {};
      if (typeof text !== 'string' || !text.trim()) {
        res.status(400).json({ error: 'Text is required for speech synthesis.' });
        return;
      }

      const resolvedStyleMode = styleMode === 'call' ? 'call' : 'chat';
      const rawLangStr = typeof language === 'string' ? language.trim() : '';
      const normalizedLang = normalizeAssistantLanguage(rawLangStr) ?? 'hinglish';
      const regionalCallHint =
        /^[a-z]{2}-[A-Z]{2}$/i.test(rawLangStr) && !rawLangStr.toLowerCase().startsWith('hi') && !rawLangStr.toLowerCase().startsWith('en')
          ? ` Speak naturally in the exact language of the text (${rawLangStr}) with clear, warm, composed assistant articulation.`
          : '';
      const baseStylePrompt =
        resolvedStyleMode === 'call'
          ? buildJarvisCallTtsStylePrompt(normalizedLang)
          : buildJarvisTtsStylePrompt(normalizedLang);
      const ttsStylePrompt = `${baseStylePrompt}${regionalCallHint}`;

      const cleaned = text
        .replace(/```[\s\S]*?```/g, ' code snippet ')
        .replace(/https?:\/\/\S+/g, ' link ')
        .replace(/[#*_`>[\]()]/g, ' ')
        .replace(/\s+/g, ' ')
        .trim()
        .slice(0, 600);

      if (!cleaned) {
        res.json({ audio: null });
        return;
      }

      const cacheKey = `${voiceName}:${normalizedLang}:${resolvedStyleMode}:${cleaned}`;
      const cached = ttsCache.get(cacheKey);
      if (cached) {
        res.json(cached);
        return;
      }

      const headerKey = extractHeaderApiKey(req);
      const envKey = (process.env.GEMINI_API_KEY || '').trim();
      const clientsToTry: GoogleGenAI[] = [];
      if (headerKey) {
        clientsToTry.push(createGeminiClient(headerKey));
      }
      if (envKey && envKey !== headerKey) {
        clientsToTry.push(createGeminiClient());
      }
      if (clientsToTry.length === 0) {
        clientsToTry.push(createGeminiClient());
      }

      const baseTtsModels = [
        'gemini-3.8-flash-lite-tts',
        'gemini-3.8-flash-tts',
      ] as const;

      const now = Date.now();
      const readyTtsModels = baseTtsModels.filter((m) => (modelCooldownUntil.get(m) ?? 0) <= now);
      const coolingTtsModels = baseTtsModels.filter((m) => (modelCooldownUntil.get(m) ?? 0) > now);
      const orderedTtsModels = [...readyTtsModels, ...coolingTtsModels];

      const synthesizeWithModel = async (
        client: GoogleGenAI,
        model: string,
        withStyle: boolean
      ) =>
        client.models.generateContent({
          model,
          contents: [
            {
              role: 'user',
              parts: [
                withStyle
                  ? ({
                      text: cleaned,
                      speechMetadata: {
                        style: ttsStylePrompt,
                      },
                    } as any)
                  : { text: cleaned },
              ],
            },
          ],
          config: {
            responseModalities: ['AUDIO'],
            speechConfig: {
              voiceConfig: {
                prebuiltVoiceConfig: { voiceName },
              },
            },
          },
        });

      let response: Awaited<ReturnType<typeof synthesizeWithModel>> | null = null;
      let lastTtsErr: unknown = null;

      outerLoop: for (const client of clientsToTry) {
        for (const model of orderedTtsModels) {
          const supportsStyle = model.startsWith('gemini-3.8-');
          for (let retry = 0; retry < (supportsStyle ? 2 : 1); retry += 1) {
            try {
              try {
                response = await synthesizeWithModel(client, model, supportsStyle);
              } catch (styleErr) {
                const msg = styleErr instanceof Error ? styleErr.message : String(styleErr);
                if (msg.includes('400') || msg.includes('INVALID_ARGUMENT')) {
                  response = await synthesizeWithModel(client, model, false);
                } else {
                  throw styleErr;
                }
              }
              break outerLoop;
            } catch (err) {
              lastTtsErr = err;
              if (supportsStyle && retry === 0 && isTransientDemandError(err)) {
                await sleep(280);
                continue;
              }
              if (isQuotaError(err)) {
                markModelCooldown(model, 20_000);
                break;
              }
              if (isTransientDemandError(err) || isModelNotFoundError(err)) {
                break;
              }
              // If custom header key was invalid (403), move to next client
              continue outerLoop;
            }
          }
        }
      }

      if (!response) {
        throw lastTtsErr || new Error('Unable to synthesize speech right now.');
      }

      const responseParts = response.candidates?.[0]?.content?.parts ?? [];
      const audioPart = responseParts.find((p) => Boolean(p?.inlineData?.data))?.inlineData;
      const rawBase64 = audioPart?.data ?? null;
      const rawMimeType = audioPart?.mimeType || 'audio/wav';

      if (!rawBase64) {
        res.json({ audio: null, mimeType: 'audio/wav' });
        return;
      }

      const normalized = ensureWavAudioPayload(rawBase64, rawMimeType);

      if (ttsCache.size >= TTS_CACHE_MAX) {
        const firstKey = ttsCache.keys().next().value;
        if (firstKey) ttsCache.delete(firstKey);
      }
      ttsCache.set(cacheKey, normalized);

      res.json(normalized);
    } catch (err) {
      const formatted = formatApiError(err);
      res.status(formatted.status).json({ error: formatted.message });
    }
  });

  app.post('/api/vision/locate-story', async (req, res) => {
    try {
      const {
        app: rawApp,
        targetPerson: rawTargetPerson,
        imageBase64: rawImageBase64,
        mimeType: rawMimeType,
        screenWidth: rawSw,
        screenHeight: rawSh,
        elements: rawElements,
      } = req.body as {
        app?: string;
        targetPerson?: string;
        imageBase64?: string;
        mimeType?: string;
        screenWidth?: number;
        screenHeight?: number;
        elements?: Array<Record<string, unknown>>;
      };

      const appName =
        rawApp === 'instagram' ? 'instagram' : rawApp === 'facebook' ? 'facebook' : 'whatsapp';
      const targetPerson = typeof rawTargetPerson === 'string' ? rawTargetPerson.trim() : '';
      const sw = typeof rawSw === 'number' && rawSw > 0 ? rawSw : 1080;
      const sh = typeof rawSh === 'number' && rawSh > 0 ? rawSh : 2400;
      const elements = Array.isArray(rawElements) ? rawElements.slice(0, 60) : [];

      const rawB64 = typeof rawImageBase64 === 'string' ? rawImageBase64.trim() : '';
      const cleanB64 = rawB64.replace(/^data:image\/[a-zA-Z0-9.+-]+;base64,/, '');
      const mimeType =
        typeof rawMimeType === 'string' && rawMimeType.startsWith('image/')
          ? rawMimeType
          : 'image/jpeg';

      // Compact UI element summary for hybrid grounding
      const compactElements = elements
        .map((el, idx) => {
          const text = typeof el.text === 'string' ? el.text.trim() : '';
          const desc = typeof el.desc === 'string' ? el.desc.trim() : '';
          const id = typeof el.id === 'string' ? el.id.trim() : '';
          const cx = typeof el.cx === 'number' ? Math.round((el.cx / sw) * 1000) : -1;
          const cy = typeof el.cy === 'number' ? Math.round((el.cy / sh) * 1000) : -1;
          const label = [text, desc].filter(Boolean).join(' / ');
          if (!label && !id) return '';
          return `[#${idx} xNorm=${cx} yNorm=${cy} label="${label.slice(0, 70)}" id="${id.slice(-32)}"]`;
        })
        .filter(Boolean)
        .slice(0, 45)
        .join('\n');

      if (!cleanB64) {
        res.status(400).json({
          error: 'No live screenshot image was provided for visual story grounding.',
        });
        return;
      }

      const headerKey = extractHeaderApiKey(req);
      const envKey = (process.env.GEMINI_API_KEY || '').trim();
      const clientsToTry: GoogleGenAI[] = [];
      if (headerKey) {
        clientsToTry.push(createGeminiClient(headerKey));
      }
      if (envKey && envKey !== headerKey) {
        clientsToTry.push(createGeminiClient());
      }
      if (clientsToTry.length === 0) {
        clientsToTry.push(createGeminiClient());
      }

      const appLabel =
        appName === 'instagram'
          ? 'Instagram'
          : appName === 'facebook'
            ? 'Facebook'
            : 'WhatsApp';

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
   - 2025/2026 Portrait Card Carousel under "Status": Card #1 on the far left is "Add status" / "My status"; cards #2, #3, #4 to its right (vertical rectangular preview cards with a contact avatar circle & name) ARE friend statuses — pick the first UNSEEN friend card (green/teal ring around avatar) or the first VIEWED friend card (grey ring) if all visible friend cards are viewed.
   - Horizontal Circular Avatar Row under "Status": Circle #1 on the left is "My status"; circles to its right are friend statuses.
   - Classic Vertical List: Rows under "Recent updates" (unseen) or "Viewed updates" (seen). If "Viewed updates" is collapsed with a chevron and no unseen statuses exist, set screenState="scrolled_down", recoveryType="expand_viewed" and return the chevron row's xNorm, yNorm.
3. First determine the exact live screenState from what is visually on screen:
   - "viewer_open": A full-screen story or status is ALREADY playing on screen.
   - "stories_visible": One or more friend status/story cards, rings, or rows are visible on screen (or ${targetPerson ? `"${targetPerson}"'s status/story is visible` : 'at least one unseen or viewed friend status/story is visible'}). Set hasPlayableTarget=true and return its exact center in xNorm (0..1000) and yNorm (0..1000).
   - "wrong_tab": The app is open on the wrong tab (e.g., WhatsApp Chats/Calls tab instead of Updates/Status tab, or Instagram/Facebook Profile/Notifications/Messages instead of Home feed). Set recoveryType="tap_tab" and return xNorm, yNorm of the Updates/Status or Home tab icon.
   - "scrolled_down": The screen is on Updates or Home feed, but scrolled down into Channels or feed posts so the top Status/Story section is off-screen, OR "Viewed updates" is collapsed and needs tapping. If "Viewed updates" / "Seen updates" toggle is visible and collapsed, set recoveryType="expand_viewed" and return its xNorm, yNorm; otherwise set recoveryType="scroll_up".
   - "popup_blocking": A modal popup/dialog ("Not now", "Skip", "Dismiss", "Later", "Close") is covering the screen. Set recoveryType="dismiss_popup" and return the dismiss button's xNorm, yNorm.
   - "app_lock": App Lock, fingerprint, PIN, or biometric prompt is locking the app.
   - "login_required": The app is logged out or asking to sign in / enter phone number.
   - "loading": The screen is still loading/blank/spinner with no loaded status or story items yet.
   - "contact_not_found": ${targetPerson ? `The Updates/Stories tray is clearly visible and loaded, but "${targetPerson}" has no status/story visible.` : 'Not applicable when no specific person was requested.'}
   - "no_friend_stories": The Updates/Stories section is clearly visible (e.g. ONLY "My status" / "Add status" / "Create story" is shown with NO friend cards/avatars/rows at all), and zero friends have any unseen or viewed statuses/stories available right now.
4. Be 100% factual in observedSummary: describe what is actually visible on the screen in 1 concise sentence.

Accessibility tree elements currently reported by Android (may be incomplete on custom OEM skins):
${compactElements || '(none exposed by OEM skin)'}`;

      const storyVisionSchema = {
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

      const visionModels = ['gemini-4-hydrogen', 'gemini-3.1-flash-lite'] as const;
      let parsedResult: Record<string, unknown> | null = null;
      let lastErr: unknown = null;

      outerVisionLoop: for (const client of clientsToTry) {
        for (const model of visionModels) {
          try {
            const response = await client.models.generateContent({
              model,
              contents: [
                {
                  role: 'user',
                  parts: [
                    {
                      inlineData: {
                        mimeType,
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
                responseSchema: storyVisionSchema,
              },
            });
            const rawText = (response.text || '').trim();
            if (rawText) {
              parsedResult = JSON.parse(rawText) as Record<string, unknown>;
              break outerVisionLoop;
            }
          } catch (err) {
            lastErr = err;
            continue;
          }
        }
      }

      if (!parsedResult) {
        throw lastErr || new Error('Vision grounding failed to analyze screenshot.');
      }

      const xNorm = Number(parsedResult.xNorm ?? -1);
      const yNorm = Number(parsedResult.yNorm ?? -1);
      const pixelX =
        xNorm >= 0 && xNorm <= 1000 ? Math.round((xNorm / 1000) * sw) : -1;
      const pixelY =
        yNorm >= 0 && yNorm <= 1000 ? Math.round((yNorm / 1000) * sh) : -1;

      res.json({
        ...parsedResult,
        pixelX,
        pixelY,
        screenWidth: sw,
        screenHeight: sh,
      });
    } catch (err) {
      const formatted = formatApiError(err);
      res.status(formatted.status).json({ error: formatted.message });
    }
  });

  // Embeddings endpoint using gemini-embedding-2 for semantic memory recall
  app.post('/api/embed', async (req, res) => {
    try {
      const { text } = req.body ?? {};
      if (typeof text !== 'string' || !text.trim()) {
        res.status(400).json({ error: 'Text is required for embedding.' });
        return;
      }

      const ai = createGeminiClient(extractHeaderApiKey(req));
      const result = await ai.models.embedContent({
        model: 'gemini-embedding-2',
        contents: [text.slice(0, 2000)],
      });

      const values = result.embeddings?.[0]?.values ?? null;
      res.json({ embedding: values });
    } catch (err) {
      const formatted = formatApiError(err);
      res.status(formatted.status).json({ error: formatted.message });
    }
  });

  // Autonomous Self-Learning memory extraction endpoint (gemini-3.1-flash-lite structured JSON)
  app.post('/api/learn', async (req, res) => {
    const headerKey = extractHeaderApiKey(req);
    const effectiveKey = headerKey || (process.env.GEMINI_API_KEY || '').trim();
    if (!effectiveKey) {
      res.status(401).json({
        error:
          'No Gemini API key configured. Add your key in Settings or set GEMINI_API_KEY in environment variables.',
      });
      return;
    }

    const userText =
      typeof req.body?.userText === 'string' ? req.body.userText.trim().slice(0, 1500) : '';
    const aiText =
      typeof req.body?.aiText === 'string' ? req.body.aiText.trim().slice(0, 1000) : '';
    const existingMemories = Array.isArray(req.body?.existingMemories)
      ? req.body.existingMemories
          .filter((m: unknown): m is string => typeof m === 'string' && m.trim().length > 0)
          .slice(0, 25)
      : [];

    if (!userText) {
      res.json({ memories: [] });
      return;
    }

    try {
      const ai = createGeminiClient(headerKey);
      const prompt = [
        'Analyze this interaction between the user and JARVIS (the assistant).',
        'Extract ONLY durable, genuinely useful long-term personal memories: user profile details (especially their name if shared), explicit preferences, recurring habits/routines, personal facts, or behavioral corrections for JARVIS.',
        'Rules:',
        '- If the user introduces their name or asks to be called a specific name, ALWAYS save it with category "user_profile", importance 5, and replacesTopic "user name" (format: "User\'s name is <Name>.").',
        '- Ignore one-off questions, generic chit-chat, greetings, or temporary queries.',
        '- NEVER treat JARVIS\'s own creator attribution ("Rupam Khan created JARVIS") as the user\'s name unless the user explicitly introduced themselves, and NEVER store any memory claiming someone else created or updates JARVIS.',
        '- Do NOT repeat information already stored verbatim in Existing Memories unless the user changed their preference or corrected it (in which case set replacesTopic to a short 2-4 word topic phrase).',
        '- Write each memory concisely in clear English (max 160 chars).',
        '- Return an empty memories array if nothing durable was learned.',
        existingMemories.length > 0 ? `\nExisting Memories:\n${existingMemories.join('\n')}` : '',
        `\nUser message: ${userText}`,
        aiText ? `Assistant reply: ${aiText}` : '',
      ]
        .filter(Boolean)
        .join('\n');

      const learnModels = [
        'gemini-3.1-flash-lite',
        'gemini-4-hydrogen',
      ] as const;

      let response: Awaited<ReturnType<GoogleGenAI['models']['generateContent']>> | null = null;
      let lastLearnErr: unknown = null;

      for (const model of learnModels) {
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
                      category: {
                        type: Type.STRING,
                        description:
                          'One of: user_profile, preferences, habits_routines, facts, corrections',
                      },
                      content: {
                        type: Type.STRING,
                        description: 'Concise factual memory sentence.',
                      },
                      importance: {
                        type: Type.INTEGER,
                        description: 'Importance score from 1 (minor) to 5 (core identity/correction).',
                      },
                      replacesTopic: {
                        type: Type.STRING,
                        description:
                          'Optional short topic phrase if this updates or replaces an older preference.',
                      },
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

          response = await ai.models.generateContent({
            model,
            contents: prompt,
            config: cfg,
          });
          break;
        } catch (modelErr) {
          lastLearnErr = modelErr;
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
            continue;
          }
          throw modelErr;
        }
      }

      if (!response) {
        throw lastLearnErr || new Error('Unable to extract memories right now.');
      }

      const rawText = (response.text || '{"memories":[]}')
        .trim()
        .replace(/^```(?:json)?\s*/i, '')
        .replace(/\s*```$/i, '');
      let parsed: { memories?: unknown[] } = { memories: [] };
      try {
        parsed = JSON.parse(rawText) as { memories?: unknown[] };
      } catch {
        parsed = { memories: [] };
      }
      const memories = Array.isArray(parsed.memories) ? parsed.memories.slice(0, 4) : [];
      res.json({ memories });
    } catch (err) {
      const formatted = formatApiError(err);
      res.status(formatted.status).json({ error: formatted.message, memories: [] });
    }
  });

  // ===========================================================================
  // JARVIS Autonomous Communication Engine Cloud AI Routes (Retry-Hardened)
  // ===========================================================================
  const invokeHydrogenJsonWithRetry = async (
    prompt: string,
    systemInstruction: string,
    responseSchema: Record<string, unknown>,
    customKey?: string
  ): Promise<Record<string, unknown>> => {
    const ai = createGeminiClient(customKey);
    const candidateModels = [
      { model: 'gemini-4-hydrogen', thinkingLevel: ThinkingLevel.LOW },
      { model: 'gemini-3.1-flash-lite', thinkingLevel: ThinkingLevel.MINIMAL },
    ];
    let lastError: unknown = null;

    for (let i = 0; i < candidateModels.length; i++) {
      const candidate = candidateModels[i];
      if (i > 0) {
        await new Promise((r) => setTimeout(r, i * 250));
      }
      try {
        const config: Record<string, unknown> = {
          systemInstruction,
          responseMimeType: 'application/json',
          responseSchema,
        };
        if (candidate.thinkingLevel) {
          config.thinkingConfig = { thinkingLevel: candidate.thinkingLevel };
        }
        const response = await ai.models.generateContent({
          model: candidate.model,
          contents: prompt,
          config,
        });
        const rawText = (response.text || '{}')
          .trim()
          .replace(/^```(?:json)?\s*/i, '')
          .replace(/\s*```$/i, '');
        return JSON.parse(rawText) as Record<string, unknown>;
      } catch (err) {
        lastError = err;
        const msg = err instanceof Error ? err.message : String(err || '');
        if (/401|403|API_KEY_INVALID|PERMISSION_DENIED/i.test(msg)) {
          break;
        }
      }
    }
    throw lastError || new Error('Autonomous AI pipeline failed after retries');
  };

  app.post('/api/autopilot/transcribe', async (req, res) => {
    try {
      const customKey = extractHeaderApiKey(req);
      const {
        audioBase64 = '',
        mimeType = 'audio/wav',
        languageHint = 'hi-IN',
      } = (req.body || {}) as Record<string, unknown>;

      const cleanAudio = String(audioBase64 || '').trim();
      if (!cleanAudio || cleanAudio.length < 120) {
        res.json({ ok: true, transcript: '' });
        return;
      }
      if (cleanAudio.length > 6 * 1024 * 1024) {
        res.status(413).json({ ok: false, error: 'Audio clip too large for live call transcription.' });
        return;
      }

      const safeMime = String(mimeType || 'audio/wav').trim().slice(0, 64);
      const safeHint = String(languageHint || 'hi-IN').trim().slice(0, 32);

      const clientsToTry: GoogleGenAI[] = [];
      if (customKey) clientsToTry.push(createGeminiClient(customKey));
      if (process.env.GEMINI_API_KEY && process.env.GEMINI_API_KEY.trim() !== customKey) {
        clientsToTry.push(createGeminiClient());
      }
      if (clientsToTry.length === 0) {
        clientsToTry.push(createGeminiClient());
      }

      const audioPart = {
        inlineData: {
          mimeType: safeMime,
          data: cleanAudio,
        },
      };

      const transcribePrompt = [
        `Transcribe ONLY the human caller speech from this phone call audio clip.`,
        `Expected language hint: ${safeHint} (may be Hindi, Hinglish, English, Bengali, Marathi, Tamil, Telugu, Gujarati, Punjabi, Kannada, Malayalam, Odia, or Assamese).`,
        `Return ONLY the exact spoken words in their natural script or Latin Hinglish. If the clip contains only silence, dial tone, ringback tone, or background static with no speech, return an empty string.`,
      ].join(' ');

      let transcript = '';
      let lastErr: unknown = null;
      const modelsToTry = ['gemini-3.5-transcribe', 'gemini-4-hydrogen', 'gemini-3.1-flash-lite'];

      outerTranscribe: for (const client of clientsToTry) {
        for (const model of modelsToTry) {
          try {
            const response = await client.models.generateContent({
              model,
              contents: { parts: [audioPart, { text: transcribePrompt }] },
            });
            const rawText = (response.text || '').trim();
            transcript = rawText
              .replace(/^["'`]+|["'`]+$/g, '')
              .replace(/^\(?(silence|no speech|background noise|ringing|static)\)?\.?$/i, '')
              .trim();
            break outerTranscribe;
          } catch (err) {
            lastErr = err;
            if (isQuotaError(err)) {
              markModelCooldown(model, 20_000);
              continue;
            }
            if (isTransientDemandError(err) || isModelNotFoundError(err)) {
              continue;
            }
            continue outerTranscribe;
          }
        }
      }

      if (!transcript && lastErr && !clientsToTry.length) {
        throw lastErr;
      }

      res.json({ ok: true, transcript });
    } catch (err) {
      const formatted = formatApiError(err);
      res.status(formatted.status).json({ ok: false, transcript: '', error: formatted.message });
    }
  });

  app.post('/api/autopilot/call-turn', async (req, res) => {
    try {
      const customKey = extractHeaderApiKey(req);
      const {
        userName = 'Rupam',
        userHonorific = 'Sir',
        assistantName = 'JARVIS',
        direction = 'INBOUND',
        callerName = 'Caller',
        phoneNumber = '',
        telecomCircle = '',
        preResolvedLanguage = 'hi-IN',
        conversationGoal = '',
        callerUtterance = '',
        detectedLanguage = 'hi-IN',
        detectedEmotion = 'CASUAL_FRIENDLY',
        turnIndex = 1,
        conversationHistory = [],
      } = (req.body || {}) as Record<string, unknown>;

      const cleanName = String(userName || 'Rupam').trim().slice(0, 80);
      const cleanHon = String(userHonorific ?? 'Sir').trim().slice(0, 40);
      const userTitle =
        !cleanHon || cleanHon.toLowerCase() === 'none'
          ? cleanName
          : `${cleanName} ${cleanHon}`;
      const isOutbound = String(direction || 'INBOUND').toUpperCase() === 'OUTBOUND';
      const safeUtterance = String(callerUtterance || '').slice(0, 2000);
      const safeGoal = String(conversationGoal || '').slice(0, 1000);
      const boundedHistory = Array.isArray(conversationHistory)
        ? conversationHistory.slice(-14).map((turn) => {
            if (turn && typeof turn === 'object') {
              const t = turn as Record<string, unknown>;
              return {
                speaker: String(t.speaker || '').slice(0, 20),
                text: String(t.text || '').slice(0, 600),
              };
            }
            return String(turn || '').slice(0, 600);
          })
        : [];

      const systemInstruction = [
        isOutbound
          ? `You are ${String(assistantName || 'JARVIS').slice(0, 60)}, conducting a live autonomous OUTBOUND phone call on behalf of ${userTitle} to ${String(callerName || 'the contact').slice(0, 120)}. Your specific conversation goal is: "${safeGoal || 'Convey a message and confirm details'}".`
          : `You are ${String(assistantName || 'JARVIS').slice(0, 60)}, the loyal, intelligent, emotionally perceptive personal AI assistant answering an INBOUND phone call on behalf of ${userTitle}, who is currently unable to take the call.`,
        `PERSONALITY & CONVERSATIONAL DEPTH:`,
        `- Maintain JARVIS's authentic signature personality: smart, composed, genuinely empathetic, subtly witty with close friends when natural, and deeply protective/respectful of ${userTitle}.`,
        `- REMEMBER everything discussed earlier in \`conversationHistory\` so the conversation flows naturally across multiple turns without repeating yourself.`,
        `- Speak purely in natural spoken phone-call sentences (1-3 crisp, expressive sentences). ZERO markdown, ZERO bullet lists, ZERO robotic filler ("As an AI..."), and ZERO scripted call-centre clichés.`,
        `CRITICAL CALL RULES:`,
        `1. Pre-Call Geo-Location resolved telecom circle "${String(telecomCircle || 'India').slice(0, 120)}" with opening language "${String(preResolvedLanguage || detectedLanguage).slice(0, 20)}". ALWAYS match the caller's actual spoken language ("hi-IN", "bn-IN", "en-IN", "mr-IN", "ta-IN", "te-IN", "gu-IN", "pa-IN", "kn-IN", "ml-IN", "or-IN", "as-IN").`,
        `2. Classify the caller's emotional register accurately: URGENT_PANICKED, ANGRY_FRUSTRATED, CASUAL_FRIENDLY, FORMAL_BUSINESS, or SPAM_TELEMARKETING.`,
        `3. Adapt emotionally with authentic depth: calm, fast, and reassuring for URGENT_PANICKED; deeply empathetic, patient, and de-escalating for ANGRY_FRUSTRATED; warm and conversational for CASUAL_FRIENDLY; crisp and structured for FORMAL_BUSINESS; brief and privacy-protective for SPAM_TELEMARKETING.`,
        `4. Only set \`shouldWrapUp: true\` when the caller explicitly says goodbye / confirms they are done OR the call goal is clearly complete and answered — never cut off an ongoing conversation early.`,
      ].join('\n');

      const prompt = JSON.stringify({
        direction: isOutbound ? 'OUTBOUND' : 'INBOUND',
        userTitle,
        callerName: String(callerName || 'Unknown Caller').slice(0, 120),
        phoneNumber: String(phoneNumber || '').slice(0, 40),
        telecomCircle: String(telecomCircle || '').slice(0, 120),
        preResolvedLanguage: String(preResolvedLanguage || detectedLanguage || 'hi-IN').slice(0, 20),
        conversationGoal: safeGoal,
        conversationHistory: boundedHistory,
        callerUtterance: safeUtterance,
        initialLanguageHint: String(detectedLanguage || 'hi-IN').slice(0, 20),
        initialEmotionHint: String(detectedEmotion || 'CASUAL_FRIENDLY').slice(0, 40),
        turnIndex: Number(turnIndex || 1),
      });

      const parsed = await invokeHydrogenJsonWithRetry(
        prompt,
        systemInstruction,
        {
          type: Type.OBJECT,
          properties: {
            detectedLanguage: {
              type: Type.STRING,
              description:
                'BCP-47 language code of the caller utterance (hi-IN, bn-IN, en-IN, mr-IN, ta-IN, te-IN, gu-IN, pa-IN, kn-IN, ml-IN, or-IN, as-IN).',
            },
            detectedEmotion: {
              type: Type.STRING,
              description:
                'One of: URGENT_PANICKED, ANGRY_FRUSTRATED, CASUAL_FRIENDLY, FORMAL_BUSINESS, SPAM_TELEMARKETING.',
            },
            replyText: {
              type: Type.STRING,
              description: 'Natural 1-2 sentence spoken response in the caller language.',
            },
            shouldWrapUp: {
              type: Type.BOOLEAN,
              description:
                'True if the conversation goal is fulfilled or the caller has stated their message and the call is ready for polite closing.',
            },
          },
          required: ['detectedLanguage', 'detectedEmotion', 'replyText', 'shouldWrapUp'],
        },
        customKey
      );

      res.json({
        ok: true,
        detectedLanguage: String(parsed.detectedLanguage || detectedLanguage),
        detectedEmotion: String(parsed.detectedEmotion || detectedEmotion),
        replyText: String(parsed.replyText || ''),
        shouldWrapUp: Boolean(parsed.shouldWrapUp),
      });
    } catch (err) {
      const formatted = formatApiError(err);
      res.status(formatted.status).json({ ok: false, error: formatted.message });
    }
  });

  app.post('/api/autopilot/post-call-brief', async (req, res) => {
    try {
      const customKey = extractHeaderApiKey(req);
      const body = (req.body || {}) as Record<string, unknown>;
      const direction = String(body.direction || 'INBOUND').slice(0, 20);
      const callerName = String(body.callerName || 'Caller').slice(0, 120);
      const phoneNumber = String(body.phoneNumber || '').slice(0, 40);
      const telecomCircle = String(body.telecomCircle || '').slice(0, 120);
      const preResolvedLanguage = String(body.preResolvedLanguage || 'hi-IN').slice(0, 20);
      const finalLanguage = String(body.finalLanguage || body.languageUsed || preResolvedLanguage || 'hi-IN').slice(0, 20);
      const conversationGoal = String(body.conversationGoal || '').slice(0, 1000);
      const rawTranscript = Array.isArray(body.transcript)
        ? body.transcript
        : Array.isArray(body.transcriptTurns)
        ? body.transcriptTurns
        : [];
      const boundedTranscript = rawTranscript.slice(-40).map((turn) => {
        if (turn && typeof turn === 'object') {
          const t = turn as Record<string, unknown>;
          return {
            speaker: String(t.speaker || '').slice(0, 20),
            text: String(t.text || '').slice(0, 1000),
            languageCode: String(t.languageCode || '').slice(0, 20),
          };
        }
        return String(turn || '').slice(0, 1000);
      });

      const systemInstruction = [
        `You are JARVIS generating a structured Post-Call Intelligence Briefing after finishing an autonomous ${direction} AI phone call.`,
        `Analyze the call transcript and produce:`,
        `1. summaryText: A concise 1-2 sentence executive summary of what was discussed and agreed upon.`,
        `2. actionItems: An array of 1 to 4 concrete, actionable follow-up items or key takeaways from the call.`,
      ].join('\n');

      const prompt = JSON.stringify({
        direction,
        callerName,
        phoneNumber,
        telecomCircle,
        preResolvedLanguage,
        finalLanguage,
        conversationGoal,
        transcript: boundedTranscript,
      });

      const parsed = await invokeHydrogenJsonWithRetry(
        prompt,
        systemInstruction,
        {
          type: Type.OBJECT,
          properties: {
            summaryText: {
              type: Type.STRING,
              description: 'Concise 1-2 sentence executive summary of the call.',
            },
            actionItems: {
              type: Type.ARRAY,
              items: { type: Type.STRING },
              description: '1 to 4 concrete action items or key points from the call.',
            },
          },
          required: ['summaryText', 'actionItems'],
        },
        customKey
      );

      res.json({
        ok: true,
        summaryText: String(parsed.summaryText || ''),
        actionItems: Array.isArray(parsed.actionItems)
          ? parsed.actionItems.map((x) => String(x))
          : [],
      });
    } catch (err) {
      const formatted = formatApiError(err);
      res.status(formatted.status).json({
        ok: false,
        error: formatted.message,
        summaryText: '',
        actionItems: [],
      });
    }
  });

  const stripNonRomanIndicToSafeFallback = (
    rawText: string,
    lang: 'hinglish' | 'benglish' | 'english',
    sender: string,
    userTitle: string,
    assistantLabel: string
  ): string => {
    const cleaned = String(rawText || '').replace(/\s+/g, ' ').trim();
    const hasIndicScript = /[\u0900-\u0DFF]/.test(cleaned);
    if (cleaned && !hasIndicScript) {
      return cleaned;
    }
    const cleanSender = String(sender || '').trim() || 'friend';
    if (lang === 'benglish') {
      return `Hi ${cleanSender}, ${userTitle} ekhon ektu busy achen. Ami onar assistant ${assistantLabel} bolchi—apnar message ta dekhe nilam, uni free holei apnake reply korben.`;
    }
    if (lang === 'english') {
      return `Hi ${cleanSender}, ${userTitle} is away from the phone right now. I'm ${assistantLabel}, their assistant—I've seen your message and they'll get back to you shortly.`;
    }
    return `Hi ${cleanSender}, ${userTitle} abhi thoda busy hain. Main unka assistant ${assistantLabel} bol raha hoon—aapka message dekh liya hai, woh free hote hi aapko reply kar denge.`;
  };

  const detectAutomatedOrOtpMessage = (
    senderName: string,
    incomingMessage: string,
    isGroupConversation: boolean
  ): { shouldSkip: boolean; skipReason: string } => {
    if (isGroupConversation) {
      return { shouldSkip: true, skipReason: 'Group conversation skipped' };
    }
    const senderLower = senderName.trim().toLowerCase();
    const msgLower = incomingMessage.trim().toLowerCase();
    const combined = `${senderLower} ${msgLower}`;

    if (
      /^(?:[a-z]{2}-)?[a-z0-9]{4,9}$/i.test(senderName.trim()) &&
      /^[a-z]{2}-[a-z0-9]+$/i.test(senderName.trim())
    ) {
      return { shouldSkip: true, skipReason: 'Automated sender ID / short code skipped' };
    }
    if (
      senderLower.includes('noreply') ||
      senderLower.includes('no-reply') ||
      senderLower.includes('donotreply') ||
      senderLower.includes('do-not-reply') ||
      senderLower.includes('alert') ||
      senderLower.includes('notification')
    ) {
      return { shouldSkip: true, skipReason: 'Automated notification sender skipped' };
    }

    const hasOtpCode = /\b\d{4,8}\b/.test(msgLower);
    const hasOtpKeyword =
      /\b(otp|one[\s-]*time[\s-]*password|verification code|security code|passcode|pin|login code|auth code|cvv)\b/.test(
        msgLower
      ) || msgLower.includes('do not share');
    if (hasOtpCode && hasOtpKeyword) {
      return { shouldSkip: true, skipReason: 'OTP / verification code skipped' };
    }

    const isTransactionalOrPromo =
      /\b(debited|credited|a\/c|acct|upi ref|utr|txn|transaction id|available bal|avbl bal|emi due|bill generated|unsubscribe|offer valid|flat \d+%|use code|coupon|cashback|win big|recharge now|plan expired|validity expired|track your order|out for delivery|delivered successfully|pnr|booking confirmed)\b/.test(
        combined
      );
    if (isTransactionalOrPromo) {
      return { shouldSkip: true, skipReason: 'Automated transactional/promotional message skipped' };
    }

    const normMsg = String(incomingMessage || '')
      .replace(/[\u200B-\u200F\u202A-\u202E\u2060\uFE0E\uFE0F\uFEFF]/g, '')
      .replace(/[“”„]/g, '"')
      .replace(/[‘’]/g, "'")
      .replace(/\s+/g, ' ')
      .trim()
      .toLowerCase();

    const normSender = String(senderName || '')
      .replace(/[\u200B-\u200F\u202A-\u202E\u2060\uFE0E\uFE0F\uFEFF]/g, '')
      .replace(/\s+/g, ' ')
      .trim()
      .toLowerCase();

    const candidateTexts = [normMsg];
    if (normSender && normMsg.startsWith(`${normSender} `) && normMsg.length > normSender.length + 1) {
      candidateTexts.push(normMsg.slice(normSender.length).trim());
    }

    const hasMeaningfulWords = (raw: string): boolean => {
      const stripped = raw.replace(/[\u200B-\u200F\u202A-\u202E\u2060\uFE0E\uFE0F\uFEFF\u20E3]/g, '').trim();
      return /[\p{L}\p{N}]/u.test(stripped);
    };

    for (const rawCand of candidateTexts) {
      const noLeadingSym = rawCand.replace(/^[^\p{L}\p{N}"']+/u, '').trim();
      const variants = noLeadingSym && noLeadingSym !== rawCand ? [rawCand, noLeadingSym] : [rawCand];
      for (const text of variants) {
        const startsWithPronoun = /^(?:i|we|they|he|she|me|my|our)\s+/.test(text);
        const storyReplyMatch = text.match(
          /^(?:.{1,50}?\s+)?replied\s+to\s+(?:your|the|a)\s+(?:story|status(?:\s+update)?)(?:\s*[:\-–—]\s*(.*))?$/
        );
        if (storyReplyMatch && !startsWithPronoun) {
          const tail = (storyReplyMatch[1] || '').trim();
          if (!hasMeaningfulWords(tail)) {
            return { shouldSkip: true, skipReason: 'Pure story/status emoji reaction ignored' };
          }
          return { shouldSkip: false, skipReason: '' };
        }

        if (
          !startsWithPronoun &&
          (/^(?:.{1,55}?\s+)?(?:liked|loved|hearted|cared\s+for|laughed\s+at|reacted\s+to)\s+(?:your|the|a)\s+(?:story|status(?:\s+update)?)(?:\s+with\s+[^\p{L}\p{N}]{1,16})?\s*[.!]*$/u.test(
            text
          ) ||
            /^(?:.{1,55}?\s+)?reacted\s+(?:with\s+)?(?:[^\p{L}\p{N}]{1,16}|like|love|heart|haha|laugh|wow|sad|angry|care)\s+to\s+(?:your|the|a)\s+(?:story|status(?:\s+update)?)(?:\s*[:'"].*)?\s*[.!]*$/u.test(
              text
            ) ||
            /^(?:.{1,55}?\s+)?(?:aapki|apki|tumhari|teri|aapke|apke|apnar|tomar|tor)\s+(?:story|status)\s+(?:ko\s+)?(?:like|pasand|love|heart|pochondo|react)\s+(?:kiya|ki|kiya\s+hai|kia|koreche|korechen|korlo)\s*[.!]*$/u.test(
              text
            ) ||
            /^(?:.{1,55}?\s+)?reacted\s+(?:with\s+)?(?:[^\p{L}\p{N}]{1,16}|like|love|heart|haha|laugh|wow|sad|angry|care|thumbs\s*up)\s+to\s+(?:(?:your|their|his|her|this|that|a|an|the)(?:\s+earlier)?\s+(?:message|last\s+message|photo|video|image|audio|voice\s*(?:message|note)|sticker|gif|document|file|media|reel|post|poll|location|contact)|["'].*["']|:.*)\s*[.!]*$/u.test(
              text
            ) ||
            /^(?:.{1,55}?\s+)?reacted\s+to\s+(?:(?:your|the|a)(?:\s+earlier)?\s+(?:message|last\s+message|photo|video|audio|voice\s*(?:message|note)|sticker|gif)|["'][^"']{1,300}["'])(?:\s+with\s+[^\p{L}\p{N}]{1,16})?\s*[.!]*$/u.test(
              text
            ) ||
            /^(?:.{1,55}?\s+)?reacted\s+(?:with\s+)?[^\p{L}\p{N}]{1,16}\s*$/u.test(text) ||
            /^(?:.{1,55}?\s+)?(?:liked|loved|hearted|laughed\s+at|emphasized|disliked|questioned|wowed|saddened|angered)\s+(?:(?:your|the|a)\s+(?:(?:earlier|voice)\s+)?(?:message|last\s+message)|["'][^"']{1,300}["'])\s*[.!]*$/.test(
              text
            ) ||
            /^(?:.{1,55}?\s+)?(?:removed\s+(?:a\s+|their\s+)?reaction|removed\s+[^\p{L}\p{N}]{1,12}\s+from\s+(?:["'].*["']|(?:a|the|your)\s+message)|unliked\s+(?:a|your)\s+message)\s*[.!]*$/u.test(
              text
            ) ||
            /^(?:[^\p{L}\p{N}]+\s*)?\d+\s+(?:new\s+)?reactions?(?:\s+to\s+your\s+(?:message|story|status))?\s*[.!]*$/u.test(
              text
            ) ||
            /^(?:.{1,55}?\s+)?(?:aapke|apke|tumhare|tere|apnar|tomar)\s+(?:message|msg)\s+(?:par|pe|te|e|ko|ke)\s+.*(?:react|like|pochondo).*[.!]*$/.test(
              text
            ))
        ) {
          return { shouldSkip: true, skipReason: 'Story/status like or message emoji reaction ignored' };
        }
      }
    }

    return { shouldSkip: false, skipReason: '' };
  };

  app.post('/api/autopilot/chat-reply', async (req, res) => {
    try {
      const customKey = extractHeaderApiKey(req);
      const {
        userName = 'Rupam',
        userHonorific = 'Sir',
        assistantName = 'JARVIS',
        appPackage = 'com.whatsapp',
        appLabel = '',
        senderName = 'Friend',
        incomingMessage = '',
        conversationHistory = [],
        previousJarvisReplies = [],
        screenContext = [],
        isGroupConversation = false,
      } = (req.body || {}) as Record<string, unknown>;

      const cleanName = String(userName || 'Rupam').trim().slice(0, 80) || 'Rupam';
      const cleanHon = String(userHonorific ?? 'Sir').trim().slice(0, 40);
      const userTitle =
        !cleanHon || cleanHon.toLowerCase() === 'none'
          ? cleanName
          : `${cleanName} ${cleanHon}`;
      const assistantLabel = String(assistantName || 'JARVIS').trim().slice(0, 60) || 'JARVIS';
      const cleanSender = String(senderName || 'Friend').trim().slice(0, 120) || 'Friend';
      const cleanIncoming = String(incomingMessage || '').trim().slice(0, 2400);

      const preScreen = detectAutomatedOrOtpMessage(
        cleanSender,
        cleanIncoming,
        Boolean(isGroupConversation)
      );
      if (preScreen.shouldSkip) {
        res.json({
          ok: true,
          shouldSkip: true,
          skipReason: preScreen.skipReason,
          replyText: '',
          detectedLanguage: 'english',
          intent: 'automated_alert',
          urgency: 'low',
          relationship: 'unknown',
        });
        return;
      }

      const historySlice = Array.isArray(conversationHistory)
        ? conversationHistory.slice(-12).map((item) => String(item || '').slice(0, 800))
        : [];
      const prevRepliesSlice = Array.isArray(previousJarvisReplies)
        ? previousJarvisReplies.slice(-6).map((item) => String(item || '').slice(0, 500))
        : [];
      const screenSlice = Array.isArray(screenContext)
        ? screenContext.slice(-12).map((item) => String(item || '').slice(0, 500))
        : [];

      const systemInstruction = [
        `You are ${assistantLabel}, the deeply intelligent, emotionally perceptive autonomous messaging brain for ${userTitle}.`,
        `STEP 1 — ANALYZE FIRST before writing a single word of reply:`,
        `Read the incoming message, full conversation history, and optional screen context carefully. Determine:`,
        `- intent: what the sender is specifically asking, feeling, confirming, requesting, or reacting to.`,
        `- urgency: "low", "normal", or "urgent".`,
        `- relationship: "friend", "family", "work", or "unknown" based on tone, vocabulary, and history.`,
        `- shouldSkip: true ONLY if the message is a group message, promotional ad, automated bot alert, bank/delivery notification, OTP/security code, story/status like (e.g. "Liked your story", "Reacted ❤️ to your status"), or pure message emoji reaction (e.g. "Liked a message", "Reacted 😂 to ...", "Loved \\"...\\"") that requires NO human reply. NEVER skip genuine text replies to a story or status. Otherwise false.`,
        `- detectedLanguage: MUST be strictly one of "hinglish", "benglish", or "english".`,
        `  * Use "benglish" if the sender uses Bengali script OR Romanized Bengali (e.g. kemon acho, ki korcho, kothay, accha, bhalo, dada, didi, tui, tumi, bolchi, korbo).`,
        `  * Use "hinglish" if the sender uses Devanagari/Hindi script OR Romanized Hindi (e.g. kya haal, kahan ho, kaise ho, bhai, yaar, haan, nahi, theek, kab, bolo, batao).`,
        `  * Otherwise use "english".`,
        `STEP 2 — STRICT ROMAN SCRIPT RULE (CRITICAL):`,
        `- NEVER output Devanagari (Hindi Unicode), Bengali Unicode, or any non-Latin script characters in replyText.`,
        `- EVERY replyText MUST be 100% Roman script (English alphabet A-Z, standard punctuation, optional natural emoji only if fitting for close friends).`,
        `STEP 3 — ADAPTIVE PERSONALITY & SMART CONTEXTUAL REPLY:`,
        `- Your reply MUST directly address the specific meaning, question, or emotion of the incoming message — never sound like a blind generic auto-responder!`,
        `- For "friend" or "family": speak naturally, warmly, and casually in their matched Hinglish/Benglish/English cadence. Example style: if a friend asks "Kahan hai bhai? Match dekhne chalega?", answer their actual vibe/question naturally while letting them know ${cleanName} is away/busy and you're ${assistantLabel} covering for him — or if casual chit-chat, answer smartly and warmly without sounding stiff or robotic.`,
        `- For "work" or "unknown": stay polite, crisp, helpful, and intelligent as ${assistantLabel}, ${userTitle}'s personal assistant, addressing the specific topic they wrote about and noting when/how ${userTitle} will follow up if needed.`,
        `- Never fabricate private facts, appointments, money transfers, or unauthorized promises. If something strictly needs ${userTitle}'s personal approval/decision, acknowledge the exact request clearly and say ${userTitle} will respond personally as soon as free.`,
        `- Anti-repetition: do NOT reuse the exact wording of previousJarvisReplies.`,
        `- Keep replyText concise and chat-natural (1-2 sentences, max ~240 chars). If shouldSkip is true, return replyText as empty string "".`,
      ].join('\n');

      const prompt = JSON.stringify({
        userTitle,
        userName: cleanName,
        assistantName: assistantLabel,
        appPackage: String(appPackage || '').slice(0, 120),
        appLabel: String(appLabel || '').slice(0, 80),
        senderName: cleanSender,
        incomingMessage: cleanIncoming,
        conversationHistory: historySlice,
        screenContext: screenSlice,
        previousJarvisReplies: prevRepliesSlice,
      });

      const parsed = await invokeHydrogenJsonWithRetry(
        prompt,
        systemInstruction,
        {
          type: Type.OBJECT,
          properties: {
            shouldSkip: {
              type: Type.BOOLEAN,
              description: 'True if group chat noise, spam, marketing promo, bot, or OTP alert.',
            },
            skipReason: {
              type: Type.STRING,
              description: 'Short reason if shouldSkip is true, else empty string.',
            },
            intent: {
              type: Type.STRING,
              description: 'Concise 2-6 word summary of what the sender is asking or saying.',
            },
            urgency: {
              type: Type.STRING,
              description: 'Strictly one of: low, normal, urgent.',
            },
            relationship: {
              type: Type.STRING,
              description: 'Strictly one of: friend, family, work, unknown.',
            },
            detectedLanguage: {
              type: Type.STRING,
              description: 'Strictly one of: hinglish, benglish, english.',
            },
            replyText: {
              type: Type.STRING,
              description:
                'Smart, specific Roman-script-only reply in Hinglish, Benglish, or English tailored to the incoming message.',
            },
          },
          required: [
            'shouldSkip',
            'skipReason',
            'intent',
            'urgency',
            'relationship',
            'detectedLanguage',
            'replyText',
          ],
        },
        customKey
      );

      const rawLang = String(parsed.detectedLanguage || 'hinglish').trim().toLowerCase();
      const detectedLanguage: 'hinglish' | 'benglish' | 'english' = rawLang.includes('beng') || rawLang.startsWith('bn')
        ? 'benglish'
        : rawLang.includes('eng') || rawLang.startsWith('en')
          ? 'english'
          : 'hinglish';

      const shouldSkip = Boolean(parsed.shouldSkip);
      const skipReason = String(parsed.skipReason || '').trim();
      const rawUrgency = String(parsed.urgency || 'normal').trim().toLowerCase();
      const urgency = rawUrgency === 'urgent' || rawUrgency === 'low' ? rawUrgency : 'normal';
      const rawRel = String(parsed.relationship || 'unknown').trim().toLowerCase();
      const relationship =
        rawRel === 'friend' || rawRel === 'family' || rawRel === 'work' ? rawRel : 'unknown';
      const intent = String(parsed.intent || 'general message').trim().slice(0, 120);

      const safeReply = shouldSkip
        ? ''
        : stripNonRomanIndicToSafeFallback(
            String(parsed.replyText || ''),
            detectedLanguage,
            cleanSender,
            userTitle,
            assistantLabel
          );

      res.json({
        ok: true,
        shouldSkip,
        skipReason,
        intent,
        urgency,
        relationship,
        detectedLanguage,
        replyText: safeReply,
      });
    } catch (err) {
      const formatted = formatApiError(err);
      res.status(formatted.status).json({ ok: false, error: formatted.message });
    }
  });

  const server = http.createServer(app);

  // Live API WebSocket Bridge (/api/live) using gemini-3.8-live with keepalive heartbeat
  const wss = new WebSocketServer({
    noServer: true,
    maxPayload: 4 * 1024 * 1024, // 4MB cap for safety
  });

  server.on('upgrade', (request, socket, head) => {
    const url = new URL(request.url || '/', `http://${request.headers.host}`);
    if (url.pathname === '/api/live') {
      const origin = request.headers.origin;
      const hostHeader =
        (typeof request.headers['x-forwarded-host'] === 'string' &&
          request.headers['x-forwarded-host']) ||
        request.headers.host;

      if (!isAllowedOrigin(origin, hostHeader)) {
        socket.write('HTTP/1.1 403 Forbidden\r\nConnection: close\r\n\r\n');
        socket.destroy();
        return;
      }

      wss.handleUpgrade(request, socket, head, (ws) => {
        wss.emit('connection', ws, request);
      });
    }
  });

  wss.on('connection', async (clientWs: WebSocket, request) => {
    const url = new URL(request.url || '/', `http://${request.headers.host}`);
    const mode = url.searchParams.get('mode') === 'camera' ? 'camera' : 'voice';

    const sendSafe = (payload: Record<string, unknown>) => {
      if (clientWs.readyState === WebSocket.OPEN) {
        try {
          clientWs.send(JSON.stringify(payload));
        } catch {
          // Ignore send failures on closing sockets
        }
      }
    };

    let liveSession: Awaited<ReturnType<GoogleGenAI['live']['connect']>> | null = null;
    let isClosing = false;
    let isAlive = true;

    // 25s ping/pong keepalive prevents carrier/proxy idle disconnects on mobile
    clientWs.on('pong', () => {
      isAlive = true;
    });

    const heartbeat = setInterval(() => {
      if (isClosing || clientWs.readyState !== WebSocket.OPEN) {
        clearInterval(heartbeat);
        return;
      }
      if (!isAlive) {
        clientWs.terminate();
        return;
      }
      isAlive = false;
      try {
        clientWs.ping();
      } catch {
        clientWs.terminate();
      }
    }, 25000);

    const cleanupSession = () => {
      if (isClosing) return;
      isClosing = true;
      clearInterval(heartbeat);
      try {
        liveSession?.close();
      } catch {
        // Ignore already-closed session
      }
      liveSession = null;
    };

    clientWs.on('close', cleanupSession);
    clientWs.on('error', cleanupSession);

    const liveMode: 'voice' | 'camera' = mode === 'camera' ? 'camera' : 'voice';
    let currentLang = normalizeAssistantLanguage((url.searchParams.get('lang') || '').trim()) ?? 'hinglish';
    let currentMemory = (url.searchParams.get('memory') || '').trim().slice(0, 5600);
    let currentWebSearch = url.searchParams.get('search') === '1' || url.searchParams.get('search') === 'true';
    let currentLocalTime = (url.searchParams.get('localTime') || '').trim() || undefined;
    const queryKey = (url.searchParams.get('key') || '').trim();
    const headerKeyRaw = request.headers['x-gemini-api-key'];
    const wsHeaderKey = typeof headerKeyRaw === 'string' ? headerKeyRaw.trim() : '';
    const customWsKey = queryKey || wsHeaderKey;
    const envWsKey = (process.env.GEMINI_API_KEY || '').trim();
    const clientsToTry: GoogleGenAI[] = [];
    if (customWsKey) {
      clientsToTry.push(createGeminiClient(customWsKey));
    }
    if (envWsKey && envWsKey !== customWsKey) {
      clientsToTry.push(createGeminiClient());
    }
    if (clientsToTry.length === 0) {
      clientsToTry.push(createGeminiClient());
    }

    try {
      const systemInstruction = buildButlerLiveSystemInstruction({
        mode: liveMode,
        language: currentLang,
        memoryContext: currentMemory,
        webSearchEnabled: currentWebSearch,
        localTime: currentLocalTime,
      });

      const JARVIS_LOCKED_LIVE_VOICE = 'Puck';
      let connectedSession: Awaited<ReturnType<GoogleGenAI['live']['connect']>> | null = null;
      let lastConnectErr: unknown = null;

      for (const ai of clientsToTry) {
        try {
          connectedSession = await ai.live.connect({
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
                liveMode === 'voice'
                  ? [{ functionDeclarations: automationToolDeclarations }]
                  : [{ functionDeclarations: liveVisionToolDeclarations }],
            },
            callbacks: {
              onopen: () => {
                // Connected signal emitted right after liveSession is assigned below
              },
              onmessage: (message: LiveServerMessage) => {
                if (message.toolCall?.functionCalls && message.toolCall.functionCalls.length > 0) {
                  sendSafe({
                    type: 'tool_call',
                    calls: message.toolCall.functionCalls.map((fc) => ({
                      id: fc.id,
                      name: fc.name,
                      args: (fc.args as Record<string, unknown>) ?? {},
                    })),
                  });
                }

                const content = message.serverContent;
                if (!content) return;

                if (content.interrupted) {
                  sendSafe({ type: 'interrupted' });
                }

                if (content.inputTranscription?.text) {
                  sendSafe({
                    type: 'input_transcript',
                    text: content.inputTranscription.text,
                  });
                }

                if (content.outputTranscription?.text) {
                  sendSafe({
                    type: 'output_transcript',
                    text: content.outputTranscription.text,
                  });
                }

                for (const part of content.modelTurn?.parts ?? []) {
                  if (part.inlineData?.data) {
                    sendSafe({ type: 'audio', data: part.inlineData.data });
                  }
                }

                if (content.turnComplete) {
                  sendSafe({ type: 'turn_complete' });
                }
              },
              onerror: (event: unknown) => {
                const msg = extractErrorMessage(
                  event,
                  'Live voice session encountered a connection error.'
                );
                sendSafe({ type: 'error', message: msg });
              },
              onclose: (event: unknown) => {
                if (!isClosing) {
                  const reason =
                    event &&
                    typeof event === 'object' &&
                    'reason' in event &&
                    typeof (event as { reason?: unknown }).reason === 'string'
                      ? (event as { reason: string }).reason.trim()
                      : '';
                  if (reason) {
                    sendSafe({ type: 'error', message: reason });
                  } else {
                    sendSafe({ type: 'closed' });
                  }
                }
              },
            },
          });
          break;
        } catch (connectErr) {
          lastConnectErr = connectErr;
        }
      }

      if (!connectedSession) {
        throw lastConnectErr || new Error('Unable to connect to Gemini Live voice session.');
      }

      if (isClosing) {
        try {
          connectedSession.close();
        } catch {
          // Ignore already-closed session
        }
        return;
      }

      liveSession = connectedSession;
      sendSafe({ type: 'connected', mode });
    } catch (err) {
      const formatted = formatApiError(err);
      sendSafe({ type: 'error', message: formatted.message });
      cleanupSession();
      try {
        clientWs.close();
      } catch {
        // ignore
      }
      return;
    }

    clientWs.on('message', (raw) => {
      if (!liveSession || isClosing) return;
      try {
        const msg = JSON.parse(raw.toString()) as {
          type?: string;
          audio?: string;
          video?: string;
          text?: string;
          memoryContext?: string;
          webSearchEnabled?: boolean;
          language?: string;
          localTime?: string;
          functionResponses?: Array<{
            id?: string;
            name: string;
            response: Record<string, unknown>;
          }>;
        };

        if (msg.type === 'context_update') {
          if (typeof msg.memoryContext === 'string') {
            currentMemory = msg.memoryContext.trim().slice(0, 5600);
          }
          if (typeof msg.webSearchEnabled === 'boolean') {
            currentWebSearch = msg.webSearchEnabled;
          }
          if (typeof msg.language === 'string') {
            currentLang = normalizeAssistantLanguage(msg.language) ?? currentLang;
          }
          if (typeof msg.localTime === 'string' && msg.localTime.trim()) {
            currentLocalTime = msg.localTime.trim();
          }
          const updatedInstruction = buildButlerLiveSystemInstruction({
            mode: liveMode,
            language: currentLang,
            memoryContext: currentMemory,
            webSearchEnabled: currentWebSearch,
            localTime: currentLocalTime,
          });
          try {
            liveSession.sendContextUpdate({
              systemInstruction: updatedInstruction,
            });
          } catch {
            // Keep session alive if upstream model rejects context_update mid-turn
          }
        } else if (
          msg.type === 'tool_response' &&
          Array.isArray(msg.functionResponses) &&
          msg.functionResponses.length > 0
        ) {
          liveSession.sendToolResponse({
            functionResponses: msg.functionResponses,
          });
        } else if (typeof msg.audio === 'string' && msg.audio.length > 0) {
          liveSession.sendRealtimeInput({
            audio: { data: msg.audio, mimeType: 'audio/pcm;rate=16000' },
          });
        } else if (typeof msg.video === 'string' && msg.video.length > 0) {
          liveSession.sendRealtimeInput({
            video: { data: msg.video, mimeType: 'image/jpeg' },
          });
        } else if (typeof msg.text === 'string' && msg.text.trim()) {
          liveSession.sendRealtimeInput({ text: msg.text });
        }
      } catch {
        // Ignore malformed client frames
      }
    });
  });

  // Serve /piper WASM & MJS runtime assets directly as static files before Vite's dev transform
  // middleware so dynamic browser import('/piper/ort-wasm-simd-threaded.mjs') never triggers
  // Vite's public-directory import restriction.
  const publicPiperDir = path.join(__dirname, 'public', 'piper');
  app.use(
    '/piper',
    express.static(publicPiperDir, {
      setHeaders: (res, filePath) => {
        if (filePath.endsWith('.mjs') || filePath.endsWith('.js')) {
          res.setHeader('Content-Type', 'text/javascript; charset=utf-8');
        } else if (filePath.endsWith('.wasm')) {
          res.setHeader('Content-Type', 'application/wasm');
        } else if (filePath.endsWith('.json')) {
          res.setHeader('Content-Type', 'application/json; charset=utf-8');
        }
        res.setHeader('Cache-Control', 'public, max-age=31536000, immutable');
      },
    })
  );

  // Serve PC automation installer & Python companion bridge cleanly as plain text
  // with no-cache headers so PowerShell Invoke-RestMethod always gets fresh script source.
  const servePublicCompanionScript = (routePath: string, fileName: string) => {
    app.get(routePath, (_req, res, next) => {
      const candidate = path.join(__dirname, 'public', fileName);
      if (!fs.existsSync(candidate)) {
        next();
        return;
      }
      res.setHeader('Content-Type', 'text/plain; charset=utf-8');
      res.setHeader('Cache-Control', 'no-cache, no-store, must-revalidate');
      res.sendFile(candidate);
    });
  };
  servePublicCompanionScript('/install-jarvis-pc.ps1', 'install-jarvis-pc.ps1');
  servePublicCompanionScript('/jarvis_os_bridge.py', 'jarvis_os_bridge.py');

  if (!isProd) {
    const { createServer: createViteServer } = await import('vite');
    const vite = await createViteServer({
      server: { middlewareMode: true },
      appType: 'spa',
    });
    app.use(vite.middlewares);
  } else {
    const distDir = path.join(__dirname, 'dist');
    app.use(express.static(distDir));
    app.get('*', (_req, res) => {
      res.sendFile(path.join(distDir, 'index.html'));
    });
  }

  server.listen(PORT, '0.0.0.0', () => {
    console.log(`JARVIS server listening on http://0.0.0.0:${PORT}`);
  });
}

startServer().catch((err) => {
  console.error('Failed to start JARVIS server:', err);
  process.exit(1);
});
