import { inject, Injectable, Injector, OnDestroy } from '@angular/core';
import { toObservable } from '@angular/core/rxjs-interop';
import { TranslateService } from '@ngx-translate/core';
import {
    HOME_REPOSITORY,
    MdsDefinition,
    MdsQueryCriteria,
    MdsService,
    Node,
    ScopesService,
    SearchService,
} from 'ngx-edu-sharing-api';
import * as rxjs from 'rxjs';
import { BehaviorSubject, combineLatest, Observable, Subject } from 'rxjs';
import {
    debounceTime,
    distinctUntilChanged,
    filter,
    first,
    map,
    pairwise,
    share,
    shareReplay,
    startWith,
    switchMap,
    takeUntil,
    tap,
} from 'rxjs/operators';
import {
    ColumnType,
    ListItemSort,
    ListSortConfig,
    LocalEventsService,
    MdsHelperService,
    MdsWidgetType,
    NodeEntriesDisplayType,
    NodeHelperService,
    notNull,
    SearchHelperService,
} from 'ngx-edu-sharing-ui';
import {
    fromSearchResults,
    NodeDataSourceRemote,
    NodeRemote,
    NodeRequestParams,
} from './node-data-source-remote';
import { SearchPageRestoreService } from './search-page-restore.service';
import { ScopeMdsService } from '../../features/scopes/scope-mds.service';
import { SearchPageService, SearchRequestParams } from './search-page.service';
import { RestConstants } from '../../core-module/rest/rest-constants';
import { ActivatedRoute, Router } from '@angular/router';
import { UserModifiableValuesService } from './user-modifiable-values';
import { SCOPE_BASE_QUERY_PARAMS } from '../../features/scopes/scope-base-query-navigation';
import { Sort } from '@angular/material/sort';

export abstract class SearchPageResults {
    diffCount?: Observable<number>;
    /** Total hit count, emitted once the results of a changed search query are shown. */
    resultsUpdated?: Observable<number>;
    totalResults?: Observable<number>;
    loadingProgress: Observable<number>;
    abstract addNodes(nodes: Node[]): void;

    constructor(
        protected _router: Router,
        protected _searchPage: SearchPageService,
        protected _nodeHelper: NodeHelperService,
    ) {}
    readonly onClick = (node: Node) => {
        this._searchPage.filterBarIsVisible.setUserValue(false);
    };

    readonly onDblClick = (node: Node) => {
        void this._router.navigate([this._nodeHelper.getNodeLink('routerLink', node)], {
            queryParams: this._nodeHelper.getNodeLink('queryParams', node) as any,
        });
    };
}
export interface SearchPageState {
    displayType: NodeEntriesDisplayType;
    sortConfig: ListSortConfig;
}

@Injectable()
export class SearchPageResultsService extends SearchPageResults implements OnDestroy {
    private _injector = inject(Injector);
    private _mds = inject(MdsService);
    private mdsHelperService = inject(MdsHelperService);
    private _search = inject(SearchService);
    private _searchPageRestore = inject(SearchPageRestoreService);
    private _translate = inject(TranslateService);
    private _route = inject(ActivatedRoute);
    private _userModifiableValues = inject(UserModifiableValuesService);
    private _localEvents = inject(LocalEventsService);
    private _scopes = inject(ScopesService);
    /** "view as reader" of editors: part of the search parameters, switching it searches again */
    private _scopeRole = toObservable(this._scopes.searchRole);

    readonly searchSort = this._userModifiableValues.createMapped<Sort>({
        fromString: (v) => JSON.parse(v),
        toString: (v) => JSON.stringify(v),
    });
    readonly resultsDataSource = new NodeDataSourceRemote(this._injector);
    readonly totalResults = this.resultsDataSource.observeTotal();
    readonly collectionsDataSource = new NodeDataSourceRemote(this._injector);
    readonly resultColumns = new BehaviorSubject<ColumnType>({});
    readonly collectionColumns = new BehaviorSubject<ColumnType>({});
    readonly loadingParams = new BehaviorSubject<boolean>(true);
    readonly loadingContent = new BehaviorSubject<boolean>(true);
    readonly loadingCollections = new BehaviorSubject<boolean>(true);
    readonly loadingProgress = new BehaviorSubject<number>(0);
    readonly diffCount = new BehaviorSubject<number>(0);
    readonly resultsUpdated = new Subject<number>();
    /** Emits whenever a new search query is issued (search string / filters / sort changed). */
    readonly searchQueryChanged = new Subject<void>();
    // stores the state of the primary, configurable node entries component
    readonly state = new BehaviorSubject<SearchPageState>({
        displayType: NodeEntriesDisplayType.Grid,
        sortConfig: null,
    });

