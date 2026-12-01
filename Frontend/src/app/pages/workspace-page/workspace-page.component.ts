import { trigger } from '@angular/animations';
import {
    AfterViewInit,
    ApplicationRef,
    Component,
    HostListener,
    inject,
    NgZone,
    OnDestroy,
    OnInit,
    viewChild,
    ViewChild,
    ChangeDetectionStrategy,
} from '@angular/core';
import { ActivatedRoute, Params, Router } from '@angular/router';
import { TranslateService } from '@ngx-translate/core';
import {
    ConfigService,
    HOME_REPOSITORY,
    MdsDefinition,
    MdsService,
    Node,
    NodeService,
    SessionStorageService,
    UserService,
} from 'ngx-edu-sharing-api';
import {
    ActionbarComponent,
    AppContainerService,
    CanDrop,
    ClipboardObject,
    CustomOptions,
    DragData,
    DropSource,
    DropTarget,
    LocalEventsService,
    NodeDataSource,
    NodeEntriesDisplayType,
    NodeRoot,
    TemporaryStorageService,
    TranslationsService,
    UIAnimation,
    UIConstants,
} from 'ngx-edu-sharing-ui';
import * as rxjs from 'rxjs';
import { BehaviorSubject, Observable, Subject } from 'rxjs';
import { delay, first, map, take, takeUntil } from 'rxjs/operators';
import {
    ConfigurationService,
    Connector,
    EventListener,
    Filetype,
    FrameEventsService,
    IamUser,
    NodeList,
    RestConnectorService,
    RestConnectorsService,
    RestConstants,
    RestNodeService,
    RestToolService,
    UIService,
} from '../../core-module/core.module';
import { Helper } from '../../core-module/rest/helper';
import { mapVCard, RestIamService } from '../../core-module/rest/services/rest-iam.service';
import { UIHelper } from '../../core-ui-module/ui-helper';
import { Closable } from '../../features/dialogs/card-dialog/card-dialog-config';
import { OK } from '../../features/dialogs/dialog-modules/generic-dialog/generic-dialog-data';
import { LoadingScreenService } from '../../main/loading-screen/loading-screen.service';
import { MainNavService } from '../../main/navigation/main-nav.service';
import {
    SearchEvent,
    SearchFieldService,
} from '../../main/navigation/search-field/search-field.service';
import { CardService } from '../../services/card.service';
import { NodeHelperService } from '../../services/node-helper.service';
import { Toast } from '../../services/toast';
import {
    BreadcrumbsDropHandler,
    BreadcrumbsService,
} from '../../shared/components/breadcrumbs/breadcrumbs.service';
import { WorkspaceExplorerComponent } from './explorer/explorer.component';
import { WorkspaceTreeComponent } from './tree/tree.component';
import { canDragDrop, canDropOnNode } from './workspace-utils';
import { WorkspaceService } from './workspace.service';
import { ThemeService } from '../../services/theme.service';
import { RecycleMainComponent } from './recycle/recycle.component';
import { DialogsService } from 'src/app/features/dialogs/dialogs.service';
import { OptionsHelperService } from '../../services/options-helper.service';
import { EditorialSidebarService } from '../../features/editorial-sidebar/editorial-sidebar.service';

type NodeWrapper = { node: Node };

@Component({
    selector: 'es-workspace-page',
    templateUrl: 'workspace-page.component.html',
    styleUrls: ['workspace-page.component.scss'],
    animations: [
        trigger('fade', UIAnimation.fade()),
        trigger('fadeFast', UIAnimation.fade(UIAnimation.ANIMATION_TIME_FAST)),
        trigger('overlay', UIAnimation.openOverlay(UIAnimation.ANIMATION_TIME_FAST)),
        trigger('fromLeft', UIAnimation.fromLeft()),
        trigger('fromRight', UIAnimation.fromRight()),
    ],
    providers: [OptionsHelperService],
    changeDetection: ChangeDetectionStrategy.Eager,
    standalone: false,
})
export class WorkspacePageComponent implements EventListener, OnInit, OnDestroy, AfterViewInit {
    private appContainer = inject(AppContainerService);
    private breadcrumbsService = inject(BreadcrumbsService);
    private card = inject(CardService);
    private config = inject(ConfigurationService);
    private connector = inject(RestConnectorService);
    private connectors = inject(RestConnectorsService);
    private dialogs = inject(DialogsService);
    private event = inject(FrameEventsService);
    private iam = inject(RestIamService);
    private loadingScreen = inject(LoadingScreenService);
    private localEvents = inject(LocalEventsService);
    private mainNavService = inject(MainNavService);
    private mds = inject(MdsService);
    private ngZone = inject(NgZone);
    private applicationRef = inject(ApplicationRef);
    private node = inject(RestNodeService);
    private nodeService = inject(NodeService);
    private nodeHelper = inject(NodeHelperService);
    private route = inject(ActivatedRoute);
    private router = inject(Router);
    private searchField = inject(SearchFieldService);
    private session = inject(SessionStorageService);
    private storage = inject(TemporaryStorageService);
    /** Cut/copied nodes; while not empty the bottom bar offers "paste". */
    readonly clipboard = this.storage.clipboard;
    /** Whether the clipboard-nodes overlay above the bottom bar is open. */
    clipboardOverlayOpen = false;
    private userService = inject(UserService);
    private toast = inject(Toast);
    private toolService = inject(RestToolService);
    private translate = inject(TranslateService);
    private translations = inject(TranslationsService);
    private configService = inject(ConfigService);
    private themeService = inject(ThemeService);
    private ui = inject(UIService);
    editorialSidebarService = inject(EditorialSidebarService);
    workspace = inject(WorkspaceService);

