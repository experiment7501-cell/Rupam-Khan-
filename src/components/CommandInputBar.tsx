import React, { useRef, useState } from 'react';
import {
  Mic,
  MicOff,
  Send,
  Paperclip,
  Square,
  Loader2,
  X,
  Film,
  Camera,
} from 'lucide-react';
import type { ChatMediaAttachment } from '../types';
import { haptics } from '../lib/haptics';
import { MAX_ATTACHMENTS_PER_MESSAGE } from '../lib/mediaAttachments';

export interface CommandInputBarProps {
  inputRef?: React.RefObject<HTMLTextAreaElement | null>;
  isListening: boolean;
  isProcessing: boolean;
  isPreparingMedia?: boolean;
  liveTranscript?: string;
  attachments?: ChatMediaAttachment[];
  onSend: (text: string) => void;
  onToggleListening: () => void;
  onStopGeneration?: () => void;
  onSelectMediaFiles?: (files: FileList | File[]) => void;
  onRemoveAttachment?: (id: string) => void;
}

export const CommandInputBar: React.FC<CommandInputBarProps> = React.memo(
  ({
    inputRef,
    isListening,
    isProcessing,
    isPreparingMedia = false,
    liveTranscript = '',
    attachments = [],
    onSend,
    onToggleListening,
    onStopGeneration,
    onSelectMediaFiles,
    onRemoveAttachment,
  }) => {
    const [draft, setDraft] = useState('');
    const internalRef = useRef<HTMLTextAreaElement | null>(null);
    const fileInputRef = useRef<HTMLInputElement | null>(null);
    const resolvedRef = inputRef || internalRef;

    const effectiveValue = isListening && liveTranscript ? liveTranscript : draft;
    const canSend =
      !isProcessing &&
      !isPreparingMedia &&
      (Boolean(effectiveValue.trim()) || attachments.length > 0);

    const handleSubmit = () => {
      const textToSend = effectiveValue.trim();
      if (!textToSend && attachments.length === 0) return;
      haptics.light();
      setDraft('');
      if (resolvedRef.current) {
        resolvedRef.current.style.height = 'auto';
      }
      onSend(textToSend);
    };

    const handleKeyDown = (e: React.KeyboardEvent<HTMLTextAreaElement>) => {
      if (e.key === 'Enter' && !e.shiftKey) {
        e.preventDefault();
        if (canSend) {
          handleSubmit();
        }
      }
    };

    return (
      <div className="w-full max-w-3xl mx-auto">
        <div className="rounded-2xl clay-card border border-[#1F1B18]/[0.08] dark:border-white/[0.09] px-3.5 py-2.5 shadow-lg transition-shadow focus-within:ring-2 focus-within:ring-[#E85D2A]/45">
          {/* Attachment Previews */}
          {attachments.length > 0 && (
            <div className="flex flex-wrap items-center gap-2 pb-2.5 mb-2 border-b border-[#1F1B18]/[0.06] dark:border-white/[0.08]">
              {attachments.map((att) => (
                <div
                  key={att.id}
                  className="relative group flex items-center gap-2 rounded-xl clay-surface-soft px-2.5 py-1.5 text-xs text-[#1F1B18] dark:text-[#F4EEE6]"
                >
                  {att.kind === 'image' && att.previewUrl ? (
                    <img
                      src={att.previewUrl}
                      alt={att.name}
                      className="w-7 h-7 rounded-lg object-cover shrink-0"
                    />
                  ) : att.kind === 'video' ? (
                    <Film size={14} className="text-[#2C6769] dark:text-[#63BEB9] shrink-0" />
                  ) : (
                    <Camera size={14} className="text-[#C94B30] dark:text-[#F07A5B] shrink-0" />
                  )}
                  <span className="truncate max-w-[140px] font-medium">{att.name}</span>
                  {onRemoveAttachment && (
                    <button
                      type="button"
                      onClick={() => {
                        haptics.light();
                        onRemoveAttachment(att.id);
                      }}
                      aria-label={`Remove ${att.name}`}
                      className="w-5 h-5 rounded-full clay-btn-soft flex items-center justify-center text-[#6B6259] hover:text-[#1F1B18] dark:text-[#A89C8E] dark:hover:text-white"
                    >
                      <X size={11} />
                    </button>
                  )}
                </div>
              ))}
            </div>
          )}

          <div className="flex items-end gap-2.5">
            {onSelectMediaFiles && (
              <>
                <input
                  ref={fileInputRef}
                  type="file"
                  accept="image/*,video/*"
                  multiple
                  className="hidden"
                  onChange={(e) => {
                    if (e.target.files && e.target.files.length > 0) {
                      onSelectMediaFiles(e.target.files);
                      e.target.value = '';
                    }
                  }}
                />
                <button
                  type="button"
                  disabled={
                    isProcessing ||
                    isPreparingMedia ||
                    attachments.length >= MAX_ATTACHMENTS_PER_MESSAGE
                  }
                  onClick={() => {
                    haptics.light();
                    fileInputRef.current?.click();
                  }}
                  title="Attach photo or video"
                  aria-label="Attach photo or video"
                  className="min-h-[40px] min-w-[40px] rounded-xl clay-btn-soft flex items-center justify-center text-[#5A5148] hover:text-[#1F1B18] dark:text-[#C9BEB0] dark:hover:text-[#F4EEE6] disabled:opacity-40 shrink-0"
                >
                  {isPreparingMedia ? (
                    <Loader2 size={16} className="animate-spin text-[#E85D2A]" />
                  ) : (
                    <Paperclip size={16} />
                  )}
                </button>
              </>
            )}

            <div className="flex-1 min-w-0 flex items-center gap-2">
              <textarea
                ref={resolvedRef}
                rows={1}
                value={effectiveValue}
                onChange={(e) => {
                  setDraft(e.target.value);
                  e.target.style.height = 'auto';
                  e.target.style.height = `${Math.min(e.target.scrollHeight, 130)}px`;
                }}
                onKeyDown={handleKeyDown}
                placeholder={
                  isListening
                    ? 'Listening to your voice command...'
                    : 'Command JARVIS, ask anything, or automate your PC & Android...'
                }
                aria-label="Command or message JARVIS"
                enterKeyHint="send"
                className="w-full py-2 px-1 bg-transparent text-sm sm:text-[15px] text-[#1F1B18] dark:text-[#F4EEE6] caret-[#16A34A] dark:caret-[#22C55E] placeholder-[#7D7369] dark:placeholder-[#8E8275] outline-none resize-none max-h-[130px] leading-relaxed custom-scrollbar"
              />
              <span className="hidden lg:inline-flex items-center gap-1 px-2 py-0.5 rounded-md bg-[#1F1B18]/[0.05] dark:bg-white/[0.06] border border-[#1F1B18]/[0.07] dark:border-white/[0.08] text-[10px] font-mono text-[#7A7066] dark:text-[#9A8E80] shrink-0 select-none">
                Ctrl K
              </span>
            </div>

            <button
              type="button"
              onClick={() => {
                haptics.light();
                onToggleListening();
              }}
              title={isListening ? 'Stop voice dictation' : 'Voice dictation'}
              aria-label={isListening ? 'Stop voice dictation' : 'Start voice dictation'}
              className={`min-h-[40px] min-w-[40px] rounded-xl flex items-center justify-center transition-colors shrink-0 ${
                isListening
                  ? 'clay-btn-danger text-white'
                  : 'clay-btn-soft text-[#5A5148] hover:text-[#1F1B18] dark:text-[#C9BEB0] dark:hover:text-[#F4EEE6]'
              }`}
            >
              {isListening ? <MicOff size={16} /> : <Mic size={16} />}
            </button>

            {isProcessing && onStopGeneration ? (
              <button
                type="button"
                onClick={() => {
                  haptics.medium();
                  onStopGeneration();
                }}
                title="Stop generating"
                aria-label="Stop generating"
                className="min-h-[40px] px-3.5 rounded-xl clay-btn-danger text-xs font-semibold text-white flex items-center gap-1.5 shrink-0"
              >
                <Square size={13} fill="currentColor" />
                <span>Stop</span>
              </button>
            ) : (
              <button
                type="button"
                disabled={!canSend}
                onClick={handleSubmit}
                title="Send command (Enter)"
                aria-label="Send command"
                className="min-h-[40px] px-3.5 rounded-xl clay-btn-primary text-xs font-semibold text-white flex items-center gap-1.5 disabled:opacity-40 transition-opacity shrink-0"
              >
                <Send size={14} />
                <span className="hidden sm:inline">Send</span>
              </button>
            )}
          </div>
        </div>
      </div>
    );
  }
);

CommandInputBar.displayName = 'CommandInputBar';
