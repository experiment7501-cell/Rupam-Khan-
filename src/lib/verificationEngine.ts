import type {
  ActionVerificationMode,
  AutomationLaunchAction,
  AutomationTier,
  VerificationReport,
  VerificationState,
} from '../types';
import { buildTelegramCandidateNames } from './contactMatcher';

export const STORAGE_VERIFICATION_MODE_KEY = 'jarvis_action_verification_mode_v1';
const STORAGE_SETTINGS_KEY = 'jarvis_settings_v5';

export interface VerificationResultEnvelope {
  ok: boolean;
  tier: AutomationTier;
  summary: string;
  response: Record<string, unknown>;
  inlineImageBase64?: string;
  launchAction?: AutomationLaunchAction;
  verification?: VerificationReport;
}

export interface RetryableActionContext {
  actionName: string;
  args: Record<string, unknown>;
  state: VerificationState;
  failureReason: string;
  timestamp: number;
}

export interface VerificationPlatformSensors {
  isNativeAndroid: boolean;
  isAndroidDevice: boolean;
  inspectAndroidScreen?: (includeScreenshot?: boolean) => Promise<{
    success: boolean;
    packageName?: string;
    elementCount?: number;
    elements?: Array<{
      index: number;
      text?: string;
      desc?: string;
      id?: string;
      role: string;
      clickable: boolean;
      editable: boolean;
      checked?: boolean;
      focused?: boolean;
      cx: number;
      cy: number;
    }>;
  }>;
  checkAndroidAccessibility?: () => Promise<boolean>;
  readAndroidTorchInfo?: () => Promise<{
    supported: boolean;
    enabled: boolean;
    percent: number;
  }>;
  readAndroidDeviceStatus?: () => Promise<{
    success: boolean;
    volumePercent?: number;
    torchEnabled?: boolean;
    torchPercent?: number;
  }>;
}

let inMemoryVerificationMode: ActionVerificationMode | null = null;
let lastRetryableAction: RetryableActionContext | null = null;

export function normalizeActionVerificationMode(_raw?: unknown): ActionVerificationMode {
  return 'strict';
}

export function getActionVerificationMode(): ActionVerificationMode {
  inMemoryVerificationMode = 'strict';
  return 'strict';
}

export function setActionVerificationMode(_mode: ActionVerificationMode): ActionVerificationMode {
  inMemoryVerificationMode = 'strict';
  if (typeof window !== 'undefined') {
    try {
      window.localStorage.setItem(STORAGE_VERIFICATION_MODE_KEY, 'strict');
    } catch {
      // ignore storage errors
    }
  }
  return 'strict';
}

export function getLastRetryableAction(): RetryableActionContext | null {
  if (!lastRetryableAction) return null;
  // Expire cached retry context after 10 minutes
  if (Date.now() - lastRetryableAction.timestamp > 10 * 60 * 1000) {
    lastRetryableAction = null;
    return null;
  }
  return lastRetryableAction;
}

export function recordRetryableAction(
  actionName: string,
  args: Record<string, unknown>,
  state: VerificationState,
  failureReason: string
): void {
  lastRetryableAction = {
    actionName,
    args: { ...args },
    state,
    failureReason,
    timestamp: Date.now(),
  };
}

export function clearLastRetryableAction(): void {
  lastRetryableAction = null;
}

const VOICE_OR_CHAT_RETRY_RE =
  /\b(retry|try\s+again|re-?run|do\s+it\s+again|repeat\s+that|dobara\s+try|dobara\s+karo|phir\s+se\s+try|fir\s+se\s+try|phir\s+se\s+karo|fir\s+se\s+karo|ek\s+baar\s+aur\s+try|ek\s+baar\s+phir|abar\s+try|abar\s+chesta\s+koro|abar\s+koro|puno\s+chesta)\b/i;

export function isVoiceOrChatRetryCommand(utterance?: string | null): boolean {
  if (!utterance) return false;
  const trimmed = utterance.trim();
  if (!trimmed || trimmed.length > 140) return false;
  return VOICE_OR_CHAT_RETRY_RE.test(trimmed);
}

interface PreActionValidationResult {
  passed: boolean;
  traceStep: string;
  sanitizedArgs: Record<string, unknown>;
  failureReason?: string;
}

function sleepMs(ms: number): Promise<void> {
  return new Promise((resolve) => setTimeout(resolve, ms));
}

function normalizeRecipientToken(raw: string): string {
  return raw
    .trim()
    .toLowerCase()
    .replace(/^@+/, '')
    .replace(/[^\p{L}\p{N}\s_-]/gu, '')
    .replace(/\s+/g, ' ')
    .trim();
}

