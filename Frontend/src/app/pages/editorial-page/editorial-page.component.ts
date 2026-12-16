import { scopeEditorUrl } from '../../features/scopes/scope-editor-navigation';
import { SortDirection } from '@angular/material/sort';
import { PlatformLocation } from '@angular/common';
import {
    AfterViewInit,
    Component,
    computed,
    effect,
    ElementRef,
    inject,
    OnDestroy,
    signal,
    TemplateRef,
    untracked,
    ViewChild,
    viewChild,
    ChangeDetectionStrategy,
} from '@angular/core';
import { toSignal } from '@angular/core/rxjs-interop';
import { LoadingScreenService } from '../../main/loading-screen/loading-screen.service';
import {
    Assignment,
    AuthenticationService,
    ConfigService,
    DEFAULT,
    GenericSearchResults,
    HOME_REPOSITORY,
    InviteEvent,
    LoginInfo,
    MdsDefinition,
    MdsService,
    Node,
    NodeEvent,
    NodeShare,
    NodeSuggestion,
    SearchResults,
    ScopesService,
    SearchService,
    SearchServiceUnwrapped,
    SessionStorageService,
    PROPERTY_FILTER_ALL,
} from 'ngx-edu-sharing-api';
import {
    BehaviorSubject,
    combineLatest,
    filter,
    firstValueFrom,
    map,
    Observable,
    Subject,
} from 'rxjs';
import { RestConstants } from '../../core-module/rest/rest-constants';
import { ActivatedRoute, Params, Router } from '@angular/router';
import {
    ActionbarComponent,
    ColumnType,
    Constrain,
    DefaultGroups,
    ElementType,
    FetchEvent,
    Helper,
    InteractionType,
    ListItem,
    ListSortConfig,
    MdsHelperService,
    NodeClickEvent,
    NodeDataSource,
    NodeEntriesDataType,
    NodeEntriesDisplayType,
    NodeEntriesGlobalService,
    NodeEntriesWrapperComponent,
    NodeHelperService,
    OptionItem,
    Scope,
    SearchHelperService,
    ToolpermissionPipe,
    UIConstants,
    Values,
} from 'ngx-edu-sharing-ui';
import { MainNavService } from '../../main/navigation/main-nav.service';
import {
    SearchEvent,
    SearchFieldService,
} from '../../main/navigation/search-field/search-field.service';
import { EditorialPageService, RECENT_ACTIVITY_EVENT_TYPES } from './editorial-page.service';
import {
    debounceTime,
    delay,
    distinctUntilChanged,
    first,
    startWith,
    takeUntil,
} from 'rxjs/operators';
import { BreakpointObserver } from '@angular/cdk/layout';
import { SelectionChange, SelectionModel } from '@angular/cdk/collections';
import { DialogsService } from '../../features/dialogs/dialogs.service';
import { OptionsHelperService } from '../../services/options-helper.service';
import { EditorialBreadcrumbService } from './editorial-breadcrumb/editorial-breadcrumb.service';
import {
    MainComponentType,
    PrimaryMode,
} from '../../features/editorial-sidebar/editorial-sidebar.component';
import { EditorialSidebarService } from '../../features/editorial-sidebar/editorial-sidebar.service';
import { ConfigurationService } from '../../core-module/core.module';
import { RestConnectorService } from '../../core-module/rest/services/rest-connector.service';
import { UIService } from '../../core-module/rest/services/ui.service';
import { UIHelper } from '../../core-ui-module/ui-helper';
import { SearchFieldInternalService } from '../../main/navigation/search-field/search-field-internal.service';
import {
    ScopeEditorialService,
    ScopeEntryChange,
} from '../../features/scopes/scope-editorial.service';
import { ScopeEditorialPanelComponent } from '../../features/scopes/scope-editorial-panel/scope-editorial-panel.component';
import { ScopeMdsService, ScopeWidgets } from '../../features/scopes/scope-mds.service';
import { applyUserLayout, buildWorkspaceColumns } from '../workspace-page/workspace-columns';

type RouteConfig = {
    primaryMode: PrimaryMode;
};

/**
 * In share mode `SearchService` flattens the `InviteEvent` onto the node as a `share` sub-object
 * (see `NodeShare`), which is not part of the `Node` type.
 */
function getShare(node: unknown): InviteEvent | undefined {
    return (node as { share?: InviteEvent })?.share;
}

@Component({
    selector: 'es-editorial-page',
    templateUrl: 'editorial-page.component.html',
    styleUrls: ['editorial-page.component.scss'],
    providers: [OptionsHelperService],
    changeDetection: ChangeDetectionStrategy.Eager,
    standalone: false,
})
export class EditorialPageComponent implements AfterViewInit, OnDestroy {
    /** id of the left filter drawer's `region` landmark */
    private static readonly FILTER_PANEL_ID = 'editorial-filters-panel';

    private router = inject(Router);
    private route = inject(ActivatedRoute);
    private breakpointObserver = inject(BreakpointObserver);
    private dialogs = inject(DialogsService);
    private mdsService = inject(MdsService);
    private mainNav = inject(MainNavService);
    private searchFieldService = inject(SearchFieldService);
    private searchFieldInternalService = inject(SearchFieldInternalService);
    private searchService = inject(SearchService);
    editorialSidebarService = inject(EditorialSidebarService);
    private searchServiceUnwrapped = inject(SearchServiceUnwrapped);
    private configService = inject(ConfigService);
    private searchHelperService = inject(SearchHelperService);
    private optionsHelperService = inject(OptionsHelperService);
    private ui = inject(UIService);
    private connector = inject(RestConnectorService);
    private platformLocation = inject(PlatformLocation);
    private configurationService = inject(ConfigurationService);
    private authenticationService = inject(AuthenticationService);
    editorialPageService = inject(EditorialPageService);
    editorialBreadcrumbService = inject(EditorialBreadcrumbService);
    private nodeHelperService = inject(NodeHelperService);
    private toolpermissionPipe = inject(ToolpermissionPipe);
    private loadingScreenService = inject(LoadingScreenService);
    private nodeEntriesGlobalService = inject(NodeEntriesGlobalService);
    readonly scopesService = inject(ScopesService);
    private scopeEditorialService = inject(ScopeEditorialService);
    private scopeMdsService = inject(ScopeMdsService);
    private storage = inject(SessionStorageService);
    /** hide the filter toggle tab while the global loading screen covers the app */
    readonly isLoading = toSignal(this.loadingScreenService.observeIsLoading(), {
        initialValue: true,
    });

