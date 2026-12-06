import React, { useEffect, useMemo, useRef, useState } from 'react';
import {
  Search,
  Phone,
  MessageCircle,
  Mail,
  UserPlus,
  Pencil,
  Trash2,
  RefreshCw,
  Building2,
  AlertCircle,
  ShieldAlert,
  Loader2,
  X,
  Users,
  Smartphone,
  ExternalLink,
  Upload,
  Unlink,
} from 'lucide-react';
import { ClayEmptyState } from './ClayEmptyState';
import {
  ContactsTopFrameError,
  deleteLocalContact,
  getLocalContacts,
  getPhoneContactImportMode,
  importContactsFromFile,
  importFromPhoneContactPicker,
  isContactsSynced,
  isEmbeddedIframe,
  saveLocalContact,
  unsyncPhoneContacts,
  type ContactRecord,
  type ContactWriteInput,
} from '../lib/googleContacts';
import { isAndroidDevice } from '../lib/automationBridge';
import {
  getAliasesForContact,
  getStoredContactAliases,
  rankContactsForQuery,
  removeContactAlias,
  type ContactSpokenAlias,
} from '../lib/contactMatcher';
import { haptics } from '../lib/haptics';
import { MobileBottomSheet } from './MobileBottomSheet';

interface GoogleContactsSheetProps {
  isOpen: boolean;
  onClose: () => void;
  initialQuery?: string;
}

type PendingMutation =
  | { kind: 'create'; input: ContactWriteInput }
  | { kind: 'update'; target: ContactRecord; input: ContactWriteInput }
  | { kind: 'delete'; target: ContactRecord }
  | { kind: 'unsync' };

const EMPTY_FORM: ContactWriteInput = {
  givenName: '',
  familyName: '',
  phone: '',
  email: '',
  organization: '',
  jobTitle: '',
};