    private static VALID_ROOTS = ['MY_FILES', 'SHARED_FILES', 'WORKFLOW_RECEIVE', 'RECYCLE'];
    private static VALID_ROOTS_NODES = [
        RestConstants.USERHOME,
        '-shared_files-',
        '-workflow_receive-',
    ];
    readonly UIConstants = UIConstants;

    @ViewChild('explorer') explorer: WorkspaceExplorerComponent;

    @ViewChild(WorkspaceTreeComponent) treeComponent: WorkspaceTreeComponent;
    @ViewChild(RecycleMainComponent) recycleMainComponent: RecycleMainComponent;
    @ViewChild('actionbar') actionbarRef: ActionbarComponent;
    readonly selectionActionbar = viewChild<ActionbarComponent>('selectionActionbarRef');

    /** Currently selected nodes, mirrored from explorer for the selection bar/overlay. */
    selection: Node[] = [];
    /** Whether the selected-nodes overlay above the selection bar is open. */
    selectionOverlayOpen = false;

    cardHasOpenModals$: Observable<boolean>;
    sidebarParent: Node;
    private isRootFolder: boolean;
    private sharedFolders: Node[] = [];
    path: Node[] = [];
    private parameterNode: Node;
    root: NodeRoot = 'MY_FILES';

    showSelectRoot = false;

    private allowBinarySubject = new BehaviorSubject(true);
    /**
     * var to keep track of the tree position when scrolling
     */
    treeOffset = 0;
    get allowBinary() {
        return this.allowBinarySubject.value;
    }
    set allowBinary(value) {
        this.allowBinarySubject.next(value);
    }
    private createAllowedSubject = new BehaviorSubject<boolean | 'EMIT_EVENT'>(null);
    get createAllowed(): boolean | 'EMIT_EVENT' {
        return this.createAllowedSubject.value;
    }
    set createAllowed(value: boolean | 'EMIT_EVENT') {
        this.createAllowedSubject.next(value);
    }
    private currentFolderSubject = new BehaviorSubject<Node>(null);
    get currentFolder(): Node {
        return this.currentFolderSubject.value;
    }
    set currentFolder(value: Node) {
        this.currentFolderSubject.next(value);
    }
    private searchQuerySubject = new BehaviorSubject<{ node: Node; query: string }>(null);
    get searchQuery(): { node: Node; query: string } {
        return this.searchQuerySubject.value;
    }
    set searchQuery(value: { node: Node; query: string }) {
        this.searchQuerySubject.next(value);
    }

    globalProgress = false;
    editNodeDeleteOnCancel = false;
    notAllowedReason: string;
    user: IamUser;
    isSafe = false;
    isLoggedIn = false;
    addNodesToCollection: Node[];
    addNodesStream: Node[];
    variantNode: Node;
    mainnav = true;
    isBlocked = false;

    customOptions: CustomOptions = {
        useDefaultOptions: true,
    };

    toMeSharedToggle$ = new BehaviorSubject<boolean>(null);

    readonly dataSource = new NodeDataSource<Node>();
    private reurl: string;
    showLtiTools = false;
    private oldParams: Params;
    selectedNodeTree: string;
    contributorNode: Node;
    shareLinkNode: Node;
    displayType: NodeEntriesDisplayType = null;
    reorderDialog: boolean;
    private readonly destroyed$ = new Subject<void>();
    /** allow global/custom breadcrumbs (e.g. of extensions) to act as drop targets as well */
    private readonly breadcrumbsDropHandler: BreadcrumbsDropHandler = {
        canDropNodes: (dragData) => this.canDropOnBreadcrumb(dragData),
        dropElement: (target, source) => this.handleDropOnBreadcrumb({ target, source }),
    };
    private loadingTask = this.loadingScreen.addLoadingTask({ until: this.destroyed$ });

    constructor() {
        this.event.addListener(this, this.destroyed$);
        this.connector.setRoute(this.route, this.router);
        this.globalProgress = true;
        this.translations.waitForInit().subscribe(() => {
            void this.initialize();
            this.cardHasOpenModals$ = this.card.hasOpenModals.pipe(delay(0));
        });
    }

    ngOnInit(): void {
        this.breadcrumbsService.setDropHandler(this.breadcrumbsDropHandler);
        this.registerScroll();
        this.registerUpdateMainNav();
    }

    ngOnDestroy(): void {
        this.breadcrumbsService.clearDropHandler(this.breadcrumbsDropHandler);
        this.destroyed$.next();
        this.destroyed$.complete();
        // the clipboard is kept when leaving the workspace, it is also used by the collections page
        if (this.currentFolder) {
            this.storage.set(this.getLastLocationStorageId(), this.currentFolder.ref.id);
        }
    }