    readonly HOME_REPOSITORY = HOME_REPOSITORY;
    readonly PageCount = 25;
    /**
     * list of fields which are processed before being sent into the criteria list
     */
    readonly IgnoredSearchFields = ['virtual:shareMaxAge'];
    readonly TabWidgetActivities = 'virtual:activityType';
    readonly TabWidgetShares = 'virtual:shareDirection';
    readonly TabWidgetAssignment = 'virtual:assignmentType';
    readonly TabWidgetSuggestions = 'virtual:suggestionType';
    readonly TabWidgetScope = ScopeMdsService.VIEW_WIDGET;
    /** prefix of the list columns that show a property of the entry in the active scope */
    static readonly SCOPE_COLUMN_PREFIX = 'scope:';
    /** session storage key prefix of the column layout of a scope (column chooser) */
    static readonly SCOPE_COLUMNS_STORAGE_KEY = 'editorial_scope_columns_';
    readonly InteractionType = InteractionType;
    readonly NodeEntriesDisplayType = NodeEntriesDisplayType;
    readonly Scope = Scope;
    @ViewChild(ActionbarComponent) actionbarRef: ActionbarComponent;
    /** Bottom selection bar (actions-only); node actions render here, toggles stay in the toolbar. */
    readonly selectionActionbar = viewChild<ActionbarComponent>('selectionActionbarRef');
    readonly nodeEntriesRef = viewChild<NodeEntriesWrapperComponent<NodeEntriesDataType>>(
        NodeEntriesWrapperComponent,
    );
    /** cell template of the scope status columns (registered as custom field rendering) */
    readonly scopeStatusTemplate = viewChild<TemplateRef<unknown>>('scopeStatusTemplateRef');
    /** scope columns with a registered custom field rendering */
    private readonly scopeColumnsRegistered = new Set<string>();
    /** criteria (raw values) of the last search in scope mode, for "edit all hits" */
    private lastScopeCriteria: { [key: string]: string[] } = {};
    readonly scopeHitCount = signal(0);
    /** Whether the selected-nodes overlay above the selection bar is open. */
    selectionOverlayOpen = false;
    private destroyed$ = new Subject<void>();
    isMobile$ = this.breakpointObserver
        .observe(['(max-width: 900px)'])
        .pipe(map(({ matches }) => matches));
    private isMobile = toSignal(this.isMobile$);
    /** Guards the one-time auto-open of the filter bar on desktop page load. */
    private filterBarAutoOpened = false;
    /**
     * mds group, used to fetch the template group AND search query id!
     */
    mdsGroup = signal<string>(null);

    params$ = new BehaviorSubject<RouteConfig>(null);
    private readonly primaryMode = toSignal(this.params$.pipe(map((p) => p?.primaryMode)));
    /** scope mode is usable: feature enabled and the user is an editor of the active scope */
    readonly scopeAvailable = computed(
        () => this.scopesService.enabled() && this.scopesService.isEditor(),
    );
    readonly isScopeMode = computed(() => this.primaryMode() === 'scope');
    loginInfo$ = new BehaviorSubject<LoginInfo>(null);
    queryParams$ = new BehaviorSubject<Params>(null);
    tabSelection$ = new BehaviorSubject<number>(0);

    /**
     * primary component to show in the center
     */
    mainComponent$ = new BehaviorSubject<MainComponentType>(null);
    searchValues$ = new BehaviorSubject<Values>(null);
    mdsLoaded$ = new BehaviorSubject(false);
    searchEvent$: Observable<SearchEvent>;
    /**
     * called when the first init was done (all fields have been parsed and initialized)
     */
    init$ = new BehaviorSubject<boolean>(false);
    /**
     * holds state if this was the first navigation to use replaceUrl for the first param init
     */
    firstNavigation$ = new BehaviorSubject<boolean>(false);
    mdsDefinition$ = new BehaviorSubject<MdsDefinition>(null);
    private mdsDefinition = toSignal(this.mdsDefinition$);
    /**
     * whether the current mds group renders any filter widgets
     */
    readonly filtersAvailable = computed(() => {
        const group = this.mdsGroup();
        const mds = this.mdsDefinition();
        return !!group && !!mds && MdsHelperService.groupHasWidgets(mds, group);
    });
    readonly dataSource = new NodeDataSource<
        Node | NodeShare | NodeEvent | Assignment | NodeSuggestion
    >();
    columns = signal<ColumnType>(null);
    selection = signal<SelectionModel<NodeEntriesDataType | null>>(null);
    private pagination$ = new BehaviorSubject<{
        skipCount: number;
        maxItems: number;
    }>(null);
    /** sort of the scope list: the allowed columns come from the mds sort "editorial_scope" */
    readonly scopeSort = signal<ListSortConfig | null>(null);
    private sort$ = new BehaviorSubject<{ active: string; direction: SortDirection } | null>(null);

    readonly filtersButtonClicked = this.searchFieldInternalService.filtersButtonClicked;
    readonly filterBarVisible = this.searchFieldInternalService.filterBarVisible;

    // Always-visible tab ("Lasche") on the left edge that opens/closes the filter drawer,
    // mirroring the editorial sidebar's toggle (see es-edge-toggle in the template).
    readonly leftSidenav = viewChild('leftSidenavEl', { read: ElementRef });
    /** fallback focus-restore target for the filter drawer's `esFocusOnOpen` (see template) */
    readonly leftSidenavReturnFocus = (): HTMLElement | null =>
        this.searchFieldInternalService.searchFieldComponent.value?.filtersButtonElement() ?? null;
    /** instance-accessible mirror of `FILTER_PANEL_ID`, for template bindings */
    readonly filterPanelId = EditorialPageComponent.FILTER_PANEL_ID;
    private readonly filterBarVisibleSig = toSignal(this.filterBarVisible);
    private readonly mainComponentSig = toSignal(this.mainComponent$);
    /** whether the left filter drawer is currently open (same condition as the mat-sidenav) */
    readonly filterBarOpen = computed(
        () => !!this.filterBarVisibleSig() && !this.mainComponentSig() && this.filtersAvailable(),
    );

