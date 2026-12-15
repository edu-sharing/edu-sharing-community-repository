import { Node } from 'ngx-edu-sharing-api';
import { getContentLanguage, NodeContentLanguagePipe } from './node-content-language.pipe';

describe('getContentLanguage', () => {
    it('should return a single two-letter code', () => {
        expect(getContentLanguage(['en'])).toBe('en');
    });
    it('should convert an underscore locale to a tag with upper-case region', () => {
        expect(getContentLanguage(['en_US'])).toBe('en-US');
    });
    it('should map the abbreviation "engl"', () => {
        expect(getContentLanguage(['engl'])).toBe('en');
    });
    it('should map the abbreviation "frz"', () => {
        expect(getContentLanguage(['frz'])).toBe('fr');
    });
    it('should map the abbreviation "d"', () => {
        expect(getContentLanguage(['d'])).toBe('de');
    });
    it('should ignore the subtitle suffix "(u)"', () => {
        expect(getContentLanguage(['en(u)'])).toBe('en');
        expect(getContentLanguage(['de', 'de(u)'])).toBe('de');
    });
    it('should drop invalid values before counting', () => {
        expect(getContentLanguage(['audiodesc', 'de'])).toBe('de');
    });
    it('should return null for more than one language', () => {
        expect(getContentLanguage(['en', 'de'])).toBeNull();
    });
    it('should return null for unknown or empty values', () => {
        expect(getContentLanguage(['unknown'])).toBeNull();
        expect(getContentLanguage([])).toBeNull();
        expect(getContentLanguage([' '])).toBeNull();
        expect(getContentLanguage(null)).toBeNull();
        expect(getContentLanguage(undefined)).toBeNull();
    });
    it('should treat different spellings of the same tag as one language', () => {
        expect(getContentLanguage(['de_DE', 'de-DE'])).toBe('de-DE');
    });
});

describe('NodeContentLanguagePipe', () => {
    const pipe = new NodeContentLanguagePipe();

    it('should read the LOM language of the node', () => {
        expect(
            pipe.transform({ properties: { 'cclom:general_language': ['en'] } } as unknown as Node),
        ).toBe('en');
    });
    it('should return null for a node without properties', () => {
        expect(pipe.transform({} as Node)).toBeNull();
        expect(pipe.transform(null)).toBeNull();
    });
});
