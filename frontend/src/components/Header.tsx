import { useServices, useSession, useStream } from '../hooks/services';
import { LogoMark } from './Icons';

const STATUS_TEXT = { connected: 'Live', connecting: 'Connecting…', disconnected: 'Offline' } as const;

export function Header() {
  const { session: store } = useServices();
  const session = useSession();
  const { status } = useStream();

  return (
    <header className="header">
      <div className="brand">
        <LogoMark />
        <h1 className="wordmark" aria-label="Pulse Trade"><span className="wordmark-pulse">Pulse</span><span>Trade</span></h1>
      </div>
      <nav className="nav" aria-label="Main">
        <span className="nav-item active">Spot</span>
        <span className="tagline">Trade on the pulse of the market</span>
      </nav>
      <div className="header-right">
        <span className={`connection connection-${status}`} role="status" aria-label="Connection">
          <span className="dot" aria-hidden="true" />
          {STATUS_TEXT[status]}
        </span>
        {session ? (
          <div className="user-chip">
            <span className="avatar" aria-hidden="true">{session.username.charAt(0).toUpperCase()}</span>
            <span className="user-name">{session.username}</span>
            <button type="button" className="ghost-button" onClick={() => store.clear()}>Sign out</button>
          </div>
        ) : (
          <span className="muted">Not signed in</span>
        )}
      </div>
    </header>
  );
}
