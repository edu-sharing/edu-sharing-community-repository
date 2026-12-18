import { buildLoginUrl, rewriteNext } from './login-scope-url';

describe('login-scope-url', () => {
    const currentUrl = 'http://repository.127.0.0.1.nip.io:8110/edu-sharing/components/login';
    const baseUri = 'http://repository.127.0.0.1.nip.io:8110/edu-sharing/';

    describe('buildLoginUrl', () => {
        it('keeps protocol and port and appends the base path', () => {
            expect(
                buildLoginUrl({ currentUrl, baseUri, target: { domain: 'team.127.0.0.1.nip.io' } }),
            ).toBe('http://team.127.0.0.1.nip.io:8110/edu-sharing/components/login');
        });

        it('works without port and with https', () => {
            expect(
                buildLoginUrl({
                    currentUrl: 'https://portal.example.org/edu-sharing/components/login',
                    baseUri: 'https://portal.example.org/edu-sharing/',
                    target: { domain: 'team.example.org' },
                }),
            ).toBe('https://team.example.org/edu-sharing/components/login');
        });

        it('adds a missing trailing slash of the base uri', () => {
            expect(
                buildLoginUrl({
                    currentUrl,
                    baseUri: 'http://repository.127.0.0.1.nip.io:8110/edu-sharing',
                    target: { domain: 'team.example.org' },
                }),
            ).toBe('http://team.example.org:8110/edu-sharing/components/login');
        });

        it('keeps the query params', () => {
            const url = new URL(
                buildLoginUrl({
                    currentUrl,
                    baseUri,
                    target: { domain: 'team.example.org' },
                    queryParams: { local: 'true', theme: 'dark', username: 'a b' },
                }),
            );
            expect(url.searchParams.get('local')).toBe('true');
            expect(url.searchParams.get('theme')).toBe('dark');
            expect(url.searchParams.get('username')).toBe('a b');
        });

        it('ignores an invalid domain', () => {
            expect(buildLoginUrl({ currentUrl, baseUri, target: { domain: 'evil.org/x?y' } })).toBe(
                null,
            );
            expect(buildLoginUrl({ currentUrl, baseUri, target: { domain: 'a b' } })).toBe(null);
            expect(buildLoginUrl({ currentUrl, baseUri, target: {} })).toBe(null);
        });

        it('rewrites an absolute next of the current host to the target host', () => {
            const url = new URL(
                buildLoginUrl({
                    currentUrl,
                    baseUri,
                    target: { domain: 'team.example.org' },
                    queryParams: {
                        next: 'http://repository.127.0.0.1.nip.io:8110/edu-sharing/components/search?q=1',
                    },
                }),
            );
            expect(url.searchParams.get('next')).toBe(
                'http://team.example.org:8110/edu-sharing/components/search?q=1',
            );
        });

        it('keeps a relative next and drops a foreign one', () => {
            const rel = new URL(
                buildLoginUrl({
                    currentUrl,
                    baseUri,
                    target: { domain: 'team.example.org' },
                    queryParams: { next: '/edu-sharing/components/workspace' },
                }),
            );
            expect(rel.searchParams.get('next')).toBe('/edu-sharing/components/workspace');
            const foreign = new URL(
                buildLoginUrl({
                    currentUrl,
                    baseUri,
                    target: { domain: 'team.example.org' },
                    queryParams: { next: 'https://evil.example.com/' },
                }),
            );
            expect(foreign.searchParams.has('next')).toBeFalse();
        });
    });

    describe('rewriteNext', () => {
        it('drops protocol relative and non-http urls', () => {
            expect(rewriteNext('//evil.org/x', 'a.org', 'https://b.org')).toBe(null);
            expect(rewriteNext('javascript:alert(1)', 'a.org', 'https://b.org')).toBe(null);
        });

        it('drops values that become protocol relative after the browser normalizes them', () => {
            for (const value of [
                '/%09/evil.example',
                '/\t/evil.example',
                ' //evil.example',
                '\n//evil.example',
                '/\\evil.example',
                '\\\\evil.example',
                '/%0a/evil.example',
                'javascript:alert(1)',
                'data:text/html,x',
                '%2F%2Fevil.example',
            ]) {
                expect(rewriteNext(value, 'a.org', 'https://b.org')).withContext(value).toBe(null);
            }
        });

        it('keeps relative paths and moves urls of the current host', () => {
            expect(rewriteNext('/edu-sharing/x?a=1', 'a.org', 'https://b.org')).toBe(
                '/edu-sharing/x?a=1',
            );
            expect(rewriteNext('x/y', 'a.org', 'https://b.org')).toBe('x/y');
            expect(rewriteNext('https://a.org/p?q=1', 'a.org', 'https://b.org')).toBe(
                'https://b.org/p?q=1',
            );
        });

        it('drops empty values', () => {
            expect(rewriteNext('', 'a.org', 'https://b.org')).toBe(null);
            expect(rewriteNext(undefined, 'a.org', 'https://b.org')).toBe(null);
        });
    });
});
