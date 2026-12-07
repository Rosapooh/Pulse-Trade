import { useEffect, useState, type FormEvent, type ReactNode } from 'react';
import { ApiError } from '../api/client';
import type { Instrument, Order, OrderType, Side, TimeInForce } from '../api/types';
import { useServices } from '../hooks/services';
import { message } from '../hooks/useMarketData';
import { statusLabel } from '../lib/format';
import { isZero } from '../lib/decimal';
import {
  estimatedValue, hasErrors, priceBand, quantityForShare, TIME_IN_FORCE, toRequest, validateOrderForm,
  type Available, type OrderFormErrors, type OrderFormValues,
} from '../lib/orderForm';

interface Props {
  instrument: Instrument;
  /** A price picked in the order book; `nonce` changes on every pick, even of the same price. */
  suggestedPrice?: { price: string; nonce: number };
  onPlaced?: (order: Order) => void;
  /** Reference (index) price of this instrument: the anchor of the ±% price band risk check. */
  referencePrice?: string | null;
  /** Available balances (minus what open orders hold); omit to skip balance checks. */
  available?: Available | null;
}

interface Result {
  kind: 'success' | 'error';
  text: string;
}

const INITIAL: OrderFormValues = { side: 'BUY', type: 'LIMIT', timeInForce: 'GTC', price: '', quantity: '' };

const TIF_HINTS: Record<TimeInForce, string> = {
  GTC: 'Good till cancelled: rests on the book until filled or cancelled',
  IOC: 'Immediate or cancel: fills what it can now, cancels the rest',
  FOK: 'Fill or kill: fills completely right now, or not at all',
};

