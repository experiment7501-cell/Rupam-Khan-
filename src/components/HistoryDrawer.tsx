import React, { useCallback, useEffect, useMemo, useRef, useState } from 'react';
import { AnimatePresence, motion } from 'motion/react';
import {
  Camera,
  Check,
  Clock,
  MessageSquare,
  Mic,
  MoreVertical,
  Pencil,
  Phone,
  Pin,
  PinOff,
  Plus,
  RotateCcw,
  Search,
  ShieldCheck,
  Trash2,
  X,
} from 'lucide-react';
import type {
  ChatSessionMode,
  ChatSessionRecord,
  PendingSessionDelete,
} from '../types';
import type { ChatSessionSearchHit } from '../lib/chatHistoryVault';
import {
  formatRelativeSessionTime,
  groupSessionsByTimeBucket,
} from '../lib/sessionTitleGenerator';
import { haptics } from '../lib/haptics';
import { EASE_OUT_EXPO, SPRING_SNAPPY } from '../lib/motion';
import { JarvisMark } from './JarvisMark';

export type BulkClearMode = 'unpinned' | 'all';

interface HistoryDrawerProps {
  isOpen: boolean;
  onClose: () => void;
  sessions: ChatSessionRecord[];
  activeSessionId: string | null;
  searchQuery: string;
  onSearchQueryChange: (query: string) => void;
  searchHits: ChatSessionSearchHit[] | null;
  isSearching?: boolean;
  onNewChat: () => void;
  onSelectSession: (sessionId: string) => void;
  onTogglePin: (sessionId: string) => void;
  onRenameSession: (sessionId: string, newTitle: string) => void;
  onDeleteSession: (sessionId: string) => void;
  onRequestBulkClear: (mode: BulkClearMode) => void;
}

function getModeIcon(mode: ChatSessionMode) {
  switch (mode) {
    case 'voice':
      return <Mic size={13} strokeWidth={2.1} />;
    case 'live_call':
      return <Phone size={13} strokeWidth={2.1} />;
    case 'live_vision':
      return <Camera size={13} strokeWidth={2.1} />;
    default:
      return <MessageSquare size={13} strokeWidth={2.1} />;
  }
}

function getModeLabel(mode: ChatSessionMode): string {
  switch (mode) {
    case 'voice':
      return 'Voice';
    case 'live_call':
      return 'Live Call';
    case 'live_vision':
      return 'Live Camera';
    default:
      return 'Chat';
  }
}

