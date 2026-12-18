import { signal } from '@angular/core';
import { ComponentFixture, TestBed } from '@angular/core/testing';
import { OverlayContainer } from '@angular/cdk/overlay';
import { NoopAnimationsModule } from '@angular/platform-browser/animations';
import { provideTranslateService } from '@ngx-translate/core';
import {
    AboutService,
    ConfigService,
    ConfigV1Service,
    Context,
    ScopesService,
} from 'ngx-edu-sharing-api';
import { BehaviorSubject, Observable, of, throwError } from 'rxjs';
import { BridgeService } from '../../../services/bridge.service';
import {
    GLOBAL_SCOPE_ENTRY_ID,
    LOGIN_SCOPE_CURRENT_URL,
    LoginScopeSelectComponent,
} from './login-scope-select.component';

describe('LoginScopeSelectComponent', () => {
    const contexts = [
        {
            id: 'b',
            domain: ['b.example.org'],
            scopeGroup: 'GROUP_B',
            values: { siteTitle: 'Zeta' },
        },
        {
            id: 'a',
            domain: ['a.example.org'],
            scopeGroup: 'GROUP_A',
            values: { siteTitle: 'Alpha' },
        },
        { id: 'plain', domain: ['plain.example.org'], values: { siteTitle: 'No scope' } },
    ] as Context[];
    let enabled: ReturnType<typeof signal<boolean>>;
    let cordova: boolean;
    let contextId$: BehaviorSubject<string | null>;
    let currentUrl: string;
    let contextResult: () => unknown;
    let aboutResult: () => Observable<unknown>;

    function create(inputs: { isSafeLogin?: boolean; queryParams?: object } = {}) {
        const fixture: ComponentFixture<LoginScopeSelectComponent> =
            TestBed.createComponent(LoginScopeSelectComponent);
        fixture.componentRef.setInput('isSafeLogin', inputs.isSafeLogin ?? false);
        fixture.componentRef.setInput('queryParams', inputs.queryParams ?? {});
        fixture.detectChanges();
        return fixture;
    }

    beforeEach(() => {
        enabled = signal(true);
        cordova = false;
        contextId$ = new BehaviorSubject<string | null>(null);
        currentUrl = 'https://repository.example.org/edu-sharing/components/login';
        contextResult = () => of(contexts);
        aboutResult = () =>
            of({ themesUrl: 'https://repository.example.org/edu-sharing/themes/default/' });
        TestBed.configureTestingModule({
            imports: [LoginScopeSelectComponent, NoopAnimationsModule],
            providers: [
                provideTranslateService(),
                { provide: ScopesService, useValue: { enabled } },
                {
                    provide: ConfigV1Service,
                    useValue: { getAvailableContext: () => contextResult() },
                },
                {
                    provide: ConfigService,
                    useValue: {
                        observeContextId: () => contextId$,
                        get: () => Promise.resolve([]),
                    },
                },
                { provide: AboutService, useValue: { getAbout: () => aboutResult() } },
                { provide: BridgeService, useValue: { isRunningCordova: () => cordova } },
                { provide: LOGIN_SCOPE_CURRENT_URL, useFactory: () => currentUrl },
            ],
        });
        spyOn(console, 'warn');
    });

    it('is hidden when scopes are disabled', () => {
        enabled.set(false);
        expect(create().componentInstance.visible()).toBeFalse();
    });

    it('is hidden without scope contexts', () => {
        contextResult = () => of([contexts[2]]);
        expect(create().componentInstance.visible()).toBeFalse();
    });

    it('is hidden when loading the contexts fails', () => {
        contextResult = () => throwError(() => new Error('failed'));
        const fixture = create();
        expect(fixture.componentInstance.visible()).toBeFalse();
        expect(fixture.nativeElement.querySelector('.login-scope-select')).toBeNull();
    });

    it('is hidden on the safe login', () => {
        expect(create({ isSafeLogin: true }).componentInstance.visible()).toBeFalse();
    });

    it('is hidden in the app', () => {
        cordova = true;
        expect(create().componentInstance.visible()).toBeFalse();
    });

    function labels(): string[] {
        return Array.from(document.querySelectorAll('[data-test="login-scope-entry"] .name')).map(
            (e) => e.textContent!.trim(),
        );
    }

    async function openPanel(fixture: ComponentFixture<LoginScopeSelectComponent>) {
        const trigger: HTMLButtonElement = fixture.nativeElement.querySelector(
            '[data-test="login-scope-trigger"]',
        );
        trigger.click();
        fixture.detectChanges();
        await fixture.whenStable();
        fixture.detectChanges();
        return trigger;
    }

    function links(): HTMLAnchorElement[] {
        return Array.from(document.querySelectorAll('a[data-test="login-scope-entry"]'));
    }

    afterEach(() => {
        TestBed.inject(OverlayContainer).ngOnDestroy();
    });

    it('lists the scope contexts sorted by name, global first, current is global on the main portal', () => {
        const component = create().componentInstance;
        expect(component.visible()).toBeTrue();
        expect(component.entries().map((e) => e.id)).toEqual([GLOBAL_SCOPE_ENTRY_ID, 'a', 'b']);
        expect(component.items().map((i) => i.name)).toEqual([
            'LOGIN.SCOPE_SELECT.GLOBAL',
            'Alpha',
            'Zeta',
        ]);
        expect(component.current()).toBe(GLOBAL_SCOPE_ENTRY_ID);
    });

    it('shows the current entry in the trigger with accessible attributes', async () => {
        const fixture = create();
        const trigger: HTMLButtonElement = fixture.nativeElement.querySelector(
            '[data-test="login-scope-trigger"]',
        );
        expect(trigger.getAttribute('aria-expanded')).toBe('false');
        expect(trigger.getAttribute('aria-haspopup')).toBe('dialog');
        await openPanel(fixture);
        expect(trigger.getAttribute('aria-expanded')).toBe('true');
        expect(document.getElementById(trigger.getAttribute('aria-controls')!)).not.toBeNull();
    });

    it('renders the current entry with check mark and aria-current and without a link', async () => {
        contextId$.next('a');
        currentUrl = 'https://a.context.example.org/edu-sharing/components/login';
        const fixture = create();
        await openPanel(fixture);
        const current = document.querySelector('[aria-current="page"]')!;
        expect(current.textContent).toContain('Alpha');
        expect(current.querySelector('[esIcon="check"]')).not.toBeNull();
        expect(current.tagName).not.toBe('A');
        expect(links().map((a) => a.textContent!.trim())).not.toContain('Alpha');
    });

    it('links the other entries to their login pages', async () => {
        const fixture = create({ queryParams: { local: 'true' } });
        await openPanel(fixture);
        const urls = links().map((a) => new URL(a.href));
        expect(urls.map((u) => u.hostname)).toEqual(['a.example.org', 'b.example.org']);
        expect(urls[0].pathname).toMatch(/\/components\/login$/);
        expect(urls[0].searchParams.get('local')).toBe('true');
    });

    it('links the global entry to the host of themesUrl on a context domain', async () => {
        aboutResult = () =>
            of({ themesUrl: 'https://portal.example.org/edu-sharing/themes/default/' });
        contextId$.next('a');
        currentUrl = 'https://a.example.org:8443/edu-sharing/components/login';
        const fixture = create();
        await openPanel(fixture);
        const url = new URL(links()[0].href);
        expect(url.host).toBe('portal.example.org:8443');
        expect(url.pathname).toMatch(/\/components\/login$/);
    });

    it('hides the global entry and warns once when /_about fails', () => {
        aboutResult = () => throwError(() => new Error('failed'));
        contextId$.next('a');
        currentUrl = 'https://a.example.org/edu-sharing/components/login';
        const fixture = create();
        expect(fixture.componentInstance.visible()).toBeTrue();
        expect(fixture.componentInstance.entries().map((e) => e.id)).toEqual(['a', 'b']);
        expect(console.warn).toHaveBeenCalledTimes(1);
        expect(console.warn).toHaveBeenCalledWith(jasmine.stringContaining('themesUrl'));
    });

    it('hides the global entry and warns when themesUrl is missing or invalid', () => {
        for (const about of [{}, { themesUrl: 'not a url' }]) {
            (console.warn as jasmine.Spy).calls.reset();
            aboutResult = () => of(about);
            contextId$.next('a');
            currentUrl = 'https://a.example.org/edu-sharing/components/login';
            const fixture = create();
            expect(fixture.componentInstance.entries().map((e) => e.id)).toEqual(['a', 'b']);
            expect(console.warn).toHaveBeenCalledWith(jasmine.stringContaining('themesUrl'));
            fixture.destroy();
        }
    });

    it('does not warn while /_about is loading and offers no global entry yet', () => {
        aboutResult = () => new Observable<unknown>();
        contextId$.next('a');
        const component = create().componentInstance;
        expect(component.entries().map((e) => e.id)).toEqual(['a', 'b']);
        expect(console.warn).not.toHaveBeenCalled();
    });

    it('marks global as current on the main portal domain with a context without scope group', () => {
        contextId$.next('main-portal-context');
        currentUrl = 'https://repository.example.org/edu-sharing/components/login';
        const component = create().componentInstance;
        expect(component.current()).toBe(GLOBAL_SCOPE_ENTRY_ID);
        expect(component.entries()[0].id).toBe(GLOBAL_SCOPE_ENTRY_ID);
    });

    it('keeps global current on the main portal itself even without themesUrl', () => {
        aboutResult = () => of({});
        const component = create().componentInstance;
        expect(component.current()).toBe(GLOBAL_SCOPE_ENTRY_ID);
        expect(component.items()[0].current).toBeTrue();
        expect(console.warn).not.toHaveBeenCalled();
    });

    it('filters entries case and accent insensitive and announces no results', async () => {
        const fixture = create();
        const component = fixture.componentInstance;
        await openPanel(fixture);
        component.query.set('ZEt');
        fixture.detectChanges();
        expect(labels()).toEqual(['Zeta']);
        component.query.set('Zéta');
        fixture.detectChanges();
        expect(labels()).toEqual(['Zeta']);
        component.query.set('nothing');
        fixture.detectChanges();
        expect(labels()).toEqual([]);
        const status = document.querySelector('[data-test="login-scope-status"]')!;
        expect(status.getAttribute('aria-live')).toBe('polite');
        expect(status.textContent).toContain('LOGIN.SCOPE_SELECT.NO_RESULTS');
    });

    it('moves the focus to the search field on open and back to the trigger on Escape', async () => {
        const fixture = create();
        const trigger = await openPanel(fixture);
        const input = document.querySelector('[data-test="login-scope-search"]');
        expect(document.activeElement).toBe(input);
        input!.dispatchEvent(new KeyboardEvent('keydown', { key: 'Escape', bubbles: true }));
        fixture.detectChanges();
        expect(fixture.componentInstance.open()).toBeFalse();
        expect(document.activeElement).toBe(trigger);
    });

    it('moves the focus with the arrow keys', async () => {
        const fixture = create();
        await openPanel(fixture);
        const input = document.querySelector('[data-test="login-scope-search"]')!;
        input.dispatchEvent(new KeyboardEvent('keydown', { key: 'ArrowDown', bubbles: true }));
        expect(document.activeElement).toBe(links()[0]);
        links()[0].dispatchEvent(new KeyboardEvent('keydown', { key: 'ArrowUp', bubbles: true }));
        expect(document.activeElement).toBe(input);
    });

    it('marks global as current only without a context id', () => {
        expect(create().componentInstance.current()).toBe(GLOBAL_SCOPE_ENTRY_ID);
    });

    it('has no current entry on the domain of a context without scope group', async () => {
        contextId$.next('plain');
        currentUrl = 'https://plain.context.example.org/edu-sharing/components/login';
        const fixture = create();
        const component = fixture.componentInstance;
        expect(component.current()).toBeNull();
        expect(component.items().every((i) => !i.current)).toBeTrue();
        expect(component.triggerItem()).toEqual({ name: 'No scope', icon: 'group' });
        await openPanel(fixture);
        expect(document.querySelector('[aria-current="page"]')).toBeNull();
        const global = links().find((a) => a.textContent!.includes('LOGIN.SCOPE_SELECT.GLOBAL'))!;
        expect(new URL(global.href).hostname).toBe('repository.example.org');
    });

    it('shows the global label in the trigger when the context is unknown', () => {
        contextId$.next('unknown');
        currentUrl = 'https://x.context.example.org/edu-sharing/components/login';
        expect(create().componentInstance.triggerItem()).toEqual({
            name: 'LOGIN.SCOPE_SELECT.GLOBAL',
            icon: 'public',
        });
    });

    it('closes on Tab on the last link and focuses the trigger', async () => {
        const fixture = create();
        const trigger = await openPanel(fixture);
        const last = links()[links().length - 1];
        last.focus();
        const event = new KeyboardEvent('keydown', { key: 'Tab', bubbles: true, cancelable: true });
        last.dispatchEvent(event);
        fixture.detectChanges();
        expect(event.defaultPrevented).toBeTrue();
        expect(fixture.componentInstance.open()).toBeFalse();
        expect(document.activeElement).toBe(trigger);
    });

    it('closes on Shift+Tab on the search field and focuses the trigger', async () => {
        const fixture = create();
        const trigger = await openPanel(fixture);
        const input = document.querySelector('[data-test="login-scope-search"]')!;
        const event = new KeyboardEvent('keydown', {
            key: 'Tab',
            shiftKey: true,
            bubbles: true,
            cancelable: true,
        });
        input.dispatchEvent(event);
        fixture.detectChanges();
        expect(event.defaultPrevented).toBeTrue();
        expect(fixture.componentInstance.open()).toBeFalse();
        expect(document.activeElement).toBe(trigger);
    });

    it('keeps the panel open on Tab between elements of the panel', async () => {
        const fixture = create();
        await openPanel(fixture);
        const input = document.querySelector('[data-test="login-scope-search"]') as HTMLElement;
        input.focus();
        const event = new KeyboardEvent('keydown', { key: 'Tab', bubbles: true, cancelable: true });
        input.dispatchEvent(event);
        expect(event.defaultPrevented).toBeFalse();
        expect(fixture.componentInstance.open()).toBeTrue();
    });

    it('closes when the focus leaves the panel without taking the focus back', async () => {
        const fixture = create();
        await openPanel(fixture);
        const outside = document.createElement('button');
        document.body.appendChild(outside);
        const input = document.querySelector('[data-test="login-scope-search"]') as HTMLElement;
        input.focus();
        outside.focus();
        fixture.detectChanges();
        expect(fixture.componentInstance.open()).toBeFalse();
        expect(document.activeElement).toBe(outside);
        outside.remove();
    });

    it('stays open when the focus moves to the trigger', async () => {
        const fixture = create();
        const trigger = await openPanel(fixture);
        (document.querySelector('[data-test="login-scope-search"]') as HTMLElement).focus();
        trigger.focus();
        expect(fixture.componentInstance.open()).toBeTrue();
    });
});
