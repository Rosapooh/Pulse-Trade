import { render, screen, waitFor, within } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { describe, expect, it, vi } from 'vitest';
import App from '../App';
import { ApiError } from '../api/client';
import { topics } from '../api/stream';
import { emptyBook, onSnapshot } from '../lib/orderBook';
import { ACCOUNT, BTC, book, fakeApi, renderWithServices } from '../test/fakes';
import { OrderForm } from './OrderForm';
import { Portfolio } from './Portfolio';
import { PriceChart } from './PriceChart';

const quantity = () => screen.getByRole('textbox', { name: /quantity/i });
const price = () => screen.getByRole('textbox', { name: /price/i });

describe('Portfolio', () => {
  it('shows total value, trading P&L and what open orders hold', () => {
    renderWithServices(<Portfolio account={ACCOUNT} />);

    expect(screen.getByLabelText('Total value')).toHaveTextContent('$150,000.00');
    const pnl = screen.getByLabelText('Trading P&L');
    expect(pnl).toHaveTextContent('+$1,000.00 (+0.67%)');
    expect(pnl).toHaveClass('buy');
    const btc = within(screen.getByLabelText('BTC balance'));
    expect(btc.getByText('0.6')).toBeInTheDocument();          // available
    expect(btc.getByText('0.4')).toHaveClass('held');          // in orders
  });

  it('shows a loss in red and a loading state', () => {
    const { rerender } = renderWithServices(<Portfolio account={{ ...ACCOUNT, pnlUsd: '-250.5' }} />);
    expect(screen.getByLabelText('Trading P&L')).toHaveTextContent('−$250.50');
    expect(screen.getByLabelText('Trading P&L')).toHaveClass('sell');

    rerender(<Portfolio account={null} />);
    expect(screen.getByText('Loading balances…')).toBeInTheDocument();
  });
});

describe('Deposits (accounts start empty)', () => {
  const EMPTY = { ...ACCOUNT, balances: [], totalValueUsd: '0', startingValueUsd: '0', pnlUsd: '0' };

  it('shows an empty account and adds funds through the deposit form', async () => {
    const funded = { ...EMPTY, balances: [{ asset: 'USD', total: '10000', available: '10000', held: '0', priceUsd: '1', valueUsd: '10000' }],
      totalValueUsd: '10000', startingValueUsd: '10000' };
    const api = fakeApi({ deposit: vi.fn().mockResolvedValue(funded) });
    const onDeposited = vi.fn();
    renderWithServices(<Portfolio account={EMPTY} assets={['USD', 'BTC']} onDeposited={onDeposited} />, { api, signedInAs: 'alice' });

    expect(screen.getByText('Your account is empty')).toBeInTheDocument();
    await userEvent.click(screen.getByRole('button', { name: '$10,000' }));
    expect(screen.getByRole('textbox', { name: 'Deposit amount' })).toHaveValue('10000');
    await userEvent.click(screen.getByRole('button', { name: 'Deposit' }));

    expect(api.deposit).toHaveBeenCalledWith('USD', '10000');
    await waitFor(() => expect(onDeposited).toHaveBeenCalledWith(funded));
    expect(screen.getByRole('textbox', { name: 'Deposit amount' })).toHaveValue('');
  });

  it('checks the amount and shows the server\'s reason when a deposit is refused', async () => {
    const api = fakeApi({ deposit: vi.fn().mockRejectedValue(new ApiError(400, 'Deposit rejected', '',
      [{ field: 'amount', code: 'MAX_DEPOSIT_EXCEEDED', message: 'A single deposit can be worth at most 1000000 USD' }])) });
    renderWithServices(<Portfolio account={EMPTY} assets={['USD', 'BTC']} />, { api, signedInAs: 'alice' });

    await userEvent.click(screen.getByRole('button', { name: 'Deposit' }));
    expect(screen.getByRole('alert')).toHaveTextContent('Enter a positive amount');
    expect(api.deposit).not.toHaveBeenCalled();

    await userEvent.selectOptions(screen.getByRole('combobox', { name: 'Deposit asset' }), 'BTC');
    expect(screen.queryByRole('group', { name: 'Quick amounts' })).not.toBeInTheDocument(); // USD only
    await userEvent.type(screen.getByRole('textbox', { name: 'Deposit amount' }), '50');
    await userEvent.click(screen.getByRole('button', { name: 'Deposit' }));

    expect(api.deposit).toHaveBeenCalledWith('BTC', '50');
    expect(await screen.findByRole('alert')).toHaveTextContent('A single deposit can be worth at most 1000000 USD');
  });

  it('tells a trader with no funds how to get some', async () => {
    renderWithServices(<OrderForm instrument={BTC} available={{ base: '0', quote: '0' }} referencePrice="50000" />, { signedInAs: 'alice' });

    expect(screen.getByText('No USD yet: deposit some in your Portfolio.')).toBeInTheDocument();
    await userEvent.click(screen.getByRole('button', { name: 'Sell' }));
    expect(screen.getByText('No BTC yet: deposit some in your Portfolio or buy it first.')).toBeInTheDocument();
  });
});

