import React from 'react';

export interface DesktopIconProps extends React.SVGProps<SVGSVGElement> {
  size?: number;
  strokeWidth?: number;
}

/**
 * 1. Command Center — Precision 4-quadrant geometric workspace grid with active focal node
 */
export const IconCommandCenter: React.FC<DesktopIconProps> = ({
  size = 18,
  strokeWidth = 1.5,
  className = '',
  ...props
}) => (
  <svg
    width={size}
    height={size}
    viewBox="0 0 24 24"
    fill="none"
    stroke="currentColor"
    strokeWidth={strokeWidth}
    strokeLinecap="round"
    strokeLinejoin="round"
    className={className}
    {...props}
  >
    <rect x="3.5" y="3.5" width="7" height="7" rx="1.75" />
    <rect x="13.5" y="3.5" width="7" height="7" rx="1.75" opacity="0.55" />
    <rect x="3.5" y="13.5" width="7" height="7" rx="1.75" opacity="0.55" />
    <circle cx="17" cy="17" r="3.5" />
    <circle cx="17" cy="17" r="1" fill="currentColor" stroke="none" />
  </svg>
);

/**
 * 2. Conversation — Architectural dialogue frame with structured typographic lines
 */
export const IconConversation: React.FC<DesktopIconProps> = ({
  size = 18,
  strokeWidth = 1.5,
  className = '',
  ...props
}) => (
  <svg
    width={size}
    height={size}
    viewBox="0 0 24 24"
    fill="none"
    stroke="currentColor"
    strokeWidth={strokeWidth}
    strokeLinecap="round"
    strokeLinejoin="round"
    className={className}
    {...props}
  >
    <path d="M4 5.5A2.5 2.5 0 0 1 6.5 3h11A2.5 2.5 0 0 1 20 5.5v8A2.5 2.5 0 0 1 17.5 16H9l-4.2 3.6A.5.5 0 0 1 4 19.2V5.5Z" />
    <line x1="8" y1="8" x2="16" y2="8" />
    <line x1="8" y1="11.5" x2="13" y2="11.5" opacity="0.55" />
  </svg>
);

/**
 * 3. Voice Session — 5-bar harmonic acoustic frequency waveform
 */
export const IconVoiceWave: React.FC<DesktopIconProps> = ({
  size = 18,
  strokeWidth = 1.6,
  className = '',
  ...props
}) => (
  <svg
    width={size}
    height={size}
    viewBox="0 0 24 24"
    fill="none"
    stroke="currentColor"
    strokeWidth={strokeWidth}
    strokeLinecap="round"
    strokeLinejoin="round"
    className={className}
    {...props}
  >
    <line x1="4" y1="10" x2="4" y2="14" opacity="0.55" />
    <line x1="8" y1="7" x2="8" y2="17" />
    <line x1="12" y1="4" x2="12" y2="20" />
    <line x1="16" y1="7" x2="16" y2="17" />
    <line x1="20" y1="10" x2="20" y2="14" opacity="0.55" />
  </svg>
);

/**
 * 4. Visual Assist / Live Camera — Optical corner-bracket reticle with precision lens core
 */
export const IconVisionFrame: React.FC<DesktopIconProps> = ({
  size = 18,
  strokeWidth = 1.5,
  className = '',
  ...props
}) => (
  <svg
    width={size}
    height={size}
    viewBox="0 0 24 24"
    fill="none"
    stroke="currentColor"
    strokeWidth={strokeWidth}
    strokeLinecap="round"
    strokeLinejoin="round"
    className={className}
    {...props}
  >
    <path d="M3.5 8V5.5A2 2 0 0 1 5.5 3.5H8" />
    <path d="M16 3.5h2.5a2 2 0 0 1 2 2V8" />
    <path d="M20.5 16v2.5a2 2 0 0 1-2 2H16" />
    <path d="M8 20.5H5.5a2 2 0 0 1-2-2V16" />
    <circle cx="12" cy="12" r="3.5" />
    <circle cx="12" cy="12" r="1" fill="currentColor" stroke="none" opacity="0.65" />
  </svg>
);

/**
 * 5. PC Desktop Bridge — Workstation display with embedded command chevron
 */
