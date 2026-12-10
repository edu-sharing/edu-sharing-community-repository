/** Share of the session timeout left when the warning is shown. */
export const SESSION_EXPIRY_WARNING_SHARE = 0.1;
/** Minimum lead time of the warning. */
export const SESSION_EXPIRY_WARNING_MIN_MS = 20 * 1000;
/** Maximum lead time of the warning. */
export const SESSION_EXPIRY_WARNING_MAX_MS = 5 * 60 * 1000;

/**
 * Returns how many milliseconds before the automatic logout the user is warned, or null if the
 * session is too short for a warning.
 */
export function getSessionExpiryWarningLeadTime(sessionTimeoutMs: number): number | null {
    if (!(sessionTimeoutMs > SESSION_EXPIRY_WARNING_MIN_MS)) {
        return null;
    }
    return Math.min(
        Math.max(sessionTimeoutMs * SESSION_EXPIRY_WARNING_SHARE, SESSION_EXPIRY_WARNING_MIN_MS),
        SESSION_EXPIRY_WARNING_MAX_MS,
    );
}
