// The phone layout: the classic windows stacked in one column, as wide as the screen.
export function setupMobile() {
  const KEY = 'spotamp.';
  const get = (k, d) => { try { const v = localStorage.getItem(KEY + k); return v == null ? d : JSON.parse(v); } catch { return d; } };
  const set = (k, v) => localStorage.setItem(KEY + k, JSON.stringify(v));
  // the player is 275 classic pixels wide: as wide as the screen
  const fit = () => +(innerWidth / 275).toFixed(4);
  // Settings that are about the desktop (watching what you copy, taking spotify: links): off here
  if (get('linkCopy', null) === null) set('linkCopy', false);
  if (!get('androidV1')) { set('androidV1', true); set('crispV1', true); set('zoom', fit()); localStorage.removeItem(KEY + 'pos'); }

  // Back: close the open menu or dialog first (the page's own Escape), else Soranix goes to the background
  window.__sxBack = () => {
    const open = document.querySelector('.menu:not(.hidden), .dlg-back, .svcfly:not(.hidden)');
    if (!open) return false;
    document.dispatchEvent(new KeyboardEvent('keydown', { key: 'Escape', code: 'Escape', keyCode: 27, bubbles: true }));
    return true;
  };
}