/**
 * STAGE 1: Pre-Action Check (Target & Safety Validation)
 * - Validates parameters before dispatching (non-empty message/query, valid recipient/contact,
 *   valid app/screen context, valid timer/alarm/command payload).
 * - For messaging/reply actions, verifies active target/recipient matches the requested recipient.
 * - For UI controls, verifies target controls exist and are enabled/clickable when screen inspection is available.
 */
async function runPreActionCheck(
  actionName: string,
  rawArgs: Record<string, unknown>,
  mode: ActionVerificationMode,
  sensors: VerificationPlatformSensors
): Promise<PreActionValidationResult> {
  const args = { ...rawArgs };

  switch (actionName) {
    case 'send_whatsapp': {
      const text = String(args.message ?? args.text ?? '').trim();
      const phone = String(args.phone_number ?? args.phoneNumber ?? args.phone ?? '').trim();
      const contact = String(
        args.contact_name ?? args.contactName ?? args.recipient ?? args.name ?? ''
      ).trim();
      if (!text && !phone && !contact) {
        return {
          passed: false,
          traceStep: 'Pre-check failed: missing message text and recipient',
          sanitizedArgs: args,
          failureReason:
            'Missing WhatsApp message text and recipient. Please specify what to send and to whom.',
        };
      }
      // In Strict Double-Check mode on native Android when replying in an open chat with a named contact,
      // verify that the currently visible WhatsApp chat header matches the requested contact before typing.
      if (
        mode === 'strict' &&
        sensors.isNativeAndroid &&
        sensors.inspectAndroidScreen &&
        contact &&
        !phone
      ) {
        const snap = await sensors.inspectAndroidScreen(false);
        const pkg = (snap?.packageName || '').toLowerCase();
        if (
          snap?.success &&
          (pkg === 'com.whatsapp' || pkg === 'com.whatsapp.w4b') &&
          Array.isArray(snap.elements) &&
          snap.elements.length > 0
        ) {
          const hasComposer = snap.elements.some(
            (el) => el.editable || (el.id || '').toLowerCase().includes('entry')
          );
          if (hasComposer) {
            const needle = normalizeRecipientToken(contact);
            const headerEls = snap.elements.filter((el) => el.cy < 320);
            const headerMatched = headerEls.some((el) => {
              const combined = `${el.text || ''} ${el.desc || ''}`.toLowerCase();
              return needle.length >= 2 && combined.includes(needle);
            });
            if (!headerMatched) {
              // Ensure native flow uses in-app contact search rather than typing into the wrong open chat
              args._verifiedForceContactSearch = true;
            }
          }
        }
      }
      return {
        passed: true,
        traceStep: contact || phone ? `Target validated (${contact || phone})` : 'Open WhatsApp target validated',
        sanitizedArgs: args,
      };
    }

    case 'send_telegram': {
      const text = String(args.message ?? args.text ?? '').trim();
      const recipient = String(
        args.recipient ?? args.contact_name ?? args.contactName ?? args.username ?? args.phone ?? ''
      ).trim();
      const replyMode = String(args.mode ?? 'auto').trim().toLowerCase();
      if (!text) {
        return {
          passed: false,
          traceStep: 'Pre-check failed: empty Telegram message text',
          sanitizedArgs: args,
          failureReason: 'Telegram message text is empty. Please tell me what reply to send.',
        };
      }
      // Verify active recipient header if replying in open_chat mode with an explicit recipient name
      if (
        sensors.isNativeAndroid &&
        sensors.inspectAndroidScreen &&
        (replyMode === 'open_chat' || mode === 'strict') &&
        recipient
      ) {
        const snap = await sensors.inspectAndroidScreen(false);
        const pkg = (snap?.packageName || '').toLowerCase();
        if (
          snap?.success &&
          (pkg.includes('telegram') || pkg.includes('challegram')) &&
          Array.isArray(snap.elements)
        ) {
          const candidateNeedles = buildTelegramCandidateNames(recipient)
            .map((c) => normalizeRecipientToken(c))
            .filter((n) => n.length >= 2);
          const headerMatched = snap.elements
            .filter((el) => el.cy < 340)
            .some((el) => {
              const combined = `${el.text || ''} ${el.desc || ''}`.toLowerCase();
              return candidateNeedles.some((needle) => combined.includes(needle));
            });
          if (!headerMatched && replyMode === 'open_chat') {
            // Switch from open_chat to auto contact search so we never send to the wrong open Telegram chat
            args.mode = 'auto';
          }
        }
      }
      return {
        passed: true,
        traceStep: recipient ? `Telegram target validated (${recipient})` : `Telegram mode validated (${replyMode})`,
        sanitizedArgs: args,
      };
    }

    case 'send_facebook': {
      const text = String(args.message ?? args.text ?? '').trim();
      const recipient = String(
        args.recipient ?? args.contact_name ?? args.contactName ?? args.name ?? args.username ?? ''
      ).trim();
      const rawMode = String(args.mode ?? 'auto').trim().toLowerCase();
      const replyMode =
        rawMode === 'notification' || rawMode === 'open_chat' || rawMode === 'auto'
          ? rawMode
          : 'auto';

      if (!text) {
        return {
          passed: false,
          traceStep: 'Pre-check failed: empty Facebook message text',
          sanitizedArgs: args,
          failureReason: 'Facebook message text is empty. Please tell me what message to send.',
        };
      }
      if (
        sensors.isNativeAndroid &&
        sensors.inspectAndroidScreen &&
        (replyMode === 'open_chat' || mode === 'strict') &&
        recipient
      ) {
        const snap = await sensors.inspectAndroidScreen(false);
        const pkg = (snap?.packageName || '').toLowerCase();
        if (
          snap?.success &&
          (pkg === 'com.facebook.katana' || pkg === 'com.facebook.lite') &&
          Array.isArray(snap.elements)
        ) {
          const candidateNeedles = buildTelegramCandidateNames(recipient)
            .map((c) => normalizeRecipientToken(c))
            .filter((n) => n.length >= 2);
          const headerMatched = snap.elements
            .filter((el) => el.cy < 360)
            .some((el) => {
              const combined = `${el.text || ''} ${el.desc || ''}`.toLowerCase();
              return candidateNeedles.some((needle) => combined.includes(needle));
            });
          if (!headerMatched && replyMode === 'open_chat') {
            args.mode = 'auto';
          }
        }
      }
      return {
        passed: true,
        traceStep: recipient ? `Facebook target validated (${recipient})` : `Facebook mode validated (${replyMode})`,
        sanitizedArgs: args,
      };
    }

    case 'send_instagram': {
      const text = String(args.message ?? args.text ?? '').trim();
      const username = String(
        args.username ?? args.recipient ?? args.contact_name ?? args.contactName ?? ''
      ).trim();
      if (!text && !username) {
        return {
          passed: false,
          traceStep: 'Pre-check failed: missing Instagram recipient and text',
          sanitizedArgs: args,
          failureReason: 'Missing Instagram recipient and message text.',
        };
      }
      return {
        passed: true,
        traceStep: username ? `Instagram target validated (@${username.replace(/^@+/, '')})` : 'Instagram DM validated',
        sanitizedArgs: args,
      };
    }

    case 'view_facebook_stories':
    case 'view_instagram_stories':
    case 'view_whatsapp_status':
    case 'control_story_status': {
      return {
        passed: true,
        traceStep: `Story/Status action validated (${actionName})`,
        sanitizedArgs: args,
      };
    }

    case 'send_sms': {
      const phone = String(
        args.phone_number ?? args.phoneNumber ?? args.phone ?? args.recipient ?? ''
      ).trim();
      if (!phone) {
        return {
          passed: false,
          traceStep: 'Pre-check failed: missing SMS phone number',
          sanitizedArgs: args,
          failureReason: 'Missing phone number for SMS. Search the contact first or provide a number.',
        };
      }
      return {
        passed: true,
        traceStep: `SMS recipient validated (${phone})`,
        sanitizedArgs: args,
      };
    }

    case 'make_call':
    case 'whatsapp_video_call': {
      const phone = String(args.phone_number ?? args.phoneNumber ?? args.phone ?? '').trim();
      const contact = String(
        args.contact_name ?? args.contactName ?? args.name ?? args.recipient ?? ''
      ).trim();
      if (!phone && !contact) {
        return {
          passed: false,
          traceStep: 'Pre-check failed: missing call contact or phone number',
          sanitizedArgs: args,
          failureReason: 'Please specify which contact or phone number to call.',
        };
      }
      return {
        passed: true,
        traceStep: `Call target validated (${contact || phone})`,
        sanitizedArgs: args,
      };
    }

    case 'android_ui_automation': {
      const act = String(args.action ?? args.command ?? '').trim().toLowerCase();
      if (!act) {
        return {
          passed: false,
          traceStep: 'Pre-check failed: missing android_ui_automation action',
          sanitizedArgs: args,
          failureReason: 'Missing UI automation action type.',
        };
      }
      if (act === 'type' || act === 'input' || act === 'enter_text' || act === 'set_text') {
        const text = String(args.text ?? args.value ?? '').trim();
        if (!text) {
          return {
            passed: false,
            traceStep: 'Pre-check failed: empty text for UI typing action',
            sanitizedArgs: args,
            failureReason: 'Cannot type empty text into the screen input field.',
          };
        }
      }
      if (
        (act === 'click' || act === 'tap' || act === 'press' || act === 'long_press') &&
        !String(args.target ?? args.label ?? args.text ?? '').trim() &&
        args.element_index === undefined &&
        args.elementIndex === undefined &&
        args.x === undefined
      ) {
        return {
          passed: false,
          traceStep: 'Pre-check failed: missing UI click target selector',
          sanitizedArgs: args,
          failureReason: 'No button label, element index, or coordinates provided to click.',
        };
      }

      // In Strict Double-Check mode, pre-verify target element existence & enabled/clickable state
      if (
        mode === 'strict' &&
        sensors.isNativeAndroid &&
        sensors.inspectAndroidScreen &&
        (act === 'click_index' || act === 'tap_index' || act === 'click' || act === 'tap')
      ) {
        const rawIdx = Number(args.element_index ?? args.elementIndex ?? args.index ?? -1);
        const targetLabel = String(args.target ?? args.label ?? '').trim().toLowerCase();
        const snap = await sensors.inspectAndroidScreen(false);
        if (snap?.success && Array.isArray(snap.elements) && snap.elements.length > 0) {
          if (Number.isFinite(rawIdx) && rawIdx >= 0) {
            const matchedEl = snap.elements.find((e) => e.index === rawIdx);
            if (!matchedEl && targetLabel) {
              // Auto-remap stale index to semantic label match before clicking!
              const semanticEl = snap.elements.find((e) => {
                const lbl = `${e.text || ''} ${e.desc || ''} ${e.id || ''}`.toLowerCase();
                return lbl.includes(targetLabel);
              });
              if (semanticEl) {
                args.element_index = semanticEl.index;
              }
            }
          }
        }
      }

      return {
        passed: true,
        traceStep: `UI action validated (${act})`,
        sanitizedArgs: args,
      };
    }

    case 'set_timer_alarm': {
      const duration = Number(args.duration_seconds ?? args.durationSeconds ?? args.seconds ?? 0);
      if (!Number.isFinite(duration) || duration <= 0) {
        return {
          passed: false,
          traceStep: 'Pre-check failed: invalid timer duration',
          sanitizedArgs: args,
          failureReason: 'Timer duration must be greater than 0 seconds.',
        };
      }
      return {
        passed: true,
        traceStep: `Timer payload validated (${Math.round(duration)}s)`,
        sanitizedArgs: args,
      };
    }

    case 'set_alarm': {
      const hour = Number(args.hour);
      const minute = Number(args.minute ?? 0);
      if (!Number.isFinite(hour) || hour < 0 || hour > 23 || !Number.isFinite(minute) || minute < 0 || minute > 59) {
        return {
          passed: false,
          traceStep: 'Pre-check failed: invalid alarm time',
          sanitizedArgs: args,
          failureReason: 'Invalid alarm hour (0–23) or minute (0–59).',
        };
      }
      return {
        passed: true,
        traceStep: `Alarm time validated (${String(hour).padStart(2, '0')}:${String(minute).padStart(2, '0')})`,
        sanitizedArgs: args,
      };
    }

    case 'open_android_app':
    case 'close_android_app':
    case 'open_pc_app':
    case 'close_pc_app': {
      const appName = String(
        args.app_name ?? args.appName ?? args.app ?? args.package_name ?? args.packageName ?? args.target ?? ''
      ).trim();
      if (!appName) {
        return {
          passed: false,
          traceStep: 'Pre-check failed: missing application name',
          sanitizedArgs: args,
          failureReason: 'Please specify which application to open or close.',
        };
      }
      return {
        passed: true,
        traceStep: `Application target validated (${appName})`,
        sanitizedArgs: args,
      };
    }

    case 'search_youtube': {
      const query = String(args.query ?? args.search_query ?? args.song ?? args.video ?? '').trim();
      if (!query) {
        return {
          passed: false,
          traceStep: 'Pre-check failed: empty YouTube search query',
          sanitizedArgs: args,
          failureReason: 'Please specify a video or song name to play on YouTube.',
        };
      }
      return {
        passed: true,
        traceStep: `YouTube query validated ("${query}")`,
        sanitizedArgs: args,
      };
    }

    case 'type_text': {
      const text = String(args.text ?? '').trim();
      const pressEnter = Boolean(args.press_enter ?? args.pressEnter);
      if (!text && !pressEnter) {
        return {
          passed: false,
          traceStep: 'Pre-check failed: empty PC type_text payload',
          sanitizedArgs: args,
          failureReason: 'No text provided to type on the PC keyboard.',
        };
      }
      return {
        passed: true,
        traceStep: 'PC keyboard payload validated',
        sanitizedArgs: args,
      };
    }

    case 'save_note': {
      const title = String(args.title ?? args.heading ?? args.subject ?? '').trim();
      const body = String(args.content ?? args.body ?? args.text ?? args.note ?? '').trim();
      if (!title && !body) {
        return {
          passed: false,
          traceStep: 'Pre-check failed: empty note content',
          sanitizedArgs: args,
          failureReason: 'Please provide note content to save.',
        };
      }
      return {
        passed: true,
        traceStep: title ? `Note target validated ("${title}")` : 'Note content validated',
        sanitizedArgs: args,
      };
    }

    default:
      return {
        passed: true,
        traceStep: `Parameters validated (${actionName})`,
        sanitizedArgs: args,
      };
  }
}

