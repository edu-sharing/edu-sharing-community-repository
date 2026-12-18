import { CdkConnectedOverlay, CdkOverlayOrigin, ConnectedPosition } from '@angular/cdk/overlay';
import {
    afterNextRender,
    Component,
    computed,
    effect,
    ElementRef,
    inject,
    InjectionToken,
    Injector,
    input,
    signal,
    viewChild,
    viewChildren,
} from '@angular/core';
import { toSignal } from '@angular/core/rxjs-interop';
import { Params } from '@angular/router';
import { TranslatePipe, TranslateService } from '@ngx-translate/core';
import {
    AboutService,
    ConfigService,
    ConfigV1Service,
    Context,
    ScopesService,
} from 'ngx-edu-sharing-api';
import { IconDirective } from 'ngx-edu-sharing-ui';
import { catchError, map, of } from 'rxjs';
import { BridgeService } from '../../../services/bridge.service';
import { buildLoginUrl } from '../login-scope-url';

/** Url of the current page; replaceable in tests. */
export const LOGIN_SCOPE_CURRENT_URL = new InjectionToken<string>('LOGIN_SCOPE_CURRENT_URL', {
    providedIn: 'root',
    factory: () => window.location.href,
});

/** Id of the entry for the main portal (no scope context). */
export const GLOBAL_SCOPE_ENTRY_ID = '__global__';

export interface LoginScopeEntry {
    id: string;
    name: string;
    /** domain the entry leads to: first domain of the context or the main portal */
    domain?: string;
}

/** Entry as shown in the panel. */
export interface LoginScopeItem {
    id: string;
    name: string;
    icon: 'public' | 'group';
    current: boolean;
    /** login url of the entry; `null` for the current entry */
    href: string | null;
}

/** Lower case without diacritics, used to compare names with the search text. */
function normalize(value: string): string {
    return value.normalize('NFD').replace(/\p{M}/gu, '').toLowerCase();
}

let nextId = 0;

/**
 * Context line on the login page ("Anmelden bei <chip>") that leads to the login page of another
 * scope.
 *
 * A scope is selected by domain: every entry of the popup panel is a plain link to the login page
 * of the domain of that scope context (or of the main portal for the global scope).
 */
@Component({
    selector: 'es-login-scope-select',
    templateUrl: './login-scope-select.component.html',
    styleUrls: ['./login-scope-select.component.scss'],
    imports: [CdkConnectedOverlay, CdkOverlayOrigin, IconDirective, TranslatePipe],
})
export class LoginScopeSelectComponent {
    private readonly scopes = inject(ScopesService);
    private readonly configV1 = inject(ConfigV1Service);
    private readonly config = inject(ConfigService);
    private readonly about = inject(AboutService);
    private readonly bridge = inject(BridgeService);
    private readonly translate = inject(TranslateService);
    private readonly injector = inject(Injector);
    private readonly currentUrl = inject(LOGIN_SCOPE_CURRENT_URL);

    /** True on the safe login; the scope must not be switched there. */
    readonly isSafeLogin = input(false);
    /** Query params of the login page, carried over to the target login page. */
    readonly queryParams = input<Params>({});

    private readonly trigger = viewChild<ElementRef<HTMLElement>>('trigger');
    private readonly searchInput = viewChild<ElementRef<HTMLInputElement>>('searchInput');
    private readonly entryLinks = viewChildren<ElementRef<HTMLElement>>('entryLink');

    protected readonly panelId = `login-scope-panel-${nextId++}`;
    protected readonly positions: ConnectedPosition[] = [
        { originX: 'center', originY: 'bottom', overlayX: 'center', overlayY: 'top' },
        { originX: 'center', originY: 'top', overlayX: 'center', overlayY: 'bottom' },
    ];

    readonly open = signal(false);
    readonly query = signal('');

