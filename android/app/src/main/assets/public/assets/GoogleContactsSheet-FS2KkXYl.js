import { r as reactExports, j as jsxRuntimeExports } from "./vendor-motion-DP5w9-55.js";
import { getLocalContacts, isContactsSynced, getPhoneContactImportMode, isEmbeddedIframe, importContactsFromFile, importFromPhoneContactPicker, ContactsTopFrameError, unsyncPhoneContacts, saveLocalContact, deleteLocalContact } from "./googleContacts-CnkoaqL4.js";
import { ao as getStoredContactAliases, a8 as isAndroidDevice, ap as rankContactsForQuery, aq as MobileBottomSheet, h as haptics, ar as getAliasesForContact, as as removeContactAlias } from "./index-Cb0dRoap.js";
import { U as Users, c as CircleAlert, an as Upload, E as ExternalLink, L as LoaderCircle, x as Smartphone, ao as UserPlus, N as RefreshCw, ap as Unlink, s as ShieldAlert, X, aq as Search, ar as Mail, as as Building2, j as Phone, at as MessageCircle, q as Pencil, T as Trash2 } from "./vendor-icons-DLIY_j40.js";
import "./vendor-firebase-tmRaF8-O.js";
import "./vendor-genai-CH9seXaF.js";
import "./vendor-markdown-Ck1ooA-F.js";
const EMPTY_FORM = {
  givenName: "",
  familyName: "",
  phone: "",
  email: "",
  organization: "",
  jobTitle: ""
};
const GoogleContactsSheet = ({
  isOpen,
  onClose,
  initialQuery = ""
}) => {
  const [contacts, setContacts] = reactExports.useState(() => getLocalContacts());
  const [hasSynced, setHasSynced] = reactExports.useState(
    () => isContactsSynced() || getLocalContacts().length > 0
  );
  const [storedAliases, setStoredAliases] = reactExports.useState(
    () => getStoredContactAliases()
  );
  const [searchQuery, setSearchQuery] = reactExports.useState(initialQuery);
  const [syncingPhone, setSyncingPhone] = reactExports.useState(false);
  const [errorMsg, setErrorMsg] = reactExports.useState(null);
  const [statusMsg, setStatusMsg] = reactExports.useState(null);
  const [editorMode, setEditorMode] = reactExports.useState("closed");
  const [editingTarget, setEditingTarget] = reactExports.useState(null);
  const [form, setForm] = reactExports.useState(EMPTY_FORM);
  const [pendingMutation, setPendingMutation] = reactExports.useState(null);
  const [mutating, setMutating] = reactExports.useState(false);
  const [previewImportHint, setPreviewImportHint] = reactExports.useState(false);
  const fileInputRef = reactExports.useRef(null);
  const onAndroid = isAndroidDevice();
  const importMode = reactExports.useMemo(() => getPhoneContactImportMode(), []);
  const inIframe = reactExports.useMemo(() => isEmbeddedIframe(), []);
  const isCurrentlySynced = hasSynced || contacts.length > 0;
  reactExports.useEffect(() => {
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
      fileInputRef.current.value = "";
      fileInputRef.current.click();
    }
  };
  const handleContactFileSelected = async (e) => {
    var _a;
    const file = (_a = e.target.files) == null ? void 0 : _a[0];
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
        result.imported > 0 ? `Synced ${result.imported} new contact${result.imported === 1 ? "" : "s"} from ${file.name}.` : `All ${result.totalParsed} contact${result.totalParsed === 1 ? "" : "s"} are already synced.`
      );
      window.setTimeout(() => setStatusMsg(null), 3600);
    } catch (err) {
      haptics.error();
      setErrorMsg(
        err instanceof Error ? err.message : "Could not read contacts from that file."
      );
    } finally {
      setSyncingPhone(false);
      e.target.value = "";
    }
  };
  const handleSyncOrResyncContacts = async () => {
    haptics.medium();
    setErrorMsg(null);
    if (importMode === "vcf_file") {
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
        wasAlreadySynced ? result.imported > 0 ? `Resynced phonebook · ${result.imported} new contact${result.imported === 1 ? "" : "s"} added (${result.contacts.length} total).` : `Resynced phonebook · All ${result.contacts.length} contacts are up to date.` : `Synced ${result.contacts.length} contact${result.contacts.length === 1 ? "" : "s"} from your phone.`
      );
      window.setTimeout(() => setStatusMsg(null), 3200);
    } catch (err) {
      if (err instanceof DOMException && err.name === "AbortError") ;
      else if (err instanceof ContactsTopFrameError) {
        triggerFileContactPicker();
      } else {
        haptics.error();
        setErrorMsg(
          err instanceof Error ? err.message : "Could not sync phone contacts."
        );
      }
    } finally {
      setSyncingPhone(false);
    }
  };
  const handleRemoveAlias = (aliasKey) => {
    haptics.light();
    const updated = removeContactAlias(aliasKey);
    setStoredAliases(updated);
  };
  const filteredContacts = reactExports.useMemo(() => {
    const q = searchQuery.trim();
    if (!q) return contacts;
    return rankContactsForQuery(contacts, q);
  }, [contacts, searchQuery, storedAliases]);
  const openCreateForm = () => {
    haptics.light();
    setEditingTarget(null);
    setForm(EMPTY_FORM);
    setEditorMode("create");
    setErrorMsg(null);
  };
  const openEditForm = (contact) => {
    var _a, _b;
    haptics.light();
    setEditingTarget(contact);
    setForm({
      givenName: contact.givenName,
      familyName: contact.familyName,
      phone: ((_a = contact.phones[0]) == null ? void 0 : _a.value) || "",
      email: ((_b = contact.emails[0]) == null ? void 0 : _b.value) || "",
      organization: contact.organization || "",
      jobTitle: contact.jobTitle || ""
    });
    setEditorMode("edit");
    setErrorMsg(null);
  };
  const handleRequestSave = (e) => {
    e.preventDefault();
    if (!form.givenName.trim()) {
      setErrorMsg("First name is required.");
      return;
    }
    haptics.light();
    setErrorMsg(null);
    if (editorMode === "edit" && editingTarget) {
      setPendingMutation({ kind: "update", target: editingTarget, input: { ...form } });
    } else {
      setPendingMutation({
        kind: "create",
        input: { ...form }
      });
    }
  };
  const handleExecuteConfirmedMutation = async () => {
    if (!pendingMutation) return;
    setMutating(true);
    setErrorMsg(null);
    try {
      if (pendingMutation.kind === "unsync") {
        unsyncPhoneContacts();
        setContacts([]);
        setHasSynced(false);
        setSearchQuery("");
        setStatusMsg("Contacts unsynced. You can tap Sync Contacts anytime to sync again.");
      } else if (pendingMutation.kind === "create") {
        const created = saveLocalContact(pendingMutation.input);
        const nextList = getLocalContacts();
        setContacts(nextList);
        setHasSynced(true);
        setStatusMsg(`Saved "${created.displayName}" to contacts.`);
      } else if (pendingMutation.kind === "update") {
        const updated = saveLocalContact(
          pendingMutation.input,
          pendingMutation.target.resourceName
        );
        setContacts(getLocalContacts());
        setStatusMsg(`Updated "${updated.displayName}".`);
      } else if (pendingMutation.kind === "delete") {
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
      setEditorMode("closed");
      setEditingTarget(null);
      window.setTimeout(() => setStatusMsg(null), 3200);
    } catch (err) {
      haptics.error();
      setErrorMsg(err instanceof Error ? err.message : "Contact action failed.");
      setPendingMutation(null);
    } finally {
      setMutating(false);
    }
  };
  return /* @__PURE__ */ jsxRuntimeExports.jsxs(
    MobileBottomSheet,
    {
      isOpen,
      onClose,
      title: "Contacts",
      subtitle: isCurrentlySynced ? `${contacts.length} contact${contacts.length === 1 ? "" : "s"} synced for calls & WhatsApp` : "Not synced · Tap Sync Contacts whenever you want",
      children: [
        /* @__PURE__ */ jsxRuntimeExports.jsx(
          "input",
          {
            ref: fileInputRef,
            type: "file",
            accept: ".vcf,.vcard,.csv,text/vcard,text/x-vcard,text/csv",
            onChange: (e) => void handleContactFileSelected(e),
            className: "hidden",
            "aria-hidden": "true"
          }
        ),
        /* @__PURE__ */ jsxRuntimeExports.jsxs("div", { className: "space-y-3.5", children: [
          !isCurrentlySynced ? /* @__PURE__ */ jsxRuntimeExports.jsxs("div", { className: "rounded-3xl clay-card p-4 space-y-3.5", children: [
            /* @__PURE__ */ jsxRuntimeExports.jsxs("div", { className: "flex items-start gap-3", children: [
              /* @__PURE__ */ jsxRuntimeExports.jsx("div", { className: "w-10 h-10 rounded-2xl clay-inset flex items-center justify-center text-[#2C6769] dark:text-[#63BEB9] shrink-0", children: /* @__PURE__ */ jsxRuntimeExports.jsx(Users, { size: 19 }) }),
              /* @__PURE__ */ jsxRuntimeExports.jsxs("div", { className: "min-w-0", children: [
                /* @__PURE__ */ jsxRuntimeExports.jsx("h3", { className: "font-display text-sm font-semibold text-[#1F1B18] dark:text-[#F4EEE6]", children: "Sync Phone Contacts When You Choose" }),
                /* @__PURE__ */ jsxRuntimeExports.jsxs("p", { className: "text-xs text-[#6B6259] dark:text-[#A89C8E] mt-0.5 leading-relaxed", children: [
                  "Your contacts are never synced automatically on install. Tap ",
                  /* @__PURE__ */ jsxRuntimeExports.jsx("strong", { children: "Sync Contacts" }),
                  " below whenever you want JARVIS to call or WhatsApp people by name."
                ] })
              ] })
            ] }),
            errorMsg && /* @__PURE__ */ jsxRuntimeExports.jsxs("div", { className: "rounded-2xl bg-[#FDF1EE] dark:bg-[#2F1B18] border border-[#E5B0A4] dark:border-[#6B332C] px-3.5 py-2.5 text-xs text-[#8E2A1C] dark:text-[#F5B4A8] flex items-start gap-2 text-left", children: [
              /* @__PURE__ */ jsxRuntimeExports.jsx(CircleAlert, { size: 15, className: "shrink-0 mt-0.5 text-[#C94B30] dark:text-[#F07A5B]" }),
              /* @__PURE__ */ jsxRuntimeExports.jsx("span", { children: errorMsg })
            ] }),
            previewImportHint && /* @__PURE__ */ jsxRuntimeExports.jsxs("div", { className: "rounded-2xl bg-[#F2EFE8] dark:bg-[#28221D] border border-[#1F1B18]/10 dark:border-[#F4EEE6]/12 px-3.5 py-2.5 text-xs text-[#4A4139] dark:text-[#D5C9BC] space-y-2", children: [
              /* @__PURE__ */ jsxRuntimeExports.jsxs("p", { className: "leading-relaxed", children: [
                "Embedded preview cannot access Chrome’s direct Contact Picker. Select a",
                " ",
                /* @__PURE__ */ jsxRuntimeExports.jsx("span", { className: "font-mono font-semibold", children: ".vcf" }),
                " or",
                " ",
                /* @__PURE__ */ jsxRuntimeExports.jsx("span", { className: "font-mono font-semibold", children: ".csv" }),
                " file exported from your phone Contacts app, or open JARVIS in a full browser tab."
              ] }),
              /* @__PURE__ */ jsxRuntimeExports.jsxs("div", { className: "flex items-center gap-2", children: [
                /* @__PURE__ */ jsxRuntimeExports.jsxs(
                  "button",
                  {
                    type: "button",
                    onClick: triggerFileContactPicker,
                    className: "min-h-[34px] px-3 rounded-xl clay-btn-soft text-[11px] font-semibold text-[#1F1B18] dark:text-[#F4EEE6] inline-flex items-center gap-1.5",
                    children: [
                      /* @__PURE__ */ jsxRuntimeExports.jsx(Upload, { size: 12 }),
                      /* @__PURE__ */ jsxRuntimeExports.jsx("span", { children: "Choose .vcf / .csv" })
                    ]
                  }
                ),
                /* @__PURE__ */ jsxRuntimeExports.jsxs(
                  "a",
                  {
                    href: typeof window !== "undefined" ? window.location.href : "/",
                    target: "_blank",
                    rel: "noopener noreferrer",
                    className: "min-h-[34px] px-3 rounded-xl clay-btn-teal text-[11px] font-semibold inline-flex items-center gap-1.5",
                    children: [
                      /* @__PURE__ */ jsxRuntimeExports.jsx(ExternalLink, { size: 12 }),
                      /* @__PURE__ */ jsxRuntimeExports.jsx("span", { children: "Open Full Tab" })
                    ]
                  }
                )
              ] })
            ] }),
            /* @__PURE__ */ jsxRuntimeExports.jsxs("div", { className: "grid grid-cols-1 sm:grid-cols-2 gap-2", children: [
              /* @__PURE__ */ jsxRuntimeExports.jsxs(
                "button",
                {
                  type: "button",
                  disabled: syncingPhone,
                  onClick: () => void handleSyncOrResyncContacts(),
                  className: "min-h-[44px] px-3.5 rounded-2xl clay-btn-teal text-xs font-semibold flex items-center justify-center gap-2 whitespace-nowrap disabled:opacity-60",
                  children: [
                    syncingPhone ? /* @__PURE__ */ jsxRuntimeExports.jsx(LoaderCircle, { size: 14, className: "animate-spin" }) : /* @__PURE__ */ jsxRuntimeExports.jsx(Smartphone, { size: 14 }),
                    /* @__PURE__ */ jsxRuntimeExports.jsx("span", { children: syncingPhone ? "Syncing..." : "Sync Contacts" })
                  ]
                }
              ),
              /* @__PURE__ */ jsxRuntimeExports.jsxs(
                "button",
                {
                  type: "button",
                  onClick: openCreateForm,
                  className: "min-h-[44px] px-3.5 rounded-2xl clay-btn-soft text-xs font-semibold text-[#1F1B18] dark:text-[#F4EEE6] flex items-center justify-center gap-1.5 whitespace-nowrap",
                  children: [
                    /* @__PURE__ */ jsxRuntimeExports.jsx(UserPlus, { size: 14, className: "text-[#2C6769] dark:text-[#63BEB9]" }),
                    /* @__PURE__ */ jsxRuntimeExports.jsx("span", { children: "Add Contact" })
                  ]
                }
              )
            ] })
          ] }) : /* @__PURE__ */ jsxRuntimeExports.jsxs("div", { className: "rounded-3xl clay-card p-3.5 space-y-3", children: [
            /* @__PURE__ */ jsxRuntimeExports.jsxs("div", { className: "flex items-center justify-between gap-2.5", children: [
              /* @__PURE__ */ jsxRuntimeExports.jsxs("div", { className: "flex items-center gap-2.5 min-w-0", children: [
                /* @__PURE__ */ jsxRuntimeExports.jsx("div", { className: "w-9 h-9 rounded-2xl clay-inset flex items-center justify-center text-[#2C6769] dark:text-[#63BEB9] shrink-0", children: /* @__PURE__ */ jsxRuntimeExports.jsx(Smartphone, { size: 16 }) }),
                /* @__PURE__ */ jsxRuntimeExports.jsxs("div", { className: "min-w-0", children: [
                  /* @__PURE__ */ jsxRuntimeExports.jsx("p", { className: "text-xs font-semibold text-[#1F1B18] dark:text-[#F4EEE6] truncate", children: "Phone Contacts Synced" }),
                  /* @__PURE__ */ jsxRuntimeExports.jsxs("p", { className: "text-[11px] text-[#6B6259] dark:text-[#A89C8E] truncate", children: [
                    contacts.length,
                    " contact",
                    contacts.length === 1 ? "" : "s",
                    " available"
                  ] })
                ] })
              ] }),
              /* @__PURE__ */ jsxRuntimeExports.jsxs(
                "button",
                {
                  type: "button",
                  onClick: openCreateForm,
                  "aria-label": "New contact",
                  className: "min-h-[36px] px-3 rounded-xl clay-btn-soft text-xs font-semibold text-[#1F1B18] dark:text-[#F4EEE6] flex items-center gap-1.5 shrink-0",
                  children: [
                    /* @__PURE__ */ jsxRuntimeExports.jsx(UserPlus, { size: 13, className: "text-[#2C6769] dark:text-[#63BEB9]" }),
                    /* @__PURE__ */ jsxRuntimeExports.jsx("span", { children: "Add" })
                  ]
                }
              )
            ] }),
            /* @__PURE__ */ jsxRuntimeExports.jsxs("div", { className: "grid grid-cols-2 gap-2", children: [
              /* @__PURE__ */ jsxRuntimeExports.jsxs(
                "button",
                {
                  type: "button",
                  disabled: syncingPhone,
                  onClick: () => void handleSyncOrResyncContacts(),
                  className: "min-h-[40px] px-3 rounded-2xl clay-btn-teal text-xs font-semibold flex items-center justify-center gap-1.5 disabled:opacity-60",
                  children: [
                    /* @__PURE__ */ jsxRuntimeExports.jsx(RefreshCw, { size: 13, className: syncingPhone ? "animate-spin" : "" }),
                    /* @__PURE__ */ jsxRuntimeExports.jsx("span", { children: syncingPhone ? "Resyncing..." : "Resync Contacts" })
                  ]
                }
              ),
              /* @__PURE__ */ jsxRuntimeExports.jsxs(
                "button",
                {
                  type: "button",
                  disabled: syncingPhone || mutating,
                  onClick: () => {
                    haptics.light();
                    setPendingMutation({ kind: "unsync" });
                  },
                  className: "min-h-[40px] px-3 rounded-2xl clay-btn-soft text-xs font-semibold text-[#8E2A1C] dark:text-[#F27D76] flex items-center justify-center gap-1.5 disabled:opacity-60",
                  children: [
                    /* @__PURE__ */ jsxRuntimeExports.jsx(Unlink, { size: 13 }),
                    /* @__PURE__ */ jsxRuntimeExports.jsx("span", { children: "Unsync Contacts" })
                  ]
                }
              )
            ] })
          ] }),
          statusMsg && /* @__PURE__ */ jsxRuntimeExports.jsx("div", { className: "rounded-2xl bg-[#EAF5F2] dark:bg-[#192F2B] border border-[#A6D3C9] dark:border-[#2F5E56] px-3.5 py-2 text-xs font-medium text-[#1E5950] dark:text-[#84D8CE]", children: statusMsg }),
          isCurrentlySynced && errorMsg && /* @__PURE__ */ jsxRuntimeExports.jsxs("div", { className: "rounded-2xl bg-[#FDF1EE] dark:bg-[#2F1B18] border border-[#E5B0A4] dark:border-[#6B332C] px-3.5 py-2.5 text-xs text-[#8E2A1C] dark:text-[#F5B4A8] flex items-start gap-2", children: [
            /* @__PURE__ */ jsxRuntimeExports.jsx(CircleAlert, { size: 15, className: "shrink-0 mt-0.5 text-[#C94B30] dark:text-[#F07A5B]" }),
            /* @__PURE__ */ jsxRuntimeExports.jsx("span", { children: errorMsg })
          ] }),
          pendingMutation && /* @__PURE__ */ jsxRuntimeExports.jsxs("div", { className: "rounded-3xl bg-[#FCF5EC] dark:bg-[#2E2318] border border-[#E5B0A4] dark:border-[#6B4230] p-4 space-y-3 shadow-sm", children: [
            /* @__PURE__ */ jsxRuntimeExports.jsxs("div", { className: "flex items-start gap-2.5", children: [
              /* @__PURE__ */ jsxRuntimeExports.jsx(ShieldAlert, { size: 18, className: "text-[#C94B30] dark:text-[#F07A5B] shrink-0 mt-0.5" }),
              /* @__PURE__ */ jsxRuntimeExports.jsxs("div", { className: "min-w-0 flex-1 space-y-1", children: [
                /* @__PURE__ */ jsxRuntimeExports.jsx("p", { className: "text-xs font-semibold text-[#1F1B18] dark:text-[#F4EEE6]", children: pendingMutation.kind === "unsync" ? "Unsync all contacts from JARVIS?" : pendingMutation.kind === "delete" ? `Delete "${pendingMutation.target.displayName}"?` : pendingMutation.kind === "update" ? `Confirm updating "${pendingMutation.target.displayName}"?` : `Confirm saving "${[
                  pendingMutation.input.givenName,
                  pendingMutation.input.familyName
                ].filter(Boolean).join(" ")}"?` }),
                /* @__PURE__ */ jsxRuntimeExports.jsx("p", { className: "text-[11px] text-[#6B5A4C] dark:text-[#D1C0AE] leading-relaxed", children: pendingMutation.kind === "unsync" ? "This will remove synced contacts from JARVIS (your phone contacts remain untouched). You can tap Sync Contacts anytime to sync again." : pendingMutation.kind === "delete" ? "This will remove the contact from your JARVIS synced contacts." : [
                  pendingMutation.input.nickname && `Nickname: “${pendingMutation.input.nickname}”`,
                  pendingMutation.input.phone && `Phone: ${pendingMutation.input.phone}`,
                  pendingMutation.input.email && `Email: ${pendingMutation.input.email}`,
                  pendingMutation.input.organization && `Org: ${pendingMutation.input.organization}`
                ].filter(Boolean).join(" · ") || "Name-only contact entry." })
              ] })
            ] }),
            /* @__PURE__ */ jsxRuntimeExports.jsxs("div", { className: "flex items-center gap-2", children: [
              /* @__PURE__ */ jsxRuntimeExports.jsxs(
                "button",
                {
                  type: "button",
                  disabled: mutating,
                  onClick: () => void handleExecuteConfirmedMutation(),
                  className: `min-h-[40px] px-4 rounded-xl text-xs font-semibold flex items-center gap-1.5 disabled:opacity-60 ${pendingMutation.kind === "delete" || pendingMutation.kind === "unsync" ? "clay-btn-danger" : "clay-btn-primary"}`,
                  children: [
                    mutating ? /* @__PURE__ */ jsxRuntimeExports.jsx(LoaderCircle, { size: 13, className: "animate-spin" }) : null,
                    /* @__PURE__ */ jsxRuntimeExports.jsx("span", { children: pendingMutation.kind === "unsync" ? "Confirm Unsync" : pendingMutation.kind === "delete" ? "Confirm Delete" : "Confirm & Save" })
                  ]
                }
              ),
              /* @__PURE__ */ jsxRuntimeExports.jsx(
                "button",
                {
                  type: "button",
                  disabled: mutating,
                  onClick: () => {
                    haptics.light();
                    setPendingMutation(null);
                  },
                  className: "min-h-[40px] px-3.5 rounded-xl clay-btn-soft text-xs font-semibold text-[#5A5148] dark:text-[#C9BEB0]",
                  children: "Cancel"
                }
              )
            ] })
          ] }),
          editorMode !== "closed" && /* @__PURE__ */ jsxRuntimeExports.jsxs("form", { onSubmit: handleRequestSave, className: "rounded-3xl clay-card p-4 space-y-2.5", children: [
            /* @__PURE__ */ jsxRuntimeExports.jsxs("div", { className: "flex items-center justify-between", children: [
              /* @__PURE__ */ jsxRuntimeExports.jsx("p", { className: "text-xs font-semibold text-[#1F1B18] dark:text-[#F4EEE6]", children: editorMode === "edit" ? "Edit Contact & Nickname" : "New Contact" }),
              /* @__PURE__ */ jsxRuntimeExports.jsx(
                "button",
                {
                  type: "button",
                  onClick: () => setEditorMode("closed"),
                  "aria-label": "Close contact form",
                  className: "p-1 rounded-lg text-[#6B6259] hover:text-[#1F1B18] dark:text-[#A89C8E] dark:hover:text-[#F4EEE6]",
                  children: /* @__PURE__ */ jsxRuntimeExports.jsx(X, { size: 15 })
                }
              )
            ] }),
            /* @__PURE__ */ jsxRuntimeExports.jsxs("div", { className: "grid grid-cols-2 gap-2", children: [
              /* @__PURE__ */ jsxRuntimeExports.jsx(
                "input",
                {
                  type: "text",
                  required: true,
                  placeholder: "First name (required)",
                  value: form.givenName,
                  onChange: (e) => setForm((f) => ({ ...f, givenName: e.target.value })),
                  className: "min-h-[42px] rounded-xl clay-inset px-3 text-xs text-[#1F1B18] dark:text-[#F4EEE6] placeholder:text-[#8A8075] dark:placeholder:text-[#8E8275] outline-none"
                }
              ),
              /* @__PURE__ */ jsxRuntimeExports.jsx(
                "input",
                {
                  type: "text",
                  placeholder: "Last name (optional)",
                  value: form.familyName || "",
                  onChange: (e) => setForm((f) => ({ ...f, familyName: e.target.value })),
                  className: "min-h-[42px] rounded-xl clay-inset px-3 text-xs text-[#1F1B18] dark:text-[#F4EEE6] placeholder:text-[#8A8075] dark:placeholder:text-[#8E8275] outline-none"
                }
              )
            ] }),
            /* @__PURE__ */ jsxRuntimeExports.jsxs("div", { children: [
              /* @__PURE__ */ jsxRuntimeExports.jsx(
                "input",
                {
                  type: "text",
                  placeholder: "Nickname you call them (e.g. Bhai, Chotu, Maa, Babu)",
                  value: form.nickname || "",
                  onChange: (e) => setForm((f) => ({ ...f, nickname: e.target.value })),
                  className: "w-full min-h-[42px] rounded-xl clay-inset px-3 text-xs text-[#1F1B18] dark:text-[#F4EEE6] placeholder:text-[#8A8075] dark:placeholder:text-[#8E8275] outline-none"
                }
              ),
              /* @__PURE__ */ jsxRuntimeExports.jsx("p", { className: "text-[10px] text-[#7A7066] dark:text-[#9A8E80] mt-1 px-1", children: "JARVIS will recognize this nickname when you ask to call or message them (separate multiple nicknames with commas)." })
            ] }),
            /* @__PURE__ */ jsxRuntimeExports.jsxs("div", { className: "grid grid-cols-1 sm:grid-cols-2 gap-2", children: [
              /* @__PURE__ */ jsxRuntimeExports.jsx(
                "input",
                {
                  type: "tel",
                  placeholder: "Phone with country code (+91...)",
                  value: form.phone || "",
                  onChange: (e) => setForm((f) => ({ ...f, phone: e.target.value })),
                  className: "min-h-[42px] rounded-xl clay-inset px-3 text-xs text-[#1F1B18] dark:text-[#F4EEE6] placeholder:text-[#8A8075] dark:placeholder:text-[#8E8275] outline-none"
                }
              ),
              /* @__PURE__ */ jsxRuntimeExports.jsx(
                "input",
                {
                  type: "email",
                  placeholder: "Email address (optional)",
                  value: form.email || "",
                  onChange: (e) => setForm((f) => ({ ...f, email: e.target.value })),
                  className: "min-h-[42px] rounded-xl clay-inset px-3 text-xs text-[#1F1B18] dark:text-[#F4EEE6] placeholder:text-[#8A8075] dark:placeholder:text-[#8E8275] outline-none"
                }
              )
            ] }),
            /* @__PURE__ */ jsxRuntimeExports.jsx(
              "input",
              {
                type: "text",
                placeholder: "Organization or relation (optional)",
                value: form.organization || "",
                onChange: (e) => setForm((f) => ({ ...f, organization: e.target.value })),
                className: "w-full min-h-[42px] rounded-xl clay-inset px-3 text-xs text-[#1F1B18] dark:text-[#F4EEE6] placeholder:text-[#8A8075] dark:placeholder:text-[#8E8275] outline-none"
              }
            ),
            /* @__PURE__ */ jsxRuntimeExports.jsxs("div", { className: "flex items-center justify-end gap-2 pt-1", children: [
              /* @__PURE__ */ jsxRuntimeExports.jsx(
                "button",
                {
                  type: "button",
                  onClick: () => setEditorMode("closed"),
                  className: "min-h-[40px] px-3.5 rounded-xl clay-btn-soft text-xs font-semibold text-[#5A5148] dark:text-[#C9BEB0]",
                  children: "Cancel"
                }
              ),
              /* @__PURE__ */ jsxRuntimeExports.jsx(
                "button",
                {
                  type: "submit",
                  className: "min-h-[40px] px-4 rounded-xl clay-btn-primary text-xs font-semibold",
                  children: "Review & Save"
                }
              )
            ] })
          ] }),
          isCurrentlySynced && /* @__PURE__ */ jsxRuntimeExports.jsxs(jsxRuntimeExports.Fragment, { children: [
            /* @__PURE__ */ jsxRuntimeExports.jsxs("div", { className: "relative", children: [
              /* @__PURE__ */ jsxRuntimeExports.jsx(
                Search,
                {
                  size: 15,
                  className: "absolute left-3.5 top-1/2 -translate-y-1/2 text-[#8A8075] dark:text-[#8E8275]"
                }
              ),
              /* @__PURE__ */ jsxRuntimeExports.jsx(
                "input",
                {
                  type: "search",
                  value: searchQuery,
                  onChange: (e) => setSearchQuery(e.target.value),
                  placeholder: "Search by name, nickname, phone, or email",
                  className: "w-full min-h-[44px] rounded-2xl clay-inset pl-10 pr-4 text-xs text-[#1F1B18] dark:text-[#F4EEE6] placeholder-[#8A8075] dark:placeholder-[#8E8275] outline-none"
                }
              )
            ] }),
            filteredContacts.length === 0 ? /* @__PURE__ */ jsxRuntimeExports.jsxs("div", { className: "py-8 text-center rounded-3xl clay-inset px-4", children: [
              /* @__PURE__ */ jsxRuntimeExports.jsx("p", { className: "text-xs font-semibold text-[#1F1B18] dark:text-[#F4EEE6]", children: searchQuery.trim() ? "No matching contacts found" : "No contacts synced yet" }),
              /* @__PURE__ */ jsxRuntimeExports.jsx("p", { className: "text-[11px] text-[#6B6259] dark:text-[#A89C8E] mt-1", children: searchQuery.trim() ? "Try another name, nickname, or tap Resync Contacts above." : "Tap Resync Contacts or Add above." })
            ] }) : /* @__PURE__ */ jsxRuntimeExports.jsx("div", { className: "space-y-2 max-h-[50vh] overflow-y-auto pr-0.5 custom-scrollbar", children: filteredContacts.slice(0, 120).map((contact) => {
              var _a, _b;
              const primaryPhone = ((_a = contact.phones[0]) == null ? void 0 : _a.value) || "";
              const cleanDigits = primaryPhone.replace(/[^\d]/g, "");
              const waHref = cleanDigits ? onAndroid ? `whatsapp://send?phone=${cleanDigits}` : `https://wa.me/${cleanDigits}` : "";
              const contactAliases = getAliasesForContact(contact, storedAliases);
              const showPhoneticBadge = Boolean(searchQuery.trim()) && (contact.matchKind === "phonetic" || contact.matchKind === "fuzzy");
              return /* @__PURE__ */ jsxRuntimeExports.jsxs(
                "div",
                {
                  className: "rounded-2xl clay-card px-3.5 py-3 flex items-start justify-between gap-2.5",
                  children: [
                    /* @__PURE__ */ jsxRuntimeExports.jsxs("div", { className: "flex items-start gap-2.5 min-w-0 flex-1", children: [
                      contact.photoUrl ? /* @__PURE__ */ jsxRuntimeExports.jsx(
                        "img",
                        {
                          src: contact.photoUrl,
                          alt: contact.displayName,
                          referrerPolicy: "no-referrer",
                          className: "w-9 h-9 rounded-full object-cover shrink-0 border border-[#1F1B18]/10 dark:border-[#F4EEE6]/14 mt-0.5"
                        }
                      ) : /* @__PURE__ */ jsxRuntimeExports.jsx("div", { className: "w-9 h-9 rounded-full clay-inset flex items-center justify-center text-xs font-bold text-[#C94B30] dark:text-[#F07A5B] shrink-0 mt-0.5", children: contact.displayName.slice(0, 1).toUpperCase() }),
                      /* @__PURE__ */ jsxRuntimeExports.jsxs("div", { className: "min-w-0 flex-1 space-y-0.5", children: [
                        /* @__PURE__ */ jsxRuntimeExports.jsxs("div", { className: "flex items-center gap-1.5 min-w-0 flex-wrap", children: [
                          /* @__PURE__ */ jsxRuntimeExports.jsx("p", { className: "text-xs font-semibold text-[#1F1B18] dark:text-[#F4EEE6] truncate", children: contact.displayName }),
                          contact.nickname && /* @__PURE__ */ jsxRuntimeExports.jsxs("span", { className: "text-[10px] font-semibold px-2 py-0.5 rounded-lg bg-[#C95238]/12 dark:bg-[#E26A4E]/18 text-[#B8432A] dark:text-[#F28C74] shrink-0", children: [
                            "“",
                            contact.nickname,
                            "”"
                          ] }),
                          showPhoneticBadge && /* @__PURE__ */ jsxRuntimeExports.jsx("span", { className: "text-[9px] font-medium px-1.5 py-0.5 rounded-md bg-[#2C6769]/12 dark:bg-[#63BEB9]/16 text-[#2C6769] dark:text-[#63BEB9] shrink-0", children: "Sound match" })
                        ] }),
                        primaryPhone && /* @__PURE__ */ jsxRuntimeExports.jsx("p", { className: "text-[11px] font-mono text-[#5A5148] dark:text-[#C9BEB0] truncate", children: primaryPhone }),
                        ((_b = contact.emails[0]) == null ? void 0 : _b.value) && /* @__PURE__ */ jsxRuntimeExports.jsxs("p", { className: "text-[11px] text-[#6B6259] dark:text-[#A89C8E] truncate flex items-center gap-1", children: [
                          /* @__PURE__ */ jsxRuntimeExports.jsx(Mail, { size: 10, className: "shrink-0" }),
                          /* @__PURE__ */ jsxRuntimeExports.jsx("span", { className: "truncate", children: contact.emails[0].value })
                        ] }),
                        contact.organization && /* @__PURE__ */ jsxRuntimeExports.jsxs("p", { className: "text-[10px] text-[#7D7369] dark:text-[#9A8E80] truncate flex items-center gap-1", children: [
                          /* @__PURE__ */ jsxRuntimeExports.jsx(Building2, { size: 10, className: "shrink-0" }),
                          /* @__PURE__ */ jsxRuntimeExports.jsx("span", { className: "truncate", children: contact.organization })
                        ] }),
                        contactAliases.length > 0 && /* @__PURE__ */ jsxRuntimeExports.jsx("div", { className: "flex flex-wrap items-center gap-1 pt-1", children: contactAliases.slice(0, 3).map((alias) => /* @__PURE__ */ jsxRuntimeExports.jsxs(
                          "span",
                          {
                            className: "inline-flex items-center gap-1 text-[10px] font-medium px-1.5 py-0.5 rounded-lg clay-inset text-[#5A5148] dark:text-[#C9BEB0]",
                            children: [
                              /* @__PURE__ */ jsxRuntimeExports.jsxs("span", { children: [
                                "“",
                                alias.spokenLabel,
                                "”"
                              ] }),
                              /* @__PURE__ */ jsxRuntimeExports.jsx(
                                "button",
                                {
                                  type: "button",
                                  onClick: () => handleRemoveAlias(alias.aliasKey),
                                  "aria-label": `Remove learned spelling ${alias.spokenLabel}`,
                                  className: "w-3.5 h-3.5 rounded-full inline-flex items-center justify-center hover:bg-[#1F1B18]/10 dark:hover:bg-[#F4EEE6]/15 text-[#7A7066] dark:text-[#A89C8E]",
                                  children: /* @__PURE__ */ jsxRuntimeExports.jsx(X, { size: 9 })
                                }
                              )
                            ]
                          },
                          alias.aliasKey
                        )) })
                      ] })
                    ] }),
                    /* @__PURE__ */ jsxRuntimeExports.jsxs("div", { className: "flex items-center gap-1 shrink-0", children: [
                      primaryPhone && /* @__PURE__ */ jsxRuntimeExports.jsxs(jsxRuntimeExports.Fragment, { children: [
                        /* @__PURE__ */ jsxRuntimeExports.jsx(
                          "a",
                          {
                            href: `tel:${encodeURIComponent(primaryPhone)}`,
                            onClick: () => haptics.medium(),
                            "aria-label": `Call ${contact.displayName}`,
                            className: "w-9 h-9 rounded-xl clay-btn-teal flex items-center justify-center",
                            children: /* @__PURE__ */ jsxRuntimeExports.jsx(Phone, { size: 13 })
                          }
                        ),
                        /* @__PURE__ */ jsxRuntimeExports.jsx(
                          "a",
                          {
                            href: waHref,
                            target: onAndroid ? void 0 : "_blank",
                            rel: onAndroid ? void 0 : "noopener noreferrer",
                            onClick: () => haptics.medium(),
                            "aria-label": `WhatsApp ${contact.displayName}`,
                            className: "w-9 h-9 rounded-xl clay-btn-soft text-[#1E7A4C] dark:text-[#5DD39E] flex items-center justify-center",
                            children: /* @__PURE__ */ jsxRuntimeExports.jsx(MessageCircle, { size: 13 })
                          }
                        )
                      ] }),
                      /* @__PURE__ */ jsxRuntimeExports.jsx(
                        "button",
                        {
                          type: "button",
                          onClick: () => openEditForm(contact),
                          "aria-label": `Edit ${contact.displayName}`,
                          className: "w-9 h-9 rounded-xl clay-btn-soft text-[#5A5148] dark:text-[#C9BEB0] flex items-center justify-center",
                          children: /* @__PURE__ */ jsxRuntimeExports.jsx(Pencil, { size: 12 })
                        }
                      ),
                      /* @__PURE__ */ jsxRuntimeExports.jsx(
                        "button",
                        {
                          type: "button",
                          onClick: () => {
                            haptics.light();
                            setPendingMutation({ kind: "delete", target: contact });
                          },
                          "aria-label": `Delete ${contact.displayName}`,
                          className: "w-9 h-9 rounded-xl clay-btn-soft text-[#8E2A1C] dark:text-[#F27D76] flex items-center justify-center",
                          children: /* @__PURE__ */ jsxRuntimeExports.jsx(Trash2, { size: 12 })
                        }
                      )
                    ] })
                  ]
                },
                contact.resourceName
              );
            }) })
          ] })
        ] })
      ]
    }
  );
};
export {
  GoogleContactsSheet
};
