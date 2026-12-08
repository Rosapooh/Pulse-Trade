import { act, screen, waitFor, within } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { describe, expect, it, vi } from 'vitest';
import App from './App';
import { ApiError } from './api/client';
import { topics } from './api/stream';
import { book, fakeApi, order, renderWithServices, trade } from './test/fakes';

/** Whole-app flows with a fake backend: the API is mocked and live messages are pushed by hand. */
describe('App', () => {
  it('shows public market data and a sign-in form when signed out', async () => {
    const api = fakeApi({
      orderBook: vi.fn().mockResolvedValue(book('BTC-USD', 1, [['50000', '1']], [['50010', '2']])),
      trades: vi.fn().mockResolvedValue([trade(1, '50005', '0.1')]),
    });
    renderWithServices(<App />, { api });

    expect(await screen.findByRole('form', { name: 'Sign in' })).toBeInTheDocument();
    expect(await screen.findByText('50010')).toBeInTheDocument();
    expect(screen.getByLabelText('Trade 1: buy 0.1 at 50005')).toBeInTheDocument();
    expect(screen.queryByRole('form', { name: 'Place order' })).not.toBeInTheDocument();
    expect(screen.getByText('Not signed in')).toBeInTheDocument();
  });

  it('signs in, reconnects the stream with the token, and shows the trading panel', async () => {
    const { api, streams } = renderWithServices(<App />);

    await userEvent.type(await screen.findByLabelText('Username'), 'alice');
    await userEvent.type(screen.getByLabelText('Password'), 'alice123');
    await userEvent.click(screen.getByRole('button', { name: 'Sign in' }));

    expect(api.login).toHaveBeenCalledWith('alice', 'alice123');
    expect(await screen.findByRole('form', { name: 'Place order' })).toBeInTheDocument();
    expect(screen.getByText('alice')).toBeInTheDocument();
    await waitFor(() => expect(streams.at(-1)?.token).toBe('token-alice'));
    expect(streams[0].closed).toBe(true); // the anonymous stream was replaced
    expect(api.listOrders).toHaveBeenCalled();
  });

  it('shows a failed sign-in', async () => {
    const api = fakeApi({ login: vi.fn().mockRejectedValue(new ApiError(401, 'Authentication failed', 'Invalid username or password')) });
    renderWithServices(<App />, { api });

    await userEvent.type(await screen.findByLabelText('Username'), 'alice');
    await userEvent.type(screen.getByLabelText('Password'), 'nope');
    await userEvent.click(screen.getByRole('button', { name: 'Sign in' }));

    expect(await screen.findByRole('alert')).toHaveTextContent('Invalid username or password');
  });

  it('end to end: place an order, then see live fill and trade updates', async () => {
    const placed = order({ orderId: 42, side: 'SELL', price: '50010', quantity: '1' });
    const api = fakeApi({ placeOrder: vi.fn().mockResolvedValue({ order: placed, trades: [] }) });
    const { stream } = renderWithServices(<App />, { api, signedInAs: 'alice' });

    await waitFor(() => expect(stream().isSubscribed(topics.myOrders)).toBe(true));
    stream().emit(topics.orderBook('BTC-USD'), book('BTC-USD', 1, [], [['50010', '1']]));

    // clicking a book level fills the price field
    await userEvent.click(await screen.findByRole('button', { name: 'Sell' }));
    await userEvent.click(await screen.findByText('50010'));
    expect(screen.getByRole('textbox', { name: /price/i })).toHaveValue('50010');
    await userEvent.type(screen.getByRole('textbox', { name: /quantity/i }), '0.5'); // alice has 0.6 BTC available
    await userEvent.click(screen.getByRole('button', { name: 'Sell BTC' }));

    const myOrders = screen.getByRole('region', { name: 'My orders' });
    expect(await within(myOrders).findByLabelText('Order 42')).toHaveTextContent('Open');

    // a counterparty lifts the offer: private update + public trade arrive over the stream
    stream().emit(topics.myOrders, { ...placed, status: 'FILLED', filledQuantity: '1', remainingQuantity: '0',
      averagePrice: '50010', updatedAt: '2026-12-06T10:00:05Z' });
    stream().emit(topics.trades('BTC-USD'), trade(7, '50010', '1', 'BUY'));

    await userEvent.click(within(myOrders).getByRole('tab', { name: 'All' }));
    expect(within(myOrders).getByLabelText('Order 42')).toHaveTextContent('Filled');
    expect(screen.getByLabelText('Trade 7: buy 1 at 50010')).toBeInTheDocument();
  });

  it('switching instrument resubscribes to that symbol', async () => {
    const { stream, api } = renderWithServices(<App />);
    await userEvent.click(await screen.findByRole('button', { name: /^ETH\/USD/ }));

    await waitFor(() => expect(stream().isSubscribed(topics.orderBook('ETH-USD'))).toBe(true));
    expect(stream().isSubscribed(topics.orderBook('BTC-USD'))).toBe(false);
    expect(api.orderBook).toHaveBeenLastCalledWith('ETH-USD', 50);
  });

  it('notifies with a toast when a resting order fills later', async () => {
    const resting = order({ orderId: 50, side: 'BUY', price: '50000', quantity: '1' });
    const api = fakeApi({ listOrders: vi.fn().mockResolvedValue([resting]) });
    const { stream } = renderWithServices(<App />, { api, signedInAs: 'alice' });
    const myOrders = await screen.findByRole('region', { name: 'My orders' });
    await within(myOrders).findByLabelText('Order 50');

    stream().emit(topics.myOrders, { ...resting, status: 'PARTIALLY_FILLED', filledQuantity: '0.4',
      remainingQuantity: '0.6', averagePrice: '50000', updatedAt: '2026-12-06T10:00:05Z' });

    const toasts = screen.getByRole('log', { name: 'Notifications' });
    expect(await within(toasts).findByText('Order #50 partially filled')).toBeInTheDocument();
    expect(within(toasts).getByText('Bought 0.4 BTC · avg 50000')).toBeInTheDocument();

    await userEvent.click(within(toasts).getByRole('button', { name: 'Dismiss notification' }));
    expect(within(toasts).queryByText('Order #50 partially filled')).not.toBeInTheDocument();
  });

  it('anyone can try it as a guest in one click, and comes back to the same guest account', async () => {
    const { api, session } = renderWithServices(<App />);

    await userEvent.click(await screen.findByRole('button', { name: 'Try it as a guest' }));

    expect(api.guest).toHaveBeenCalledTimes(1);
    expect(await screen.findByRole('form', { name: 'Place order' })).toBeInTheDocument();
    expect(JSON.parse(localStorage.getItem('pulse.guest.v1')!)).toEqual({ username: 'guest-abc234', password: 'guest-secret' });

    act(() => session.clear()); // signed out (or the token expired): the browser still knows the guest
    await userEvent.click(await screen.findByRole('button', { name: 'Continue as guest-abc234' }));
    expect(api.login).toHaveBeenCalledWith('guest-abc234', 'guest-secret');
    expect(api.guest).toHaveBeenCalledTimes(1);
  });

  it('makes a new guest if the saved one is no longer known to the server', async () => {
    localStorage.setItem('pulse.guest.v1', JSON.stringify({ username: 'guest-old111', password: 'x' }));
    const api = fakeApi({ login: vi.fn().mockRejectedValue(new ApiError(401, 'Authentication failed', '')) });
    renderWithServices(<App />, { api });

    await userEvent.click(await screen.findByRole('button', { name: 'Continue as guest-old111' }));

    await waitFor(() => expect(api.guest).toHaveBeenCalled());
    expect(JSON.parse(localStorage.getItem('pulse.guest.v1')!).username).toBe('guest-abc234');
  });

  it('creates an account and signs in, showing the server\'s reason if the name is taken', async () => {
    const api = fakeApi({ register: vi.fn()
      .mockRejectedValueOnce(new ApiError(409, 'Sign-up rejected', 'That username is taken',
        [{ field: 'username', code: 'USERNAME_TAKEN', message: 'That username is taken' }]))
      .mockResolvedValue({ accessToken: 'token-new', tokenType: 'Bearer', expiresIn: 3600 }) });
    renderWithServices(<App />, { api });

    await userEvent.click(await screen.findByRole('tab', { name: 'Create account' }));
    const form = screen.getByRole('form', { name: 'Create account' });
    await userEvent.type(within(form).getByLabelText('Username'), 'Carol');
    await userEvent.type(within(form).getByLabelText('Password'), 'correct horse');
    await userEvent.click(within(form).getByRole('button', { name: 'Create account' }));

    expect(api.register).toHaveBeenCalledWith('carol', 'correct horse');
    expect(await screen.findByRole('alert')).toHaveTextContent('That username is taken');
    await userEvent.click(within(form).getByRole('button', { name: 'Create account' }));
    expect(await screen.findByRole('form', { name: 'Place order' })).toBeInTheDocument();
  });

  it('shows the ticker and chart from the shared trade feed', async () => {
    const api = fakeApi({ trades: vi.fn().mockResolvedValue([trade(2, '50010', '0.5'), trade(1, '50000', '1')]) });
    renderWithServices(<App />, { api });

    expect(await screen.findByLabelText('Last price')).toHaveTextContent('50010');
    expect(screen.getByRole('img', { name: 'Price chart, last price 50010' })).toBeInTheDocument();
    expect(api.trades).toHaveBeenCalledTimes(1); // one feed shared by ticker, chart and tape
  });

  it('anchors the order form price range to the live index price and follows its updates', async () => {
    const { stream } = renderWithServices(<App />, { signedInAs: 'alice' });

    // From GET /api/reference: BTC 50,000 → ±10%
    expect(await screen.findByText('Allowed 45000 – 55000 (±10% of index price 50000)')).toBeInTheDocument();
    expect(screen.getByLabelText('Index price')).toHaveTextContent('50000');

    // A live update pushed over WebSocket moves the range and the ticker
    stream().emit(topics.reference('BTC-USD'),
      { symbol: 'BTC-USD', price: '47695.57', source: 'coinbase', timestamp: '2026-12-07T10:00:02Z', stale: false });
    // ±10% of 47695.57 is 42926.013 – 52465.127; shown rounded inwards to the 0.01 tick (enterable prices)
    expect(await screen.findByText('Allowed 42926.02 – 52465.12 (±10% of index price 47695.57)')).toBeInTheDocument();
    expect(screen.getByLabelText('Index price')).toHaveTextContent('47695.57');
  });

  it('carries the Pulse Trade brand: wordmark, market pulse and honest footer', async () => {
    renderWithServices(<App />);

    expect(await screen.findByRole('heading', { name: 'Pulse Trade', level: 1 })).toBeInTheDocument();
    expect(screen.getByRole('region', { name: 'Market pulse' })).toBeInTheDocument();
    expect(screen.getByRole('heading', { name: 'Welcome to Pulse Trade' })).toBeInTheDocument();
    expect(screen.getByText(/Simulated trading, no real money/)).toBeInTheDocument();
  });

  it('signing out returns to the sign-in form', async () => {
    renderWithServices(<App />, { signedInAs: 'alice' });

    await userEvent.click(await screen.findByRole('button', { name: 'Sign out' }));

    expect(await screen.findByRole('form', { name: 'Sign in' })).toBeInTheDocument();
  });
});
