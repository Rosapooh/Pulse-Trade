import { useState, type FormEvent } from 'react';
import { useServices } from '../hooks/services';
import { message } from '../hooks/useMarketData';
import { LockIcon, LogoMark } from './Icons';

const DEMO_USERS = [
  { username: 'alice', password: 'alice123' },
  { username: 'bob', password: 'bob123' },
];

export function LoginForm() {
  const { api, session } = useServices();
  const [username, setUsername] = useState('');
  const [password, setPassword] = useState('');
  const [error, setError] = useState<string | null>(null);
  const [busy, setBusy] = useState(false);

  async function signIn(user: string, pass: string) {
    setBusy(true);
    setError(null);
    try {
      const res = await api.login(user.trim(), pass);
      session.set({ username: user.trim(), token: res.accessToken, expiresAt: Date.now() + res.expiresIn * 1000 });
    } catch (err) {
      setError(message(err));
      setBusy(false);
    }
  }

  function submit(e: FormEvent) {
    e.preventDefault();
    void signIn(username, password);
  }

  return (
    <form className="panel login" onSubmit={submit} aria-label="Sign in">
      <div className="login-head">
        <LogoMark size={36} />
        <div>
          <h2>Welcome to <span className="wordmark-pulse">Pulse</span> Trade</h2>
          <p className="muted small">Live prices are public. Sign in to place orders.</p>
        </div>
      </div>
      <label className="field">
        <span className="field-label">Username</span>
        <span className="input-group">
          <input value={username} onChange={(e) => setUsername(e.target.value)} autoComplete="username" required />
        </span>
      </label>
      <label className="field">
        <span className="field-label">Password</span>
        <span className="input-group">
          <input type="password" value={password} onChange={(e) => setPassword(e.target.value)}
                 autoComplete="current-password" required />
          <span className="input-unit" aria-hidden="true"><LockIcon size={14} /></span>
        </span>
      </label>
      {error && <p role="alert" className="result result-error">{error}</p>}
      <button type="submit" className="submit primary" disabled={busy}>{busy ? 'Signing in…' : 'Sign in'}</button>

      <div className="demo-users">
        <span className="muted small">Demo accounts</span>
        <div>
          {DEMO_USERS.map((u) => (
            <button key={u.username} type="button" className="ghost-button" disabled={busy}
                    onClick={() => void signIn(u.username, u.password)}>
              Continue as {u.username}
            </button>
          ))}
        </div>
      </div>
    </form>
  );
}
