import { SelectionModel } from '@angular/cdk/collections';
import {
    ChangeDetectorRef,
    Component,
    computed,
    effect,
    inject,
    input,
    linkedSignal,
    model,
    OnInit,
    Signal,
    signal,
    ViewChild,
    WritableSignal,
    ChangeDetectionStrategy,
} from '@angular/core';
import { MatButtonToggleChange } from '@angular/material/button-toggle';
import { MatTabChangeEvent } from '@angular/material/tabs';
import { Router } from '@angular/router';
import { TranslateService } from '@ngx-translate/core';
import {
    AboutService,
    ApiErrorResponse,
    AuthenticationService,
    CollectionService as ApiCollectionService,
    ConfigService,
    Connector,
    Copy,
    CreateSuggestionRequestDto,
    DEFAULT,
    HOME_REPOSITORY,
    MdsDefinition,
    MdsQueryCriteria,
    MdsService,
    NetworkService,
    Node,
    NodeService,
    PROPERTY_FILTER_ALL,
    Repository,
    ROOT,
    SearchRequestParams,
    SearchResults,
    SearchService,
    SuggestionsV1Service,
    Tool,
} from 'ngx-edu-sharing-api';
import {
    CanDrop,
    ColumnType,
    CustomOptions,
    DragData,
    DropSource,
    FetchEvent,
    InteractionType,
    ListItem,
    LocalEventsService,
    MdsExtendedValueData,
    MdsExtendedValues,
    MdsHelperService,
    NodeClickEvent,
    NodeDataSource,
    NodeEntriesDataType,
    NodeEntriesDisplayType,
    NodeEntriesWrapperComponent,
    NodesRightMode,
    OptionItem,
    Scope,
    TemporaryStorageService,
    TreeConfig,
    UIConstants,
} from 'ngx-edu-sharing-ui';
import { toObservable, toSignal } from '@angular/core/rxjs-interop';
import {
    combineLatest,
    concatMap,
    distinctUntilChanged,
    filter,
    firstValueFrom,
    from,
    map,
    Observable,
    of,
    shareReplay,
    switchMap,
} from 'rxjs';
import { v4 as uuidv4 } from 'uuid';
import {
    CollectionReference,
    CollectionSubcollections,
} from '../../../core-module/rest/data-object';
import { RestConstants } from '../../../core-module/rest/rest-constants';
import { RestHelper } from '../../../core-module/rest/rest-helper';
import { RestCollectionService } from '../../../core-module/rest/services/rest-collection.service';
import { RestConnectorService } from '../../../core-module/rest/services/rest-connector.service';
import { RestNodeService } from '../../../core-module/rest/services/rest-node.service';
import { ConnectorOptionsService } from '../../../services/connector-options.service';
import {
    LtiToolDialogResult,
    LtiToolOptionsService,
} from '../../../services/lti-tool-options.service';
import { OptionsHelperService } from '../../../services/options-helper.service';
import { UIService } from '../../../core-module/rest/services/ui.service';
import { DialogsService } from '../../../features/dialogs/dialogs.service';
import { OK_OR_CANCEL } from '../../../features/dialogs/dialog-modules/generic-dialog/generic-dialog-data';
import {
    AddWithConnectorDialogData,
    AddWithConnectorDialogResult,
} from '../../../features/dialogs/dialog-modules/add-with-connector-dialog/add-with-connector-dialog-data';
import { AddMaterialDialogResult } from '../../../features/dialogs/dialog-modules/add-material-dialog/add-material-dialog-data';
import {
    AddMaterialDialogComponent,
    AddMaterialDialogModule,
} from '../../../features/dialogs/dialog-modules/add-material-dialog/add-material-dialog.module';
import {
    OptionState,
    SidebarContext,
} from '../../../features/editorial-sidebar/editorial-sidebar.component';
import { EditorialSidebarService } from '../../../features/editorial-sidebar/editorial-sidebar.service';
import { MdsModule } from '../../../features/mds/mds.module';
import { MetadataTemplateManagementComponent } from '../../../features/metadata-template-management/metadata-template-management.component';
import { BridgeService } from '../../../services/bridge.service';
import { NodeHelperService } from '../../../services/node-helper.service';
import { Toast, ToastType } from '../../../services/toast';
import { UploadDialogService } from '../../../services/upload-dialog.service';
import { DroppedFolder } from '../../../shared/directives/file-drop';
import { ShareDialogModule } from '../../../features/dialogs/dialog-modules/share-dialog/share-dialog.module';
import type { ExtendedAce } from '../../../features/dialogs/dialog-modules/share-dialog/share-dialog.component';
import { getInheritedPermissions } from '../../../features/dialogs/dialog-modules/share-dialog/inherit/inherited-permissions';
import { SharedModule } from '../../../shared/shared.module';
import { MessageType } from '../../../util/message-type';
import { filterMetadataSets, filterRepositories } from '../../../util/repository-filter';
import { MdsEditorInstanceService } from '../../../features/mds/mds-editor/mds-editor-instance.service';
import { Values } from '../../../features/mds/types/types';

export enum TabType {
    SEARCH = 'search',
    METHODOLOGY = 'methodology',
    COLLECTIONS = 'collections',
    WORKSPACE = 'workspace',
    UPLOAD = 'upload',
}

enum StepType {
    SELECT = 'select',
    CONFIGURE = 'configure',
    /** selected / uploaded folders are about to be converted into collections */
    CONFIGURE_FOLDERS = 'configureFolders',
}

enum InvalidSelectionReason {
    INVALID_COMBINATION = 'invalidCombination',
    INVALID_SELECTION = 'invalidSelection',
    MISSING_PRIVILEGES = 'missingPrivileges',
    AT_LEAST_ROOT_OR_CHILDREN_SELECTED = 'atLeastRootOrChildrenSelected',
}

export type NodesSelectorConfig = {
    state?: TabType;
    /**
     * fast skips metadata & question for duplicate behaviour
     */
    upload?: 'fast' | 'default';
    /**
     * files and folders to preselect in the upload tab (e.g. dropped onto the page). The user picks
     * the storage location and confirms the upload.
     */
    preselection?: DroppedFolder;
    /**
     * selected nodes that should be sorted into
     * If null or an empty selection, we assume that this component is used to select the nodes that SHALL be sorted into
     */
    selection?: SelectionModel<NodeEntriesDataType>;
    /**
     * the callback to check if the given selection is valid as a target
     */
    applyCallback?: (selected: Node[]) => boolean;
    /**
     * custom label for the APPLY button
     */
    applyLabel?: string;
    /**
     * whether to show the "Create" button in the upload tab (default: true)
     */
    allowCreate?: boolean;
    /**
     * restrict the connector "Create" options to these connector ids (whitelist).
     * If unset or empty, all available connectors are offered.
     */
    allowedConnectorIds?: string[];
    /**
     * custom options to merge into the "Create" dropdown, same semantics as the main nav's
     * `customCreateOptions`. Note that `useDefaultOptions: false` drops the connector and LTI tool
     * options.
     */
    customCreateOptions?: CustomOptions;
    /**
     * automatically close the sidebar after nodes are emitted
     */
    autoClose?: boolean;
    /**
     * called whenever nodes are produced (upload, copy, or connector create).
     * Use this instead of subscribing to EditorialSidebarService.applyNodeEmitted globally to only listen to your current trigger session
     */
    onNodesChoosen?: (result: { nodes: Node[]; connectorId?: string; window?: Window }) => void;
    /**
     * allow folders to be selected as sources, in addition to files.
     */
    allowFolderSelection?: boolean;
    /**
     * whether the search tab offers the list/cards display type switch (default: true)
     */
    allowSearchViewSwitch?: boolean;
    /**
     * tabs to hide from the otherwise supported set. Merged with the `tabBlacklist` input, so a
     * caller that only has the option config at hand (e.g. via the editorial sidebar) can restrict
     * the offered tabs as well.
     */
    tabBlacklist?: TabType[];
    /**
     * allow collections to be selected as sources, in addition to files.
     */
    allowCollectionSelection?: boolean;
    /**
     * whether the search tab offers the remote repositories of this instance in a dropdown
     * (default: true). Set to `false` for consumers that can only work with home repository nodes.
     */
    allowRemoteRepositories?: boolean;
};

/** everything the search tab derives from the mds of the active repository */
type SearchMdsContext = {
    repositoryId: string;
    metadataSet: string;
    /**
     * the values the search widgets start with, i.e. their `defaultvalue`s. The search page sends
     * them with every request (they are part of the filter bar's mds values), so the search tab
     * has to do the same to produce the same results.
     */
    defaultCriteria: MdsQueryCriteria[];
    columns: ColumnType;
};

@Component({
    selector: 'es-nodes-selector',
    templateUrl: 'nodes-selector.component.html',
    styleUrls: ['nodes-selector.component.scss'],
    imports: [
        SharedModule,
        AddMaterialDialogModule,
        MdsModule,
        MetadataTemplateManagementComponent,
        ShareDialogModule,
    ],
    // headless mds instance used to evaluate the search widgets' default values
    changeDetection: ChangeDetectionStrategy.Eager,
    providers: [MdsEditorInstanceService],
})
export class NodesSelectorComponent implements OnInit {
    private apiCollectionService = inject(ApiCollectionService);
    private bridge = inject(BridgeService);
    private networkService = inject(NetworkService);
    private changeDetectorRef = inject(ChangeDetectorRef);
    private collectionService = inject(RestCollectionService);
    private localEventsService = inject(LocalEventsService);
    private mdsHelperService = inject(MdsHelperService);
    nodeHelperService = inject(NodeHelperService);
    editorialSidebarService = inject(EditorialSidebarService);
    private nodeService = inject(NodeService);
    private restNodeService = inject(RestNodeService);
    private suggestionsV1Service = inject(SuggestionsV1Service);
    private uiService = inject(UIService);
    private uploadDialogService = inject(UploadDialogService);
    private authenticationService = inject(AuthenticationService);
    private aboutService = inject(AboutService);
    private connectorOptionsService = inject(ConnectorOptionsService);
    private ltiToolOptionsService = inject(LtiToolOptionsService);
    private dialogs = inject(DialogsService);
    private searchService = inject(SearchService);
    private mdsEditorInstance = inject(MdsEditorInstanceService);
    private configService = inject(ConfigService);
    private mdsService = inject(MdsService);
    private toast = inject(Toast);
    private translate = inject(TranslateService);
    private router = inject(Router);
    private temporaryStorage = inject(TemporaryStorageService);