    /**
     * Close the filter drawer explicitly (the search field's filters button only toggles). Used by
     * the mobile overlay's close button, where no edge tab is available.
     */
    closeFilters(): void {
        this.searchFieldService.getCurrentInstance()?.filterBarIsVisible.setUserValue(false);
    }

    constructor() {
        // the preview of the scope list offers the fields of the active scope instead of the metadata
        effect(() =>
            this.editorialSidebarService.previewEditor.set(
                this.isScopeMode() && this.scopeAvailable()
                    ? {
                          label: 'SCOPES.EDITORIAL.TAB_EDIT',
                          component: ScopeEditorialPanelComponent,
                          inputs: { compact: true },
                      }
                    : null,
            ),
        );
        /*this.isMobile$.pipe(first()).subscribe((mobile) => {
            this.editorialSidebarService.sidebarOpened.set(!mobile);
        });*/
        // On mobile both drawers present as overlay cards on the same insets, so only one may be
        // open at a time — the filter overlay would otherwise paint on top of the right sidebar
        // (its drawer carries our dialog z-index, while the sidebar is confined to its own drawer's
        // stacking context). Each effect only closes the *other* panel, so they can't ping-pong.
        effect(() => {
            if (this.isMobile() && this.editorialSidebarService.sidebarOpened()) {
                this.closeFilters();
            }
        });
        effect(() => {
            if (this.isMobile() && this.filterBarOpen()) {
                this.editorialSidebarService.sidebarOpened.set(false);
            }
        });
        effect(() => {
            if (
                this.selection()?.selected.length !== 1 &&
                // the scope editorial option also works on multiple nodes or all hits (bulk)
                untracked(
                    () =>
                        this.editorialSidebarService.editorialSidebar?.enabledOption()?.option !==
                            ScopeEditorialService.SIDEBAR_OPTION &&
                        !this.scopeEditorialService.searchTarget(),
                )
            ) {
                this.editorialSidebarService.sidebarOpened.set(false);
            }
            // Inject pending virtual nodes as soon as the node-entries wrapper exists. When returning
            // from a main component the wrapper is re-created after change detection, so it may be
            // absent at the moment the search result arrives — the signal query re-fires this then.
            if (this.nodeEntriesRef()) {
                this.injectVirtualNodes();
            }
        });
        // scope columns (one per field of the active scope): the cell template lives in this page's
        // template
        effect(() => {
            const template = this.scopeStatusTemplate();
            const fields = this.scopesService.fields();
            if (!template) {
                return;
            }
            for (const field of fields) {
                const name = EditorialPageComponent.SCOPE_COLUMN_PREFIX + field.id;
                if (!this.scopeColumnsRegistered.has(name)) {
                    this.scopeColumnsRegistered.add(name);
                    this.nodeEntriesGlobalService.registerCustomFieldRendering({
                        type: 'NODE',
                        name,
                        templateRef: template,
                    });
                }
            }
        });
        // reload the scope list after entries were changed (sidebar option, bulk job) or the
        // active scope was switched
        effect(() => {
            this.scopeEditorialService.changed();
            if (untracked(() => this.isScopeMode() && this.init$.value)) {
                untracked(() => this.reloadScopeMode());
            }
        });
        // a single entry was changed: update the row in place (keeps the selection and the sidebar)
        effect(() => {
            const change = this.scopeEditorialService.entryChanged();
            if (change) {
                untracked(() => this.applyScopeEntryChange(change));
            }
        });
        effect(() => {
            this.scopesService.activeScope();
            if (untracked(() => this.isScopeMode())) {
                // columns and field list depend on the scope; re-registering the tabs re-runs the search
                untracked(() => {
                    void this.registerScopeMode();
                });
            }
        });
        // Editorial page requires a valid, non-guest login; redirect to login otherwise.
        // Init is gated behind the check so an unauthorized session never starts the page's flow.
        this.connector.isLoggedIn().subscribe({
            next: (login) => {
                if (login.isValidLogin && !login.isGuest && !login.currentScope) {
                    this.initEditorial();
                } else if (!login.isValidLogin) {
                    // No live session -> reconnect (the login page has no session to bounce back).
                    this.ui.goToLogin();
                } else {
                    // A *valid* guest session: editorial is not available to guests, and /login
                    // would just bounce the live session straight back here. Inform via toast and
                    // leave to the configured default location instead.
                    void UIHelper.goToDefaultLocation(
                        this.router,
                        this.platformLocation,
                        this.configurationService,
                    );
                }
            },
            error: () => this.ui.goToLogin(),
        });
    }

    /** Page setup; runs only once a valid, non-guest session is confirmed. */
    private initEditorial(): void {
        this.authenticationService
            .observeLoginInfo()
            .subscribe((loginInfo) => this.loginInfo$.next(loginInfo));
        this.mainNav.setMainNavConfig({
            showUser: true,
            showScope: true,
            currentScope: 'editorial',
            title: 'EDITORIAL.TITLE',
            show: true,
            hideSearchField: false,
            create: {
                allowed: true,
                allowBinary: true,
            },
            showNavigation: true,
        });
        this.searchFieldService.enable(
            {
                showFiltersButton: true,
                enableFiltersAndSuggestions: false,
            },
            this.destroyed$,
        );
        // Let the main nav's filters button point `aria-controls` at this page's filter drawer.
        this.searchFieldInternalService.filterPanelId.next(EditorialPageComponent.FILTER_PANEL_ID);
        this.searchFieldService
            .observeCurrentInstance()
            .pipe(
                takeUntil(this.destroyed$),
                filter((i) => !!i),
                first(),
            )
            .subscribe((instance) => {
                this.searchEvent$ = instance.onSearchTriggered();
                this.initSubscription();
            });
        this.route.queryParams.subscribe(this.queryParams$);
        this.route.params.subscribe(this.params$);
        this.registerMode();
    }

    ngAfterViewInit(): void {
        this.prepareOptions();
    }