export const IconDesktopBridge: React.FC<DesktopIconProps> = ({
  size = 18,
  strokeWidth = 1.5,
  className = '',
  ...props
}) => (
  <svg
    width={size}
    height={size}
    viewBox="0 0 24 24"
    fill="none"
    stroke="currentColor"
    strokeWidth={strokeWidth}
    strokeLinecap="round"
    strokeLinejoin="round"
    className={className}
    {...props}
  >
    <rect x="3" y="4" width="18" height="12.5" rx="2" />
    <path d="M7.5 8.5 10 10.25 7.5 12" />
    <line x1="12" y1="12" x2="15.5" y2="12" opacity="0.6" />
    <line x1="8.5" y1="20" x2="15.5" y2="20" />
    <line x1="12" y1="16.5" x2="12" y2="20" opacity="0.65" />
  </svg>
);

/**
 * 6. Acoustic Pulse — Concentric audio sensor node for All-Time Voice
 */
export const IconAcousticPulse: React.FC<DesktopIconProps> = ({
  size = 16,
  strokeWidth = 1.5,
  className = '',
  ...props
}) => (
  <svg
    width={size}
    height={size}
    viewBox="0 0 24 24"
    fill="none"
    stroke="currentColor"
    strokeWidth={strokeWidth}
    strokeLinecap="round"
    strokeLinejoin="round"
    className={className}
    {...props}
  >
    <circle cx="12" cy="12" r="2.25" fill="currentColor" stroke="none" />
    <path d="M7.4 7.4a6.5 6.5 0 0 0 0 9.2" />
    <path d="M16.6 7.4a6.5 6.5 0 0 1 0 9.2" />
    <path d="M4.6 4.6a10.5 10.5 0 0 0 0 14.8" opacity="0.5" />
    <path d="M19.4 4.6a10.5 10.5 0 0 1 0 14.8" opacity="0.5" />
  </svg>
);

/**
 * 7. CPU Die — Microprocessor package with precision pin leads
 */
export const IconCpuChip: React.FC<DesktopIconProps> = ({
  size = 13,
  strokeWidth = 1.5,
  className = '',
  ...props
}) => (
  <svg
    width={size}
    height={size}
    viewBox="0 0 24 24"
    fill="none"
    stroke="currentColor"
    strokeWidth={strokeWidth}
    strokeLinecap="round"
    strokeLinejoin="round"
    className={className}
    {...props}
  >
    <rect x="6" y="6" width="12" height="12" rx="2" />
    <rect x="9.5" y="9.5" width="5" height="5" rx="0.75" opacity="0.6" />
    <line x1="9" y1="3" x2="9" y2="6" />
    <line x1="15" y1="3" x2="15" y2="6" />
    <line x1="9" y1="18" x2="9" y2="21" />
    <line x1="15" y1="18" x2="15" y2="21" />
    <line x1="3" y1="9" x2="6" y2="9" />
    <line x1="3" y1="15" x2="6" y2="15" />
    <line x1="18" y1="9" x2="21" y2="9" />
    <line x1="18" y1="15" x2="21" y2="15" />
  </svg>
);

/**
 * 8. GPU Core — Parallel compute shader matrix
 */
export const IconGpuCore: React.FC<DesktopIconProps> = ({
  size = 13,
  strokeWidth = 1.5,
  className = '',
  ...props
}) => (
  <svg
    width={size}
    height={size}
    viewBox="0 0 24 24"
    fill="none"
    stroke="currentColor"
    strokeWidth={strokeWidth}
    strokeLinecap="round"
    strokeLinejoin="round"
    className={className}
    {...props}
  >
    <rect x="3" y="6" width="18" height="12" rx="2" />
    <circle cx="9.5" cy="12" r="2.75" />
    <line x1="15.5" y1="9.5" x2="18" y2="9.5" opacity="0.65" />
    <line x1="15.5" y1="12" x2="18" y2="12" opacity="0.65" />
    <line x1="15.5" y1="14.5" x2="18" y2="14.5" opacity="0.65" />
  </svg>
);

/**
 * 9. RAM Module — Precision DIMM memory bar
 */
