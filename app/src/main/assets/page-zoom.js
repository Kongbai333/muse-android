function (percent) {
  'use strict';
  // No bridge, network, content reads, viewport edits, wrappers or form-node replacement.
  if (window !== window.top || !document.documentElement || !Number.isFinite(percent)
      || percent < 25 || percent > 300 || !window.CSS || !CSS.supports('zoom', '1.25'))
    return { ok: false };
  const key = '__musePageZoomV1';
  let state = window[key];
  if (!state) {
    let root, original, priority, hadStyle, base = 1, applied = '', target = 100, observing = false;
    const number = value => {
      const n = parseFloat(value);
      return Number.isFinite(n) && n > 0 ? (String(value).endsWith('%') ? n / 100 : n) : 1;
    };
    const capture = () => {
      const next = document.documentElement;
      // A site may copy our inline zoom when replacing <html>. Remove that owned
      // value before sampling the new root, preserving its other styles/attributes.
      if (root && next !== root && applied && next.style.getPropertyValue('zoom') === applied
          && next.style.getPropertyPriority('zoom') === 'important') {
        if (original) next.style.setProperty('zoom', original, priority);
        else next.style.removeProperty('zoom');
        if (!hadStyle && !next.style.length) next.removeAttribute('style');
      }
      root = next;
      original = root.style.getPropertyValue('zoom');
      priority = root.style.getPropertyPriority('zoom');
      hadStyle = root.hasAttribute('style');
      base = number(getComputedStyle(root).zoom);
      applied = '';
    };
    const restore = () => {
      if (original) root.style.setProperty('zoom', original, priority);
      else root.style.removeProperty('zoom');
      if (!hadStyle && !root.style.length) root.removeAttribute('style');
      applied = '';
    };
    const apply = () => {
      if (!root || root !== document.documentElement) capture();
      const before = number(getComputedStyle(root).zoom), x = scrollX, y = scrollY;
      if (target === 100) restore();
      else {
        applied = String(base * target / 100);
        if (root.style.getPropertyValue('zoom') !== applied || root.style.getPropertyPriority('zoom') !== 'important')
          root.style.setProperty('zoom', applied, 'important');
        applied = root.style.getPropertyValue('zoom'); // CSSOM may normalize the number.
      }
      const after = number(getComputedStyle(root).zoom);
      // Keep the same logical content at the scroll origin; leave focus/caret alone.
      if (Math.abs(after - before) > .0001) window.scrollTo(x * after / before, y * after / before);
      return after;
    };
    const observer = new MutationObserver(() => {
      if (!observing) return;
      if (root !== document.documentElement) {
        if (!document.documentElement) return;
        capture(); apply(); observe();
      } else if (target !== 100 && (root.style.getPropertyValue('zoom') !== applied
          || root.style.getPropertyPriority('zoom') !== 'important')) {
        // Site changes replace the base, never compound our previous applied value.
        capture(); apply();
      }
    });
    function observe() {
      observer.disconnect();
      if (!observing || target === 100) return;
      observer.observe(document, { childList: true });
      observer.observe(root, { attributes: true, attributeFilter: ['style'] });
    }
    state = {
      pause() { observing = false; observer.disconnect(); },
      set(value) {
        if (!root || root !== document.documentElement) capture();
        else if (applied && (root.style.getPropertyValue('zoom') !== applied
            || root.style.getPropertyPriority('zoom') !== 'important')) capture();
        else if (!applied) capture();
        target = value; observing = true;
        const actual = apply(); observe();
        const ratio = actual / base * 100, rect = root.getBoundingClientRect();
        return { ok: Math.abs(ratio - target) < .6, percent: ratio,
          viewportWidth: innerWidth, viewportHeight: innerHeight,
          pageWidth: rect.width, pageHeight: rect.height };
      }
    };
    Object.defineProperty(window, key, { value: state, configurable: true });
  }
  try { return state.set(percent); } catch (_) { return { ok: false }; }
}