export const HistoryDrawer: React.FC<HistoryDrawerProps> = React.memo(
  ({
    isOpen,
    onClose,
    sessions,
    activeSessionId,
    searchQuery,
    onSearchQueryChange,
    searchHits,
    isSearching = false,
    onNewChat,
    onSelectSession,
    onTogglePin,
    onRenameSession,
    onDeleteSession,
    onRequestBulkClear,
  }) => {
    const [openMenuSessionId, setOpenMenuSessionId] = useState<string | null>(null);
    const [renameTarget, setRenameTarget] = useState<ChatSessionRecord | null>(null);
    const [renameDraft, setRenameDraft] = useState('');
    const searchInputRef = useRef<HTMLInputElement | null>(null);
    const renameInputRef = useRef<HTMLInputElement | null>(null);
    const longPressTimerRef = useRef<number | null>(null);

    const clearLongPress = useCallback(() => {
      if (longPressTimerRef.current !== null) {
        window.clearTimeout(longPressTimerRef.current);
        longPressTimerRef.current = null;
      }
    }, []);

    // Close popovers and clear timers when drawer closes
    useEffect(() => {
      if (!isOpen) {
        setOpenMenuSessionId(null);
        setRenameTarget(null);
        clearLongPress();
      }
    }, [isOpen, clearLongPress]);

    // Escape key handling (rename modal first, then item menu, then drawer)
    useEffect(() => {
      if (!isOpen) return;
      const handleKeyDown = (e: KeyboardEvent) => {
        if (e.key !== 'Escape') return;
        e.preventDefault();
        if (renameTarget) {
          setRenameTarget(null);
        } else if (openMenuSessionId) {
          setOpenMenuSessionId(null);
        } else {
          onClose();
        }
      };
      window.addEventListener('keydown', handleKeyDown);
      return () => window.removeEventListener('keydown', handleKeyDown);
    }, [isOpen, renameTarget, openMenuSessionId, onClose]);

    // Focus rename input when modal opens
    useEffect(() => {
      if (renameTarget) {
        setRenameDraft(renameTarget.title);
        window.setTimeout(() => {
          renameInputRef.current?.focus();
          renameInputRef.current?.select();
        }, 40);
      }
    }, [renameTarget]);

    // Build snippet lookup when searching
    const snippetBySessionId = useMemo(() => {
      const map = new Map<string, string>();
      if (searchHits) {
        for (const hit of searchHits) {
          if (hit.matchedSnippet) {
            map.set(hit.session.id, hit.matchedSnippet);
          }
        }
      }
      return map;
    }, [searchHits]);

    const displayedSessions = useMemo(() => {
      if (searchQuery.trim() && searchHits !== null) {
        return searchHits.map((h) => h.session);
      }
      return sessions;
    }, [searchQuery, searchHits, sessions]);

    const groupedSessions = useMemo(
      () => groupSessionsByTimeBucket(displayedSessions),
      [displayedSessions]
    );

    const unpinnedCount = useMemo(
      () => sessions.filter((s) => !s.isPinned).length,
      [sessions]
    );

    const handleCommitRename = useCallback(() => {
      if (!renameTarget) return;
      const trimmed = renameDraft.trim();
      if (!trimmed) return;
      haptics.success();
      onRenameSession(renameTarget.id, trimmed);
      setRenameTarget(null);
    }, [renameTarget, renameDraft, onRenameSession]);

    return (
      <AnimatePresence>
        {isOpen && (
          <div
            className="fixed inset-0 z-[72] flex"
            role="dialog"
            aria-modal="true"
            aria-label="Chat History"
          >
            {/* Backdrop Scrim */}
            <motion.div
              key="history-drawer-backdrop"
              initial={{ opacity: 0 }}
              animate={{ opacity: 1 }}
              exit={{ opacity: 0 }}
              transition={{ duration: 0.2, ease: EASE_OUT_EXPO }}
              onClick={() => {
                haptics.light();
                setOpenMenuSessionId(null);
                onClose();
              }}
              className="fixed inset-0 water-backdrop"
              aria-hidden="true"
            />

            {/* Left Slide-Out Sculpted Clay Panel */}
            <motion.aside
              key="history-drawer-panel"
              initial={{ x: '-100%' }}
              animate={{ x: 0 }}
              exit={{ x: '-100%' }}
              transition={{ duration: 0.28, ease: EASE_OUT_EXPO }}
              onClick={() => {
                if (openMenuSessionId) setOpenMenuSessionId(null);
              }}
              className="relative z-10 h-full w-[min(86vw,336px)] sm:w-[348px] max-w-full water-glass-sheet border-l-0 rounded-r-3xl flex flex-col overflow-hidden pt-safe pb-safe"
            >
              {/* Drawer Header */}
              <div className="shrink-0 px-4 pt-4 pb-3 flex items-center justify-between gap-3 border-b border-[#1F1B18]/[0.07] dark:border-[#F4EEE6]/[0.08]">
                <div className="flex items-center gap-2.5 min-w-0">
                  <div className="w-9 h-9 rounded-2xl clay-card flex items-center justify-center text-[#C94B30] dark:text-[#F07A5B] shrink-0">
                    <JarvisMark size={16} />
                  </div>
                  <div className="min-w-0">
                    <h2 className="font-display text-base font-semibold tracking-tight text-[#1F1B18] dark:text-[#F4EEE6] truncate">
                      Chat History
                    </h2>
                    <p className="text-[11px] font-mono tabular-nums text-[#6B6259] dark:text-[#A89C8E] truncate">
                      {sessions.length} {sessions.length === 1 ? 'chat' : 'chats'} · Local vault
                    </p>
                  </div>
                </div>
                <button
                  type="button"
                  onClick={() => {
                    haptics.light();
                    onClose();
                  }}
                  aria-label="Close chat history"
                  className="min-h-[40px] min-w-[40px] rounded-xl clay-btn-soft flex items-center justify-center text-[#5A5148] hover:text-[#1F1B18] dark:text-[#C9BEB0] dark:hover:text-[#F4EEE6] shrink-0"
                >
                  <X size={17} />
                </button>
              </div>

              {/* Primary + New Chat Button & Debounced Search Well */}
              <div className="shrink-0 px-4 pt-3.5 pb-3 space-y-2.5 border-b border-[#1F1B18]/[0.06] dark:border-[#F4EEE6]/[0.07]">
                <motion.button
                  type="button"
                  whileTap={{ scale: 0.975 }}
                  transition={SPRING_SNAPPY}
                  onClick={() => {
                    haptics.medium();
                    onNewChat();
                    onClose();
                  }}
                  className="w-full min-h-[46px] px-4 rounded-2xl clay-btn-primary text-sm font-semibold flex items-center justify-center gap-2"
                >
                  <Plus size={17} strokeWidth={2.4} />
                  <span>New Chat</span>
                </motion.button>

                <div className="relative flex items-center">
                  <Search
                    size={15}
                    className="absolute left-3.5 text-[#7A7066] dark:text-[#9A8E80] pointer-events-none"
                  />
                  <input
                    ref={searchInputRef}
                    type="search"
                    value={searchQuery}
                    onChange={(e) => onSearchQueryChange(e.target.value)}
                    placeholder="Search chats & messages..."
                    aria-label="Search chats and messages"
                    className="w-full min-h-[42px] pl-9 pr-9 rounded-2xl clay-input text-xs font-medium"
                  />
                  {searchQuery && (
                    <button
                      type="button"
                      onClick={() => {
                        haptics.light();
                        onSearchQueryChange('');
                        searchInputRef.current?.focus();
                      }}
                      aria-label="Clear search"
                      className="absolute right-2 min-h-[30px] min-w-[30px] rounded-lg flex items-center justify-center text-[#7A7066] hover:text-[#1F1B18] dark:text-[#9A8E80] dark:hover:text-[#F4EEE6]"
                    >
                      <X size={14} />
                    </button>
                  )}
                </div>
              </div>

              {/* Chronologically Grouped Sessions List */}
              <div className="flex-1 min-h-0 overflow-y-auto px-3 py-3 space-y-4 custom-scrollbar">
                {isSearching && searchQuery.trim() ? (
                  <div className="py-10 text-center text-xs text-[#6B6259] dark:text-[#A89C8E]">
                    Searching local chats...
                  </div>
                ) : groupedSessions.length === 0 ? (
                  <div className="py-10 px-4 text-center rounded-3xl clay-empty-well space-y-2">
                    <div className="w-11 h-11 rounded-2xl clay-card mx-auto flex items-center justify-center text-[#8A8075] dark:text-[#9A8E80]">
                      {searchQuery.trim() ? <Search size={18} /> : <Clock size={18} />}
                    </div>
                    <p className="text-sm font-semibold text-[#1F1B18] dark:text-[#F4EEE6]">
                      {searchQuery.trim() ? 'No matching chats' : 'No saved chats yet'}
                    </p>
                    <p className="text-xs text-[#6B6259] dark:text-[#A89C8E] leading-relaxed">
                      {searchQuery.trim()
                        ? `Nothing matched "${searchQuery.trim()}". Try another keyword.`
                        : 'Start a conversation by text, voice, or camera and it will appear here offline.'}
                    </p>
                  </div>
                ) : (
                  groupedSessions.map((group) => (
                    <div key={group.bucket} className="space-y-1.5">
                      <div className="px-2 flex items-center gap-1.5">
                        {group.bucket === 'Pinned' && (
                          <Pin size={11} className="text-[#2C6769] dark:text-[#63BEB9]" />
                        )}
                        <p className="text-[10px] font-mono font-semibold uppercase tracking-wider text-[#6B6259] dark:text-[#9A8E80]">
                          {group.bucket}
                        </p>
                      </div>

                      <div className="space-y-1.5">
                        {group.sessions.map((session) => {
                          const isActive = session.id === activeSessionId;
                          const isMenuOpen = openMenuSessionId === session.id;
                          const matchedSnippet = snippetBySessionId.get(session.id);

                          return (
                            <div
                              key={session.id}
                              className="relative"
                              onContextMenu={(e) => {
                                e.preventDefault();
                                haptics.light();
                                setOpenMenuSessionId(session.id);
                              }}
                              onTouchStart={() => {
                                clearLongPress();
                                longPressTimerRef.current = window.setTimeout(() => {
                                  haptics.medium();
                                  setOpenMenuSessionId(session.id);
                                }, 480);
                              }}
                              onTouchEnd={clearLongPress}
                              onTouchMove={clearLongPress}
                              onTouchCancel={clearLongPress}
                            >
                              <div
                                className={`group relative rounded-2xl flex items-center gap-1 transition-all ${
                                  isActive
                                    ? 'clay-card ring-1 ring-[#C94B30]/35 dark:ring-[#F07A5B]/35'
                                    : 'hover:bg-[#1F1B18]/[0.045] dark:hover:bg-[#F4EEE6]/[0.055]'
                                }`}
                              >
                                {isActive && (
                                  <span
                                    aria-hidden="true"
                                    className="absolute left-0 top-2.5 bottom-2.5 w-1 rounded-r-full bg-[#DC5537] dark:bg-[#F07A5B]"
                                  />
                                )}

                                <button
                                  type="button"
                                  onClick={() => {
                                    haptics.light();
                                    setOpenMenuSessionId(null);
                                    onSelectSession(session.id);
                                    onClose();
                                  }}
                                  className="flex-1 min-w-0 min-h-[56px] pl-3 pr-1 py-2.5 text-left flex items-start gap-2.5"
                                >
                                  <span
                                    title={getModeLabel(session.mode)}
                                    className={`mt-0.5 w-7 h-7 rounded-xl flex items-center justify-center shrink-0 ${
                                      isActive
                                        ? 'clay-btn-primary text-white'
                                        : session.isPinned
                                          ? 'bg-[#2C6769]/12 dark:bg-[#63BEB9]/16 text-[#2C6769] dark:text-[#63BEB9]'
                                          : 'clay-inset text-[#6B6259] dark:text-[#A89C8E]'
                                    }`}
                                  >
                                    {getModeIcon(session.mode)}
                                  </span>

                                  <div className="min-w-0 flex-1">
                                    <div className="flex items-center justify-between gap-1.5">
                                      <p
                                        className={`text-[13px] truncate ${
                                          isActive
                                            ? 'font-semibold text-[#1F1B18] dark:text-[#F4EEE6]'
                                            : 'font-medium text-[#2A2420] dark:text-[#EAE2D7]'
                                        }`}
                                      >
                                        {session.title}
                                      </p>
                                      <span className="text-[10px] font-mono tabular-nums text-[#8A8075] dark:text-[#9A8E80] shrink-0">
                                        {formatRelativeSessionTime(session.updatedAt)}
                                      </span>
                                    </div>
                                    <p
                                      className={`text-[11px] truncate mt-0.5 leading-snug ${
                                        matchedSnippet
                                          ? 'text-[#2C6769] dark:text-[#63BEB9] font-medium'
                                          : 'text-[#73685E] dark:text-[#9E9285]'
                                      }`}
                                    >
                                      {matchedSnippet ||
                                        session.lastMessagePreview ||
                                        `${session.messageCount} ${
                                          session.messageCount === 1 ? 'message' : 'messages'
                                        }`}
                                    </p>
                                  </div>
                                </button>

                                <button
                                  type="button"
                                  onClick={(e) => {
                                    e.stopPropagation();
                                    haptics.light();
                                    setOpenMenuSessionId((prev) =>
                                      prev === session.id ? null : session.id
                                    );
                                  }}
                                  aria-label={`Options for ${session.title}`}
                                  aria-expanded={isMenuOpen}
                                  aria-haspopup="menu"
                                  className="min-h-[40px] min-w-[36px] mr-1 rounded-xl flex items-center justify-center text-[#7A7066] hover:text-[#1F1B18] hover:bg-[#1F1B18]/[0.06] dark:text-[#9A8E80] dark:hover:text-[#F4EEE6] dark:hover:bg-[#F4EEE6]/[0.08] shrink-0"
                                >
                                  <MoreVertical size={15} />
                                </button>
                              </div>

                              {/* Per-Item Action Menu */}
                              <AnimatePresence>
                                {isMenuOpen && (
                                  <motion.div
                                    role="menu"
                                    initial={{ opacity: 0, y: -4, scale: 0.96 }}
                                    animate={{ opacity: 1, y: 0, scale: 1 }}
                                    exit={{ opacity: 0, y: -4, scale: 0.96 }}
                                    transition={{ duration: 0.14, ease: EASE_OUT_EXPO }}
                                    onClick={(e) => e.stopPropagation()}
                                    className="absolute right-2 top-[52px] z-30 w-44 rounded-2xl clay-card p-1.5 shadow-xl space-y-0.5"
                                  >
                                    <button
                                      type="button"
                                      role="menuitem"
                                      onClick={() => {
                                        haptics.light();
                                        setOpenMenuSessionId(null);
                                        onTogglePin(session.id);
                                      }}
                                      className="w-full min-h-[38px] px-3 rounded-xl text-xs font-medium text-[#1F1B18] dark:text-[#F4EEE6] hover:bg-[#1F1B18]/[0.05] dark:hover:bg-[#F4EEE6]/[0.08] flex items-center gap-2.5 text-left"
                                    >
                                      {session.isPinned ? (
                                        <>
                                          <PinOff
                                            size={14}
                                            className="text-[#2C6769] dark:text-[#63BEB9]"
                                          />
                                          <span>Unpin chat</span>
                                        </>
                                      ) : (
                                        <>
                                          <Pin
                                            size={14}
                                            className="text-[#2C6769] dark:text-[#63BEB9]"
                                          />
                                          <span>Pin to top</span>
                                        </>
                                      )}
                                    </button>

                                    <button
                                      type="button"
                                      role="menuitem"
                                      onClick={() => {
                                        haptics.light();
                                        setOpenMenuSessionId(null);
                                        setRenameTarget(session);
                                      }}
                                      className="w-full min-h-[38px] px-3 rounded-xl text-xs font-medium text-[#1F1B18] dark:text-[#F4EEE6] hover:bg-[#1F1B18]/[0.05] dark:hover:bg-[#F4EEE6]/[0.08] flex items-center gap-2.5 text-left"
                                    >
                                      <Pencil
                                        size={14}
                                        className="text-[#6B6259] dark:text-[#A89C8E]"
                                      />
                                      <span>Rename</span>
                                    </button>

                                    <div className="my-1 border-t border-[#1F1B18]/[0.07] dark:border-[#F4EEE6]/[0.08]" />

                                    <button
                                      type="button"
                                      role="menuitem"
                                      onClick={() => {
                                        haptics.medium();
                                        setOpenMenuSessionId(null);
                                        onDeleteSession(session.id);
                                      }}
                                      className="w-full min-h-[38px] px-3 rounded-xl text-xs font-semibold text-[#B93232] dark:text-[#F27D76] hover:bg-[#C93B3B]/10 dark:hover:bg-[#F27D76]/14 flex items-center gap-2.5 text-left"
                                    >
                                      <Trash2 size={14} />
                                      <span>Delete</span>
                                    </button>
                                  </motion.div>
                                )}
                              </AnimatePresence>
                            </div>
                          );
                        })}
                      </div>
                    </div>
                  ))
                )}
              </div>

              {/* Drawer Footer: Offline Privacy Note & Quick Bulk Cleanup */}
              {sessions.length > 0 && (
                <div className="shrink-0 px-4 py-3 border-t border-[#1F1B18]/[0.07] dark:border-[#F4EEE6]/[0.08] flex items-center justify-between gap-2 bg-[#F2ECE1]/65 dark:bg-[#171310]/75">
                  <span className="text-[11px] text-[#6B6259] dark:text-[#A89C8E] flex items-center gap-1.5 truncate">
                    <ShieldCheck
                      size={13}
                      className="text-[#2C6769] dark:text-[#63BEB9] shrink-0"
                    />
                    <span className="truncate">100% local · Memories safe</span>
                  </span>
                  <div className="flex items-center gap-1.5 shrink-0">
                    {unpinnedCount > 0 && (
                      <button
                        type="button"
                        onClick={() => {
                          haptics.light();
                          onRequestBulkClear('unpinned');
                        }}
                        className="min-h-[32px] px-2.5 rounded-xl clay-btn-soft text-[11px] font-semibold text-[#5A5148] dark:text-[#D4C9BC]"
                      >
                        Clean unpinned
                      </button>
                    )}
                    <button
                      type="button"
                      onClick={() => {
                        haptics.medium();
                        onRequestBulkClear('all');
                      }}
                      aria-label="Clear all chat history"
                      className="min-h-[32px] min-w-[32px] px-2 rounded-xl text-[#B93232] dark:text-[#F27D76] hover:bg-[#C93B3B]/10 dark:hover:bg-[#F27D76]/14 flex items-center justify-center"
                      title="Clear all chat history"
                    >
                      <Trash2 size={14} />
                    </button>
                  </div>
                </div>
              )}
            </motion.aside>

            {/* Inline Tactile Clay Rename Modal */}
            <AnimatePresence>
              {renameTarget && (
                <motion.div
                  key="rename-session-modal"
                  initial={{ opacity: 0 }}
                  animate={{ opacity: 1 }}
                  exit={{ opacity: 0 }}
                  transition={{ duration: 0.16 }}
                  className="fixed inset-0 z-[80] flex items-center justify-center p-4 water-backdrop"
                  onClick={() => setRenameTarget(null)}
                >
                  <motion.div
                    initial={{ opacity: 0, scale: 0.94, y: 8 }}
                    animate={{ opacity: 1, scale: 1, y: 0 }}
                    exit={{ opacity: 0, scale: 0.94, y: 8 }}
                    transition={{ duration: 0.18, ease: EASE_OUT_EXPO }}
                    onClick={(e) => e.stopPropagation()}
                    className="w-full max-w-sm rounded-3xl water-glass-sheet p-5 space-y-4"
                  >
                    <div className="flex items-center justify-between gap-2">
                      <h3 className="font-display text-base font-semibold text-[#1F1B18] dark:text-[#F4EEE6]">
                        Rename Conversation
                      </h3>
                      <button
                        type="button"
                        onClick={() => setRenameTarget(null)}
                        aria-label="Cancel rename"
                        className="min-h-[34px] min-w-[34px] rounded-xl clay-btn-soft flex items-center justify-center text-[#6B6259] dark:text-[#A89C8E]"
                      >
                        <X size={15} />
                      </button>
                    </div>

                    <input
                      ref={renameInputRef}
                      type="text"
                      value={renameDraft}
                      maxLength={80}
                      onChange={(e) => setRenameDraft(e.target.value)}
                      onKeyDown={(e) => {
                        if (e.key === 'Enter') {
                          e.preventDefault();
                          handleCommitRename();
                        }
                      }}
                      placeholder="Enter a chat title..."
                      aria-label="Conversation title"
                      className="w-full min-h-[44px] px-3.5 rounded-2xl clay-input text-sm font-medium"
                    />

                    <div className="flex items-center justify-end gap-2">
                      <button
                        type="button"
                        onClick={() => {
                          haptics.light();
                          setRenameTarget(null);
                        }}
                        className="min-h-[40px] px-4 rounded-xl clay-btn-soft text-xs font-semibold text-[#5A5148] dark:text-[#C9BEB0]"
                      >
                        Cancel
                      </button>
                      <button
                        type="button"
                        disabled={!renameDraft.trim()}
                        onClick={handleCommitRename}
                        className="min-h-[40px] px-4 rounded-xl clay-btn-teal text-xs font-semibold flex items-center gap-1.5 disabled:opacity-45"
                      >
                        <Check size={14} />
                        <span>Save Title</span>
                      </button>
                    </div>
                  </motion.div>
                </motion.div>
              )}
            </AnimatePresence>
          </div>
        )}
      </AnimatePresence>
    );
  }
);
HistoryDrawer.displayName = 'HistoryDrawer';

