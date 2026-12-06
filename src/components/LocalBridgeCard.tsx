import React, { useEffect, useMemo, useState } from 'react';
import {
  Terminal,
  CheckCircle2,
  AlertCircle,
  Loader2,
  Download,
  Eye,
  EyeOff,
  ChevronDown,
  ChevronUp,
  Check,
  Copy,
  Wifi,
  Laptop,
  FileCode2,
} from 'lucide-react';
import {
  DEFAULT_LOCAL_BRIDGE_URL,
  getBridgeToken,
  getBridgeUrl,
  isAndroidDevice,
  normalizeBridgeUrl,
  setBridgeToken,
  setBridgeUrl,
  testLocalBridgeHealth,
  type BridgeHealthResult,
} from '../lib/automationBridge';
import {
  buildOneLinePowerShellCommand,
  buildPowerShellInstallerContent,
  resolveInstallerOrigin,
} from '../lib/pcInstallerScript';
import { haptics } from '../lib/haptics';

export const LocalBridgeCard: React.FC = () => {
  const isAndroid = isAndroidDevice();
  const [urlInput, setUrlInput] = useState<string>(() => getBridgeUrl());
  const [tokenInput, setTokenInput] = useState<string>(() => getBridgeToken());
  const [showToken, setShowToken] = useState(false);
  const [localOnlySetup, setLocalOnlySetup] = useState(false);
  const [showSetupBox, setShowSetupBox] = useState<boolean>(() => !isAndroid);
  const [showAdvanced, setShowAdvanced] = useState(false);
  const [saveMessage, setSaveMessage] = useState<string | null>(null);
  const [saveError, setSaveError] = useState<string | null>(null);
  const [testing, setTesting] = useState(false);
  const [copiedCmd, setCopiedCmd] = useState(false);
  const [copiedUniversalUrl, setCopiedUniversalUrl] = useState(false);
  const [downloadingPs1, setDownloadingPs1] = useState(false);
  const [health, setHealth] = useState<BridgeHealthResult | null>(null);

  const oneLineCommand = useMemo(
    () => buildOneLinePowerShellCommand({ localOnly: localOnlySetup }),
    [localOnlySetup]
  );

  // Silently check bridge status on mount when running on desktop PC
  useEffect(() => {
    if (isAndroid) return;
    let active = true;
    void testLocalBridgeHealth(getBridgeUrl(), getBridgeToken()).then((res) => {
      if (active && res.online) {
        setHealth(res);
      }
    });
    return () => {
      active = false;
    };
  }, [isAndroid]);

  const handleSave = () => {
    const res = setBridgeUrl(urlInput);
    if (!res.ok) {
      haptics.error();
      setSaveError(res.error || 'Enter a valid PC Bridge address.');
      setSaveMessage(null);
      return;
    }
    setBridgeToken(tokenInput);
    setUrlInput(res.value);
    setSaveError(null);
    setSaveMessage('PC Bridge settings saved.');
    haptics.success();
    window.setTimeout(() => setSaveMessage(null), 2200);
  };

  const handleTest = async () => {
    haptics.light();
    setTesting(true);
    setSaveError(null);
    setSaveMessage(null);

    const normalized = normalizeBridgeUrl(urlInput);
    if (!normalized.ok) {
      setTesting(false);
      haptics.error();
      setSaveError(normalized.error || 'Enter a valid PC Bridge address.');
      return;
    }
    setUrlInput(normalized.value);

    const result = await testLocalBridgeHealth(normalized.value, tokenInput, { forceFresh: true });
    setHealth(result);
    setTesting(false);

    if (result.online) {
      // Auto-save verified URL & token immediately on successful connection
      setBridgeUrl(result.normalizedUrl || normalized.value);
      setBridgeToken(tokenInput);
      setSaveMessage('Connected & saved.');
      haptics.success();
      window.setTimeout(() => setSaveMessage(null), 2400);
    } else {
      haptics.error();
    }
  };

  const copyText = (text: string, onDone: () => void) => {
    if (navigator.clipboard?.writeText) {
      void navigator.clipboard.writeText(text).then(() => {
        haptics.light();
        onDone();
      });
      return;
    }
    try {
      const ta = document.createElement('textarea');
      ta.value = text;
      ta.style.position = 'fixed';
      ta.style.opacity = '0';
      document.body.appendChild(ta);
      ta.select();
      document.execCommand('copy');
      document.body.removeChild(ta);
      haptics.light();
      onDone();
    } catch {
      // ignore clipboard fallback errors
    }
  };

  const handleCopyOneLineCommand = () => {
    copyText(oneLineCommand, () => {
      setCopiedCmd(true);
      window.setTimeout(() => setCopiedCmd(false), 2000);
    });
  };

  const handleDownloadStandaloneInstaller = async () => {
    if (downloadingPs1) return;
    setDownloadingPs1(true);
    haptics.medium();
    try {
      const { JARVIS_OS_BRIDGE_PYTHON_SCRIPT } = await import('../lib/pcBridgeScript');
      const ps1Content = buildPowerShellInstallerContent({
        sourceBaseUrl: resolveInstallerOrigin(),
        localOnlyDefault: localOnlySetup,
        embeddedBridgePython: JARVIS_OS_BRIDGE_PYTHON_SCRIPT,
      });
      const blob = new Blob([ps1Content], { type: 'text/plain;charset=utf-8' });
      const url = URL.createObjectURL(blob);
      const a = document.createElement('a');
      a.href = url;
      a.download = 'setup-jarvis-pc.ps1';
      document.body.appendChild(a);
      a.click();
      document.body.removeChild(a);
      URL.revokeObjectURL(url);
    } finally {
      setDownloadingPs1(false);
    }
  };

  const handleDownloadRawPythonScript = async () => {
    haptics.light();
    const { JARVIS_OS_BRIDGE_PYTHON_SCRIPT } = await import('../lib/pcBridgeScript');
    const blob = new Blob([JARVIS_OS_BRIDGE_PYTHON_SCRIPT], { type: 'text/x-python;charset=utf-8' });
    const url = URL.createObjectURL(blob);
    const a = document.createElement('a');
    a.href = url;
    a.download = 'jarvis_os_bridge.py';
    document.body.appendChild(a);
    a.click();
    document.body.removeChild(a);
    URL.revokeObjectURL(url);
  };

  const capabilityTags = health?.online
    ? [
        health.capabilities?.screenVision !== false ? 'Screen Vision' : null,
        health.capabilities?.windowControl !== false ? 'Windows' : null,
        health.capabilities?.mouseKeyboard !== false ? 'Input' : null,
        health.capabilities?.audioControl !== false ? 'Audio' : null,
        health.capabilities?.brightnessControl ? 'Brightness' : null,
        health.mcpEnabled ? 'MCP' : null,
      ].filter((v): v is string => Boolean(v))
    : [];

  const routeBadgeLabel =
    health?.routeMode === 'same_pc_loopback'
      ? 'Same-PC Direct'
      : health?.routeMode === 'native_android_lan'
        ? 'Wi-Fi Native'
        : 'Direct';

  return (
    <div className="rounded-3xl clay-card p-4 space-y-3.5">
      {/* Header */}
      <div className="flex items-center justify-between gap-3">
        <div className="flex items-center gap-2.5 min-w-0">
          <div className="w-9 h-9 rounded-2xl clay-inset flex items-center justify-center text-[#2C6769] dark:text-[#63BEB9] shrink-0">
            <Terminal size={16} />
          </div>
          <div className="min-w-0">
            <p className="text-sm font-semibold text-[#1F1B18] dark:text-[#F4EEE6] truncate">
              Desktop PC Automation
            </p>
            <p className="text-xs text-[#6B6259] dark:text-[#A89C8E] truncate">
              {health?.online
                ? `Connected · v${health.version || '4.2'}${health.hostname ? ` (${health.hostname})` : ''}`
                : 'One address works on both PC Website & Android APK'}
            </p>
          </div>
        </div>

        <button
          type="button"
          onClick={() => {
            haptics.light();
            setShowSetupBox((v) => !v);
          }}
          className="min-h-[36px] px-3 rounded-xl clay-btn-soft text-xs font-semibold text-[#2C6769] dark:text-[#63BEB9] flex items-center gap-1.5 shrink-0"
        >
          <span>{showSetupBox ? 'Hide Setup' : '1-Click Setup'}</span>
          {showSetupBox ? <ChevronUp size={13} /> : <ChevronDown size={13} />}
        </button>
      </div>

      {/* One-Command Windows PowerShell Auto-Installer */}
      {showSetupBox && (
        <div className="rounded-2xl clay-inset p-3 space-y-2.5">
          <div className="flex items-center justify-between gap-2 flex-wrap">
            <p className="text-[11px] font-semibold text-[#1F1B18] dark:text-[#F4EEE6]">
              Windows PowerShell 1-Command Setup
            </p>
            <div className="flex items-center gap-1 p-0.5 rounded-xl bg-[#E8E0D4]/80 dark:bg-[#231D19]">
              <button
                type="button"
                onClick={() => {
                  haptics.light();
                  setLocalOnlySetup(false);
                }}
                className={`min-h-[26px] px-2 rounded-lg text-[10px] font-semibold flex items-center gap-1 transition-colors ${
                  !localOnlySetup
                    ? 'bg-[#FCFBF8] dark:bg-[#322A24] text-[#2C6769] dark:text-[#63BEB9] shadow-xs'
                    : 'text-[#6B6259] dark:text-[#A89C8E]'
                }`}
              >
                <Wifi size={10} />
                <span>PC + Android</span>
              </button>
              <button
                type="button"
                onClick={() => {
                  haptics.light();
                  setLocalOnlySetup(true);
                }}
                className={`min-h-[26px] px-2 rounded-lg text-[10px] font-semibold flex items-center gap-1 transition-colors ${
                  localOnlySetup
                    ? 'bg-[#FCFBF8] dark:bg-[#322A24] text-[#2C6769] dark:text-[#63BEB9] shadow-xs'
                    : 'text-[#6B6259] dark:text-[#A89C8E]'
                }`}
              >
                <Laptop size={10} />
                <span>Localhost Only</span>
              </button>
            </div>
          </div>

          <p className="text-[11px] text-[#5E544B] dark:text-[#C4B8AA] leading-relaxed">
            Paste once in Windows PowerShell — auto-installs <strong>Python 3.12</strong>, all PC automation libraries, and silent Windows login auto-start.
          </p>

          <div className="rounded-xl bg-[#FCFBF8] dark:bg-[#191512] border border-[#1F1B18]/10 dark:border-[#F4EEE6]/12 px-3 py-2 font-mono text-[10.5px] leading-relaxed text-[#2C2520] dark:text-[#EAE2D7] break-all select-all">
            {oneLineCommand}
          </div>

          <div className="grid grid-cols-2 gap-2">
            <button
              type="button"
              onClick={handleCopyOneLineCommand}
              className="min-h-[38px] px-3 rounded-xl clay-btn-teal text-xs font-semibold flex items-center justify-center gap-1.5"
            >
              {copiedCmd ? <Check size={13} /> : <Copy size={13} />}
              <span>{copiedCmd ? 'Copied!' : 'Copy Command'}</span>
            </button>
            <button
              type="button"
              onClick={() => void handleDownloadStandaloneInstaller()}
              disabled={downloadingPs1}
              className="min-h-[38px] px-3 rounded-xl clay-btn-soft text-xs font-semibold text-[#1F1B18] dark:text-[#F4EEE6] flex items-center justify-center gap-1.5 disabled:opacity-55"
            >
              {downloadingPs1 ? <Loader2 size={13} className="animate-spin" /> : <Download size={13} />}
              <span>Download .ps1</span>
            </button>
          </div>
        </div>
      )}

      {/* Universal Bridge Address + Token */}
      <div className="space-y-2">
        <input
          type="text"
          inputMode="url"
          value={urlInput}
          onChange={(e) => {
            setUrlInput(e.target.value);
            setSaveError(null);
          }}
          placeholder={
            isAndroid
              ? 'http://192.168.1.x:8765 (Universal PC Address)'
              : `${DEFAULT_LOCAL_BRIDGE_URL} or http://192.168.1.x:8765`
          }
          aria-label="PC Bridge Universal Address"
          className="clay-input w-full min-h-[44px] rounded-2xl px-3.5 text-xs font-mono"
        />

        <div className="relative flex items-center">
          <input
            type={showToken ? 'text' : 'password'}
            value={tokenInput}
            onChange={(e) => setTokenInput(e.target.value)}
            placeholder="Bridge Token (from PowerShell output, blank if Localhost Only)"
            aria-label="Desktop Bridge token"
            className="clay-input w-full min-h-[44px] rounded-2xl pl-3.5 pr-11 text-xs font-mono"
          />
          <button
            type="button"
            onClick={() => setShowToken((v) => !v)}
            aria-label={showToken ? 'Hide bridge token' : 'Show bridge token'}
            className="absolute right-1.5 min-h-[36px] min-w-[36px] rounded-xl flex items-center justify-center text-[#6B6259] hover:text-[#1F1B18] dark:text-[#A89C8E] dark:hover:text-[#F4EEE6]"
          >
            {showToken ? <EyeOff size={15} /> : <Eye size={15} />}
          </button>
        </div>
      </div>

      {saveError && (
        <p className="text-[11px] font-medium text-[#B93232] dark:text-[#F27D76] px-0.5">
          {saveError}
        </p>
      )}
      {saveMessage && (
        <p className="text-[11px] font-medium text-[#2C6E63] dark:text-[#63BEB9] flex items-center gap-1 px-0.5">
          <Check size={12} />
          <span>{saveMessage}</span>
        </p>
      )}

      {/* Save + Test Buttons */}
      <div className="grid grid-cols-2 gap-2.5">
        <button
          type="button"
          onClick={handleSave}
          className="min-h-[42px] rounded-2xl clay-btn-soft text-xs font-semibold text-[#1F1B18] dark:text-[#F4EEE6]"
        >
          Save
        </button>
        <button
          type="button"
          onClick={() => void handleTest()}
          disabled={testing}
          className="min-h-[42px] rounded-2xl clay-btn-teal text-xs font-semibold flex items-center justify-center gap-1.5 disabled:opacity-60"
        >
          {testing ? <Loader2 size={14} className="animate-spin" /> : null}
          <span>{testing ? 'Checking...' : 'Test Bridge'}</span>
        </button>
      </div>

      {/* Health Status Result + Capabilities + Universal Address Copy Strip */}
      {health && (
        <div
          className={`rounded-2xl px-3.5 py-2.5 text-xs space-y-2 ${
            health.online
              ? 'bg-[#EAF5F2] dark:bg-[#192F2B] border border-[#A6D3C9] dark:border-[#2F5E56] text-[#1E5950] dark:text-[#84D8CE]'
              : 'bg-[#FDF1EE] dark:bg-[#2F1B18] border border-[#E5B0A4] dark:border-[#6B332C] text-[#8E2A1C] dark:text-[#F5B4A8]'
          }`}
        >
          <div className="flex items-start gap-2">
            {health.online ? (
              <CheckCircle2 size={15} className="shrink-0 mt-0.5 text-[#2C6E63] dark:text-[#63BEB9]" />
            ) : (
              <AlertCircle size={15} className="shrink-0 mt-0.5 text-[#C94B30] dark:text-[#F07A5B]" />
            )}
            <div className="min-w-0 flex-1">
              <div className="flex items-center gap-1.5 flex-wrap">
                <p className="font-semibold tabular-nums">
                  {health.online
                    ? `Connected · ${health.platform || 'Desktop OS'} (${health.latencyMs}ms)`
                    : 'Bridge offline'}
                </p>
                {health.online && (
                  <span className="px-1.5 py-0.5 rounded-md text-[10px] font-semibold bg-white/75 dark:bg-[#12221F] text-[#1E5950] dark:text-[#84D8CE]">
                    {routeBadgeLabel}
                  </span>
                )}
              </div>
              {!health.online && health.error && (
                <p className="text-[11px] mt-0.5 leading-relaxed opacity-90">{health.error}</p>
              )}
            </div>
          </div>

          {capabilityTags.length > 0 && (
            <div className="flex flex-wrap gap-1.5 pl-5">
              {capabilityTags.map((tag) => (
                <span
                  key={tag}
                  className="px-2 py-0.5 rounded-lg text-[10px] font-semibold bg-white/70 dark:bg-[#12221F] text-[#1E5950] dark:text-[#84D8CE]"
                >
                  {tag}
                </span>
              ))}
            </div>
          )}

          {health.online && health.lanMode && health.universalUrl && !isAndroid && (
            <div className="pl-5 pt-1 border-t border-[#2C6E63]/15 dark:border-[#84D8CE]/15 flex items-center justify-between gap-2">
              <div className="min-w-0">
                <p className="text-[10px] font-semibold uppercase tracking-wide opacity-80">
                  Same Address for PC &amp; Android APK
                </p>
                <p className="font-mono text-[11px] truncate">{health.universalUrl}</p>
              </div>
              <button
                type="button"
                onClick={() =>
                  copyText(health.universalUrl || '', () => {
                    setCopiedUniversalUrl(true);
                    window.setTimeout(() => setCopiedUniversalUrl(false), 1800);
                  })
                }
                className="min-h-[30px] px-2.5 rounded-lg bg-white/80 dark:bg-[#12221F] text-[10px] font-semibold flex items-center gap-1 shrink-0"
              >
                {copiedUniversalUrl ? <Check size={11} /> : <Copy size={11} />}
                <span>{copiedUniversalUrl ? 'Copied' : 'Copy'}</span>
              </button>
            </div>
          )}
        </div>
      )}

      {/* Collapsible Advanced / Manual Options */}
      <button
        type="button"
        onClick={() => {
          haptics.light();
          setShowAdvanced((v) => !v);
        }}
        className="w-full min-h-[40px] px-3.5 rounded-2xl bg-[#EDE7DC]/55 dark:bg-[#2A231E]/90 text-xs font-medium text-[#5E544B] hover:text-[#1F1B18] dark:text-[#C9BEB0] dark:hover:text-[#F4EEE6] flex items-center justify-between transition-colors"
      >
        <span>Manual Python Script &amp; Manage PC Bridge</span>
        {showAdvanced ? <ChevronUp size={14} /> : <ChevronDown size={14} />}
      </button>

      {showAdvanced && (
        <div className="rounded-2xl clay-inset px-3.5 py-3 text-[11px] text-[#4E453D] dark:text-[#D4C9BC] space-y-2.5 leading-relaxed">
          <ul className="space-y-1 list-disc list-inside">
            <li>
              <strong>Same Address Everywhere:</strong> Paste the single{' '}
              <code className="font-mono">http://192.168.x.x:8765</code> address and Bridge Token in both PC Website and Android APK.
            </li>
            <li>
              <strong>Shorthand Supported:</strong> Typing <code className="font-mono">localhost</code> or a bare LAN IP automatically adds <code className="font-mono">:8765</code>.
            </li>
            <li>
              <strong>Manage or Uninstall:</strong> Open <code className="font-mono">%LOCALAPPDATA%\JarvisPCBridge</code> for <code className="font-mono">Show-JarvisAddress.bat</code>, <code className="font-mono">Stop-JarvisBridge.bat</code>, or <code className="font-mono">Uninstall-JarvisBridge.ps1</code>.
            </li>
          </ul>

          <div className="pt-1 border-t border-[#1F1B18]/[0.07] dark:border-[#F4EEE6]/[0.08] flex items-center justify-between gap-2">
            <span className="text-[10px] font-semibold uppercase tracking-wider text-[#6B6259] dark:text-[#A89C8E]">
              macOS / Linux / Manual
            </span>
            <button
              type="button"
              onClick={() => void handleDownloadRawPythonScript()}
              className="min-h-[30px] px-2.5 rounded-lg clay-btn-soft text-[10.5px] font-semibold flex items-center gap-1.5 text-[#2C6769] dark:text-[#63BEB9]"
            >
              <FileCode2 size={12} />
              <span>Download jarvis_os_bridge.py</span>
            </button>
          </div>
        </div>
      )}
    </div>
  );
};
