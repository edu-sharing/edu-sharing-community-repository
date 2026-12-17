import { InteractivityChecker } from '@angular/cdk/a11y';
import { BreakpointObserver } from '@angular/cdk/layout';
import {
    Component,
    ElementRef,
    Injector,
    OnDestroy,
    OnInit,
    TemplateRef,
    ViewChild,
    afterNextRender,
    computed,
    inject,
    signal,
    ChangeDetectionStrategy,
} from '@angular/core';
import { toSignal } from '@angular/core/rxjs-interop';
import { ActivatedRoute } from '@angular/router';
import { TranslateService } from '@ngx-translate/core';
import { ConfigService } from 'ngx-edu-sharing-api';
import * as rxjs from 'rxjs';
import { Subject } from 'rxjs';
import { map, switchMap, takeUntil, tap } from 'rxjs/operators';
import { CardDialogRef } from '../../features/dialogs/card-dialog/card-dialog-ref';
import { DialogsService } from '../../features/dialogs/dialogs.service';
import { SearchPageService } from './search-page.service';
import { SCOPE_BASE_QUERY_PARAMS } from '../../features/scopes/scope-base-query-navigation';
import { SearchFieldInternalService } from '../../main/navigation/search-field/search-field-internal.service';

/** Width used when `searchFilterBarWidth` is not configured. */
const DEFAULT_FILTER_BAR_WIDTH_PX = 319;

let nextInstanceId = 0;

@Component({
    selector: 'es-search-page-filters-sidebar',
    templateUrl: './search-page-filters-sidebar.component.html',
    styleUrls: ['./search-page-filters-sidebar.component.scss'],
    changeDetection: ChangeDetectionStrategy.Eager,
    standalone: false,
})
export class SearchPageFiltersSidebarComponent implements OnInit, OnDestroy {
    private searchPage = inject(SearchPageService);
    private dialogs = inject(DialogsService);
    private translate = inject(TranslateService);
    private breakpointObserver = inject(BreakpointObserver);
    private searchFieldInternalService = inject(SearchFieldInternalService);
    private configService = inject(ConfigService);
    private interactivityChecker = inject(InteractivityChecker);
    private injector = inject(Injector);
    private route = inject(ActivatedRoute);
    private readonly queryParamMap = toSignal(this.route.queryParamMap);
    /** editing the base query of a scope searches the public pool, not the scope: no reader view then */
    readonly editingScopeBaseQuery = computed(
        () => !!this.queryParamMap()?.has(SCOPE_BASE_QUERY_PARAMS.scopeId),
    );

    @ViewChild('filtersDialogContent', { static: true }) filtersDialogContent: TemplateRef<unknown>;
    @ViewChild('filtersDialogResetButton', { static: true })
    filtersDialogResetButton: TemplateRef<HTMLElement>;
    @ViewChild('filterBarBody') private filterBarBody: ElementRef<HTMLElement>;

    private readonly instanceId = nextInstanceId++;
    /** Label of the panel's `region` landmark. */
    readonly titleId = `search-page-filters-${this.instanceId}-title`;
    /** id of the panel's `region` landmark, for the nav filters button's `aria-controls` */
    readonly panelId = `search-page-filters-${this.instanceId}-panel`;
    readonly searchFilters = this.searchPage.searchFilters;
    readonly filterBarIsVisible = this.searchPage.filterBarIsVisible;
    readonly showingAllRepositories = this.searchPage.showingAllRepositories;
    readonly isMobileScreen = this.getIsMobileScreen();
    private readonly filterBarVisibleSig = toSignal(
        this.searchFieldInternalService.filterBarVisible,
        { initialValue: false },
    );
    private readonly isMobileSig = toSignal(this.isMobileScreen, { initialValue: false });
    /**
     * Whether the filter bar is collapsed — either closed by the user, or replaced by the filter
     * dialog on a narrow screen. A collapsed bar stays rendered so that its width can animate,
     * which is why it is additionally marked `inert` in the template to keep its controls out of
     * the tab order and the accessibility tree.
     */
    readonly isCollapsed = computed(() => !this.filterBarVisibleSig() || this.isMobileSig());
    /**
     * Initial width of the resizable filter bar, configurable via `searchFilterBarWidth`.
     * `null` until the config is resolved, the filter bar is rendered only afterwards so the
     * resizable directive picks up the value on its first initialization.
     */
    readonly defaultWidthPx = signal<number>(null);
    private readonly destroyed = new Subject<void>();

