import { TestBed } from '@angular/core/testing';
import { DomSanitizer } from '@angular/platform-browser';
import { SafeHtmlPipe } from './safe-html.pipe';

// returns the (purified) value unchanged so the resulting html can be inspected
const domSanitizerMock = {
    bypassSecurityTrustHtml: (value: string) => value,
} as unknown as DomSanitizer;

describe('SafeHtmlPipe', () => {
    let pipe: SafeHtmlPipe;

    const purify = (html: string, allowedTags?: string[]): string =>
        pipe.transform(html, { purify: true, allowedTags }) as unknown as string;

    const parse = (html: string): HTMLElement => {
        const container = document.createElement('div');
        container.innerHTML = html;
        return container;
    };

    beforeEach(() => {
        TestBed.configureTestingModule({
            providers: [SafeHtmlPipe, { provide: DomSanitizer, useValue: domSanitizerMock }],
        });
        pipe = TestBed.inject(SafeHtmlPipe);
    });

    it('should create the pipe', () => {
        expect(pipe).toBeTruthy();
    });

    it('should not modify the value without purify', () => {
        const html = '<h1 onclick="alert(1)">Title</h1><script>alert(2)</script>';
        expect(pipe.transform(html) as unknown as string).toBe(html);
        expect(pipe.transform(html, { purify: false }) as unknown as string).toBe(html);
    });

    it('should keep the default allowed tags and attributes', () => {
        const html =
            '<div><p>Text <strong>bold</strong> <em>italic</em><br>' +
            '<span>span</span> <a href="https://edu-sharing.com" target="_blank">link</a></p></div>';
        expect(purify(html)).toBe(html);
    });

    it('should strip tags that are not allowed but keep their text', () => {
        const result = parse(purify('<h1>Title</h1><ul><li>Item</li></ul>'));
        expect(result.querySelector('h1, ul, li')).toBeNull();
        expect(result.textContent).toBe('TitleItem');
    });

    it('should use the given allowed tags', () => {
        const result = parse(purify('<h1>Title</h1><p>Text</p>', ['h1']));
        expect(result.querySelector('h1')?.textContent).toBe('Title');
        expect(result.querySelector('p')).toBeNull();
    });

    it('should remove attributes that are not allowed', () => {
        const result = parse(
            purify('<span onclick="alert(1)" style="color:red" class="x" id="y">text</span>'),
        );
        const span = result.querySelector('span');
        expect(span).not.toBeNull();
        expect(span!.getAttributeNames()).toEqual([]);
    });

    it('should remove script, img and event handlers', () => {
        const result = parse(
            purify('<p>ok</p><script>alert(1)</script><img src="x" onerror="alert(2)">'),
        );
        expect(result.querySelector('script, img')).toBeNull();
        expect(result.innerHTML).not.toContain('alert');
        expect(result.querySelector('p')?.textContent).toBe('ok');
    });

    it('should remove javascript urls from links', () => {
        const result = parse(purify('<a href="javascript:alert(1)">link</a>'));
        const link = result.querySelector('a');
        expect(link?.textContent).toBe('link');
        expect(link?.hasAttribute('href')).toBeFalse();
    });

    it('should neutralize nested markup used for mutation xss', () => {
        const result = parse(
            purify('<svg><p><style><img src=x onerror="alert(1)"></style></p></svg>'),
        );
        expect(result.querySelector('svg, style, img')).toBeNull();
        expect(result.querySelector('[onerror]')).toBeNull();
    });
});