    private readonly _destroyed = new Subject<void>();

    constructor() {
        const _nodeHelper = inject(NodeHelperService);
        const _router = inject(Router);
        const _searchPage = inject(SearchPageService);

        super(_router, _searchPage, _nodeHelper);
        this._registerPageRestore();
        this._registerSearchObservables();
        this._registerColumns();
        this._registerLoadingProgress();
        this._registerResultDiffCount();
        this._registerDefaultSort();
        this._registerNodesCreated();
    }

    ngOnDestroy(): void {
        this._destroyed.next();
        this._destroyed.complete();
    }

    addNodes(nodes: Node[]): void {
        // the same node can be announced via several channels
        const listed = new Set(this.resultsDataSource.getData().map((node) => node.ref.id));
        const added = nodes.filter((node) => !listed.has(node.ref.id));
        if (added.length) {
            this.resultsDataSource.appendData(added, 'before');
        }
    }

    readonly onDblClick = (node: Node) => {
        void this._router.navigate([this._nodeHelper.getNodeLink('routerLink', node)], {
            queryParams: this._nodeHelper.getNodeLink('queryParams', node) as any,
        });
    };

    /**
     * Adds newly created materials at the first position, as the index does not contain them yet
     * (a refresh might change the position depending on the sorting).
     */
    private _registerNodesCreated() {
        this._localEvents.nodesCreated.pipe(takeUntil(this._destroyed)).subscribe((nodes) => {
            const materials = nodes.filter(
                (node) =>
                    !node.isDirectory &&
                    !node.aspects?.includes(RestConstants.CCM_ASPECT_IO_REFERENCE),
            );
            if (materials.length) {
                this.addNodes(materials);
            }
        });
    }

    private _registerPageRestore() {
        // restore last state
        if (this._searchPageRestore.getRestoreEntry()) {
            this.state.next(this._searchPageRestore.getRestoreEntry().searchState);
        }
        this._searchPageRestore.registerDataSource('materials', this.resultsDataSource);
        this._searchPageRestore.registerDataSource('collections', this.collectionsDataSource);
        this._searchPageRestore.registerSearchState(this.state);
    }

    private _registerSearchObservables() {
        const searchRequestParams: Observable<SearchRequestParams> = rxjs
            .combineLatest([
                this._searchPage.activeRepository.observeValue(),
                // .pipe(tap((value) => console.log('activeRepository changed', value))),
                this._searchPage.activeMetadataSet.observeValue(),
                // .pipe(tap((value) => console.log('activeMetadataSet changed', value))),
                this._searchPage.searchFilters.observeValue(),
                // .pipe(tap((value) => console.log('searchFilters changed', value))),
                this._searchPage.searchString.observeValue(),
                this.state,
                this._scopeRole,
                // .pipe(tap((value) => console.log('searchString changed', value))),
            ])
            .pipe(
                takeUntil(this._destroyed),
                tap(() => this.loadingParams.next(true)),
                // Search filters and facets to fetch depend on the active repository and metadata
                // set. Their values will be set to `null` while data is being determined after
                // repository or metadata set changed. Give other components a tick to do this, so
                // we don't prematurely send a search request with outdated data.
                debounceTime(0),
                filter(
                    ([repository, metadataSet, searchFilters]) =>
                        notNull(repository) && notNull(metadataSet) && notNull(searchFilters),
                ),
                // Wait until the filter bar's MDS instance has registered its needed facets for
                // suggestions at the search service. We don't explicitly include the facets in the
                // search request here to let the search service decide not to update the facets
                // when not needed (e.g., when loading a new page). See comments on
                // `MdsEditorWrapperComponent.registerLegacySuggestions` for further context.
                switchMap((values) =>
                    this._searchPage.facetsToFetch.pipe(
                        first(notNull),
                        map(() => values),
                    ),
                ),
                tap(() => this.loadingParams.next(false)),
                map(
                    ([repository, metadataSet, searchFilters, searchString, state, scopeRole]) =>
                        new SearchRequestParams(
                            repository,
                            metadataSet,
                            searchFilters,
                            searchString,
                            state.sortConfig,
                            scopeRole,
                        ),
                ),
                distinctUntilChanged((x, y) => x.equals(y)),
                share(),
            );
        const collectionRequestParams: Observable<SearchRequestParams> = searchRequestParams.pipe(
            // Omit searchFilters.
            map(
                ({ repository, metadataSet, searchString, sort }) =>
                    new SearchRequestParams(repository, metadataSet, {}, searchString, sort),
            ),
            distinctUntilChanged((x, y) => x.equals(y)),
        );
        searchRequestParams
            .pipe(
                tap(() => this.loadingContent.next(true)),
                // A new query replaces the whole result set, so drop any carried-over selection.
                tap(() => this.searchQueryChanged.next()),
                // debounce so facet list is initialized also on navigation
                debounceTime(1),
                map((params) => this._getSearchRemote(params)),
            )
            .subscribe((remote) => this.resultsDataSource.setRemote(remote));

        collectionRequestParams
            .pipe(
                tap(() => this.loadingCollections.next(true)),
                map((params) => this._getCollectionsSearchRemote(params)),
            )
            .subscribe((remote) => this.collectionsDataSource.setRemote(remote));
        this.resultsDataSource.isLoadingSubject.subscribe((isLoading) =>
            this.loadingContent.next(!!isLoading),
        );
        this.collectionsDataSource.isLoadingSubject.subscribe((isLoading) =>
            this.loadingCollections.next(!!isLoading),
        );
        this.searchSort.registerQueryParameter('sort', this._route);
        this.searchSort
            .observeUserValue()
            .pipe(first())
            .subscribe((sort) => {
                if (sort) {
                    this.patchState({
                        sortConfig: {
                            ...this.state.value.sortConfig,
                            ...sort,
                        },
                    });
                }
            });
    }

