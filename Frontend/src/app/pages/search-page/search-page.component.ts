import { animate, state, style, transition, trigger } from '@angular/animations';
import { BreakpointObserver } from '@angular/cdk/layout';
import {
    Component,
    computed,
    effect,
    ElementRef,
    HostBinding,
    inject,
    OnDestroy,
    OnInit,
    TemplateRef,
    ViewChild,
    viewChild,
    ChangeDetectionStrategy,
} from '@angular/core';
import { toSignal } from '@angular/core/rxjs-interop';
import { ActivatedRoute, Router } from '@angular/router';
import { TranslateService } from '@ngx-translate/core';
import { ConfigService, NodeService, Repository, SavedSearchesService } from 'ngx-edu-sharing-api';
import { isTrue, notNull, OptionsHelperDataService, Scope, UIAnimation } from 'ngx-edu-sharing-ui';
import * as rxjs from 'rxjs';
import { combineLatest, firstValueFrom, Observable, Subject } from 'rxjs';
import { filter, map, switchMap, take, takeUntil, tap } from 'rxjs/operators';
import { RestConstants, UIConstants } from '../../core-module/core.module';
import { CardDialogRef } from '../../features/dialogs/card-dialog/card-dialog-ref';
import { DialogsService } from '../../features/dialogs/dialogs.service';
import { MainNavService } from '../../main/navigation/main-nav.service';
import { BreadcrumbsService } from '../../shared/components/breadcrumbs/breadcrumbs.service';
import { NavigationScheduler } from './navigation-scheduler';
import { SearchPageFiltersSidebarComponent } from './search-page-filters-sidebar.component';
import { SearchPageService } from './search-page.service';
import { SCOPE_BASE_QUERY_PARAMS } from '../../features/scopes/scope-base-query-navigation';
import { UserModifiableValue } from './user-modifiable-values';
import { OptionsHelperService } from '../../services/options-helper.service';
import { EditorialSidebarService } from '../../features/editorial-sidebar/editorial-sidebar.service';
import { SearchFieldInternalService } from '../../main/navigation/search-field/search-field-internal.service';

@Component({
    selector: 'es-search-page',
    templateUrl: './search-page.component.html',
    styleUrls: ['./search-page.component.scss'],
    providers: [SearchPageService, OptionsHelperDataService, OptionsHelperService],
    animations: [
        trigger('fadeOut', [
            state('visible', style({ opacity: 1 })),
            state('hidden', style({ opacity: 0 })),
            transition('visible => hidden', [animate(UIAnimation.ANIMATION_TIME_NORMAL)]),
        ]),
        trigger('fromRight', UIAnimation.fromRight()),
    ],
    changeDetection: ChangeDetectionStrategy.Eager,
    standalone: false,
})
export class SearchPageComponent implements OnInit, OnDestroy {
    private breadcrumbsService = inject(BreadcrumbsService);
    private breakpointObserver = inject(BreakpointObserver);
    private dialogs = inject(DialogsService);
    private mainNav = inject(MainNavService);
    private navigationScheduler = inject(NavigationScheduler);
    private router = inject(Router);
    editorialSidebarService = inject(EditorialSidebarService);
    private route = inject(ActivatedRoute);
    private nodeService = inject(NodeService);
    private savedSearchesService = inject(SavedSearchesService);
    searchPage = inject(SearchPageService);
    private configService = inject(ConfigService);
    private translate = inject(TranslateService);
    private searchFieldInternalService = inject(SearchFieldInternalService);

    readonly Scope = Scope;

    @ViewChild('filtersDialogResetButton', { static: true })
    filtersDialogResetButton: TemplateRef<HTMLElement>;
    @ViewChild('filtersDialogContent', { static: true }) filtersDialogContent: TemplateRef<unknown>;

    @HostBinding('class.has-tab-bar') tabBarIsVisible: boolean = null;
    progressBarIsVisible = false;
    queryParamsAllRepositories: { [key: string]: string };