    private readonly contexts = toSignal(
        this.configV1.getAvailableContext({ includeStatic: false }).pipe(
            catchError((error) => {
                console.warn('Could not load the scope contexts for the login page', error);
                return of(null);
            }),
        ),
        { initialValue: undefined },
    );
    private readonly contextId = toSignal(
        this.config.observeContextId().pipe(catchError(() => of(null))),
        { initialValue: undefined },
    );
    private readonly globalLabel = toSignal(this.translate.stream('LOGIN.SCOPE_SELECT.GLOBAL'), {
        initialValue: '',
    });

    private readonly scopeContexts = computed<LoginScopeEntry[]>(() =>
        ((this.contexts() ?? []) as Context[])
            .filter((c) => !!c.scopeGroup && !!c.id && !!c.domain?.[0])
            .map((c) => ({
                id: c.id,
                name: c.values?.siteTitle || c.domain[0],
                domain: c.domain[0],
            }))
            .sort((a, b) => a.name.localeCompare(b.name)),
    );

    /**
     * Id of the current entry: the scope context of the domain, else the global entry without a
     * context or on the main portal domain (which may have a context of its own without scope
     * group). `null` on the domain of any other context that is not a scope context.
     */
    readonly current = computed<string | null>(() => {
        const contextId = this.contextId();
        if (contextId && this.scopeContexts().some((c) => c.id === contextId)) {
            return contextId;
        }
        if (!contextId || this.isMainPortalHost()) {
            return GLOBAL_SCOPE_ENTRY_ID;
        }
        return null;
    });

    /** True if the page is served on the main portal domain. */
    private isMainPortalHost(): boolean {
        const domain = this.mainPortalDomain();
        return !!domain && domain.toLowerCase() === new URL(this.currentUrl).hostname.toLowerCase();
    }

    /**
     * Host name of the main portal: `undefined` while /_about is loading, `null` when it can not
     * be determined.
     */
    private readonly mainPortalDomain = toSignal(
        this.about.getAbout().pipe(
            map((about) => {
                try {
                    // TODO: themesUrl is used as a stand-in for the public base url of the repository; replace it with a dedicated field once the about/config api exposes the main portal address.
                    return new URL(about.themesUrl ?? '').hostname || null;
                } catch {
                    return null;
                }
            }),
            catchError(() => of(null)),
        ),
        { initialValue: undefined },
    );

    /**
     * The global entry: always when it is the current one, otherwise only as a link to a known
     * main portal domain that differs from the current host.
     */
    private readonly globalEntry = computed<LoginScopeEntry | null>(() => {
        const domain = this.mainPortalDomain();
        if (this.current() === GLOBAL_SCOPE_ENTRY_ID) {
            return { id: GLOBAL_SCOPE_ENTRY_ID, name: '', domain: domain ?? undefined };
        }
        const currentHost = new URL(this.currentUrl).hostname.toLowerCase();
        return domain && domain.toLowerCase() !== currentHost
            ? { id: GLOBAL_SCOPE_ENTRY_ID, name: '', domain }
            : null;
    });

    /** Global entry first, then the scope contexts sorted by name. */
    readonly entries = computed<LoginScopeEntry[]>(() => {
        const global = this.globalEntry();
        return global ? [global, ...this.scopeContexts()] : this.scopeContexts();
    });

    /** Entries with label, icon and link; entries without a buildable url are left out. */
    readonly items = computed<LoginScopeItem[]>(() => {
        const current = this.current();
        const items: LoginScopeItem[] = [];
        for (const entry of this.entries()) {
            const isGlobal = entry.id === GLOBAL_SCOPE_ENTRY_ID;
            const isCurrent = entry.id === current;
            const href = isCurrent
                ? null
                : buildLoginUrl({
                      currentUrl: this.currentUrl,
                      baseUri: document.baseURI,
                      target: { domain: entry.domain },
                      queryParams: this.queryParams(),
                  });
            if (!isCurrent && !href) {
                console.warn('Could not build the login url of the scope', entry);
                continue;
            }
            items.push({
                id: entry.id,
                name: isGlobal ? this.globalLabel() : entry.name,
                icon: isGlobal ? 'public' : 'group',
                current: isCurrent,
                href,
            });
        }
        return items;
    });