    private prepareOptions() {
        const reject = new OptionItem(
            'EDITORIAL.OPTION.REJECT_SHARE',
            'cancel_schedule_send',
            (element: InviteEvent[]) => {
                const elements = this.optionsHelperService.getObjects(
                    element,
                    this.nodeEntriesRef()!.optionsHelper.getData(),
                );
                void this.dialogs.openRejectShareDialog(elements);
            },
        );
        reject.elementType = [ElementType.Node, ElementType.SavedSearch];
        reject.constrains = [Constrain.User];
        reject.group = DefaultGroups.Delete;
        reject.showAsAction = true;
        reject.customShowCallback = async (nodes) => {
            return (
                this.params$.value.primaryMode === 'share' &&
                nodes.every(
                    (n) =>
                        getShare(n)?.shareStatus !== 'REJECTED' &&
                        getShare(n)?.sharedBy.authorityName !==
                            this.loginInfo$.value?.authorityName,
                )
            );
        };

        const unreject = new OptionItem(
            'EDITORIAL.OPTION.UNREJECT_SHARE',
            'cancel_schedule_send',
            (element: InviteEvent[]) => {
                const elements = this.optionsHelperService.getObjects(
                    element,
                    this.nodeEntriesRef()!.optionsHelper.getData(),
                );
                void this.dialogs.unrejectShares(elements);
            },
        );
        unreject.elementType = [ElementType.Node, ElementType.SavedSearch];
        unreject.constrains = [Constrain.User];
        unreject.group = DefaultGroups.Primary;
        unreject.showAsAction = true;
        unreject.customShowCallback = async (nodes) => {
            return (
                this.params$.value.primaryMode === 'share' &&
                nodes.every((n) => getShare(n)?.shareStatus === 'REJECTED')
            );
        };
        const scopeEditorial = new OptionItem(
            'EDITORIAL.SCOPE.OPTION.EDIT',
            'edit_note',
            (node: Node, nodes?: Node[]) => {
                const elements = this.optionsHelperService.getObjects(
                    nodes ?? node,
                    this.nodeEntriesRef()!.optionsHelper.getData(),
                );
                this.openScopeEditorial(elements as Node[]);
            },
        );
        scopeEditorial.elementType = [ElementType.Node];
        scopeEditorial.group = DefaultGroups.Primary;
        scopeEditorial.priority = 5;
        scopeEditorial.showAsAction = true;
        scopeEditorial.showAlways = true;
        // with "all N selected" it edits all hits (bulk via `searchTarget`)
        scopeEditorial.supportsAllResults = true;
        scopeEditorial.toolpermissions = [RestConstants.TOOLPERMISSION_SCOPE_WRITE];
        scopeEditorial.customShowCallback = async () =>
            this.params$.value?.primaryMode === 'scope' && this.scopeAvailable();
        // Split actionbar (mirrors search/workspace): the toolbar actionbar shows toggle options
        // only; node actions move to the bottom selection bar.
        void this.nodeEntriesRef()?.initOptionsGenerator({
            actionbar: [this.actionbarRef, this.selectionActionbar?.()].filter(Boolean),
            customOptions: {
                useDefaultOptions: true,
                addOptions: [reject, unreject, scopeEditorial],
            },
        });
    }

    ngOnDestroy(): void {
        console.log('destroy');
        this.editorialSidebarService.previewEditor.set(null);
        this.destroyed$.next();
        this.destroyed$.complete();
        this.searchFieldInternalService.filterPanelId.next(null);
    }

    /**
     * Informs the user that no elements can be created in the current editorial view and offers
     * a shortcut to the workspace (mirrors the workspace "create not allowed" dialog).
     */
    private async showCreateNotAllowed(): Promise<void> {
        const dialogRef = await this.dialogs.openGenericDialog({
            title: 'EDITORIAL.CREATE_NOT_ALLOWED.TITLE',
            message: 'EDITORIAL.CREATE_NOT_ALLOWED.MESSAGE',
            buttons: [
                {
                    label: 'SIDEBAR.WORKSPACE',
                    config: { color: 'primary', position: 'opposite' },
                },
                { label: 'CLOSE', config: { color: 'standard' } },
            ],
        });
        dialogRef.afterClosed().subscribe((response) => {
            if (response === 'SIDEBAR.WORKSPACE') {
                void this.router.navigate([UIConstants.ROUTER_PREFIX, 'workspace']);
            }
        });
    }