export const GoogleContactsSheet: React.FC<GoogleContactsSheetProps> = ({
  isOpen,
  onClose,
  initialQuery = '',
}) => {
  const [contacts, setContacts] = useState<ContactRecord[]>(() => getLocalContacts());
  const [hasSynced, setHasSynced] = useState<boolean>(() =>
    isContactsSynced() || getLocalContacts().length > 0
  );
  const [storedAliases, setStoredAliases] = useState<ContactSpokenAlias[]>(() =>
    getStoredContactAliases()
  );
  const [searchQuery, setSearchQuery] = useState(initialQuery);
  const [syncingPhone, setSyncingPhone] = useState(false);
  const [errorMsg, setErrorMsg] = useState<string | null>(null);
  const [statusMsg, setStatusMsg] = useState<string | null>(null);

  const [editorMode, setEditorMode] = useState<'closed' | 'create' | 'edit'>('closed');
  const [editingTarget, setEditingTarget] = useState<ContactRecord | null>(null);
  const [form, setForm] = useState<ContactWriteInput>(EMPTY_FORM);
  const [pendingMutation, setPendingMutation] = useState<PendingMutation | null>(null);
  const [mutating, setMutating] = useState(false);
  const [previewImportHint, setPreviewImportHint] = useState(false);
  const fileInputRef = useRef<HTMLInputElement | null>(null);

  const onAndroid = isAndroidDevice();
  const importMode = useMemo(() => getPhoneContactImportMode(), []);
  const inIframe = useMemo(() => isEmbeddedIframe(), []);
  const isCurrentlySynced = hasSynced || contacts.length > 0;

  useEffect(() => {
    if (isOpen) {
      const localList = getLocalContacts();
      setContacts(localList);
      setHasSynced(isContactsSynced() || localList.length > 0);
      setStoredAliases(getStoredContactAliases());
      if (initialQuery) {
        setSearchQuery(initialQuery);
      }
    }
  }, [isOpen, initialQuery]);

  const triggerFileContactPicker = () => {
    setErrorMsg(null);
    if (inIframe) {
      setPreviewImportHint(true);
    }
    if (fileInputRef.current) {
      fileInputRef.current.value = '';
      fileInputRef.current.click();
    }
  };

  const handleContactFileSelected = async (e: React.ChangeEvent<HTMLInputElement>) => {
    const file = e.target.files?.[0];
    if (!file) return;
    setSyncingPhone(true);
    setErrorMsg(null);
    try {
      const result = await importContactsFromFile(file);
      setContacts(result.contacts);
      setHasSynced(true);
      haptics.success();
      setPreviewImportHint(false);
      setStatusMsg(
        result.imported > 0
          ? `Synced ${result.imported} new contact${result.imported === 1 ? '' : 's'} from ${file.name}.`
          : `All ${result.totalParsed} contact${result.totalParsed === 1 ? '' : 's'} are already synced.`
      );
      window.setTimeout(() => setStatusMsg(null), 3600);
    } catch (err) {
      haptics.error();
      setErrorMsg(
        err instanceof Error ? err.message : 'Could not read contacts from that file.'
      );
    } finally {
      setSyncingPhone(false);
      e.target.value = '';
    }
  };

  const handleSyncOrResyncContacts = async () => {
    haptics.medium();
    setErrorMsg(null);

    if (importMode === 'vcf_file') {
      triggerFileContactPicker();
      return;
    }

    setSyncingPhone(true);
    try {
      const wasAlreadySynced = isCurrentlySynced;
      const result = await importFromPhoneContactPicker();
      setContacts(result.contacts);
      setHasSynced(true);
      haptics.success();
      setStatusMsg(
        wasAlreadySynced
          ? result.imported > 0
            ? `Resynced phonebook · ${result.imported} new contact${result.imported === 1 ? '' : 's'} added (${result.contacts.length} total).`
            : `Resynced phonebook · All ${result.contacts.length} contacts are up to date.`
          : `Synced ${result.contacts.length} contact${result.contacts.length === 1 ? '' : 's'} from your phone.`
      );
      window.setTimeout(() => setStatusMsg(null), 3200);
    } catch (err) {
      if (err instanceof DOMException && err.name === 'AbortError') {
        // User dismissed picker
      } else if (err instanceof ContactsTopFrameError) {
        triggerFileContactPicker();
      } else {
        haptics.error();
        setErrorMsg(
          err instanceof Error ? err.message : 'Could not sync phone contacts.'
        );
      }
    } finally {
      setSyncingPhone(false);
    }
  };

  const handleRemoveAlias = (aliasKey: string) => {
    haptics.light();
    const updated = removeContactAlias(aliasKey);
    setStoredAliases(updated);
  };

  const filteredContacts = useMemo(() => {
    const q = searchQuery.trim();
    if (!q) return contacts;
    return rankContactsForQuery(contacts, q);
  }, [contacts, searchQuery, storedAliases]);

  const openCreateForm = () => {
    haptics.light();
    setEditingTarget(null);
    setForm(EMPTY_FORM);
    setEditorMode('create');
    setErrorMsg(null);
  };

  const openEditForm = (contact: ContactRecord) => {
    haptics.light();
    setEditingTarget(contact);
    setForm({
      givenName: contact.givenName,
      familyName: contact.familyName,
      phone: contact.phones[0]?.value || '',
      email: contact.emails[0]?.value || '',
      organization: contact.organization || '',
      jobTitle: contact.jobTitle || '',
    });
    setEditorMode('edit');
    setErrorMsg(null);
  };

  const handleRequestSave = (e: React.FormEvent) => {
    e.preventDefault();
    if (!form.givenName.trim()) {
      setErrorMsg('First name is required.');
      return;
    }
    haptics.light();
    setErrorMsg(null);
    if (editorMode === 'edit' && editingTarget) {
      setPendingMutation({ kind: 'update', target: editingTarget, input: { ...form } });
    } else {
      setPendingMutation({
        kind: 'create',
        input: { ...form },
      });
    }
  };

  const handleExecuteConfirmedMutation = async () => {
    if (!pendingMutation) return;
    setMutating(true);
    setErrorMsg(null);
    try {
      if (pendingMutation.kind === 'unsync') {
        unsyncPhoneContacts();
        setContacts([]);
        setHasSynced(false);
        setSearchQuery('');
        setStatusMsg('Contacts unsynced. You can tap Sync Contacts anytime to sync again.');
      } else if (pendingMutation.kind === 'create') {
        const created = saveLocalContact(pendingMutation.input);
        const nextList = getLocalContacts();
        setContacts(nextList);
        setHasSynced(true);
        setStatusMsg(`Saved "${created.displayName}" to contacts.`);
      } else if (pendingMutation.kind === 'update') {
        const updated = saveLocalContact(
          pendingMutation.input,
          pendingMutation.target.resourceName
        );
        setContacts(getLocalContacts());
        setStatusMsg(`Updated "${updated.displayName}".`);
      } else if (pendingMutation.kind === 'delete') {
        deleteLocalContact(pendingMutation.target.resourceName);
        const remaining = getLocalContacts();
        setContacts(remaining);
        if (remaining.length === 0) {
          setHasSynced(false);
        }
        setStatusMsg(`Removed "${pendingMutation.target.displayName}" from contacts.`);
      }
      haptics.success();
      setPendingMutation(null);
      setEditorMode('closed');
      setEditingTarget(null);
      window.setTimeout(() => setStatusMsg(null), 3200);
    } catch (err) {
      haptics.error();
      setErrorMsg(err instanceof Error ? err.message : 'Contact action failed.');
      setPendingMutation(null);
    } finally {
      setMutating(false);
    }
  };

  return (
    <MobileBottomSheet
      isOpen={isOpen}
      onClose={onClose}
      title="Contacts"
      subtitle={
        isCurrentlySynced
          ? `${contacts.length} contact${contacts.length === 1 ? '' : 's'} synced for calls & WhatsApp`
          : 'Not synced · Tap Sync Contacts whenever you want'
      }
    >
      <input
        ref={fileInputRef}
        type="file"
        accept=".vcf,.vcard,.csv,text/vcard,text/x-vcard,text/csv"
        onChange={(e) => void handleContactFileSelected(e)}
        className="hidden"
        aria-hidden="true"
      />
      <div className="space-y-3.5">
        {/* Manual Sync / Resync / Unsync Toolbar */}
        {!isCurrentlySynced ? (
          <div className="rounded-3xl clay-card p-4 space-y-3.5">
            <div className="flex items-start gap-3">
              <div className="w-10 h-10 rounded-2xl clay-inset flex items-center justify-center text-[#2C6769] dark:text-[#63BEB9] shrink-0">
                <Users size={19} />
              </div>
              <div className="min-w-0">
                <h3 className="font-display text-sm font-semibold text-[#1F1B18] dark:text-[#F4EEE6]">
                  Sync Phone Contacts When You Choose
                </h3>
                <p className="text-xs text-[#6B6259] dark:text-[#A89C8E] mt-0.5 leading-relaxed">
                  Your contacts are never synced automatically on install. Tap <strong>Sync Contacts</strong> below whenever you want JARVIS to call or WhatsApp people by name.
                </p>
              </div>
            </div>

            {errorMsg && (
              <div className="rounded-2xl bg-[#FDF1EE] dark:bg-[#2F1B18] border border-[#E5B0A4] dark:border-[#6B332C] px-3.5 py-2.5 text-xs text-[#8E2A1C] dark:text-[#F5B4A8] flex items-start gap-2 text-left">
                <AlertCircle size={15} className="shrink-0 mt-0.5 text-[#C94B30] dark:text-[#F07A5B]" />
                <span>{errorMsg}</span>
              </div>
            )}

            {previewImportHint && (
              <div className="rounded-2xl bg-[#F2EFE8] dark:bg-[#28221D] border border-[#1F1B18]/10 dark:border-[#F4EEE6]/12 px-3.5 py-2.5 text-xs text-[#4A4139] dark:text-[#D5C9BC] space-y-2">
                <p className="leading-relaxed">
                  Embedded preview cannot access Chrome’s direct Contact Picker. Select a{' '}
                  <span className="font-mono font-semibold">.vcf</span> or{' '}
                  <span className="font-mono font-semibold">.csv</span> file exported from your phone Contacts app, or open JARVIS in a full browser tab.
                </p>
                <div className="flex items-center gap-2">
                  <button
                    type="button"
                    onClick={triggerFileContactPicker}
                    className="min-h-[34px] px-3 rounded-xl clay-btn-soft text-[11px] font-semibold text-[#1F1B18] dark:text-[#F4EEE6] inline-flex items-center gap-1.5"
                  >
                    <Upload size={12} />
                    <span>Choose .vcf / .csv</span>
                  </button>
                  <a
                    href={typeof window !== 'undefined' ? window.location.href : '/'}
                    target="_blank"
                    rel="noopener noreferrer"
                    className="min-h-[34px] px-3 rounded-xl clay-btn-teal text-[11px] font-semibold inline-flex items-center gap-1.5"
                  >
                    <ExternalLink size={12} />
                    <span>Open Full Tab</span>
                  </a>
                </div>
              </div>
            )}

            <div className="grid grid-cols-1 sm:grid-cols-2 gap-2">
              <button
                type="button"
                disabled={syncingPhone}
                onClick={() => void handleSyncOrResyncContacts()}
                className="min-h-[44px] px-3.5 rounded-2xl clay-btn-teal text-xs font-semibold flex items-center justify-center gap-2 whitespace-nowrap disabled:opacity-60"
              >
                {syncingPhone ? (
                  <Loader2 size={14} className="animate-spin" />
                ) : (
                  <Smartphone size={14} />
                )}
                <span>{syncingPhone ? 'Syncing...' : 'Sync Contacts'}</span>
              </button>
              <button
                type="button"
                onClick={openCreateForm}
                className="min-h-[44px] px-3.5 rounded-2xl clay-btn-soft text-xs font-semibold text-[#1F1B18] dark:text-[#F4EEE6] flex items-center justify-center gap-1.5 whitespace-nowrap"
              >
                <UserPlus size={14} className="text-[#2C6769] dark:text-[#63BEB9]" />
                <span>Add Contact</span>
              </button>
            </div>
          </div>
        ) : (
          <div className="rounded-3xl clay-card p-3.5 space-y-3">
            <div className="flex items-center justify-between gap-2.5">
              <div className="flex items-center gap-2.5 min-w-0">
                <div className="w-9 h-9 rounded-2xl clay-inset flex items-center justify-center text-[#2C6769] dark:text-[#63BEB9] shrink-0">
                  <Smartphone size={16} />
                </div>
                <div className="min-w-0">
                  <p className="text-xs font-semibold text-[#1F1B18] dark:text-[#F4EEE6] truncate">
                    Phone Contacts Synced
                  </p>
                  <p className="text-[11px] text-[#6B6259] dark:text-[#A89C8E] truncate">
                    {contacts.length} contact{contacts.length === 1 ? '' : 's'} available
                  </p>
                </div>
              </div>

              <button
                type="button"
                onClick={openCreateForm}
                aria-label="New contact"
                className="min-h-[36px] px-3 rounded-xl clay-btn-soft text-xs font-semibold text-[#1F1B18] dark:text-[#F4EEE6] flex items-center gap-1.5 shrink-0"
              >
                <UserPlus size={13} className="text-[#2C6769] dark:text-[#63BEB9]" />
                <span>Add</span>
              </button>
            </div>

            <div className="grid grid-cols-2 gap-2">
              <button
                type="button"
                disabled={syncingPhone}
                onClick={() => void handleSyncOrResyncContacts()}
                className="min-h-[40px] px-3 rounded-2xl clay-btn-teal text-xs font-semibold flex items-center justify-center gap-1.5 disabled:opacity-60"
              >
                <RefreshCw size={13} className={syncingPhone ? 'animate-spin' : ''} />
                <span>{syncingPhone ? 'Resyncing...' : 'Resync Contacts'}</span>
              </button>

              <button
                type="button"
                disabled={syncingPhone || mutating}
                onClick={() => {
                  haptics.light();
                  setPendingMutation({ kind: 'unsync' });
                }}
                className="min-h-[40px] px-3 rounded-2xl clay-btn-soft text-xs font-semibold text-[#8E2A1C] dark:text-[#F27D76] flex items-center justify-center gap-1.5 disabled:opacity-60"
              >
                <Unlink size={13} />
                <span>Unsync Contacts</span>
              </button>
            </div>
          </div>
        )}

        {statusMsg && (
          <div className="rounded-2xl bg-[#EAF5F2] dark:bg-[#192F2B] border border-[#A6D3C9] dark:border-[#2F5E56] px-3.5 py-2 text-xs font-medium text-[#1E5950] dark:text-[#84D8CE]">
            {statusMsg}
          </div>
        )}

        {isCurrentlySynced && errorMsg && (
          <div className="rounded-2xl bg-[#FDF1EE] dark:bg-[#2F1B18] border border-[#E5B0A4] dark:border-[#6B332C] px-3.5 py-2.5 text-xs text-[#8E2A1C] dark:text-[#F5B4A8] flex items-start gap-2">
            <AlertCircle size={15} className="shrink-0 mt-0.5 text-[#C94B30] dark:text-[#F07A5B]" />
            <span>{errorMsg}</span>
          </div>
        )}

        {/* Confirmation Banner for Create / Update / Delete / Unsync */}
        {pendingMutation && (
          <div className="rounded-3xl bg-[#FCF5EC] dark:bg-[#2E2318] border border-[#E5B0A4] dark:border-[#6B4230] p-4 space-y-3 shadow-sm">
            <div className="flex items-start gap-2.5">
              <ShieldAlert size={18} className="text-[#C94B30] dark:text-[#F07A5B] shrink-0 mt-0.5" />
              <div className="min-w-0 flex-1 space-y-1">
                <p className="text-xs font-semibold text-[#1F1B18] dark:text-[#F4EEE6]">
                  {pendingMutation.kind === 'unsync'
                    ? 'Unsync all contacts from JARVIS?'
                    : pendingMutation.kind === 'delete'
                      ? `Delete "${pendingMutation.target.displayName}"?`
                      : pendingMutation.kind === 'update'
                        ? `Confirm updating "${pendingMutation.target.displayName}"?`
                        : `Confirm saving "${[
                            pendingMutation.input.givenName,
                            pendingMutation.input.familyName,
                          ]
                            .filter(Boolean)
                            .join(' ')}"?`}
                </p>
                <p className="text-[11px] text-[#6B5A4C] dark:text-[#D1C0AE] leading-relaxed">
                  {pendingMutation.kind === 'unsync'
                    ? 'This will remove synced contacts from JARVIS (your phone contacts remain untouched). You can tap Sync Contacts anytime to sync again.'
                    : pendingMutation.kind === 'delete'
                      ? 'This will remove the contact from your JARVIS synced contacts.'
                      : [
                          pendingMutation.input.nickname &&
                            `Nickname: “${pendingMutation.input.nickname}”`,
                          pendingMutation.input.phone && `Phone: ${pendingMutation.input.phone}`,
                          pendingMutation.input.email && `Email: ${pendingMutation.input.email}`,
                          pendingMutation.input.organization &&
                            `Org: ${pendingMutation.input.organization}`,
                        ]
                          .filter(Boolean)
                          .join(' · ') || 'Name-only contact entry.'}
                </p>
              </div>
            </div>
            <div className="flex items-center gap-2">
              <button
                type="button"
                disabled={mutating}
                onClick={() => void handleExecuteConfirmedMutation()}
                className={`min-h-[40px] px-4 rounded-xl text-xs font-semibold flex items-center gap-1.5 disabled:opacity-60 ${
                  pendingMutation.kind === 'delete' || pendingMutation.kind === 'unsync'
                    ? 'clay-btn-danger'
                    : 'clay-btn-primary'
                }`}
              >
                {mutating ? <Loader2 size={13} className="animate-spin" /> : null}
                <span>
                  {pendingMutation.kind === 'unsync'
                    ? 'Confirm Unsync'
                    : pendingMutation.kind === 'delete'
                      ? 'Confirm Delete'
                      : 'Confirm & Save'}
                </span>
              </button>
              <button
                type="button"
                disabled={mutating}
                onClick={() => {
                  haptics.light();
                  setPendingMutation(null);
                }}
                className="min-h-[40px] px-3.5 rounded-xl clay-btn-soft text-xs font-semibold text-[#5A5148] dark:text-[#C9BEB0]"
              >
                Cancel
              </button>
            </div>
          </div>
        )}

        {/* Create / Edit Contact Form */}
        {editorMode !== 'closed' && (
          <form onSubmit={handleRequestSave} className="rounded-3xl clay-card p-4 space-y-2.5">
            <div className="flex items-center justify-between">
              <p className="text-xs font-semibold text-[#1F1B18] dark:text-[#F4EEE6]">
                {editorMode === 'edit' ? 'Edit Contact & Nickname' : 'New Contact'}
              </p>
              <button
                type="button"
                onClick={() => setEditorMode('closed')}
                aria-label="Close contact form"
                className="p-1 rounded-lg text-[#6B6259] hover:text-[#1F1B18] dark:text-[#A89C8E] dark:hover:text-[#F4EEE6]"
              >
                <X size={15} />
              </button>
            </div>
            <div className="grid grid-cols-2 gap-2">
              <input
                type="text"
                required
                placeholder="First name (required)"
                value={form.givenName}
                onChange={(e) => setForm((f) => ({ ...f, givenName: e.target.value }))}
                className="clay-input min-h-[42px] rounded-xl px-3 text-xs"
              />
              <input
                type="text"
                placeholder="Last name (optional)"
                value={form.familyName || ''}
                onChange={(e) => setForm((f) => ({ ...f, familyName: e.target.value }))}
                className="clay-input min-h-[42px] rounded-xl px-3 text-xs"
              />
            </div>
            <div>
              <input
                type="text"
                placeholder="Nickname you call them (e.g. Bhai, Chotu, Maa, Babu)"
                value={form.nickname || ''}
                onChange={(e) => setForm((f) => ({ ...f, nickname: e.target.value }))}
                className="clay-input w-full min-h-[42px] rounded-xl px-3 text-xs"
              />
              <p className="text-[10px] text-[#7A7066] dark:text-[#9A8E80] mt-1 px-1">
                JARVIS will recognize this nickname when you ask to call or message them (separate multiple nicknames with commas).
              </p>
            </div>
            <div className="grid grid-cols-1 sm:grid-cols-2 gap-2">
              <input
                type="tel"
                placeholder="Phone with country code (+91...)"
                value={form.phone || ''}
                onChange={(e) => setForm((f) => ({ ...f, phone: e.target.value }))}
                className="clay-input min-h-[42px] rounded-xl px-3 text-xs"
              />
              <input
                type="email"
                placeholder="Email address (optional)"
                value={form.email || ''}
                onChange={(e) => setForm((f) => ({ ...f, email: e.target.value }))}
                className="clay-input min-h-[42px] rounded-xl px-3 text-xs"
              />
            </div>
            <input
              type="text"
              placeholder="Organization or relation (optional)"
              value={form.organization || ''}
              onChange={(e) => setForm((f) => ({ ...f, organization: e.target.value }))}
              className="clay-input w-full min-h-[42px] rounded-xl px-3 text-xs"
            />
            <div className="flex items-center justify-end gap-2 pt-1">
              <button
                type="button"
                onClick={() => setEditorMode('closed')}
                className="min-h-[40px] px-3.5 rounded-xl clay-btn-soft text-xs font-semibold text-[#5A5148] dark:text-[#C9BEB0]"
              >
                Cancel
              </button>
              <button
                type="submit"
                className="min-h-[40px] px-4 rounded-xl clay-btn-primary text-xs font-semibold"
              >
                Review &amp; Save
              </button>
            </div>
          </form>
        )}

        {/* Contacts Search & List (shown when synced) */}
        {isCurrentlySynced && (
          <>
            <div className="relative">
              <Search
                size={15}
                className="absolute left-3.5 top-1/2 -translate-y-1/2 text-[#8A8075] dark:text-[#8E8275]"
              />
              <input
                type="search"
                value={searchQuery}
                onChange={(e) => setSearchQuery(e.target.value)}
                placeholder="Search by name, nickname, phone, or email"
                className="clay-input w-full min-h-[44px] rounded-2xl pl-10 pr-4 text-xs"
              />
            </div>

            {filteredContacts.length === 0 ? (
              <ClayEmptyState
                compact
                accent="teal"
                icon={<Users size={16} />}
                title={searchQuery.trim() ? 'No matching contacts' : 'No contacts synced yet'}
                description={
                  searchQuery.trim()
                    ? 'Try another name, nickname, or resync contacts.'
                    : 'Resync phone contacts or add one manually.'
                }
                actionLabel={searchQuery.trim() ? 'Clear Search' : 'Add Contact'}
                onAction={searchQuery.trim() ? () => setSearchQuery('') : openCreateForm}
              />
            ) : (
              <div className="space-y-2 max-h-[50vh] overflow-y-auto pr-0.5 custom-scrollbar">
                {filteredContacts.slice(0, 120).map((contact) => {
                  const primaryPhone = contact.phones[0]?.value || '';
                  const cleanDigits = primaryPhone.replace(/[^\d]/g, '');
                  const waHref = cleanDigits
                    ? onAndroid
                      ? `whatsapp://send?phone=${cleanDigits}`
                      : `https://wa.me/${cleanDigits}`
                    : '';
                  const contactAliases = getAliasesForContact(contact, storedAliases);
                  const showPhoneticBadge =
                    Boolean(searchQuery.trim()) &&
                    (contact.matchKind === 'phonetic' || contact.matchKind === 'fuzzy');

                  return (
                    <div
                      key={contact.resourceName}
                      className="rounded-2xl clay-card px-3.5 py-3 flex items-start justify-between gap-2.5"
                    >
                      <div className="flex items-start gap-2.5 min-w-0 flex-1">
                        {contact.photoUrl ? (
                          <img
                            src={contact.photoUrl}
                            alt={contact.displayName}
                            referrerPolicy="no-referrer"
                            className="w-9 h-9 rounded-full object-cover shrink-0 border border-[#1F1B18]/10 dark:border-[#F4EEE6]/14 mt-0.5"
                          />
                        ) : (
                          <div className="w-9 h-9 rounded-full clay-inset flex items-center justify-center text-xs font-bold text-[#C94B30] dark:text-[#F07A5B] shrink-0 mt-0.5">
                            {contact.displayName.slice(0, 1).toUpperCase()}
                          </div>
                        )}
                        <div className="min-w-0 flex-1 space-y-0.5">
                          <div className="flex items-center gap-1.5 min-w-0 flex-wrap">
                            <p className="text-xs font-semibold text-[#1F1B18] dark:text-[#F4EEE6] truncate">
                              {contact.displayName}
                            </p>
                            {contact.nickname && (
                              <span className="text-[10px] font-semibold px-2 py-0.5 rounded-lg bg-[#C95238]/12 dark:bg-[#E26A4E]/18 text-[#B8432A] dark:text-[#F28C74] shrink-0">
                                “{contact.nickname}”
                              </span>
                            )}
                            {showPhoneticBadge && (
                              <span className="text-[9px] font-medium px-1.5 py-0.5 rounded-md bg-[#2C6769]/12 dark:bg-[#63BEB9]/16 text-[#2C6769] dark:text-[#63BEB9] shrink-0">
                                Sound match
                              </span>
                            )}
                          </div>
                          {primaryPhone && (
                            <p className="text-[11px] font-mono text-[#5A5148] dark:text-[#C9BEB0] truncate">
                              {primaryPhone}
                            </p>
                          )}
                          {contact.emails[0]?.value && (
                            <p className="text-[11px] text-[#6B6259] dark:text-[#A89C8E] truncate flex items-center gap-1">
                              <Mail size={10} className="shrink-0" />
                              <span className="truncate">{contact.emails[0].value}</span>
                            </p>
                          )}
                          {contact.organization && (
                            <p className="text-[10px] text-[#7D7369] dark:text-[#9A8E80] truncate flex items-center gap-1">
                              <Building2 size={10} className="shrink-0" />
                              <span className="truncate">{contact.organization}</span>
                            </p>
                          )}
                          {contactAliases.length > 0 && (
                            <div className="flex flex-wrap items-center gap-1 pt-1">
                              {contactAliases.slice(0, 3).map((alias) => (
                                <span
                                  key={alias.aliasKey}
                                  className="inline-flex items-center gap-1 text-[10px] font-medium px-1.5 py-0.5 rounded-lg clay-inset text-[#5A5148] dark:text-[#C9BEB0]"
                                >
                                  <span>“{alias.spokenLabel}”</span>
                                  <button
                                    type="button"
                                    onClick={() => handleRemoveAlias(alias.aliasKey)}
                                    aria-label={`Remove learned spelling ${alias.spokenLabel}`}
                                    className="w-3.5 h-3.5 rounded-full inline-flex items-center justify-center hover:bg-[#1F1B18]/10 dark:hover:bg-[#F4EEE6]/15 text-[#7A7066] dark:text-[#A89C8E]"
                                  >
                                    <X size={9} />
                                  </button>
                                </span>
                              ))}
                            </div>
                          )}
                        </div>
                      </div>

                      <div className="flex items-center gap-1 shrink-0">
                        {primaryPhone && (
                          <>
                            <a
                              href={`tel:${encodeURIComponent(primaryPhone)}`}
                              onClick={() => haptics.medium()}
                              aria-label={`Call ${contact.displayName}`}
                              className="w-9 h-9 rounded-xl clay-btn-teal flex items-center justify-center"
                            >
                              <Phone size={13} />
                            </a>
                            <a
                              href={waHref}
                              target={onAndroid ? undefined : '_blank'}
                              rel={onAndroid ? undefined : 'noopener noreferrer'}
                              onClick={() => haptics.medium()}
                              aria-label={`WhatsApp ${contact.displayName}`}
                              className="w-9 h-9 rounded-xl clay-btn-soft text-[#1E7A4C] dark:text-[#5DD39E] flex items-center justify-center"
                            >
                              <MessageCircle size={13} />
                            </a>
                          </>
                        )}
                        <button
                          type="button"
                          onClick={() => openEditForm(contact)}
                          aria-label={`Edit ${contact.displayName}`}
                          className="w-9 h-9 rounded-xl clay-btn-soft text-[#5A5148] dark:text-[#C9BEB0] flex items-center justify-center"
                        >
                          <Pencil size={12} />
                        </button>
                        <button
                          type="button"
                          onClick={() => {
                            haptics.light();
                            setPendingMutation({ kind: 'delete', target: contact });
                          }}
                          aria-label={`Delete ${contact.displayName}`}
                          className="w-9 h-9 rounded-xl clay-btn-soft text-[#8E2A1C] dark:text-[#F27D76] flex items-center justify-center"
                        >
                          <Trash2 size={12} />
                        </button>
                      </div>
                    </div>
                  );
                })}
              </div>
            )}
          </>
        )}
      </div>
    </MobileBottomSheet>
  );
};