    @HostListener('window:beforeunload', ['$event'])
    beforeunloadHandler(event: any) {
        if (this.isSafe) {
            // not necessary anymore, stay in session on reload
            // low session times for safe in backend to provide session hijacking
            // this.connector.logout().toPromise();
        }
    }
    @HostListener('window:scroll')
    scrollDocument() {
        this.treeOffset = Math.min(15, window.scrollY);
    }

    private handleScroll(event: Event) {
        const scroll = this.appContainer.getScrollContainer().scrollTop;
        if (scroll > 0) {
            this.storage.set('workspace_scroll', scroll);
        }
    }

    onEvent(event: string, data: any): void {
        if (event === FrameEventsService.EVENT_REFRESH) {
            this.refresh();
        }
    }

    /**
     * Needs the following member variables to be initialized:
     * - isSafe
     * - isBlocked
     * - mainnav
     */
    private initMainNav(): void {
        this.mainNavService.setMainNavConfig({
            title: this.isSafe ? 'WORKSPACE.TITLE_SAFE' : 'WORKSPACE.TITLE',
            currentScope: this.isSafe ? 'safe' : 'workspace',
            create: {
                allowed: this.createAllowed,
                allowBinary: this.allowBinary,
                parent: this.currentFolder,
                folder: true,
            },
            onCreate: (nodes) => this.explorer.nodeEntries.addVirtualNodes(nodes),
            onCreateNotAllowed: () => this.createNotAllowed(),
            canOpen: this.mainnav,
        });
        if (!this.isBlocked) {
            const searchFieldInstance = this.searchField.enable(
                {
                    placeholder: this.isSafe ? 'WORKSPACE.SAFE_SEARCH' : 'WORKSPACE.SEARCH',
                },
                this.destroyed$,
            );
            searchFieldInstance.onSearchTriggered().subscribe((event) => this.doSearch(event));
            this.searchQuerySubject.subscribe((searchQuery) =>
                searchFieldInstance.setSearchString(searchQuery?.query),
            );
        } else {
            this.searchField.disable();
        }
    }

    private registerUpdateMainNav(): void {
        rxjs.combineLatest([
            this.createAllowedSubject,
            this.allowBinarySubject,
            this.currentFolderSubject,
        ]).subscribe(([createAllowed, allowBinary, currentFolder]) =>
            this.mainNavService.patchMainNavConfig({
                create: {
                    allowed: createAllowed,
                    allowBinary: allowBinary,
                    parent: currentFolder,
                    folder: true,
                },
            }),
        );
    }

    private registerScroll(): void {
        this.appContainer.registerScrollEvents(
            (event) => this.handleScroll(event),
            this.destroyed$,
        );
    }

    private editConnector(
        node: Node = null,
        type: Filetype = null,
        win: any = null,
        connectorType: Connector = null,
    ) {
        void this.ui.editConnector(this.getNodeList(node)[0], { type, win, connectorType });
    }

    async handleDrop(event: { target: DropTarget; source: DropSource<Node> }) {
        if (event.source.mode === 'copy' || event.source.mode === 'move') {
            let parent: Node;
            try {
                parent = (
                    await this.node
                        .getNodeMetadata(event.source.element?.[0]?.parent.id, [RestConstants.ALL])
                        .toPromise()
                ).node;
            } catch (e) {
                console.info(e);
            }
            const dialogRef = await this.dialogs.openCopyMoveDialog(
                parent,
                event.source,
                event.target,
            );
            dialogRef.afterClosed().subscribe((result) => {
                if (result === 'WORKSPACE.COPY_MOVE.MOVE') {
                    this.moveNode(event.target, event.source.element?.slice());
                } else if (result === 'WORKSPACE.COPY_MOVE.COPY') {
                    this.copyNode(event.target, event.source.element?.slice());
                }
            });
        }
        /*
        this.dialogTitle="WORKSPACE.DRAG_DROP_TITLE";
        this.dialogCancelable=true;
        this.dialogMessage="WORKSPACE.DRAG_DROP_MESSAGE";
        this.dialogMessageParameters={source:event.source.name,target:event.target.name};
        this.dialogButtons=[
          new DialogButton("WORKSPACE.DRAG_DROP_COPY",{ color: 'primary' },()=>this.copyNode(event.target,event.source)),
          new DialogButton("WORKSPACE.DRAG_DROP_MOVE",{ color: 'primary' },()=>this.moveNode(event.target,event.source)),
        ]
        */
    }

    handleDropOnBreadcrumb(event: { target: Node | 'HOME'; source: DropSource<Node> }) {
        if (event.target === 'HOME') {
            void this.handleDrop({ target: this.root, source: event.source });
        } else {
            void this.handleDrop(event as { target: Node; source: DropSource<Node> });
        }
    }

    canDropOnBreadcrumb = (dragData: DragData<'HOME' | Node>): CanDrop => {
        if (dragData.target === 'HOME') {
            if (this.root === 'MY_FILES') {
                return canDragDrop(dragData);
            } else {
                return { accept: false, denyExplicit: false };
            }
        } else {
            return canDropOnNode(dragData as DragData<Node>);
        }
    };

