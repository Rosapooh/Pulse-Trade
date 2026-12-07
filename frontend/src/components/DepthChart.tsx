import { useState, type MouseEvent } from 'react';
import { depthGeometry } from '../lib/depth';
import { topAsks, topBids, type BookState } from '../lib/orderBook';
import { ChartIcon } from './Icons';

const HEIGHT = 300;

/** Cumulative depth "mountain": how much size sits on each side as you move away from the spread. */
export function DepthChart({ book, width, symbol }: { book: BookState; width: number; symbol: string }) {
  const [hover, setHover] = useState<number | null>(null);
  const geometry = depthGeometry(topBids(book, 50), topAsks(book, 50), width, HEIGHT);
  const base = symbol.split('-')[0];

  if (!geometry) {
    return (
      <div className="empty-state" style={{ height: HEIGHT }}>
        <ChartIcon />
        <p>No orders on the book yet</p>
      </div>
    );
  }

  function onMove(e: MouseEvent<SVGSVGElement>) {
    const x = e.clientX - e.currentTarget.getBoundingClientRect().left;
    let best = 0;
    geometry!.levels.forEach((l, i) => {
      if (Math.abs(l.x - x) < Math.abs(geometry!.levels[best].x - x)) best = i;
    });
    setHover(best);
  }

  const hovered = hover === null ? null : geometry.levels[hover];
  const decimals = Math.min(2, (topBids(book, 1)[0] ?? topAsks(book, 1)[0])?.price.split('.')[1]?.length ?? 2);

  return (
    <>
      <svg width={width} height={HEIGHT} role="img" aria-label="Depth chart" onMouseMove={onMove} onMouseLeave={() => setHover(null)}>
        <defs>
          <linearGradient id="depth-bid" x1="0" y1="0" x2="0" y2="1">
            <stop offset="0%" stopColor="var(--buy)" stopOpacity="0.45" />
            <stop offset="100%" stopColor="var(--buy)" stopOpacity="0.05" />
          </linearGradient>
          <linearGradient id="depth-ask" x1="0" y1="0" x2="0" y2="1">
            <stop offset="0%" stopColor="var(--sell)" stopOpacity="0.45" />
            <stop offset="100%" stopColor="var(--sell)" stopOpacity="0.05" />
          </linearGradient>
        </defs>
        {geometry.bidArea && <path d={geometry.bidArea} fill="url(#depth-bid)" stroke="var(--buy)" strokeWidth={1.5} />}
        {geometry.askArea && <path d={geometry.askArea} fill="url(#depth-ask)" stroke="var(--sell)" strokeWidth={1.5} />}
        {geometry.midX !== null && <line x1={geometry.midX} x2={geometry.midX} y1={8} y2={HEIGHT - 24} className="depth-mid" />}
        {geometry.xTicks.map((t) => (
          <text key={t.x} x={t.x} y={HEIGHT - 6} textAnchor="middle" className="axis-label">{t.price.toFixed(decimals)}</text>
        ))}
        {hovered && (
          <g className="crosshair">
            <line x1={hovered.x} x2={hovered.x} y1={0} y2={HEIGHT - 24} />
            <circle cx={hovered.x} cy={hovered.y} r={4} fill={hovered.side === 'bid' ? 'var(--buy)' : 'var(--sell)'} />
          </g>
        )}
      </svg>
      {hovered && (
        <div className="chart-tooltip" style={{ left: Math.min(hovered.x + 12, width - 170) }}>
          <strong className={hovered.side === 'bid' ? 'buy' : 'sell'}>{hovered.price.toFixed(decimals)}</strong>
          <span>{hovered.side === 'bid' ? 'Buy' : 'Sell'} depth {hovered.total.toFixed(4).replace(/\.?0+$/, '')} {base}</span>
        </div>
      )}
    </>
  );
}