    protected readonly i18nPrefix: string = 'EDITORIAL.OPTIONS.NODES_SELECTOR.';
    protected readonly idPrefix: string = 'nodes-selector-tab';

    @ViewChild(AddMaterialDialogComponent) addMaterialDialogComponent: AddMaterialDialogComponent;
    @ViewChild(MetadataTemplateManagementComponent)
    metadataTemplateManagement: MetadataTemplateManagementComponent;

    option = input<OptionState<NodesSelectorConfig>>();
    parent = input<Node>();
    primaryMode = input<SidebarContext>();
    /**
     * tabs to hide from the otherwise supported set (e.g. to offer only a subset of views)
     */
    tabBlacklist = input<TabType[]>([]);
    /** config of the collections tree */
    collectionsTreeConfig = input<TreeConfig>({ label: 'COLLECTIONS.TITLE', showFiles: true });
    /** the blacklist of the input combined with the one of the option config */
    private effectiveTabBlacklist = computed<TabType[]>(() => [
        ...(this.tabBlacklist() ?? []),
        ...(this.option()?.optionConfig?.tabBlacklist ?? []),
    ]);
    chooseParent = computed(
        () => !this.parent() || this.nodeHelperService.isNodeCollection(this.parent()),
    );
    /**
     * the target parent is a collection, i.e. newly created nodes (which always land in the inbox)
     * have to be referenced into it explicitly
     */
    private parentIsCollection = computed(
        () => !!this.parent() && this.nodeHelperService.isNodeCollection(this.parent()),
    );

    selectedTab: WritableSignal<TabType> = signal(null);
    selectedTabId = computed(() => this.supportedTabs().indexOf(this.selectedTab()));
    selectedNodeChildren: WritableSignal<Partial<Node>[]> = signal([]);
    selectedNodes: WritableSignal<Partial<Node>[]> = signal([]);
    currentExtendedValues: WritableSignal<MdsExtendedValues> = signal(null);
    private atLeastOneEnabledExtendedValue: Signal<boolean> = computed((): boolean => {
        const values: MdsExtendedValues = this.currentExtendedValues();
        if (!values) {
            return false;
        }
        return Object.values(values).some((value) => {
            if (value === null || Array.isArray(value)) {
                return false;
            }
            return Object.values(value).some((data: MdsExtendedValueData) => data.enabled);
        });
    });
    /** the toolpermission a tab requires, if any */
    private static readonly TAB_TOOLPERMISSIONS: { [tab: string]: string } = {
        [TabType.METHODOLOGY]: RestConstants.TOOLPERMISSION_METADATA_METHODOLOGY,
        [TabType.WORKSPACE]: RestConstants.TOOLPERMISSION_WORKSPACE,
    };
    /**
     * the tabs the user has the required toolpermission for. Part of `supportedTabs` (instead of a
     * template condition), so the rendered tabs and `selectedTabId` can not disagree.
     */
    private allowedByToolPermission: Signal<{ [tab: string]: boolean }> = toSignal(
        combineLatest(
            Object.entries(NodesSelectorComponent.TAB_TOOLPERMISSIONS).map(
                ([tab, toolPermission]) =>
                    from(this.authenticationService.hasToolpermission(toolPermission)).pipe(
                        map((allowed) => [tab, allowed] as [string, boolean]),
                    ),
            ),
        ).pipe(map((entries) => Object.fromEntries(entries))),
        { initialValue: {} as { [tab: string]: boolean } },
    );
    supportedTabs: Signal<TabType[]> = computed(() => {
        const blacklist = this.effectiveTabBlacklist();
        const allowedByToolPermission = this.allowedByToolPermission();
        let tabs: TabType[];
        if (this.selectionMode() === 'source') {
            if (!this.parent() || this.nodeHelperService.isNodeCollection(this.parent())) {
                tabs = [TabType.SEARCH, TabType.COLLECTIONS, TabType.WORKSPACE, TabType.UPLOAD];
            } else {
                tabs = [TabType.WORKSPACE, TabType.UPLOAD];
            }
        } else if (this.allSelectedNodesFromHomeRepo()) {
            tabs = [TabType.METHODOLOGY, TabType.COLLECTIONS, TabType.WORKSPACE];
        } else {
            tabs = [TabType.COLLECTIONS];
        }
        return tabs.filter((tab) => {
            const toolPermission = NodesSelectorComponent.TAB_TOOLPERMISSIONS[tab];
            return !blacklist.includes(tab) && (!toolPermission || allowedByToolPermission[tab]);
        });
    });
    highestSelectedNode: Signal<Partial<Node> | null> = computed((): Partial<Node> | null => {
        const selectedNodes: Partial<Node>[] = this.selectedNodes();
        // early return for empty or single selection
        if (selectedNodes.length === 0) {
            return null;
        }
        if (selectedNodes.length === 1) {
            return selectedNodes[0];
        }
        const selectedNodeIds = selectedNodes.map((n) => n.ref.id);
        return (
            selectedNodes.find((n) => !selectedNodeIds.includes(n.parent.id)) ?? selectedNodes[0]
        );
    });
    isCollectionsTab: Signal<boolean> = computed(() => this.selectedTab() === TabType.COLLECTIONS);
    isMethodologyTab: Signal<boolean> = computed(() => this.selectedTab() === TabType.METHODOLOGY);
    isSearchTab: Signal<boolean> = computed(() => this.selectedTab() === TabType.SEARCH);
    methodologyTabWithValue: Signal<boolean> = computed(
        () => this.isMethodologyTab() && this.atLeastOneEnabledExtendedValue(),
    );
    private currentStep: WritableSignal<StepType> = signal(StepType.SELECT);
    isSelectStep: Signal<boolean> = computed((): boolean => this.currentStep() === StepType.SELECT);
    /**
     * nodes (folders, optionally with files) waiting for the configuration of their conversion
     * into collections. `created`: the nodes were just uploaded (not selected in the workspace)
     */
    folderConversion = signal<{ nodes: Node[]; created: boolean } | null>(null);
    /** whether the created collections inherit the permissions of the collection parent */
    folderConversionInherit = signal(true);
    /** the collections root is not a real node, so there is nothing to inherit */
    folderConversionInheritAvailable = computed(
        () => !!this.parent() && this.parent().ref.id !== ROOT,
    );
    folderConversionInheritedPermissions = signal<ExtendedAce[]>([]);
    folderConversionInheritAccessDenied = signal(false);
    onlyOneSelected: Signal<boolean> = computed(() => this.selectedNodes().length === 1);
    onlyFilesSelected: Signal<boolean> = computed((): boolean =>
        this.selectedNodes().every((node) => node.type === RestConstants.CCM_TYPE_IO),
    );
    /**
     * folders (and optionally files) are selected for a collection target: the folders are
     * converted into child collections, the files are referenced (no configuration step)
     */
    foldersToConvertSelected: Signal<boolean> = computed(
        (): boolean =>
            this.parentIsCollection() &&
            this.selectedNodes().some((node) => this.isFolder(node)) &&
            this.selectedNodes().every(
                (node) => node.type === RestConstants.CCM_TYPE_IO || this.isFolder(node),
            ),
    );
    // opt-out for consumers that only need the list view in the search tab
    allowSearchViewSwitch: Signal<boolean> = computed(
        () => this.option()?.optionConfig?.allowSearchViewSwitch !== false,
    );
    // whether folders may be picked as a source (workspace tab)
    allowFolderSelection: Signal<boolean> = computed(
        () => !!this.option()?.optionConfig?.allowFolderSelection,
    );
    // whether an existing collection may be picked as a source (copy target permitting, see copyNodes)
    allowCollectionSelection: Signal<boolean> = computed(
        () => !!this.option()?.optionConfig?.allowCollectionSelection,
    );
    invalidSelectionReason: Signal<InvalidSelectionReason | null> = computed(
        (): InvalidSelectionReason | null => {
            if (this.selectionMode() === 'source') {
                if (
                    this.option().optionConfig?.applyCallback &&
                    !this.option().optionConfig?.applyCallback(this.selectedNodes() as Node[])
                ) {
                    return InvalidSelectionReason.INVALID_SELECTION;
                }
                // fallback for configuration tab
                if (!this.isSelectStep() && !this.atLeastRootOrChildrenSelected()) {
                    return InvalidSelectionReason.AT_LEAST_ROOT_OR_CHILDREN_SELECTED;
                }
                // copy collection dialog, plus (opt-in) a single folder as source
                if (
                    this.onlyOneSelected() &&
                    ((this.allowCollectionSelection() &&
                        this.selectedNodes()[0].mediatype === 'collection') ||
                        (this.allowFolderSelection() &&
                            this.selectedNodes()[0].mediatype === 'folder'))
                ) {
                    return null;
                }
                if (this.foldersToConvertSelected()) {
                    // the contents of the folders are checked by the backend (skipped if missing)
                    const files = this.selectedNodes().filter((node) => !this.isFolder(node));
                    return !files.length ||
                        this.nodeHelperService.getNodesRight(
                            files as Node[],
                            RestConstants.ACCESS_CC_PUBLISH,
                            NodesRightMode.Effective,
                        )
                        ? null
                        : InvalidSelectionReason.MISSING_PRIVILEGES;
                }
                if (!this.onlyFilesSelected()) {
                    return InvalidSelectionReason.INVALID_COMBINATION;
                }
                // only allow insert into collection when all have CCPublish
                if (
                    this.parent() &&
                    this.nodeHelperService.isNodeCollection(this.parent()) &&
                    !this.nodeHelperService.getNodesRight(
                        this.selectedNodes() as Node[],
                        RestConstants.ACCESS_CC_PUBLISH,
                        NodesRightMode.Effective,
                    )
                ) {
                    return InvalidSelectionReason.MISSING_PRIVILEGES;
                }
                return null;
            } else {
                const selected = this.selectedNodes();
                if (this.onlyOneSelected() && selected[0].mediatype === 'folder') {
                    return null;
                }
                // the nodes can be sorted into several collections at once
                if (selected.length && selected.every((node) => node.mediatype === 'collection')) {
                    return null;
                }
                return InvalidSelectionReason.INVALID_SELECTION;
            }
        },
    );
    // The nodes that are currently selected as source
    selectedSourceNodes: Signal<Node[]> = computed(() => {
        // upload tab has no source nodes — always acts as source, never as target
        if (this.option()?.optionConfig?.state === TabType.UPLOAD) {
            return [];
        }
        const selected = this.option()?.optionConfig?.selection?.selected as Node[];
        if (selected?.length) {
            return selected;
        }
        // note: use primaryMode() over scope, as scope resets on reload
        const primaryModesWithAutomaticSelection: SidebarContext[] = [
            'collections',
            'workspace',
            'search',
        ];
        if (this.primaryMode() && primaryModesWithAutomaticSelection.includes(this.primaryMode())) {
            return (this.editorialSidebarService.nodes() ?? []) as Node[];
        }
        return [];
    });
    allSelectedNodesFromHomeRepo: Signal<boolean> = toSignal(
        toObservable(this.selectedSourceNodes).pipe(
            switchMap((nodes) =>
                nodes.length === 0
                    ? of(false)
                    : combineLatest(
                          nodes.map((n) => this.networkService.isFromHomeRepository(n as Node)),
                      ).pipe(map((results) => results.every(Boolean))),
            ),
        ),
        { initialValue: false },
    );
    /** whether the user may create new collections */
    private canCreateCollection: Signal<boolean> = toSignal(
        from(
            this.authenticationService.hasToolpermission(
                RestConstants.TOOLPERMISSION_CREATE_ELEMENTS_COLLECTIONS,
            ),
        ),
        { initialValue: false },
    );
    /**
     * whether the "new collection" entry is offered on top of the collections tree. Only while
     * acting as a target: the selected nodes are added to the newly created collection.
     */
    showCreateCollection: Signal<boolean> = computed(
        () =>
            this.selectionMode() === 'target' &&
            this.canCreateCollection() &&
            this.collectionsDisplayType() === NodeEntriesDisplayType.Tree &&
            !this.collectionsTreeToggleDisabled(),
    );
    workspaceAction = model<'move' | 'copy'>('move');
    canMoveWorkspaceNodes = computed(
        () =>
            this.option()?.optionConfig &&
            this.selectedSourceNodes()?.length &&
            this.selectedSourceNodes().every(
                (n: Node) => !n.aspects?.includes(RestConstants.CCM_ASPECT_IO_REFERENCE),
            ) &&
            this.nodeHelperService.getNodesRight(
                this.selectedSourceNodes(),
                RestConstants.ACCESS_CHANGE_PERMISSIONS,
                NodesRightMode.Effective,
            ),
    );