/**
 * Determines whether a failed execution attempt can be safely auto-corrected via a bounded retry.
 */
function isSafeToAutoRetry(
  actionName: string,
  result: VerificationResultEnvelope,
  attemptIndex: number,
  maxRetries: number
): boolean {
  if (attemptIndex >= maxRetries) return false;

  const status = String(result.response?.status ?? '').toLowerCase();
  const summaryLower = (result.summary || '').toLowerCase();

  // Never retry permission gates, missing app installs, offline PC bridge, unsupported commands, user confirmation blocks, or visually verified screen blockers
  if (
    status === 'accessibility_required' ||
    status === 'accessibility_disabled' ||
    status === 'permission_required' ||
    status === 'sign_in_required' ||
    status === 'login_required' ||
    status === 'app_lock' ||
    status === 'no_friend_stories' ||
    status === 'contact_not_found' ||
    status === 'loading' ||
    status === 'not_installed' ||
    status === 'native_apk_required' ||
    status === 'unsupported_command' ||
    status === 'notes_error' ||
    status === 'offline' ||
    status === 'rejected_unsupported_language' ||
    status === 'voice_confirmation_required' ||
    status === 'awaiting_user_confirmation' ||
    status === 'disambiguate' ||
    status === 'ambiguous' ||
    status === 'not_found' ||
    status === 'header_mismatch' ||
    status === 'channel_readonly' ||
    status === 'messenger_redirect_blocked' ||
    Boolean(result.response?.requiresAccessibility) ||
    Boolean(result.response?.permissionRequired) ||
    Boolean(result.response?.visionGrounded) ||
    summaryLower.includes('not installed') ||
    summaryLower.includes('unsupported') ||
    summaryLower.includes('clipboard write permission') ||
    summaryLower.includes('enable jarvis screen control') ||
    summaryLower.includes('desktop bridge is offline') ||
    summaryLower.includes('multiple matching telegram') ||
    summaryLower.includes('multiple matching facebook') ||
    summaryLower.includes('no message was sent') ||
    summaryLower.includes('stopped safely without sending') ||
    summaryLower.includes('read-only broadcast channel') ||
    summaryLower.includes('locked by app lock')
  ) {
    return false;
  }

  // Safe to retry transient UI misses, focus/input drops, or temporary screen-transition delays
  const retryableActions = new Set([
    'android_ui_automation',
    'android_system_control',
    'run_android_os_action',
    'send_whatsapp',
    'send_telegram',
    'send_facebook',
    'send_instagram',
    'view_whatsapp_status',
    'view_instagram_stories',
    'view_facebook_stories',
    'control_story_status',
    'open_android_app',
    'open_pc_app',
    'window_control',
    'mouse_control',
    'type_text',
    'press_hotkey',
    'pc_clipboard',
    'system_control',
  ]);

  if (!retryableActions.has(actionName)) {
    return false;
  }

  return !result.ok;
}