    private registerMode() {
        this.params$.subscribe(async (p) => {
            // we disable here, assignment is the only component and will set it later
            this.mainNav.patchMainNavConfig({
                create: {
                    allowed: 'EMIT_EVENT',
                },
                onCreateNotAllowed: () => this.showCreateNotAllowed(),
            });
            this.editorialBreadcrumbService.mode.set(p.primaryMode);
            if (p.primaryMode === 'activity') {
                this.columns.set({
                    Default: [
                        new ListItem('NODE', RestConstants.LOM_PROP_TITLE),
                        new ListItem('EVENT', 'eventType'),
                        new ListItem('EVENT', 'timestamp'),
                    ],
                });
                this.mdsDefinition$.next(
                    await firstValueFrom(
                        this.mdsService.getMetadataSet({ repository: HOME_REPOSITORY }),
                    ),
                );
                const widget = MdsHelperService.getWidget(
                    this.TabWidgetActivities,
                    null,
                    this.mdsDefinition$.value.widgets,
                );
                this.mdsGroup.set('editorial_activity');
                if (widget == null) {
                    console.warn(
                        'Can not register tabs since widget definition was not found',
                        this.TabWidgetActivities,
                    );
                } else {
                    this.editorialPageService.registerTabsFromWidget(widget);
                }
            } else if (p.primaryMode === 'share') {
                this.columns.set({
                    Default: [
                        new ListItem('NODE', RestConstants.LOM_PROP_TITLE),
                        new ListItem('SHARE', 'sharedBy'),
                        new ListItem('SHARE', 'timestamp'),
                    ],
                });
                this.mdsDefinition$.next(
                    await firstValueFrom(
                        this.mdsService.getMetadataSet({ repository: HOME_REPOSITORY }),
                    ),
                );
                const widget = MdsHelperService.getWidget(
                    this.TabWidgetShares,
                    null,
                    this.mdsDefinition$.value.widgets,
                );
                this.mdsGroup.set('editorial_share');
                if (widget == null) {
                    console.warn(
                        'Can not register tabs since widget definition was not found',
                        this.TabWidgetShares,
                    );
                } else {
                    this.editorialPageService.registerTabsFromWidget(widget);
                }
            } else if (p.primaryMode === 'suggestions') {
                this.mainNav.patchMainNavConfig({
                    currentScope: 'editorial_suggestions',
                    title: 'EDITORIAL.TITLE_SUGGESTIONS',
                });
                this.columns.set({ Default: ListItem.getSuggestionDefaults() });
                this.mdsDefinition$.next(
                    await firstValueFrom(
                        this.mdsService.getMetadataSet({ repository: HOME_REPOSITORY }),
                    ),
                );
                const widget = MdsHelperService.getWidget(
                    this.TabWidgetSuggestions,
                    null,
                    this.mdsDefinition$.value.widgets,
                );
                this.mdsGroup.set('editorial_suggestions');
                if (widget == null) {
                    console.warn(
                        'Can not register tabs since widget definition was not found',
                        this.TabWidgetSuggestions,
                    );
                } else {
                    this.editorialPageService.registerTabsFromWidget(widget);
                }
            } else if (p.primaryMode === 'scope') {
                await this.registerScopeMode();
            } else if (p.primaryMode === 'assignment') {
                this.mainNav.patchMainNavConfig({
                    currentScope: 'editorial_assignment',
                    title: 'EDITORIAL.TITLE_ASSIGNMENT',
                });
                this.columns.set({
                    Default: [
                        new ListItem('ASSIGNMENT', 'title'),
                        // new ListItem('ASSIGNMENT', 'type'),
                        new ListItem('ASSIGNMENT', 'status'),
                        new ListItem('ASSIGNMENT', 'endTime'),
                        new ListItem('ASSIGNMENT', 'submissionStatus'),
                    ],
                });
                this.mdsDefinition$.next(
                    await firstValueFrom(
                        this.mdsService.getMetadataSet({ repository: HOME_REPOSITORY }),
                    ),
                );
                const widget = MdsHelperService.getWidget(
                    this.TabWidgetAssignment,
                    null,
                    this.mdsDefinition$.value.widgets,
                );
                const createAssignment = new OptionItem(
                    'EDITORIAL.OPTIONS.CREATE_ASSIGNMENT',
                    'task',
                    () => this.goToComponent('manageAssignment'),
                );
                createAssignment.group = DefaultGroups.Create;
                createAssignment.toolpermissions = [
                    RestConstants.TOOLPERMISSION_CREATE_ELEMENTS_ASSIGNMENTS,
                ];
                this.updateCreateOptions([createAssignment]);
                this.mdsGroup.set('editorial_assignment');
                if (widget == null) {
                    console.warn(
                        'Can not register tabs since widget definition was not found',
                        this.TabWidgetAssignment,
                    );
                } else {
                    const canCreate = await this.toolpermissionPipe.transform(
                        RestConstants.TOOLPERMISSION_CREATE_ELEMENTS_ASSIGNMENTS,
                    );
                    // hide created tab if user can not create assignments
                    this.editorialPageService.registerTabs(
                        this.editorialPageService
                            .mapWidgetToTabs(widget)
                            .filter((t) => canCreate || t.id !== 'created'),
                    );
                }
            }
        });
    }

    private initSubscription() {
        combineLatest([
            this.queryParams$,
            this.params$,
            this.editorialPageService.observeTabs().pipe(filter((t) => t?.length > 0)),
        ])
            .pipe(takeUntil(this.destroyed$), debounceTime(10))
            .subscribe(([params, primary]) => {
                void this.processCurrentValues(params, primary);
            });

        // when primary mode change -> trigger a full reinit
        this.params$
            .pipe(
                startWith(this.params$.value),
                debounceTime(0),
                distinctUntilChanged((a, b) => a?.primaryMode === b?.primaryMode),
            )
            .subscribe(() => this.init$.next(false));
        combineLatest([
            this.init$.pipe(
                takeUntil(this.destroyed$),
                distinctUntilChanged(),
                filter((i) => i),
            ),
            this.searchEvent$.pipe(
                startWith({
                    searchString: this.queryParams$.value.q || '',
                    cleared: false,
                }),
                distinctUntilChanged(),
            ),
            this.tabSelection$.pipe(distinctUntilChanged()),
            this.pagination$.pipe(distinctUntilChanged((a, b) => Helper.objectEquals(a, b))),
            this.mainComponent$.pipe(distinctUntilChanged()),
            // first one will be the init of the set
            this.searchValues$.pipe(distinctUntilChanged((a, b) => Helper.objectEquals(a, b))),
            this.sort$.pipe(distinctUntilChanged((a, b) => Helper.objectEquals(a, b))),
        ])
            .pipe(
                takeUntil(this.destroyed$),
                filter(([init]) => init),
                distinctUntilChanged(),
                debounceTime(50),
            )
            .subscribe(([_, search, tab, pagination, mainComponent, values, sort]) => {
                const queryParams = {
                    q: search?.searchString,
                    offset: pagination?.skipCount || null,
                    size: pagination?.maxItems || null,
                    sortBy: sort?.active || null,
                    sortAscending: sort?.active ? sort.direction === 'asc' : null,
                    mainComponent,
                    filters: JSON.stringify({
                        ...values,
                        ...this.editorialPageService.buildSearchCriteria(tab),
                    }),
                };
                // console.log(this.editorialPageService.buildSearchCriteria(tab));
                void this.router.navigate(['./'], {
                    relativeTo: this.route,
                    replaceUrl: !this.firstNavigation$.value,
                    queryParams,
                    queryParamsHandling: 'merge',
                });
                this.firstNavigation$.next(true);
            });
    }