    // initialize collection copy variables with true
    copyRoot = model(true);
    copyChildCollections = model(true);
    copyRefs = model(true);
    // either copying root or child collections must be selected
    atLeastRootOrChildrenSelected = computed(() => {
        return this.copyRoot() || this.copyChildCollections();
    });
    numberOfRefs = computed(() => {
        // read model signal at the beginning to evaluate it
        const shouldCopyChildCollections = this.copyChildCollections();
        const collectionToCopy = this.highestSelectedNode();
        if (!collectionToCopy) {
            return 0;
        }
        const initialNumberOfRefs = collectionToCopy.collection.childReferencesCount;
        const collectionChildren = this.selectedNodeChildren();
        if (!collectionChildren.length) {
            return initialNumberOfRefs;
        }
        // sum up the number of references of all children
        const sumOfChildReferences = collectionChildren
            .filter((child) => child.collection?.childReferencesCount)
            .reduce((sum, child) => sum + child.collection.childReferencesCount, 0);
        // initialize with the number of root references, as those are always copied
        let sumOfReferences =
            initialNumberOfRefs - sumOfChildReferences > 0
                ? initialNumberOfRefs - sumOfChildReferences
                : 0;
        if (shouldCopyChildCollections) {
            sumOfReferences += sumOfChildReferences;
        }
        return sumOfReferences;
    });

    // search tab
    dataSourceSearch: NodeDataSource<Node | any> = new NodeDataSource<Node | any>();
    /**
     * the repositories the user may search in. The backend already restricts this list to
     * searchable repositories the user has the `TOOLPERMISSION_REPOSITORY_<appId>` for, the client
     * config `availableRepositories` is applied on top.
     */
    availableRepositories: Signal<Repository[]> = toSignal(
        combineLatest([
            this.networkService.getRepositories(),
            this.configService.observeConfig(),
        ]).pipe(map(([repositories, config]) => filterRepositories(repositories, config))),
        { initialValue: [] as Repository[] },
    );
    /** the repository the search tab currently queries */
    activeRepository: WritableSignal<Repository> = signal(null);
    /**
     * the mds context of the active repository. `concatMap` keeps the (shared) mds editor instance
     * from being initialized twice at the same time, consumers pick the context of the repository
     * they are interested in via {@link getSearchMdsContext}.
     */
    private searchMdsContext$: Observable<SearchMdsContext> = toObservable(
        this.activeRepository,
    ).pipe(
        filter((repository) => !!repository),
        distinctUntilChanged((a, b) => a.id === b.id),
        concatMap((repository) => from(this.createSearchMdsContext(repository))),
        shareReplay({ bufferSize: 1, refCount: false }),
    );
    private searchMdsContext: Signal<SearchMdsContext> = toSignal(this.searchMdsContext$, {
        initialValue: null,
    });
    searchColumns: Signal<ColumnType> = computed(() => this.searchMdsContext()?.columns);
    searchDisplayType: NodeEntriesDisplayType = NodeEntriesDisplayType.Table;
    searchSent: WritableSignal<boolean> = signal(false);
    @ViewChild('searchWrapperRef') searchWrapper!: NodeEntriesWrapperComponent<Node>;

    // collections tab
    collectionsGridColumns: ColumnType;
    collectionsTableColumns: ColumnType;
    collectionsDisplayType: WritableSignal<NodeEntriesDisplayType> = signal(
        NodeEntriesDisplayType.Tree,
    );
    /**
     * search results are only available as a flat list, so the tree view cannot be selected while
     * a search is active (the flat views can).
     */
    collectionsTreeToggleDisabled = computed(
        () =>
            this.selectedTab() === TabType.COLLECTIONS &&
            this.searchSent() &&
            this.searchText() !== '',
    );
    /** a collections search is running, i.e. the results are not available yet */
    collectionsSearchRunning = computed(
        () => this.collectionsTreeToggleDisabled() && !this.searchCompleted(),
    );
    dataSourceCollectionsTree: NodeDataSource<Node | any> = new NodeDataSource<Node | any>();
    dataSourceCollectionsFlat: NodeDataSource<Node | any> = new NodeDataSource<Node | any>();
    @ViewChild('collectionsWrapperRef') collectionsWrapper!: NodeEntriesWrapperComponent<Node>;

    // workspace tab
    dataSourceWorkspace: NodeDataSource<Node | any> = new NodeDataSource<Node | any>();
    workspaceTreeConfig = computed<TreeConfig>(() => ({
        label: 'WORKSPACE.TITLE',
        showFileName: true,
        showFiles: true,
        selectionMode: this.selectionMode(),
        isValidSourceCallback: (node: Node) =>
            (this.allowCollectionSelection() &&
                this.parent()?.mediatype === 'collection' &&
                node?.mediatype === 'collection' &&
                this.parent()?.ref.id !== node?.ref.id &&
                this.parent()?.parent?.id !== node?.ref.id) ||
            node?.type === RestConstants.CCM_TYPE_IO ||
            // opt-in: folders are selectable as well
            (this.allowFolderSelection() && node?.mediatype === 'folder') ||
            // a collection target converts selected folders into child collections
            (this.parentIsCollection() && this.isFolder(node)),
    }));
    @ViewChild('workspaceWrapperRef') workspaceWrapper!: NodeEntriesWrapperComponent<Node>;

    // upload tab
    // only required when this component picks the upload target itself (`chooseParent`) or when a
    // node is created via a connector — the view must not block on it otherwise
    private readonly inboxNode$ = this.nodeHelperService
        .getDefaultInboxFolder()
        .pipe(shareReplay(1));
    inboxNode = toSignal(this.inboxNode$, { initialValue: null });
    connectorOptions: Signal<OptionItem[]> = toSignal(
        toObservable(this.option).pipe(
            switchMap((option) =>
                this.connectorOptionsService.buildOptions(
                    (connector) => void this.showCreateConnector({ connector }),
                    option?.optionConfig?.allowedConnectorIds,
                ),
            ),
        ),
        { initialValue: [] },
    );
    ltiToolOptions: Signal<OptionItem[]> = toSignal(
        this.ltiToolOptionsService.buildOptions((tool) => void this.showCreateLtiTool(tool)),
        { initialValue: [] },
    );
    /** the connector + LTI tool options of the "Create" dropdown, merged with the custom ones */
    createOptions: Signal<OptionItem[]> = computed(() =>
        OptionsHelperService.applyExternalOptions(
            [...this.connectorOptions(), ...this.ltiToolOptions()],
            this.option()?.optionConfig?.customCreateOptions,
        ),
    );
    /** the folder a newly created element is placed in */
    uploadParent = computed(() => (this.chooseParent() ? this.inboxNode() : this.parent()));
    /**
     * files / folders preselected in the upload tab. Follows the option config, but is cleared
     * after a successful upload — the upload tab is re-created when returning from an
     * intermediate step and would otherwise show the already uploaded selection again
     */
    uploadPreselection = linkedSignal(() => this.option()?.optionConfig?.preselection);