export const IconRamModule: React.FC<DesktopIconProps> = ({
  size = 13,
  strokeWidth = 1.5,
  className = '',
  ...props
}) => (
  <svg
    width={size}
    height={size}
    viewBox="0 0 24 24"
    fill="none"
    stroke="currentColor"
    strokeWidth={strokeWidth}
    strokeLinecap="round"
    strokeLinejoin="round"
    className={className}
    {...props}
  >
    <rect x="2.5" y="7" width="19" height="9" rx="1.5" />
    <line x1="7" y1="10" x2="7" y2="13" opacity="0.65" />
    <line x1="12" y1="10" x2="12" y2="13" opacity="0.65" />
    <line x1="17" y1="10" x2="17" y2="13" opacity="0.65" />
    <line x1="6" y1="16" x2="6" y2="18.5" />
    <line x1="10" y1="16" x2="10" y2="18.5" />
    <line x1="14" y1="16" x2="14" y2="18.5" />
    <line x1="18" y1="16" x2="18" y2="18.5" />
  </svg>
);

/**
 * 10. Terminal Prompt — Crisp console frame
 */
export const IconTerminalPrompt: React.FC<DesktopIconProps> = ({
  size = 15,
  strokeWidth = 1.5,
  className = '',
  ...props
}) => (
  <svg
    width={size}
    height={size}
    viewBox="0 0 24 24"
    fill="none"
    stroke="currentColor"
    strokeWidth={strokeWidth}
    strokeLinecap="round"
    strokeLinejoin="round"
    className={className}
    {...props}
  >
    <rect x="3" y="4" width="18" height="16" rx="2.25" />
    <path d="M7.5 9.5 10.5 12l-3 2.5" />
    <line x1="12.5" y1="14.5" x2="16.5" y2="14.5" opacity="0.65" />
  </svg>
);

/**
 * 11. Prompt Command Vector — Clean geometric action arrow (replaces AI Sparkles clichés)
 */
export const IconPromptArrow: React.FC<DesktopIconProps> = ({
  size = 14,
  strokeWidth = 1.5,
  className = '',
  ...props
}) => (
  <svg
    width={size}
    height={size}
    viewBox="0 0 24 24"
    fill="none"
    stroke="currentColor"
    strokeWidth={strokeWidth}
    strokeLinecap="round"
    strokeLinejoin="round"
    className={className}
    {...props}
  >
    <path d="M7 17 17 7" />
    <path d="M9 7h8v8" />
  </svg>
);

/**
 * 12. Sidebar Dock Toggle — Split window with left sidebar indicator
 */
export const IconSidebarDock: React.FC<DesktopIconProps> = ({
  size = 15,
  strokeWidth = 1.5,
  className = '',
  ...props
}) => (
  <svg
    width={size}
    height={size}
    viewBox="0 0 24 24"
    fill="none"
    stroke="currentColor"
    strokeWidth={strokeWidth}
    strokeLinecap="round"
    strokeLinejoin="round"
    className={className}
    {...props}
  >
    <rect x="3" y="4" width="18" height="16" rx="2.25" />
    <line x1="9" y1="4" x2="9" y2="20" />
    <line x1="5.75" y1="8" x2="6.75" y2="8" opacity="0.6" />
    <line x1="5.75" y1="11" x2="6.75" y2="11" opacity="0.6" />
  </svg>
);

/**
 * 13. Right Drawer Toggle — Split window with right inspector panel
 */
export const IconPanelDrawer: React.FC<DesktopIconProps> = ({
  size = 15,
  strokeWidth = 1.5,
  className = '',
  ...props
}) => (
  <svg
    width={size}
    height={size}
    viewBox="0 0 24 24"
    fill="none"
    stroke="currentColor"
    strokeWidth={strokeWidth}
    strokeLinecap="round"
    strokeLinejoin="round"
    className={className}
    {...props}
  >
    <rect x="3" y="4" width="18" height="16" rx="2.25" />
    <line x1="15" y1="4" x2="15" y2="20" />
    <line x1="17.25" y1="8" x2="18.25" y2="8" opacity="0.6" />
    <line x1="17.25" y1="11" x2="18.25" y2="11" opacity="0.6" />
  </svg>
);

/**
 * 14. History Chronometer — Minimalist clock with counter-clockwise arc
 */
