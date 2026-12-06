import React, { useEffect, useMemo, useState } from 'react';
import { AnimatePresence, motion } from 'motion/react';
import { Compass, Plus, Trash2, Check, Pencil, X } from 'lucide-react';
import type { NavigationGuide } from '../types';
import { haptics } from '../lib/haptics';
import { EASE_FLUID, EASE_OUT_EXPO, SPRING_SNAPPY } from '../lib/motion';
import { ClayEmptyState } from './ClayEmptyState';

export interface NavigationGuidesPanelProps {
  guides: NavigationGuide[];
  isAdding: boolean;
  onSetIsAdding: (adding: boolean) => void;
  onAddGuide: (input: {
    appName: string;
    taskTitle: string;
    steps: string[];
    notes?: string;
  }) => void;
  onUpdateGuide: (
    id: string,
    updates: {
      appName: string;
      taskTitle: string;
      steps: string[];
      notes?: string;
    }
  ) => void;
  onDeleteGuide: (id: string) => void;
  onClearAll: () => void;
}

function parseMultilineSteps(raw: string): string[] {
  return raw
    .split(/\r?\n/)
    .map((line) => line.replace(/^\s*(?:\d+[.)\-:]|[-*•])\s*/, '').trim())
    .filter(Boolean);
}

export const NavigationGuidesPanel: React.FC<NavigationGuidesPanelProps> = ({
  guides,
  isAdding,
  onSetIsAdding,
  onAddGuide,
  onUpdateGuide,
  onDeleteGuide,
  onClearAll,
}) => {
  const [selectedApp, setSelectedApp] = useState<string>('all');
  const [newAppName, setNewAppName] = useState('');
  const [newTaskTitle, setNewTaskTitle] = useState('');
  const [newStepsText, setNewStepsText] = useState('');
  const [newNotes, setNewNotes] = useState('');

  const [editingId, setEditingId] = useState<string | null>(null);
  const [editAppName, setEditAppName] = useState('');
  const [editTaskTitle, setEditTaskTitle] = useState('');
  const [editStepsText, setEditStepsText] = useState('');
  const [editNotes, setEditNotes] = useState('');

  const [confirmClear, setConfirmClear] = useState(false);

  useEffect(() => {
    if (isAdding) {
      setEditingId(null);
      setConfirmClear(false);
    }
  }, [isAdding]);

  const uniqueApps = useMemo(() => {
    const names = Array.from(new Set(guides.map((g) => g.appName).filter(Boolean)));
    return names.sort((a, b) => a.localeCompare(b));
  }, [guides]);

  const activeFilter =
    selectedApp === 'all' || uniqueApps.includes(selectedApp) ? selectedApp : 'all';

  const visibleGuides = useMemo(
    () => (activeFilter === 'all' ? guides : guides.filter((g) => g.appName === activeFilter)),
    [guides, activeFilter]
  );

  const handleAddSubmit = (e: React.FormEvent) => {
    e.preventDefault();
    const appName = newAppName.trim();
    const taskTitle = newTaskTitle.trim();
    const steps = parseMultilineSteps(newStepsText);
    if (!appName || !taskTitle || steps.length === 0) return;

    haptics.success();
    onAddGuide({
      appName,
      taskTitle,
      steps,
      notes: newNotes.trim() || undefined,
    });
    setNewAppName('');
    setNewTaskTitle('');
    setNewStepsText('');
    setNewNotes('');
    onSetIsAdding(false);
  };

  const startEditing = (guide: NavigationGuide) => {
    haptics.light();
    onSetIsAdding(false);
    setEditingId(guide.id);
    setEditAppName(guide.appName);
    setEditTaskTitle(guide.taskTitle);
    setEditStepsText(guide.steps.join('\n'));
    setEditNotes(guide.notes || '');
  };

  const cancelEditing = () => {
    haptics.light();
    setEditingId(null);
  };

  const handleEditSubmit = (e: React.FormEvent, id: string) => {
    e.preventDefault();
    const appName = editAppName.trim();
    const taskTitle = editTaskTitle.trim();
    const steps = parseMultilineSteps(editStepsText);
    if (!appName || !taskTitle || steps.length === 0) return;

    haptics.success();
    onUpdateGuide(id, {
      appName,
      taskTitle,
      steps,
      notes: editNotes.trim() || undefined,
    });
    setEditingId(null);
  };

  return (
    <div className="space-y-3">
      {/* Smooth Collapsible Add Navigation Guide Form */}
      <AnimatePresence initial={false}>
        {isAdding && (
          <motion.form
            key="add-navigation-guide-form"
            initial={{ opacity: 0, height: 0, y: -6 }}
            animate={{ opacity: 1, height: 'auto', y: 0 }}
            exit={{ opacity: 0, height: 0, y: -6 }}
            transition={{ duration: 0.26, ease: EASE_OUT_EXPO }}
            onSubmit={handleAddSubmit}
            className="overflow-hidden"
          >
            <div className="rounded-2xl clay-inset p-3 space-y-2.5">
              <div className="grid grid-cols-1 sm:grid-cols-2 gap-2">
                <input
                  type="text"
                  value={newAppName}
                  onChange={(e) => setNewAppName(e.target.value)}
                  placeholder="App name (e.g. WhatsApp, Instagram)"
                  className="clay-input w-full min-h-[38px] px-3 rounded-xl text-xs"
                />
                <input
                  type="text"
                  value={newTaskTitle}
                  onChange={(e) => setNewTaskTitle(e.target.value)}
                  placeholder="Task (e.g. Open Saved Reels)"
                  className="clay-input w-full min-h-[38px] px-3 rounded-xl text-xs"
                />
              </div>

              <textarea
                rows={3}
                value={newStepsText}
                onChange={(e) => setNewStepsText(e.target.value)}
                onKeyDown={(e) => {
                  if (e.key === 'Escape') {
                    e.preventDefault();
                    onSetIsAdding(false);
                  } else if (e.key === 'Enter' && (e.metaKey || e.ctrlKey)) {
                    e.preventDefault();
                    handleAddSubmit(e);
                  }
                }}
                placeholder={'Navigation steps (one per line)\nExample:\nOpen Updates tab at bottom\nTap first friend status card (skip My status)'}
                className="clay-input w-full px-3 py-2 rounded-xl text-xs resize-none leading-relaxed"
              />

              <input
                type="text"
                value={newNotes}
                onChange={(e) => setNewNotes(e.target.value)}
                placeholder="Optional note (e.g. avoid tapping Channels)"
                className="clay-input w-full min-h-[36px] px-3 rounded-xl text-xs"
              />

              <button
                type="submit"
                disabled={
                  !newAppName.trim() ||
                  !newTaskTitle.trim() ||
                  parseMultilineSteps(newStepsText).length === 0
                }
                className="w-full min-h-[40px] rounded-xl clay-btn-primary text-xs font-semibold flex items-center justify-center gap-1.5 disabled:opacity-50"
              >
                <Check size={14} />
                <span>Save Navigation Guide</span>
              </button>
            </div>
          </motion.form>
        )}
      </AnimatePresence>

      {/* App Filter Pills */}
      {uniqueApps.length > 1 && (
        <div className="flex items-center gap-1.5 overflow-x-auto pb-0.5 no-scrollbar">
          {(['all', ...uniqueApps] as const).map((app) => {
            const active = activeFilter === app;
            return (
              <button
                key={app}
                type="button"
                onClick={() => {
                  haptics.light();
                  setSelectedApp(app);
                }}
                className={`relative min-h-[34px] px-2.5 rounded-xl text-xs font-medium whitespace-nowrap shrink-0 transition-colors ${
                  active
                    ? 'text-white'
                    : 'bg-[#EDE7DC]/70 dark:bg-[#2A231E] text-[#5E544B] hover:text-[#1F1B18] dark:text-[#C9BEB0] dark:hover:text-[#F4EEE6]'
                }`}
              >
                {active && (
                  <motion.span
                    layoutId="nav-guide-app-pill"
                    transition={SPRING_SNAPPY}
                    className="absolute inset-0 rounded-xl clay-btn-teal"
                    aria-hidden="true"
                  />
                )}
                <span className="relative z-10">
                  {app === 'all' ? `All (${guides.length})` : app}
                </span>
              </button>
            );
          })}
        </div>
      )}

      {/* Saved Guides List */}
      {visibleGuides.length === 0 ? (
        <motion.div
          initial={{ opacity: 0, y: 4 }}
          animate={{ opacity: 1, y: 0 }}
          transition={{ duration: 0.22, ease: EASE_FLUID }}
        >
          <ClayEmptyState
            compact
            accent="teal"
            icon={<Compass size={15} />}
            title="No navigation guides yet"
            description='Guide JARVIS inside any app — or say "ye yaad rakhna" — to keep steps saved.'
            actionLabel={!isAdding ? 'Add Guide' : undefined}
            actionIcon={<Plus size={12} />}
            onAction={!isAdding ? () => onSetIsAdding(true) : undefined}
          />
        </motion.div>
      ) : (
        <div className="max-h-64 overflow-y-auto space-y-2 pr-0.5 custom-scrollbar">
          <AnimatePresence initial={false}>
            {visibleGuides.map((guide) => {
              const isEditing = editingId === guide.id;
              return (
                <motion.div
                  key={guide.id}
                  initial={{ opacity: 0, y: 6 }}
                  animate={{ opacity: 1, y: 0 }}
                  exit={{ opacity: 0, y: -4 }}
                  transition={{ duration: 0.18, ease: EASE_OUT_EXPO }}
                  className="rounded-2xl clay-surface-soft px-3.5 py-2.5 transform-gpu space-y-2"
                >
                  {isEditing ? (
                    <form onSubmit={(e) => handleEditSubmit(e, guide.id)} className="space-y-2">
                      <div className="grid grid-cols-1 sm:grid-cols-2 gap-2">
                        <input
                          type="text"
                          value={editAppName}
                          onChange={(e) => setEditAppName(e.target.value)}
                          placeholder="App name"
                          className="clay-input w-full min-h-[36px] px-3 rounded-xl text-xs"
                        />
                        <input
                          type="text"
                          value={editTaskTitle}
                          onChange={(e) => setEditTaskTitle(e.target.value)}
                          placeholder="Task title"
                          className="clay-input w-full min-h-[36px] px-3 rounded-xl text-xs"
                        />
                      </div>
                      <textarea
                        rows={3}
                        value={editStepsText}
                        onChange={(e) => setEditStepsText(e.target.value)}
                        onKeyDown={(e) => {
                          if (e.key === 'Escape') {
                            e.preventDefault();
                            cancelEditing();
                          } else if (e.key === 'Enter' && (e.metaKey || e.ctrlKey)) {
                            e.preventDefault();
                            handleEditSubmit(e, guide.id);
                          }
                        }}
                        placeholder="Navigation steps (one per line)"
                        autoFocus
                        className="clay-input w-full px-3 py-2 rounded-xl text-xs resize-none leading-relaxed"
                      />
                      <input
                        type="text"
                        value={editNotes}
                        onChange={(e) => setEditNotes(e.target.value)}
                        placeholder="Optional note"
                        className="clay-input w-full min-h-[34px] px-3 rounded-xl text-xs"
                      />
                      <div className="flex items-center justify-end gap-1.5">
                        <button
                          type="button"
                          onClick={cancelEditing}
                          className="min-h-[34px] px-3 rounded-xl clay-btn-soft text-[11px] font-semibold text-[#5A5148] dark:text-[#C9BEB0] flex items-center gap-1"
                        >
                          <X size={12} />
                          <span>Cancel</span>
                        </button>
                        <button
                          type="submit"
                          disabled={
                            !editAppName.trim() ||
                            !editTaskTitle.trim() ||
                            parseMultilineSteps(editStepsText).length === 0
                          }
                          className="min-h-[34px] px-3.5 rounded-xl clay-btn-primary text-[11px] font-semibold flex items-center gap-1 disabled:opacity-45"
                        >
                          <Check size={12} />
                          <span>Save</span>
                        </button>
                      </div>
                    </form>
                  ) : (
                    <>
                      <div className="flex items-start justify-between gap-2">
                        <div className="min-w-0 flex-1 space-y-1">
                          <div className="flex items-center gap-1.5 flex-wrap">
                            <span className="text-[11px] font-mono font-semibold text-[#2C6769] dark:text-[#63BEB9]">
                              {guide.appName}
                            </span>
                            <span className="text-[#8A8075] dark:text-[#8E8275]" aria-hidden="true">
                              ·
                            </span>
                            <span className="text-xs font-semibold text-[#1F1B18] dark:text-[#F4EEE6] leading-snug break-words">
                              {guide.taskTitle}
                            </span>
                          </div>
                        </div>
                        <div className="flex items-center gap-0.5 shrink-0">
                          <button
                            type="button"
                            onClick={() => startEditing(guide)}
                            aria-label={`Edit ${guide.taskTitle}`}
                            className="min-h-[36px] min-w-[36px] rounded-xl text-[#7A7066] hover:text-[#1F1B18] hover:bg-[#1F1B18]/[0.06] dark:text-[#A89C8E] dark:hover:text-[#F4EEE6] dark:hover:bg-[#F4EEE6]/[0.08] flex items-center justify-center transition-colors"
                          >
                            <Pencil size={13} />
                          </button>
                          <button
                            type="button"
                            onClick={() => {
                              haptics.light();
                              onDeleteGuide(guide.id);
                            }}
                            aria-label={`Delete ${guide.taskTitle}`}
                            className="min-h-[36px] min-w-[36px] rounded-xl text-[#8A8075] hover:text-[#B93232] hover:bg-[#C93B3B]/10 dark:text-[#9A8E80] dark:hover:text-[#F27D76] dark:hover:bg-[#F27D76]/14 flex items-center justify-center transition-colors"
                          >
                            <Trash2 size={14} />
                          </button>
                        </div>
                      </div>

                      <ol className="space-y-1 pt-0.5">
                        {guide.steps.map((step, idx) => (
                          <li
                            key={`${guide.id}-step-${idx}`}
                            className="flex items-start gap-2 text-xs text-[#4D453D] dark:text-[#D7CCC0] leading-relaxed"
                          >
                            <span className="mt-0.5 w-4 h-4 rounded-full bg-[#1F1B18]/8 dark:bg-[#F4EEE6]/10 text-[10px] font-semibold text-[#5E544B] dark:text-[#C9BEB0] flex items-center justify-center shrink-0 tabular-nums">
                              {idx + 1}
                            </span>
                            <span className="min-w-0 break-words">{step}</span>
                          </li>
                        ))}
                      </ol>

                      {guide.notes && (
                        <p className="text-[11px] text-[#7A7066] dark:text-[#9A8E80] italic pt-0.5">
                          Note: {guide.notes}
                        </p>
                      )}
                    </>
                  )}
                </motion.div>
              );
            })}
          </AnimatePresence>
        </div>
      )}

      {/* Footer Clear Action */}
      {guides.length > 0 && (
        <div className="pt-1 flex items-center justify-end gap-2">
          {confirmClear ? (
            <div className="flex items-center gap-1.5">
              <button
                type="button"
                onClick={() => {
                  haptics.light();
                  setConfirmClear(false);
                }}
                className="min-h-[34px] px-2.5 rounded-xl clay-btn-soft text-[11px] font-medium text-[#5A5148] dark:text-[#C9BEB0]"
              >
                Cancel
              </button>
              <button
                type="button"
                onClick={() => {
                  haptics.medium();
                  setEditingId(null);
                  onClearAll();
                  setConfirmClear(false);
                }}
                className="min-h-[34px] px-2.5 rounded-xl clay-btn-danger text-[11px] font-semibold"
              >
                Confirm Clear
              </button>
            </div>
          ) : (
            <button
              type="button"
              onClick={() => {
                haptics.light();
                setConfirmClear(true);
              }}
              className="min-h-[34px] px-2.5 rounded-xl text-[11px] font-medium text-[#8E2A1C] hover:bg-[#C93B3B]/10 dark:text-[#F27D76] dark:hover:bg-[#F27D76]/14 transition-colors"
            >
              Clear All Guides
            </button>
          )}
        </div>
      )}
    </div>
  );
};
