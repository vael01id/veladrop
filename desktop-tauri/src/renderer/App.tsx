import { useEffect, useState } from 'react';
import type { DesktopStateSnapshot } from '../shared/ipc';
import { OverlayView } from './components/OverlayView';
import { PopoverView } from './components/PopoverView';

function getHashRoute(): 'overlay' | 'popover' {
  const hash = window.location.hash.replace('#', '').toLowerCase();
  if (hash === 'popover' || hash === 'radar') return 'popover';
  return 'overlay';
}

export function App() {
  const route = getHashRoute();
  const [state, setState] = useState<DesktopStateSnapshot | null>(null);

  useEffect(() => {
    let active = true;
    void window.vela.getState().then((snap) => {
      if (active) setState(snap);
    });
    const unsub = window.vela.onState((snap) => {
      if (active) setState(snap);
    });
    return () => {
      active = false;
      unsub();
    };
  }, []);

  if (!state) return null;

  if (route === 'popover') {
    return <PopoverView state={state} />;
  }

  return <OverlayView state={state} />;
}
