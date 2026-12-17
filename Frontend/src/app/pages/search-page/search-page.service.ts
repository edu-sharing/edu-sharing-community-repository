import { inject, Injectable, OnDestroy } from '@angular/core';
import { ActivatedRoute, Router } from '@angular/router';
import {
    CollectionService,
    ConfigService,
    MdsService,
    MetadataSetInfo,
    NetworkService,
    Node,
    Repository,
    SavedSearch,
    ScopesService,
    SearchParameters,
} from 'ngx-edu-sharing-api';
import * as rxjs from 'rxjs';
import { BehaviorSubject, Observable, Subject } from 'rxjs';
import { distinctUntilChanged, filter, map, switchMap, takeUntil, tap } from 'rxjs/operators';
import { RestConstants, UIConstants } from '../../core-module/core.module';
import {
    CustomOptions,
    DefaultGroups,
    ElementType,
    HideMode,
    NodesRightMode,
    notNull,
    OptionItem,
} from 'ngx-edu-sharing-ui';
import { OptionsHelperService } from '../../services/options-helper.service';
import { MainNavService } from '../../main/navigation/main-nav.service';
import {
    SearchFieldInstance,
    SearchFieldService,
} from '../../main/navigation/search-field/search-field.service';
import { NavigationScheduler } from './navigation-scheduler';
import { SearchPageResults } from './search-page-results.service';
import { UserModifiableValue, UserModifiableValuesService } from './user-modifiable-values';
import { Widget } from '../../features/mds/mds-editor/mds-editor-instance.service';
import { Sort } from '@angular/material/sort';
import { filterMetadataSets, filterRepositories } from '../../util/repository-filter';

export class SearchRequestParams {
    constructor(
        public readonly repository: string,
        public readonly metadataSet: string,
        public readonly searchFilters: { [key: string]: string[] },
        public readonly searchString: string,
        public readonly sort: Sort,
        /** scopes: role to search the active scope with, null for the own role */
        public readonly scopeRole: SearchParameters['scopeRole'] = null,
    ) {}

    equals(other: SearchRequestParams) {
        return JSON.stringify(this) === JSON.stringify(other);
    }
}
type PrimaryAction = null | 'applyFilter';
interface AddToCollectionMode {
    customOptions: CustomOptions;
    collection: Node;
}

@Injectable()
export class SearchPageService implements OnDestroy {
    private collection = inject(CollectionService);
    private config = inject(ConfigService);
    private mainNavService = inject(MainNavService);
    private mds = inject(MdsService);
    private navigationScheduler = inject(NavigationScheduler);
    private network = inject(NetworkService);
    private route = inject(ActivatedRoute);
    private router = inject(Router);
    private scopes = inject(ScopesService);
    private searchField = inject(SearchFieldService);
    private userModifiableValues = inject(UserModifiableValuesService);

    readonly availableRepositories = new BehaviorSubject<Repository[]>(null);
    readonly activeRepository = this.userModifiableValues.createString();
    readonly showingAllRepositories = new BehaviorSubject<boolean>(null);
    readonly availableMetadataSets = new BehaviorSubject<MetadataSetInfo[]>(null);
    readonly activeMetadataSet = this.userModifiableValues.createString();
    // Whether filters are visible---either as sidebar or dialog on mobile.
    filterBarIsVisible: UserModifiableValue<boolean> = null;
    readonly selection = new BehaviorSubject<Node[]>(null);
    readonly searchFilters = this.userModifiableValues.createDict();
    readonly searchString = this.userModifiableValues.createString();
    readonly loadingProgress = new BehaviorSubject<number>(null);
    readonly reUrl = new BehaviorSubject<string | false>(null);
    readonly applyCollections = new BehaviorSubject<boolean>(false);
    readonly addToCollectionMode = new BehaviorSubject<AddToCollectionMode>(null);
    readonly primaryAction = new BehaviorSubject<PrimaryAction>(null);
    readonly filtersMdsWidgets: BehaviorSubject<Widget[]> = new BehaviorSubject(null);
    /**
     * A list of properties that should be fetched as facets with a search request.
     *
     * The facets are determined by the mds instance of the filter-bar and are used to show
     * suggestions for filter values to the user.
     *
     * Will be set to `null` while a value is being determined. Set to the empty array in case there
     * are no facets to fetch.
     */
    readonly facetsToFetch = new BehaviorSubject<string[]>(null);
    private _results = new BehaviorSubject<SearchPageResults>(null);
    /**
     * observable of custom options to be used for the material list views
     */
    getCustomMaterialOptions = this.addToCollectionMode.pipe(
        distinctUntilChanged(),
        map(() => {
            let custom = {
                useDefaultOptions: true,
            } as CustomOptions;
            if (this.addToCollectionMode.value?.customOptions) {
                custom = this.addToCollectionMode.value?.customOptions;
            }
            return {
                ...custom,
                addOptions: [...(custom.addOptions || [])].filter((f) => !!f),
            } as CustomOptions;
        }),
    );
    get results(): SearchPageResults {
        return this._results.value;
    }
    set results(value: SearchPageResults) {
        this._results.next(value);
    }