    readonly currentItem = computed(() => this.items().find((i) => i.current));

    /** Name and icon shown in the trigger: the current entry, else the context of the domain. */
    readonly triggerItem = computed<{ name: string; icon: 'public' | 'group' }>(() => {
        const item = this.currentItem();
        if (item) {
            return { name: item.name, icon: item.icon };
        }
        const contextId = this.contextId();
        const context = contextId
            ? ((this.contexts() ?? []) as Context[]).find((c) => c.id === contextId)
            : undefined;
        const name = context?.values?.siteTitle || context?.domain?.[0];
        return name ? { name, icon: 'group' } : { name: this.globalLabel(), icon: 'public' };
    });

    /** Items whose name contains the search text (case and accent insensitive). */
    readonly filteredItems = computed(() => {
        const query = normalize(this.query().trim());
        return query ? this.items().filter((i) => normalize(i.name).includes(query)) : this.items();
    });

    readonly visible = computed(
        () =>
            this.scopes.enabled() &&
            !this.isSafeLogin() &&
            !this.bridge.isRunningCordova() &&
            this.scopeContexts().length > 0,
    );

    constructor() {
        let warned = false;
        effect(() => {
            if (
                !warned &&
                this.visible() &&
                this.current() !== GLOBAL_SCOPE_ENTRY_ID &&
                this.mainPortalDomain() === null
            ) {
                warned = true;
                console.warn(
                    'The global scope is not offered on the login page: the main portal address could not be determined from /_about themesUrl',
                );
            }
        });
    }

    toggle(): void {
        if (this.open()) {
            this.close();
        } else {
            this.query.set('');
            this.open.set(true);
        }
    }

    /** Closes the panel and returns the focus to the trigger. */
    close(): void {
        this.open.set(false);
        this.trigger()?.nativeElement.focus();
    }

    /**
     * Closes the panel when the focus moves to an element outside of it (other than the trigger,
     * whose click toggles the panel). The focus stays where the user put it.
     */
    protected onPanelFocusout(event: FocusEvent): void {
        const target = event.relatedTarget as Node | null;
        const panel = event.currentTarget as HTMLElement;
        if (
            this.open() &&
            target &&
            !panel.contains(target) &&
            !this.trigger()?.nativeElement.contains(target)
        ) {
            this.open.set(false);
        }
    }

    protected onAttach(): void {
        afterNextRender(() => this.searchInput()?.nativeElement.focus(), {
            injector: this.injector,
        });
    }

    protected onOverlayKeydown(event: KeyboardEvent): void {
        if (event.key === 'Escape') {
            event.preventDefault();
            this.close();
        }
    }

    /**
     * Arrow keys move the focus between the search field and the links. Tab on the last element
     * and Shift+Tab on the first one close the panel and continue from the trigger.
     */
    protected onPanelKeydown(event: KeyboardEvent): void {
        const targets = [
            this.searchInput()?.nativeElement,
            ...this.entryLinks().map((l) => l.nativeElement),
        ].filter((e): e is HTMLElement => !!e);
        const index = targets.indexOf(document.activeElement as HTMLElement);
        if (event.key === 'Tab') {
            if (index >= 0 && index === (event.shiftKey ? 0 : targets.length - 1)) {
                event.preventDefault();
                this.close();
            }
            return;
        }
        if (event.key !== 'ArrowDown' && event.key !== 'ArrowUp') {
            return;
        }
        if (index < 0) {
            return;
        }
        const next = targets[index + (event.key === 'ArrowDown' ? 1 : -1)];
        if (next) {
            event.preventDefault();
            next.focus();
        }
    }
}