    async ngOnInit(): Promise<void> {
        this.registerFilterDialog();
        this.searchFieldInternalService.filterPanelId.next(this.panelId);
        this.defaultWidthPx.set(
            await this.configService.get<number>(
                'searchFilterBarWidth',
                DEFAULT_FILTER_BAR_WIDTH_PX,
            ),
        );
    }

    ngOnDestroy(): void {
        this.destroyed.next();
        this.destroyed.complete();
        this.searchFieldInternalService.filterPanelId.next(null);
    }

    /**
     * Resets all user filters.
     *
     * The reset button is only shown while filters are set, so it disappears once activated. To
     * keep keyboard and screen reader users in place, focus moves to the first focusable control
     * of the filter area (the sidebar or the filter dialog) once it has been re-rendered.
     */
    resetFilters(location: 'sidebar' | 'dialog'): void {
        this.searchFilters.setUserValue(null);
        afterNextRender(
            () => {
                const container =
                    location === 'sidebar'
                        ? this.filterBarBody?.nativeElement
                        : document.querySelector<HTMLElement>('.filters-dialog-content');
                this.focusFirstTabbable(container);
            },
            { injector: this.injector },
        );
    }

    private focusFirstTabbable(container: HTMLElement | null | undefined): void {
        const first = Array.from(container?.querySelectorAll<HTMLElement>('*') ?? []).find(
            (element) =>
                this.interactivityChecker.isTabbable(element) &&
                this.interactivityChecker.isVisible(element),
        );
        first?.focus();
    }

    private registerFilterDialog(): void {
        let dialogRefPromise: Promise<CardDialogRef<unknown>>;
        let isMobileScreen: boolean;
        rxjs.combineLatest([
            this.searchFieldInternalService.filterBarVisible,
            this.isMobileScreen.pipe(tap((value) => (isMobileScreen = value))),
        ])
            .pipe(takeUntil(this.destroyed))
            .subscribe(async ([filterBarIsVisible]) => {
                if (isMobileScreen && filterBarIsVisible && !dialogRefPromise) {
                    dialogRefPromise = this.openFilterDialog();
                    const dialogRef = await dialogRefPromise;
                    dialogRef.afterClosed().subscribe(() => {
                        dialogRefPromise = null;
                        if (isMobileScreen) {
                            this.filterBarIsVisible.setUserValue(false);
                        }
                    });
                } else if (!isMobileScreen || !filterBarIsVisible) {
                    void dialogRefPromise?.then((dialogRef) => dialogRef.close());
                }
            });
    }

    private getIsMobileScreen() {
        return this.breakpointObserver
            .observe(['(max-width: 900px)'])
            .pipe(map(({ matches }) => matches));
    }

    private async openFilterDialog(): Promise<CardDialogRef<unknown>> {
        const dialogRef = await this.dialogs.openGenericDialog({
            title: 'SEARCH.FILTERS',
            contentTemplate: this.filtersDialogContent,
            minWidth: 350,
            customHeaderBarContent: this.filtersDialogResetButton,
        });
        this.searchPage.results.totalResults
            .pipe(
                switchMap((results) => this.translate.get('SEARCH.NUMBER_RESULTS', { results })),
                takeUntil(dialogRef.afterClosed()),
            )
            .subscribe((numberResults) => {
                dialogRef.patchConfig({ subtitle: numberResults.toString() });
            });
        return dialogRef;
    }
}