    // shared among tabs
    searchCompleted: WritableSignal<boolean> = signal(false);
    searchText = model('');
    // Is this component acting as the target our source?
    selectionMode = computed(() => (this.selectedSourceNodes().length > 0 ? 'target' : 'source'));
    /**
     * whether the repository dropdown of the search tab is offered. Remote nodes can only be
     * picked as a source, so the dropdown is hidden while acting as a target.
     */
    repositorySelectionAvailable: Signal<boolean> = computed(
        () =>
            this.option()?.optionConfig?.allowRemoteRepositories !== false &&
            this.selectionMode() === 'source' &&
            this.availableRepositories().length > 1,
    );

    constructor() {
        // keep the selected repository valid, defaulting to the first (i.e. the home) repository
        effect(() => {
            const repositories = this.availableRepositories();
            if (!repositories?.length) {
                return;
            }
            const active = this.activeRepository();
            if (!active || !repositories.some((repository) => repository.id === active.id)) {
                this.activeRepository.set(repositories[0]);
            }
        });
        effect(() => {
            const option = this.option();
            if (option?.optionConfig?.state) {
                this.selectedTab.set(option.optionConfig.state);
                void this.refreshData(option.optionConfig.state);
            }
            if (!this.canMoveWorkspaceNodes()) {
                this.workspaceAction.set('copy');
            }
        });
    }

    /**
     * Initializes the component by definition the default columns for the collections data source.
     */
    async ngOnInit(): Promise<void> {
        if (this.selectedTab() === null) {
            this.selectedTab.set(this.supportedTabs()[0]);
            await this.refreshData(this.selectedTab());
        }
        this.collectionsGridColumns = {
            Default: ListItem.getCollectionDefaults(),
        };
        this.collectionsTableColumns = await this.mdsHelperService.getColumnsByMdsId(
            'collectionSidebar',
            { repository: HOME_REPOSITORY },
        );
    }

    /**
     * Listens to the selection change event to update the selected nodes.
     *
     * @param event
     */
    onNodeSelectionChange(event: any) {
        const selectedNodes = this.selectedNodes();
        event.added?.forEach((node: Node) => {
            selectedNodes.push(node);
        });
        event.removed?.forEach((node: Node) => {
            const selectedIndex = this.selectedNodes().indexOf(node);
            if (selectedIndex !== -1) {
                selectedNodes.splice(selectedIndex, 1);
            }
        });
        this.selectedNodes.set([...selectedNodes]);
    }

    /**
     * Listens to the change event of the extended values to update the according value.
     *
     * @param event
     */
    onExtendedValuesChange(event: MdsExtendedValues) {
        this.currentExtendedValues.set(event);
    }

    /**
     * Callback for the tab change.
     *
     * @param event
     */
    async onTabChange(event: MatTabChangeEvent) {
        // reset step information and individual variables
        this.currentStep.set(StepType.SELECT);
        this.collectionsDisplayType.set(NodeEntriesDisplayType.Tree);
        this.selectedNodes.set([]);
        this.searchText.set('');
        this.searchCompleted.set(false);
        this.searchSent.set(false);
        // execute tab-specific actions
        switch (event.tab.id) {
            case this.idPrefix + TabType.SEARCH:
                this.selectedTab.set(TabType.SEARCH);
                break;
            case this.idPrefix + TabType.METHODOLOGY:
                this.selectedTab.set(TabType.METHODOLOGY);
                break;
            case this.idPrefix + TabType.COLLECTIONS:
                this.selectedTab.set(TabType.COLLECTIONS);
                break;
            case this.idPrefix + TabType.WORKSPACE:
                this.selectedTab.set(TabType.WORKSPACE);
                break;
            case this.idPrefix + TabType.UPLOAD:
                this.selectedTab.set(TabType.UPLOAD);
                break;
        }
        await this.refreshData(this.selectedTab());
    }

    /**
     * Executes the search query and updates the search datasource.
     */
    async executeSearch() {
        this.searchCompleted.set(false);
        this.searchSent.set(true);
        this.resetNodeEntriesSelections();
        if (this.selectedTab() === TabType.SEARCH) {
            // mark as loading before awaiting anything, otherwise the (still empty) datasource
            // would briefly render the "no results" message instead of the spinner
            this.dataSourceSearch.isLoading = true;
            try {
                // the request has to carry the mds default values, so wait until they are known
                const mdsContext = await this.getSearchMdsContext();
                // reset the search datasource if it is already initialized
                if (!this.dataSourceSearch.isEmpty()) {
                    this.dataSourceSearch.reset();
                }
                const searchResult = await this.requestSearch(this.createSearchRequest(mdsContext));
                this.dataSourceSearch.setData(searchResult.nodes, searchResult.pagination);
            } catch (e) {
                this.dataSourceSearch.setData([]);
                this.toast.error(e);
            } finally {
                this.searchCompleted.set(true);
                this.dataSourceSearch.isLoading = false;
            }
        } else if (this.selectedTab() === TabType.COLLECTIONS) {
            this.dataSourceCollectionsFlat.isLoading = true;
            // reset the flat datasource if it is already initialized
            if (!this.dataSourceCollectionsFlat.isEmpty()) {
                this.dataSourceCollectionsFlat.reset();
            }
            // results are only available flat: open the list view right away, so the search
            // progress is visible instead of the (still interactive) tree jumping away when the
            // results arrive. An already chosen flat view (e.g. the cards) is kept.
            if (this.collectionsDisplayType() === NodeEntriesDisplayType.Tree) {
                this.collectionsDisplayType.set(NodeEntriesDisplayType.Table);
            }
            try {
                if (!this.searchText()) {
                    this.dataSourceCollectionsFlat.setData([]);
                } else {
                    const searchResult = await this.requestSearch(
                        this.createSearchRequest(null, 0, true),
                    );
                    this.dataSourceCollectionsFlat.setData(
                        searchResult.nodes,
                        searchResult.pagination,
                    );
                }
            } catch (e) {
                this.dataSourceCollectionsFlat.setData([]);
                this.toast.error(e);
            } finally {
                this.searchCompleted.set(true);
                this.dataSourceCollectionsFlat.isLoading = false;
            }
        }
    }

    /**
     * Clears the search text and executes the search again.
     */
    clearSearch(): void {
        this.searchText.set('');
        if (this.selectedTab() === TabType.SEARCH) {
            void this.executeSearch();
        } else if (this.selectedTab() === TabType.COLLECTIONS) {
            // reset type to tree view and reset variables
            this.collectionsDisplayType.set(NodeEntriesDisplayType.Tree);
            this.searchCompleted.set(false);
            this.searchSent.set(false);
        }
    }

    /** `mat-select` value comparison for the repository dropdown */
    compareRepositories = (a: Repository, b: Repository): boolean => a?.id === b?.id;

    /**
     * Switches the repository the search tab queries and runs the search against it.
     */
    async onRepositoryChange(repository: Repository): Promise<void> {
        if (!repository || repository.id === this.activeRepository()?.id) {
            return;
        }
        this.activeRepository.set(repository);
        // results of the previous repository are meaningless now
        this.resetNodeEntriesSelections();
        this.dataSourceSearch.reset();
        // always query the new repository, an empty search string yields its default results
        await this.executeSearch();
    }

    /**
     * The mds context of the currently active repository, waiting for it to be loaded.
     */
    private getSearchMdsContext(): Promise<SearchMdsContext> {
        const repositoryId = this.activeRepository()?.id;
        return firstValueFrom(
            this.searchMdsContext$.pipe(
                filter((context) => !repositoryId || context.repositoryId === repositoryId),
            ),
        );
    }

    /**
     * Resolves the metadata set of the given repository together with everything the search tab
     * derives from it.
     */
    private async createSearchMdsContext(repository: Repository): Promise<SearchMdsContext> {
        const repositoryId = repository.isHomeRepo ? HOME_REPOSITORY : repository.id;
        try {
            const metadataSet = await this.resolveMetadataSet(repository);
            const mds: MdsDefinition = await firstValueFrom(
                this.mdsService.getMetadataSet({ repository: repositoryId, metadataSet }),
            );
            return {
                repositoryId: repository.id,
                metadataSet,
                defaultCriteria: await this.getMdsDefaultCriteria(repositoryId, metadataSet),
                columns: this.mdsHelperService.getColumns(mds, 'search'),
            };
        } catch (e) {
            // the stream must not fail, otherwise no further search would be possible
            console.warn(`Could not load the search mds of repository ${repository.id}`, e);
            return {
                repositoryId: repository.id,
                metadataSet: DEFAULT,
                defaultCriteria: [],
                columns: this.mdsHelperService.getColumns(null, 'search'),
            };
        }
    }

    /**
     * The values the search widgets of the given mds start with. Evaluated by a headless mds
     * editor instance, i.e. by the same logic the filter bar of the search page uses.
     */
    private async getMdsDefaultCriteria(
        repository: string,
        metadataSet: string,
    ): Promise<MdsQueryCriteria[]> {
        try {
            await this.mdsEditorInstance.initWithoutNodes(
                RestConstants.DEFAULT_QUERY_NAME,
                metadataSet,
                repository,
                'search',
            );
            const values: Values =
                (await this.mdsEditorInstance.getValues(undefined, /* validate */ false)) ?? {};
            return Object.entries(values)
                .filter(([, value]) => value?.length)
                .map(([property, value]) => ({ property, values: value }));
        } catch (e) {
            console.warn(`Could not evaluate the search defaults of mds ${metadataSet}`, e);
            return [];
        }
    }

