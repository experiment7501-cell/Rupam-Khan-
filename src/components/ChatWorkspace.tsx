import React, { useRef, useEffect, useState, useCallback, useMemo } from 'react';
import { motion, AnimatePresence } from 'motion/react';
import {
  Camera,
  Paperclip,
  Mic,
  Send,
  Square,
  Trash2,
  Globe,
  MessageSquare,
  AlertCircle,
  X,
  Copy,
  Check,
  ArrowDown,
  Zap,
  CheckCircle2,
  XCircle,
  ShieldAlert,
  Loader2,
  Pencil,
  RotateCcw,
  Film,
  Clock,
  Settings,
  Volume2,
  ExternalLink,
  Users,
  History,
  Pin,
  Plus,
  Search,
} from 'lucide-react';
import Markdown from 'react-markdown';
import remarkGfm from 'remark-gfm';
import rehypeHighlight from 'rehype-highlight';
import type { AutomationLogEntry, ChatMediaAttachment, Message } from '../types';
import { isSafeNativeLaunchUri, isSafeWebLaunchUrl } from '../lib/automationBridge';
import { haptics } from '../lib/haptics';
import { formatFileSize } from '../lib/mediaAttachments';
import { EASE_OUT_EXPO, SPRING_SNAPPY } from '../lib/motion';
import { JarvisMark } from './JarvisMark';
import { ChatCameraCaptureModal } from './ChatCameraCaptureModal';

export interface AttachmentNotice {
  message: string;
  showSettingsCta?: boolean;
}

interface ChatWorkspaceProps {
  messages: Message[];
  attachments: ChatMediaAttachment[];
  attachmentNotice: AttachmentNotice | null;
  isPreparingMedia: boolean;
  isListening: boolean;
  liveTranscript?: string;
  isProcessing: boolean;
  isSpeakingTts?: boolean;
  speakingMessageId?: string | null;
  activeToolLabel: string | null;
  isOnline: boolean;
  onSend: (text: string) => void;
  onStopGeneration: () => void;
  onToggleListening: () => void;
  onToggleSpeakMessage?: (message: Message) => void;
  onClearChat: () => void;
  onSelectMediaFiles: (files: FileList | File[]) => void;
  onRemoveAttachment: (attachmentId: string) => void;
  onDismissAttachmentNotice: () => void;
  onOpenSettings: () => void;
  onOpenContacts?: (query?: string) => void;
  onEditUserMessage: (messageId: string, newText: string) => void;
  onRetryAiMessage: (aiMessageId: string) => void;
  onConfirmAutomation?: (messageId: string, logEntry: AutomationLogEntry) => void;
  onCancelAutomation?: (messageId: string, logId: string) => void;
  isMobileLayout?: boolean;
  isMobileKeyboardOpen?: boolean;
  activeSessionTitle?: string | null;
  activeSessionPinned?: boolean;
  onOpenHistory?: () => void;
  onNewChat?: () => void;
}

function extractTextFromNode(node: React.ReactNode): string {
  if (typeof node === 'string' || typeof node === 'number') return String(node);
  if (Array.isArray(node)) return node.map(extractTextFromNode).join('');
  if (React.isValidElement<{ children?: React.ReactNode }>(node)) {
    return extractTextFromNode(node.props.children);
  }
  return '';
}

const CodeBlockPre: React.FC<React.HTMLAttributes<HTMLPreElement>> = ({ children, ...props }) => {
  const [copied, setCopied] = useState(false);

  const handleCopy = () => {
    const raw = extractTextFromNode(children).trim();
    if (!raw || !navigator.clipboard) return;
    navigator.clipboard
      .writeText(raw)
      .then(() => {
        haptics.light();
        setCopied(true);
        window.setTimeout(() => setCopied(false), 1800);
      })
      .catch(() => {});
  };

  return (
    <div className="relative group my-3">
      <button
        type="button"
        onClick={handleCopy}
        aria-label="Copy code"
        className="absolute top-2.5 right-2.5 min-h-[30px] px-2.5 rounded-lg clay-btn-soft text-[11px] font-medium text-[#5A5148] dark:text-[#C9BEB0] flex items-center gap-1 opacity-90 sm:opacity-0 sm:group-hover:opacity-100 focus-visible:opacity-100 transition-opacity"
      >
        {copied ? <Check size={12} className="text-[#2C6E63] dark:text-[#63BEB9]" /> : <Copy size={12} />}
        <span>{copied ? 'Copied' : 'Copy'}</span>
      </button>
      <pre
        {...props}
        className="clay-inset rounded-2xl p-4 pr-20 overflow-x-auto text-[13px] leading-relaxed font-mono text-[#2A2420] dark:text-[#EAE2D7]"
      >
        {children}
      </pre>
    </div>
  );
};

// Module-level stable plugin & component references so react-markdown NEVER rebuilds AST unnecessarily
const REMARK_PLUGINS = [remarkGfm];
const REHYPE_PLUGINS = [rehypeHighlight];
const MARKDOWN_COMPONENTS = { pre: CodeBlockPre };

interface RateLimitCooldownCardProps {
  message: string;
  retryReadyAt?: number;
  disabled: boolean;
  onRetry: () => void;
}

const RateLimitCooldownCard: React.FC<RateLimitCooldownCardProps> = React.memo(
  ({ message, retryReadyAt, disabled, onRetry }) => {
    const [secondsLeft, setSecondsLeft] = useState(() =>
      retryReadyAt ? Math.max(0, Math.ceil((retryReadyAt - Date.now()) / 1000)) : 0
    );

    useEffect(() => {
      if (!retryReadyAt) return;
      let timer: number | null = null;
      const update = () => {
        const next = Math.max(0, Math.ceil((retryReadyAt - Date.now()) / 1000));
        setSecondsLeft(next);
        if (next <= 0 && timer !== null) {
          window.clearInterval(timer);
          timer = null;
        }
      };
      update();
      if (retryReadyAt > Date.now()) {
        timer = window.setInterval(update, 1000);
      }
      return () => {
        if (timer !== null) window.clearInterval(timer);
      };
    }, [retryReadyAt]);

    return (
      <div className="space-y-3">
        <div className="flex items-start gap-2.5">
          <div className="w-8 h-8 rounded-xl bg-[#F4E6D4] dark:bg-[#3F2E1E] text-[#9A5524] dark:text-[#F0B46B] flex items-center justify-center shrink-0 mt-0.5">
            <Clock size={16} />
          </div>
          <div className="min-w-0 flex-1">
            <p className="text-sm font-semibold text-[#6F3A16] dark:text-[#F5C58A]">API cooldown in progress</p>
            <p className="text-xs text-[#6B5A4C] dark:text-[#D1C0AE] mt-0.5 leading-relaxed">
              {message || 'Gemini rate limit reached briefly. Wait a moment and retry cleanly.'}
            </p>
          </div>
        </div>

        <div className="flex flex-wrap items-center justify-between gap-2 pt-1">
          <span className="text-[11px] font-mono tabular-nums font-semibold text-[#8A5A32] dark:text-[#E5B076]">
            {secondsLeft > 0 ? `Suggested wait: ${secondsLeft}s` : 'Ready to retry now'}
          </span>
          <button
            type="button"
            disabled={disabled}
            onClick={() => {
              haptics.medium();
              onRetry();
            }}
            className="min-h-[36px] px-3.5 rounded-xl clay-btn-primary text-xs font-semibold flex items-center gap-1.5 disabled:opacity-50"
          >
            <RotateCcw size={13} />
            <span>Retry</span>
          </button>
        </div>
      </div>
    );
  }
);
RateLimitCooldownCard.displayName = 'RateLimitCooldownCard';