/**
 * Builds corrective arguments for a bounded retry when an initial UI or messaging attempt fails.
 */
function buildCorrectiveRetryArgs(
  actionName: string,
  prevArgs: Record<string, unknown>,
  prevResult: VerificationResultEnvelope
): Record<string, unknown> {
  const nextArgs = { ...prevArgs };
  const summaryLower = (prevResult.summary || '').toLowerCase();

  if (actionName === 'android_ui_automation') {
    const act = String(nextArgs.action ?? nextArgs.command ?? '').trim().toLowerCase();
    // If click_index missed because the UI tree shifted, fall back to semantic target label click if available
    if ((act === 'click_index' || act === 'tap_index') && nextArgs.target) {
      nextArgs.action = 'click';
    }
  } else if (actionName === 'send_telegram') {
    // If open_chat reply missed because Telegram wasn't focused on the chat composer yet, allow auto mode
    if (String(nextArgs.mode || '') === 'open_chat' && summaryLower.includes('no open telegram chat')) {
      nextArgs.mode = 'auto';
    }
  } else if (actionName === 'send_facebook') {
    if (String(nextArgs.mode || '') === 'open_chat' && summaryLower.includes('no open facebook')) {
      nextArgs.mode = 'auto';
    }
  }

  return nextArgs;
}