    /**
     * The first metadata set of the given repository that is enabled via the client config.
     */
    private async resolveMetadataSet(repository: Repository): Promise<string> {
        if (repository.isHomeRepo) {
            return DEFAULT;
        }
        try {
            const [metadataSets, config] = await firstValueFrom(
                combineLatest([
                    this.mdsService.getAvailableMetadataSets(repository.id),
                    this.configService.observeConfig(),
                ]),
            );
            return filterMetadataSets(metadataSets, config, repository)?.[0]?.id ?? DEFAULT;
        } catch (e) {
            console.warn(`Could not resolve the metadata sets of repository ${repository.id}`, e);
            return DEFAULT;
        }
    }

    /**
     * Reacts to the display type toggle of the search tab.
     *
     * @param displayType
     */
    onSearchDisplayTypeChange(displayType: NodeEntriesDisplayType): void {
        this.searchDisplayType = displayType;
        // the selection is kept across the switch, so keep it visible in the newly rendered view
        this.searchWrapper?.scrollSelectionIntoView();
    }

    /**
     * Manually trigger the collections display type change.
     *
     * @param event
     */
    async onCollectionsDisplayTypeChange(event: MatButtonToggleChange): Promise<void> {
        const nextDisplayType = event.value;
        const existingDisplayType = this.collectionsDisplayType();
        // the two flat views (Table/SmallGrid) share the same datasource & wrapper, so keep the
        // selection when switching between them; only reset when the tree view is involved.
        const switchingBetweenFlatViews =
            existingDisplayType !== NodeEntriesDisplayType.Tree &&
            nextDisplayType !== NodeEntriesDisplayType.Tree;
        if (!switchingBetweenFlatViews) {
            this.resetNodeEntriesSelections();
        }
        // switching from tree view into a flat view -> find the deepest level of the tree to be displayed
        if (
            existingDisplayType === NodeEntriesDisplayType.Tree &&
            [NodeEntriesDisplayType.SmallGrid, NodeEntriesDisplayType.Table].includes(
                nextDisplayType,
            )
        ) {
            // reset the flat datasource
            this.dataSourceCollectionsFlat = new NodeDataSource<Node | any>();
            this.dataSourceCollectionsFlat.isLoading = true;
            const nodes = this.getDeepestExpandedTreeLevel();
            if (!nodes.length) {
                this.dataSourceCollectionsFlat.isLoading = false;
                return;
            }
            this.dataSourceCollectionsFlat.setData(nodes);
            this.dataSourceCollectionsFlat.isLoading = false;
        }
        this.collectionsDisplayType.set(nextDisplayType);
        if (switchingBetweenFlatViews) {
            // the kept selection must stay visible in the newly rendered view
            this.collectionsWrapper?.scrollSelectionIntoView();
        }
    }

    /**
     * Reacts to es-add-material-dialog (dialogResult) output and forwards it to the upload dialog service.
     *
     * @param result
     */
    async uploadMaterialDialogResult(result: AddMaterialDialogResult): Promise<void> {
        if (!result) {
            return;
        }
        let createdNodes: Node[] | null;
        /** the created nodes directly inside the parent, if they differ from `createdNodes` */
        let createdTopLevel: Node[] | undefined;
        switch (result.kind) {
            case 'file': {
                const duplicateBehaviour =
                    this.option().optionConfig?.upload === 'fast' ? 'unique' : 'ask-user';
                const showMetadata = this.option().optionConfig?.upload !== 'fast';
                if (result.folders?.length) {
                    const uploaded = await this.uploadDialogService.uploadFolderAndCreateNodes(
                        {
                            parent: result.parent,
                            folder: { name: '', files: result.files, folders: result.folders },
                            duplicateBehaviour,
                        },
                        showMetadata,
                    );
                    // a collection parent gets the created top-level folders (converted to
                    // collections by `addNodesToCollection`), otherwise the created folders
                    // only act as the storage of the uploaded files
                    createdNodes = this.parentIsCollection()
                        ? uploaded?.topLevel ?? null
                        : uploaded?.nodes ?? null;
                    createdTopLevel = uploaded?.topLevel;
                } else {
                    createdNodes = await this.uploadDialogService.uploadFilesAndCreateNodes(
                        { ...result, duplicateBehaviour },
                        showMetadata,
                    );
                }
                break;
            }
            case 'link':
                createdNodes = await this.uploadDialogService.createLinkNode(
                    result,
                    this.option().optionConfig?.upload !== 'fast',
                );
                break;
            default:
                break;
        }
        if (createdNodes?.length) {
            this.uploadPreselection.set(undefined);
        }
        if (
            createdNodes?.length &&
            this.parentIsCollection() &&
            createdNodes.some((node) => this.isFolder(node))
        ) {
            // uploaded folders become collections, which is configured in an intermediate step
            void this.openFolderConversion(createdNodes, true);
        } else if (createdNodes?.length) {
            // a collection parent is referenced by `emitNodes`, common to all creation paths
            this.emitNodes({
                nodes: createdNodes,
                parent: this.parent(),
                created: true,
                createdTopLevel,
            });
            // Standalone upload: select the created nodes so the sidebar shows their options.
            // Skipped for collections (added as an async reference — handled by the collection
            // page via applyNodeEmitted).
            if (
                !this.parentIsCollection() &&
                !this.option()?.optionConfig?.onNodesChoosen &&
                !this.option()?.optionConfig?.autoClose
            ) {
                // the uploaded files of a folder upload are nested, select what the list shows
                this.editorialSidebarService.selectNode(createdTopLevel ?? createdNodes);
            }
        }
        // the sidebar may stay open (autoClose: false), so clear the link/file input for the next one
        this.addMaterialDialogComponent?.reset();
    }

    // DRAG-AND-DROP RELATED FUNCTIONS
    /**
     * Do not allow dropping on the search references.
     */
    canDropOnSearchRef = (): CanDrop => {
        return {
            accept: false,
        };
    };

    /**
     * Return if something is dropped.
     */
    dropped = async () => {
        return;
    };

    /**
     * Allow dropping on collections.
     *
     * @param dragData
     */
    canDropOnCollection = (dragData: DragData<CollectionReference>): CanDrop => {
        // allow dropping if:
        // * access information is set (i.e., no fake node) and includes AddChildren permission,
        // * only files are dragged,
        // * the target is a collection,
        // * and the view context changed.
        return {
            accept:
                this.nodeHelperService.getNodesRight(
                    [dragData.target] as Node[],
                    RestConstants.ACCESS_ADD_CHILDREN,
                    NodesRightMode.Effective,
                ) &&
                dragData.draggedNodes.every((n) => n.type === 'ccm:io') &&
                this.nodeHelperService.isNodeCollection(dragData.target) &&
                !dragData.isFromOwnContainer,
        };
    };

    /**
     * Adds the dropped nodes to the collection.
     *
     * @param target
     * @param source
     */
    dropOnCollection = (target: Node, source: DropSource<CollectionReference>) => {
        try {
            this.toast.showProgressSpinner();
            this.uiService.addToCollection(target, source.element as Node[], false, () => {
                this.toast.closeProgressSpinner();
            });
        } catch (e) {
            console.error(e);
            this.toast.closeProgressSpinner();
        }
    };

    /**
     * Reacts to fetchData output of search datasource by loading further results.
     *
     * @param event
     * @param searchForCollections
     */
    async loadMore(event: FetchEvent, searchForCollections: boolean = false): Promise<void> {
        const dataSource = searchForCollections
            ? this.dataSourceCollectionsFlat
            : this.dataSourceSearch;
        if (!dataSource.hasMore() || dataSource.isLoading) {
            return;
        }

        dataSource.isLoading = true;
        try {
            const mdsContext = searchForCollections ? null : await this.getSearchMdsContext();
            const searchResult = await this.requestSearch(
                this.createSearchRequest(mdsContext, event.offset, searchForCollections),
            );
            dataSource.appendData(searchResult.nodes);
        } catch (e) {
            this.toast.error(e);
        } finally {
            dataSource.isLoading = false;
        }
    }

    /**
     * Sends the given search without touching the global state of the root `SearchService`,
     * whose facets and last request belong to the host page (e.g. its filter bar).
     */
    private requestSearch(request: SearchRequestParams): Promise<SearchResults> {
        return firstValueFrom(this.searchService.requestSearch(request)) as Promise<SearchResults>;
    }

    /**
     * Insert into the selected target.
     */
    async insertSelectedNodes(): Promise<void> {
        const targets = this.selectedNodes() as Node[];
        const target = targets[0];
        const source = this.selectedSourceNodes();
        if (targets.every((node) => node.mediatype === 'collection')) {
            await this.insertIntoCollections(targets, source);
        } else if (target.mediatype === 'folder') {
            this.editorialSidebarService.sidebarLoading.set(true);
            try {
                await this.uiService.copyOrMoveNodes(source, target, this.workspaceAction());
                this.editorialSidebarService.sidebarOpened.set(false);
            } catch (e) {}
            this.editorialSidebarService.sidebarLoading.set(false);
        }
    }

    /**
     * Adds the nodes to each collection, as a proposal where the user lacks write access.
     * The collections are processed one after another, so their dialogs never overlap.
     */
    private async insertIntoCollections(targets: Node[], source: Node[]): Promise<void> {
        // the tree can list a collection in several branches, e.g. recent and my collections
        const collections = targets.filter(
            (target, index) => targets.findIndex((t) => t.ref.id === target.ref.id) === index,
        );
        const proposalOnly = collections.filter(
            (collection) => !collection.access?.includes(RestConstants.ACCESS_WRITE),
        );
        if (proposalOnly.length && !(await this.confirmProposal(proposalOnly))) {
            return;
        }
        // with several targets, nodes already in a collection are skipped instead of asked for
        const allowDuplicate = collections.length > 1 ? 'ignore' : false;
        this.editorialSidebarService.sidebarLoading.set(true);
        for (const collection of collections) {
            await new Promise<void>((resolve) =>
                this.uiService.addToCollection(
                    collection,
                    source,
                    proposalOnly.includes(collection),
                    () => resolve(),
                    allowDuplicate,
                ),
            );
        }
        this.editorialSidebarService.sidebarLoading.set(false);
        this.editorialSidebarService.sidebarOpened.set(false);
    }

