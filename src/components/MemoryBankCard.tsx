import React, { useState } from 'react';
import { AnimatePresence, motion } from 'motion/react';
import { Brain, Compass, Plus, Trash2, Check, Pencil, X } from 'lucide-react';
import type { MemoryCategory, MemoryItem, NavigationGuide } from '../types';
import { MEMORY_CATEGORY_LABELS } from '../lib/memoryBank';
import { haptics } from '../lib/haptics';
import { EASE_FLUID, EASE_OUT_EXPO, SPRING_SNAPPY } from '../lib/motion';
import { ClayEmptyState } from './ClayEmptyState';
import { ClaySelect, type ClaySelectOption } from './ClaySelect';
import { NavigationGuidesPanel } from './NavigationGuidesCard';

interface MemoryBankCardProps {
  memories: MemoryItem[];
  onAddMemory: (category: MemoryCategory, content: string, importance: number) => void;
  onUpdateMemory: (
    id: string,
    updates: { category: MemoryCategory; content: string; importance: number }
  ) => void;
  onDeleteMemory: (id: string) => void;
  onClearAll: () => void;
  navigationGuides: NavigationGuide[];
  onAddNavigationGuide: (input: {
    appName: string;
    taskTitle: string;
    steps: string[];
    notes?: string;
  }) => void;
  onUpdateNavigationGuide: (
    id: string,
    updates: {
      appName: string;
      taskTitle: string;
      steps: string[];
      notes?: string;
    }
  ) => void;
  onDeleteNavigationGuide: (id: string) => void;
  onClearNavigationGuides: () => void;
}

const CATEGORIES: Array<{ id: 'all' | MemoryCategory; label: string }> = [
  { id: 'all', label: 'All' },
  { id: 'user_profile', label: 'Profile' },
  { id: 'preferences', label: 'Preferences' },
  { id: 'habits_routines', label: 'Habits' },
  { id: 'facts', label: 'Facts' },
  { id: 'corrections', label: 'Corrections' },
];

const MEMORY_PLACEHOLDERS: Record<MemoryCategory, string> = {
  user_profile: 'Save a profile detail — preferred name, role, or location',
  preferences: 'Set a response style — language, tone, or formatting preference',
  habits_routines: 'Note a recurring routine, schedule, or daily workflow',
  facts: 'Record a key fact, project detail, or important reference',
  corrections: 'Add a permanent correction JARVIS should always follow',
};

const CATEGORY_SELECT_OPTIONS: Array<ClaySelectOption<MemoryCategory>> = [
  { value: 'user_profile', label: 'User Profile' },
  { value: 'preferences', label: 'Preferences' },
  { value: 'habits_routines', label: 'Habits & Routines' },
  { value: 'facts', label: 'Facts' },
  { value: 'corrections', label: 'Corrections' },
];

const PRIORITY_SELECT_OPTIONS: Array<ClaySelectOption<number>> = [
  { value: 5, label: 'Priority 5', badge: 'Core' },
  { value: 4, label: 'Priority 4', badge: 'High' },
  { value: 3, label: 'Priority 3', badge: 'Normal' },
  { value: 2, label: 'Priority 2', badge: 'Low' },
  { value: 1, label: 'Priority 1', badge: 'Note' },
];

