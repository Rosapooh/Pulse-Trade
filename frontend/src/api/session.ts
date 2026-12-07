export interface Session {
  username: string;
  token: string;
  /** Epoch millis after which the token is no longer accepted. */
  expiresAt: number;
}

const KEY = 'ome.session';

/**
 * The logged-in user. Kept in sessionStorage: it survives a page reload but not closing the
 * tab, and is not shared across tabs. Expired sessions are treated as logged out.
 */
export class SessionStore {
  private session: Session | null;
  private readonly listeners = new Set<() => void>();

  constructor(private readonly now: () => number = Date.now) {
    this.session = load();
  }

  get = (): Session | null => {
    if (this.session && this.session.expiresAt <= this.now()) {
      this.clear();
    }
    return this.session;
  };

  set(session: Session): void {
    this.session = session;
    sessionStorage.setItem(KEY, JSON.stringify(session));
    this.emit();
  }

  clear(): void {
    if (this.session === null) {
      return;
    }
    this.session = null;
    sessionStorage.removeItem(KEY);
    this.emit();
  }

  subscribe = (listener: () => void): (() => void) => {
    this.listeners.add(listener);
    return () => this.listeners.delete(listener);
  };

  private emit(): void {
    this.listeners.forEach((l) => l());
  }
}

function load(): Session | null {
  try {
    const raw = sessionStorage.getItem(KEY);
    return raw ? (JSON.parse(raw) as Session) : null;
  } catch {
    return null;
  }
}
