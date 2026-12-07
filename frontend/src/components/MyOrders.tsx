import { useState } from 'react';
import { isOpen, type Order } from '../api/types';
import { formatTime, statusLabel } from '../lib/format';
import { CloseIcon, InboxIcon } from './Icons';

interface Props {
  orders: Order[];
  error: string | null;
  onCancel: (orderId: number) => Promise<void>;
}

type Tab = 'open' | 'all';

export function MyOrders({ orders, error, onCancel }: Props) {
  const [tab, setTab] = useState<Tab>('open');
  const [cancelling, setCancelling] = useState<Set<number>>(new Set());
  const shown = tab === 'open' ? orders.filter(isOpen) : orders;
  const openCount = orders.filter(isOpen).length;

  async function cancel(orderId: number) {
    setCancelling((s) => new Set(s).add(orderId));
    try {
      await onCancel(orderId);
    } finally {
      setCancelling((s) => {
        const next = new Set(s);
        next.delete(orderId);
        return next;
      });
    }
  }

  return (
    <section className="panel my-orders" aria-label="My orders">
      <div className="panel-header">
        <div className="tabs" role="tablist">
          <button role="tab" aria-selected={tab === 'open'} onClick={() => setTab('open')}>Open ({openCount})</button>
          <button role="tab" aria-selected={tab === 'all'} onClick={() => setTab('all')}>All</button>
        </div>
      </div>
      {error && <p role="alert" className="error">{error}</p>}
      {shown.length === 0 ? (
        <div className="empty-state compact">
          <InboxIcon />
          <p>{tab === 'open' ? 'No open orders' : 'No orders yet'}</p>
        </div>
      ) : (
        <div className="table-scroll">
          <table className="orders-table">
            <thead>
              <tr>
                <th>Time</th><th>Pair</th><th>Side</th><th>Type</th><th>Price</th>
                <th>Amount</th><th>Filled</th><th>Avg price</th><th>Status</th><th />
              </tr>
            </thead>
            <tbody>
              {shown.map((o) => (
                <tr key={o.orderId} aria-label={`Order ${o.orderId}`}>
                  <td className="num muted">{formatTime(o.createdAt)}</td>
                  <td>{o.symbol.replace('-', '/')}</td>
                  <td><span className={`side-badge ${o.side === 'BUY' ? 'buy' : 'sell'}`}>{o.side}</span></td>
                  <td>{o.type === 'LIMIT' ? 'Limit' : 'Market'}{o.timeInForce !== 'GTC' ? ` · ${o.timeInForce}` : ''}</td>
                  <td className="num">{o.price ?? 'Market'}</td>
                  <td className="num">{o.quantity}</td>
                  <td className="num">
                    <span className="fill">
                      <span className="fill-bar"><span style={{ width: `${fillPercent(o)}%` }} /></span>
                      {o.filledQuantity}
                    </span>
                  </td>
                  <td className="num">{o.averagePrice ?? '—'}</td>
                  <td><span className={`status-chip status-${o.status.toLowerCase()}`}>{statusLabel(o.status)}</span></td>
                  <td className="actions">
                    {isOpen(o) && (
                      <button type="button" className="icon-button cancel" disabled={cancelling.has(o.orderId)}
                              onClick={() => cancel(o.orderId)} aria-label={`Cancel order ${o.orderId}`} title="Cancel order">
                        {cancelling.has(o.orderId) ? '…' : <CloseIcon />}
                      </button>
                    )}
                  </td>
                </tr>
              ))}
            </tbody>
          </table>
        </div>
      )}
    </section>
  );
}

function fillPercent(o: Order): number {
  const qty = Number(o.quantity);
  return qty > 0 ? Math.min(100, (Number(o.filledQuantity) / qty) * 100) : 0;
}