    private readonly destroyed = new Subject<void>();

    ngOnDestroy(): void {
        this.destroyed.next();
        this.destroyed.complete();
    }

    /** Initializes the service for use on the search page. */
    init(): void {
        this.initBasicData();
        this.registerSearchField();
        this.initSearchPageUi();
        this.initQueryParams();
        this.registerAllRepositories();
        this.registerAddToCollection();
        this.registerPrimaryAction();
    }

    /**
     * Utilizes this service to provide facet search via a search field when not on the search page.
     *
     * When a search is triggered by either entering a search string and hitting the search button
     * or by selecting a facet, we jump to the search page.
     */
    initSearchFieldOnly(): void {
        this.initBasicData();
        const searchFieldInstance = this.registerSearchField({ autoFocusSearchField: false });
        this.initQueryParams();
        searchFieldInstance.patchConfig({ showFiltersButton: false });
        // Jump to the search page when a search is triggered.
        rxjs.merge(
            searchFieldInstance.onSearchTriggered().pipe(
                // Don't trigger a search when the search field was cleared with the 'X' button.
                filter(({ cleared }) => !cleared),
            ),
            searchFieldInstance.onFilterValuesChanged(),
        ).subscribe(() => {
            this.navigationScheduler.scheduleNavigation({
                route: [UIConstants.ROUTER_PREFIX, 'search'],
            });
        });
    }

    private initBasicData(): void {
        this.registerRepositories();
        this.registerAvailableMetadataSets();
        this.registerActiveMetadataSet();
    }

    private initSearchPageUi(): void {
        this.registerLoadingProgress();
    }

    private initQueryParams(): void {
        this.activeRepository.registerQueryParameter('repo', this.route);
        this.activeMetadataSet.registerQueryParameter('mds', this.route);
        this.searchFilters.registerQueryParameter('filters', this.route);
        this.searchString.registerQueryParameter('q', this.route);
        this.route.queryParams.pipe(map((params) => params.reurl || false)).subscribe(this.reUrl);
        this.route.queryParams
            .pipe(map((params) => params.applyCollections === 'true'))
            .subscribe(this.applyCollections);
    }

    private registerRepositories(): void {
        rxjs.combineLatest([
            this.network.getRepositories(),
            this.config.observeConfig(),
            // a scope (and its base query) only applies to the home repository: no remote ones then
            this.scopes.observeActiveScope().pipe(
                map((scope) => !!scope),
                distinctUntilChanged(),
            ),
        ]).subscribe(([repositories, config, inScope]) => {
            const filtered = filterRepositories(repositories, config);
            const home = filtered.filter((r) => r.isHomeRepo);
            this.availableRepositories.next(inScope && home.length ? home : filtered);
        });
        this.availableRepositories.pipe(filter(notNull)).subscribe((availableRepositories) => {
            this.activeRepository.setSystemValue(availableRepositories[0].id);
            if (!availableRepositories.some(({ id }) => id === this.activeRepository.getValue())) {
                this.activeRepository.resetUserValue();
            }
        });
    }

    private registerAllRepositories(): void {
        this.showingAllRepositories.subscribe((showingAllRepositories) => {
            if (showingAllRepositories) {
                this.activeRepository.setOverrideValue(null);
                // Filters are repository specific and not available across all repositories, so
                // force the filter bar closed (overriding a `true` system default) when switching
                // to the all-repositories view.
                this.filterBarIsVisible.setUserValue(false);
            } else {
                this.activeRepository.unsetOverrideValue();
            }
        });
    }

    private registerAvailableMetadataSets(): void {
        this.activeRepository
            .observeValue()
            .pipe(
                filter(notNull),
                tap(() => this.availableMetadataSets.next(null)),
                switchMap((activeRepository) =>
                    this.availableRepositories.pipe(
                        filter(notNull),
                        map((repositories) => repositories.find((r) => r.id === activeRepository)),
                    ),
                ),
                switchMap((repository) => this.getAvailableMetadataSets(repository)),
            )
            .subscribe((availableMetadataSets) =>
                this.availableMetadataSets.next(availableMetadataSets),
            );
    }

    getAvailableMetadataSets(repository: Repository): Observable<MetadataSetInfo[]> {
        return rxjs
            .combineLatest([
                this.mds.getAvailableMetadataSets(repository.id),
                this.config.observeConfig(),
            ])
            .pipe(
                map(([availableMetadataSets, config]) =>
                    filterMetadataSets(availableMetadataSets, config, repository),
                ),
            );
    }

    private registerActiveMetadataSet(): void {
        this.availableMetadataSets.subscribe((availableMetadataSets) => {
            if (!availableMetadataSets) {
                this.activeMetadataSet.setOverrideValue(null);
            } else {
                this.activeMetadataSet.unsetOverrideValue();
            }
            this.activeMetadataSet.setSystemValue(availableMetadataSets?.[0]?.id);
            if (
                availableMetadataSets &&
                !availableMetadataSets.some((mds) => mds.id === this.activeMetadataSet.getValue())
            ) {
                this.activeMetadataSet.resetUserValue();
            }
        });
    }