    private moveNode(target: DropTarget, source: Node[], position = 0) {
        this.globalProgress = true;
        if (position >= source.length) {
            this.finishMoveCopy(target, source, false);
            this.globalProgress = false;
            return;
        }
        this.node
            .moveNode((target as Node).ref?.id || RestConstants.USERHOME, source[position].ref.id)
            .subscribe(
                (data: { node: Node }) => {
                    this.moveNode(target, source, position + 1);
                },
                (error: any) => {
                    this.nodeHelper.handleNodeError(source[position].name, error);
                    source.splice(position, 1);
                    this.moveNode(target, source, position + 1);
                },
            );
    }

    private copyNode(target: DropTarget, source: Node[], position = 0, created: Node[] = []) {
        this.globalProgress = true;
        if (position >= source.length) {
            this.finishMoveCopy(target, source, true, created);
            this.globalProgress = false;
            return;
        }
        this.node
            .copyNode((target as Node).ref?.id || RestConstants.USERHOME, source[position].ref.id)
            .subscribe({
                next: (data: NodeWrapper) => {
                    if (data?.node) {
                        created.push(data.node);
                    }
                    this.copyNode(target, source, position + 1, created);
                },
                error: (error: any) => {
                    this.nodeHelper.handleNodeError(source[position].name, error);
                    source.splice(position, 1);
                    this.copyNode(target, source, position + 1, created);
                },
            });
    }

    private finishMoveCopy(
        target: DropTarget,
        source: Node[],
        copy: boolean,
        created: Node[] = [],
    ) {
        this.toast.closeProgressSpinner();
        const info: any = {
            to: (target as Node).name || this.translate.instant('WORKSPACE.MY_FILES'),
            count: source.length,
            mode: this.translate.instant('WORKSPACE.' + (copy ? 'PASTE_COPY' : 'PASTE_MOVE')),
        };
        if (source.length) {
            this.toast.toast('WORKSPACE.TOAST.PASTE_DRAG', info);
            this.emitMoveCopyEvents(target, source, copy, created);
        }
        this.globalProgress = false;
        this.refresh();
        this.treeComponent?.refresh();
    }

    /** Announces the new node locations so other views can update their source and target. */
    private emitMoveCopyEvents(target: DropTarget, source: Node[], copy: boolean, created: Node[]) {
        const targetNode = target as Node;
        if (!targetNode?.ref?.id) {
            return;
        }
        if (copy) {
            if (created.length) {
                this.localEvents.nodesCreated.emit(created);
            }
            this.localEvents.nodesChanged.emit([targetNode]);
        } else {
            this.localEvents.nodesMoved.emit({
                nodes: source,
                source: { ref: source[0]?.parent } as Node,
                target: targetNode,
            });
        }
    }

    private async initialize() {
        this.route.params
            .pipe(takeUntil(this.destroyed$))
            .subscribe((routeParams: Params) => this.handleParamsUpdate(routeParams));
        this.route.queryParams
            .pipe(takeUntil(this.destroyed$))
            .subscribe((params: Params) => this.handleQueryParamsUpdate(params));
    }

    private async initUser() {
        try {
            // wait until a valid user is present (issues after app login otherwise)
            this.user = await this.userService
                .observeCurrentUser()
                .pipe(first(notNull), map(mapVCard))
                .toPromise();
        } catch (e) {
            this.toast.error(e);
            return;
        }
    }

    private async handleParamsUpdate(routeParams: Params) {
        this.isSafe = routeParams.mode === 'safe';
        const login = await this.connector.isLoggedIn().toPromise();
        if (login.statusCode !== RestConstants.STATUS_CODE_OK) {
            this.ui.goToLogin();
            return;
        }
        let valid = true;
        if (!login.isValidLogin || login.isGuest) {
            valid = false;
        }
        this.isBlocked = !this.connector.hasToolPermissionInstant(
            RestConstants.TOOLPERMISSION_WORKSPACE,
        );
        if (this.isSafe && login.currentScope !== RestConstants.SAFE_SCOPE) {
            valid = false;
        }
        if (!this.isSafe && login.currentScope != null) {
            this.connector.logout().subscribe(
                () => {
                    this.goToLogin();
                },
                (error: any) => {
                    this.toast.error(error);
                    this.goToLogin();
                },
            );
            return;
        }
        if (!valid) {
            this.goToLogin();
            return;
        }
        await this.prepareActionbar();
        await this.initUser();
        this.loadFolders(this.user);
        this.initMainNav();

        this.connector.scope = this.isSafe ? RestConstants.SAFE_SCOPE : null;
        this.isLoggedIn = true;
        this.globalProgress = false;

        if (this.isSafe) {
            const config = await this.configService.observeConfig().pipe(take(1)).toPromise();
            // themeColors is a list discriminated by the `theme` attribute; prefer the entry for the
            // active mode, falling back to the light set.
            const dark = this.themeService.isDarkMode();
            const themeColors =
                config.themeColors?.find((c) =>
                    dark ? c.theme === 'dark' : !c.theme || c.theme === 'light',
                ) ?? config.themeColors?.find((c) => !c.theme || c.theme === 'light');
            if (themeColors?.colorSafe) {
                this.themeService.applyFromConfigColors(themeColors.colorSafe);
            }
        }
    }