    /**
     * Asks whether the nodes should be submitted as a proposal for the given collections.
     * Resolves to false if the user declines or lacks the proposal tool permission.
     */
    private async confirmProposal(collections: Node[]): Promise<boolean> {
        const mayPropose = await this.authenticationService.hasToolpermission(
            RestConstants.TOOLPERMISSION_COLLECTION_PROPOSAL,
        );
        if (!mayPropose) {
            this.toast.error(null, 'NO_WRITE_PERMISSIONS');
            return false;
        }
        const titles = collections.map((collection) => RestHelper.getTitle(collection));
        const dialogRef = await this.dialogs.openGenericDialog({
            title: 'DIALOG.COLLECTION_PROPSE',
            message: 'DIALOG.COLLECTION_PROPSE_INFO',
            // the message quotes the parameter, so each title ends up in its own quotes
            messageParameters: { collection: titles.join('", "') },
            buttons: OK_OR_CANCEL,
        });
        return (await firstValueFrom(dialogRef.afterClosed())) === 'OK';
    }

    /**
     * Creates a new (root) collection and adds the selected source nodes to it, as the collection
     * chooser did in 10.0: the nodes are handed over via the temporary storage and picked up by
     * the collection editor once the new collection is saved.
     */
    async createCollectionWithSelectedNodes(): Promise<void> {
        this.temporaryStorage.set(TemporaryStorageService.COLLECTION_ADD_NODES, {
            nodes: this.selectedSourceNodes(),
        });
        this.editorialSidebarService.sidebarOpened.set(false);
        await this.router.navigate([
            UIConstants.ROUTER_PREFIX,
            'collections',
            'collection',
            'new',
            RestConstants.ROOT,
        ]);
    }

    /**
     * Saves the enabled metadata to the currently selected nodes.
     */
    async saveMetadata(): Promise<void> {
        this.editorialSidebarService.sidebarLoading.set(true);
        // keep the state the user saved so it can be offered again as "last used" template
        await this.metadataTemplateManagement?.persistLastUsedValues();
        const source = this.selectedSourceNodes();
        // convert the extended values to a flat object with the metadata keys as keys and the enabled values as values
        const values: MdsExtendedValues = this.currentExtendedValues() ?? {};
        const enabledMetadata: { [key: string]: string[] } = {};
        Object.entries(values)?.forEach(([key, value]) => {
            if (value === null || Array.isArray(value)) {
                return;
            }
            const enabledValues: string[] = Object.entries(value)
                .filter(([_, data]) => data.enabled)
                .map(([itemKey, _]) => itemKey);

            if (enabledValues.length > 0) {
                enabledMetadata[key] = enabledValues;
            }
        });
        let writeCount = 0,
            skippedCount = 0,
            suggestionCount = 0;
        if (Object.entries(enabledMetadata).length > 0) {
            for (let node of source) {
                // update meta state
                node = await firstValueFrom(
                    this.nodeService.getNode(node.ref.id, { repository: node.ref.repo }),
                );
                const props = node.properties;
                if (
                    this.nodeHelperService.getNodesRight(
                        [node],
                        RestConstants.PERMISSION_WRITE,
                        NodesRightMode.Effective,
                    )
                ) {
                    Object.entries(enabledMetadata).forEach(([key, value]) => {
                        if (props[key]) {
                            props[key].push(...value.filter((v) => !props[key].includes(v)));
                        } else {
                            props[key] = value;
                        }
                    });
                    await firstValueFrom(
                        this.nodeService.editNodeMetadata(
                            this.nodeHelperService.getOriginalId(node),
                            props,
                        ),
                    );
                    writeCount++;
                } else if (
                    (await this.authenticationService.hasToolpermission(
                        RestConstants.TOOLPERMISSION_SUGGESTION_WRITE,
                    )) &&
                    (await this.aboutService.hasPlugin(RestConstants.PLUGIN_MONGO))
                ) {
                    await firstValueFrom(
                        this.suggestionsV1Service.createSuggestions({
                            node: this.nodeHelperService.getOriginalId(node),
                            type: 'USER_PROPOSAL',
                            version: '',
                            repository: HOME_REPOSITORY,
                            body: Object.entries(enabledMetadata)
                                .map(([key, value]) =>
                                    value.map((v) => {
                                        return {
                                            propertyId: key,
                                            value: v,
                                            description:
                                                RestConstants.SUGGESTION_DESCRIPTION_METHODOLOGY,
                                            confidence: 1,
                                        } as CreateSuggestionRequestDto;
                                    }),
                                )
                                .flat(),
                        }),
                    );
                    suggestionCount++;
                } else {
                    skippedCount++;
                }
            }
        }
        this.editorialSidebarService.sidebarLoading.set(false);
        let msg: string[] = [];
        if (writeCount) {
            msg.push(
                await firstValueFrom(
                    this.translate.get(this.i18nPrefix + 'METHODOLOGY.METADATA_SAVED_WRITE', {
                        writeCount,
                    }),
                ),
            );
        }
        if (suggestionCount) {
            msg.push(
                await firstValueFrom(
                    this.translate.get(this.i18nPrefix + 'METHODOLOGY.METADATA_SUGGESTIONS', {
                        suggestionCount,
                    }),
                ),
            );
        }
        if (skippedCount) {
            msg.push(
                await firstValueFrom(
                    this.translate.get(this.i18nPrefix + 'METHODOLOGY.METADATA_SKIPPED', {
                        skippedCount,
                    }),
                ),
            );
        }
        this.toast.show({
            type: 'info',
            subtype: ToastType.InfoSimple,
            message: msg.join('\n'),
        });
    }

    /**
     * Copies the selected nodes into the currently opened view.
     */
    async copyNodes(): Promise<void> {
        if (!this.selectedNodes().length) {
            return;
        }
        const nodesToEmit = this.selectedNodes() as Node[];
        if (!this.parent()) {
            this.emitNodes({ nodes: nodesToEmit, parent: this.parent() });
            this.resetNodeEntriesSelections();
            return;
        }
        // folders for a collection target -> convert them into child collections, no configuration step
        // folders for a collection target -> configure their conversion into collections first
        if (this.foldersToConvertSelected()) {
            void this.openFolderConversion(nodesToEmit, false);
            return;
        }
        // only files are selected -> directly copy them, depending on the parent type
        if (this.onlyFilesSelected()) {
            try {
                this.toast.showProgressSpinner();
                if (this.nodeHelperService.isNodeCollection(this.parent())) {
                    this.uiService.addToCollection(this.parent(), nodesToEmit, false, () => {
                        this.resetNodeEntriesSelections();
                        this.toast.closeProgressSpinner();
                    });
                } else {
                    await this.uiService.copyOrMoveNodes(
                        nodesToEmit,
                        this.parent(),
                        this.workspaceAction(),
                    );
                    this.resetNodeEntriesSelections();
                    this.toast.closeProgressSpinner();
                }
            } catch (e) {
                console.error(e);
                this.toast.closeProgressSpinner();
                setTimeout(() => {
                    this.toast.error({}, this.i18nPrefix + 'COPY.ERROR');
                });
            }
            this.emitNodes({ nodes: nodesToEmit, parent: this.parent() });
        }
        // when there are not the only files selected, switch to the configuration mode
        else if (this.currentStep() === StepType.SELECT) {
            // fix that selected nodes (collections) might have reset their attributes to avoid toggling them
            const selectedNode: Node = await firstValueFrom(
                this.nodeService.getNode(this.highestSelectedNode().ref.id),
            );
            this.selectedNodes.set(
                this.selectedNodes().map((node) =>
                    node.ref.id === selectedNode.ref.id ? selectedNode : node,
                ),
            );
            // reset the default configuration and sync it with the view
            this.copyRoot.set(!!selectedNode.collection);
            this.copyChildCollections.set(selectedNode.collection?.childCollectionsCount > 0);
            this.copyRefs.set(selectedNode.collection?.childReferencesCount > 0);
            // switch into the configuration step
            this.currentStep.set(StepType.CONFIGURE);
            // load the children of the selected node to be able to update the number of references
            const selectedNodeChildren =
                (await this.collectionsWrapper?.treeNodeService.getChildren(selectedNode)) ?? [];
            this.selectedNodeChildren.set(selectedNodeChildren);
        }
        // configuration step for collections
        else if (
            this.currentStep() === StepType.CONFIGURE &&
            this.atLeastRootOrChildrenSelected()
        ) {
            try {
                this.toast.showProgressSpinner();
                const selectedNode: Partial<Node> = this.highestSelectedNode();
                if (!selectedNode) {
                    return;
                }
                const copyParams = {
                    repository: HOME_REPOSITORY,
                    sourceCollection: selectedNode.ref.id,
                    // the collections root is not a real node: omitting the target copies the
                    // collection into the level0 (root) collections
                    targetCollection:
                        this.parent().ref.id === ROOT ? undefined : this.parent().ref.id,
                    copyRoot: this.copyRoot(),
                    copyChildCollections: this.copyChildCollections(),
                    copyRefs: this.copyRefs(),
                    copyPermissions: true,
                };
                const copyResponse: Copy = await firstValueFrom(
                    this.apiCollectionService.copyCollection(copyParams),
                );
                const refsWithoutPublishPermission: number =
                    copyResponse?.entries?.filter(
                        (entry) => entry?.errorCode === 'NO_PUBLISH_PERMISSION',
                    )?.length ?? 0;
                const successCount =
                    (copyResponse?.entries?.length ?? 0) - refsWithoutPublishPermission;
                if (refsWithoutPublishPermission > 0) {
                    this.bridge.showTemporaryMessage(
                        MessageType.info,
                        'COLLECTIONS.TOAST.COPIED_NO_PUBLISH_PERMISSION',
                        { count: refsWithoutPublishPermission },
                    );
                } else {
                    this.bridge.showTemporaryMessage(MessageType.info, 'COLLECTIONS.TOAST.COPIED');
                }
                this.localEventsService.nodesChanged.emit([this.parent()]);
                if (copyResponse?.root) {
                    this.localEventsService.nodesCreated.emit([copyResponse.root]);
                }
                this.toast.closeProgressSpinner();
                this.goBack();
                this.emitNodes({ nodes: this.selectedNodes() as Node[], parent: this.parent() });
            } catch (e) {
                this.toast.closeProgressSpinner();
                setTimeout(() => {
                    this.bridge.showTemporaryMessage(
                        MessageType.error,
                        this.i18nPrefix + 'COPY.ERROR',
                    );
                });
            }
        }
    }

