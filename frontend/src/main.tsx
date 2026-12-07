import { StrictMode } from 'react';
import { createRoot } from 'react-dom/client';
import App from './App';
import { ApiClient } from './api/client';
import { SessionStore } from './api/session';
import { StompMarketStream } from './api/stream';
import { ServicesProvider, type Services } from './hooks/services';
import './styles.css';

const session = new SessionStore();
const services: Services = {
  session,
  api: new ApiClient({
    getToken: () => session.get()?.token ?? null,
    onUnauthorized: () => session.clear(), // expired/invalid token → back to the sign-in form
  }),
  createStream: (token) => new StompMarketStream({ token }),
};

createRoot(document.getElementById('root')!).render(
  <StrictMode>
    <ServicesProvider services={services}>
      <App />
    </ServicesProvider>
  </StrictMode>,
);