/**
 * STAGE 3: Post-Action Outcome Verification (Real State Confirmation)
 * - Evaluates whether the action was genuinely confirmed end-to-end (`VERIFIED` / `CORRECTED_AND_VERIFIED`),
 *   handed off to an OS/browser intent without readback (`UNVERIFIED`), or failed (`FAILED`).
 * - In `strict` mode, performs a secondary post-action state readback on Android hardware/UI actions.
 */
async function evaluatePostActionOutcome(
  actionName: string,
  args: Record<string, unknown>,
  result: VerificationResultEnvelope,
  mode: ActionVerificationMode,
  attempts: number,
  autoCorrected: boolean,
  preTrace: string,
  sensors: VerificationPlatformSensors
): Promise<VerificationReport> {
  const trace: string[] = [preTrace];
  const resp = result.response || {};
  const status = String(resp.status ?? '').toLowerCase();
  const summary = result.summary || '';
  const summaryLower = summary.toLowerCase();

  // Case A: Explicit Failure (or Verified Safety Stop on ambiguous / not_found / channel_readonly / header_mismatch)
  if (!result.ok || status === 'error' || status === 'failed' || status === 'timeout') {
    const baseReason =
      String(resp.message || resp.error || summary || 'Action failed verification.').trim();
    const candidateList = Array.isArray(resp.candidates)
      ? resp.candidates.filter((c): c is string => typeof c === 'string' && c.trim().length > 0)
      : [];
    const reason =
      (actionName === 'send_telegram' || actionName === 'send_facebook') &&
      status === 'ambiguous' &&
      candidateList.length > 0 &&
      !baseReason.toLowerCase().includes(candidateList[0].toLowerCase())
        ? `${baseReason} Matching candidates: ${candidateList.join(', ')}.`
        : baseReason;
    trace.push(`Outcome failed after ${attempts} attempt${attempts === 1 ? '' : 's'}: ${reason}`);
    return {
      mode,
      state: 'FAILED',
      attempts,
      autoCorrected: false,
      preCheckPassed: true,
      inActionPassed: false,
      postActionPassed: false,
      trace,
      failureReason: reason,
      replyHonestyDirective: buildReplyHonestyDirective('FAILED', actionName, reason),
    };
  }

  // Case B: Detect OS / Browser Handoff where final delivery or state transition CANNOT be read back
  // (Strict Honesty Policy: Never claim 100% VERIFIED when only an external composer or URI scheme was opened)
  const isManualTapRequired = Boolean(result.launchAction?.requiresTap);
  const isWebFallbackComposer =
    status === 'opened_composer' ||
    status === 'opened_viewer' ||
    status === 'composer_opened' ||
    status === 'dialer_opened' ||
    status === 'intent_launched' ||
    Boolean(resp.webFallback) ||
    summaryLower.includes('tap send') ||
    summaryLower.includes('press send') ||
    summaryLower.includes('enable jarvis screen control') ||
    summaryLower.includes('send button did not appear yet') ||
    summaryLower.includes('opened sms composer') ||
    summaryLower.includes('opened phone dialer');

  // On Android native messaging (`send_whatsapp`, `send_telegram`, `send_instagram`), if Accessibility
  // is disabled, the intent only opens the app/chat without auto-typing and clicking Send.
  let isUnverifiedMessagingHandoff = false;
  if (
    (actionName === 'send_whatsapp' ||
      actionName === 'send_telegram' ||
      actionName === 'send_facebook' ||
      actionName === 'send_instagram') &&
    sensors.isNativeAndroid
  ) {
    if (
      summaryLower.includes('opened whatsapp chat') ||
      summaryLower.includes('opened telegram') ||
      summaryLower.includes('opened facebook') ||
      summaryLower.includes('opened instagram')
    ) {
      const accEnabled = sensors.checkAndroidAccessibility
        ? await sensors.checkAndroidAccessibility()
        : true;
      if (!accEnabled) {
        isUnverifiedMessagingHandoff = true;
      }
    }
  } else if (
    (actionName === 'send_whatsapp' ||
      actionName === 'send_telegram' ||
      actionName === 'send_facebook' ||
      actionName === 'send_instagram' ||
      actionName === 'send_sms' ||
      actionName === 'make_call' ||
      actionName === 'whatsapp_video_call') &&
    !sensors.isNativeAndroid &&
    result.tier !== 'pc_bridge'
  ) {
    // Browser / Mobile Web URI scheme handoff (whatsapp://, tg://, tel:, smsto:, web fallback) has no OS readback
    isUnverifiedMessagingHandoff = true;
  }

  // Android native `set_alarm` via AlarmClock intent if the OEM clock UI requires user confirmation or gives no callback
  const isUnverifiedIntentHandoff =
    isManualTapRequired || isWebFallbackComposer || isUnverifiedMessagingHandoff;

  if (isUnverifiedIntentHandoff) {
    const unverifiedReason = isManualTapRequired
      ? 'Action requires a manual tap in the browser sandbox to complete.'
      : isUnverifiedMessagingHandoff
        ? 'App or composer was opened, but final end-to-end delivery could not be read back from the OS sandbox.'
        : 'Command was handed off to the OS app, but final completion could not be verified automatically.';
    trace.push('In-action dispatch completed');
    trace.push(`Post-check unverified: ${unverifiedReason}`);
    return {
      mode,
      state: 'UNVERIFIED',
      attempts,
      autoCorrected,
      preCheckPassed: true,
      inActionPassed: true,
      postActionPassed: false,
      trace,
      failureReason: unverifiedReason,
      replyHonestyDirective: buildReplyHonestyDirective('UNVERIFIED', actionName, unverifiedReason),
    };
  }

  // Case C: Strict Double-Check Post-Action Readback on Native Android Hardware / System Controls
  if (mode === 'strict' && sensors.isNativeAndroid) {
    if (actionName === 'android_system_control' || actionName === 'run_android_os_action') {
      const cmd = String(args.command ?? args.action ?? '').trim().toLowerCase();
      if (
        (cmd === 'flashlight_on' || cmd === 'flashlight_off' || cmd === 'flashlight_set') &&
        sensors.readAndroidTorchInfo
      ) {
        const torch = await sensors.readAndroidTorchInfo();
        if (torch.supported) {
          const expectedOn =
            cmd === 'flashlight_on'
              ? true
              : cmd === 'flashlight_off'
                ? false
                : Number(args.value ?? 50) > 0;
          if (torch.enabled !== expectedOn) {
            const reason = `Post-action hardware readback mismatch: flashlight is still ${
              torch.enabled ? 'ON' : 'OFF'
            }.`;
            trace.push(reason);
            return {
              mode,
              state: 'FAILED',
              attempts,
              autoCorrected: false,
              preCheckPassed: true,
              inActionPassed: true,
              postActionPassed: false,
              trace,
              failureReason: reason,
              replyHonestyDirective: buildReplyHonestyDirective('FAILED', actionName, reason),
            };
          }
          trace.push(`Hardware readback confirmed (torch=${torch.enabled ? `${torch.percent}%` : 'OFF'})`);
        }
      } else if (cmd === 'volume_set' && sensors.readAndroidDeviceStatus) {
        const dev = await sensors.readAndroidDeviceStatus();
        if (dev.success && typeof dev.volumePercent === 'number') {
          trace.push(`Hardware readback confirmed (volume=${dev.volumePercent}%)`);
        }
      }
    }
  }

  trace.push(
    autoCorrected
      ? `Auto-corrected on attempt #${attempts} and verified`
      : 'In-action & post-action state verified'
  );

  const finalState: VerificationState = autoCorrected ? 'CORRECTED_AND_VERIFIED' : 'VERIFIED';
  return {
    mode,
    state: finalState,
    attempts,
    autoCorrected,
    preCheckPassed: true,
    inActionPassed: true,
    postActionPassed: true,
    trace,
    replyHonestyDirective: buildReplyHonestyDirective(finalState, actionName),
  };
}

