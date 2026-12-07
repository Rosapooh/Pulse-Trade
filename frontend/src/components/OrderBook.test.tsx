import { screen, waitFor, within } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { describe, expect, it, vi } from 'vitest';
import { topics } from '../api/stream';
import { book, fakeApi, renderWithServices } from '../test/fakes';
import { OrderBook } from './OrderBook';

const BTC = 'BTC-USD';

function levels(section: 'Asks' | 'Bids') {
  return within(screen.getByLabelText(section)).queryAllByRole('row')
    .map((row) => within(row).getAllByRole('cell').map((c) => c.textContent).slice(0, 2).join(' x '));
}

describe('OrderBook', () => {
  it('shows the snapshot with best prices next to the spread', async () => {
    const api = fakeApi({
      orderBook: vi.fn().mockResolvedValue(book(BTC, 3, [['49990', '0.5'], ['50000', '1']], [['50010', '2'], ['50020', '3']])),
    });
    renderWithServices(<OrderBook symbol={BTC} />, { api });

    await waitFor(() => expect(levels('Bids')).toEqual(['50000 x 1', '49990 x 0.5']));
    expect(levels('Asks')).toEqual(['50020 x 3', '50010 x 2']); // best ask at the bottom, next to the spread
    expect(screen.getByLabelText('Spread')).toHaveTextContent('Spread 10');
  });

  it('subscribes before fetching and applies live deltas after the snapshot', async () => {
    let resolveSnapshot!: (b: ReturnType<typeof book>) => void;
    const api = fakeApi({ orderBook: vi.fn().mockReturnValue(new Promise((r) => { resolveSnapshot = r; })) });
    const { stream } = renderWithServices(<OrderBook symbol={BTC} />, { api });

    await waitFor(() => expect(stream().isSubscribed(topics.orderBook(BTC))).toBe(true));
    stream().emit(topics.orderBook(BTC), book(BTC, 4, [['50000', '9']]));  // already in the snapshot
    stream().emit(topics.orderBook(BTC), book(BTC, 6, [['49995', '1']]));  // newer: must survive

    resolveSnapshot(book(BTC, 5, [['50000', '2']]));
    await waitFor(() => expect(levels('Bids')).toEqual(['50000 x 2', '49995 x 1']));

    stream().emit(topics.orderBook(BTC), book(BTC, 7, [['50000', '0']]));
    expect(levels('Bids')).toEqual(['49995 x 1']);
  });

  it('refetches the snapshot after a reconnect', async () => {
    const api = fakeApi();
    api.orderBook
      .mockResolvedValueOnce(book(BTC, 1, [['100', '1']]))
      .mockResolvedValueOnce(book(BTC, 9, [['101', '4']]));
    const { stream } = renderWithServices(<OrderBook symbol={BTC} />, { api });
    await waitFor(() => expect(levels('Bids')).toEqual(['100 x 1']));

    stream().setStatus('connecting');
    stream().setStatus('connected');

    await waitFor(() => expect(levels('Bids')).toEqual(['101 x 4']));
    expect(api.orderBook).toHaveBeenCalledTimes(2);
  });

  it('clicking a level selects its price', async () => {
    const onPriceSelect = vi.fn();
    const api = fakeApi({ orderBook: vi.fn().mockResolvedValue(book(BTC, 1, [], [['50010.5', '1']])) });
    renderWithServices(<OrderBook symbol={BTC} onPriceSelect={onPriceSelect} />, { api });

    await userEvent.click(await screen.findByText('50010.5'));

    expect(onPriceSelect).toHaveBeenCalledWith('50010.5');
  });

  it('shows an error when the snapshot cannot be loaded', async () => {
    const api = fakeApi({ orderBook: vi.fn().mockRejectedValue(new Error('boom')) });
    renderWithServices(<OrderBook symbol={BTC} />, { api });

    expect(await screen.findByRole('alert')).toHaveTextContent('boom');
  });
});
