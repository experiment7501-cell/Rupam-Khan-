import { useEffect, useRef } from 'react';
import { App as CapApp } from '@capacitor/app';
import { StatusBar, Style } from '@capacitor/status-bar';
import { SplashScreen } from '@capacitor/splash-screen';
import { isNativeApp } from '../lib/apiConfig';
import {
  minimizeNativeAppToBackground,
  setNativeThemeSurface,
} from '../lib/automationBridge';
import { syncNativeAndroidAutoBackupOnStartup } from '../components/DataBackupRestoreCard';

interface UseNativeAndroidOptions {
  overlay: 'none' | 'voice' | 'camera' | 'settings' | 'history' | 'contacts' | 'autonomous';
  activePane: 'hub' | 'chat';
  isDark?: boolean;
  onCloseOverlay: () => void;
  onGoToHub: () => void;
}

/**
 * Integrates native Android behaviors when running inside the Capacitor APK:
 * - Hardware back button: overlay -> chat -> hub -> move task to background (preserving Live Voice & Screen Share)
 * - StatusBar dynamic styling: syncs with Warm Cotton Light, Warm Espresso Dark, and Live Camera
 * - SplashScreen smooth dismissal after React mounts
 * - Automatic persistent backup & restore across APK installs via Downloads/JARVIS_AutoBackup_Vault.json
 */
export const INTRO_SKIP_RELOAD_SESSION_KEY = 'jarvis_skip_intro_on_restore_reload';

export function useNativeAndroid({
  overlay,
  activePane,
  isDark = false,
  onCloseOverlay,
  onGoToHub,
}: UseNativeAndroidOptions): void {
  const stateRef = useRef({ overlay, activePane, onCloseOverlay, onGoToHub });
  stateRef.current = { overlay, activePane, onCloseOverlay, onGoToHub };

  useEffect(() => {
    if (!isNativeApp()) return;

    void SplashScreen.hide({ fadeOutDuration: 110 }).catch(() => {});
    void syncNativeAndroidAutoBackupOnStartup()
      .then((restored) => {
        if (restored) {
          try {
            sessionStorage.setItem(INTRO_SKIP_RELOAD_SESSION_KEY, '1');
          } catch {
            // ignore
          }
          window.location.reload();
        }
      })
      .catch(() => {});

    let listenerHandle: { remove: () => Promise<void> } | null = null;
    void CapApp.addListener('backButton', () => {
      const current = stateRef.current;
      if (current.overlay !== 'none') {
        current.onCloseOverlay();
        return;
      }
      if (current.activePane === 'chat') {
        current.onGoToHub();
        return;
      }
      // Move task to background instead of destroying MainActivity (exitApp),
      // so continuous background Live Voice and Screen Share keep running uninterrupted.
      void minimizeNativeAppToBackground().then((moved) => {
        if (!moved) {
          void CapApp.minimizeApp().catch(() => {});
        }
      });
    })
      .then((handle) => {
        listenerHandle = handle;
      })
      .catch(() => {});

    return () => {
      void listenerHandle?.remove().catch(() => {});
    };
  }, []);

  useEffect(() => {
    if (!isNativeApp()) return;

    const useDarkBar = overlay === 'camera' || isDark;
    void setNativeThemeSurface(useDarkBar);
    void StatusBar.setOverlaysWebView({ overlay: false }).catch(() => {});
    void StatusBar.setBackgroundColor({
      color: overlay === 'camera' ? '#181512' : isDark ? '#191512' : '#F6F2EA',
    }).catch(() => {});
    void StatusBar.setStyle({
      style: useDarkBar ? Style.Dark : Style.Light,
    }).catch(() => {});
  }, [overlay, isDark]);
}
