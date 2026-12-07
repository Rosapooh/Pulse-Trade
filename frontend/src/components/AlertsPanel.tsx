import { useState, type FormEvent } from 'react';
import type { Instrument } from '../api/types';
import type { NewAlert } from '../hooks/usePulseAlerts';
import { describeAlert, type AlertKind, type PulseAlert } from '../lib/alerts';
import { isDecimal, isPositive } from '../lib/decimal';
import { formatTime } from '../lib/format';
import { CloseIcon, PulseLine } from './Icons';

interface Props {
  instruments: Instrument[];
  symbol: string;
  alerts: PulseAlert[];
  onAdd: (alert: NewAlert) => void;
  onRemove: (id: string) => void;
  onRearm: (id: string) => void;
}

const KINDS: { kind: AlertKind; label: string; unit: string }[] = [
  { kind: 'price-above', label: 'Price rises to', unit: 'USD' },
  { kind: 'price-below', label: 'Price falls to', unit: 'USD' },
  { kind: 'move', label: 'Price moves by', unit: '%' },
  { kind: 'bpm', label: 'Heartbeat reaches', unit: 'BPM' },
];

/** Create and manage Pulse Alerts (stored in this browser). */
export function AlertsPanel({ instruments, symbol, alerts, onAdd, onRemove, onRearm }: Props) {
  const [kind, setKind] = useState<AlertKind>('price-above');
  const [alertSymbol, setAlertSymbol] = useState(symbol);
  const [value, setValue] = useState('');
  const [windowMinutes, setWindowMinutes] = useState('5');
  const [error, setError] = useState<string | null>(null);
  const unit = KINDS.find((k) => k.kind === kind)!.unit;

  function submit(e: FormEvent) {
    e.preventDefault();
    const v = value.trim();
    if (!isDecimal(v) || !isPositive(v)) {
      setError('Enter a positive number');
      return;
    }
    onAdd({ symbol: alertSymbol, kind, value: v, ...(kind === 'move' ? { windowMinutes: Number(windowMinutes) } : {}) });
    setValue('');
    setError(null);
  }

  return (
    <section className="panel alerts" aria-label="Pulse alerts">
      <div className="panel-header">
        <h2>Pulse alerts</h2>
        <span className="muted small">{alerts.filter((a) => a.triggeredAt === null).length} armed</span>
      </div>
      <form className="alert-form" onSubmit={submit} aria-label="New alert">
        <div className="row">
          <select aria-label="Alert market" value={alertSymbol} onChange={(e) => setAlertSymbol(e.target.value)}>
            {instruments.map((i) => <option key={i.symbol} value={i.symbol}>{i.symbol.replace('-', '/')}</option>)}
          </select>
          <select aria-label="Alert condition" value={kind} onChange={(e) => setKind(e.target.value as AlertKind)}>
            {KINDS.map((k) => <option key={k.kind} value={k.kind}>{k.label}</option>)}
          </select>
        </div>
        <div className="row">
          <span className="input-group">
            <input aria-label="Alert value" inputMode="decimal" placeholder="0" value={value}
                   onChange={(e) => setValue(e.target.value)} />
            <span className="input-unit" aria-hidden="true">{unit}</span>
          </span>
          {kind === 'move' && (
            <select aria-label="Alert window" value={windowMinutes} onChange={(e) => setWindowMinutes(e.target.value)}>
              {['1', '5', '15', '60'].map((m) => <option key={m} value={m}>in {m} min</option>)}
            </select>
          )}
          <button type="submit" className="ghost-button">Add alert</button>
        </div>
        {error && <span className="field-error">{error}</span>}
        {kind === 'bpm' && <span className="field-note">Heartbeat alerts are checked for the market you're viewing.</span>}
      </form>

      {alerts.length === 0 ? (
        <div className="empty-state compact">
          <PulseLine className="empty-pulse" />
          <p>No alerts yet</p>
          <span className="muted small">Get notified when the market moves.</span>
        </div>
      ) : (
        <ul className="alert-list">
          {alerts.map((a) => (
            <li key={a.id} className={a.triggeredAt ? 'fired' : 'armed'} aria-label={`Alert ${a.symbol} ${describeAlert(a)}`}>
              <span className={`alert-dot ${a.triggeredAt ? 'fired' : ''}`} aria-hidden="true" />
              <div className="alert-text">
                <strong>{a.symbol.replace('-', '/')}</strong> {describeAlert(a)}
                <span className="muted small">{a.triggeredAt ? `Fired ${formatTime(new Date(a.triggeredAt).toISOString())}` : a.waitForReset ? 'Armed · waiting for the next crossing' : 'Armed'}</span>
              </div>
              {a.triggeredAt && <button type="button" className="ghost-button small-button" onClick={() => onRearm(a.id)}>Re-arm</button>}
              <button type="button" className="icon-button" aria-label={`Delete alert ${describeAlert(a)}`} onClick={() => onRemove(a.id)}>
                <CloseIcon />
              </button>
            </li>
          ))}
        </ul>
      )}
    </section>
  );
}