    private handleQueryParamsUpdate(params: Params) {
        let needsUpdate = false;
        if (this.oldParams) {
            for (const key of Object.keys(this.oldParams).concat(Object.keys(params))) {
                if (params[key] === this.oldParams[key]) {
                    continue;
                }
                if (key === UIConstants.QUERY_PARAM_LIST_VIEW_TYPE || key === 'nodeStore') {
                    continue;
                } else if (['page', 'pageSize'].includes(key)) {
                    // Handled by `NodeEntriesComponent`.
                    continue;
                }
                needsUpdate = true;
            }
        } else {
            needsUpdate = true;
        }
        if (params.displayType != null) {
            this.setDisplayType(
                parseInt(params[UIConstants.QUERY_PARAM_LIST_VIEW_TYPE], 10),
                false,
            );
        } else {
            this.setDisplayType(
                this.config.instant(
                    'workspaceViewType',
                    NodeEntriesDisplayType.Table,
                ) as NodeEntriesDisplayType,
                false,
            );
        }
        if (params.root && WorkspacePageComponent.VALID_ROOTS.indexOf(params.root) !== -1) {
            this.root = params.root;
        } else {
            this.root = 'MY_FILES';
        }
        if (params.reurl) {
            this.reurl = params.reurl;
        }
        this.mainnav = params.mainnav === 'false' ? false : true;

        if (params.file && params.file !== this.oldParams?.file) {
            void this.showNodeInCurrentFolder(params.file);
        }

        if (!needsUpdate) {
            return;
        }
        this.createAllowed = this.root === 'MY_FILES';
        let lastLocation = this.storage.pop(this.getLastLocationStorageId(), null);
        if (this.isSafe) {
            // clear lastLocation, this is another folder than the safe
            lastLocation = null;
        }
        if (!params.id && !params.query && lastLocation) {
            this.openDirectory(lastLocation, { replaceUrl: true });
        } else {
            void this.openDirectoryFromRoute(params);
        }
        if (params.showAlpha) {
            this.showAlpha();
        }
        this.oldParams = params;
    }

    private async showNodeInCurrentFolder(id: string) {
        // TODO: Consider moving this to `NodeDataSource`.
        await UIHelper.waitForComponent(this.ngZone, this, 'explorer').pipe(first()).toPromise();
        const visibleNodes = await this.explorer.dataSource
            .connect()
            .pipe(first((data) => data?.length > 1))
            .toPromise();
        let node = visibleNodes.find((node) => node.ref.id === id);
        if (!node) {
            ({ node } = await this.node.getNodeMetadata(id, [RestConstants.ALL]).toPromise());
            if (node.parent?.id === this.currentFolder?.ref.id) {
                this.explorer.dataSource.appendData([node], 'before');
                // FIXME: The appended node will show up a second time when loading more data.
            } else {
                this.toast.error(null, 'WORKSPACE.TOAST.ELEMENT_NOT_IN_FOLDER');
                return;
            }
        }
        this.setSelection([node]);
        this.parameterNode = node;
        this.workspace.nodeSidebar = node;
        this.workspace.nodeSidebarChange.emit(node);
    }

    resetWorkspace() {
        if (this.workspace.nodeSidebar && this.parameterNode) {
            this.setSelection([this.parameterNode]);
        }
    }

    doSearch(event: SearchEvent) {
        const id = this.currentFolder
            ? this.currentFolder.ref.id
            : this.searchQuery && this.searchQuery.node
            ? this.searchQuery.node.ref.id
            : null;
        void this.routeTo(this.root, id, event.searchString);
        if (!event.cleared) {
            this.ui.hideKeyboardIfMobile();
        }
    }

    private doSearchFromRoute(params: any, node: Node | any) {
        node = this.isRootFolder ? null : node;
        this.searchQuery = {
            query: params.query,
            node,
        };
        if (node == null && this.root !== 'RECYCLE') {
            this.root = 'ALL_FILES';
        }
        this.createAllowed = 'EMIT_EVENT';
        this.notAllowedReason = 'WORKSPACE.CREATE_REASON.SEARCH';
        this.path = [];
        this.breadcrumbsService.setNodePath(this.path);
        this.setSelection([]);
    }

    private displayNode(event: Node) {
        const list = this.getNodeList(event);
        if (list[0].isDirectory || list[0].type === RestConstants.SYS_TYPE_CONTAINER) {
            if (list[0].collection) {
                this.ui.goToCollection(list[0]);
            } else {
                this.openDirectory(list[0].ref.id);
            }
        } else {
            /*
            this.nodeDisplayed = event;
            this.nodeDisplayedVersion = event.version;
            */
            this.storage.set(
                TemporaryStorageService.NODE_RENDER_PARAMETER_DATA_SOURCE,
                this.dataSource,
            );
            void this.router.navigate(
                [
                    UIConstants.ROUTER_PREFIX + 'render',
                    list[0].ref.id,
                    // list[0].content.version ? list[0].content.version : '',
                ],
                {
                    state: {
                        scope: 'workspace',
                    },
                },
            );
        }
    }

    // returns either the passed node as list, or the current selection if the passed node is invalid (actionbar)
    private getNodeList(node: Node): Node[] {
        if (Array.isArray(node)) {
            return node;
        }
        let nodes = [node];
        if (node == null) {
            nodes = this.explorer.nodeEntries.getSelection().selected;
        }
        return nodes;
    }