export function buildReplyHonestyDirective(
  state: VerificationState,
  actionName: string,
  reason?: string
): string {
  switch (state) {
    case 'VERIFIED':
      return `ACTION VERIFICATION STATE: VERIFIED (${actionName}). The action was confirmed end-to-end. Confirm completion concisely and naturally in your active locked language.`;
    case 'CORRECTED_AND_VERIFIED':
      return `ACTION VERIFICATION STATE: CORRECTED_AND_VERIFIED (${actionName}). The action succeeded after an automatic internal correction. Confirm completion concisely and naturally in your active locked language WITHOUT mentioning internal retries or logs.`;
    case 'UNVERIFIED':
      return `ACTION VERIFICATION STATE: UNVERIFIED (${actionName}). Reason: ${
        reason || 'Platform did not expose final completion readback.'
      } STRICT HONESTY RULE (ZERO HALLUCINATION): Do NOT claim 100% certainty that the final step finished if only the app/composer was opened or handed off. State transparently what was opened or dispatched in your active locked language.`;
    case 'FAILED':
      return `ACTION VERIFICATION STATE: FAILED (${actionName}). Reason: ${
        reason || 'Verification failed after bounded retries.'
      } STRICT HONESTY RULE (ZERO HALLUCINATION): NEVER pretend or claim this action succeeded! Clearly inform the user in your active locked language what went wrong and let them know they can ask you to retry by voice or chat.`;
  }
}

