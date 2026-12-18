/** Query parameter values as provided by the router (decoded). */
export type LoginQueryParams = Record<string, string | string[] | null | undefined>;

const LOGIN_PATH = 'components/login';
const DOMAIN_PATTERN = /^[a-z0-9]([a-z0-9.-]*[a-z0-9])?$/i;

export interface LoginUrlTarget {
    /** Domain (host name without port) of a scope context or of the main portal. */
    domain?: string;
}

export interface BuildLoginUrlOptions {
    /** Url of the current page, provides protocol, port and host. */
    currentUrl: string;
    /** Base uri of the document, its path is the application base (`/edu-sharing/`). */
    baseUri: string;
    target: LoginUrlTarget;
    queryParams?: LoginQueryParams;
}

/** Returns the path of the base uri with a trailing slash. */
function basePath(baseUri: string): string {
    const path = new URL(baseUri).pathname;
    return path.endsWith('/') ? path : path + '/';
}

function isHttp(url: URL): boolean {
    return url.protocol === 'http:' || url.protocol === 'https:';
}

/** Characters the browser URL parser ignores anywhere in a value (tab, CR, LF). */
const IGNORED_URL_CHARS = /[\t\r\n]/g;
/** Leading and trailing C0 control characters and spaces, which the URL parser trims. */
// eslint-disable-next-line no-control-regex
const EDGE_CONTROL_CHARS = /^[\u0000-\u0020]+|[\u0000-\u0020]+$/g;

/**
 * Validates one form of a `next` value and returns the value to use for `targetOrigin`.
 *
 * The value is normalized the way a browser does before parsing (tab, CR and LF removed, edge
 * whitespace trimmed) so a value can not turn into a protocol relative url afterwards.
 */
function checkNext(value: string, currentHost: string, targetOrigin: string): string | null {
    const normalized = value.replace(IGNORED_URL_CHARS, '').replace(EDGE_CONTROL_CHARS, '');
    if (!normalized) {
        return null;
    }
    // Protocol relative urls ("//host/…") and backslash variants are absolute for the browser.
    if (/^[/\\]{2}/.test(normalized)) {
        return null;
    }
    let url: URL;
    try {
        url = new URL(normalized);
    } catch {
        // neither absolute nor rooted: a relative reference, it must stay on the target origin
        try {
            return new URL(normalized, targetOrigin).origin === new URL(targetOrigin).origin
                ? normalized
                : null;
        } catch {
            return null;
        }
    }
    if (!isHttp(url) || url.host !== currentHost) {
        return null;
    }
    const target = new URL(targetOrigin);
    url.protocol = target.protocol;
    url.host = target.host;
    return url.toString();
}

/**
 * Rewrites the `next` parameter of a login url for another host.
 *
 * A relative target is kept, an absolute url of `currentHost` (host including port) is moved to
 * `targetOrigin`. Any other value is dropped (returns `null`), so the login can not be used to
 * redirect to a foreign site. The value is checked as given and once percent-decoded, both forms
 * have to be acceptable.
 */
export function rewriteNext(
    next: string | null | undefined,
    currentHost: string,
    targetOrigin: string,
): string | null {
    if (!next) {
        return null;
    }
    const result = checkNext(next, currentHost, targetOrigin);
    if (result === null) {
        return null;
    }
    let decoded: string;
    try {
        decoded = decodeURIComponent(next);
    } catch {
        return null;
    }
    if (decoded !== next && checkNext(decoded, currentHost, targetOrigin) === null) {
        return null;
    }
    return result;
}

/**
 * Builds the login page url of another scope (context domain or main portal).
 *
 * Protocol and port of the current page are kept, the path is the application
 * base plus the login route. The query parameters are carried over; `next` is rewritten with
 * {@link rewriteNext}. Returns `null` if the target can not be turned into a valid http(s) url.
 */
export function buildLoginUrl(options: BuildLoginUrlOptions): string | null {
    let current: URL;
    let target: URL;
    try {
        current = new URL(options.currentUrl);
        const { domain } = options.target;
        if (!domain || !DOMAIN_PATTERN.test(domain)) {
            return null;
        }
        target = new URL(`${current.protocol}//${domain}`);
        target.port = current.port;
        target.pathname = basePath(options.baseUri) + LOGIN_PATH;
    } catch {
        return null;
    }
    if (!isHttp(target)) {
        return null;
    }
    for (const [key, value] of Object.entries(options.queryParams ?? {})) {
        const values = Array.isArray(value) ? value : [value];
        for (const v of values) {
            if (v === null || v === undefined) {
                continue;
            }
            if (key === 'next') {
                const next = rewriteNext(v, current.host, target.origin);
                if (next !== null) {
                    target.searchParams.append(key, next);
                }
            } else {
                target.searchParams.append(key, v);
            }
        }
    }
    return target.toString();
}