    private async processCurrentValues(params: Params, routeConfig: RouteConfig) {
        this.clearSelection();
        const instance = this.searchFieldService.getCurrentInstance();
        instance.patchConfig({
            placeholder: 'EDITORIAL.SEARCH_PLACEHOLDER.' + routeConfig.primaryMode.toUpperCase(),
            showFiltersButton: !params.mainComponent && this.filtersAvailable(),
        });
        // Auto-open the filter bar once on desktop load, but only when the group definitely has
        // filter widgets; afterwards respect the user's manual open/close state.
        if (
            !this.filterBarAutoOpened &&
            this.isMobile() === false &&
            !params.mainComponent &&
            this.filtersAvailable()
        ) {
            this.filterBarAutoOpened = true;
            instance.filterBarIsVisible.setUserValue(true);
        }
        const mds = await firstValueFrom(this.mdsDefinition$.pipe(filter((m) => !!m)));
        const criteria = JSON.parse(params.filters || '{}') as Values;
        const originalCriteria = Helper.deepCopy(criteria);
        this.mainComponent$.next(params.mainComponent || null);
        if (!this.mainComponent$.value) {
            this.editorialBreadcrumbService.path.set([]);
        }
        const pagination = {
            skipCount: parseInt(params.offset) || 0,
            maxItems: parseInt(params.size) || this.PageCount,
        };
        this.pagination$.next(pagination);
        if (params.sortBy && this.scopeSort()) {
            const sort = {
                active: params.sortBy as string,
                direction: (params.sortAscending === 'true' ? 'asc' : 'desc') as SortDirection,
            };
            this.scopeSort.update((config) => ({ ...config, ...sort }));
            this.sort$.next(sort);
        }
        this.tabSelection$.next(this.editorialPageService.resolveTabForCriteria(criteria));
        // deep copy since it is modified via IgnoredSearchFields!
        this.searchValues$.next(Helper.deepCopy(criteria));
        let ngsearchword = '';
        if (params.q) {
            ngsearchword = params.q;
            this.searchFieldService.getCurrentInstance().setSearchString(params.q);
        }

        this.IgnoredSearchFields.forEach((f) => delete criteria[f]);
        const searchCriteria = this.searchHelperService.convertCritieria(
            {
                ...criteria,
                ...this.editorialPageService.buildSearchCriteria(this.tabSelection$.value),
                ...(ngsearchword
                    ? { [RestConstants.PRIMARY_SEARCH_CRITERIA]: [ngsearchword] }
                    : {}),
            },
            mds.widgets,
            true,
        );

        // this is the first call. In this case, we wait to get a new event with the default uri parameters before loading
        await firstValueFrom(
            this.mdsLoaded$.pipe(
                filter((v) => v),
                first(),
                delay(200), // safety margin so the facet widgets subscribe before search() (FF/Safari)
            ),
        );
        this.init$.next(true);
        if (Object.keys(params).length === 0) {
            return;
        }

        this.prepareOptions();
        this.dataSource.isLoading = true;
        this.dataSource.reset();
        this.clearSelection();

        this.nodeEntriesRef()?.setPaginator(pagination);
        // wait for mds and delay to make sure the facets are registered

        if (routeConfig.primaryMode === 'activity') {
            const searchCriteria = this.searchHelperService.convertCritieria(
                {
                    ...criteria,
                    ...(ngsearchword
                        ? { [RestConstants.PRIMARY_SEARCH_CRITERIA]: [ngsearchword] }
                        : {}),
                },
                mds.widgets,
                true,
            );
            const activityTabKey = this.editorialPageService.buildSearchCriteria(
                this.tabSelection$.value,
            )[this.TabWidgetActivities]?.[0];
            this.searchService
                .search({
                    searchMode: 'recentActivity',
                    metadataset: DEFAULT,
                    query: null,
                    repository: HOME_REPOSITORY,
                    ...pagination,
                    contentType: 'ALL',
                    eventType: RECENT_ACTIVITY_EVENT_TYPES[activityTabKey],
                    body: {
                        facetLimit: 5,
                        facetMinCount: 1,
                        criteria: searchCriteria,
                    },
                })
                .subscribe((event) => {
                    this.dataSource.isLoading = false;
                    this.setNewData(event);
                });
        } else if (routeConfig.primaryMode === 'share') {
            const searchCriteria = this.searchHelperService.convertCritieria(
                {
                    ...criteria,
                    ...(ngsearchword
                        ? { [RestConstants.PRIMARY_SEARCH_CRITERIA]: [ngsearchword] }
                        : {}),
                },
                mds.widgets,
                true,
            );
            const maxAge = originalCriteria['virtual:shareMaxAge']?.[0];
            this.searchService
                .search({
                    searchMode: 'shares',
                    metadataset: DEFAULT,
                    query: null,
                    repository: HOME_REPOSITORY,
                    contentType: 'ALL',
                    direction: this.editorialPageService.buildSearchCriteria(
                        this.tabSelection$.value,
                    )[this.TabWidgetShares] as any,
                    maxAge: !maxAge || maxAge === 'unlimited' ? null : parseInt(maxAge),
                    ...pagination,
                    body: {
                        facetLimit: 5,
                        facetMinCount: 1,
                        criteria: searchCriteria,
                    },
                })
                .subscribe((event) => {
                    this.dataSource.isLoading = false;
                    this.setNewData(event);
                });
        } else if (routeConfig.primaryMode === 'suggestions') {
            const searchCriteria = this.searchHelperService.convertCritieria(
                {
                    ...criteria,
                    ...(ngsearchword
                        ? { [RestConstants.PRIMARY_SEARCH_CRITERIA]: [ngsearchword] }
                        : {}),
                },
                mds.widgets,
                true,
            );
            const tabCriteria = this.editorialPageService.buildSearchCriteria(
                this.tabSelection$.value,
            );
            this.searchService
                .search<GenericSearchResults>({
                    searchMode: 'suggestions',
                    metadataset: DEFAULT,
                    query: null,
                    status: ['PENDING'],
                    repository: HOME_REPOSITORY,
                    type: tabCriteria[this.TabWidgetSuggestions] as any,
                    contentType: 'ALL',
                    ...pagination,
                    body: {
                        facetLimit: 5,
                        facetMinCount: 1,
                        criteria: searchCriteria,
                    },
                })
                .subscribe((event) => {
                    this.dataSource.isLoading = false;
                    this.setNewData(event);
                });
        } else if (routeConfig.primaryMode === 'scope') {
            if (!this.scopeAvailable()) {
                this.dataSource.isLoading = false;
                this.scopeHitCount.set(0);
                this.dataSource.setData([]);
                return;
            }
            this.lastScopeCriteria = {
                ...criteria,
                ...this.editorialPageService.buildSearchCriteria(this.tabSelection$.value),
                ...(ngsearchword
                    ? { [RestConstants.PRIMARY_SEARCH_CRITERIA]: [ngsearchword] }
                    : {}),
            };
            this.searchService
                .search<SearchResults>({
                    repository: HOME_REPOSITORY,
                    metadataset: DEFAULT,
                    query: RestConstants.DEFAULT_QUERY_NAME,
                    contentType: 'FILES',
                    // the scope columns read node.properties (effective value of replacing fields)
                    propertyFilter: [PROPERTY_FILTER_ALL],
                    ...(this.scopeSort()?.active
                        ? {
                              sortProperties: [this.scopeSort().active],
                              sortAscending: [this.scopeSort().direction === 'asc'],
                          }
                        : {}),
                    ...pagination,
                    body: {
                        facetLimit: 5,
                        facetMinCount: 1,
                        criteria: searchCriteria,
                        resolveCollections: false,
                        resolveUsernames: true,
                    },
                })
                .subscribe({
                    next: (event) => {
                        this.dataSource.isLoading = false;
                        this.scopeHitCount.set(event.pagination?.total ?? 0);
                        this.setNewData(event);
                    },
                    error: () => {
                        this.dataSource.isLoading = false;
                    },
                });
        } else if (routeConfig.primaryMode === 'assignment') {
            this.searchService
                .search({
                    searchMode: 'assignments',
                    metadataset: DEFAULT,
                    query: null,
                    repository: HOME_REPOSITORY,
                    contentType: 'ALL',
                    sortProperties: [RestConstants.CM_PROP_C_CREATED],
                    sortAscending: [false],
                    direction: this.editorialPageService.buildSearchCriteria(
                        this.tabSelection$.value,
                    )[this.TabWidgetShares] as any,
                    ...pagination,
                    body: {
                        facetLimit: 5,
                        facetMinCount: 1,
                        criteria: searchCriteria,
                    },
                })
                .subscribe((event) => {
                    this.dataSource.isLoading = false;
                    this.setNewData(event);
                });
        } else {
            this.searchService
                .search<SearchResults>({
                    repository: HOME_REPOSITORY,
                    metadataset: DEFAULT,
                    query: this.mdsGroup(),
                    body: {
                        criteria: searchCriteria,
                        resolveCollections: false,
                        resolveUsernames: true,
                    },
                })
                .subscribe((result) => {
                    this.dataSource.setData(result.nodes, result.pagination);
                });
        }
    }
    private async registerScopeMode() {
        const scope = this.scopesService.activeScope();
        this.mainNav.patchMainNavConfig({
            currentScope: 'editorial_scope',
            title: 'EDITORIAL.TITLE_SCOPE',
        });
        this.mdsDefinition$.next(
            await firstValueFrom(this.mdsService.getMetadataSet({ repository: HOME_REPOSITORY })),
        );
        const scopeWidgets = await firstValueFrom(
            this.scopeMdsService.observeWidgets(scope?.definition?.mds),
        );
        this.columns.set({ Default: await this.getScopeColumns(scopeWidgets) });
        this.scopeSort.set(this.getScopeSort(this.mdsDefinition$.value));
        const widget = MdsHelperService.getWidget(
            this.TabWidgetScope,
            null,
            this.mdsDefinition$.value.widgets,
        );
        this.mdsGroup.set('editorial_scope');
        if (widget == null) {
            console.warn(
                'Can not register tabs since widget definition was not found',
                this.TabWidgetScope,
            );
        } else {
            this.editorialPageService.registerTabsFromWidget(widget);
        }
    }

