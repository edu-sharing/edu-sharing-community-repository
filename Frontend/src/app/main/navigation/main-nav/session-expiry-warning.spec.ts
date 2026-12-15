import { getSessionExpiryWarningLeadTime } from './session-expiry-warning';

describe('getSessionExpiryWarningLeadTime', () => {
    const second = 1000;
    const minute = 60 * second;

    it('uses ten percent of the session timeout', () => {
        expect(getSessionExpiryWarningLeadTime(30 * minute)).toBe(3 * minute);
    });

    it('caps the lead time at five minutes', () => {
        expect(getSessionExpiryWarningLeadTime(60 * minute)).toBe(5 * minute);
        expect(getSessionExpiryWarningLeadTime(5 * 60 * minute)).toBe(5 * minute);
    });

    it('raises the lead time to at least 20 seconds', () => {
        expect(getSessionExpiryWarningLeadTime(2 * minute)).toBe(20 * second);
        expect(getSessionExpiryWarningLeadTime(30 * second)).toBe(20 * second);
    });

    it('returns null if the session is not longer than the minimum lead time', () => {
        expect(getSessionExpiryWarningLeadTime(20 * second)).toBeNull();
        expect(getSessionExpiryWarningLeadTime(0)).toBeNull();
        expect(getSessionExpiryWarningLeadTime(NaN)).toBeNull();
    });
});