export const MemoryBankCard: React.FC<MemoryBankCardProps> = ({
  memories,
  onAddMemory,
  onUpdateMemory,
  onDeleteMemory,
  onClearAll,
  navigationGuides,
  onAddNavigationGuide,
  onUpdateNavigationGuide,
  onDeleteNavigationGuide,
  onClearNavigationGuides,
}) => {
  const [activeTab, setActiveTab] = useState<'memories' | 'navigation'>('memories');
  const [filter, setFilter] = useState<'all' | MemoryCategory>('all');
  const [isAdding, setIsAdding] = useState(false);
  const [newCategory, setNewCategory] = useState<MemoryCategory>('user_profile');
  const [newContent, setNewContent] = useState('');
  const [newImportance, setNewImportance] = useState(5);

  const [editingId, setEditingId] = useState<string | null>(null);
  const [editCategory, setEditCategory] = useState<MemoryCategory>('facts');
  const [editContent, setEditContent] = useState('');
  const [editImportance, setEditImportance] = useState(4);

  const [confirmClear, setConfirmClear] = useState(false);

  const visibleMemories =
    filter === 'all' ? memories : memories.filter((m) => m.category === filter);

  const handleSwitchTab = (nextTab: 'memories' | 'navigation') => {
    if (nextTab === activeTab) return;
    haptics.light();
    setActiveTab(nextTab);
    setIsAdding(false);
    setEditingId(null);
    setConfirmClear(false);
  };

  const handleAddSubmit = (e: React.FormEvent) => {
    e.preventDefault();
    const clean = newContent.trim();
    if (!clean) return;
    haptics.success();
    onAddMemory(newCategory, clean, newImportance);
    setNewContent('');
    setIsAdding(false);
  };

  const startEditing = (item: MemoryItem) => {
    haptics.light();
    setIsAdding(false);
    setEditingId(item.id);
    setEditCategory(item.category);
    setEditContent(item.content);
    setEditImportance(item.importance);
  };

  const cancelEditing = () => {
    haptics.light();
    setEditingId(null);
    setEditContent('');
  };

  const handleEditSubmit = (e: React.FormEvent, id: string) => {
    e.preventDefault();
    const clean = editContent.trim();
    if (!clean) return;
    haptics.success();
    onUpdateMemory(id, {
      category: editCategory,
      content: clean,
      importance: editImportance,
    });
    setEditingId(null);
    setEditContent('');
  };

  return (
    <div className="rounded-3xl clay-card p-4 space-y-3.5">
      <div className="flex items-start justify-between gap-3">
        <div className="flex items-center gap-2.5 min-w-0">
          <div className="w-9 h-9 rounded-2xl clay-inset flex items-center justify-center text-[#C94B30] dark:text-[#F07A5B] shrink-0">
            <Brain size={16} />
          </div>
          <div className="min-w-0">
            <p className="text-sm font-semibold text-[#1F1B18] dark:text-[#F4EEE6]">Memory Bank</p>
            <p className="text-xs text-[#6B6259] dark:text-[#A89C8E] mt-0.5 tabular-nums">
              {memories.length} {memories.length === 1 ? 'memory' : 'memories'} · {navigationGuides.length}{' '}
              {navigationGuides.length === 1 ? 'guide' : 'guides'}
            </p>
          </div>
        </div>

        <motion.button
          type="button"
          whileTap={{ scale: 0.94 }}
          transition={SPRING_SNAPPY}
          onClick={() => {
            haptics.light();
            setEditingId(null);
            setIsAdding((v) => !v);
          }}
          className="min-h-[38px] px-3 rounded-xl clay-btn-soft text-xs font-semibold text-[#1F1B18] dark:text-[#F4EEE6] flex items-center gap-1.5 shrink-0 whitespace-nowrap"
        >
          <motion.span
            animate={{ rotate: isAdding ? 45 : 0 }}
            transition={SPRING_SNAPPY}
            className="flex items-center justify-center"
          >
            <Plus size={14} />
          </motion.span>
          <span>{isAdding ? 'Close' : 'Add'}</span>
        </motion.button>
      </div>

      {/* Unified Section Switcher: Memories vs Learned Navigation */}
      <div className="grid grid-cols-2 gap-1 p-1 rounded-2xl clay-inset" role="tablist" aria-label="Memory Bank sections">
        <button
          type="button"
          role="tab"
          aria-selected={activeTab === 'memories'}
          onClick={() => handleSwitchTab('memories')}
          className={`relative min-h-[36px] px-2.5 rounded-xl text-xs font-semibold flex items-center justify-center gap-1.5 transition-colors ${
            activeTab === 'memories'
              ? 'text-[#1F1B18] dark:text-[#F4EEE6]'
              : 'text-[#6B6259] hover:text-[#1F1B18] dark:text-[#A89C8E] dark:hover:text-[#F4EEE6]'
          }`}
        >
          {activeTab === 'memories' && (
            <motion.span
              layoutId="memory-bank-tab-pill"
              transition={SPRING_SNAPPY}
              className="absolute inset-0 rounded-xl bg-[#FCFBF8] dark:bg-[#2E2722] shadow-sm"
              aria-hidden="true"
            />
          )}
          <span className="relative z-10 flex items-center gap-1.5">
            <Brain size={13} className="text-[#C94B30] dark:text-[#F07A5B]" />
            <span>Memories</span>
            <span className="text-[10px] font-mono tabular-nums opacity-75">
              ({memories.length})
            </span>
          </span>
        </button>

        <button
          type="button"
          role="tab"
          aria-selected={activeTab === 'navigation'}
          onClick={() => handleSwitchTab('navigation')}
          className={`relative min-h-[36px] px-2.5 rounded-xl text-xs font-semibold flex items-center justify-center gap-1.5 transition-colors ${
            activeTab === 'navigation'
              ? 'text-[#1F1B18] dark:text-[#F4EEE6]'
              : 'text-[#6B6259] hover:text-[#1F1B18] dark:text-[#A89C8E] dark:hover:text-[#F4EEE6]'
          }`}
        >
          {activeTab === 'navigation' && (
            <motion.span
              layoutId="memory-bank-tab-pill"
              transition={SPRING_SNAPPY}
              className="absolute inset-0 rounded-xl bg-[#FCFBF8] dark:bg-[#2E2722] shadow-sm"
              aria-hidden="true"
            />
          )}
          <span className="relative z-10 flex items-center gap-1.5">
            <Compass size={13} className="text-[#2C6769] dark:text-[#63BEB9]" />
            <span>Navigation</span>
            <span className="text-[10px] font-mono tabular-nums opacity-75">
              ({navigationGuides.length})
            </span>
          </span>
        </button>
      </div>

      {activeTab === 'navigation' ? (
        <NavigationGuidesPanel
          guides={navigationGuides}
          isAdding={isAdding}
          onSetIsAdding={setIsAdding}
          onAddGuide={onAddNavigationGuide}
          onUpdateGuide={onUpdateNavigationGuide}
          onDeleteGuide={onDeleteNavigationGuide}
          onClearAll={onClearNavigationGuides}
        />
      ) : (
        <>
          {/* Smooth Collapsible Add Memory Form */}
          <AnimatePresence initial={false}>
            {isAdding && (
              <motion.form
                key="add-memory-form"
                initial={{ opacity: 0, height: 0, y: -6 }}
                animate={{ opacity: 1, height: 'auto', y: 0 }}
            exit={{ opacity: 0, height: 0, y: -6 }}
            transition={{ duration: 0.26, ease: EASE_OUT_EXPO }}
            onSubmit={handleAddSubmit}
            className="overflow-hidden"
          >
            <div className="rounded-2xl clay-inset p-3 space-y-2.5">
              <div className="grid grid-cols-2 gap-2">
                <ClaySelect
                  value={newCategory}
                  options={CATEGORY_SELECT_OPTIONS}
                  onChange={setNewCategory}
                  variant="inset"
                  ariaLabel="Memory category"
                />

                <ClaySelect
                  value={newImportance}
                  options={PRIORITY_SELECT_OPTIONS}
                  onChange={setNewImportance}
                  variant="inset"
                  ariaLabel="Memory importance"
                />
              </div>

              <textarea
                value={newContent}
                onChange={(e) => setNewContent(e.target.value)}
                onKeyDown={(e) => {
                  if (e.key === 'Escape') {
                    e.preventDefault();
                    setIsAdding(false);
                  } else if (e.key === 'Enter' && (e.metaKey || e.ctrlKey)) {
                    e.preventDefault();
                    handleAddSubmit(e);
                  }
                }}
                rows={2}
                placeholder={MEMORY_PLACEHOLDERS[newCategory]}
                maxLength={220}
                className="clay-input w-full rounded-xl px-3 py-2 text-xs resize-none leading-relaxed"
              />

              <button
                type="submit"
                disabled={!newContent.trim()}
                className="w-full min-h-[40px] rounded-xl clay-btn-primary text-xs font-semibold flex items-center justify-center gap-1.5 disabled:opacity-50"
              >
                <Check size={14} />
                <span>Save to Memory Bank</span>
              </button>
            </div>
          </motion.form>
        )}
      </AnimatePresence>

      {/* Interactive Category Filter Bar */}
      <div className="flex items-center gap-1.5 overflow-x-auto pb-0.5 no-scrollbar">
        {CATEGORIES.map((cat) => {
          const active = filter === cat.id;
          return (
            <button
              key={cat.id}
              type="button"
              onClick={() => {
                haptics.light();
                setFilter(cat.id);
              }}
              className={`relative min-h-[34px] px-2.5 rounded-xl text-xs font-medium whitespace-nowrap shrink-0 transition-colors ${
                active
                  ? 'text-white'
                  : 'bg-[#EDE7DC]/70 dark:bg-[#2A231E] text-[#5E544B] hover:text-[#1F1B18] dark:text-[#C9BEB0] dark:hover:text-[#F4EEE6]'
              }`}
            >
              {active && (
                <motion.span
                  layoutId="memory-category-pill"
                  transition={SPRING_SNAPPY}
                  className="absolute inset-0 rounded-xl clay-btn-teal"
                  aria-hidden="true"
                />
              )}
              <span className="relative z-10">{cat.label}</span>
            </button>
          );
        })}
      </div>

      {/* Memory Items List with Inline Editing */}
      {visibleMemories.length === 0 ? (
        <motion.div
          initial={{ opacity: 0, y: 4 }}
          animate={{ opacity: 1, y: 0 }}
          transition={{ duration: 0.22, ease: EASE_FLUID }}
        >
          <ClayEmptyState
            compact
            accent="coral"
            icon={<Brain size={15} />}
            title={memories.length === 0 ? 'No memories yet' : 'Nothing in this category'}
            description={
              memories.length === 0
                ? 'Details learned in chat or added manually appear here.'
                : 'Add a memory or view all categories.'
            }
            actionLabel={!isAdding ? 'Add' : undefined}
            actionIcon={<Plus size={12} />}
            onAction={
              !isAdding
                ? () => {
                    setEditingId(null);
                    setIsAdding(true);
                  }
                : undefined
            }
          />
        </motion.div>
      ) : (
        <div className="max-h-60 overflow-y-auto space-y-2 pr-0.5 custom-scrollbar">
          <AnimatePresence initial={false}>
            {visibleMemories.map((item) => {
              const isEditingThis = editingId === item.id;
              return (
                <motion.div
                  key={item.id}
                  initial={{ opacity: 0, y: 6 }}
                  animate={{ opacity: 1, y: 0 }}
                  exit={{ opacity: 0, y: -4 }}
                  transition={{ duration: 0.18, ease: EASE_OUT_EXPO }}
                  className="rounded-2xl clay-surface-soft px-3.5 py-2.5 transform-gpu"
                >
                  {isEditingThis ? (
                    <form
                      onSubmit={(e) => handleEditSubmit(e, item.id)}
                      className="space-y-2.5"
                    >
                      <div className="grid grid-cols-2 gap-2">
                        <ClaySelect
                          value={editCategory}
                          options={CATEGORY_SELECT_OPTIONS}
                          onChange={setEditCategory}
                          variant="inset"
                          ariaLabel="Edit memory category"
                          compact
                        />

                        <ClaySelect
                          value={editImportance}
                          options={PRIORITY_SELECT_OPTIONS}
                          onChange={setEditImportance}
                          variant="inset"
                          ariaLabel="Edit memory priority"
                          compact
                        />
                      </div>

                      <textarea
                        value={editContent}
                        onChange={(e) => setEditContent(e.target.value)}
                        onKeyDown={(e) => {
                          if (e.key === 'Escape') {
                            e.preventDefault();
                            cancelEditing();
                          } else if (e.key === 'Enter' && (e.metaKey || e.ctrlKey)) {
                            e.preventDefault();
                            handleEditSubmit(e, item.id);
                          }
                        }}
                        rows={2}
                        placeholder={MEMORY_PLACEHOLDERS[editCategory]}
                        maxLength={220}
                        aria-label="Edit memory text"
                        autoFocus
                        className="clay-input w-full rounded-xl px-3 py-2 text-xs resize-none leading-relaxed"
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
                          disabled={!editContent.trim()}
                          className="min-h-[34px] px-3.5 rounded-xl clay-btn-primary text-[11px] font-semibold flex items-center gap-1 disabled:opacity-45"
                        >
                          <Check size={12} />
                          <span>Save</span>
                        </button>
                      </div>
                    </form>
                  ) : (
                    <div className="flex items-start justify-between gap-2">
                      <div className="min-w-0 flex-1">
                        <p className="text-[11px] text-[#6B6259] dark:text-[#A89C8E] font-medium">
                          <span>{MEMORY_CATEGORY_LABELS[item.category]}</span>
                          <span aria-hidden="true"> · </span>
                          <span className="font-mono tabular-nums">P{item.importance}/5</span>
                        </p>
                        <p className="text-xs text-[#1F1B18] dark:text-[#F4EEE6] leading-relaxed mt-0.5 break-words">
                          {item.content}
                        </p>
                      </div>

                      <div className="flex items-center gap-0.5 shrink-0">
                        <button
                          type="button"
                          onClick={() => startEditing(item)}
                          aria-label="Edit memory"
                          className="min-h-[36px] min-w-[36px] rounded-xl text-[#7A7066] hover:text-[#1F1B18] hover:bg-[#1F1B18]/[0.06] dark:text-[#A89C8E] dark:hover:text-[#F4EEE6] dark:hover:bg-[#F4EEE6]/[0.08] flex items-center justify-center transition-colors"
                        >
                          <Pencil size={13} />
                        </button>
                        <button
                          type="button"
                          onClick={() => {
                            haptics.light();
                            onDeleteMemory(item.id);
                          }}
                          aria-label="Delete memory"
                          className="min-h-[36px] min-w-[36px] rounded-xl text-[#8A8075] hover:text-[#B93232] hover:bg-[#C93B3B]/10 dark:text-[#9A8E80] dark:hover:text-[#F27D76] dark:hover:bg-[#F27D76]/14 flex items-center justify-center transition-colors"
                        >
                          <Trash2 size={14} />
                        </button>
                      </div>
                    </div>
                  )}
                </motion.div>
              );
            })}
          </AnimatePresence>
        </div>
      )}

      {/* Footer Clear Action */}
      {memories.length > 0 && (
        <div className="pt-1 flex items-center justify-end gap-2">
          {confirmClear ? (
            <div className="flex items-center gap-1.5">
              <button
                type="button"
                onClick={() => setConfirmClear(false)}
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
              Clear All
            </button>
          )}
        </div>
      )}
        </>
      )}
    </div>
  );
};