    readonly availableRepositories = this.searchPage.availableRepositories;
    readonly activeRepository = this.searchPage.activeRepository;
    readonly showingAllRepositories = this.searchPage.showingAllRepositories;
    // Assigned by `SearchPageService.registerSearchField()` during `searchPage.init()`, i.e. after
    // this class' field initializers have run---so it has to be read lazily via a getter.
    get filterBarIsVisible(): UserModifiableValue<boolean> {
        return this.searchPage.filterBarIsVisible;
    }
    readonly searchString = this.searchPage.searchString;
    readonly searchFilters = this.searchPage.searchFilters;
    readonly loadingProgress = this.searchPage.loadingProgress;
    readonly isMobileScreen = this.getIsMobileScreen();
    private readonly destroyed = new Subject<void>();

    // Always-visible tab ("Lasche") on the left edge that opens/closes the filter panel,
    // mirroring the editorial sidebar/filter toggle (see es-edge-toggle in the template).
    readonly filtersSidebar = viewChild('filtersSidebarEl', { read: ElementRef });
    /** same ref, read as the component instance — for its `panelId` */
    readonly filtersSidebarComponent = viewChild('filtersSidebarEl', {
        read: SearchPageFiltersSidebarComponent,
    });
    private readonly filterBarVisibleSig = toSignal(
        this.searchFieldInternalService.filterBarVisible,
    );
    private readonly isMobileSig = toSignal(this.isMobileScreen);
    /** whether the left filter panel is currently shown as a side panel (not on mobile) */
    readonly filterBarOpen = computed(() => !!this.filterBarVisibleSig() && !this.isMobileSig());

    constructor() {
        this.registerSidebars();
        this.searchPage.init();
    }

    /** open/close the filter panel (mirrors the former actionbar "Filter" toggle) */
    toggleFilters(): void {
        this.searchFieldInternalService.filtersButtonClicked.next();
    }

    ngOnInit(): void {
        this.initMainNav();
        this.breadcrumbsService.setNodePath(null);
        // the base query of a scope is evaluated in the home repository only: no other repositories
        rxjs.combineLatest([
            this.availableRepositories.pipe(filter(notNull)),
            this.route.queryParamMap.pipe(
                map((params) => params.has(SCOPE_BASE_QUERY_PARAMS.scopeId)),
            ),
        ])
            .pipe(
                map(
                    ([availableRepositories, editingScopeBaseQuery]) =>
                        !editingScopeBaseQuery && availableRepositories.length > 1,
                ),
            )
            .subscribe((tabBarIsVisible) => (this.tabBarIsVisible = tabBarIsVisible));
        this.registerProgressBarIsVisible();
        this.registerFilterDialog();
        this.registerQueryParamsAllRepositories();
        this.registerConfigBehaviours();
    }

    registerConfigBehaviours() {
        combineLatest([
            this.configService.observeConfig({
                forceUpdate: false,
            }),
            this.isMobileScreen,
        ])
            .pipe(take(1))
            .subscribe(([config, isMobileScreen]) => {
                if (
                    config?.searchSidenavMode === 'always' ||
                    (config?.searchSidenavMode === 'auto' && !isMobileScreen)
                ) {
                    this.filterBarIsVisible.setSystemValue(true);
                }
            });
    }

    ngOnDestroy(): void {
        this.destroyed.next();
        this.destroyed.complete();
    }

    goToRepository(repository: Repository): void {
        this.activeRepository.setUserValue(repository.id);
        // Filters are repository specific, so reset them (clears the `filters` query param)
        // when switching to another repository.
        this.searchFilters.resetUserValue();
        this.editorialSidebarService.close();
        this.navigationScheduler.scheduleNavigation({
            route: [UIConstants.ROUTER_PREFIX, 'search'],
        });
        this.editorialSidebarService.close();
    }
    goToAll() {
        this.editorialSidebarService.close();
    }