    private _registerColumns(): void {
        // Get MDS definition.
        const mds: Observable<MdsDefinition> = rxjs
            .combineLatest([
                this._searchPage.activeRepository.observeValue(),
                this._searchPage.activeMetadataSet.observeValue(),
            ])
            .pipe(
                takeUntil(this._destroyed),
                filter(([repository, metadataSet]) => notNull(repository) && notNull(metadataSet)),
                switchMap(([repository, metadataSet]) =>
                    this._mds.getMetadataSet({ repository, metadataSet }),
                ),
            );
        // Register columns. Inside a scope its card columns replace the mds list
        rxjs.combineLatest([mds, this._scopes.observeActiveScope()])
            .pipe(
                map(([mds, scope]) =>
                    ScopeMdsService.applyCardColumns(
                        this.mdsHelperService.getColumns(mds, 'search'),
                        scope,
                        mds,
                    ),
                ),
            )
            .subscribe(this.resultColumns);
        mds.pipe(
            map((mds) => this.mdsHelperService.getColumns(mds, 'searchCollections')),
        ).subscribe(this.collectionColumns);
    }
    /**
     * switches the default sort based on a present search string or not
     */
    private _registerDefaultSort() {
        const mds$ = combineLatest([
            this._searchPage.activeMetadataSet.observeValue().pipe(filter((mds) => !!mds)),
            this._searchPage.activeRepository.observeValue(),
        ]).pipe(
            switchMap(([metadataSet, repository]) =>
                this._mds.getMetadataSet({
                    repository: repository || HOME_REPOSITORY,
                    metadataSet,
                }),
            ),
            filter((mds) => !!mds.sorts.find((s) => s.id === 'search')),
            shareReplay({ bufferSize: 1, refCount: true }),
        );
        // per mds: the first value of the search string sets the default, later changes (with / without
        // a search string) are handled as the user is switching the sort by. switchMap ends the handling of
        // the previous mds
        mds$.pipe(
            switchMap((mds) => {
                const sorts = mds.sorts.find((s) => s.id === 'search');
                return this._searchPage.searchString.observeValue().pipe(
                    distinctUntilChanged((a, b) => (a == null ? b == null : b != null)),
                    map((searchString, index) => ({ sorts, searchString, initial: index === 0 })),
                );
            }),
            takeUntil(this._destroyed),
        ).subscribe(({ sorts, searchString, initial }) => {
            const state = (searchString ? sorts.defaultSearch : sorts.default) || sorts.default;
            if (initial) {
                let config: Partial<ListSortConfig> = {
                    allowed: true,
                    columns: sorts.columns?.map(
                        ({ id, mode }) =>
                            new ListItemSort('NODE', id, mode as 'ascending' | 'descending'),
                    ),
                };
                // first call: only override if NO state is present
                // i.e. the state is already set via parameters
                if (!this.state.value.sortConfig?.active) {
                    config = {
                        ...config,
                        active: state.sortBy,
                        direction: state.sortAscending ? 'asc' : 'desc',
                    };
                }
                this.patchState({
                    sortConfig: {
                        ...this.state.value.sortConfig,
                        ...config,
                    },
                });
                return;
            }
            // the sort columns of the active scope do not offer it
            if (!this.state.value.sortConfig?.columns?.some((c) => c.name === state.sortBy)) {
                return;
            }
            this.resultsDataSource.sortPanel.active = state.sortBy;
            this.resultsDataSource.sortPanel.direction = state.sortAscending ? 'asc' : 'desc';
            this.resultsDataSource.sortPanel.sortChange.emit({
                active: state.sortBy,
                direction: state.sortAscending ? 'asc' : 'desc',
            });
        });
        // after the mds default: the columns of the scope win
        this._registerScopeSort(mds$);
    }
    /**
     * inside a scope with sort columns (ScopePresentation.sortColumns) these replace the columns of the
     * mds sort "search"; a sort that is not offered any longer falls back to the default of the scope
     * (`defaultSearch` of the mds sort while a search string is present). Leaving such a scope restores
     * the columns of the mds sort
     */
    private _registerScopeSort(mds$: Observable<MdsDefinition>) {
        // the columns of a scope are shown, leaving the scope must restore the mds columns
        let scopeColumnsApplied = false;
        combineLatest([
            mds$,
            this._scopes
                .observeActiveScope()
                .pipe(distinctUntilChanged((a, b) => a?.scopeId === b?.scopeId)),
        ])
            .pipe(takeUntil(this._destroyed))
            .subscribe(([mds, scope]) => {
                const hasScopeColumns = !!scope?.definition?.presentation?.sortColumns?.length;
                if (!hasScopeColumns && !scopeColumnsApplied) {
                    // the mds default of _registerDefaultSort applies
                    return;
                }
                scopeColumnsApplied = hasScopeColumns;
                const config = ScopeMdsService.getSortConfig(mds, 'search', scope, {
                    withSearchString: !!this._searchPage.searchString.getValue(),
                });
                if (!config) {
                    return;
                }
                const current = this.state.value.sortConfig;
                const offered = config.columns.some((c) => c.name === current?.active);
                this.patchState({
                    sortConfig: {
                        ...current,
                        allowed: true,
                        columns: config.columns,
                        ...(offered
                            ? {}
                            : {
                                  active: config.sortBy,
                                  direction: config.sortAscending ? 'asc' : 'desc',
                              }),
                    },
                });
            });
    }