interface ChatMessageItemProps {
  msg: Message;
  isActivePending: boolean;
  isEditing: boolean;
  isProcessing: boolean;
  isSpeakingThis: boolean;
  canSpeak: boolean;
  onStartEdit: (msg: Message) => void;
  onCancelEdit: () => void;
  onCommitEdit: (msg: Message, nextText: string) => void;
  onRetryAi: (aiId: string) => void;
  onToggleSpeak?: (msg: Message) => void;
  onConfirmAutomation?: (messageId: string, logEntry: AutomationLogEntry) => void;
  onCancelAutomation?: (messageId: string, logId: string) => void;
  onOpenSettings: () => void;
  onOpenContacts?: (query?: string) => void;
}

const ChatMessageItem: React.FC<ChatMessageItemProps> = React.memo(
  ({
    msg,
    isActivePending,
    isEditing,
    isProcessing,
    isSpeakingThis,
    canSpeak,
    onStartEdit,
    onCancelEdit,
    onCommitEdit,
    onRetryAi,
    onToggleSpeak,
    onConfirmAutomation,
    onCancelAutomation,
    onOpenSettings,
    onOpenContacts,
  }) => {
    const [copied, setCopied] = useState(false);
    const [editDraft, setEditDraft] = useState(msg.text);
    const editTextareaRef = useRef<HTMLTextAreaElement>(null);

    useEffect(() => {
      if (isEditing) {
        setEditDraft(msg.text);
        if (editTextareaRef.current) {
          const el = editTextareaRef.current;
          el.focus();
          el.setSelectionRange(el.value.length, el.value.length);
          el.style.height = 'auto';
          el.style.height = `${Math.min(el.scrollHeight, 180)}px`;
        }
      }
    }, [isEditing, msg.text]);

    const safeSources = useMemo(
      () =>
        (msg.groundingUrls || []).filter((u) => {
          try {
            const parsed = new URL(u.uri);
            return parsed.protocol === 'https:' || parsed.protocol === 'http:';
          } catch {
            return false;
          }
        }),
      [msg.groundingUrls]
    );

    const safeQueries = useMemo(
      () =>
        Array.from(
          new Set(
            (msg.webSearchQueries || [])
              .map((q) => q.trim())
              .filter(Boolean)
          )
        ).slice(0, 6),
      [msg.webSearchQueries]
    );

    const msgAttachments = msg.attachments || [];

    const handleCopyReply = () => {
      if (!msg.text.trim() || !navigator.clipboard) return;
      navigator.clipboard
        .writeText(msg.text)
        .then(() => {
          haptics.light();
          setCopied(true);
          window.setTimeout(() => setCopied(false), 1800);
        })
        .catch(() => {});
    };

    return (
      <div
        className={`flex w-full chat-msg-contain ${
          msg.role === 'user'
            ? 'justify-end'
            : msg.role === 'system'
              ? 'justify-center'
              : 'justify-start'
        }`}
      >
        {msg.role === 'system' ? (
          <div className="px-3.5 py-2 rounded-2xl clay-surface-soft text-xs text-[#5E544B] dark:text-[#D4C9BC] flex items-center gap-2 max-w-md text-center">
            {msg.isError && <AlertCircle size={14} className="text-[#C94B30] dark:text-[#F07A5B] shrink-0" />}
            <span>{msg.text}</span>
          </div>
        ) : msg.role === 'user' ? (
          <div className="max-w-[88%] sm:max-w-[76%] flex flex-col items-end space-y-1.5">
            {msgAttachments.length > 0 && (
              <div className="flex flex-wrap justify-end gap-2 w-full">
                {msgAttachments.map((att) =>
                  att.kind === 'image' ? (
                    att.previewUrl ? (
                      <img
                        key={att.id}
                        src={att.previewUrl}
                        alt={att.name || 'Attached photo'}
                        loading="lazy"
                        decoding="async"
                        className="max-w-[240px] max-h-[200px] w-auto h-auto object-cover rounded-2xl clay-card p-1"
                      />
                    ) : (
                      <div
                        key={att.id}
                        className="px-3 py-2 rounded-2xl clay-surface-soft text-xs text-[#5E544B] dark:text-[#D4C9BC] flex items-center gap-2"
                      >
                        <Camera size={13} className="text-[#C94B30] dark:text-[#F07A5B]" />
                        <span className="truncate max-w-[160px]">{att.name}</span>
                      </div>
                    )
                  ) : att.previewUrl ? (
                    <div
                      key={att.id}
                      className="rounded-2xl clay-card p-1.5 max-w-[280px] w-full overflow-hidden"
                    >
                      <video
                        src={att.previewUrl}
                        controls
                        playsInline
                        preload="metadata"
                        className="w-full max-h-[210px] rounded-xl bg-[#181512]"
                      />
                      <div className="px-1.5 pt-1 flex items-center justify-between gap-2 text-[10px] text-[#6B6259] dark:text-[#A89C8E]">
                        <span className="truncate">{att.name}</span>
                        <span className="font-mono shrink-0">{formatFileSize(att.sizeBytes)}</span>
                      </div>
                    </div>
                  ) : (
                    <div
                      key={att.id}
                      className="px-3 py-2 rounded-2xl clay-surface-soft text-xs text-[#5E544B] dark:text-[#D4C9BC] flex items-center gap-2"
                    >
                      <Film size={13} className="text-[#2C6769] dark:text-[#63BEB9]" />
                      <span className="truncate max-w-[160px]">{att.name}</span>
                      <span className="text-[10px] font-mono text-[#7C7166] dark:text-[#9A8E80]">
                        {formatFileSize(att.sizeBytes)}
                      </span>
                    </div>
                  )
                )}
              </div>
            )}

            {msgAttachments.length === 0 && msg.imagePreview && (
              <img
                src={`data:image/jpeg;base64,${msg.imagePreview}`}
                alt="Captured frame"
                loading="lazy"
                decoding="async"
                className="w-48 h-36 object-cover rounded-2xl clay-card p-1 ml-auto"
              />
            )}

            {isEditing ? (
              <div className="w-full min-w-[240px] sm:min-w-[320px] rounded-3xl rounded-tr-md clay-card p-3 space-y-2.5">
                <textarea
                  ref={editTextareaRef}
                  value={editDraft}
                  onChange={(e) => {
                    setEditDraft(e.target.value);
                    e.target.style.height = 'auto';
                    e.target.style.height = `${Math.min(e.target.scrollHeight, 180)}px`;
                  }}
                  onKeyDown={(e) => {
                    if (e.key === 'Escape') {
                      e.preventDefault();
                      onCancelEdit();
                    } else if (e.key === 'Enter' && (e.metaKey || e.ctrlKey)) {
                      e.preventDefault();
                      onCommitEdit(msg, editDraft);
                    }
                  }}
                  rows={2}
                  aria-label="Edit message"
                  className="w-full rounded-2xl clay-inset px-3.5 py-2.5 text-[15px] text-[#1F1B18] dark:text-[#F4EEE6] caret-[#16A34A] dark:caret-[#22C55E] outline-none resize-none leading-relaxed custom-scrollbar"
                />
                <div className="flex items-center justify-end gap-2">
                  <button
                    type="button"
                    onClick={onCancelEdit}
                    className="min-h-[34px] px-3 rounded-xl clay-btn-soft text-xs font-semibold text-[#5A5148] dark:text-[#C9BEB0]"
                  >
                    Cancel
                  </button>
                  <button
                    type="button"
                    onClick={() => onCommitEdit(msg, editDraft)}
                    disabled={
                      !editDraft.trim() && msgAttachments.length === 0 && !msg.imagePreview
                    }
                    className="min-h-[34px] px-3.5 rounded-xl clay-btn-primary text-xs font-semibold disabled:opacity-45"
                  >
                    Save &amp; Send
                  </button>
                </div>
              </div>
            ) : (
              <>
                <div className="clay-btn-primary rounded-3xl rounded-tr-md px-4 py-3 text-[15px] leading-relaxed whitespace-pre-wrap shadow-md">
                  {msg.text}
                </div>
                <div className="flex items-center justify-end pr-1">
                  <button
                    type="button"
                    onClick={() => onStartEdit(msg)}
                    aria-label="Edit message"
                    className="min-h-[30px] px-2.5 rounded-xl text-[11px] font-medium text-[#73685E] hover:text-[#1F1B18] hover:bg-[#1F1B18]/[0.05] dark:text-[#A5988A] dark:hover:text-[#F4EEE6] dark:hover:bg-[#F4EEE6]/[0.07] flex items-center gap-1 transition-colors"
                  >
                    <Pencil size={11} />
                    <span>Edit</span>
                  </button>
                </div>
              </>
            )}
          </div>
        ) : (
          <div className="flex gap-3 max-w-[94%] sm:max-w-[85%] items-start">
            <div className="w-8 h-8 rounded-xl clay-card flex items-center justify-center shrink-0 mt-0.5 text-[#C94B30] dark:text-[#F07A5B]">
              <JarvisMark size={15} />
            </div>
            <div className="min-w-0 flex-1 space-y-1.5">
              <div
                className={`rounded-3xl rounded-tl-md px-4 py-3.5 text-[15px] leading-relaxed ${
                  msg.isRateLimited
                    ? 'bg-[#FCF5EC] dark:bg-[#2E2318] border border-[#E7CCA8] dark:border-[#5C442B] text-[#4E3622] dark:text-[#F4DFC4] shadow-sm'
                    : msg.isError
                      ? 'bg-[#FDF1EE] dark:bg-[#2F1B18] border border-[#E5A497] dark:border-[#6B332C] text-[#8E2A1C] dark:text-[#F5B4A8] shadow-sm'
                      : 'clay-card text-[#1F1B18] dark:text-[#F4EEE6]'
                }`}
              >
                {isActivePending ? (
                  <div
                    className="flex items-center gap-1.5 py-1.5 px-1"
                    aria-label="JARVIS is typing"
                  >
                    <span className="w-2 h-2 rounded-full bg-[#DC5537] dark:bg-[#F07A5B] animate-bounce [animation-delay:0ms]" />
                    <span className="w-2 h-2 rounded-full bg-[#DC5537] dark:bg-[#F07A5B] animate-bounce [animation-delay:140ms]" />
                    <span className="w-2 h-2 rounded-full bg-[#DC5537] dark:bg-[#F07A5B] animate-bounce [animation-delay:280ms]" />
                  </div>
                ) : msg.isRateLimited ? (
                  <RateLimitCooldownCard
                    message={msg.text}
                    retryReadyAt={msg.retryReadyAt}
                    disabled={isProcessing}
                    onRetry={() => onRetryAi(msg.id)}
                  />
                ) : (
                  <div className="prose prose-stone dark:prose-invert prose-sm sm:prose-base max-w-none prose-p:leading-relaxed prose-p:text-[#241F1B] dark:prose-p:text-[#EAE2D7] prose-headings:font-display prose-headings:text-[#1F1B18] dark:prose-headings:text-[#F4EEE6] prose-strong:text-[#1F1B18] dark:prose-strong:text-[#F4EEE6] prose-code:text-[#B94128] dark:prose-code:text-[#F2967A] prose-code:bg-[#EDE6DA] dark:prose-code:bg-[#13100E] prose-code:px-1.5 prose-code:py-0.5 prose-code:rounded-md prose-code:before:content-none prose-code:after:content-none prose-a:text-[#2C6769] dark:prose-a:text-[#63BEB9] prose-a:font-medium">
                    <Markdown
                      remarkPlugins={REMARK_PLUGINS}
                      rehypePlugins={REHYPE_PLUGINS}
                      components={MARKDOWN_COMPONENTS}
                    >
                      {msg.text}
                    </Markdown>
                  </div>
                )}

                {(safeQueries.length > 0 || safeSources.length > 0) && (
                  <div className="mt-3.5 pt-3 border-t border-[#1F1B18]/[0.08] dark:border-[#F4EEE6]/[0.1] space-y-2.5">
                    {safeQueries.length > 0 && (
                      <div>
                        <div className="text-[11px] font-medium text-[#6B6259] dark:text-[#A89C8E] mb-1.5 flex items-center gap-1.5">
                          <Search size={12} />
                          <span>Searched</span>
                        </div>
                        <div className="flex flex-wrap gap-1.5">
                          {safeQueries.map((query, idx) => (
                            <span
                              key={idx}
                              className="inline-flex items-center px-2.5 py-1 rounded-lg bg-[#EDE6DA]/80 dark:bg-[#1E1A16]/80 border border-[#1F1B18]/[0.06] dark:border-[#F4EEE6]/[0.08] text-[11px] font-medium text-[#5A5148] dark:text-[#C5B9AB]"
                            >
                              {query}
                            </span>
                          ))}
                        </div>
                      </div>
                    )}
                    {safeSources.length > 0 && (
                      <div>
                        <div className="text-[11px] font-medium text-[#6B6259] dark:text-[#A89C8E] mb-2 flex items-center gap-1.5">
                          <Globe size={12} />
                          <span>Sources</span>
                        </div>
                        <div className="flex flex-wrap gap-2">
                          {safeSources.map((url, idx) => (
                            <a
                              key={idx}
                              href={url.uri}
                              target="_blank"
                              rel="noopener noreferrer"
                              className="inline-flex items-center px-3 py-1.5 rounded-xl clay-btn-soft text-xs font-medium text-[#2C6769] dark:text-[#63BEB9] max-w-full"
                              title={url.title}
                            >
                              <span className="truncate max-w-[220px]">{url.title || url.uri}</span>
                            </a>
                          ))}
                        </div>
                      </div>
                    )}
                  </div>
                )}

                {(() => {
                  const actionableLogs = (msg.automationLogs || []).filter(
                    (log) =>
                      log.status === 'pending_confirm' || Boolean(log.launchAction?.requiresTap)
                  );
                  if (actionableLogs.length === 0) return null;
                  return (
                    <div className="mt-3.5 pt-3 border-t border-[#1F1B18]/[0.08] dark:border-[#F4EEE6]/[0.1] space-y-2">
                      {actionableLogs.map((log) => {
                        const tierLabel =
                          log.tier === 'pc_bridge'
                            ? 'PC Bridge'
                            : log.tier === 'android'
                              ? 'Android OS'
                              : 'Web Action';
                        const statusLabel =
                          log.status === 'pending_confirm'
                            ? 'Confirmation Required'
                            : 'Action Needed';

                      const actionType = log.launchAction?.actionType;
                      const isInAppAction =
                        actionType === 'open_settings' || actionType === 'open_contacts';
                      const isNativeUriAction =
                        Boolean(log.launchAction) &&
                        !isInAppAction &&
                        log.status === 'success' &&
                        (isSafeNativeLaunchUri(log.launchAction?.uri) ||
                          (actionType === 'web_url' && isSafeWebLaunchUrl(log.launchAction?.uri)));
                      const isWebTabAction = actionType === 'web_url' && isSafeWebLaunchUrl(log.launchAction?.uri);

                      return (
                        <div
                          key={log.id}
                          className="rounded-2xl clay-surface-soft px-3.5 py-2.5 space-y-2"
                        >
                          <div className="flex items-start justify-between gap-2">
                            <div className="min-w-0">
                              <p className="text-[11px] text-[#6B6259] dark:text-[#A89C8E] font-medium">
                                <span>{tierLabel}</span>
                                <span aria-hidden="true"> · </span>
                                <span className="font-mono">{log.action}</span>
                                <span aria-hidden="true"> · </span>
                                <span
                                  className={
                                    log.status === 'success'
                                      ? 'text-[#2C6E63] dark:text-[#63BEB9] font-semibold'
                                      : log.status === 'error'
                                        ? 'text-[#B93232] dark:text-[#F27D76] font-semibold'
                                        : log.status === 'pending_confirm'
                                          ? 'text-[#B94B2A] dark:text-[#F07A5B] font-semibold'
                                          : 'text-[#6B6259] dark:text-[#A89C8E]'
                                  }
                                >
                                  {statusLabel}
                                </span>
                              </p>
                              <p className="text-xs text-[#1F1B18] dark:text-[#F4EEE6] mt-0.5 leading-relaxed">
                                {log.summary}
                              </p>
                            </div>
                            <div className="shrink-0 mt-0.5">
                              {log.status === 'success' ? (
                                <CheckCircle2 size={15} className="text-[#2C6E63] dark:text-[#63BEB9]" />
                              ) : log.status === 'running' ? (
                                <Loader2 size={15} className="text-[#2C6769] dark:text-[#63BEB9] animate-spin" />
                              ) : log.status === 'pending_confirm' ? (
                                <ShieldAlert size={15} className="text-[#C94B30] dark:text-[#F07A5B]" />
                              ) : (
                                <XCircle size={15} className="text-[#B93232] dark:text-[#F27D76]" />
                              )}
                            </div>
                          </div>

                          {log.launchAction &&
                            isInAppAction &&
                            (actionType !== 'open_contacts' || Boolean(onOpenContacts)) && (
                            <div className="pt-1">
                              <button
                                type="button"
                                onClick={() => {
                                  haptics.medium();
                                  if (actionType === 'open_settings') onOpenSettings();
                                  else if (actionType === 'open_contacts') onOpenContacts?.();
                                }}
                                className={`inline-flex items-center justify-center gap-1.5 min-h-[38px] px-3.5 rounded-xl text-xs font-semibold transition-transform active:scale-[0.98] ${
                                  log.launchAction.requiresTap
                                    ? 'clay-btn-teal'
                                    : 'clay-btn-soft text-[#1F1B18] dark:text-[#F4EEE6]'
                                }`}
                              >
                                {actionType === 'open_settings' ? (
                                  <Settings size={13} className="shrink-0" />
                                ) : (
                                  <Users size={13} className="shrink-0" />
                                )}
                                <span>{log.launchAction.label}</span>
                              </button>
                            </div>
                          )}

                          {log.launchAction && isNativeUriAction && (
                            <div className="pt-1">
                              <a
                                href={log.launchAction.uri}
                                {...(isWebTabAction ? { target: '_blank', rel: 'noopener noreferrer' } : {})}
                                onClick={() => haptics.medium()}
                                className={`inline-flex items-center justify-center gap-1.5 min-h-[38px] px-3.5 rounded-xl text-xs font-semibold transition-transform active:scale-[0.98] ${
                                  log.launchAction.requiresTap
                                    ? 'clay-btn-teal'
                                    : 'clay-btn-soft text-[#1F1B18] dark:text-[#F4EEE6]'
                                }`}
                              >
                                <ExternalLink size={13} className="shrink-0" />
                                <span>{log.launchAction.label}</span>
                              </a>
                            </div>
                          )}

                          {log.status === 'pending_confirm' &&
                            onConfirmAutomation &&
                            onCancelAutomation && (
                              <div className="flex items-center gap-2 pt-0.5">
                                <button
                                  type="button"
                                  onClick={() => {
                                    haptics.medium();
                                    onConfirmAutomation(msg.id, log);
                                  }}
                                  className="min-h-[38px] px-3.5 rounded-xl clay-btn-primary text-xs font-semibold"
                                >
                                  Confirm &amp; Run
                                </button>
                                <button
                                  type="button"
                                  onClick={() => {
                                    haptics.light();
                                    onCancelAutomation(msg.id, log.id);
                                  }}
                                  className="min-h-[38px] px-3.5 rounded-xl clay-btn-soft text-xs font-semibold text-[#5A5148] dark:text-[#C9BEB0]"
                                >
                                  Cancel
                                </button>
                              </div>
                            )}
                        </div>
                      );
                    })}
                  </div>
                  );
                })()}
              </div>

              {!isActivePending && !msg.isRateLimited && (
                <div className="flex items-center gap-1 pl-1">
                  {!msg.isError && msg.text.trim() && canSpeak && onToggleSpeak && (
                    <button
                      type="button"
                      onClick={() => {
                        haptics.light();
                        onToggleSpeak(msg);
                      }}
                      aria-label={isSpeakingThis ? 'Stop reading reply' : 'Listen to reply'}
                      className={`min-h-[30px] px-2.5 rounded-xl text-[11px] font-medium flex items-center gap-1 transition-colors ${
                        isSpeakingThis
                          ? 'bg-[#2C6769]/12 dark:bg-[#63BEB9]/18 text-[#2C6769] dark:text-[#63BEB9] font-semibold'
                          : 'text-[#73685E] hover:text-[#2C6769] hover:bg-[#2C6769]/[0.07] dark:text-[#A5988A] dark:hover:text-[#63BEB9] dark:hover:bg-[#63BEB9]/[0.12]'
                      }`}
                    >
                      {isSpeakingThis ? (
                        <>
                          <Square size={10} fill="currentColor" />
                          <span>Stop</span>
                        </>
                      ) : (
                        <>
                          <Volume2 size={12} />
                          <span>Listen</span>
                        </>
                      )}
                    </button>
                  )}
                  <button
                    type="button"
                    disabled={isProcessing}
                    onClick={() => {
                      haptics.light();
                      onRetryAi(msg.id);
                    }}
                    aria-label="Retry response"
                    className="min-h-[30px] px-2.5 rounded-xl text-[11px] font-medium text-[#73685E] hover:text-[#C94B30] hover:bg-[#C94B30]/[0.07] dark:text-[#A5988A] dark:hover:text-[#F07A5B] dark:hover:bg-[#F07A5B]/[0.12] flex items-center gap-1 transition-colors disabled:opacity-40"
                  >
                    <RotateCcw size={11} />
                    <span>Retry</span>
                  </button>
                  {!msg.isError && msg.text.trim() && (
                    <button
                      type="button"
                      onClick={handleCopyReply}
                      aria-label="Copy response"
                      className="min-h-[30px] px-2.5 rounded-xl text-[11px] font-medium text-[#73685E] hover:text-[#1F1B18] hover:bg-[#1F1B18]/[0.05] dark:text-[#A5988A] dark:hover:text-[#F4EEE6] dark:hover:bg-[#F4EEE6]/[0.07] flex items-center gap-1 transition-colors"
                    >
                      {copied ? <Check size={11} className="text-[#2C6E63] dark:text-[#63BEB9]" /> : <Copy size={11} />}
                      <span>{copied ? 'Copied' : 'Copy'}</span>
                    </button>
                  )}
                </div>
              )}
            </div>
          </div>
        )}
      </div>
    );
  }
);
ChatMessageItem.displayName = 'ChatMessageItem';