    private loadFolders(user: IamUser) {
        for (const folder of user.person.sharedFolders) {
            this.node
                .getNodeMetadata(folder.id)
                .subscribe((node: NodeWrapper) => this.sharedFolders.push(node.node));
        }
    }

    setRoot(root: NodeRoot) {
        this.root = root;
        this.searchQuery = null;
        // The selection belongs to the previous view; reset it so the bottom bar/overlay don't carry
        // a stale selection across the explorer/recycle switch.
        this.selection = [];
        this.selectionOverlayOpen = false;
        void this.routeTo(root, null, null);
        this.actionbarRef.invalidate();
    }

    setSelection(nodes: Node[]) {
        this.explorer?.nodeEntries.getSelection().clear();
        this.explorer?.nodeEntries.getSelection().select(...nodes);
        this.setFixMobileNav();
    }

    private setFixMobileNav() {
        this.mainNavService
            .getMainNav()
            .setFixMobileElements(this.explorer?.nodeEntries.getSelection().selected?.length > 0);
    }

    private closeMetadata() {
        this.workspace.nodeSidebar = null;
        this.workspace.nodeSidebarChange.emit(null);
    }

    private openDirectory(id: string, { replaceUrl = false } = {}) {
        void this.routeTo(this.root, id, null, { replaceUrl });
    }

    searchGlobal(query: string) {
        void this.routeTo('MY_FILES', null, query);
    }

    private async openDirectoryFromRoute(params: any = null) {
        let id = params?.id;
        this.closeMetadata();

        this.toMeSharedToggle$.next(
            await this.session.get(
                'toMeSharedGroup',
                this.config.instant('workspaceSharedToMeDefaultAll', false),
            ),
        );

        if (!id) {
            this.path = [];
            this.breadcrumbsService.setNodePath(this.path);
            id = await this.getRootFolderInternalId();
            if (this.root === 'RECYCLE') {
                this.createAllowed = false;
                // GlobalContainerComponent.finishPreloading();
                // return;
            }
        } else {
            this.selectedNodeTree = id;
            if (id === RestConstants.USERHOME) {
                this.selectedNodeTree = null;
                this.path = [];
                this.breadcrumbsService.setNodePath(this.path);
            } else {
                this.nodeService
                    .getParents(id, {
                        fullPath: false,
                        // always try to resolve to the top
                        ignoreAccessError: true,
                    })
                    .subscribe(
                        (data: NodeList) => {
                            if (this.root === 'RECYCLE') {
                                this.path = [];
                                this.breadcrumbsService.setNodePath(this.path);
                                this.createAllowed = false;
                            } else {
                                this.path = data.nodes.reverse();
                                this.breadcrumbsService.setNodePath(this.path);
                            }
                            this.selectedNodeTree = null;
                        },
                        (error: any) => {
                            // no access to full path, try to "fake" current folder
                            if (
                                error.status === RestConstants.HTTP_FORBIDDEN &&
                                this.currentFolder
                            ) {
                                this.path = [this.currentFolder];
                            } else {
                                this.path = [];
                            }
                            this.selectedNodeTree = null;
                            this.breadcrumbsService.setNodePath(this.path);
                        },
                    );
            }
        }
        if (this.currentFolder?.ref.id !== id) {
            this.currentFolder = null;
        }
        this.allowBinary = true;
        const root = !id || WorkspacePageComponent.VALID_ROOTS_NODES.indexOf(id) !== -1;
        if (!root) {
            this.isRootFolder = false;
            this.node.getNodeMetadata(id).subscribe(
                (data: NodeWrapper) => {
                    this.mds
                        .getMetadataSet({
                            repository: HOME_REPOSITORY,
                            metadataSet: data.node.metadataset
                                ? data.node.metadataset
                                : RestConstants.DEFAULT,
                        })
                        .subscribe((mds: MdsDefinition) => {
                            if (mds.create) {
                                this.allowBinary = !mds.create.onlyMetadata;
                                if (!this.allowBinary) {
                                }
                            }
                        });
                    this.updateNodeByParams(params, data.node);
                    this.createAllowed =
                        !this.searchQuery &&
                        this.nodeHelper.getNodesRight(
                            [data.node],
                            RestConstants.ACCESS_ADD_CHILDREN,
                        )
                            ? true
                            : 'EMIT_EVENT';
                    this.notAllowedReason = 'WORKSPACE.CREATE_REASON.PERMISSIONS';
                    this.recoverScrollposition();
                },
                (error: any) => {
                    this.updateNodeByParams(params, { ref: { id } });
                },
            );
        } else {
            this.isRootFolder = true;
            if (
                id === '-my_shared_files-' ||
                id === '-to_me_shared_files_personal-' ||
                id === '-to_me_shared_files-'
            ) {
                this.isRootFolder = false;
            }
            if (id === RestConstants.USERHOME) {
                this.createAllowed = true;
            } else if (this.root === 'RECYCLE') {
                this.createAllowed = false;
            } else {
                this.createAllowed = 'EMIT_EVENT';
                this.notAllowedReason = 'WORKSPACE.CREATE_REASON.VIRTUAL';
            }
            const node: Node | any = {
                ref: {
                    repo: HOME_REPOSITORY,
                    id,
                },
                name: this.translate.instant('WORKSPACE.' + this.root),
            };
            if (this.root === 'MY_FILES') {
                node.access = [RestConstants.ACCESS_ADD_CHILDREN];
            }
            this.updateNodeByParams(params, node);
        }
    }

