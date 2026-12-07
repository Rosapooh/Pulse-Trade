import { fireEvent, render, screen, within } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { describe, expect, it, vi } from 'vitest';
import { BTC, ETH, trade } from '../test/fakes';
import { MarketPulse } from './MarketPulse';
import { PriceChart } from './PriceChart';
import { TickerBar } from './TickerBar';

describe('TickerBar', () => {
  const trades = [trade(3, '50100', '0.5'), trade(2, '49900', '1', 'SELL'), trade(1, '50000', '0.25')];

  it('shows the last price coloured by direction and the window statistics', () => {
    render(<TickerBar instruments={[BTC, ETH]} symbol="BTC-USD" trades={trades} onSymbolChange={vi.fn()} />);

    const last = screen.getByLabelText('Last price');
    expect(last).toHaveTextContent('50100');
    expect(last).toHaveClass('tick-up');
    const summary = within(screen.getByRole('region', { name: 'Market summary' }));
    expect(summary.getByText('100 (+0.20%)')).toHaveClass('buy');
    expect(summary.getByText('50100', { selector: '.stat-value' })).toBeInTheDocument(); // high
    expect(summary.getByText('49900')).toBeInTheDocument();                               // low
    expect(summary.getByText('1.75')).toBeInTheDocument();                                // volume
  });

  it('switches instrument and marks the selected one', async () => {
    const onSymbolChange = vi.fn();
    render(<TickerBar instruments={[BTC, ETH]} symbol="BTC-USD" trades={[]} onSymbolChange={onSymbolChange} />);

    expect(screen.getByRole('button', { name: /^BTC\/USD/ })).toHaveAttribute('aria-pressed', 'true');
    await userEvent.click(screen.getByRole('button', { name: /^ETH\/USD/ }));
    expect(onSymbolChange).toHaveBeenCalledWith('ETH-USD');
    expect(screen.getByText('No trades yet')).toBeInTheDocument();
  });

  it('shows every market\'s live index price on its tab', () => {
    const ref = (symbol: string, price: string) => ({ symbol, price, source: 'coinbase', timestamp: '2026-12-07T10:00:00Z', stale: false });
    render(<TickerBar instruments={[BTC, ETH]} symbol="BTC-USD" trades={[]} onSymbolChange={vi.fn()}
                      references={{ 'BTC-USD': ref('BTC-USD', '47695.57'), 'ETH-USD': ref('ETH-USD', '1481.2') }} />);

    expect(screen.getByRole('button', { name: /^ETH\/USD/ })).toHaveTextContent('1481.2');
    expect(screen.getByRole('button', { name: /^BTC\/USD/ })).toHaveTextContent('47695.57');
  });

  it('shows the live index price with its source, and flags a delayed feed', () => {
    const reference = { symbol: 'BTC-USD', price: '47695.57', source: 'coinbase', timestamp: '2026-12-07T10:00:00Z', stale: false };
    const { rerender } = render(<TickerBar instruments={[BTC]} symbol="BTC-USD" trades={[]} onSymbolChange={vi.fn()}
                                           reference={reference} />);

    const index = screen.getByLabelText('Index price');
    expect(index).toHaveTextContent('Index · Coinbase');
    expect(index).toHaveTextContent('47695.57');
    expect(index.querySelector('.live-dot')).not.toHaveClass('stale');

    rerender(<TickerBar instruments={[BTC]} symbol="BTC-USD" trades={[]} onSymbolChange={vi.fn()}
                        reference={{ ...reference, stale: true }} />);
    expect(screen.getByLabelText('Index price').querySelector('.live-dot')).toHaveClass('stale');
  });

  it('flags halted instruments', () => {
    render(<TickerBar instruments={[{ ...BTC, status: 'HALTED' }]} symbol="BTC-USD" trades={[]} onSymbolChange={vi.fn()} />);
    expect(screen.getByText('Halted')).toBeInTheDocument();
  });
});

describe('PriceChart', () => {
  it('draws the price line with the last price marker', () => {
    const { container } = render(<PriceChart symbol="BTC-USD"
                                             trades={[trade(2, '50100', '1'), trade(1, '50000', '1')]} />);

    expect(screen.getByRole('img', { name: 'Price chart, last price 50100' })).toBeInTheDocument();
    expect(container.querySelectorAll('path')).toHaveLength(2); // area + line
    expect(screen.getByText('Last 2 trades')).toBeInTheDocument();
  });

  it('shows the trade under the cursor', () => {
    const { container } = render(<PriceChart symbol="BTC-USD"
                                             trades={[trade(2, '50100', '0.75'), trade(1, '50000', '1')]} />);
    const svg = container.querySelector('svg')!;

    fireEvent.mouseMove(svg, { clientX: 2000 }); // far right → the newest trade

    expect(screen.getByText('0.75 BTC')).toBeInTheDocument();
    fireEvent.mouseLeave(svg);
    expect(screen.queryByText('0.75 BTC')).not.toBeInTheDocument();
  });

  it('explains the empty state', () => {
    render(<PriceChart symbol="BTC-USD" trades={[]} />);
    expect(screen.getByText('No trades yet')).toBeInTheDocument();
    expect(screen.queryByRole('img')).not.toBeInTheDocument();
  });
});

describe('MarketPulse', () => {
  const now = Date.now();
  const recent = (id: number, side: 'BUY' | 'SELL', qty: string) =>
    ({ ...trade(id, '47900', qty, side), timestamp: new Date(now - id * 1000).toISOString() });

  it('shows the market heartbeat in BPM and the buy/sell pressure', () => {
    render(<MarketPulse trades={[recent(1, 'BUY', '3'), recent(2, 'SELL', '1'), recent(3, 'BUY', '0')]} />);

    expect(screen.getByLabelText('Trades per minute')).toHaveTextContent('3BPM');
    expect(screen.getByText('Calm')).toBeInTheDocument();
    expect(screen.getByRole('img', { name: 'Buyers 75%, sellers 25%' })).toBeInTheDocument();
    expect(screen.getByText('Buyers 75%')).toBeInTheDocument();
  });

  it('is quiet without trades', () => {
    render(<MarketPulse trades={[]} />);

    expect(screen.getByText('Quiet')).toBeInTheDocument();
    expect(screen.getByLabelText('Trades per minute')).toHaveTextContent('0BPM');
    expect(screen.getByRole('img', { name: 'No recent trades' })).toBeInTheDocument();
  });
});