export const IconHistoryClock: React.FC<DesktopIconProps> = ({
  size = 15,
  strokeWidth = 1.5,
  className = '',
  ...props
}) => (
  <svg
    width={size}
    height={size}
    viewBox="0 0 24 24"
    fill="none"
    stroke="currentColor"
    strokeWidth={strokeWidth}
    strokeLinecap="round"
    strokeLinejoin="round"
    className={className}
    {...props}
  >
    <path d="M3.5 12a8.5 8.5 0 1 0 2.3-5.8L3.5 8.5" />
    <path d="M3.5 4.5v4h4" />
    <path d="M12 7.5v4.5l3 1.75" />
  </svg>
);

/**
 * 15. Contacts Directory — Structured address card
 */
export const IconContactsBook: React.FC<DesktopIconProps> = ({
  size = 15,
  strokeWidth = 1.5,
  className = '',
  ...props
}) => (
  <svg
    width={size}
    height={size}
    viewBox="0 0 24 24"
    fill="none"
    stroke="currentColor"
    strokeWidth={strokeWidth}
    strokeLinecap="round"
    strokeLinejoin="round"
    className={className}
    {...props}
  >
    <rect x="4.5" y="3.5" width="15" height="17" rx="2" />
    <circle cx="12" cy="10" r="2.25" />
    <path d="M8.25 16.25c.75-1.7 2.1-2.5 3.75-2.5s3 .8 3.75 2.5" />
  </svg>
);

/**
 * 16. Settings Sliders — Precision dual calibration rails
 */
export const IconSettingsSliders: React.FC<DesktopIconProps> = ({
  size = 15,
  strokeWidth = 1.5,
  className = '',
  ...props
}) => (
  <svg
    width={size}
    height={size}
    viewBox="0 0 24 24"
    fill="none"
    stroke="currentColor"
    strokeWidth={strokeWidth}
    strokeLinecap="round"
    strokeLinejoin="round"
    className={className}
    {...props}
  >
    <line x1="4" y1="7" x2="10" y2="7" />
    <line x1="14" y1="7" x2="20" y2="7" opacity="0.55" />
    <circle cx="12" cy="7" r="2" />
    <line x1="4" y1="17" x2="10" y2="17" opacity="0.55" />
    <line x1="14" y1="17" x2="20" y2="17" />
    <circle cx="12" cy="17" r="2" />
  </svg>
);

/**
 * 17. Studio Condenser Microphone (Active & Muted)
 */
export const IconMicMono: React.FC<DesktopIconProps> = ({
  size = 15,
  strokeWidth = 1.5,
  className = '',
  ...props
}) => (
  <svg
    width={size}
    height={size}
    viewBox="0 0 24 24"
    fill="none"
    stroke="currentColor"
    strokeWidth={strokeWidth}
    strokeLinecap="round"
    strokeLinejoin="round"
    className={className}
    {...props}
  >
    <rect x="9" y="3.5" width="6" height="10.5" rx="3" />
    <path d="M5.5 11a6.5 6.5 0 0 0 13 0" />
    <line x1="12" y1="17.5" x2="12" y2="20.5" />
  </svg>
);

export const IconMicMutedMono: React.FC<DesktopIconProps> = ({
  size = 15,
  strokeWidth = 1.5,
  className = '',
  ...props
}) => (
  <svg
    width={size}
    height={size}
    viewBox="0 0 24 24"
    fill="none"
    stroke="currentColor"
    strokeWidth={strokeWidth}
    strokeLinecap="round"
    strokeLinejoin="round"
    className={className}
    {...props}
  >
    <line x1="4" y1="4" x2="20" y2="20" />
    <path d="M9 9v2a3 3 0 0 0 5.12 2.12" />
    <path d="M15 9.3V6.5a3 3 0 0 0-5.68-1.33" opacity="0.6" />
    <path d="M5.5 11a6.5 6.5 0 0 0 11.1 4.6" />
    <line x1="12" y1="17.5" x2="12" y2="20.5" />
  </svg>
);

/**
 * 18. Reminder Bell — Crisp geometric bell with acoustic clapper
 */
export const IconReminderBell: React.FC<DesktopIconProps> = ({
  size = 18,
  strokeWidth = 1.5,
  className = '',
  ...props
}) => (
  <svg
    width={size}
    height={size}
    viewBox="0 0 24 24"
    fill="none"
    stroke="currentColor"
    strokeWidth={strokeWidth}
    strokeLinecap="round"
    strokeLinejoin="round"
    className={className}
    {...props}
  >
    <path d="M6.5 10a5.5 5.5 0 0 1 11 0c0 4.2 1.4 5.7 2.2 6.5H4.3c.8-.8 2.2-2.3 2.2-6.5Z" />
    <path d="M9.8 19.2a2.4 2.4 0 0 0 4.4 0" />
    <line x1="12" y1="3" x2="12" y2="4.5" opacity="0.6" />
  </svg>
);