    /**
     * the standard columns (for now the `workspaceColumns` of the client config, like "my files" in
     * the workspace), followed by all fields of the active scope (effective value, original value of
     * replaced fields). The user layout of the column chooser is stored per scope
     */
    private async getScopeColumns(scopeWidgets: ScopeWidgets): Promise<ListItem[]> {
        const fields = this.scopesService.fields().map((f) => f.id);
        const scopeColumns = fields.map((property) => {
            const column = new ListItem(
                'NODE',
                EditorialPageComponent.SCOPE_COLUMN_PREFIX + property,
            );
            column.label = ScopeMdsService.getLabel(scopeWidgets, property);
            return column;
        });
        const config = await firstValueFrom(this.configService.observeConfig());
        const standardColumns = buildWorkspaceColumns({
            connector: this.connector,
            config: config?.workspaceColumns,
            root: 'MY_FILES',
        })
            // a field of the scope (e.g. a replaced title) is shown by its scope column
            .filter((column) => !fields.includes(column.name));
        const columns = [...standardColumns, ...scopeColumns];
        const stored = await this.storage.get<ListItem[]>(this.getScopeColumnsStorageKey(), null);
        return applyUserLayout(columns, stored);
    }

    private getScopeColumnsStorageKey() {
        return (
            EditorialPageComponent.SCOPE_COLUMNS_STORAGE_KEY +
            (this.scopesService.activeScope()?.scopeId ?? '')
        );
    }

    /** column chooser of the scope list */
    saveScopeColumns(columns: ListItem[]) {
        if (this.isScopeMode()) {
            void this.storage.set(this.getScopeColumnsStorageKey(), columns);
        }
    }

    /** property of a scope status column, see `SCOPE_COLUMN_PREFIX` */
    getScopeColumnProperty(item: ListItem): string {
        return item.name.substring(EditorialPageComponent.SCOPE_COLUMN_PREFIX.length);
    }

    private reloadScopeMode() {
        if (this.queryParams$.value && this.params$.value) {
            void this.processCurrentValues(this.queryParams$.value, this.params$.value);
        }
    }

    private applyScopeEntryChange(change: ScopeEntryChange) {
        const wrapper = this.nodeEntriesRef();
        const node = (wrapper?.dataSource?.getData() as Node[] | undefined)?.find(
            (n) => this.nodeHelperService.getOriginalId(n) === change.nodeId,
        );
        // in place: the selection (and so the sidebar) keeps the same objects, `updateNodes` would
        // re-select and close it; the scope cells recompute on `entryChanged`
        if (node) {
            Object.assign(
                node,
                ScopeEditorialService.applyEntryChange(node, change, this.scopesService.fields()),
            );
            // same object: views of the sidebar that read it once read it again
            this.editorialSidebarService.notifyNodesUpdated();
        }
    }

    /**
     * opens the scope editorial sidebar option for the given nodes, or for all hits if the user
     * selected them (`searchTarget` is kept in sync by `allResultsSelectedChange`)
     */
    openScopeEditorial(nodes: Node[]) {
        this.editorialSidebarService.nodes.set(nodes);
        this.editorialSidebarService.showOption({
            option: ScopeEditorialService.SIDEBAR_OPTION,
            trap: false,
        });
    }

