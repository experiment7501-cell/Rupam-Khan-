import React, { useEffect, useRef, useState } from 'react';
import {
  ArchiveRestore,
  Check,
  Copy,
  Download,
  FileUp,
  ClipboardPaste,
  AlertCircle,
  ShieldCheck,
} from 'lucide-react';
import { haptics } from '../lib/haptics';
import { isNativeApp } from '../lib/apiConfig';
import {
  loadNativePersistentBackup,
  saveNativePersistentBackup,
} from '../lib/automationBridge';
import {
  exportChatHistoryForBackup,
  getChatVaultStats,
  importChatHistoryFromBackup,
} from '../lib/chatHistoryVault';

export const JARVIS_BACKUP_STORAGE_KEYS = [
  'jarvis_memory_bank_v1',
  'jarvis_memory_bank_v2',
  'jarvis_conversation_ledger_v1',
  'jarvis_reminders_v1',
  'jarvis_navigation_guides_v1',
  'jarvis_chat_sessions_v2',
  'jarvis_chat_messages_v2',
  'jarvis_chat_history_v1',
  'jarvis_settings_v5',
  'jarvis_action_verification_mode_v1',
  'jarvis_autopilot_config_v1',
  'jarvis_assistant_language_v1',
  'jarvis_local_contacts_v1',
  'jarvis_contacts_synced_v1',
  'jarvis_contacts_vault_v1',
  'jarvis_spoken_contact_aliases_v1',
  'jarvis_custom_gemini_api_key',
  'jarvis_local_bridge_url_v1',
  'jarvis_local_bridge_token_v1',
  'jarvis_auto_screen_vision_v1',
  'jarvis_haptics_enabled_v1',
  'jarvis_haptics_intensity_v1',
  'jarvis_theme_v1',
] as const;

export interface JarvisBackupBundle {
  app: 'JARVIS_AI_ASSISTANT';
  version: 2;
  exportedAt: string;
  stats: {
    memoriesCount: number;
    navigationGuidesCount?: number;
    sessionsCount?: number;
    messagesCount: number;
    contactsCount: number;
    hasCustomApiKey: boolean;
  };
  storage: Record<string, string>;
}

function safeCountJsonArray(raw: string | null): number {
  if (!raw) return 0;
  try {
    const parsed = JSON.parse(raw);
    return Array.isArray(parsed) ? parsed.length : 0;
  } catch {
    return 0;
  }
}

export function buildBackupBundle(): JarvisBackupBundle {
  const storage: Record<string, string> = {};
  for (const key of JARVIS_BACKUP_STORAGE_KEYS) {
    try {
      const val = window.localStorage.getItem(key);
      if (val !== null) {
        storage[key] = val;
      }
    } catch {
      // ignore storage errors
    }
  }

  return {
    app: 'JARVIS_AI_ASSISTANT',
    version: 2,
    exportedAt: new Date().toISOString(),
    stats: {
      memoriesCount: safeCountJsonArray(
        storage.jarvis_memory_bank_v2 ?? storage.jarvis_memory_bank_v1 ?? null
      ),
      navigationGuidesCount: safeCountJsonArray(storage.jarvis_navigation_guides_v1 ?? null),
      messagesCount: safeCountJsonArray(storage.jarvis_chat_history_v1 ?? null),
      contactsCount: safeCountJsonArray(
        storage.jarvis_local_contacts_v1 ?? storage.jarvis_contacts_vault_v1 ?? null
      ),
      hasCustomApiKey: Boolean(storage.jarvis_custom_gemini_api_key?.trim()),
    },
    storage,
  };
}

export async function buildBackupBundleAsync(): Promise<JarvisBackupBundle> {
  const base = buildBackupBundle();
  try {
    const idbExport = await exportChatHistoryForBackup();
    if (idbExport.sessionsCount > 0 || idbExport.messagesCount > 0) {
      base.storage.jarvis_chat_sessions_v2 = idbExport.sessionsJson;
      base.storage.jarvis_chat_messages_v2 = idbExport.messagesJson;
      base.storage.jarvis_chat_history_v1 = idbExport.legacyHistoryJson;
      base.stats.sessionsCount = idbExport.sessionsCount;
      base.stats.messagesCount = idbExport.messagesCount;
    }
  } catch {
    // Keep base localStorage snapshot if IndexedDB is unavailable
  }
  return base;
}

