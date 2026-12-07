import '@testing-library/jest-dom/vitest';
import { cleanup } from '@testing-library/react';
import { afterEach } from 'vitest';

afterEach(() => {
  cleanup();
  // Not defined in the Node environment used by the live contract test.
  if (typeof sessionStorage !== 'undefined') {
    sessionStorage.clear();
    localStorage.clear();
  }
});
