import { useState, type FormEvent } from 'react';
import { ApiError } from '../api/client';
import type { Account } from '../api/types';
import { useServices } from '../hooks/services';
import { message } from '../hooks/useMarketData';
import { isDecimal, isPositive, isZero } from '../lib/decimal';
import { CoinBadge } from './Icons';
import { useNotify } from './Toasts';

interface Props {
  account: Account | null;
  /** Assets that can be deposited (USD and each market's coin). */
  assets?: string[];
  /** Called with the updated portfolio after a deposit. */
  onDeposited?: (account: Account) => void;
}

/**
 * Balances, held funds and the trading P&L, valued at live index prices. Accounts start empty:
 * traders add virtual funds with the deposit form (paper trading).
 */
export function Portfolio({ account, assets = ['USD'], onDeposited }: Props) {
  if (!account) {
    return (
      <section className="panel portfolio" aria-label="Portfolio">
        <div className="panel-header"><h2>Portfolio</h2></div>
        <p className="muted small pad">Loading balances…</p>
      </section>
    );
  }
  const pnl = Number(account.pnlUsd);
  const pnlPercent = Number(account.startingValueUsd) > 0 ? (pnl / Number(account.startingValueUsd)) * 100 : 0;
  const tone = pnl > 0 ? 'buy' : pnl < 0 ? 'sell' : '';

  return (
    <section className="panel portfolio" aria-label="Portfolio">
      <div className="panel-header">
        <h2>Portfolio</h2>
        <span className="badge paper-badge" title="Paper trading: funds are virtual, not real money">Virtual funds</span>
      </div>
      <div className="portfolio-summary">
        <div>
          <span className="stat-label">Total value</span>
          <span className="portfolio-value num" aria-label="Total value">${formatUsd(account.totalValueUsd)}</span>
        </div>
        <div>
          <span className="stat-label">Trading P&amp;L</span>
          <span className={`portfolio-pnl num ${tone}`} aria-label="Trading P&L">
            {pnl > 0 ? '+' : pnl < 0 ? '−' : ''}${formatUsd(String(Math.abs(pnl)))}
            <small> ({pnl >= 0 ? '+' : ''}{pnlPercent.toFixed(2)}%)</small>
          </span>
        </div>
      </div>
      {account.balances.length === 0 ? (
        <div className="empty-state compact" aria-label="Empty account">
          <p>Your account is empty</p>
          <span className="muted small">Deposit virtual funds below to start trading.</span>
        </div>
      ) : (
      <table className="portfolio-table">
        <thead>
          <tr><th>Asset</th><th>Available</th><th>In orders</th><th>Value (USD)</th></tr>
        </thead>
        <tbody>
          {account.balances.map((b) => (
            <tr key={b.asset} aria-label={`${b.asset} balance`}>
              <td><span className="asset">{b.asset !== 'USD' && <CoinBadge symbol={b.asset} size={18} />}{b.asset}</span></td>
              <td className="num">{b.available}</td>
              <td className={`num ${isZero(b.held) ? 'muted' : 'held'}`}>{b.held}</td>
              <td className="num">{b.valueUsd ? formatUsd(b.valueUsd) : '—'}</td>
            </tr>
          ))}
        </tbody>
      </table>
      )}
      <DepositForm assets={assets} onDeposited={onDeposited} />
    </section>
  );
}

/** 125250.5 → "125,250.50" (display only). */
export function formatUsd(value: string): string {
  return Number(value).toLocaleString('en-US', { minimumFractionDigits: 2, maximumFractionDigits: 2 });
}

const QUICK_USD = ['1000', '10000', '100000'];

/** Add virtual funds: pick an asset and an amount (USD has quick amounts). */
function DepositForm({ assets, onDeposited }: { assets: string[]; onDeposited?: (account: Account) => void }) {
  const { api } = useServices();
  const notify = useNotify();
  const [asset, setAsset] = useState(assets[0]);
  const [amount, setAmount] = useState('');
  const [error, setError] = useState<string | null>(null);
  const [busy, setBusy] = useState(false);

  async function submit(e: FormEvent) {
    e.preventDefault();
    const value = amount.trim();
    if (!isDecimal(value) || !isPositive(value)) {
      setError('Enter a positive amount');
      return;
    }
    setBusy(true);
    setError(null);
    try {
      const updated = await api.deposit(asset, value);
      onDeposited?.(updated);
      setAmount('');
      notify({ kind: 'info', title: 'Deposit added', detail: `${value} ${asset} is now available to trade` });
    } catch (err) {
      const reason = err instanceof ApiError && err.errors.length > 0 ? err.errors[0].message : message(err);
      setError(reason);
    } finally {
      setBusy(false);
    }
  }

  return (
    <form className="deposit-form" onSubmit={submit} aria-label="Deposit">
      <div className="deposit-row">
        <select aria-label="Deposit asset" value={asset} onChange={(e) => { setAsset(e.target.value); setError(null); }}>
          {assets.map((a) => <option key={a} value={a}>{a}</option>)}
        </select>
        <input aria-label="Deposit amount" inputMode="decimal" placeholder="Amount" value={amount}
               onChange={(e) => setAmount(e.target.value)} />
        <button type="submit" className="ghost-button" disabled={busy}>{busy ? 'Depositing…' : 'Deposit'}</button>
      </div>
      {asset === 'USD' && (
        <div className="share-buttons" role="group" aria-label="Quick amounts">
          {QUICK_USD.map((q) => (
            <button key={q} type="button" onClick={() => setAmount(q)}>${Number(q).toLocaleString('en-US')}</button>
          ))}
        </div>
      )}
      {error && <span className="field-error" role="alert">{error}</span>}
      <span className="field-note">Virtual money for practice. Up to $1,000,000 per deposit.</span>
    </form>
  );
}