export function parseAndRestoreBundle(rawJson: string): {
  ok: boolean;
  message: string;
} {
  try {
    const trimmed = rawJson.trim();
    if (!trimmed) {
      return { ok: false, message: 'Backup data is empty.' };
    }
    const parsed = JSON.parse(trimmed) as Partial<JarvisBackupBundle> & Record<string, unknown>;
    const storageObj =
      parsed && typeof parsed.storage === 'object' && parsed.storage !== null
        ? (parsed.storage as Record<string, unknown>)
        : null;

    if (!storageObj) {
      return {
        ok: false,
        message: 'Invalid JARVIS backup format. Missing storage data.',
      };
    }

    let restoredKeys = 0;
    for (const key of JARVIS_BACKUP_STORAGE_KEYS) {
      if (key === 'jarvis_chat_sessions_v2' || key === 'jarvis_chat_messages_v2') {
        if (typeof storageObj[key] === 'string') restoredKeys += 1;
        continue;
      }
      const value = storageObj[key];
      if (typeof value === 'string') {
        window.localStorage.setItem(key, value);
        restoredKeys += 1;
      }
    }

    if (restoredKeys === 0) {
      return {
        ok: false,
        message: 'No valid JARVIS data keys found in this backup.',
      };
    }

    const memoriesCount = safeCountJsonArray(
      typeof storageObj.jarvis_memory_bank_v2 === 'string'
        ? storageObj.jarvis_memory_bank_v2
        : typeof storageObj.jarvis_memory_bank_v1 === 'string'
          ? storageObj.jarvis_memory_bank_v1
          : null
    );
    const guidesCount = safeCountJsonArray(
      typeof storageObj.jarvis_navigation_guides_v1 === 'string'
        ? storageObj.jarvis_navigation_guides_v1
        : null
    );
    const sessionsCount = safeCountJsonArray(
      typeof storageObj.jarvis_chat_sessions_v2 === 'string'
        ? storageObj.jarvis_chat_sessions_v2
        : null
    );
    const messagesCount = safeCountJsonArray(
      typeof storageObj.jarvis_chat_messages_v2 === 'string'
        ? storageObj.jarvis_chat_messages_v2
        : typeof storageObj.jarvis_chat_history_v1 === 'string'
          ? storageObj.jarvis_chat_history_v1
          : null
    );

    const chatLabel =
      sessionsCount > 0
        ? `${sessionsCount} chat sessions (${messagesCount} messages)`
        : `${messagesCount} messages`;

    return {
      ok: true,
      message: `Restored ${memoriesCount} memories, ${guidesCount} navigation guides, ${chatLabel}, and all settings.`,
    };
  } catch {
    return {
      ok: false,
      message: 'Could not parse backup JSON. Please check the file or copied text.',
    };
  }
}

/**
 * Full async restore: restores localStorage keys AND imports v2 multi-session chat
 * history (or legacy v1 fallback) directly into browser IndexedDB.
 */
export async function parseAndRestoreBundleAsync(rawJson: string): Promise<{
  ok: boolean;
  message: string;
}> {
  const baseResult = parseAndRestoreBundle(rawJson);
  if (!baseResult.ok) return baseResult;

  try {
    const parsed = JSON.parse(rawJson.trim()) as Partial<JarvisBackupBundle> &
      Record<string, unknown>;
    const storageObj =
      parsed && typeof parsed.storage === 'object' && parsed.storage !== null
        ? (parsed.storage as Record<string, unknown>)
        : null;
    if (storageObj) {
      await importChatHistoryFromBackup(storageObj);
    }
  } catch {
    // Non-fatal: localStorage keys are already restored
  }

  return baseResult;
}

/**
 * Automatically mirrors user data to `Downloads/JARVIS_AutoBackup_Vault.json` on Android
 * whenever meaningful user data exists, and automatically restores it on a fresh install
 * if local storage was wiped during a one-time APK signature transition.
 */
