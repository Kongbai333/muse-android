/* Foreground-only, reversible layout viewport adaptation. No CSS zoom/transform or text scaling.
 * The native controller owns the requested ratio; WebView still owns painting, input and pinch.
 * A site-written viewport takes precedence until the next explicit user command. */
(function (scale, width, reduced) {
    'use strict';
    if (!document.head || document.documentElement.namespaceURI !== 'http://www.w3.org/1999/xhtml') return false;
    const key = '__muse_page_viewport_v1';
    let state = window[key];
    if (state && (!state.node.isConnected || state.node.getAttribute('content') !== state.applied)) {
        // Never restore stale author metadata over a site's later viewport update.
        window.removeEventListener('resize', state.resize);
        delete window[key];
        state = null;
    }
    if (!reduced) {
        if (!state) return true;
        window.removeEventListener('resize', state.resize);
        delete window[key];
        const node = state.node;
        // WebView 83 retains the last viewport when a meta is simply removed. Reset its
        // content first, let the engine apply the original/default layout, then remove.
        node.setAttribute('content', state.original === null ? '' : state.original);
        // A same-frame reduction can take over this exact node before cleanup runs.
        // Keep its original ownership until then, without treating the empty reset as author data.
        node[key] = state;
        requestAnimationFrame(() => requestAnimationFrame(() => {
            if (node[key] !== state) return;
            delete node[key];
            if (window[key] || !node.isConnected || node.getAttribute('content') !== (state.original || '')) return;
            if (state.created) node.remove();
            else if (state.original === null) node.removeAttribute('content');
        }));
        return true;
    }
    if (!state) {
        const metas = Array.from(document.head.querySelectorAll('meta[name]'))
            .filter(node => node.getAttribute('name').toLowerCase() === 'viewport');
        const node = metas[metas.length - 1] || document.createElement('meta');
        const pending = node[key];
        const takeover = pending && node.getAttribute('content') === (pending.original || '');
        state = { node, original: takeover ? pending.original : node.getAttribute('content'),
            created: takeover ? pending.created : !node.isConnected, applied: null };
        if (takeover) delete node[key];
        if (state.created && !node.isConnected) { node.name = 'viewport'; document.head.appendChild(node); }
        // Preserve unrelated policy such as viewport-fit / interactive-widget.
        state.extra = (state.original || '').split(/[,;]/).filter(part =>
            !/^\s*(width|height|initial-scale|minimum-scale|maximum-scale|user-scalable)\s*=/i.test(part)).join(',');
        state.resize = () => {
            if (window[key] !== state || !state.node.isConnected || state.node.getAttribute('content') !== state.applied) return;
            const viewport = window.visualViewport;
            if (!viewport) return;
            // This product is invariant under pinch and keyboard height changes. Only a
            // real width change (rotation/window resizing) needs another layout width.
            const next = Math.round(viewport.width * viewport.scale / state.scale);
            if (Math.abs(next - state.width) > 1) state.apply(next);
        };
        state.apply = next => {
            state.width = Math.max(1, Math.min(10000, next));
            state.applied = state.extra + ',width=' + state.width + ',initial-scale=' + state.scale
                + ',minimum-scale=0.1,maximum-scale=5,user-scalable=yes';
            state.node.setAttribute('content', state.applied);
        };
        window[key] = state;
        window.addEventListener('resize', state.resize);
    }
    state.scale = scale;
    state.apply(Math.round(width));
    return true;
})