    openNode(node: Node, useConnector = true) {
        if (this.nodeHelper.isSavedSearchObject(node)) {
            UIHelper.routeToSearchNode(this.router, null, node);
        } else if (RestToolService.isLtiObject(node)) {
            this.toolService.openLtiObject(node);
        } else if (useConnector && this.connectors.connectorSupportsEdit(node)) {
            this.editConnector(node);
        } else {
            this.displayNode(node);
        }
    }

    openBreadcrumb(position: number) {
        this.searchQuery = null;
        if (position > 0) {
            // handled automatically via routing
        } else {
            // TODO: handle with homeRouterLink if possible.
            if (
                UIService.evaluateMediaQuery(
                    UIConstants.MEDIA_QUERY_MAX_WIDTH,
                    UIConstants.MOBILE_TAB_SWITCH_WIDTH,
                )
            ) {
                this.showSelectRoot = true;
            } else {
                void this.routeTo(this.root);
            }
        }
    }

    private refresh(refreshPath = true, nodes: Node[] = null) {
        // only refresh properties in this case
        if (nodes && nodes.length) {
            this.updateNodes(nodes);
            return;
        }
        const search = this.searchQuery;
        this.searchQuery = null;
        // `currentFolder` is deliberately kept: setting it to null and back only served to
        // re-render, but it makes the explorer drop its node in between. A `load()` arriving while
        // the node is null is silently discarded, which leaves the list empty (see
        // `WorkspaceExplorerComponent.load` / `setNode`).
        const path = this.path;
        if (refreshPath) {
            this.path = [];
            this.breadcrumbsService.setNodePath(this.path);
        }
        setTimeout(() => {
            this.path = path;
            this.breadcrumbsService.setNodePath(this.path);
            this.searchQuery = search;
            this.applicationRef.tick();
            this.explorer.load({
                offset: 0,
                reset: true,
            });
        });
    }

    private async routeTo(
        root: string,
        node: string = null,
        search: string = null,
        { replaceUrl = false } = {},
    ) {
        const params = await UIHelper.getCommonParameters(this.route).toPromise();
        params.root = root;
        params.id = node;
        params.query = search;
        params.mainnav = this.mainnav;
        // tslint:disable-next-line:triple-equals
        if (this.displayType !== null) {
            params.displayType = this.displayType;
        }
        void this.router
            .navigate(['./'], { queryParams: params, relativeTo: this.route, replaceUrl })
            .then((result: boolean) => {
                if (!result) {
                    this.refresh(false);
                }
            });
    }

    private showAlpha() {
        void this.dialogs.openGenericDialog({
            title: 'WORKSPACE.ALPHA_TITLE',
            message: 'WORKSPACE.ALPHA_MESSAGE',
            buttons: OK,
            closable: Closable.Disabled,
        });
    }

    private addToCollection(node: Node) {
        const nodes = this.getNodeList(node);
        this.addNodesToCollection = nodes;
    }
    private addToStream(node: Node) {
        const nodes = this.getNodeList(node);
        this.addNodesStream = nodes;
    }
    private createVariant(node: Node) {
        const nodes = this.getNodeList(node);
        this.variantNode = nodes[0];
    }

    private goToLogin() {
        this.ui.goToLogin(this.isSafe ? RestConstants.SAFE_SCOPE : '');
    }

    getRootFolderId() {
        if (this.root === 'MY_FILES') {
            return RestConstants.USERHOME;
        }
        if (this.root === 'SHARED_FILES') {
            return RestConstants.SHARED_FILES;
        }
        if (this.root === 'WORKFLOW_RECEIVE') {
            return RestConstants.WORKFLOW_RECEIVE;
        }
        return '';
    }

    async getRootFolderInternalId() {
        return this.getRootFolderId();
    }

    listLTI() {
        this.showLtiTools = true;
    }

    private recoverScrollposition() {
        window.scrollTo(0, this.storage.get('workspace_scroll', 0));
    }

    private applyNode(node: Node, force = false) {
        /*if(node.isDirectory && !force){
            this.dialogTitle='WORKSPACE.APPLY_NODE.DIRECTORY_TITLE';
            this.dialogCancelable=true;
            this.dialogMessage='WORKSPACE.APPLY_NODE.DIRECTORY_MESSAGE';
            this.dialogMessageParameters={name:node.name};
            this.dialogButtons=DialogButton.getYesNo(()=>{
                this.dialogTitle=null;
            },()=>{
                this.dialogTitle=null;
                this.applyNode(node,true);
            });
            return;
        }*/
        this.nodeHelper.addNodeToLms(node, this.reurl);
    }

    private updateNodeByParams(params: any, node: Node | any) {
        if (!this.loadingTask.isDone) {
            this.loadingTask.done();
        }
        if (params?.query) {
            this.doSearchFromRoute(params, node);
        } else {
            this.searchQuery = null;
            this.currentFolder = node;
            this.event.broadcastEvent(
                FrameEventsService.EVENT_NODE_FOLDER_OPENED,
                this.currentFolder,
            );
        }
    }