export async function syncNativeAndroidAutoBackupOnStartup(): Promise<boolean> {
  if (!isNativeApp() || typeof window === 'undefined') return false;
  try {
    const bundle = await buildBackupBundleAsync();
    const hasLocalData =
      bundle.stats.memoriesCount > 0 ||
      (bundle.stats.navigationGuidesCount ?? 0) > 0 ||
      (bundle.stats.sessionsCount ?? 0) > 0 ||
      bundle.stats.messagesCount > 0 ||
      bundle.stats.contactsCount > 0 ||
      bundle.stats.hasCustomApiKey;

    if (!hasLocalData) {
      const loaded = await loadNativePersistentBackup();
      if (loaded.success && loaded.json) {
        const res = await parseAndRestoreBundleAsync(loaded.json);
        if (res.ok) {
          return true;
        }
      }
      return false;
    }

    await saveNativePersistentBackup(JSON.stringify(bundle, null, 2));
    return false;
  } catch {
    return false;
  }
}

export const DataBackupRestoreCard: React.FC = () => {
  const fileInputRef = useRef<HTMLInputElement | null>(null);
  const [statusMessage, setStatusMessage] = useState<string | null>(null);
  const [isError, setIsError] = useState(false);
  const [copiedBackup, setCopiedBackup] = useState(false);
  const [showPasteBox, setShowPasteBox] = useState(false);
  const [pasteText, setPasteText] = useState('');

  const [vaultStats, setVaultStats] = useState<{ sessionsCount: number; messagesCount: number }>({
    sessionsCount: 0,
    messagesCount: 0,
  });

  const bundlePreview = buildBackupBundle();

  useEffect(() => {
    let active = true;
    void getChatVaultStats()
      .then((stats) => {
        if (active) {
          setVaultStats({
            sessionsCount: stats.sessionsCount,
            messagesCount: stats.messagesCount,
          });
        }
      })
      .catch(() => {});
    return () => {
      active = false;
    };
  }, []);

  useEffect(() => {
    if (!isNativeApp()) return;
    const hasData =
      bundlePreview.stats.memoriesCount > 0 ||
      (bundlePreview.stats.navigationGuidesCount ?? 0) > 0 ||
      vaultStats.sessionsCount > 0 ||
      bundlePreview.stats.messagesCount > 0 ||
      bundlePreview.stats.contactsCount > 0 ||
      bundlePreview.stats.hasCustomApiKey;
    if (hasData) {
      void buildBackupBundleAsync().then((full) =>
        saveNativePersistentBackup(JSON.stringify(full, null, 2))
      );
    }
  }, [
    bundlePreview.stats.memoriesCount,
    bundlePreview.stats.navigationGuidesCount,
    bundlePreview.stats.messagesCount,
    bundlePreview.stats.contactsCount,
    bundlePreview.stats.hasCustomApiKey,
    vaultStats.sessionsCount,
  ]);

  const handleDownloadBackup = async () => {
    haptics.medium();
    setIsError(false);
    const bundle = await buildBackupBundleAsync();
    const jsonString = JSON.stringify(bundle, null, 2);
    const dateStamp = new Date().toISOString().slice(0, 10);
    const fileName = `jarvis-backup-${dateStamp}.json`;

    if (isNativeApp()) {
      const saved = await saveNativePersistentBackup(jsonString);
      if (saved.success) {
        haptics.success();
        setStatusMessage(
          `Saved backup to ${saved.path || 'Downloads/JARVIS_AutoBackup_Vault.json'} on your phone.`
        );
        return;
      }
    }

    try {
      const blob = new Blob([jsonString], { type: 'application/json' });
      const file = new File([blob], fileName, { type: 'application/json' });
      if (
        typeof navigator !== 'undefined' &&
        typeof navigator.canShare === 'function' &&
        navigator.canShare({ files: [file] })
      ) {
        await navigator.share({
          title: 'JARVIS Data Backup',
          text: 'JARVIS AI Assistant data backup (memories, chats, contacts, API key & settings)',
          files: [file],
        });
        setStatusMessage(`Shared backup file (${fileName}).`);
        return;
      }
    } catch {
      // Fallback to direct download below
    }

    try {
      const blob = new Blob([jsonString], { type: 'application/json' });
      const url = URL.createObjectURL(blob);
      const anchor = document.createElement('a');
      anchor.href = url;
      anchor.download = fileName;
      document.body.appendChild(anchor);
      anchor.click();
      document.body.removeChild(anchor);
      setTimeout(() => URL.revokeObjectURL(url), 1500);
      setStatusMessage(`Downloaded ${fileName}.`);
    } catch {
      try {
        await navigator.clipboard.writeText(jsonString);
        setCopiedBackup(true);
        setTimeout(() => setCopiedBackup(false), 2400);
        setStatusMessage('Backup JSON copied to clipboard.');
      } catch {
        setIsError(true);
        setStatusMessage('Unable to export file. Use Copy Backup instead.');
      }
    }
  };

  const handleCopyBackup = async () => {
    haptics.light();
    setIsError(false);
    const bundle = await buildBackupBundleAsync();
    const jsonString = JSON.stringify(bundle, null, 2);
    if (isNativeApp()) {
      void saveNativePersistentBackup(jsonString);
    }
    try {
      await navigator.clipboard.writeText(jsonString);
      setCopiedBackup(true);
      setTimeout(() => setCopiedBackup(false), 2400);
      setStatusMessage('Full backup copied to clipboard. Paste it in Notes or WhatsApp to save.');
    } catch {
      setShowPasteBox(true);
      setPasteText(jsonString);
      setStatusMessage('Copy the backup JSON text shown below.');
    }
  };

  const handleFileChange = async (e: React.ChangeEvent<HTMLInputElement>) => {
    const file = e.target.files?.[0];
    e.target.value = '';
    if (!file) return;
    try {
      const text = await file.text();
      const result = await parseAndRestoreBundleAsync(text);
      if (result.ok) {
        haptics.success();
        setIsError(false);
        setStatusMessage(`${result.message} Reloading...`);
        window.setTimeout(() => {
          window.location.reload();
        }, 700);
      } else {
        haptics.error();
        setIsError(true);
        setStatusMessage(result.message);
      }
    } catch {
      haptics.error();
      setIsError(true);
      setStatusMessage('Failed to read backup file.');
    }
  };

  const handleRestoreButton = async () => {
    haptics.light();
    if (isNativeApp()) {
      const loaded = await loadNativePersistentBackup();
      if (loaded.success && loaded.json) {
        const result = await parseAndRestoreBundleAsync(loaded.json);
        if (result.ok) {
          haptics.success();
          setIsError(false);
          setStatusMessage(`${result.message} Reloading...`);
          window.setTimeout(() => {
            window.location.reload();
          }, 700);
          return;
        }
      }
    }
    fileInputRef.current?.click();
  };

  const handlePasteRestore = async () => {
    haptics.medium();
    let candidate = pasteText.trim();
    if (!candidate && typeof navigator !== 'undefined' && navigator.clipboard?.readText) {
      try {
        candidate = (await navigator.clipboard.readText()).trim();
      } catch {
        // user may need to paste manually into the box
      }
    }

    if (!candidate) {
      setShowPasteBox(true);
      setIsError(false);
      setStatusMessage('Paste your copied JARVIS backup JSON below and tap Restore Now.');
      return;
    }

    const result = await parseAndRestoreBundleAsync(candidate);
    if (result.ok) {
      haptics.success();
      setIsError(false);
      setStatusMessage(`${result.message} Reloading...`);
      window.setTimeout(() => {
        window.location.reload();
      }, 700);
    } else {
      haptics.error();
      setIsError(true);
      setStatusMessage(result.message);
      setShowPasteBox(true);
    }
  };

  return (
    <div className="rounded-3xl clay-card p-4 space-y-3.5">
      <div className="flex items-start justify-between gap-3">
        <div className="flex items-center gap-2.5 min-w-0">
          <div className="w-9 h-9 rounded-2xl clay-inset flex items-center justify-center text-[#2C6769] dark:text-[#63BEB9] shrink-0">
            <ArchiveRestore size={17} />
          </div>
          <div className="min-w-0">
            <p className="text-sm font-semibold text-[#1F1B18] dark:text-[#F4EEE6] truncate">
              Backup &amp; Restore Data
            </p>
            <p className="text-xs text-[#6B6259] dark:text-[#A89C8E] truncate">
              {bundlePreview.stats.memoriesCount} memories ·{' '}
              {vaultStats.sessionsCount > 0
                ? `${vaultStats.sessionsCount} sessions`
                : `${bundlePreview.stats.messagesCount} chats`}{' '}
              · {bundlePreview.stats.contactsCount} saved contacts
            </p>
          </div>
        </div>
        <span className="inline-flex items-center gap-1 text-[11px] font-medium text-[#2C6769] dark:text-[#63BEB9] shrink-0">
          <ShieldCheck size={12} />
          APK Safe
        </span>
      </div>

      <p className="text-xs text-[#6B6259] dark:text-[#A89C8E] leading-relaxed">
        All future GitHub APK builds share a permanent signing key so they update directly over this version. If your phone still has an older pre-update APK installed from before today, uninstall that old APK <strong>one last time</strong>, install the new APK, and your future updates will always install directly on top without ever showing &ldquo;App not installed&rdquo;.
      </p>

      <div className="grid grid-cols-2 gap-2">
        <button
          type="button"
          onClick={() => void handleDownloadBackup()}
          className="min-h-[42px] px-3 py-2 rounded-2xl text-xs font-semibold clay-btn-teal text-white flex items-center justify-center gap-1.5"
        >
          <Download size={14} />
          <span>Export Backup</span>
        </button>

        <button
          type="button"
          onClick={() => void handleCopyBackup()}
          className="min-h-[42px] px-3 py-2 rounded-2xl text-xs font-semibold clay-btn-soft text-[#1F1B18] dark:text-[#F4EEE6] flex items-center justify-center gap-1.5"
        >
          {copiedBackup ? <Check size={14} /> : <Copy size={14} />}
          <span>{copiedBackup ? 'Copied JSON' : 'Copy Backup'}</span>
        </button>

        <button
          type="button"
          onClick={() => void handleRestoreButton()}
          className="min-h-[42px] px-3 py-2 rounded-2xl text-xs font-semibold clay-btn-soft text-[#1F1B18] dark:text-[#F4EEE6] flex items-center justify-center gap-1.5"
        >
          <FileUp size={14} />
          <span>Restore File</span>
        </button>

        <button
          type="button"
          onClick={() => {
            if (!showPasteBox) {
              haptics.light();
              setShowPasteBox(true);
              setIsError(false);
              setStatusMessage('Paste your copied backup JSON below and tap Restore Now.');
            } else {
              void handlePasteRestore();
            }
          }}
          className="min-h-[42px] px-3 py-2 rounded-2xl text-xs font-semibold clay-btn-soft text-[#1F1B18] dark:text-[#F4EEE6] flex items-center justify-center gap-1.5"
        >
          <ClipboardPaste size={14} />
          <span>{showPasteBox ? 'Restore Now' : 'Paste Backup'}</span>
        </button>
      </div>

      <input
        ref={fileInputRef}
        type="file"
        accept=".json,application/json,text/plain"
        onChange={handleFileChange}
        className="hidden"
      />

      {showPasteBox && (
        <div className="space-y-2 pt-1">
          <textarea
            value={pasteText}
            onChange={(e) => setPasteText(e.target.value)}
            placeholder='Paste your JARVIS backup JSON here (starts with {"app": "JARVIS_AI_ASSISTANT"...})'
            rows={4}
            className="clay-input w-full rounded-2xl px-3 py-2.5 text-xs font-mono"
          />
          <div className="flex items-center justify-end gap-2">
            <button
              type="button"
              onClick={() => {
                setShowPasteBox(false);
                setPasteText('');
                setStatusMessage(null);
              }}
              className="px-3 py-1.5 rounded-xl text-xs font-semibold clay-btn-soft text-[#6B6259] dark:text-[#A89C8E]"
            >
              Cancel
            </button>
            <button
              type="button"
              onClick={() => void handlePasteRestore()}
              className="px-3.5 py-1.5 rounded-xl text-xs font-semibold clay-btn-teal text-white"
            >
              Restore Now
            </button>
          </div>
        </div>
      )}

      {statusMessage && (
        <div
          className={`rounded-2xl px-3 py-2 text-xs flex items-center gap-2 ${
            isError
              ? 'bg-[#C95238]/12 text-[#B8432A] dark:text-[#F28C74]'
              : 'clay-inset text-[#2C6769] dark:text-[#63BEB9]'
          }`}
        >
          {isError ? <AlertCircle size={14} className="shrink-0" /> : <Check size={14} className="shrink-0" />}
          <span className="leading-snug">{statusMessage}</span>
        </div>
      )}
    </div>
  );
};