    /**
     * Sets the step back to the node selection and resets the selected nodes as the view is rendered again.
     */
    goBack() {
        this.currentStep.set(StepType.SELECT);
        this.resetNodeEntriesSelections();
        this.selectedNodes.set([]);
        this.selectedNodeChildren.set([]);
    }

    /**
     * Callback for the node click event that selects or deselects the clicked node.
     * Only one element can be selected at a time.
     * Multi-selection using strg/ctrl key is handled separately.
     *
     * @param source
     * @param event
     */
    selectOnClick(source: NodeEntriesWrapperComponent<Node>, event: NodeClickEvent<Node>) {
        // only one node can be selected at a time, so deselect all other nodes before selecting the new one
        const nodeAlreadySelected = source.getSelection().isSelected(event.element);
        // if multiple nodes are selected, the node should be selected again
        const multipleNodesSelected = source.getSelection().selected.length > 1;
        source.getSelection().clear();
        if (!nodeAlreadySelected || multipleNodesSelected) {
            source.getSelection().select(event.element);
        }
    }

    /**
     * View helper function to cast a partial node to a node.
     *
     * @param node
     */
    partialAsNode(node: Partial<Node>): Node {
        return node as Node;
    }

    /**
     * Helper function to initialize the search datasource.
     */
    private async updateSearchDataSource(): Promise<void> {
        this.dataSourceSearch.isLoading = true;
        this.dataSourceSearch.setData([]);
        await this.executeSearch();
        this.dataSourceSearch.isLoading = false;
    }

    /**
     * Helper function to initialize the collections datasource with (faked) root nodes, one per
     * collection scope (recent, my, shared, editorial, public). Roots without collections are
     * omitted.
     */
    private async updateCollectionsDataSource(): Promise<void> {
        // return, if dataSource is already initialized
        if (!this.dataSourceCollectionsTree.isEmpty()) {
            return;
        }
        this.dataSourceCollectionsTree.isLoading = true;
        const request = {
            sortBy: [this.nodeHelperService.getSortByForCollection(ROOT).active],
            sortAscending: this.nodeHelperService.getSortByForCollection(ROOT).direction === 'asc',
        };
        // labels are shared with the collections page tabs (may be overridden by the client config)
        const roots: { scope: string; label: string; icon: string; flat?: boolean }[] = [
            {
                scope: RestConstants.COLLECTIONSCOPE_RECENT,
                label: this.i18nPrefix + 'COLLECTIONS.RECENT_COLLECTIONS',
                icon: 'history_2',
                // provide the recent collections as a flat list
                flat: true,
            },
            {
                scope: RestConstants.COLLECTIONSCOPE_MY,
                label: 'COLLECTIONS.TAB.MY',
                icon: 'person',
            },
            {
                scope: RestConstants.COLLECTIONSCOPE_ORGA,
                label: 'COLLECTIONS.TAB.EDU_GROUPS',
                icon: 'group',
            },
            {
                scope: RestConstants.COLLECTIONSCOPE_TYPE_EDITORIAL,
                label: 'COLLECTIONS.TAB.TYPE_EDITORIAL',
                icon: 'star',
            },
            {
                scope: RestConstants.COLLECTIONSCOPE_ALL,
                label: 'COLLECTIONS.TAB.EDU_ALL',
                icon: 'language',
            },
        ];
        // load all scopes in parallel, but keep the order of the roots
        const subCollections: CollectionSubcollections[] = await Promise.all(
            roots.map((root) =>
                firstValueFrom(
                    this.collectionService.getCollectionSubcollections(
                        RestConstants.ROOT,
                        root.scope,
                        [PROPERTY_FILTER_ALL],
                        request,
                    ),
                ),
            ),
        );
        let initialData: Partial<Node>[] = [];
        roots.forEach((root, i) => {
            const collections = subCollections[i]?.collections;
            if (!collections?.length) {
                return;
            }
            const rootNode: Partial<Node> = this.createFakeNode(
                this.translate.instant(root.label),
                root.icon,
                root.scope,
                true,
            );
            collections.forEach((collection) => {
                // set the ID to the (fake) parent node
                collection.parent.id = rootNode.ref.id;
                // reset childCollectionsCount and childReferencesCount to provide them as a flat list
                if (root.flat && collection.collection) {
                    collection.collection.childCollectionsCount = 0;
                    collection.collection.childReferencesCount = 0;
                }
            });
            initialData.push(rootNode);
            initialData = initialData.concat(collections);
        });
        this.dataSourceCollectionsTree.setData(initialData);
        this.dataSourceCollectionsTree.isLoading = false;
    }

    /**
     * Helper function to initialize the workspace datasource with (faked) nodes for "my" and "shared" files.
     */
    private async updateWorkspaceDataSource(): Promise<void> {
        // return, if dataSource is already initialized
        if (!this.dataSourceWorkspace.isEmpty()) {
            return;
        }
        this.dataSourceWorkspace.isLoading = true;
        let initialData: Partial<Node>[] = [];
        const params = {
            skipCount: 0,
            maxItems: 100,
            sortProperties: [RestConstants.CM_NAME],
            sortAscending: [true],
            propertiesFilter: RestConstants.ALL,
        };
        // my contents
        const myContentsNode: Partial<Node> = this.createFakeNode(
            this.translate.instant(this.i18nPrefix + 'WORKSPACE.MY_CONTENTS'),
            'person',
        );
        const subMyContents: Node[] = (
            await firstValueFrom(this.nodeService.getChildren(RestConstants.USERHOME, params))
        ).nodes;
        subMyContents?.forEach((node) => {
            // set the ID to the (fake) parent node
            node.parent.id = myContentsNode.ref.id;
        });
        if (subMyContents?.length) {
            initialData.push(myContentsNode);
            initialData = initialData.concat(subMyContents);
        }
        // shared contents
        const sharedContentsNode: Partial<Node> = this.createFakeNode(
            this.translate.instant(this.i18nPrefix + 'WORKSPACE.SHARED_CONTENTS'),
            'group',
        );
        const subSharedContents: Node[] = (
            await firstValueFrom(this.nodeService.getChildren(RestConstants.SHARED_FILES, params))
        ).nodes;
        subSharedContents?.forEach((node) => {
            // set the ID to the (fake) parent node
            node.parent.id = sharedContentsNode.ref.id;
        });
        if (subSharedContents?.length) {
            initialData.push(sharedContentsNode);
            initialData = initialData.concat(subSharedContents);
        }
        this.dataSourceWorkspace.setData(initialData);
        this.dataSourceWorkspace.isLoading = false;
    }

    /**
     * Helper function to create a fake node for the datasource, e.g., for the parent elements
     * of the collections tree.
     *
     * @param title
     * @param icon
     * @param scope
     * @param isCollection
     */
    private createFakeNode(
        title: string,
        icon: string,
        scope: string = '',
        isCollection: boolean = false,
    ): Partial<Node> {
        const node: Partial<Node> = {
            icon: {
                fontGlyphId: icon,
            },
            ref: {
                archived: false,
                id: uuidv4(),
                repo: HOME_REPOSITORY,
            },
            title,
            type: 'ccm:map',
        };
        if (isCollection) {
            node.collection = {
                fromUser: false,
                level0: false,
                scope,
                title,
                type: '',
            };
            node.mediatype = 'collection';
        } else {
            node.mediatype = 'folder';
        }
        return node;
    }

    /**
     * Helper function to retrieve the base search request parameters.
     *
     * @param mdsContext the mds context of the repository to search in, `null` for collections
     * @param skipCount
     * @param searchForCollections
     */
    private createSearchRequest(
        mdsContext: SearchMdsContext,
        skipCount: number = 0,
        searchForCollections: boolean = false,
    ): SearchRequestParams {
        const searchText = this.searchText();
        const criteria: MdsQueryCriteria[] = [
            // the mds default values are part of every search of the search page, too
            ...(searchForCollections ? [] : mdsContext?.defaultCriteria ?? []),
            // an empty search word is no criterion at all (same as on the search page)
            ...(searchText ? [{ property: 'ngsearchword', values: [searchText] }] : []),
        ];

        // collections only exist in the home repository, so a remote repository selection only
        // applies to the "regular" search
        const repository = searchForCollections ? null : this.activeRepository();
        return {
            query: searchForCollections
                ? RestConstants.QUERY_NAME_COLLECTIONS
                : RestConstants.DEFAULT_QUERY_NAME,
            repository: repository && !repository.isHomeRepo ? repository.id : HOME_REPOSITORY,
            maxItems: RestConnectorService.DEFAULT_NUMBER_PER_REQUEST,
            skipCount,
            propertyFilter: [PROPERTY_FILTER_ALL],
            contentType: searchForCollections ? 'COLLECTIONS' : 'FILES',
            metadataset: searchForCollections ? DEFAULT : mdsContext?.metadataSet ?? DEFAULT,
            sortProperties: [
                searchForCollections ? RestConstants.CM_MODIFIED_DATE : RestConstants.LUCENE_SCORE,
            ],
            sortAscending: [false],
            body: {
                criteria,
                resolveCollections: true,
                // the backend defaults this to false, which leaves `createdBy` without a name
                // as the collections list shows the creator, the lookup is required
                resolveUsernames: searchForCollections,
            },
        };
    }