interface UndoDeleteSnackbarProps {
  pendingDelete: PendingSessionDelete | null;
  onUndo: () => void;
  onDismiss: () => void;
  liftForMobileDock?: boolean;
}

export const UndoDeleteSnackbar: React.FC<UndoDeleteSnackbarProps> = React.memo(
  ({ pendingDelete, onUndo, onDismiss, liftForMobileDock = false }) => {
    const durationMs = pendingDelete
      ? Math.max(800, pendingDelete.expiresAt - Date.now())
      : 4000;

    return (
      <AnimatePresence>
        {pendingDelete && (
          <motion.div
            key={pendingDelete.session.id}
            role="status"
            aria-live="polite"
            initial={{ opacity: 0, y: 16, scale: 0.96 }}
            animate={{ opacity: 1, y: 0, scale: 1 }}
            exit={{ opacity: 0, y: 12, scale: 0.96 }}
            transition={{ duration: 0.2, ease: EASE_OUT_EXPO }}
            className={`fixed left-1/2 -translate-x-1/2 z-[85] w-[min(92vw,380px)] ${
              liftForMobileDock
                ? 'bottom-[calc(92px+env(safe-area-inset-bottom,0px))]'
                : 'bottom-6'
            }`}
          >
            <div className="rounded-2xl clay-card overflow-hidden border border-[#1F1B18]/10 dark:border-[#F4EEE6]/12 shadow-2xl">
              <div className="px-3.5 py-2.5 flex items-center justify-between gap-3">
                <div className="min-w-0 flex-1">
                  <p className="text-xs font-semibold text-[#1F1B18] dark:text-[#F4EEE6] truncate">
                    Deleted &ldquo;{pendingDelete.session.title}&rdquo;
                  </p>
                  <p className="text-[11px] text-[#6B6259] dark:text-[#A89C8E]">
                    Saved JARVIS memories untouched
                  </p>
                </div>

                <div className="flex items-center gap-1.5 shrink-0">
                  <button
                    type="button"
                    onClick={() => {
                      haptics.medium();
                      onUndo();
                    }}
                    className="min-h-[34px] px-3 rounded-xl clay-btn-teal text-xs font-semibold flex items-center gap-1.5"
                  >
                    <RotateCcw size={12} />
                    <span>Undo</span>
                  </button>
                  <button
                    type="button"
                    onClick={() => {
                      haptics.light();
                      onDismiss();
                    }}
                    aria-label="Dismiss undo notice"
                    className="min-h-[34px] min-w-[34px] rounded-xl flex items-center justify-center text-[#7A7066] hover:text-[#1F1B18] dark:text-[#9A8E80] dark:hover:text-[#F4EEE6]"
                  >
                    <X size={14} />
                  </button>
                </div>
              </div>

              {/* Smooth 4-second countdown progress strip */}
              <div className="h-1 w-full bg-[#1F1B18]/[0.08] dark:bg-[#F4EEE6]/[0.08]">
                <motion.div
                  initial={{ scaleX: 1 }}
                  animate={{ scaleX: 0 }}
                  transition={{ duration: durationMs / 1000, ease: 'linear' }}
                  className="h-full w-full origin-left bg-[#DC5537] dark:bg-[#F07A5B]"
                />
              </div>
            </div>
          </motion.div>
        )}
      </AnimatePresence>
    );
  }
);
UndoDeleteSnackbar.displayName = 'UndoDeleteSnackbar';