    private registerSearchField({ autoFocusSearchField = true } = {}): SearchFieldInstance {
        const searchFieldInstance = this.searchField.enable(
            {
                placeholder: 'SEARCH.SEARCH_STUFF',
                autoFocus: autoFocusSearchField,
                filterBarVisibleStorageKey: 'search-page-filters',
            },
            this.destroyed,
        );
        this.filterBarIsVisible = searchFieldInstance.filterBarIsVisible;
        this.showingAllRepositories.subscribe((showingAllRepositories) => {
            searchFieldInstance.patchConfig({
                showFiltersButton: !showingAllRepositories,
                enableFiltersAndSuggestions: !showingAllRepositories,
            });
        });
        searchFieldInstance
            .onSearchTriggered()
            .subscribe(({ searchString }) => this.searchString.setUserValue(searchString || null));
        this.searchString
            .observeUserValue()
            .subscribe((searchString) => searchFieldInstance.setSearchString(searchString));
        rxjs.combineLatest([
            this.activeRepository.observeValue(),
            this.activeMetadataSet.observeValue(),
        ])
            .pipe(
                takeUntil(this.destroyed),
                filter(([repository, metadataSet]) => notNull(repository) && notNull(metadataSet)),
                map(([repository, metadataSet]) => ({ repository, metadataSet })),
            )
            .subscribe((mdsInfo) => searchFieldInstance.setMdsInfo(mdsInfo));
        searchFieldInstance.onFilterValuesChanged().subscribe((filterValues) => {
            // console.log('onFilterValuesChanged', filterValues);
            this.searchFilters.setUserValue(filterValues);
        });
        this.searchFilters.observeUserValue().subscribe((searchFilters) => {
            // console.log('searchFilters.userValue', searchFilters);
            searchFieldInstance.setFilterValues(searchFilters);
            // Reset the visible search string if the user made unapplied changes.
            searchFieldInstance.setSearchString(this.searchString.getValue());
        });
        return searchFieldInstance;
    }

    private registerLoadingProgress(): void {
        this._results
            .pipe(
                filter(notNull),
                switchMap((results) => results.loadingProgress),
            )
            .subscribe(this.loadingProgress);
    }

    private registerPrimaryAction(): void {
        this.route.queryParamMap
            .pipe(
                map((queryParamMap) => queryParamMap.get('action')),
                distinctUntilChanged(),
            )
            .subscribe((action) => this.primaryAction.next(action as PrimaryAction));
    }
    private registerAddToCollection(): void {
        this.route.queryParamMap
            .pipe(
                map((queryParamMap) => queryParamMap.get('addToCollection')),
                distinctUntilChanged(),
                switchMap((collectionId) =>
                    collectionId ? this.collection.getCollection(collectionId) : rxjs.of(null),
                ),
            )
            .subscribe((collection) => {
                if (collection) {
                    this.addToCollectionMode.next({
                        collection,
                        customOptions: this.getAddToCollectionOptions(collection),
                    });
                } else {
                    this.addToCollectionMode.next(null);
                }
            });
    }

    private getAddToCollectionOptions(collection: Node): CustomOptions {
        const addTo = new OptionItem('SEARCH.ADD_INTO_COLLECTION_SHORT', 'layers', (_, nodes) => {
            void this.mainNavService
                .getDialogs()
                .addToCollectionList(collection, nodes, true, () =>
                    this.leaveAddToCollection(collection),
                );
        });
        addTo.elementType = OptionsHelperService.ElementTypesAddToCollection;
        addTo.permissions = [RestConstants.ACCESS_CC_PUBLISH];
        addTo.permissionsRightMode = NodesRightMode.Effective;
        addTo.permissionsMode = HideMode.Disable;
        addTo.group = DefaultGroups.Reuse;
        addTo.showAlways = true;
        const cancel = new OptionItem('CANCEL', 'close', () =>
            this.leaveAddToCollection(collection),
        );
        cancel.group = DefaultGroups.Delete;
        cancel.elementType = [ElementType.NoneOrUnknown];
        return {
            useDefaultOptions: false,
            addOptions: [cancel, addTo],
        };
    }

    /**
     * Workaround for 11.0, superseded in 12.0: returns to the topic page the search was opened
     * from, otherwise to the collection. Only app-internal paths are accepted as return target.
     */
    private leaveAddToCollection(collection: Node): Promise<boolean> {
        const returnUrl = this.route.snapshot.queryParamMap.get('addToCollectionReturnUrl');
        if (returnUrl?.startsWith('/') && !returnUrl.startsWith('//')) {
            return this.router.navigateByUrl(returnUrl);
        }
        return this.router.navigate([UIConstants.ROUTER_PREFIX + 'collections'], {
            queryParams: { id: collection.ref.id },
        });
    }

    applySavedSearch(savedSearch: SavedSearch) {
        this.activeRepository.setUserValue(savedSearch.repository);
        this.activeMetadataSet.setUserValue(savedSearch.metadataSet);
        this.searchString.setUserValue(savedSearch.searchString);
        this.searchFilters.setUserValue(savedSearch.filters);
    }
}
