import {
    afterNextRender,
    AfterViewInit,
    ChangeDetectorRef,
    Component,
    ComponentRef,
    ContentChild,
    effect,
    ElementRef,
    EventEmitter,
    HostBinding,
    inject,
    Injector,
    Input,
    NgZone,
    OnChanges,
    OnDestroy,
    OnInit,
    Output,
    SimpleChange,
    TemplateRef,
    Type,
    untracked,
    ViewChild,
    ViewContainerRef,
    ChangeDetectionStrategy,
} from '@angular/core';
import { BehaviorSubject, interval, Subject } from 'rxjs';
import {
    debounceTime,
    distinctUntilChanged,
    filter,
    skip,
    switchMap,
    take,
    takeUntil,
} from 'rxjs/operators';
import { NodeEntriesTemplatesService } from './node-entries-templates.service';
import { NodeEntriesComponent } from './node-entries.component';
import {
    CtrlClickBehavior,
    FetchEvent,
    GridConfig,
    InteractionType,
    ListDragGropConfig,
    ListEventInterface,
    ListOptions,
    ListOptionsConfig,
    ListSortConfig,
    NodeClickEvent,
    NodeEntriesDisplayType,
    TableConfig,
    TreeConfig,
    TreeNodeContentContext,
} from './entries-model';
import { NodeDataSource } from './node-data-source';
import { Helper } from '../util/helper';
import { CustomSelectionModel, NodeEntriesService } from '../services/node-entries.service';
import { OptionItem, Scope, Target } from '../types/option-item';
import { NodeHelperService } from '../services/node-helper.service';
import { ListItem } from '../types/list-item';
import { TemporaryStorageService } from '../services/temporary-storage.service';
import {
    CollectionReference,
    GenericAuthority,
    Node,
    NodeService,
    User,
} from 'ngx-edu-sharing-api';
import { VirtualNode } from '../types/api-models';
import { UIService } from '../services/ui.service';
import { SelectionChange } from '@angular/cdk/collections';
import { ColumnType } from '../mds/mds-helper.service';
import { PaginationStrategy } from './node-entries-global.service';
import { NodeEntriesDataType } from './data-type';
import { OptionsHelperService } from '../services/abstract/options-helper.service';
import { OptionsHelperDataService } from '../services/options-helper-data.service';
import { TreeNodeService } from './node-entries-tree/tree-node.service';