/**
 * 19. Alarm Chronometer — Precision twin-bell alarm clock
 */
export const IconAlarmClock: React.FC<DesktopIconProps> = ({
  size = 16,
  strokeWidth = 1.5,
  className = '',
  ...props
}) => (
  <svg
    width={size}
    height={size}
    viewBox="0 0 24 24"
    fill="none"
    stroke="currentColor"
    strokeWidth={strokeWidth}
    strokeLinecap="round"
    strokeLinejoin="round"
    className={className}
    {...props}
  >
    <circle cx="12" cy="13" r="7.5" />
    <path d="M12 9v4l2.6 1.6" />
    <path d="M5 4.2 3.2 6" opacity="0.7" />
    <path d="M19 4.2 20.8 6" opacity="0.7" />
  </svg>
);

/**
 * 20. Recurrence Cycle — Minimal looping schedule vector
 */
export const IconRepeatCycle: React.FC<DesktopIconProps> = ({
  size = 14,
  strokeWidth = 1.5,
  className = '',
  ...props
}) => (
  <svg
    width={size}
    height={size}
    viewBox="0 0 24 24"
    fill="none"
    stroke="currentColor"
    strokeWidth={strokeWidth}
    strokeLinecap="round"
    strokeLinejoin="round"
    className={className}
    {...props}
  >
    <path d="M17 4.5 20 7.5 17 10.5" />
    <path d="M4.5 12V9.5a2 2 0 0 1 2-2H20" />
    <path d="M7 19.5 4 16.5 7 13.5" />
    <path d="M19.5 12v2.5a2 2 0 0 1-2 2H4" />
  </svg>
);

/**
 * 21. JARVIS Core Monogram Emblem — Geometric orbital arcs + precision core
 */
export const IconJarvisCore: React.FC<DesktopIconProps> = ({
  size = 16,
  strokeWidth = 1.5,
  className = '',
  ...props
}) => (
  <svg
    width={size}
    height={size}
    viewBox="0 0 24 24"
    fill="none"
    stroke="currentColor"
    strokeWidth={strokeWidth}
    strokeLinecap="round"
    strokeLinejoin="round"
    className={className}
    {...props}
  >
    <circle cx="12" cy="12" r="8.5" opacity="0.38" />
    <path d="M12 3.5a8.5 8.5 0 0 1 8.5 8.5" />
    <path d="M12 20.5A8.5 8.5 0 0 1 3.5 12" />
    <circle cx="12" cy="12" r="3.2" />
    <circle cx="12" cy="12" r="0.9" fill="currentColor" stroke="none" />
  </svg>
);

/**
 * 22. Precision Calendar Grid — Clean date picker vector
 */
export const IconCalendarGrid: React.FC<DesktopIconProps> = ({
  size = 16,
  strokeWidth = 1.5,
  className = '',
  ...props
}) => (
  <svg
    width={size}
    height={size}
    viewBox="0 0 24 24"
    fill="none"
    stroke="currentColor"
    strokeWidth={strokeWidth}
    strokeLinecap="round"
    strokeLinejoin="round"
    className={className}
    {...props}
  >
    <rect x="3.5" y="5" width="17" height="15.5" rx="3.2" />
    <line x1="8" y1="3" x2="8" y2="6.5" />
    <line x1="16" y1="3" x2="16" y2="6.5" />
    <line x1="3.5" y1="9.5" x2="20.5" y2="9.5" opacity="0.6" />
    <circle cx="8.5" cy="13.5" r="1" fill="currentColor" stroke="none" />
    <circle cx="12" cy="13.5" r="1" fill="currentColor" stroke="none" opacity="0.7" />
    <circle cx="15.5" cy="13.5" r="1" fill="currentColor" stroke="none" opacity="0.5" />
    <circle cx="8.5" cy="17" r="1" fill="currentColor" stroke="none" opacity="0.5" />
    <circle cx="12" cy="17" r="1" fill="currentColor" stroke="none" opacity="0.7" />
  </svg>
);