    private registerFilterDialog(): void {
        let dialogRefPromise: Promise<CardDialogRef<unknown>>;
        let isMobileScreen: boolean;
        rxjs.combineLatest([
            this.searchFieldInternalService.filterBarVisible.pipe(),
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

    private registerSidebars(): void {
        // Make filter- and preview bars mutually exclusive.
        this.searchFieldInternalService.filterBarVisible
            .pipe(takeUntil(this.destroyed), filter(isTrue))
            .subscribe(() => this.editorialSidebarService.close());
        effect(() => {
            if (this.editorialSidebarService.sidebarOpened()) {
                this.filterBarIsVisible.setUserValue(false);
            }
        });
    }

    private registerQueryParamsAllRepositories(): void {
        rxjs.combineLatest([this.route.queryParams, this.searchString.observeQueryParamEntry()])
            .pipe(
                takeUntil(this.destroyed),
                map(([queryParams, searchStringEntry]) => ({
                    addToCollection: queryParams.addToCollection,
                    savedSearch: queryParams.savedSearch,
                    ...searchStringEntry,
                })),
            )
            .subscribe((params) => {
                this.queryParamsAllRepositories = params;
                if (params.savedSearch) {
                    void this.fetchSavedSearch(params.savedSearch);
                    void this.router.navigate([], {
                        queryParams: { savedSearch: null },
                        queryParamsHandling: 'merge',
                        replaceUrl: true,
                    });
                }
            });
    }

    private async openFilterDialog(): Promise<CardDialogRef<unknown>> {
        const dialogRef = await this.dialogs.openGenericDialog({
            title: 'SEARCH.FILTERS',
            contentTemplate: this.filtersDialogContent,
            minWidth: 350,
            customHeaderBarContent: this.filtersDialogResetButton,
        });
        this.searchPage.results?.totalResults
            .pipe(
                switchMap((results) => this.translate.get('SEARCH.NUMBER_RESULTS', { results })),
                takeUntil(dialogRef.afterClosed()),
            )
            .subscribe((numberResults) => {
                dialogRef.patchConfig({ subtitle: numberResults.toString() });
            });
        return dialogRef;
    }

    private getIsMobileScreen() {
        return this.breakpointObserver
            .observe(['(max-width: 900px)'])
            .pipe(map(({ matches }) => matches));
    }

    private initMainNav(): void {
        this.mainNav.setMainNavConfig({
            title: 'SEARCH.TITLE',
            currentScope: 'search',
            canOpen: true,
            onCreate: (nodes) => this.searchPage.results.addNodes(nodes),
        });
        const activeRepositoryIsHome: Observable<boolean> = rxjs
            .combineLatest([this.availableRepositories, this.activeRepository.observeValue()])
            .pipe(
                filter(
                    ([availableRepositories, activeRepository]) =>
                        notNull(availableRepositories) && notNull(activeRepository),
                ),
                map(
                    ([availableRepositories, activeRepository]) =>
                        activeRepository === RestConstants.HOME_REPOSITORY ||
                        availableRepositories.find((r) => r.id === activeRepository).isHomeRepo,
                ),
            );
        activeRepositoryIsHome.subscribe((isHome) =>
            this.mainNav.patchMainNavConfig({
                create: { allowed: isHome, allowBinary: true },
            }),
        );
    }

    onProgressBarAnimationEnd(): void {
        if (this.searchPage.loadingProgress.value >= 100) {
            this.progressBarIsVisible = false;
        }
    }

    private registerProgressBarIsVisible(): void {
        this.searchPage.loadingProgress
            .pipe(filter((progress) => progress < 100))
            .subscribe(() => (this.progressBarIsVisible = true));
    }

    private async fetchSavedSearch(savedSearch: string) {
        this.searchPage.applySavedSearch(
            this.savedSearchesService.savedSearchNodeToSavedSearch(
                await firstValueFrom(this.nodeService.getNode(savedSearch)),
            ),
        );
    }
}