interface BulkClearHistoryModalProps {
  mode: BulkClearMode | null;
  totalSessions: number;
  unpinnedSessions: number;
  onCancel: () => void;
  onConfirm: (mode: BulkClearMode) => void;
}

export const BulkClearHistoryModal: React.FC<BulkClearHistoryModalProps> = React.memo(
  ({ mode, totalSessions, unpinnedSessions, onCancel, onConfirm }) => {
    useEffect(() => {
      if (!mode) return;
      const onKey = (e: KeyboardEvent) => {
        if (e.key === 'Escape') {
          e.preventDefault();
          onCancel();
        }
      };
      window.addEventListener('keydown', onKey);
      return () => window.removeEventListener('keydown', onKey);
    }, [mode, onCancel]);

    const isAll = mode === 'all';
    const targetCount = isAll ? totalSessions : unpinnedSessions;

    return (
      <AnimatePresence>
        {mode && (
          <motion.div
            key="bulk-clear-history-modal"
            role="alertdialog"
            aria-modal="true"
            aria-label={isAll ? 'Clear all chat history' : 'Delete all unpinned chats'}
            initial={{ opacity: 0 }}
            animate={{ opacity: 1 }}
            exit={{ opacity: 0 }}
            transition={{ duration: 0.16 }}
            onClick={onCancel}
            className="fixed inset-0 z-[90] flex items-center justify-center p-4 water-backdrop"
          >
            <motion.div
              initial={{ opacity: 0, scale: 0.94, y: 10 }}
              animate={{ opacity: 1, scale: 1, y: 0 }}
              exit={{ opacity: 0, scale: 0.94, y: 10 }}
              transition={{ duration: 0.2, ease: EASE_OUT_EXPO }}
              onClick={(e) => e.stopPropagation()}
              className="w-full max-w-sm rounded-3xl water-glass-sheet p-5 space-y-4"
            >
              <div className="flex items-start gap-3">
                <div className="w-10 h-10 rounded-2xl bg-[#FDF1EE] dark:bg-[#3A1E1B] text-[#C94B30] dark:text-[#F27D76] flex items-center justify-center shrink-0">
                  <Trash2 size={18} />
                </div>
                <div className="min-w-0 flex-1">
                  <h3 className="font-display text-base font-semibold text-[#1F1B18] dark:text-[#F4EEE6]">
                    {isAll ? 'Clear All Chat History?' : 'Delete All Unpinned Chats?'}
                  </h3>
                  <p className="text-xs text-[#6B6259] dark:text-[#A89C8E] mt-1 leading-relaxed">
                    {isAll
                      ? `This permanently deletes all ${targetCount} saved ${
                          targetCount === 1 ? 'conversation' : 'conversations'
                        } (including pinned chats) and their cached photos from this device.`
                      : `This permanently deletes ${targetCount} unpinned ${
                          targetCount === 1 ? 'conversation' : 'conversations'
                        } and keeps all pinned chats intact.`}
                  </p>
                </div>
              </div>

              <div className="rounded-2xl clay-inset px-3.5 py-2.5 flex items-center gap-2.5 text-xs font-medium text-[#2C6769] dark:text-[#63BEB9]">
                <ShieldCheck size={15} className="shrink-0" />
                <span>Your saved JARVIS memories will remain safe.</span>
              </div>

              <div className="flex items-center justify-end gap-2 pt-1">
                <button
                  type="button"
                  onClick={() => {
                    haptics.light();
                    onCancel();
                  }}
                  className="min-h-[42px] px-4 rounded-xl clay-btn-soft text-xs font-semibold text-[#5A5148] dark:text-[#C9BEB0]"
                >
                  Cancel
                </button>
                <button
                  type="button"
                  onClick={() => {
                    haptics.medium();
                    onConfirm(mode);
                  }}
                  className="min-h-[42px] px-4 rounded-xl clay-btn-danger text-xs font-semibold flex items-center gap-1.5"
                >
                  <Trash2 size={13} />
                  <span>{isAll ? 'Clear All Chats' : 'Delete Unpinned'}</span>
                </button>
              </div>
            </motion.div>
          </motion.div>
        )}
      </AnimatePresence>
    );
  }
);
BulkClearHistoryModal.displayName = 'BulkClearHistoryModal';