@Component({
    selector: 'es-node-entries-wrapper',
    template: `@if (!customNodeListComponent) {
        <es-node-entries #nodeEntriesComponent></es-node-entries>
        }`,
    providers: [
        NodeEntriesService,
        OptionsHelperDataService,
        NodeEntriesTemplatesService,
        TreeNodeService,
    ],
    changeDetection: ChangeDetectionStrategy.Eager,
    standalone: false,
})
export class NodeEntriesWrapperComponent<T extends NodeEntriesDataType>
    implements AfterViewInit, OnInit, OnChanges, OnDestroy, ListEventInterface<T>
{
    private viewContainerRef = inject(ViewContainerRef);
    private temporaryStorageService = inject(TemporaryStorageService);
    private ngZone = inject(NgZone);
    private entriesService = inject<NodeEntriesService<T>>(NodeEntriesService);
    private nodeService = inject(NodeService);
    optionsHelper = inject(OptionsHelperDataService);
    private optionsHelperService = inject(OptionsHelperService);
    private nodeHelperService = inject(NodeHelperService);
    private uiService = inject(UIService);
    private templatesService = inject(NodeEntriesTemplatesService);
    private changeDetectorRef = inject(ChangeDetectorRef);
    private elementRef = inject(ElementRef);
    private injector = inject(Injector);
    public treeNodeService = inject(TreeNodeService);
    // @TODO
    // private mainNav = inject(MainNavService);

    /**
     * title (above) the table/grid
     */
    @ContentChild('title') titleRef: TemplateRef<any>;
    /**
     * data shown when data source is empty
     */
    @ContentChild('empty') emptyRef: TemplateRef<any>;
    /**
     * content at the bottom left, next to the paginator
     */
    @ContentChild('footer') footerRef: TemplateRef<unknown>;
    /**
     * custom area for actions only for NodeEntriesDisplayType.SmallGrid (per card at the bottom)
     */
    @ContentChild('actionArea') actionAreaRef: TemplateRef<any>;
    /**
     * custom area for an overlay "above" each card (i.e. to show disabled infos), only for NodeEntriesDisplayType.SmallGrid & odeEntriesDisplayType.Grid
     */
    @ContentChild('overlay') overlayRef: TemplateRef<any>;
    /**
     * custom card template for each card only for NodeEntriesDisplayType.Grid
     */
    @ContentChild('customCard') customCard: TemplateRef<any>;
    /**
     * content of each tree row in place of its title, only for NodeEntriesDisplayType.Tree;
     * static, so the tree has it before its rows are first rendered
     */
    @ContentChild('treeNodeContent', { static: true })
    treeNodeContentRef: TemplateRef<TreeNodeContentContext>;
    @ViewChild('nodeEntriesComponent') nodeEntriesComponentRef: NodeEntriesComponent<T>;
    @Input() dataSource: NodeDataSource<T>;
    @Input() scope: Scope;
    @Input() columns: ColumnType;
    @Input() configureColumns: boolean;
    @Input() checkbox = true;
    /**
     * Keyboard selection for lists without checkboxes in `InteractionType.Emitter`: on a focused
     * entry, Enter opens it (emits `dblClickItem`) and Space adds it to or removes it from the
     * selection, like a click with the control key. Without it, Enter acts like a single click.
     */
    @Input() keyboardSelection = false;
    private readonly checkboxChanged = new Subject<boolean>();
    /**
     * emits when the user re-configures the columns
     * should be used in order to save the new configuration
     */
    @Output() columnsChange = new EventEmitter<ListItem[]>();
    @Input() globalOptions: OptionItem[];
    @Input() globalOptionsPosition: 'before' | 'after' = 'before';
    @Input() displayType = NodeEntriesDisplayType.Grid;
    /**
     * custom pagination strategy
     * when unset, the global defined strategy for the current scope will be used
     */
    @Input() paginationStrategy: PaginationStrategy | null = null;
    @Output() displayTypeChange = new EventEmitter<NodeEntriesDisplayType>();
    @Output() selectionChange = new EventEmitter<SelectionChange<T>>();
    /**
     * offer to select all results (not only the loaded ones) once all loaded entries are selected.
     * Only for paginated lists, results are reported via `allResultsSelectedChange`
     */
    @Input() allowSelectAllResults = false;
    /** the user selected all results (true) or went back to the plain selection (false) */
    @Output() allResultsSelectedChange = new EventEmitter<boolean>();
    @Input() elementInteractionType = InteractionType.DefaultActionLink;
    /**
     * Translation key (with `element` = title) naming the click action of non-folder, non-collection
     * entries, e.g. `OPEN_PREVIEW_FOR`; unset names entries by title only.
     */
    @Input() primaryActionLabel: string | null = null;
    @Input() sort: ListSortConfig;
    @Input() dragDrop: ListDragGropConfig<T>;
    @Input() gridConfig: GridConfig;
    @Input() tableConfig: TableConfig;
    @Input() treeConfig: TreeConfig;
    /**
     * this can be set instead of calling initOptionsGenerator()
     */
    @Input() initConfig: ListOptionsConfig;
    /**
     * Whether this node-entries instance represents the page's main content.
     *
     * Only set to true for one instance per page.
     *
     * If true, this instance will
     * - handle page-wide keyboard shortcuts
     * - take control of the `page` and `pageSize` query parameters for pagination
     */
    @Input() primaryInstance: boolean;
    /**
     * UI hints for whether a single click will cause a dynamic action.
     *
     * This does not configure the actual behavior but only UI hints to the user. Hints include
     * hover effects and a changed cursor.
     *
     * - When choosing 'static', the `clickItem` event should trigger some stationary action like
     *   selecting the element or displaying information in a complementary page area. The
     *   `dblClickItem` event can be used for a more disruptive action.
     * - When choosing 'dynamic', the `clickItem` event should trigger a major action like
     *   navigating to a new page or closing a dialog. (will show a pointer cursor)
     */
    // TODO: Consider controlling the ui hints and the actual behavior with a single option.
    @Input() singleClickHint: 'dynamic' | 'static' = 'dynamic';
    /**
     * behaviour when ctrl is pressed wy clicking
     */
    @Input() ctrlClickBehavior: CtrlClickBehavior = 'multiselect';
    /**
     * Do not load more data on scroll.
     */
    @Input() disableInfiniteScroll = false;
    /**
     * Whether infinite scroll listens on the global scroll container (window/app container)
     * or on the list element itself. Set to false when the list scrolls internally.
     * (assuming there is any overflow container around)
     */
    @Input() infiniteScrollWindow = true;
    /**
     *  show the icon column (table view only)
     */
    @Input() showIconColumn = true;
    /**
     *  show the actions (options) column (table view only)
     */
    @Input() showActions = true;

    @Output() fetchData = new EventEmitter<FetchEvent>();
    @Output() clickItem = new EventEmitter<NodeClickEvent<T>>();
    @Output() dblClickItem = new EventEmitter<NodeClickEvent<T>>();
    @Output() sortChange = new EventEmitter<ListSortConfig>();
    @Output() virtualNodesAdded;
    @Output() displayTypeChanged;

    customNodeListComponent: Type<NodeEntriesComponent<T>>;
    private componentRef: ComponentRef<NodeEntriesComponent<T>>;
    @HostBinding('attr.data-last-loading-completed') lastLoadingCompleted: number = -1;
    private options: ListOptions;
    private dataSourceDestroy$ = new Subject<void>();
    private destroyed = new Subject<void>();

    constructor() {
        // regulary re-bind template since it might have updated without ngChanges trigger
        /*
        ngZone.runOutsideAngular(() =>
            setInterval(() => this.componentRef.instance.emptyRef = this.emptyRef)
        );
        */
        this.virtualNodesAdded = this.optionsHelper.virtualNodesAdded;
        this.displayTypeChanged = this.optionsHelper.displayTypeChanged;
        effect(() => {
            const allSelected = this.entriesService.allResultsSelected();
            this.allResultsSelectedChange.emit(allSelected);
            const data = untracked(() => this.optionsHelper.getData());
            if (data && !!data.allResultsSelected !== allSelected) {
                data.allResultsSelected = allSelected;
                void this.optionsHelper.refreshComponents();
            }
        });
        this.entriesService.selection.changed.subscribe((event) => {
            // the selection only holds the loaded entries, so any change ends "all results"
            this.entriesService.resetAllResultsSelected();
            this.selectionChange.emit(event);
            if (this.optionsHelper.getData()) {
                this.optionsHelper.getData().selectedObjects =
                    this.entriesService.selection.selected;
                this.optionsHelper.getData().activeObjects = this.entriesService.selection.selected;
            } else {
                console.warn('optionsHelper is not initalized correctly; data is empty');
            }
            void this.optionsHelper.refreshComponents();
        });
        // clipboard dependent options (e.g. paste) must follow cut/copy/paste immediately
        effect(() => {
            this.temporaryStorageService.clipboard();
            untracked(() => {
                if (this.optionsHelper.getData()) {
                    void this.optionsHelper.refreshComponents();
                }
            });
        });
    }

    ngOnInit(): void {
        if (this.primaryInstance) {
            this.optionsHelper.registerGlobalKeyboardShortcuts();
        }
        this.entriesService.columnsSubject
            .pipe(
                takeUntil(this.destroyed),
                filter((c) => c?.fromUser),
            )
            .subscribe((c) => this.columnsChange.emit(c.columns));
    }

    async ngOnChanges(changes: { [key: string]: SimpleChange } = {}) {
        if (!this.componentRef) {
            this.init();
        }
        this.entriesService.list = this;
        this.entriesService.dataSource = this.dataSource;
        if (
            changes.dataSource &&
            changes.dataSource.currentValue !== changes.dataSource.previousValue
        ) {
            this.dataSourceDestroy$.next();
            this.entriesService.dataSource
                .connect()
                .pipe(distinctUntilChanged(), takeUntil(this.dataSourceDestroy$))
                .subscribe((o) => {
                    this.entriesService.resetAllResultsSelected();
                    if (this.optionsHelper.getData()) {
                        this.optionsHelper.getData().allObjects = o;
                        void this.optionsHelper.refreshComponents();
                    }
                });
            this.entriesService.dataSource.isLoadingSubject
                .pipe(
                    distinctUntilChanged(),
                    skip(1),
                    filter((l) => l === false),
                    debounceTime(10),
                    takeUntil(this.dataSourceDestroy$),
                )
                .subscribe(() => (this.lastLoadingCompleted = Date.now()));
        }
        this.entriesService.scope = this.scope;
        if (changes.columns || changes.displayType) {
            this.entriesService.columnsSubject.next({
                columns:
                    this.columns?.[
                        this.displayType === NodeEntriesDisplayType.Table ? 'Table' : 'Default'
                    ] || this.columns?.Default,
                fromUser: false,
            });
        }
        this.entriesService.configureColumns = this.configureColumns;
        this.entriesService.checkbox = this.checkbox;
        this.entriesService.keyboardSelection = this.keyboardSelection;
        if (changes.checkbox && !changes.checkbox.firstChange) {
            this.checkboxChanged.next(this.checkbox);
        }
        this.entriesService.allowSelectAllResults.set(this.allowSelectAllResults);
        this.entriesService.displayType = this.displayType;
        if (changes.paginationStrategy) {
            this.entriesService.paginationStrategy = this.paginationStrategy;
            setTimeout(() => {
                this.nodeEntriesComponentRef?.refreshPaginator();
            });
        }
        this.entriesService.elementInteractionType = this.elementInteractionType;
        this.entriesService.primaryActionLabel = this.primaryActionLabel;
        this.entriesService.gridConfig = this.gridConfig;
        if (this.tableConfig) {
            this.entriesService.tableConfig = this.tableConfig;
        }
        if (this.treeConfig) {
            this.entriesService.treeConfig = this.treeConfig;
            if (this.treeConfig.selectionMode !== undefined) {
                this.treeNodeService.setSelectionMode(this.treeConfig.selectionMode);
            }
            if (this.treeConfig.isValidSourceCallback !== undefined) {
                this.treeNodeService.setCustomIsValidSourceCallback(
                    this.treeConfig.isValidSourceCallback,
                );
            }
            if (this.treeConfig.showFiles !== undefined) {
                this.treeNodeService.updateShowFiles(this.treeConfig.showFiles);
            }
            if (this.treeConfig.includeResolveInheritedAccess !== undefined) {
                this.treeNodeService.updateIncludeResolveInheritedAccess(
                    this.treeConfig.includeResolveInheritedAccess,
                );
            }
            if (this.treeConfig.initialSelectionAttribute !== undefined) {
                this.treeNodeService.updateInitialSelectionAttribute(
                    this.treeConfig.initialSelectionAttribute,
                );
            }
        }
        this.entriesService.options = this.options;
        if (this.globalOptions) {
            const globalOptions$ = new BehaviorSubject(
                await this.optionsHelper.filterOptions(
                    this.globalOptions.map((g) => {
                        g.elementType = [];
                        return g;
                    }),
                    Target.ListGlobalOption,
                ),
            );
            await this.uiService.updateOptionEnabledState(globalOptions$);
            this.globalOptions = globalOptions$.value;
        }
        this.entriesService.globalOptions = this.globalOptions;
        this.entriesService.globalOptionsPosition = this.globalOptionsPosition;
        this.entriesService.sort = this.sort;
        this.entriesService.sortChange = this.sortChange;
        this.entriesService.dragDrop = this.dragDrop;
        this.entriesService.clickItem = this.clickItem;
        this.entriesService.dblClickItem = this.dblClickItem;
        this.entriesService.fetchData = this.fetchData;
        this.entriesService.primaryInstance = this.primaryInstance;
        this.entriesService.singleClickHint = this.singleClickHint;
        this.entriesService.ctrlClickBehavior = this.ctrlClickBehavior;
        this.entriesService.disableInfiniteScroll = this.disableInfiniteScroll;
        this.entriesService.infiniteScrollWindow = this.infiniteScrollWindow;
        if (changes.showIconColumn) {
            this.entriesService.showIconColumn.next(this.showIconColumn);
        }
        if (changes.showActions) {
            this.entriesService.showActions.next(this.showActions);
        }

        if (changes['initConfig'] && this.initConfig) {
            void this.initOptionsGenerator(this.initConfig);
        }
        if (this.componentRef) {
            this.componentRef.instance.changeDetectorRef?.detectChanges();
        }
        // This might need wrapping with `setTimeout`.
        this.updateTemplates();
    }

    ngOnDestroy(): void {
        this.dataSourceDestroy$.next();
        this.dataSourceDestroy$.complete();
        this.destroyed.next();
        this.destroyed.complete();
    }

    /**
     * Replaces this wrapper with the configured custom-node-list component.
     */
    private init(): void {
        this.customNodeListComponent = this.temporaryStorageService.get(
            TemporaryStorageService.CUSTOM_NODE_ENTRIES_COMPONENT,
            null,
        );
        if (this.customNodeListComponent == null) {
            return;
        }
        this.componentRef = this.uiService.injectAngularComponent(
            this.viewContainerRef,
            this.customNodeListComponent,
            this.elementRef.nativeElement,
            // Input bindings are initialized in `ngOnChanges`.
            this.getOutputBindings(),
        );
    }
    /**
     * Creates a simple map of the output bindings defined in this component.
     */
    private getOutputBindings(): { [key: string]: EventEmitter<any> } {
        const outputBindings: { [key: string]: any } = {};
        for (const key of Object.keys(this)) {
            const value = (this as any)[key];
            if (value instanceof EventEmitter) {
                outputBindings[key] = value;
            }
        }
        return outputBindings;
    }

    getDisplayType(): NodeEntriesDisplayType {
        return this.displayType;
    }

    hasCheckboxes() {
        return this.checkbox;
    }

    onCheckboxChange() {
        return this.checkboxChanged.asObservable();
    }

    onDisplayTypeChange() {
        return this.displayTypeChange.asObservable();
    }

    setDisplayType(displayType: NodeEntriesDisplayType): void {
        this.displayType = displayType;
        this.entriesService.displayType = displayType;
        void this.ngOnChanges();
        this.displayTypeChange.emit(displayType);
    }

    /**
     * Scrolls the first selected entry into view once the entries have been (re-)rendered.
     */
    scrollSelectionIntoView(): void {
        if (!this.entriesService.selection?.selected?.length) {
            return;
        }
        afterNextRender(
            () => {
                const entry = (
                    this.elementRef.nativeElement as HTMLElement
                ).querySelector<HTMLElement>('.mat-row-selected, .grid-card.selected');
                if (entry) {
                    void this.uiService.scrollSmoothElementToChild(entry);
                }
            },
            { injector: this.injector },
        );
    }

    updateNodes(nodes: void | T[]) {
        if (!nodes) {
            return;
        }
        this.dataSource.getData().forEach((d) => {
            let hits = (nodes as T[]).filter((n) =>
                (n as Node)?.ref
                    ? (n as Node)?.ref.id === (d as Node)?.ref.id
                    : (n as GenericAuthority)?.authorityName ===
                      (d as GenericAuthority)?.authorityName,
            );
            if (hits.length === 0) {
                // handle if the original has changed (for collection refs)
                hits = (nodes as T[]).filter(
                    (n) =>
                        (n as Node)?.ref &&
                        (n as Node)?.ref?.id === (d as unknown as CollectionReference)?.originalId,
                );
            }
            if (hits.length === 1) {
                this.nodeHelperService.copyDataToNode(d as Node, hits[0] as Node);
            }
        });
        // trigger rebuild
        if (this.dataSource instanceof NodeDataSource) {
            (this.dataSource as NodeDataSource<T>).refresh();
        }
        // `refresh()` replaces every element by a copy; the selection moves onto the copies in a
        // single change, without passing through an empty selection
        const oldSelection = this.entriesService.selection.selected;
        this.entriesService.selection.setSelection(
            ...oldSelection.map(
                (o) => this.dataSource.getData().filter((d) => Helper.objectEquals(o, d))?.[0],
            ),
        );
        this.changeDetectorRef.detectChanges();
    }

    showReorderColumnsDialog(): void {}

    addVirtualNodes(virtual: T[], options?: { select: boolean }): void {
        virtual = virtual.map((o) => {
            (o as VirtualNode).virtual = true;
            return o;
        });
        virtual.forEach((v: T) => {
            const contains = !!this.findInDataSource(v);
            if (contains) {
                if ((v as VirtualNode).override !== false) {
                    this.updateNodes([v]);
                }
            } else {
                this.dataSource.appendData([v], 'before');
            }
            if ((v as VirtualNode).observe) {
                interval(2000)
                    .pipe(
                        take(10),
                        takeUntil(this.destroyed),
                        switchMap(() =>
                            this.nodeService.getNode((v as VirtualNode).ref.id, {
                                repository: (v as VirtualNode).ref.repo,
                            }),
                        ),
                    )
                    .subscribe((node) => {
                        (node as VirtualNode).virtual = true;
                        this.updateNodes([node as T]);
                    });
            }
        });
        if (options?.select !== false) {
            // Select the instances the data source actually holds: for a node that was already
            // in the list, `updateNodes` copies the data into the existing object, so the object
            // passed in never enters the list. Selecting it would leave the selection model with
            // an element the list does not contain (`SelectionModel` compares by identity), i.e.
            // the row would render unselected (no checkbox) despite the virtual highlight.
            this.entriesService.selection.clear();
            this.entriesService.selection.select(
                ...virtual.map((v) => this.findInDataSource(v) ?? v),
            );
        }
        this.virtualNodesAdded.emit(virtual as Node[]);
        this.changeDetectorRef.detectChanges();
    }

    /** the element of the data source representing `element`, matched by node id / authority name */
    private findInDataSource(element: T): T | undefined {
        return this.dataSource
            .getData()
            .find((d) =>
                (d as Node).ref
                    ? (d as Node).ref?.id === (element as Node).ref?.id
                    : (d as User).authorityName === (element as User).authorityName,
            );
    }

    setOptions(options: ListOptions): void {
        this.options = options;
        void this.ngOnChanges();
    }

    selectAll() {
        this.entriesService.selection.select(...this.entriesService.dataSource.getData());
    }
    getSelection(): CustomSelectionModel<T> {
        return this.entriesService.selection;
    }

    async initOptionsGenerator(config: ListOptionsConfig) {
        await this.optionsHelper.initComponents(config.actionbar, this);
        this.optionsHelper.setData({
            scope: config.scope ?? this.entriesService.scope,
            activeObjects: this.entriesService.selection.selected,
            selectedObjects: this.entriesService.selection.selected,
            allObjects: this.dataSource.getData(),
            parent: config.parent,
            customOptions: config.customOptions,
        });
        void this.optionsHelper.refreshComponents();
    }

    ngAfterViewInit(): void {
        // Prevent changed-after-checked error
        void Promise.resolve().then(() => this.updateTemplates());
    }

    private updateTemplates(): void {
        this.templatesService.title = this.titleRef;
        this.templatesService.empty = this.emptyRef;
        this.templatesService.footer = this.footerRef;
        this.templatesService.actionArea = this.actionAreaRef;
        this.templatesService.overlay = this.overlayRef;
        this.templatesService.customCard = this.customCard;
        this.templatesService.treeNodeContent = this.treeNodeContentRef;
    }

    /**
     * reset the pagination to the first page
     * hint: this will do nothing in case the paginationStrategy !== Pagination
     */
    resetPagination() {
        this.nodeEntriesComponentRef?.paginator?.firstPage();
    }

    /**
     * inform the paginator about the current config set
     * @param config
     */
    setPaginator(config: { skipCount: number; maxItems: number }) {
        if (this.nodeEntriesComponentRef?.paginator) {
            this.nodeEntriesComponentRef.paginator.pageIndex = config.skipCount / config.maxItems;
            this.nodeEntriesComponentRef.paginator.pageSize = config.maxItems;
        }
    }
    deleteNodes(objects: T[]): void {
        this.dataSource.removeData(objects);
        this.getSelection().clear();
    }
}