    /**
     * the user chose "select all N" in the list: edit all hits of the current search (bulk)
     * instead of the loaded selection, or go back to the loaded selection
     */
    allResultsSelectedChange(allSelected: boolean) {
        if (!allSelected) {
            this.scopeEditorialService.searchTarget.set(null);
            return;
        }
        this.scopeEditorialService.openForSearch({
            search: {
                mds: DEFAULT,
                query: RestConstants.DEFAULT_QUERY_NAME,
                criteria: this.lastScopeCriteria,
            },
            count: this.scopeHitCount(),
        });
    }

    click(event: NodeClickEvent<NodeEntriesDataType>) {
        if (this.nodeHelperService.directActionOnSingleClick(event.element as Node)) {
            this.nodeHelperService.navigateToNode(event);
            return;
        }
        const previewConfig =
            this.params$.value?.primaryMode === 'suggestions'
                ? { groupId: 'preview_sidebar_edit', editorMode: 'nodes' as const }
                : undefined;
        this.editorialSidebarService.handleSelect(
            this.nodeEntriesRef(),
            event,
            Scope.EditorialPage,
            previewConfig,
        );
    }

    selectionChange(event: SelectionChange<NodeEntriesDataType>) {
        this.selection.set(event.source);
        if (!event.source.selected.length) {
            this.selectionOverlayOpen = false;
        }
        this.editorialSidebarService.handleSelection(event);
    }
    /**
     * sortable columns of the active scope (or the mds sort "editorial_scope") and their default, a sort
     * of the url wins. The relevance is not offered: the editorial lists have no search string
     */
    private getScopeSort(mds: MdsDefinition): ListSortConfig | null {
        const config = ScopeMdsService.getSortConfig(
            mds,
            ScopeMdsService.EDITORIAL_SORT,
            this.scopesService.activeScope(),
            { excluded: [ScopeMdsService.SORT_SCORE] },
        );
        if (!config) {
            return null;
        }
        const params = this.route.snapshot.queryParams;
        const fromUrl = config.columns.some((c) => c.name === params.sortBy);
        return {
            allowed: true,
            columns: config.columns,
            active: fromUrl ? params.sortBy : config.sortBy,
            direction: (fromUrl ? params.sortAscending === 'true' : config.sortAscending)
                ? 'asc'
                : 'desc',
        };
    }

    scopeSortChange(sort: ListSortConfig) {
        this.scopeSort.set(sort);
        this.pagination$.next({ ...this.pagination$.value, skipCount: 0 });
        this.sort$.next({ active: sort.active, direction: sort.direction });
    }

    fetchEvent(event: FetchEvent) {
        this.pagination$.next({
            skipCount: event.offset,
            maxItems: event.amount,
        });
    }

    updateMdsFilter(values: Values) {
        this.searchValues$.next(
            Object.fromEntries(
                Object.entries(values).filter(
                    ([_, value]) => !(Array.isArray(value) && value.length === 0),
                ),
            ),
        );
    }

    private updateCreateOptions(options: OptionItem[]) {
        options.map((o) => {
            o.elementType = [ElementType.NoneOrUnknown];
            return o;
        });
        this.mainNav.patchMainNavConfig({
            create: {
                allowed: true,
                allowBinary: false,
                globalDrop: false, // this.params$.value.primaryMode === ''
            },
            customCreateOptions: {
                useDefaultOptions: false,
                addOptions: options,
            },
        });
    }

    /**
     * "edit scope" (org admins of the active scope): general settings, members, metadata and the
     * content management (base query) of the scope; returns here when closed
     */
    editScope() {
        const scopeId = this.scopesService.activeScope()?.scopeId;
        if (scopeId) {
            void this.router.navigateByUrl(
                scopeEditorUrl(this.router, scopeId, null, this.router.url),
            );
        }
    }

    goToComponent(component: MainComponentType) {
        void this.router.navigate(['./'], {
            relativeTo: this.route,
            replaceUrl: !this.firstNavigation$.value,
            queryParams: {
                mainComponent: component,
            },
            queryParamsHandling: 'replace',
        });
    }

    private setNewData(event: GenericSearchResults) {
        this.clearSelection();
        this.dataSource.setData(event.nodes, event.pagination);
        this.injectVirtualNodes();
    }

    /**
     * Injects the pending virtual nodes (e.g. a just-created/updated assignment) into the list.
     * Called both after a search result and from the `nodeEntriesRef` effect, so it also fires
     * once the node-entries wrapper is (re-)created after returning from a main component — when
     * the wrapper was still undefined at the moment the search result arrived.
     *
     * The nodes are not consumed here: leaving the editor triggers the list search more than once
     * and every reload replaces the data source, so we re-inject on each `setNewData`. They live
     * for the session and are cleared on logout (see `EditorialPageService`). `addVirtualNodes`
     * dedups (updates in place once the real search returns the node), so this never duplicates.
     */
    private injectVirtualNodes() {
        const ref = this.nodeEntriesRef();
        if (!ref) {
            return;
        }
        const virtualNodes = this.editorialPageService.getVirtualNodes(
            this.params$.value.primaryMode,
            this.editorialPageService.getTabId(this.tabSelection$.value),
        );
        if (virtualNodes?.length) {
            ref.addVirtualNodes(virtualNodes);
        }
    }
    openItem(element: NodeClickEvent<NodeEntriesDataType>) {
        void this.nodeHelperService.navigateToNode(element);
    }

    /** the user selected all hits of the list (not only the loaded ones), see `searchTarget` */
    readonly allResultsSelected = computed(() => !!this.scopeEditorialService.searchTarget());

    /**
     * number shown in the selection bar: all hits or the loaded selection. A getter on purpose,
     * the selection model is mutated in place (a signal would not notice)
     */
    get selectionCount(): number {
        return this.scopeEditorialService.searchTarget()?.count ?? this.selectedNodes.length;
    }

    /** Selected elements as a node list, for the selection bar / overlay. */
    get selectedNodes(): Node[] {
        return (this.selection()?.selected ?? []) as Node[];
    }

    clearSelection() {
        this.nodeEntriesRef()?.getSelection()?.clear();
        this.selectionOverlayOpen = false;
        this.editorialSidebarService.sidebarOpened.set(false);
    }

    deselectNode(node: Node) {
        this.nodeEntriesRef()?.getSelection()?.deselect(node);
    }
}
