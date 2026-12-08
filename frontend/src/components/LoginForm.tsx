import { useState, type FormEvent } from 'react';
import { ApiError } from '../api/client';
import type { TokenResponse } from '../api/types';
import { useServices } from '../hooks/services';
import { message } from '../hooks/useMarketData';
import { LockIcon, LogoMark } from './Icons';

/** The guest account this browser created, so a returning visitor gets the same portfolio. */
const GUEST_KEY = 'pulse.guest.v1';

interface SavedGuest {
  username: string;
  password: string;
}

function savedGuest(): SavedGuest | null {
  try {
    const raw = localStorage.getItem(GUEST_KEY);
    return raw ? (JSON.parse(raw) as SavedGuest) : null;
  } catch {
    return null;
  }
}

type Mode = 'signin' | 'signup';

/**
 * Sign in, create an account, or try Pulse Trade as a guest in one click: anyone with the link
 * can trade (with virtual funds).
 */
export function LoginForm() {
  const { api, session } = useServices();
  const [mode, setMode] = useState<Mode>('signin');
  const [username, setUsername] = useState('');
  const [password, setPassword] = useState('');
  const [error, setError] = useState<string | null>(null);
  const [busy, setBusy] = useState(false);
  const guest = savedGuest();

  function start(user: string, res: TokenResponse) {
    session.set({ username: user, token: res.accessToken, expiresAt: Date.now() + res.expiresIn * 1000 });
  }

  async function run(action: () => Promise<void>) {
    setBusy(true);
    setError(null);
    try {
      await action();
    } catch (err) {
      const reason = err instanceof ApiError && err.errors.length > 0 ? err.errors[0].message : message(err);
      setError(reason);
      setBusy(false);
    }
  }

  function submit(e: FormEvent) {
    e.preventDefault();
    const user = username.trim().toLowerCase();
    void run(async () => {
      const res = mode === 'signin' ? await api.login(user, password) : await api.register(user, password);
      start(user, res);
    });
  }

  function tryAsGuest() {
    void run(async () => {
      if (guest) {
        try {
          start(guest.username, await api.login(guest.username, guest.password));
          return;
        } catch (err) {
          if (!(err instanceof ApiError && err.status === 401)) throw err;
          localStorage.removeItem(GUEST_KEY); // the server no longer knows it: make a new one
        }
      }
      const created = await api.guest();
      localStorage.setItem(GUEST_KEY, JSON.stringify({ username: created.username, password: created.password }));
      start(created.username, created);
    });
  }

  function switchMode(next: Mode) {
    setMode(next);
    setError(null);
  }

  const signup = mode === 'signup';
  return (
    <form className="panel login" onSubmit={submit} aria-label={signup ? 'Create account' : 'Sign in'}>
      <div className="login-head">
        <LogoMark size={36} />
        <div>
          <h2>Welcome to <span className="wordmark-pulse">Pulse</span> Trade</h2>
          <p className="muted small">Trade crypto at live prices with virtual money.</p>
        </div>
      </div>

      <button type="button" className="submit primary" disabled={busy} onClick={tryAsGuest}>
        {guest ? `Continue as ${guest.username}` : 'Try it as a guest'}
      </button>
      <span className="muted small center-text">No sign-up needed. Your guest portfolio is kept in this browser.</span>

      <div className="login-divider" aria-hidden="true"><span>or</span></div>

      <div className="type-tabs" role="tablist" aria-label="Account">
        <button type="button" role="tab" aria-selected={!signup} onClick={() => switchMode('signin')}>Sign in</button>
        <button type="button" role="tab" aria-selected={signup} onClick={() => switchMode('signup')}>Create account</button>
      </div>
      <label className="field">
        <span className="field-label">Username</span>
        <span className="input-group">
          <input value={username} onChange={(e) => setUsername(e.target.value)} autoComplete="username" required
                 maxLength={20} aria-describedby={signup ? 'username-rules' : undefined} />
        </span>
      </label>
      {signup && <span id="username-rules" className="field-note">Username: 3–20 characters, letters, digits, _ or -</span>}
      <label className="field">
        <span className="field-label">Password</span>
        <span className="input-group">
          <input type="password" value={password} onChange={(e) => setPassword(e.target.value)}
                 autoComplete={signup ? 'new-password' : 'current-password'} required minLength={signup ? 8 : undefined}
                 aria-describedby={signup ? 'password-rules' : undefined} />
          <span className="input-unit" aria-hidden="true"><LockIcon size={14} /></span>
        </span>
      </label>
      {signup && <span id="password-rules" className="field-note">Password: at least 8 characters</span>}
      {error && <p role="alert" className="result result-error">{error}</p>}
      <button type="submit" className="submit ghost-button" disabled={busy}>
        {busy ? 'Please wait…' : signup ? 'Create account' : 'Sign in'}
      </button>
    </form>
  );
}