describe('Order form with balances', () => {
  const available = { base: '0.6', quote: '75000' };

  it('shows what is available for the chosen side', async () => {
    renderWithServices(<OrderForm instrument={BTC} available={available} referencePrice="50000" />, { signedInAs: 'alice' });

    expect(screen.getByLabelText('Available balance')).toHaveTextContent('75000 USD');
    await userEvent.click(screen.getByRole('button', { name: 'Sell' }));
    expect(screen.getByLabelText('Available balance')).toHaveTextContent('0.6 BTC');
  });

  it('fills an affordable quantity from the share buttons', async () => {
    renderWithServices(<OrderForm instrument={BTC} available={available} referencePrice="50000" />, { signedInAs: 'alice' });

    await userEvent.type(price(), '48000');
    await userEvent.click(screen.getByRole('button', { name: 'Max' }));
    expect(quantity()).toHaveValue('1.5625');                  // 75,000 / 48,000
    await userEvent.click(screen.getByRole('button', { name: '25%' }));
    expect(quantity()).toHaveValue('0.3906');                  // rounded DOWN to the 0.0001 lot

    await userEvent.click(screen.getByRole('button', { name: 'Sell' }));
    await userEvent.click(screen.getByRole('button', { name: '50%' }));
    expect(quantity()).toHaveValue('0.3');
  });

  it('blocks orders the balance cannot cover before calling the server', async () => {
    const api = fakeApi();
    renderWithServices(<OrderForm instrument={BTC} available={available} referencePrice="50000" />, { api, signedInAs: 'alice' });

    await userEvent.type(price(), '50000');
    await userEvent.type(quantity(), '2');
    await userEvent.click(screen.getByRole('button', { name: 'Buy BTC' }));

    expect(screen.getByText('Insufficient USD: available 75000, needs 100000')).toBeInTheDocument();
    expect(api.placeOrder).not.toHaveBeenCalled();
  });
});

describe('Depth chart tab', () => {
  it('switches the chart panel between price and depth', async () => {
    const state = onSnapshot(emptyBook('BTC-USD'), book('BTC-USD', 1, [['49990', '1'], ['49980', '2']], [['50010', '1.5']]));
    render(<PriceChart symbol="BTC-USD" trades={[]} book={state} />);

    expect(screen.getByRole('tab', { name: 'Price' })).toHaveAttribute('aria-selected', 'true');
    await userEvent.click(screen.getByRole('tab', { name: 'Depth' }));

    expect(screen.getByRole('img', { name: 'Depth chart' })).toBeInTheDocument();
    expect(screen.getByText('Cumulative size by price')).toBeInTheDocument();
  });
});