interface ChatComposerProps {
  attachments: ChatMediaAttachment[];
  attachmentNotice: AttachmentNotice | null;
  isPreparingMedia: boolean;
  isListening: boolean;
  liveTranscript?: string;
  isProcessing: boolean;
  isOnline: boolean;
  onSend: (text: string) => void;
  onStopGeneration: () => void;
  onToggleListening: () => void;
  onSelectMediaFiles: (files: FileList | File[]) => void;
  onRemoveAttachment: (attachmentId: string) => void;
  onDismissAttachmentNotice: () => void;
  onOpenSettings: () => void;
  reserveBottomDockSpace?: boolean;
}

/**
 * Isolated Composer owns the typing draft state so every keystroke
 * NEVER re-renders App.tsx, VoiceHub, GlassCottonDock, or the Chat message feed!
 */
const ChatComposer: React.FC<ChatComposerProps> = React.memo(
  ({
    attachments,
    attachmentNotice,
    isPreparingMedia,
    isListening,
    liveTranscript = '',
    isProcessing,
    isOnline,
    onSend,
    onStopGeneration,
    onToggleListening,
    onSelectMediaFiles,
    onRemoveAttachment,
    onDismissAttachmentNotice,
    onOpenSettings,
    reserveBottomDockSpace = false,
  }) => {
    const [draft, setDraft] = useState('');
    const [isCameraCaptureOpen, setIsCameraCaptureOpen] = useState(false);
    const textareaRef = useRef<HTMLTextAreaElement>(null);
    const fileInputRef = useRef<HTMLInputElement>(null);

    const hasSendablePayload = Boolean(draft.trim() || attachments.length > 0);

    const handleSubmit = () => {
      if (!hasSendablePayload || isPreparingMedia || isProcessing) return;
      const toSend = draft;
      setDraft('');
      if (textareaRef.current) {
        textareaRef.current.style.height = 'auto';
      }
      onSend(toSend);
    };

    const handleFileInputChange = (e: React.ChangeEvent<HTMLInputElement>) => {
      const files = e.target.files;
      if (files && files.length > 0) {
        onSelectMediaFiles(files);
      }
      e.target.value = '';
    };

    return (
      <div
        className={`shrink-0 px-3 sm:px-6 pt-2.5 border-t border-[#1F1B18]/[0.07] dark:border-[#F4EEE6]/[0.09] bg-[#F6F2EA] dark:bg-[#191512] space-y-2.5 ${
          reserveBottomDockSpace
            ? 'pb-[calc(88px+env(safe-area-inset-bottom,0px))]'
            : 'pb-3'
        }`}
      >
        <AnimatePresence>
          {attachmentNotice && (
            <motion.div
              initial={{ opacity: 0, y: 6 }}
              animate={{ opacity: 1, y: 0 }}
              exit={{ opacity: 0, y: 4 }}
              transition={{ duration: 0.16, ease: EASE_OUT_EXPO }}
              className="rounded-2xl bg-[#FCF5EC] dark:bg-[#2E2318] border border-[#E7CCA8] dark:border-[#5C442B] px-3.5 py-2.5 flex items-start gap-2.5 text-xs text-[#5D3C1D] dark:text-[#F4DFC4]"
            >
              <AlertCircle size={15} className="text-[#C94B30] dark:text-[#F07A5B] shrink-0 mt-0.5" />
              <div className="min-w-0 flex-1 space-y-1.5">
                <p className="leading-relaxed">{attachmentNotice.message}</p>
                {attachmentNotice.showSettingsCta && (
                  <button
                    type="button"
                    onClick={() => {
                      haptics.light();
                      onOpenSettings();
                    }}
                    className="min-h-[30px] px-2.5 rounded-xl clay-btn-soft text-[11px] font-semibold text-[#1F1B18] dark:text-[#F4EEE6] inline-flex items-center gap-1.5"
                  >
                    <Settings size={12} />
                    <span>Open Settings</span>
                  </button>
                )}
              </div>
              <button
                type="button"
                onClick={() => {
                  haptics.light();
                  onDismissAttachmentNotice();
                }}
                aria-label="Dismiss notice"
                className="p-1 rounded-lg text-[#7A634C] hover:text-[#1F1B18] dark:text-[#D1C0AE] dark:hover:text-[#F4EEE6]"
              >
                <X size={14} />
              </button>
            </motion.div>
          )}
        </AnimatePresence>

        {(attachments.length > 0 || isPreparingMedia) && (
          <div className="flex items-center gap-2.5 overflow-x-auto pt-1.5 pb-0.5 custom-scrollbar">
            {attachments.map((att) => (
              <div key={att.id} className="relative shrink-0">
                {att.kind === 'image' ? (
                  <div className="w-16 h-16 rounded-2xl clay-card p-1 overflow-hidden">
                    <img
                      src={att.previewUrl}
                      alt={att.name}
                      className="w-full h-full object-cover rounded-xl"
                    />
                  </div>
                ) : (
                  <div className="w-24 h-16 rounded-2xl clay-card p-1 overflow-hidden relative bg-[#1C1917]">
                    <video
                      src={att.previewUrl}
                      muted
                      playsInline
                      preload="metadata"
                      className="w-full h-full object-cover rounded-xl"
                    />
                    <div className="absolute inset-x-1.5 bottom-1.5 px-1.5 py-0.5 rounded-md bg-black/65 text-[9px] font-mono text-white flex items-center justify-between gap-1">
                      <Film size={9} className="shrink-0" />
                      <span className="truncate">{formatFileSize(att.sizeBytes)}</span>
                    </div>
                  </div>
                )}
                <button
                  type="button"
                  onClick={() => {
                    haptics.light();
                    onRemoveAttachment(att.id);
                  }}
                  aria-label={`Remove ${att.name}`}
                  className="absolute -top-1.5 -right-1.5 w-6 h-6 rounded-full clay-btn-soft text-[#1F1B18] dark:text-[#F4EEE6] flex items-center justify-center shadow-sm"
                >
                  <X size={12} />
                </button>
              </div>
            ))}
            {isPreparingMedia && (
              <div className="px-3 py-2 rounded-2xl clay-surface-soft text-xs font-medium text-[#5E544B] dark:text-[#D4C9BC] flex items-center gap-1.5 shrink-0">
                <Loader2 size={13} className="animate-spin text-[#C94B30] dark:text-[#F07A5B]" />
                <span>Preparing media...</span>
              </div>
            )}
          </div>
        )}

        <input
          ref={fileInputRef}
          type="file"
          accept="image/*,video/*"
          multiple
          onChange={handleFileInputChange}
          className="hidden"
          aria-hidden="true"
        />

        <div className="flex items-end gap-1.5 sm:gap-2 rounded-3xl clay-inset px-2 pt-1.5 pb-2">
          <button
            type="button"
            onClick={() => {
              haptics.light();
              fileInputRef.current?.click();
            }}
            disabled={isPreparingMedia}
            aria-label="Attach photo or video"
            title="Attach photo or video"
            className="min-h-[44px] min-w-[44px] rounded-2xl clay-btn-soft flex items-center justify-center text-[#5A5148] hover:text-[#C94B30] dark:text-[#C9BEB0] dark:hover:text-[#F07A5B] shrink-0 disabled:opacity-50"
          >
            <Paperclip size={18} />
          </button>

          <button
            type="button"
            onClick={() => {
              haptics.medium();
              setIsCameraCaptureOpen(true);
            }}
            disabled={isPreparingMedia}
            aria-label="Take photo or record video"
            className="min-h-[44px] min-w-[44px] rounded-2xl clay-btn-soft flex items-center justify-center text-[#5A5148] hover:text-[#C94B30] dark:text-[#C9BEB0] dark:hover:text-[#F07A5B] shrink-0 disabled:opacity-50"
            title="Capture photo or video"
          >
            <Camera size={19} />
          </button>

          <ChatCameraCaptureModal
            isOpen={isCameraCaptureOpen}
            onClose={() => setIsCameraCaptureOpen(false)}
            onAttachFile={(file) => onSelectMediaFiles([file])}
            onPickFromGallery={() => {
              window.setTimeout(() => fileInputRef.current?.click(), 120);
            }}
          />

          <textarea
            ref={textareaRef}
            value={isListening && liveTranscript ? liveTranscript : draft}
            onChange={(e) => {
              setDraft(e.target.value);
              e.target.style.height = 'auto';
              e.target.style.height = `${Math.min(e.target.scrollHeight, 112)}px`;
            }}
            onKeyDown={(e) => {
              if (e.key === 'Enter' && !e.shiftKey && !e.nativeEvent.isComposing) {
                e.preventDefault();
                handleSubmit();
              }
            }}
            placeholder={
              !isOnline
                ? 'JARVIS is offline'
                : isListening
                  ? 'Listening to your voice...'
                  : 'At Your Service Sir'
            }
            enterKeyHint="send"
            autoCorrect="on"
            autoCapitalize="sentences"
            className="flex-1 bg-transparent border-none outline-none text-[#1F1B18] dark:text-[#F4EEE6] caret-[#16A34A] dark:caret-[#22C55E] placeholder-[#8A8075] dark:placeholder-[#8E8275] font-sans text-[16px] px-2 py-2.5 resize-none min-h-[44px] max-h-[112px] overflow-y-auto leading-snug custom-scrollbar"
            rows={1}
            disabled={isListening}
          />

          {isProcessing ? (
            <button
              type="button"
              onClick={() => {
                haptics.light();
                onStopGeneration();
              }}
              aria-label="Stop generating"
              className="min-h-[44px] min-w-[44px] rounded-2xl clay-btn-soft text-[#1F1B18] dark:text-[#F4EEE6] flex items-center justify-center shrink-0 active:scale-95 transition-transform"
            >
              <Square size={15} fill="currentColor" />
            </button>
          ) : hasSendablePayload ? (
            <button
              type="button"
              onClick={handleSubmit}
              disabled={isPreparingMedia}
              aria-label="Send message"
              className="min-h-[44px] min-w-[44px] rounded-2xl clay-btn-primary flex items-center justify-center shrink-0 disabled:opacity-50 active:scale-95 transition-transform"
            >
              <Send size={18} />
            </button>
          ) : (
            <button
              type="button"
              onClick={onToggleListening}
              aria-label={isListening ? 'Stop voice input' : 'Voice dictation'}
              className={`min-h-[44px] min-w-[44px] rounded-2xl flex items-center justify-center shrink-0 active:scale-95 transition-transform ${
                isListening ? 'clay-btn-danger' : 'clay-btn-soft text-[#1F1B18] dark:text-[#F4EEE6]'
              }`}
            >
              <Mic size={19} />
            </button>
          )}
        </div>
      </div>
    );
  }
);
ChatComposer.displayName = 'ChatComposer';