    patchState(data: Partial<SearchPageState>) {
        this.state.next({ ...this.state.value, ...data });
    }

    private _getSearchRemote(params: SearchRequestParams): NodeRemote<Node> {
        // console.log('%cgetSearchRemote', 'font-weight: bold', params);
        return (request: NodeRequestParams) => {
            // console.log('search', request);
            // editing the base query of a scope: search the pool, not the active scope (no reader view)
            const ignoreScope = this._route.snapshot.queryParamMap.has(
                SCOPE_BASE_QUERY_PARAMS.scopeId,
            );
            return this._search
                .search({
                    criteriaFlat: this._getSearchCriteria(params, false),
                    body: {
                        criteria: this._getSearchCriteria(params, true),
                        facetLimit: 5,
                        facetMinCount: 1,
                        resolveCollections: false,
                        resolveUsernames: false,
                        permissions: this._searchPage.reUrl.value
                            ? [RestConstants.ACCESS_CC_PUBLISH]
                            : [],
                        scopeRole: ignoreScope ? undefined : params.scopeRole ?? undefined,
                    },
                    maxItems: request.range.endIndex - request.range.startIndex,
                    skipCount: request.range.startIndex,
                    sortAscending: params.sort ? [params.sort.direction === 'asc'] : null,
                    sortProperties: params.sort ? [params.sort.active] : null,
                    contentType: 'FILES',
                    repository: params.repository,
                    metadataset: params.metadataSet,
                    query: RestConstants.DEFAULT_QUERY_NAME,
                    propertyFilter: [RestConstants.ALL],
                    ignoreScope: ignoreScope ? true : undefined,
                })
                .pipe(
                    tap((r) => {
                        if (r.pagination.total < r.pagination.count) {
                            console.warn(
                                'Total count of items is smaller than total, results might be truncated, check pagination results of api',
                                r.pagination,
                            );
                        }
                    }),
                    map(fromSearchResults),
                );
        };
    }

