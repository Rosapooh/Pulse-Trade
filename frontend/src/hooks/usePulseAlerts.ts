import { useCallback, useEffect, useRef, useState } from 'react';
import type { ReferencePrice } from '../api/types';
import { useNotify } from '../components/Toasts';
import { checkAlert, trimHistory, type PricePoint, type PulseAlert } from '../lib/alerts';

const STORAGE_KEY = 'pulse.alerts.v1';

function load(): PulseAlert[] {
  try {
    return JSON.parse(localStorage.getItem(STORAGE_KEY) ?? '[]') as PulseAlert[];
  } catch {
    return [];
  }
}

export type NewAlert = Omit<PulseAlert, 'id' | 'createdAt' | 'triggeredAt'>;

/**
 * Pulse Alerts, kept in this browser (localStorage). Each armed alert is checked whenever an index
 * price or the heartbeat updates; when it fires it shows a toast and, if allowed, a browser
 * notification, then stays fired until re-armed.
 *
 * @param bpmBySymbol trades per minute for symbols whose trades are loaded (the selected market)
 */
export function usePulseAlerts(references: Record<string, ReferencePrice>, bpmBySymbol: Record<string, number>) {
  const notify = useNotify();
  const [alerts, setAlerts] = useState<PulseAlert[]>(load);
  const history = useRef<Record<string, PricePoint[]>>({});

  useEffect(() => {
    localStorage.setItem(STORAGE_KEY, JSON.stringify(alerts));
  }, [alerts]);

  // Remember recent index prices per symbol, for "moves X% in N minutes" alerts.
  useEffect(() => {
    const now = Date.now();
    for (const r of Object.values(references)) {
      const h = history.current[r.symbol] ?? [];
      if (h.at(-1)?.price !== r.price || h.length === 0) {
        history.current[r.symbol] = trimHistory([...h, { t: now, price: r.price }], now);
      }
    }
  }, [references]);

  // Check armed alerts on every update.
  useEffect(() => {
    const now = Date.now();
    const fired: { id: string; message: string }[] = [];
    const reset: string[] = [];
    for (const a of alerts) {
      if (a.triggeredAt !== null) continue;
      const result = checkAlert(a, {
        now,
        price: references[a.symbol]?.price ?? null,
        history: history.current[a.symbol] ?? [],
        bpm: bpmBySymbol[a.symbol] ?? null,
      });
      if (a.waitForReset) {
        if (!result.triggered) reset.push(a.id); // condition went false: ready for the next crossing
      } else if (result.triggered && result.message) {
        fired.push({ id: a.id, message: result.message });
      }
    }
    if (fired.length === 0 && reset.length === 0) return;
    setAlerts((all) => all.map((a) => {
      if (fired.some((f) => f.id === a.id)) return { ...a, triggeredAt: now };
      if (reset.includes(a.id)) return { ...a, waitForReset: false };
      return a;
    }));
    for (const f of fired) {
      notify({ kind: 'info', title: 'Pulse alert', detail: f.message });
      showBrowserNotification(f.message);
    }
  }, [alerts, references, bpmBySymbol, notify]);

  const add = useCallback((alert: NewAlert) => {
    requestNotificationPermission();
    setAlerts((all) => [...all, { ...alert, id: `${Date.now()}-${Math.random().toString(36).slice(2, 7)}`,
      createdAt: Date.now(), triggeredAt: null }]);
  }, []);
  const remove = useCallback((id: string) => setAlerts((all) => all.filter((a) => a.id !== id)), []);
  const rearm = useCallback((id: string) =>
    setAlerts((all) => all.map((a) => (a.id === id ? { ...a, triggeredAt: null, waitForReset: true } : a))), []);

  return { alerts, add, remove, rearm };
}

function requestNotificationPermission() {
  if (typeof Notification !== 'undefined' && Notification.permission === 'default') {
    void Notification.requestPermission();
  }
}

function showBrowserNotification(message: string) {
  if (typeof Notification !== 'undefined' && Notification.permission === 'granted') {
    new Notification('Pulse Trade alert', { body: message, icon: '/favicon.svg' });
  }
}