export const ChatWorkspace: React.FC<ChatWorkspaceProps> = React.memo(
  ({
    messages,
    attachments,
    attachmentNotice,
    isPreparingMedia,
    isListening,
    liveTranscript = '',
    isProcessing,
    isSpeakingTts = false,
    speakingMessageId = null,
    activeToolLabel,
    isOnline,
    onSend,
    onStopGeneration,
    onToggleListening,
    onToggleSpeakMessage,
    onClearChat,
    onSelectMediaFiles,
    onRemoveAttachment,
    onDismissAttachmentNotice,
    onOpenSettings,
    onOpenContacts,
    onEditUserMessage,
    onRetryAiMessage,
    onConfirmAutomation,
    onCancelAutomation,
    isMobileLayout = false,
    isMobileKeyboardOpen = false,
    activeSessionTitle = null,
    activeSessionPinned = false,
    onOpenHistory,
    onNewChat,
  }) => {
    const scrollContainerRef = useRef<HTMLDivElement>(null);
    const endRef = useRef<HTMLDivElement>(null);
    const shouldAutoScrollRef = useRef(true);
    const scrollRafRef = useRef<number | null>(null);

    const [showScrollBottom, setShowScrollBottom] = useState(false);
    const [editingMessageId, setEditingMessageId] = useState<string | null>(null);

    const handleScroll = useCallback(() => {
      const el = scrollContainerRef.current;
      if (!el) return;
      const distanceFromBottom = el.scrollHeight - el.scrollTop - el.clientHeight;
      const isNearBottom = distanceFromBottom < 96;
      shouldAutoScrollRef.current = isNearBottom;
      setShowScrollBottom((prev) => {
        const next = !isNearBottom && messages.length > 2;
        return prev === next ? prev : next;
      });
    }, [messages.length]);

    useEffect(() => {
      if (!shouldAutoScrollRef.current) return;
      if (scrollRafRef.current !== null) {
        cancelAnimationFrame(scrollRafRef.current);
      }
      scrollRafRef.current = requestAnimationFrame(() => {
        scrollRafRef.current = null;
        const el = scrollContainerRef.current;
        if (el) {
          el.scrollTop = el.scrollHeight;
        }
      });
      return () => {
        if (scrollRafRef.current !== null) {
          cancelAnimationFrame(scrollRafRef.current);
          scrollRafRef.current = null;
        }
      };
    }, [messages, isProcessing]);

    const scrollToBottom = useCallback(() => {
      haptics.light();
      shouldAutoScrollRef.current = true;
      setShowScrollBottom(false);
      endRef.current?.scrollIntoView({ behavior: 'smooth' });
    }, []);

    const handleComposerSend = useCallback(
      (text: string) => {
        shouldAutoScrollRef.current = true;
        setEditingMessageId(null);
        onSend(text);
      },
      [onSend]
    );

    const handleStartEdit = useCallback((msg: Message) => {
      haptics.light();
      setEditingMessageId(msg.id);
    }, []);

    const handleCancelEdit = useCallback(() => {
      haptics.light();
      setEditingMessageId(null);
    }, []);

    const handleCommitEdit = useCallback(
      (msg: Message, draftText: string) => {
        const trimmed = draftText.trim();
        const hasMedia = Boolean((msg.attachments && msg.attachments.length > 0) || msg.imagePreview);
        if (!trimmed && !hasMedia) return;
        haptics.medium();
        setEditingMessageId(null);
        shouldAutoScrollRef.current = true;
        onEditUserMessage(msg.id, trimmed || msg.text);
      },
      [onEditUserMessage]
    );

    const handleRetryAi = useCallback(
      (aiId: string) => {
        setEditingMessageId(null);
        onRetryAiMessage(aiId);
      },
      [onRetryAiMessage]
    );

    return (
      <div className="h-full w-full flex flex-col min-h-0 relative">
        {/* Minimal Subheader — solid satin cotton (zero scroll blur jank) */}
        <div className="shrink-0 px-3 sm:px-6 min-h-[46px] py-1.5 border-b border-[#1F1B18]/[0.07] dark:border-[#F4EEE6]/[0.09] flex items-center justify-between gap-2 bg-[#F6F2EA] dark:bg-[#191512]">
          <div className="min-w-0 flex items-center gap-2 flex-1">
            {onOpenHistory ? (
              <button
                type="button"
                onClick={() => {
                  haptics.light();
                  onOpenHistory();
                }}
                aria-label="Open chat history"
                title="Switch or search chats"
                className="min-h-[34px] max-w-[min(62vw,300px)] px-2.5 rounded-xl clay-btn-soft flex items-center gap-2 text-left"
              >
                <span className="relative flex h-2 w-2 shrink-0" title={isOnline ? 'Online' : 'Offline'}>
                  {isOnline && (
                    <span className="animate-ping absolute inline-flex h-full w-full rounded-full bg-[#2C6E63]/60 dark:bg-[#63BEB9]/55 opacity-75" />
                  )}
                  <span
                    className={`relative inline-flex rounded-full h-2 w-2 ${
                      isOnline
                        ? 'bg-[#2C6E63] dark:bg-[#63BEB9]'
                        : 'bg-[#C94B30] dark:bg-[#F07A5B]'
                    }`}
                  />
                </span>
                {activeSessionPinned && (
                  <Pin size={11} className="text-[#2C6769] dark:text-[#63BEB9] shrink-0" />
                )}
                <span className="text-xs font-semibold text-[#1F1B18] dark:text-[#F4EEE6] truncate">
                  {activeSessionTitle || 'New chat'}
                </span>
                <History size={12} className="text-[#7A7066] dark:text-[#9A8E80] shrink-0" />
              </button>
            ) : (
              <div
                role="status"
                aria-live="polite"
                className="text-xs flex items-center gap-2"
              >
                <span className="relative flex h-2.5 w-2.5 shrink-0">
                  {isOnline && (
                    <span className="animate-ping absolute inline-flex h-full w-full rounded-full bg-[#2C6E63]/60 dark:bg-[#63BEB9]/55 opacity-75" />
                  )}
                  <span
                    className={`relative inline-flex rounded-full h-2.5 w-2.5 transition-colors duration-200 ${
                      isOnline
                        ? 'bg-[#2C6E63] dark:bg-[#63BEB9]'
                        : 'bg-[#C94B30] dark:bg-[#F07A5B]'
                    }`}
                  />
                </span>
                <span
                  className={`font-semibold transition-colors duration-200 ${
                    isOnline
                      ? 'text-[#1F1B18] dark:text-[#F4EEE6]'
                      : 'text-[#B93232] dark:text-[#F27D76]'
                  }`}
                >
                  {isOnline ? 'JARVIS is online' : 'JARVIS is offline'}
                </span>
              </div>
            )}
            {!isOnline && onOpenHistory && (
              <span className="text-[11px] font-semibold text-[#B93232] dark:text-[#F27D76] shrink-0 hidden sm:inline">
                Offline
              </span>
            )}
          </div>

          <div className="flex items-center gap-1.5 shrink-0">
            {onNewChat && (
              <button
                type="button"
                onClick={() => {
                  haptics.light();
                  setEditingMessageId(null);
                  onNewChat();
                }}
                aria-label="Start a new chat"
                title="Start a new chat"
                className="min-h-[34px] px-2.5 rounded-xl clay-btn-soft text-xs font-semibold text-[#2C6769] dark:text-[#63BEB9] flex items-center gap-1"
              >
                <Plus size={14} strokeWidth={2.3} />
                <span>New</span>
              </button>
            )}
            {messages.length > 0 && (
              <button
                type="button"
                onClick={() => {
                  haptics.light();
                  setEditingMessageId(null);
                  onClearChat();
                }}
                aria-label="Delete current chat"
                title="Delete current chat"
                className="min-h-[34px] px-2.5 rounded-xl text-xs font-medium text-[#6B6259] hover:text-[#B93232] hover:bg-[#C93B3B]/10 dark:text-[#A89C8E] dark:hover:text-[#F27D76] dark:hover:bg-[#F27D76]/14 flex items-center gap-1.5 transition"
              >
                <Trash2 size={14} />
                <span className="hidden sm:inline">Clear</span>
              </button>
            )}
          </div>
        </div>

        {/* Message Feed */}
        <div
          ref={scrollContainerRef}
          onScroll={handleScroll}
          className={`flex-1 min-h-0 overflow-y-auto px-3 sm:px-6 custom-scrollbar ${
            messages.length === 0 && !isProcessing ? 'py-0' : 'py-5 space-y-5'
          }`}
        >
          {messages.length === 0 && !isProcessing ? (
            <div className="min-h-full flex flex-col items-center justify-start pt-[clamp(28px,10svh,96px)] sm:pt-4 sm:justify-center text-center px-6 pb-4">
              <div className="w-14 h-14 rounded-2xl clay-card flex items-center justify-center mb-4 text-[#C94B30] dark:text-[#F07A5B]">
                <MessageSquare size={22} />
              </div>
              <h2 className="font-display text-xl font-semibold text-[#1F1B18] dark:text-[#F4EEE6]">
                Start a conversation
              </h2>
              <p className="text-xs text-[#6B6259] dark:text-[#A89C8E] max-w-xs mt-1.5 leading-relaxed">
                Ask anything in Hindi, Bengali, or English, attach photos or videos, or swipe right to use Voice Hub.
              </p>
            </div>
          ) : (
            messages.map((msg, msgIdx) => (
              <ChatMessageItem
                key={msg.id}
                msg={msg}
                isActivePending={
                  msg.role === 'ai' && !msg.text && isProcessing && msgIdx === messages.length - 1
                }
                isEditing={msg.role === 'user' && editingMessageId === msg.id}
                isProcessing={isProcessing}
                isSpeakingThis={Boolean(isSpeakingTts && speakingMessageId === msg.id)}
                canSpeak={Boolean(onToggleSpeakMessage)}
                onStartEdit={handleStartEdit}
                onCancelEdit={handleCancelEdit}
                onCommitEdit={handleCommitEdit}
                onRetryAi={handleRetryAi}
                onToggleSpeak={onToggleSpeakMessage}
                onConfirmAutomation={onConfirmAutomation}
                onCancelAutomation={onCancelAutomation}
                onOpenSettings={onOpenSettings}
                onOpenContacts={onOpenContacts}
              />
            ))
          )}

          {isProcessing && activeToolLabel && (
            <div className="flex items-center gap-2.5 pl-11 text-xs font-medium text-[#2C6769] dark:text-[#63BEB9]">
              <Loader2 size={13} className="animate-spin shrink-0" />
              <span>{activeToolLabel}</span>
            </div>
          )}
          <div ref={endRef} />
        </div>

        {/* Scroll-to-Bottom Button */}
        <AnimatePresence>
          {showScrollBottom && (
            <motion.button
              type="button"
              initial={{ opacity: 0, y: 10, scale: 0.9 }}
              animate={{ opacity: 1, y: 0, scale: 1 }}
              exit={{ opacity: 0, y: 10, scale: 0.9 }}
              whileTap={{ scale: 0.92 }}
              transition={SPRING_SNAPPY}
              onClick={scrollToBottom}
              aria-label="Scroll to latest message"
              className={`absolute right-4 sm:right-6 z-20 min-h-[40px] min-w-[40px] rounded-full clay-btn-soft flex items-center justify-center text-[#1F1B18] dark:text-[#F4EEE6] ${
                isMobileLayout && !isMobileKeyboardOpen ? 'bottom-44' : 'bottom-24'
              }`}
            >
              <ArrowDown size={17} />
            </motion.button>
          )}
        </AnimatePresence>

        {/* Isolated Composer */}
        <ChatComposer
          attachments={attachments}
          attachmentNotice={attachmentNotice}
          isPreparingMedia={isPreparingMedia}
          isListening={isListening}
          liveTranscript={liveTranscript}
          isProcessing={isProcessing}
          isOnline={isOnline}
          onSend={handleComposerSend}
          onStopGeneration={onStopGeneration}
          onToggleListening={onToggleListening}
          onSelectMediaFiles={onSelectMediaFiles}
          onRemoveAttachment={onRemoveAttachment}
          onDismissAttachmentNotice={onDismissAttachmentNotice}
          onOpenSettings={onOpenSettings}
          reserveBottomDockSpace={isMobileLayout && !isMobileKeyboardOpen}
        />
      </div>
    );
  }
);

ChatWorkspace.displayName = 'ChatWorkspace';
