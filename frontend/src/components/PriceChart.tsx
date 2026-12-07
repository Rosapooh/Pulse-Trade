import { useEffect, useRef, useState, type MouseEvent } from 'react';
import type { Trade } from '../api/types';
import { chartGeometry, nearestPoint } from '../lib/chart';
import { formatTime } from '../lib/format';
import { marketStats } from '../lib/marketStats';
import type { BookState } from '../lib/orderBook';
import { DepthChart } from './DepthChart';
import { ChartIcon } from './Icons';

const HEIGHT = 300;

/**
 * Area chart of the recent trades with a last-price marker and a hover crosshair. Given the order
 * book, it also offers a Depth tab (cumulative buy/sell size around the spread).
 */
export function PriceChart({ symbol, trades, book }: { symbol: string; trades: Trade[]; book?: BookState }) {
  const [ref, width] = useElementWidth<HTMLDivElement>();
  const [view, setView] = useState<'price' | 'depth'>('price');
  const [hover, setHover] = useState<number | null>(null);
  const geometry = chartGeometry(trades, width, HEIGHT);
  const stats = marketStats(trades);
  const up = !stats || stats.changePercent >= 0;
  const color = up ? 'var(--buy)' : 'var(--sell)';
  const decimals = trades[0]?.price.split('.')[1]?.length ?? 2;

  function onMove(e: MouseEvent<SVGSVGElement>) {
    if (!geometry) return;
    const rect = e.currentTarget.getBoundingClientRect();
    setHover(nearestPoint(geometry.points, e.clientX - rect.left));
  }

  const hovered = hover !== null && geometry ? geometry.points[hover] : null;

  return (
    <section className="panel chart-panel" aria-label="Price chart">
      <div className="panel-header">
        {book ? (
          <div className="tabs" role="tablist" aria-label="Chart">
            <button role="tab" aria-selected={view === 'price'} onClick={() => setView('price')}>Price</button>
            <button role="tab" aria-selected={view === 'depth'} onClick={() => setView('depth')}>Depth</button>
          </div>
        ) : <h2>Price <span className="muted">{symbol.replace('-', '/')}</span></h2>}
        <span className="muted small">{view === 'depth' ? 'Cumulative size by price' : `Last ${trades.length} trades`}</span>
      </div>
      <div className="chart" ref={ref}>
        {view === 'depth' && book ? (
          <DepthChart book={book} width={width} symbol={symbol} />
        ) : !geometry ? (
          <div className="empty-state" style={{ height: HEIGHT }}>
            <ChartIcon />
            <p>No trades yet</p>
            <span className="muted small">Place a buy and a sell at the same price to see the chart move.</span>
          </div>
        ) : (
          <svg width={width} height={HEIGHT} role="img" aria-label={`Price chart, last price ${stats?.last}`}
               onMouseMove={onMove} onMouseLeave={() => setHover(null)}>
            <defs>
              <linearGradient id="chart-fill" x1="0" y1="0" x2="0" y2="1">
                <stop offset="0%" stopColor={color} stopOpacity="0.35" />
                <stop offset="100%" stopColor={color} stopOpacity="0" />
              </linearGradient>
            </defs>
            {geometry.yTicks.map((t) => (
              <g key={t.y}>
                <line x1={0} x2={width - 64} y1={t.y} y2={t.y} className="grid-line" />
                <text x={width - 58} y={t.y + 4} className="axis-label">{t.price.toFixed(decimals)}</text>
              </g>
            ))}
            <path d={geometry.area} fill="url(#chart-fill)" />
            <path d={geometry.line} fill="none" stroke={color} strokeWidth={2} strokeLinejoin="round" />

            {/* last price marker */}
            <line x1={0} x2={width - 64} y1={geometry.lastY} y2={geometry.lastY} stroke={color} strokeDasharray="4 4" opacity={0.6} />
            <rect x={width - 62} y={geometry.lastY - 10} width={60} height={20} rx={4} fill={color} />
            <text x={width - 32} y={geometry.lastY + 4} textAnchor="middle" className="last-label">{stats?.last}</text>

            {/* the market's heartbeat: a pulsing ring on the latest trade */}
            <circle cx={geometry.points.at(-1)!.x} cy={geometry.lastY} r={5} fill={color} className="pulse-ring" />
            <circle cx={geometry.points.at(-1)!.x} cy={geometry.lastY} r={3.5} fill={color} />

            {hovered && (
              <g className="crosshair">
                <line x1={hovered.x} x2={hovered.x} y1={0} y2={HEIGHT} />
                <circle cx={hovered.x} cy={hovered.y} r={4} fill={color} />
              </g>
            )}
          </svg>
        )}
        {hovered && (
          <div className="chart-tooltip" style={{ left: Math.min(hovered.x + 12, width - 170) }}>
            <strong className={hovered.trade.takerSide === 'BUY' ? 'buy' : 'sell'}>{hovered.trade.price}</strong>
            <span>{hovered.trade.quantity} {symbol.split('-')[0]}</span>
            <span className="muted">{formatTime(hovered.trade.timestamp)}</span>
          </div>
        )}
      </div>
    </section>
  );
}

/** Tracks an element's width (ResizeObserver where available, e.g. not in jsdom). */
function useElementWidth<T extends HTMLElement>(): [React.RefObject<T>, number] {
  const ref = useRef<T>(null);
  const [width, setWidth] = useState(800);
  useEffect(() => {
    const el = ref.current;
    if (!el) return;
    const measure = () => setWidth(Math.max(200, Math.floor(el.clientWidth || 800)));
    measure();
    if (typeof ResizeObserver === 'undefined') return;
    const observer = new ResizeObserver(measure);
    observer.observe(el);
    return () => observer.disconnect();
  }, []);
  return [ref, width];
}