describe('Pulse Alerts (whole app)', () => {
  it('creates an alert, fires it on a live price update, then re-arms and deletes it', async () => {
    const { stream } = renderWithServices(<App />, { api: fakeApi() });
    const panel = await screen.findByRole('region', { name: 'Pulse alerts' });
    expect(within(panel).getByText('No alerts yet')).toBeInTheDocument();

    await userEvent.selectOptions(within(panel).getByRole('combobox', { name: 'Alert condition' }), 'price-above');
    await userEvent.type(within(panel).getByRole('textbox', { name: 'Alert value' }), '51000');
    await userEvent.click(within(panel).getByRole('button', { name: 'Add alert' }));

    const item = within(panel).getByLabelText('Alert BTC-USD Price ≥ 51000');
    expect(item).toHaveTextContent('Armed');
    expect(JSON.parse(localStorage.getItem('pulse.alerts.v1')!)).toHaveLength(1); // survives a reload

    stream().emit(topics.reference('BTC-USD'),
      { symbol: 'BTC-USD', price: '51000.5', source: 'coinbase', timestamp: '2026-12-07T10:00:00Z', stale: false });

    const toasts = screen.getByRole('log', { name: 'Notifications' });
    expect(await within(toasts).findByText('BTC-USD is above 51000 (now 51000.5)')).toBeInTheDocument();
    await waitFor(() => expect(item).toHaveTextContent(/Fired/));

    // Re-armed while BTC is still above 51,000: it must NOT fire again immediately...
    await userEvent.click(within(panel).getByRole('button', { name: 'Re-arm' }));
    await waitFor(() => expect(item).toHaveTextContent('waiting for the next crossing'));
    // ...it fires again only after the price drops back below and crosses up once more.
    stream().emit(topics.reference('BTC-USD'),
      { symbol: 'BTC-USD', price: '50900', source: 'coinbase', timestamp: '2026-12-07T10:00:02Z', stale: false });
    await waitFor(() => expect(item).not.toHaveTextContent('waiting'));
    expect(item).toHaveTextContent('Armed');
    stream().emit(topics.reference('BTC-USD'),
      { symbol: 'BTC-USD', price: '51100', source: 'coinbase', timestamp: '2026-12-07T10:00:04Z', stale: false });
    await waitFor(() => expect(item).toHaveTextContent(/Fired/));
    await userEvent.click(within(panel).getByRole('button', { name: 'Delete alert Price ≥ 51000' }));
    expect(within(panel).getByText('No alerts yet')).toBeInTheDocument();
  });

  it('rejects an invalid alert value', async () => {
    renderWithServices(<App />);
    const panel = await screen.findByRole('region', { name: 'Pulse alerts' });

    await userEvent.type(within(panel).getByRole('textbox', { name: 'Alert value' }), 'abc');
    await userEvent.click(within(panel).getByRole('button', { name: 'Add alert' }));

    expect(within(panel).getByText('Enter a positive number')).toBeInTheDocument();
  });
});

describe('Portfolio in the app', () => {
  it('appears after sign-in and updates from the live account feed', async () => {
    const { stream } = renderWithServices(<App />, { signedInAs: 'alice' });
    expect(await screen.findByLabelText('Total value')).toHaveTextContent('$150,000.00');

    stream().emit(topics.myAccount, { ...ACCOUNT, totalValueUsd: '151234.5', pnlUsd: '2234.5' });

    await waitFor(() => expect(screen.getByLabelText('Total value')).toHaveTextContent('$151,234.50'));
    expect(screen.getByLabelText('Available balance')).toHaveTextContent('75000 USD'); // form uses the same balances
  });

  it('deposits from the app, confirms with a toast and offers every market\'s coin', async () => {
    const api = fakeApi({ deposit: vi.fn().mockResolvedValue({ ...ACCOUNT, totalValueUsd: '160000' }) });
    renderWithServices(<App />, { api, signedInAs: 'alice' });
    const asset = await screen.findByRole('combobox', { name: 'Deposit asset' });
    expect(within(asset).getAllByRole('option').map((o) => o.textContent)).toEqual(['USD', 'BTC', 'ETH']);

    await userEvent.type(screen.getByRole('textbox', { name: 'Deposit amount' }), '10000');
    await userEvent.click(screen.getByRole('button', { name: 'Deposit' }));

    const toasts = screen.getByRole('log', { name: 'Notifications' });
    expect(await within(toasts).findByText('10000 USD is now available to trade')).toBeInTheDocument();
    expect(screen.getByLabelText('Total value')).toHaveTextContent('$160,000.00');
  });

  it('is hidden when signed out', async () => {
    const api = fakeApi();
    renderWithServices(<App />, { api });
    await screen.findByRole('form', { name: 'Sign in' });

    expect(screen.queryByRole('region', { name: 'Portfolio' })).not.toBeInTheDocument();
    expect(api.account).not.toHaveBeenCalled();
    vi.restoreAllMocks();
  });
});