export function OrderForm({ instrument, suggestedPrice, onPlaced, referencePrice, available }: Props) {
  const { api } = useServices();
  const [values, setValues] = useState<OrderFormValues>(INITIAL);
  const [errors, setErrors] = useState<OrderFormErrors>({});
  const [serverErrors, setServerErrors] = useState<ApiError | null>(null);
  const [result, setResult] = useState<Result | null>(null);
  const [submitted, setSubmitted] = useState(false);
  const [busy, setBusy] = useState(false);
  const [base, quote] = instrument.symbol.split('-');

  useEffect(() => {
    if (suggestedPrice) {
      setValues((v) => ({ ...v, type: 'LIMIT', timeInForce: v.type === 'LIMIT' ? v.timeInForce : 'GTC', price: suggestedPrice.price }));
    }
  }, [suggestedPrice]);

  // Re-validate as the user types, but only after the first submit attempt (no nagging on an empty form).
  useEffect(() => {
    if (submitted) {
      setErrors(validateOrderForm(values, instrument, referencePrice, available));
    }
  }, [values, instrument, submitted, referencePrice, available]);

  function update(patch: Partial<OrderFormValues>) {
    setValues((v) => ({ ...v, ...patch }));
    setResult(null);
    setServerErrors(null);
  }

  function changeType(type: OrderType) {
    const allowed = TIME_IN_FORCE[type];
    update({ type, timeInForce: allowed.includes(values.timeInForce) ? values.timeInForce : allowed[0] });
  }

  async function submit(e: FormEvent) {
    e.preventDefault();
    setSubmitted(true);
    const found = validateOrderForm(values, instrument, referencePrice, available);
    setErrors(found);
    if (hasErrors(found)) {
      return;
    }
    setBusy(true);
    setResult(null);
    setServerErrors(null);
    try {
      const res = await api.placeOrder(toRequest(values, instrument.symbol));
      onPlaced?.(res.order);
      const fills = res.trades.length;
      setResult({
        kind: 'success',
        text: `Order #${res.order.orderId} ${statusLabel(res.order.status).toLowerCase()}`
          + (fills ? ` · ${fills} trade${fills > 1 ? 's' : ''}` : ''),
      });
      setValues((v) => ({ ...v, quantity: '' }));
      setSubmitted(false);
    } catch (err) {
      if (err instanceof ApiError) {
        setServerErrors(err);
      }
      // Include the specific reasons (e.g. which risk limit), not just the summary.
      const reasons = err instanceof ApiError ? err.errors.map((e) => e.message).join('; ') : '';
      setResult({ kind: 'error', text: reasons ? `${message(err)}: ${reasons}` : message(err) });
    } finally {
      setBusy(false);
    }
  }

  const fieldError = (field: 'price' | 'quantity' | 'timeInForce') =>
    errors[field] ?? serverErrors?.forField(field).map((e) => e.message).join('; ');
  const value = estimatedValue(values);
  const halted = instrument.status === 'HALTED';
  const side = values.side.toLowerCase();
  const band = priceBand(instrument, referencePrice);

  function applyShare(percent: number) {
    if (!available) return;
    const price = values.type === 'LIMIT' ? values.price.trim() : referencePrice ?? null;
    const quantity = quantityForShare(percent, values.side, available, instrument, price);
    if (quantity !== null) update({ quantity });
  }

  return (
    <form className={`panel order-form side-${side}`} onSubmit={submit} aria-label="Place order" noValidate>
      <div className="side-toggle" role="group" aria-label="Side">
        {(['BUY', 'SELL'] as Side[]).map((s) => (
          <button key={s} type="button" className={`side ${s.toLowerCase()}`}
                  aria-pressed={values.side === s} onClick={() => update({ side: s })}>
            {s === 'BUY' ? 'Buy' : 'Sell'}
          </button>
        ))}
      </div>

      {available && (
        <div className="available" aria-label="Available balance">
          <span className="muted">Available</span>
          <span className="num">{values.side === 'BUY' ? `${available.quote} ${quote}` : `${available.base} ${base}`}</span>
        </div>
      )}
      {available && isZero(values.side === 'BUY' ? available.quote : available.base) && (
        <span className="available-hint">
          No {values.side === 'BUY' ? quote : base} yet: deposit some in your Portfolio{values.side === 'SELL' ? ' or buy it first' : ''}.
        </span>
      )}

      <div className="type-tabs" role="tablist" aria-label="Order type">
        {(['LIMIT', 'MARKET'] as OrderType[]).map((t) => (
          <button key={t} type="button" role="tab" aria-selected={values.type === t} onClick={() => changeType(t)}>
            {t === 'LIMIT' ? 'Limit' : 'Market'}
          </button>
        ))}
      </div>

      {values.type === 'LIMIT' ? (
        <Field label="Price" unit={quote} hint={`Tick ${instrument.tickSize}`} error={fieldError('price')}
               note={band ? `Allowed ${band.low} – ${band.high} (±${band.percent}% of index price ${band.reference})` : undefined}>
          <input inputMode="decimal" value={values.price} placeholder="0.00" autoComplete="off"
                 onChange={(e) => update({ price: e.target.value })} aria-invalid={!!fieldError('price')} />
        </Field>
      ) : (
        <div className="market-note">Executes immediately at the best available prices</div>
      )}

      <Field label="Quantity" unit={base} hint={`Lot ${instrument.lotSize}`} error={fieldError('quantity')}>
        <input inputMode="decimal" value={values.quantity} placeholder="0" autoComplete="off"
               onChange={(e) => update({ quantity: e.target.value })} aria-invalid={!!fieldError('quantity')} />
      </Field>

      {available && (
        <div className="share-buttons" role="group" aria-label="Use part of balance">
          {[25, 50, 75, 100].map((pct) => (
            <button key={pct} type="button" onClick={() => applyShare(pct)}>{pct === 100 ? 'Max' : `${pct}%`}</button>
          ))}
        </div>
      )}

      <label className="tif">
        <span title={TIF_HINTS[values.timeInForce]}>Time in force</span>
        <select value={values.timeInForce} onChange={(e) => update({ timeInForce: e.target.value as TimeInForce })}
                aria-invalid={!!fieldError('timeInForce')}>
          {TIME_IN_FORCE[values.type].map((tif) => <option key={tif} value={tif}>{tif}</option>)}
        </select>
      </label>

      <dl className="order-summary">
        <div>
          <dt>Est. total</dt>
          <dd className="num" aria-live="polite">{value ? `${value} ${quote}` : values.type === 'MARKET' ? 'At market' : '—'}</dd>
        </div>
        {instrument.maxOrderQuantity && (
          <div>
            <dt>Max order</dt>
            <dd className="num">{instrument.maxOrderQuantity} {base}</dd>
          </div>
        )}
      </dl>

      {fieldError('timeInForce') && <p className="error">{fieldError('timeInForce')}</p>}
      {result && <p role={result.kind === 'error' ? 'alert' : 'status'} className={`result result-${result.kind}`}>{result.text}</p>}

      <button type="submit" className={`submit ${side}`} disabled={busy || halted}>
        {halted ? 'Trading halted' : busy ? 'Placing…' : `${values.side === 'BUY' ? 'Buy' : 'Sell'} ${base}`}
      </button>
    </form>
  );
}

function Field({ label, unit, hint, error, note, children }: {
  label: string; unit: string; hint: string; error?: string; note?: string; children: ReactNode;
}) {
  return (
    <label className="field">
      <span className="field-label">{label} <span className="muted">{hint}</span></span>
      <span className={`input-group${error ? ' invalid' : ''}`}>
        {children}
        <span className="input-unit" aria-hidden="true">{unit}</span>
      </span>
      {error ? <span className="field-error">{error}</span> : note && <span className="field-note">{note}</span>}
    </label>
  );
}