    private canPasteInCurrentLocation() {
        const clip = this.storage.get(
            TemporaryStorageService.WORKSPACE_CLIPBOARD,
        ) as ClipboardObject;
        return (
            this.currentFolder &&
            !this.searchQuery &&
            clip &&
            (!clip.sourceNode ||
                clip.sourceNode.ref.id !== this.currentFolder.ref.id ||
                clip.copy) &&
            this.createAllowed
        );
    }

    private updateNodes(nodes: Node[]) {
        for (let node of this.dataSource.getData()) {
            const hit = nodes.filter((n) => n.ref.id === node.ref.id);
            if (hit && hit.length === 1) {
                Helper.copyObjectProperties(node, hit[0]);
            }
        }
    }

    async prepareActionbar() {
        this.toMeSharedToggle$.next(
            await this.session.get(
                'toMeSharedGroup',
                this.config.instant('workspaceSharedToMeDefaultAll', false),
            ),
        );
        this.customOptions.addOptions = [];
    }

    private getLastLocationStorageId() {
        return (
            TemporaryStorageService.WORKSPACE_LAST_LOCATION +
            (this.isSafe ? RestConstants.SAFE_SCOPE : '')
        );
    }

    onSelectionChanged(nodes: Node[]) {
        this.selection = nodes;
        if (!nodes.length) {
            // The bottom bar switches to the clipboard (or disappears); a later selection starts
            // with its panel closed.
            this.selectionOverlayOpen = false;
        }
    }

    /**
     * Sets the open state of the panel the bottom bar currently shows: the selection's or, without
     * a selection, the clipboard's.
     */
    setBarPanelOpen(open: boolean) {
        if (this.selection.length) {
            this.selectionOverlayOpen = open;
        } else {
            this.clipboardOverlayOpen = open;
        }
    }

    /** The node list backing the current view (explorer or recycle) — source of the selection. */
    private get activeList() {
        return this.root === 'RECYCLE'
            ? this.recycleMainComponent?.list
            : this.explorer?.nodeEntries;
    }

    /** Columns of the current view, used by the selection overlay. */
    get selectionColumns() {
        return this.root === 'RECYCLE'
            ? this.recycleMainComponent?.columns
            : this.explorer?.columns;
    }

    /** Display type of the current view, used by the selection overlay (recycle is always a table). */
    get selectionDisplayType() {
        return this.root === 'RECYCLE' ? NodeEntriesDisplayType.Table : this.displayType;
    }

    /** Whether the bottom bar is shown without a selection, to offer pasting the clipboard. */
    showClipboardBar(): boolean {
        return this.isLoggedIn && this.root !== 'RECYCLE' && !!this.clipboard()?.nodes?.length;
    }

    clearClipboard() {
        this.storage.remove(TemporaryStorageService.WORKSPACE_CLIPBOARD);
        this.clipboardOverlayOpen = false;
    }

    removeFromClipboard(node: Node) {
        this.storage.removeFromClipboard(node);
    }

    clearSelection() {
        this.activeList?.getSelection().clear();
        this.selection = [];
        this.selectionOverlayOpen = false;
    }

    deselectNode(node: Node) {
        this.activeList?.getSelection().deselect(node);
    }

    setDisplayType(displayType: NodeEntriesDisplayType, refreshRoute = true) {
        if (this.displayType === displayType) {
            return;
        }
        this.displayType = displayType;
        if (refreshRoute) {
            void this.router.navigate(['./'], {
                relativeTo: this.route,
                replaceUrl: true,
                queryParamsHandling: 'merge',
                queryParams: {
                    [UIConstants.QUERY_PARAM_LIST_VIEW_TYPE]: displayType,
                },
            });
        }
    }

    async createNotAllowed() {
        const dialogRef = await this.dialogs.openGenericDialog({
            title: 'WORKSPACE.CREATE_REASON.TITLE',
            message:
                (await this.translate.get(this.notAllowedReason).toPromise()) +
                '\n' +
                (await this.translate.get('WORKSPACE.CREATE_REASON.GENERAL').toPromise()),
            buttons: [
                {
                    label: 'WORKSPACE.GO_TO_HOME',
                    config: { color: 'primary', position: 'opposite' },
                },
                { label: 'CLOSE', config: { color: 'standard' } },
            ],
        });
        dialogRef.afterClosed().subscribe((response) => {
            if (response === 'WORKSPACE.GO_TO_HOME') {
                this.openDirectory(RestConstants.USERHOME);
            }
        });
    }

    onDeleteNodes(nodes: Node[]): void {
        void this.dialogs.openDeleteNodesDialog({ nodes });
        // this.mainNavService.getDialogs().nodeDelete = nodes;
    }

    protected getRootFolder(): Node {
        if (this.root === 'MY_FILES') {
            return {
                ref: {
                    repo: HOME_REPOSITORY,
                    id: RestConstants.USERHOME,
                    isHomeRepo: true,
                },
                type: RestConstants.CCM_TYPE_MAP,
            } as Node;
        }
        return null;
    }

    ngAfterViewInit(): void {
        this.explorer?.node$.pipe(takeUntil(this.destroyed$)).subscribe((node) => {
            this.sidebarParent = node || this.getRootFolder();
        });
    }
}

function notNull<T>(value?: T): boolean {
    return value !== undefined && value !== null;
}
