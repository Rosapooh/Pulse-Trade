import type {
  Account,
  FieldError,
  GuestResponse,
  Instrument,
  Order,
  OrderBookMessage,
  PlaceOrderRequest,
  PlaceOrderResponse,
  ReferencePrice,
  TokenResponse,
  Trade,
} from './types';

/** A non-2xx response, parsed from the backend's RFC 9457 problem+json body when present. */
export class ApiError extends Error {
  constructor(
    readonly status: number,
    readonly title: string,
    readonly detail: string,
    readonly errors: FieldError[] = [],
  ) {
    super(detail || title || `HTTP ${status}`);
    this.name = 'ApiError';
  }

  /** Errors for one field (e.g. "price"), for showing next to the input. */
  forField(field: string): FieldError[] {
    return this.errors.filter((e) => e.field === field);
  }
}

export interface ApiClientOptions {
  /** '' in the browser (same origin via the Vite proxy); a full URL in Node tests. */
  baseUrl?: string;
  getToken?: () => string | null;
  /** Called on 401 for authenticated calls (e.g. token expired) so the app can log out. */
  onUnauthorized?: () => void;
  fetchImpl?: typeof fetch;
}

/** Typed wrapper around the REST API. */
export class ApiClient {
  private readonly baseUrl: string;
  private readonly getToken: () => string | null;
  private readonly onUnauthorized: () => void;
  private readonly fetchImpl: typeof fetch;

  constructor(options: ApiClientOptions = {}) {
    this.baseUrl = options.baseUrl ?? '';
    this.getToken = options.getToken ?? (() => null);
    this.onUnauthorized = options.onUnauthorized ?? (() => {});
    this.fetchImpl = options.fetchImpl ?? ((...args) => fetch(...args));
  }

  login(username: string, password: string): Promise<TokenResponse> {
    return this.request('POST', '/api/auth/token', { body: { username, password }, auth: false });
  }

  /** Creates an account and returns a token for it (signed in at once). */
  register(username: string, password: string): Promise<TokenResponse> {
    return this.request('POST', '/api/auth/register', { body: { username, password }, auth: false });
  }

  /** Creates a guest account with a random name and password. */
  guest(): Promise<GuestResponse> {
    return this.request('POST', '/api/auth/guest', { auth: false });
  }

  instruments(): Promise<Instrument[]> {
    return this.request('GET', '/api/instruments', { auth: false });
  }

  orderBook(symbol: string, depth = 20): Promise<OrderBookMessage> {
    return this.request('GET', `/api/orderbook/${encodeURIComponent(symbol)}?depth=${depth}`, { auth: false });
  }

  trades(symbol: string, limit = 50): Promise<Trade[]> {
    return this.request('GET', `/api/trades/${encodeURIComponent(symbol)}?limit=${limit}`, { auth: false });
  }

  referencePrice(symbol: string): Promise<ReferencePrice> {
    return this.request('GET', `/api/reference/${encodeURIComponent(symbol)}`, { auth: false });
  }

  placeOrder(order: PlaceOrderRequest): Promise<PlaceOrderResponse> {
    return this.request('POST', '/api/orders', { body: order });
  }

  listOrders(status: 'OPEN' | 'ALL' = 'ALL', limit = 100): Promise<Order[]> {
    return this.request('GET', `/api/orders?status=${status}&limit=${limit}`);
  }

  account(): Promise<Account> {
    return this.request('GET', '/api/account');
  }

  /** Adds virtual funds (paper trading); returns the updated portfolio. */
  deposit(asset: string, amount: string): Promise<Account> {
    return this.request('POST', '/api/account/deposits', { body: { asset, amount } });
  }

  cancelOrder(orderId: number): Promise<Order> {
    return this.request('DELETE', `/api/orders/${orderId}`);
  }

  private async request<T>(
    method: string,
    path: string,
    { body, auth = true }: { body?: unknown; auth?: boolean } = {},
  ): Promise<T> {
    const headers: Record<string, string> = { Accept: 'application/json' };
    if (body !== undefined) {
      headers['Content-Type'] = 'application/json';
    }
    const token = auth ? this.getToken() : null;
    if (token) {
      headers.Authorization = `Bearer ${token}`;
    }

    let response: Response;
    try {
      response = await this.fetchImpl(this.baseUrl + path, {
        method,
        headers,
        body: body === undefined ? undefined : JSON.stringify(body),
      });
    } catch {
      throw new ApiError(0, 'Network error', 'Cannot reach the server');
    }

    if (response.ok) {
      return (response.status === 204 ? undefined : await response.json()) as T;
    }
    if (response.status === 401 && auth) {
      this.onUnauthorized();
    }
    throw await toApiError(response);
  }
}

async function toApiError(response: Response): Promise<ApiError> {
  try {
    const problem = await response.json();
    return new ApiError(
      response.status,
      problem.title ?? response.statusText,
      problem.detail ?? '',
      Array.isArray(problem.errors) ? problem.errors : [],
    );
  } catch {
    return new ApiError(response.status, response.statusText || 'Error', '');
  }
}
