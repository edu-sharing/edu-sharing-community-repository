/**
 * jQuery for the details snippet of the rendering service 1.
 *
 * The snippet contains inline scripts which expect a global `jQuery` / `$` (video / audio players,
 * picture fullscreen, epub, data protection consent) and which are only executed when the snippet
 * is inserted via `jQuery.html()`. jQuery is therefore not part of the app bundle but self-hosted
 * as asset (copied from `node_modules/jquery/dist`, see `angular.json`) and only loaded when a
 * snippet is rendered. Block `assets/jquery/` (e.g. in the proxy) to disable it: the snippet is
 * then inserted without executing its scripts.
 */
export const LEGACY_JQUERY_PATH = 'assets/jquery/jquery.min.js';

let loading: Promise<JQueryStatic | null> | null = null;

/**
 * Resolves the global jQuery, loading it from the assets on first use.
 * An already existing global (e.g. from a custom header) is used as is.
 * Resolves `null` if it can not be loaded (blocked / missing), never rejects.
 * @param baseHref the app's base href, i.e. `PlatformLocation.getBaseHrefFromDOM()`
 */
export function loadLegacyJQuery(baseHref: string): Promise<JQueryStatic | null> {
    const globalJQuery = (window as any).jQuery as JQueryStatic | undefined;
    if (globalJQuery) {
        return Promise.resolve(globalJQuery);
    }
    loading ??= new Promise((resolve) => {
        const script = document.createElement('script');
        script.src = (baseHref ?? '/') + LEGACY_JQUERY_PATH;
        // required if the CSP uses nonces instead of 'self'
        const nonce = document.querySelector('es-app[ngCspNonce]')?.getAttribute('ngCspNonce');
        if (nonce) {
            script.nonce = nonce;
        }
        script.onload = () => resolve((window as any).jQuery ?? null);
        script.onerror = () => {
            console.warn(
                'jQuery could not be loaded from ' +
                    script.src +
                    ', scripts of the rendering snippet will not be executed',
            );
            // allow a retry on the next render
            loading = null;
            script.remove();
            resolve(null);
        };
        document.head.appendChild(script);
    });
    return loading;
}