    private _getCollectionsSearchRemote(params: SearchRequestParams): NodeRemote<Node> {
        const repository = this._searchPage.availableRepositories.value.find(
            ({ id }) => id === params.repository,
        );
        if (
            // We cannot show collections for another repository.
            !repository.isHomeRepo ||
            // We don't show other collections when searching for material to add to a collection.
            this._searchPage.addToCollectionMode.value
        ) {
            this.loadingCollections.next(false);
            return () => rxjs.of({ data: [], total: 0 });
        }
        return (request: NodeRequestParams) => {
            return this._search
                .requestSearch({
                    criteriaFlat: this._getSearchCriteria(params, false),
                    body: {
                        criteria: this._getSearchCriteria(params, true),
                        facets: [],
                    },
                    sortProperties: [
                        RestConstants.CCM_PROP_COLLECTION_PINNED_STATUS,
                        RestConstants.CCM_PROP_COLLECTION_PINNED_ORDER,
                        RestConstants.CM_MODIFIED_DATE,
                    ],
                    sortAscending: [false, true, false],
                    maxItems: request.range.endIndex - request.range.startIndex,
                    skipCount: request.range.startIndex,
                    // sortAscending: request.sort ? [request.sort.direction === 'asc'] : null,
                    // sortProperties: request.sort ? [request.sort.active] : null,
                    contentType: 'ALL', // This is now handled via mds queries
                    repository: params.repository,
                    metadataset: params.metadataSet,
                    query: RestConstants.QUERY_NAME_COLLECTIONS,
                    propertyFilter: [RestConstants.ALL],
                })
                .pipe(map(fromSearchResults));
        };
    }

    private _getSearchCriteria(
        params: SearchRequestParams,
        unfoldTrees: boolean,
    ): MdsQueryCriteria[] {
        let criteria: MdsQueryCriteria[] = Object.entries(params.searchFilters ?? {}).map(
            ([property, values]) => ({ property, values }),
        );
        this.convertCriteria(criteria, unfoldTrees);
        if (params.searchString) {
            criteria.push({ property: 'ngsearchword', values: [params.searchString] });
        }
        return criteria;
    }

    private _registerLoadingProgress(): void {
        rxjs.combineLatest([this.loadingParams, this.loadingContent, this.loadingCollections])
            .pipe(
                map(([loadingParams, loadingContent, loadingCollections]) => {
                    if (loadingParams) {
                        return 10;
                    } else {
                        return 40 + (loadingContent ? 0 : 30) + (loadingCollections ? 0 : 30);
                    }
                }),
                debounceTime(0),
                distinctUntilChanged(),
            )
            .subscribe((progress) => this.loadingProgress.next(progress));
    }

    private _registerResultDiffCount(): void {
        // 'initial' and 'reset' loads show the results of a new query, a 'page' load appends to them
        let queryChangeLoading = false;
        this.resultsDataSource.isLoadingSubject
            .pipe(takeUntil(this._destroyed))
            .subscribe((loading) => {
                if (loading) {
                    queryChangeLoading = loading === 'initial' || loading === 'reset';
                }
            });
        this.resultsDataSource
            .connect()
            .pipe(
                takeUntil(this._destroyed),
                filter(notNull),
                map((nodes) => nodes.length),
                startWith(0),
                pairwise(),
            )
            .subscribe(([previousCount, currentCount]) => {
                // intermediate data while a request is running
                if (this.resultsDataSource.isLoading) {
                    return;
                }
                if (queryChangeLoading) {
                    queryChangeLoading = false;
                    this.resultsUpdated.next(this.resultsDataSource.getTotal());
                    return;
                }
                this.diffCount.next(currentCount - previousCount);
            });
    }

    // TODO: Port `unfoldTrees` methods from 8.0. See
    // https://scm.edu-sharing.com/edu-sharing/community/repository/edu-sharing-angular-core-module/-/blob/5447ea837a99a3dab04395c10464dd417ddb73a1/rest/services/rest-search.service.ts#L34.
    // Also consider a backend solution.
    private convertCriteria(criteria: MdsQueryCriteria[], unfoldTrees = true): void {
        for (const c of criteria) {
            // We get the widget definition from the MDS editor instance, so overrides with `data-`
            // attributes in the MDS template are reflected.
            const widget = this._searchPage.filtersMdsWidgets.value?.find(
                (widget) => widget.definition.id === c.property,
            )?.definition;
            if (widget?.type === MdsWidgetType.MultiValueTree && unfoldTrees) {
                // For multi-value-tree widgets, add all child values of selected values to the
                // search criteria.
                let attach = MdsService.unfoldTreeChilds(c.values, widget);
                if (attach) {
                    if (attach.length > SearchHelperService.MAX_QUERY_CONCAT_PARAMS) {
                        console.info(
                            'param ' +
                                c.property +
                                ' has too many unfold childs (' +
                                attach.length +
                                '), falling back to basic prefix-based search',
                        );
                    } else {
                        c.values = c.values.concat(attach);
                    }
                }
            }
        }
    }
}