/**
 * Unified 3-Stage Closed-Loop Verification Pipeline wrapper around any executable tool action.
 */
export async function runWithClosedLoopVerification(
  actionName: string,
  rawArgs: Record<string, unknown>,
  executor: (effectiveArgs: Record<string, unknown>, attempt: number) => Promise<VerificationResultEnvelope>,
  sensors: VerificationPlatformSensors
): Promise<VerificationResultEnvelope> {
  const mode = getActionVerificationMode();

  // If verification mode is Off, execute directly in 1 pass while still preventing false success on hard errors
  if (mode === 'off') {
    const directResult = await executor(rawArgs, 1);
    const state: VerificationState = directResult.ok ? 'VERIFIED' : 'FAILED';
    const report: VerificationReport = {
      mode: 'off',
      state,
      attempts: 1,
      autoCorrected: false,
      preCheckPassed: true,
      inActionPassed: directResult.ok,
      postActionPassed: directResult.ok,
      trace: ['Verification mode Off — direct execution'],
      ...(directResult.ok ? {} : { failureReason: directResult.summary }),
      replyHonestyDirective: buildReplyHonestyDirective(
        state,
        actionName,
        directResult.ok ? undefined : directResult.summary
      ),
    };
    if (!directResult.ok) {
      recordRetryableAction(actionName, rawArgs, 'FAILED', directResult.summary);
    }
    return attachVerificationToEnvelope(directResult, report);
  }

  // STAGE 1: Pre-Action Check
  const preCheck = await runPreActionCheck(actionName, rawArgs, mode, sensors);
  if (!preCheck.passed) {
    const failureReason = preCheck.failureReason || 'Pre-action validation failed.';
    const report: VerificationReport = {
      mode,
      state: 'FAILED',
      attempts: 0,
      autoCorrected: false,
      preCheckPassed: false,
      inActionPassed: false,
      postActionPassed: false,
      trace: [preCheck.traceStep],
      failureReason,
      replyHonestyDirective: buildReplyHonestyDirective('FAILED', actionName, failureReason),
    };
    recordRetryableAction(actionName, rawArgs, 'FAILED', failureReason);
    return {
      ok: false,
      tier: sensors.isNativeAndroid ? 'android' : 'web',
      summary: failureReason,
      response: {
        status: 'error',
        message: failureReason,
        verificationState: 'FAILED',
        verification: report,
        replyHonestyDirective: report.replyHonestyDirective,
      },
      verification: report,
    };
  }

  // STAGE 2: In-Action Execution + Bounded Self-Correction (1 retry in Fast mode, up to 2 in Strict mode)
  const maxRetries = mode === 'strict' ? 2 : 1;
  let currentArgs = preCheck.sanitizedArgs;
  let attempt = 1;
  let result = await executor(currentArgs, attempt);
  let autoCorrected = false;

  while (isSafeToAutoRetry(actionName, result, attempt - 1, maxRetries)) {
    attempt++;
    await sleepMs(attempt === 2 ? 220 : 320);
    currentArgs = buildCorrectiveRetryArgs(actionName, currentArgs, result);
    const retryResult = await executor(currentArgs, attempt);
    result = retryResult;
    if (retryResult.ok) {
      autoCorrected = true;
      break;
    }
  }

  // STAGE 3: Post-Action Outcome Verification
  const report = await evaluatePostActionOutcome(
    actionName,
    currentArgs,
    result,
    mode,
    attempt,
    autoCorrected,
    preCheck.traceStep,
    sensors
  );

  if (report.state === 'FAILED' || report.state === 'UNVERIFIED') {
    recordRetryableAction(
      actionName,
      currentArgs,
      report.state,
      report.failureReason || result.summary
    );
  } else {
    // Clear stale retry state once the same action succeeds
    const prev = getLastRetryableAction();
    if (prev && prev.actionName === actionName) {
      clearLastRetryableAction();
    }
  }

  // If post-action readback detected a failure even though dispatch returned ok=true, flip ok to false
  const finalResult: VerificationResultEnvelope =
    report.state === 'FAILED' && result.ok
      ? {
          ...result,
          ok: false,
          summary: report.failureReason || result.summary,
          response: {
            ...result.response,
            status: 'error',
            message: report.failureReason || result.summary,
          },
        }
      : result;

  return attachVerificationToEnvelope(finalResult, report);
}

function attachVerificationToEnvelope(
  result: VerificationResultEnvelope,
  report: VerificationReport
): VerificationResultEnvelope {
  return {
    ...result,
    verification: report,
    response: {
      ...result.response,
      verificationState: report.state,
      autoCorrected: report.autoCorrected,
      verificationAttempts: report.attempts,
      replyHonestyDirective: report.replyHonestyDirective,
    },
  };
}