    /**
     * The nodes of the deepest level that is currently expanded in the tree, i.e. the level the
     * flat views should render when switching away from the tree.
     */
    private getDeepestExpandedTreeLevel(): Partial<Node>[] {
        const treeNodeService = this.collectionsWrapper?.treeNodeService;
        const renderedNodes = treeNodeService?.getCurrentData() ?? [];
        if (!renderedNodes.length) {
            return [];
        }
        const deepestLevel = Math.max(...renderedNodes.map((node) => node.level));
        const deepestNodes = renderedNodes
            .filter((node) => node.level === deepestLevel)
            .map((node) => node.item);
        // nothing is expanded: the top level only holds the (faked) group nodes, which cannot be
        // displayed as regular entries, so use their collections instead
        if (deepestLevel === 0) {
            return deepestNodes.flatMap(
                (group) => treeNodeService.getDataMap().get(group.ref.id) ?? [],
            );
        }
        return deepestNodes;
    }

    /**
     * Helper function to reset the selections of the node-entries-wrapper components.
     */
    private resetNodeEntriesSelections(): void {
        this.collectionsWrapper?.getSelection().clear();
        this.searchWrapper?.getSelection().clear();
        this.workspaceWrapper?.getSelection().clear();
    }

    /**
     * Opens the AddWithConnectorDialog for the picked connector. On confirm, a node is created in
     * the inbox, the connector edit window (pre-opened by the dialog as a user gesture) is
     * navigated to the connector URL, and the new node is emitted via applyNodeEmitted with
     * connectorId + window so consumers (e.g. submit-assignment) can poll for write-back.
     */
    private emitNodes(payload: {
        nodes: Node[];
        parent?: Node;
        connectorId?: string;
        window?: Window;
        created?: boolean;
        /**
         * the created nodes directly inside the parent (e.g. the folders of a folder upload, whose
         * files in `nodes` are nested). Announced as created instead of `nodes`, so views of the
         * parent show what was actually added to it.
         */
        createdTopLevel?: Node[];
    }): void {
        this.editorialSidebarService.applyNodeEmitted.emit(payload);
        this.option()?.optionConfig?.onNodesChoosen?.({
            nodes: payload.nodes,
            connectorId: payload.connectorId,
            window: payload.window,
        });
        if (this.option()?.optionConfig?.autoClose) {
            this.editorialSidebarService.close();
        }
        // Newly created nodes (upload, link, connector, LTI tool) are always placed in the inbox,
        // so a collection parent needs an explicit reference. Copied nodes (`created` unset) have
        // already been added by `copyNodes` and must not be added a second time.
        if (payload.created && this.parentIsCollection()) {
            this.addNodesToCollection(payload.nodes);
        } else if (payload.created) {
            // emit manually since addNodesToCollection will emit itself the added to collectionn nodes (no duplicates)
            this.localEventsService.nodesCreated.emit(payload.createdTopLevel ?? payload.nodes);
        }
    }

    /**
     * References nodes into the collection parent, folders are converted into child collections.
     * Deliberately runs after the `applyNodeEmitted` emission, so the collection page has flagged
     * the incoming nodes before the add triggers its reload.
     */
    /**
     * Shows the intermediate step to configure the conversion of the folders among the given nodes
     * into collections (see `applyFolderConversion`)
     */
    private async openFolderConversion(nodes: Node[], created: boolean): Promise<void> {
        this.folderConversion.set({ nodes, created });
        this.folderConversionInheritedPermissions.set([]);
        this.folderConversionInheritAccessDenied.set(false);
        this.currentStep.set(StepType.CONFIGURE_FOLDERS);
        if (!this.folderConversionInheritAvailable()) {
            this.folderConversionInherit.set(false);
            return;
        }
        try {
            const [permissions, login] = await Promise.all([
                firstValueFrom(this.nodeService.getPermissions(this.parent().ref.id)),
                firstValueFrom(this.authenticationService.observeLoginInfo()),
            ]);
            this.folderConversionInheritedPermissions.set(
                getInheritedPermissions(permissions, login?.authorityName),
            );
        } catch (e) {
            (e as ApiErrorResponse)?.preventDefault?.();
            this.folderConversionInheritAccessDenied.set(true);
        }
    }

    /** back to the selection, the folders are not converted */
    cancelFolderConversion(): void {
        this.folderConversion.set(null);
        this.currentStep.set(StepType.SELECT);
    }

    /** converts the pending folders into collections and references the remaining files */
    applyFolderConversion(): void {
        const { nodes, created } = this.folderConversion();
        this.folderConversion.set(null);
        this.currentStep.set(StepType.SELECT);
        // emit first, so the collection page flags the incoming nodes before the add reloads it.
        // Created nodes are added to the collection by `emitNodes` itself.
        this.emitNodes({ nodes, parent: this.parent(), created });
        if (!created) {
            this.addNodesToCollection(nodes);
            this.resetNodeEntriesSelections();
        }
    }

    private addNodesToCollection(nodes: Node[]): void {
        // folders (e.g. from a folder upload) are mirrored as child collections by the backend
        void this.createCollectionsFromFolders(
            nodes.filter((n) => this.isFolder(n)),
            this.folderConversionInherit(),
        );
        const objects = nodes.filter((n) => !this.isFolder(n));
        if (!objects.length) {
            return;
        }
        try {
            this.toast.showProgressSpinner();
            this.uiService.addToCollection(this.parent(), objects, false, () => {
                this.toast.closeProgressSpinner();
            });
        } catch (e) {
            console.error(e);
            this.toast.closeProgressSpinner();
        }
    }

    /** a regular (workspace) folder, i.e. not a collection */
    private isFolder(node: Partial<Node>): boolean {
        return (
            node?.type === RestConstants.CCM_TYPE_MAP &&
            !this.nodeHelperService.isNodeCollection(node as Node)
        );
    }

    /**
     * Converts the given (freshly created) folders into child collections of the collection
     * parent, including their sub folders and all contained objects as references
     */
    private async createCollectionsFromFolders(
        folders: Node[],
        inheritPermissions: boolean,
    ): Promise<void> {
        if (!folders.length) {
            return;
        }
        const parent = this.parent();
        this.toast.showProgressSpinner();
        try {
            let skippedRefs = 0;
            for (const folder of folders) {
                const response = await firstValueFrom(
                    this.apiCollectionService.createCollectionFromFolder({
                        repository: HOME_REPOSITORY,
                        sourceFolder: folder.ref.id,
                        // the collections root is not a real node, omitting the target creates
                        // level0 collections
                        targetCollection: parent.ref.id === ROOT ? undefined : parent.ref.id,
                        convertRoot: true,
                        inheritPermissions,
                    }),
                );
                skippedRefs +=
                    response?.entries?.filter(
                        (entry) => entry?.errorCode === 'NO_PUBLISH_PERMISSION',
                    )?.length ?? 0;
                if (response?.root) {
                    this.localEventsService.nodesCreated.emit([response.root]);
                }
            }
            if (skippedRefs > 0) {
                this.toast.toast('COLLECTIONS.TOAST.CREATED_FROM_FOLDER_NO_PUBLISH_PERMISSION', {
                    count: skippedRefs,
                });
            } else {
                this.toast.toast('COLLECTIONS.TOAST.CREATED_FROM_FOLDER');
            }
        } catch (error) {
            this.toast.error(error);
        } finally {
            this.toast.closeProgressSpinner();
            // reload the collection, also if only some of the folders could be converted
            this.localEventsService.nodesChanged.emit([parent]);
        }
    }

    async showCreateConnector(details: AddWithConnectorDialogData): Promise<void> {
        const dialogRef = await this.dialogs.openAddWithConnectorDialog(details);
        dialogRef.afterClosed().subscribe((result) => {
            if (result) {
                void this.createConnector(details.connector, result);
            }
        });
    }

    private async createConnector(
        connector: Connector,
        event: AddWithConnectorDialogResult,
    ): Promise<void> {
        const props = this.nodeHelperService.propertiesFromConnector(event);
        // the connector node is always created in the inbox — resolve it now, since the view may
        // not have needed (and thus not awaited) it
        const inboxNode = this.inboxNode() ?? (await firstValueFrom(this.inboxNode$));
        this.restNodeService
            .createNode(inboxNode.ref.id, RestConstants.CCM_TYPE_IO, [], props, false)
            .subscribe(
                (data) => {
                    void this.uiService.editConnector(data.node, {
                        type: event.type as any,
                        win: event.window,
                        data: event.data,
                        connectorType: connector,
                    });
                    this.emitNodes({
                        nodes: [data.node],
                        parent: this.parent(),
                        connectorId: connector.id,
                        created: true,
                        window: event.window,
                    });
                },
                (error: any) => {
                    event.window?.close();
                    this.nodeHelperService.handleNodeError(event.name, error);
                },
            );
    }

    /**
     * Opens the LTI tool create dialog and emits the created node(s) like a connector creation.
     */
    async showCreateLtiTool(tool: Tool): Promise<void> {
        const parent = this.uploadParent() ?? (await firstValueFrom(this.inboxNode$));
        const dialogRef = await this.dialogs.openCreateLtiToolDialog({ tool, parent });
        dialogRef.afterClosed().subscribe(async (result) => {
            if (!result) {
                return;
            }
            const nodes = await this.ltiToolOptionsService.createFromDialogResult(
                tool,
                result,
                () => parent,
            );
            if (nodes.length) {
                this.emitNodes({ nodes, parent: this.parent(), created: true });
            }
        });
    }

    protected readonly DEFAULT = DEFAULT;
    protected readonly InteractionType = InteractionType;
    protected readonly NodeEntriesDisplayType = NodeEntriesDisplayType;
    protected readonly Scope = Scope;
    protected readonly TabType = TabType;

    private async refreshData(tabType: TabType) {
        switch (tabType) {
            case TabType.SEARCH:
                await this.updateSearchDataSource();
                break;
            case TabType.METHODOLOGY:
                break;
            case TabType.COLLECTIONS:
                await this.updateCollectionsDataSource();
                break;
            case TabType.WORKSPACE:
                await this.updateWorkspaceDataSource();
                break;
            case TabType.UPLOAD:
                break;
        }
    }
}
