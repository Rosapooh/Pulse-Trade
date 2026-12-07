// Small inline SVG icons (no icon font or extra dependency). Decorative: hidden from screen readers.

interface IconProps {
  size?: number;
  className?: string;
}

const base = (size: number) => ({
  width: size, height: size, viewBox: '0 0 24 24', fill: 'none', stroke: 'currentColor',
  strokeWidth: 2, strokeLinecap: 'round' as const, strokeLinejoin: 'round' as const, 'aria-hidden': true,
});

/** Pulse Trade mark: a heartbeat line on a violet→cyan tile. The line traces itself in a slow loop. */
export function LogoMark({ size = 28, animated = true }: IconProps & { animated?: boolean }) {
  return (
    <svg width={size} height={size} viewBox="0 0 32 32" aria-hidden="true" className="logo-mark">
      <defs>
        <linearGradient id="pulse-logo" x1="0" y1="0" x2="1" y2="1">
          <stop offset="0" stopColor="#8b5cf6" />
          <stop offset="1" stopColor="#22d3ee" />
        </linearGradient>
      </defs>
      <rect width="32" height="32" rx="9" fill="url(#pulse-logo)" />
      <path d="M4 17h6l2.5-6 4 12 3-9 2 3H28" stroke="#0a0d13" strokeWidth="2.6" fill="none"
            strokeLinecap="round" strokeLinejoin="round" className={animated ? 'logo-trace' : undefined} pathLength={100} />
    </svg>
  );
}

/** A single heartbeat waveform (ECG), used by the Market Pulse panel and the loader. */
export function PulseLine({ className }: { className?: string }) {
  return (
    <svg viewBox="0 0 120 40" className={className} aria-hidden="true" preserveAspectRatio="none">
      <path d="M0 20h34l6-12 8 26 7-20 5 6h60" fill="none" stroke="currentColor" strokeWidth="2.5"
            strokeLinecap="round" strokeLinejoin="round" pathLength={100} />
    </svg>
  );
}

export function ArrowUp({ size = 14, className }: IconProps) {
  return <svg {...base(size)} className={className}><path d="M12 19V5M5 12l7-7 7 7" /></svg>;
}

export function ArrowDown({ size = 14, className }: IconProps) {
  return <svg {...base(size)} className={className}><path d="M12 5v14M19 12l-7 7-7-7" /></svg>;
}

export function CloseIcon({ size = 14, className }: IconProps) {
  return <svg {...base(size)} className={className}><path d="M18 6L6 18M6 6l12 12" /></svg>;
}

export function ChartIcon({ size = 28, className }: IconProps) {
  return <svg {...base(size)} className={className}><path d="M3 3v18h18" /><path d="M7 15l4-4 3 3 5-6" /></svg>;
}

export function InboxIcon({ size = 28, className }: IconProps) {
  return (
    <svg {...base(size)} className={className}>
      <path d="M22 12h-6l-2 3h-4l-2-3H2" />
      <path d="M5.45 5.11L2 12v6a2 2 0 002 2h16a2 2 0 002-2v-6l-3.45-6.89A2 2 0 0016.76 4H7.24a2 2 0 00-1.79 1.11z" />
    </svg>
  );
}

export function CheckIcon({ size = 16, className }: IconProps) {
  return <svg {...base(size)} className={className}><path d="M20 6L9 17l-5-5" /></svg>;
}

export function LockIcon({ size = 18, className }: IconProps) {
  return (
    <svg {...base(size)} className={className}>
      <rect x="3" y="11" width="18" height="11" rx="2" />
      <path d="M7 11V7a5 5 0 0110 0v4" />
    </svg>
  );
}

/** Round coin badge with the asset's initial(s), coloured per asset. */
export function CoinBadge({ symbol, size = 22 }: { symbol: string; size?: number }) {
  const asset = symbol.split('-')[0];
  const colors: Record<string, string> = {
    BTC: '#f7931a', ETH: '#627eea', SOL: '#9945ff', XRP: '#23292f', DOGE: '#c2a633',
    ADA: '#0033ad', LTC: '#345d9d', LINK: '#2a5ada', AVAX: '#e84142',
  };
  return (
    <span className="coin-badge" style={{ width: size, height: size, background: colors[asset] ?? '#5b8cff', fontSize: size * 0.42 }}
          aria-hidden="true">
      {asset.charAt(0)}
    </span>
  );
}
