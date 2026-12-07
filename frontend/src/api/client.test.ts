import { describe, expect, it, vi } from 'vitest';
import { ApiClient, ApiError } from './client';
import { SessionStore } from './session';

function response(status: number, body?: unknown, contentType = 'application/json'): Response {
  return new Response(body === undefined ? null : JSON.stringify(body), {
    status,
    headers: { 'Content-Type': contentType },
  });
}

function client(fetchImpl: ReturnType<typeof vi.fn>, token: string | null = 'jwt', onUnauthorized = vi.fn()) {
  return { api: new ApiClient({ fetchImpl, getToken: () => token, onUnauthorized }), onUnauthorized };
}

describe('ApiClient', () => {
  it('sends the bearer token and JSON body for authenticated calls', async () => {
    const fetchImpl = vi.fn().mockResolvedValue(response(201, { order: { orderId: 7 }, trades: [] }));
    const { api } = client(fetchImpl);

    const res = await api.placeOrder({ symbol: 'BTC-USD', side: 'BUY', type: 'LIMIT', price: '50000', quantity: '1' });

    expect(res.order.orderId).toBe(7);
    const [url, init] = fetchImpl.mock.calls[0];
    expect(url).toBe('/api/orders');
    expect(init.method).toBe('POST');
    expect(init.headers.Authorization).toBe('Bearer jwt');
    expect(JSON.parse(init.body)).toEqual({ symbol: 'BTC-USD', side: 'BUY', type: 'LIMIT', price: '50000', quantity: '1' });
  });

  it('does not send the token to public endpoints', async () => {
    const fetchImpl = vi.fn().mockResolvedValue(response(200, []));
    await client(fetchImpl).api.trades('BTC-USD', 10);

    expect(fetchImpl.mock.calls[0][0]).toBe('/api/trades/BTC-USD?limit=10');
    expect(fetchImpl.mock.calls[0][1].headers.Authorization).toBeUndefined();
  });

  it('turns problem+json into an ApiError with field errors', async () => {
    const fetchImpl = vi.fn().mockResolvedValue(response(400, {
      title: 'Order rejected', detail: 'Order request is invalid',
      errors: [{ field: 'price', code: 'INVALID_TICK_SIZE', message: 'Price must be a multiple of 0.01' }],
    }, 'application/problem+json'));

    const err = await client(fetchImpl).api.placeOrder({ symbol: 'X', side: 'BUY', type: 'LIMIT', quantity: '1' })
      .catch((e) => e);

    expect(err).toBeInstanceOf(ApiError);
    expect(err.status).toBe(400);
    expect(err.message).toBe('Order request is invalid');
    expect(err.forField('price')[0].code).toBe('INVALID_TICK_SIZE');
    expect(err.forField('quantity')).toEqual([]);
  });

  it('calls onUnauthorized on 401 for authenticated calls only', async () => {
    const fetchImpl = vi.fn().mockResolvedValue(response(401, { title: 'Unauthorized' }));
    const { api, onUnauthorized } = client(fetchImpl);

    await expect(api.listOrders()).rejects.toBeInstanceOf(ApiError);
    expect(onUnauthorized).toHaveBeenCalledTimes(1);

    await expect(api.login('alice', 'wrong')).rejects.toMatchObject({ status: 401 });
    expect(onUnauthorized).toHaveBeenCalledTimes(1); // a failed login is not a session expiry
  });

  it('handles non-JSON error bodies and network failures', async () => {
    const htmlError = vi.fn().mockResolvedValue(new Response('<html>Bad gateway</html>', { status: 502, statusText: 'Bad Gateway' }));
    await expect(client(htmlError).api.instruments()).rejects.toMatchObject({ status: 502, title: 'Bad Gateway' });

    const offline = vi.fn().mockRejectedValue(new TypeError('Failed to fetch'));
    await expect(client(offline).api.instruments()).rejects.toMatchObject({ status: 0, message: 'Cannot reach the server' });
  });

  it('encodes path segments', async () => {
    const fetchImpl = vi.fn().mockResolvedValue(response(200, {}));
    await client(fetchImpl).api.orderBook('A/B', 5);
    expect(fetchImpl.mock.calls[0][0]).toBe('/api/orderbook/A%2FB?depth=5');
  });
});

describe('SessionStore', () => {
  it('persists to sessionStorage and notifies subscribers', () => {
    const store = new SessionStore();
    const listener = vi.fn();
    store.subscribe(listener);

    store.set({ username: 'alice', token: 't', expiresAt: Date.now() + 60_000 });

    expect(listener).toHaveBeenCalledTimes(1);
    expect(new SessionStore().get()?.username).toBe('alice'); // survives a reload
    store.clear();
    expect(new SessionStore().get()).toBeNull();
  });

  it('treats an expired session as signed out', () => {
    let now = 1_000;
    const store = new SessionStore(() => now);
    store.set({ username: 'alice', token: 't', expiresAt: 2_000 });
    expect(store.get()).not.toBeNull();

    now = 2_000;
    expect(store.get()).toBeNull();
  });
});
