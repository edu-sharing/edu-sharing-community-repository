import {
    afterNextRender,
    Component,
    computed,
    effect,
    ElementRef,
    EventEmitter,
    inject,
    Injector,
    input,
    OnChanges,
    OnDestroy,
    OnInit,
    Output,
    signal,
    SimpleChanges,
    TemplateRef,
    viewChild,
    ViewChild,
    ChangeDetectionStrategy,
} from '@angular/core';
import { Node, NodeService, RestConstants, ROOT, ScopesService } from 'ngx-edu-sharing-api';
import { RestHelper } from '../../core-module/rest/rest-helper';
import {
    Constrain,
    CustomOptions,
    DefaultGroups,
    ElementType,
    HideMode,
    NodeHelperService,
    NodesRightMode,
    OptionItem,
    OptionsHelperDataService,
    Target,
    UIAnimation,
    UIConstants,
    UIService,
} from 'ngx-edu-sharing-ui';
import { BehaviorSubject, firstValueFrom, Subject } from 'rxjs';
import { EditorialSidebarService } from './editorial-sidebar.service';
import { LoadingScreenService } from '../../main/loading-screen/loading-screen.service';
import { provideReusableOptionsHelperData } from '../../services/options-helper-data.provider';
import { trigger } from '@angular/animations';
import { BreakpointObserver } from '@angular/cdk/layout';
import { hasModifierKey } from '@angular/cdk/keycodes';
import { EdgeToggleComponent } from '../../shared/components/edge-toggle/edge-toggle.component';
import { toSignal } from '@angular/core/rxjs-interop';
import { map } from 'rxjs/operators';
import { NodesSelectorConfig } from '../../pages/editorial-page/nodes-selector/nodes-selector.component';
import {
    EditCollectionConfig,
    Step,
} from './create-collection-sidebar/create-collection-sidebar.component';
import { CollectionCompendiumService } from '../collection-compendium/collection-compendium.service';
import { CardDialogRef } from '../dialogs/card-dialog/card-dialog-ref';
import { DialogsService } from '../dialogs/dialogs.service';
import {
    AssignmentConfig,
    SubmissionConfig,
} from '../../pages/editorial-page/submission-sidebar/submission-sidebar.component';
import { EditorMode } from '../mds/types/types';
import { MatIconButton } from '@angular/material/button';
import { MatSidenav } from '@angular/material/sidenav';
import { ScopeEditorialService } from '../scopes/scope-editorial.service';

export type PrimaryMode = 'activity' | 'share' | 'assignment' | 'suggestions' | 'scope';
export type MainComponentType =
    | 'manageAssignment'
    | 'assignmentSubmission'
    | 'submitAssignment'
    | 'scopeSettings';

export type SidebarContext = PrimaryMode | 'collections' | 'workspace' | 'search' | 'render';
/**
 * How an option relates to the list selection. `none` is dropped as soon as anything is selected,
 * `single`/`multi` while the selection no longer fits, and `any` survives every selection change —
 * for an option that is about the current context rather than about what is selected.
 */
export type SelectionMode = 'none' | 'single' | 'multi' | 'any';

export type EditorialSidebarOptionDescriptor = {
    selectionMode: SelectionMode;
};

/** options that are about the collection the sidebar currently belongs to */
const COLLECTION_BOUND_OPTIONS: EditorialSidebarOption[] = [
    'COLLECTION_INFO',
    'COLLECTION_USAGE',
    'SHARE_COLLECTION',
    'EDIT_COLLECTION_MENU',
    'COLLECTION_COMPENDIUM',
];

/** the options that are offered on the page of `EDIT_COLLECTION_MENU` */
const EDIT_COLLECTION_MENU_ENTRIES = [
    'EDITORIAL.OPTIONS.COLLECTION_EDIT_DESIGN',
    'EDITORIAL.OPTIONS.COLLECTION_EDIT_CONFIGURE',
    'EDITORIAL.OPTIONS.COLLECTION_SHARE',
];
/** the entries of `EDIT_COLLECTION_MENU` that the overview offers as well */
const OVERVIEW_EDIT_COLLECTION_MENU_ENTRIES = ['EDITORIAL.OPTIONS.COLLECTION_SHARE'];

export const EDITORIAL_SIDEBAR_OPTIONS = {
    VERSION_MANAGEMENT: { selectionMode: 'single' },
    VIEWS_AND_USAGE: { selectionMode: 'multi' },
    SHARE_QR: { selectionMode: 'single' },
    PREVIEW: { selectionMode: 'single' },
    /** sort into from right to left (i.e. also create or upload) */
    SORT_INTO: { selectionMode: 'none' },
    /** manage content is sort into from left to right ("Einsortieren") */
    MANAGE_CONTENT: { selectionMode: 'multi' },
    /** entry step to either create a new collection or copy an existing one to this location */
    ADD_COLLECTION: { selectionMode: 'none' },
    /** form to create a new collection, reached from the "add collection" step or the create menu */
    CREATE_COLLECTION: { selectionMode: 'none' },
    /** the same form for a collection that exists; it is about that collection, not the selection */
    EDIT_COLLECTION: { selectionMode: 'any' },
    /** page that offers to design, configure or share the collection that is shown as `parent` */
    EDIT_COLLECTION_MENU: { selectionMode: 'any' },
    /** the views and usages of the collection that is shown as `parent` */
    COLLECTION_USAGE: { selectionMode: 'any' },
    /** gives others access to the collection that is shown as `parent` */
    SHARE_COLLECTION: { selectionMode: 'any' },
    /** general information about the collection that is shown as `parent` */
    COLLECTION_INFO: { selectionMode: 'any' },
    /** the compendial text and its question/answer pairs of the collection shown as `parent` */
    COLLECTION_COMPENDIUM: { selectionMode: 'any' },
    MANAGE_SUBMISSION: { selectionMode: 'single' },
    VIEW_ASSIGNMENT: { selectionMode: 'single' },
    /** editorial changes inside the active scope (single node, selection or all hits via bulk) */
    SCOPE_EDITORIAL: { selectionMode: 'multi' },
} as const satisfies Record<string, EditorialSidebarOptionDescriptor>;

/**
 * One of the sidebar's own options, or the id of an option another module registered via
 * `EditorialSidebarService.registerCustomOption`. `string & {}` keeps the autocomplete for the
 * built-in ones while allowing any registered id.
 */
export type EditorialSidebarOption = keyof typeof EDITORIAL_SIDEBAR_OPTIONS | (string & {});

export type PreviewConfig = {
    /** override the editorMode of the embedded mds-editor-wrapper. Default: 'viewer'. */
    editorMode?: EditorMode;
    /** override the groupId of the embedded mds-editor-wrapper. Default: 'preview_sidebar'. */
    groupId?: string;
    /** custom options for the actionbar of the embedded preview. */
    customOptions?: CustomOptions;
    /**
     * offer the link to the full view of the node. Default: true. Switch it off where that view is
     * not reachable, e.g. for a recipient of a link share.
     */
    showAllDetails?: boolean;
};
export type OptionConfig =
    | NodesSelectorConfig
    | SubmissionConfig
    | AssignmentConfig
    | PreviewConfig
    | EditCollectionConfig;
export type OptionState<T extends OptionConfig> = {
    option: EditorialSidebarOption;
    /**
     * custom title to show in sidebar
     */
    title?: string;
    /**
     * any valid option config, varies for the selected option
     */
    optionConfig?: T;
    /**
     * when true, do not allow to navigate back to the overview of all actions
     */
    trap: boolean;
    /**
     * the page the header's back arrow returns to instead of the overview, for an option that was
     * reached from another option
     */
    backTo?: OptionState<OptionConfig>;
};
/** running counter so every instance's generated ids are document-unique */
let nextInstanceId = 0;

@Component({
    selector: 'es-editorial-sidebar',
    templateUrl: 'editorial-sidebar.component.html',
    styleUrls: ['editorial-sidebar.component.scss'],
    standalone: false,
    providers: [provideReusableOptionsHelperData()],
    animations: [trigger('overlay', UIAnimation.openOverlay())],
    changeDetection: ChangeDetectionStrategy.Eager,
    host: {
        '[class.fullscreen]': 'editorialSidebarService.fullscreenActive()',
        '(keydown.escape)': 'onEscape($any($event))',
    },
})
export class EditorialSidebarComponent implements OnInit, OnChanges, OnDestroy {
    private dialogs = inject(DialogsService);
    private uiService = inject(UIService);
    private nodeHelperService = inject(NodeHelperService);
    private nodeService = inject(NodeService);
    editorialSidebarService = inject(EditorialSidebarService);
    private scopesService = inject(ScopesService);
    private elementRef = inject<ElementRef<HTMLElement>>(ElementRef);
    private optionsHelperDataService = inject(OptionsHelperDataService);
    private breakpointObserver = inject(BreakpointObserver);
    /** the sidenav of the page that hosts the sidebar, if there is one */
    private readonly sidenav = inject(MatSidenav, { optional: true });
    private loadingScreenService = inject(LoadingScreenService);
    private readonly compendiumService = inject(CollectionCompendiumService);
    /** hide the toggle tab while the global loading screen covers the app */
    readonly isLoading = toSignal(this.loadingScreenService.observeIsLoading(), {
        initialValue: true,
    });

    /** true on desktop; below 900px ($mobileSidebarModal) the sidebar is a full-screen overlay */
    readonly isDesktop = toSignal(
        this.breakpointObserver.observe(['(max-width: 900px)']).pipe(map((r) => !r.matches)),
        { initialValue: true },
    );

    readonly ROUTER_PREFIX = UIConstants.ROUTER_PREFIX;
    parent = input<Node>();
    /**
     * The collection the collection information describes: a collection selected in a list, else
     * the `parent`.
     */
    readonly collectionInfoTarget = computed(
        () =>
            (this.editorialSidebarService
                .nodes()
                ?.find((node) => (node as Node).mediatype === 'collection') as Node) ??
            this.parent(),
    );
    /**
     * current main component (only for editorial page context)
     */
    component = input<MainComponentType>();
    primaryMode = input.required<SidebarContext>();
    enabledOption = signal<OptionState<unknown>>(null);
    isModal = input<boolean>(false);
    /**
     * Whether to render the edge tab that opens and closes the sidebar. Hosts that offer their own
     * way in — a launcher button, a menu entry — turn it off.
     */
    showEdgeToggle = input<boolean>(true);
    /**
     * Rendered above the option list. Lets a host introduce its options with something of its own —
     * an illustration, a hint — without the sidebar knowing what that is.
     */
    optionsHeaderTemplate = input<TemplateRef<unknown>>();
    /**
     * Built-in options that are not offered here, by their key in `EDITORIAL_SIDEBAR_OPTIONS`.
     * For a host whose own options already cover the same job.
     */
    hiddenOptions = input<EditorialSidebarOption[]>([]);

    //@Output() closeTrigger = new EventEmitter<void>();
    @ViewChild('content', { static: true }) dialogContent: TemplateRef<unknown>;

    private readonly destroyed = new Subject<void>();
    /** prefix of every id this instance generates */
    readonly instanceId = `editorial-sidebar-${nextInstanceId++}`;
    /** id of the title heading; names the panel's landmark via `aria-labelledby` */
    readonly titleId = `${this.instanceId}-title`;
    private readonly injector = inject(Injector);
    /** only rendered while an escapable sub-view is open */
    private readonly backButton = viewChild<MatIconButton>('backButtonRef');
    /** the tab that opens/closes this panel; see `esFocusOnOpen` on `.sidebar-wrapper` */
    readonly edgeToggle = viewChild<EdgeToggleComponent>('edgeToggleRef');
    /** bound once for referential stability across change-detection runs */
    readonly edgeToggleReturnFocus = (): HTMLElement | null =>
        this.edgeToggle()?.tabElement() ?? null;
    readonly title = computed(
        () =>
            this.editorialSidebarService.titleOverride() ||
            (this.enabledOption()
                ? this.enabledOption().title ||
                  this.customOption()?.label ||
                  'EDITORIAL.OPTIONS.' + this.enabledOption().option
                : 'EDITORIAL.SIDEBAR.TITLE_' + this.primaryMode()?.toUpperCase()),
    );
    options = signal<OptionItem[]>(null);
    /**
     * The options of the overview, without the ones that belong to a page of their own and without
     * a custom menu page none of whose entries is offered.
     */
    protected readonly overviewOptions = computed(() => {
        const customOptions = this.editorialSidebarService.getCustomOptions();
        const subEntries = customOptions
            .filter((custom) => custom.parent)
            .map((custom) => custom.label);
        const emptyMenus = customOptions
            .filter((custom) => !custom.component && !this.customMenuEntries(custom.id).length)
            .map((custom) => custom.label);
        return this.options()?.filter(
            (option) =>
                (!EDIT_COLLECTION_MENU_ENTRIES.includes(option.name) ||
                    OVERVIEW_EDIT_COLLECTION_MENU_ENTRIES.includes(option.name)) &&
                !subEntries.includes(option.name) &&
                !emptyMenus.includes(option.name),
        );
    });
    /** the entries of the custom menu page that is open, in the order they were registered */
    protected readonly customMenuOptions = computed(() =>
        this.customMenuEntries(this.enabledOption()?.option),
    );
    /** the options of the page that edits the collection, in the order they are offered */
    protected readonly editMenuOptions = computed(() =>
        EDIT_COLLECTION_MENU_ENTRIES.map((name) =>
            this.options()?.find((option) => option.name === name),
        ).filter((option) => !!option),
    );
    /**
     * The registration of the currently enabled option, if it is one another module contributed.
     * Reactive: the registrations are a signal, so the panel follows a late registration.
     */
    readonly customOption = computed(() =>
        this.editorialSidebarService.getCustomOption(this.enabledOption()?.option),
    );
    /**
     * trigger to inform the editorial page to show a main component
     */
    @Output() showComponent = new EventEmitter<MainComponentType>();

    constructor() {
        this.editorialSidebarService.registerSidebar(this);
        if (this.sidenav) {
            // Escape is handled by `onEscape`; the sidenav closing itself would bypass the service
            // and would also close the sidebar while Escape was meant for an open popup inside it
            this.sidenav.disableClose = true;
        }
        effect(() => {
            this.editorialSidebarService.nodes();
            // read synchronously so a registration arriving after the first run is picked up
            // (`initOptions` awaits before it reads them, which would not be tracked)
            this.editorialSidebarService.getCustomOptions();
            // the scope option depends on the active scope (switcher)
            this.scopesService.activeScope();
            void this.initOptions();
        });
        // reset fullscreen whenever an option is newly opened / closed / switched
        effect(() => {
            this.enabledOption();
            this.editorialSidebarService.fullscreenActive.set(false);
        });
        // the fullscreen sidebar covers the page content, which therefore must not stay reachable
        effect(() => this.setCoveredContentInert(this.editorialSidebarService.fullscreenActive()));
        // closing the sidebar (via the tab or any other path) resets the opened option, so a later
        // open starts at the option overview instead of the previously shown option
        effect(() => {
            if (!this.editorialSidebarService.sidebarOpened()) {
                this.enabledOption.set(null);
            }
        });
        // options that describe the current collection have nothing to show once it is gone, e.g.
        // after navigating to the collections root
        effect(() => {
            const option = this.enabledOption()?.option;
            if (
                COLLECTION_BOUND_OPTIONS.includes(option) &&
                !this.isRealCollection(this.collectionInfoTarget())
            ) {
                this.enabledOption.set(null);
            }
        });
    }

    async ngOnChanges(changes: SimpleChanges) {
        const options = await this.initOptions();
        this.enableDefaultOption(changes, options);
    }

    ngOnInit(): void {
        if (this.isModal()) {
            void this.openDialog();
        }
        void this.initOptions();
    }

    /** the collections root has no collection of its own */
    /**
     * Whether the selection leaves the collection options meaningful: nothing is selected, or a
     * single collection is, which the options then describe instead of the current parent.
     */
    private isCollectionContext(): boolean {
        const nodes = this.editorialSidebarService.nodes();
        return (
            !nodes?.length ||
            (nodes.length === 1 && this.nodeHelperService.isNodeCollection(nodes[0] as Node))
        );
    }

    private isRealCollection(collection: Node | undefined): boolean {
        return (
            !!collection &&
            collection.ref?.id !== ROOT &&
            this.nodeHelperService.isNodeCollection(collection)
        );
    }

    private async initOptions() {
        // mark as "loading" (options() === null) so the template shows neither a stale list nor
        // the "no options" message while the new options are (asynchronously) computed
        this.options.set(null);
        const options = [];
        const shareElement = new OptionItem('EDITORIAL.OPTIONS.SHARE_QR', 'share', (nodes) =>
            this.dialogs.openQrDialog({
                node: nodes[0],
            }),
        );
        shareElement.elementType = [ElementType.Node, ElementType.NodePublishedCopy];
        shareElement.constrains = [Constrain.NoBulk];
        shareElement.scopes = ['activity', 'render'];
        shareElement.group = DefaultGroups.View;
        options.push(shareElement);

        const versionManagement = new OptionItem(
            'EDITORIAL.OPTIONS.VERSION_MANAGEMENT',
            'info',
            () => this.enabledOption.set({ trap: false, option: 'VERSION_MANAGEMENT' }),
        );
        versionManagement.elementType = [ElementType.Node];
        versionManagement.constrains = [Constrain.NoBulk, Constrain.HomeRepository];
        versionManagement.scopes = ['workspace', 'search', 'suggestions'];
        versionManagement.permissions = [RestConstants.PERMISSION_WRITE];
        versionManagement.permissionsRightMode = NodesRightMode.Effective;
        versionManagement.permissionsMode = HideMode.Hide;
        options.push(versionManagement);

        const showStatistics = new OptionItem(
            'EDITORIAL.OPTIONS.VIEWS_AND_USAGE',
            'bar_chart',
            () => this.enabledOption.set({ trap: false, option: 'VIEWS_AND_USAGE' }),
        );
        showStatistics.constrains = [Constrain.HomeRepository, Constrain.User];
        showStatistics.scopes = ['workspace', 'search', 'collections', 'suggestions', 'render'];
        showStatistics.toolpermissions = [RestConstants.TOOLPERMISSION_SELECTIVE_STATISTICS_NODES];
        showStatistics.toolpermissionsMode = HideMode.Hide;
        showStatistics.group = DefaultGroups.View;
        // a single selected collection gets its views and usages from COLLECTION_USAGE instead
        showStatistics.customShowCallback = async () =>
            !(
                this.optionsHelperDataService.getData()?.scope === 'collections' &&
                this.isCollectionContext() &&
                this.isRealCollection(this.collectionInfoTarget())
            );
        options.push(showStatistics);
        const preview = new OptionItem('EDITORIAL.OPTIONS.PREVIEW', 'preview', () =>
            this.enabledOption.set({
                trap: false,
                option: 'PREVIEW',
                optionConfig: {
                    editorMode:
                        this.optionsHelperDataService.getData().scope === 'suggestions'
                            ? 'nodes'
                            : 'viewer',
                } as PreviewConfig,
            }),
        );
        preview.customShowCallback = async () => {
            return this.optionsHelperDataService?.getData()?.scope !== 'render';
        };

        preview.group = DefaultGroups.View;
        preview.elementType = [ElementType.Node];
        preview.constrains = [Constrain.NoBulk, Constrain.Files];
        // preview.scopes = ['workspace', 'collections'];
        options.push(preview);

        const createAssignment = new OptionItem(
            'EDITORIAL.OPTIONS.CREATE_ASSIGNMENT',
            'task',
            () => {
                this.showComponent.emit('manageAssignment');
                this.close();
            },
        );
        createAssignment.group = DefaultGroups.Create;
        createAssignment.toolpermissions = [
            RestConstants.TOOLPERMISSION_CREATE_ELEMENTS_ASSIGNMENTS,
        ];
        createAssignment.elementType = [ElementType.NoneOrUnknown];
        createAssignment.scopes = ['assignment'];
        // only show when no main component is active
        createAssignment.customShowCallback = async () => !this.component();
        options.push(createAssignment);

        const addCollection = new OptionItem('EDITORIAL.OPTIONS.ADD_COLLECTION', 'layers', () =>
            this.enabledOption.set({
                trap: false,
                option: 'ADD_COLLECTION',
            }),
        );
        addCollection.group = DefaultGroups.Primary;
        addCollection.priority = 3;
        addCollection.elementType = [ElementType.NoneOrUnknown];
        addCollection.scopes = ['collections'];
        addCollection.toolpermissions = [RestConstants.TOOLPERMISSION_CREATE_ELEMENTS_COLLECTIONS];
        addCollection.toolpermissionsMode = HideMode.Hide;
        addCollection.customShowCallback = async () => {
            const parent = this.parent();
            // on the collections root there is no parent node to check, the toolpermission decides
            if (!parent || parent.ref?.id === ROOT) {
                return true;
            }
            return (
                this.nodeHelperService.isNodeCollection(parent) &&
                parent.access?.includes(RestConstants.ACCESS_ADD_CHILDREN)
            );
        };
        options.push(addCollection);

        const collectionInfo = new OptionItem('EDITORIAL.OPTIONS.COLLECTION_INFO', 'info', () =>
            this.enabledOption.set({
                trap: false,
                option: 'COLLECTION_INFO',
            }),
        );
        collectionInfo.group = DefaultGroups.Primary;
        collectionInfo.priority = 1;
        collectionInfo.elementType = [ElementType.NoneOrUnknown, ElementType.Node];
        collectionInfo.scopes = ['collections'];
        // the root of the collections has no collection to describe
        collectionInfo.customShowCallback = async () =>
            this.isCollectionContext() && this.isRealCollection(this.collectionInfoTarget());
        options.push(collectionInfo);

        // a name of its own: options are merged by name, so sharing the name of the views and
        // usages of the selected materials would let this option replace that one
        const collectionUsage = new OptionItem(
            'EDITORIAL.OPTIONS.COLLECTION_USAGE',
            'bar_chart',
            () => this.enabledOption.set({ trap: false, option: 'COLLECTION_USAGE' }),
        );
        collectionUsage.group = DefaultGroups.Primary;
        collectionUsage.priority = 2;
        collectionUsage.elementType = [ElementType.NoneOrUnknown, ElementType.Node];
        collectionUsage.scopes = ['collections'];
        collectionUsage.toolpermissions = [RestConstants.TOOLPERMISSION_SELECTIVE_STATISTICS_NODES];
        collectionUsage.toolpermissionsMode = HideMode.Hide;
        collectionUsage.customShowCallback = async () =>
            this.isCollectionContext() && this.isRealCollection(this.collectionInfoTarget());
        options.push(collectionUsage);

        const editCollection = new OptionItem('EDITORIAL.OPTIONS.COLLECTION_EDIT', 'edit', () =>
            this.enabledOption.set({ trap: false, option: 'EDIT_COLLECTION_MENU' }),
        );
        editCollection.group = DefaultGroups.Primary;
        editCollection.priority = 5;
        editCollection.elementType = [ElementType.NoneOrUnknown, ElementType.Node];
        editCollection.scopes = ['collections'];
        editCollection.customShowCallback = async () => {
            const collection = this.collectionInfoTarget();
            return (
                this.isCollectionContext() &&
                this.isRealCollection(collection) &&
                (RestHelper.hasAccessPermission(collection, RestConstants.PERMISSION_WRITE) ||
                    RestHelper.hasAccessPermission(
                        collection,
                        RestConstants.ACCESS_CHANGE_PERMISSIONS,
                    ))
            );
        };
        options.push(editCollection);

        const editSteps: { name: string; icon: string; step: Step }[] = [
            { name: EDIT_COLLECTION_MENU_ENTRIES[0], icon: 'palette', step: 'DESIGN' },
            { name: EDIT_COLLECTION_MENU_ENTRIES[1], icon: 'tune', step: 'CONFIGURE' },
        ];
        for (const { name, icon, step } of editSteps) {
            const editStep = new OptionItem(name, icon, () =>
                this.enabledOption.set({
                    trap: false,
                    option: 'EDIT_COLLECTION',
                    backTo: { trap: false, option: 'EDIT_COLLECTION_MENU' },
                    optionConfig: { collectionId: this.collectionInfoTarget().ref.id, step },
                }),
            );
            editStep.group = DefaultGroups.Primary;
            editStep.elementType = [ElementType.NoneOrUnknown, ElementType.Node];
            editStep.scopes = ['collections'];
            editStep.customShowCallback = async () => {
                const collection = this.collectionInfoTarget();
                return (
                    this.isCollectionContext() &&
                    this.isRealCollection(collection) &&
                    RestHelper.hasAccessPermission(collection, RestConstants.PERMISSION_WRITE)
                );
            };
            options.push(editStep);
        }

        const shareCollection = new OptionItem(EDIT_COLLECTION_MENU_ENTRIES[2], 'group_add', () => {
            const collection = this.collectionInfoTarget();
            // offered on the overview and on the page that edits the collection: going back
            // returns to the page it was opened from
            const backTo: OptionState<OptionConfig> | undefined =
                this.enabledOption()?.option === 'EDIT_COLLECTION_MENU'
                    ? { trap: false, option: 'EDIT_COLLECTION_MENU' }
                    : undefined;
            // a collection of type editorial is given to groups, which its editor asks for
            this.enabledOption.set(
                collection.collection?.type === RestConstants.COLLECTIONTYPE_EDITORIAL
                    ? {
                          trap: false,
                          option: 'EDIT_COLLECTION',
                          backTo,
                          optionConfig: { collectionId: collection.ref.id, step: 'PERMISSIONS' },
                      }
                    : { trap: false, option: 'SHARE_COLLECTION', backTo },
            );
        });
        shareCollection.group = DefaultGroups.Primary;
        shareCollection.priority = 6;
        shareCollection.elementType = [ElementType.NoneOrUnknown, ElementType.Node];
        shareCollection.scopes = ['collections'];
        shareCollection.toolpermissions = [RestConstants.TOOLPERMISSION_INVITE];
        shareCollection.toolpermissionsMode = HideMode.Hide;
        shareCollection.customShowCallback = async () => {
            const collection = this.collectionInfoTarget();
            return (
                this.isCollectionContext() &&
                this.isRealCollection(collection) &&
                RestHelper.hasAccessPermission(collection, RestConstants.ACCESS_CHANGE_PERMISSIONS)
            );
        };
        options.push(shareCollection);

        // materials of a collection are references: their originals are the nodes that are shared
        const shareMaterial = new OptionItem(
            'EDITORIAL.OPTIONS.SHARE_MATERIAL',
            'group_add',
            async (node) =>
                this.dialogs.openShareDialog({
                    nodes: await Promise.all(
                        NodeHelperService.getActionbarNodes(
                            this.editorialSidebarService.nodes() as Node[],
                            node,
                        ).map((material) =>
                            firstValueFrom(
                                this.nodeService.getNode(
                                    this.nodeHelperService.getOriginalId(material),
                                ),
                            ),
                        ),
                    ),
                }),
        );
        // follows the options that view the material, like sharing in the actionbar
        shareMaterial.group = DefaultGroups.Edit;
        shareMaterial.priority = 10;
        shareMaterial.elementType = [ElementType.Node];
        shareMaterial.scopes = ['collections'];
        shareMaterial.permissions = [RestConstants.ACCESS_CHANGE_PERMISSIONS];
        shareMaterial.permissionsMode = HideMode.Hide;
        shareMaterial.permissionsRightMode = NodesRightMode.Effective;
        shareMaterial.constrains = [Constrain.HomeRepository, Constrain.User];
        shareMaterial.toolpermissions = [RestConstants.TOOLPERMISSION_INVITE];
        shareMaterial.toolpermissionsMode = HideMode.Hide;
        // a selected collection is shared through the option for collections
        shareMaterial.customShowCallback = async (nodes) =>
            !!nodes?.length &&
            !nodes.some((node) => this.nodeHelperService.isNodeCollection(node as Node));
        options.push(shareMaterial);

        // the speaking collection rests on the generated compendial text, so it is only offered
        // where the repository can generate it
        const compendium = new OptionItem(
            'EDITORIAL.OPTIONS.COLLECTION_COMPENDIUM',
            'text_fields',
            () => this.enabledOption.set({ trap: false, option: 'COLLECTION_COMPENDIUM' }),
        );
        compendium.group = DefaultGroups.Primary;
        compendium.priority = 7;
        compendium.elementType = [ElementType.NoneOrUnknown, ElementType.Node];
        compendium.scopes = ['collections'];
        compendium.customShowCallback = async () => {
            const collection = this.collectionInfoTarget();
            return (
                this.isCollectionContext() &&
                this.isRealCollection(collection) &&
                RestHelper.hasAccessPermission(collection, RestConstants.PERMISSION_WRITE) &&
                (await this.compendiumService.getCapabilities()).ai
            );
        };
        options.push(compendium);

        const sortInto = new OptionItem(
            'EDITORIAL.OPTIONS.SORT_INTO',
            'splitscreen_vertical_add',
            () =>
                this.enabledOption.set({
                    trap: false,
                    option: 'SORT_INTO',
                    optionConfig: {
                        // an existing collection may be picked and copied into the current parent;
                        // only takes effect when that parent is a collection itself
                        allowCollectionSelection: true,
                    } as NodesSelectorConfig,
                }),
        );
        createAssignment.group = DefaultGroups.Primary;
        sortInto.customShowCallback = async () => {
            const validParent = this.parent() && ![ROOT].includes(this.parent().ref.id);
            // the user home is handed over as a bare node without a type
            const isMapOrFolder =
                this.parent()?.ref.id === RestConstants.USERHOME ||
                [RestConstants.CM_TYPE_FOLDER, RestConstants.CCM_TYPE_MAP].includes(
                    this.parent()?.type,
                );
            // a selection-less option has no node the generic permission check could run on,
            // so the right to add children is verified against the parent itself
            // the option helper only hides on an explicit `false`, so the result is coerced
            return !!(
                validParent &&
                isMapOrFolder &&
                RestHelper.hasAccessPermission(this.parent(), RestConstants.ACCESS_ADD_CHILDREN)
            );
        };
        // only for logged-in users who may add children to the current collection or folder
        sortInto.constrains = [Constrain.User, Constrain.AddObjects];
        sortInto.elementType = [ElementType.NoneOrUnknown];
        sortInto.group = DefaultGroups.Primary;
        sortInto.priority = 4;
        sortInto.scopes = ['collections', 'workspace'];
        options.push(sortInto);

        const manageContent = new OptionItem(
            'EDITORIAL.OPTIONS.MANAGE_CONTENT',
            'tab_new_right',
            () =>
                this.enabledOption.set({
                    trap: false,
                    option: 'MANAGE_CONTENT',
                    optionConfig: { nodes: this.editorialSidebarService.nodes() },
                }),
        );
        manageContent.group = DefaultGroups.Edit;
        manageContent.priority = 20;
        manageContent.elementType = [ElementType.Node];
        manageContent.constrains = [Constrain.Files, Constrain.User];
        // TODO: a customShowCallback should also check the rights on the selected nodes, i.e.
        // CCPublish for a collection target or the workspace toolpermission for a folder target
        manageContent.scopes = ['workspace', 'collections', 'search', 'render'];
        options.push(manageContent);

        const scopeEditorial = new OptionItem(
            'EDITORIAL.OPTIONS.' + ScopeEditorialService.SIDEBAR_OPTION,
            'fact_check',
            () =>
                this.enabledOption.set({
                    trap: false,
                    option: ScopeEditorialService.SIDEBAR_OPTION,
                }),
        );
        scopeEditorial.group = DefaultGroups.Edit;
        scopeEditorial.priority = 30;
        scopeEditorial.elementType = [ElementType.Node];
        scopeEditorial.constrains = [Constrain.HomeRepository];
        scopeEditorial.toolpermissions = [RestConstants.TOOLPERMISSION_SCOPE_WRITE];
        scopeEditorial.toolpermissionsMode = HideMode.Hide;
        // offered in every context, as long as the user works as editor in an active scope
        scopeEditorial.customShowCallback = async () =>
            this.scopesService.enabled() && this.scopesService.isEditor();
        options.push(scopeEditorial);

        // options other modules registered — the sidebar knows nothing about them beyond how to
        // offer and render them (see `EditorialSidebarService.registerCustomOption`)
        for (const custom of this.editorialSidebarService.getCustomOptions()) {
            const option = new OptionItem(custom.label, custom.icon, () =>
                this.enabledOption.set({
                    trap: false,
                    option: custom.id,
                    ...(custom.parent && { backTo: { trap: false, option: custom.parent } }),
                }),
            );
            option.group = custom.group ?? DefaultGroups.Primary;
            // Offered whatever is selected: `isOptionAvailable` hides an option whose `elementType`
            // does not cover the current selection, and `OptionItem` defaults to `[Node]` — both
            // would make a context option disappear at the wrong moment.
            option.elementType = custom.elementType ?? Object.values(ElementType);
            if (custom.scopes) {
                option.scopes = custom.scopes;
            }
            if (custom.customShowCallback) {
                option.customShowCallback = custom.customShowCallback;
            }
            options.push(option);
        }
        const hidden = this.hiddenOptions().map((option) => 'EDITORIAL.OPTIONS.' + option);
        const visibleOptions = options.filter((option) => !hidden.includes(option.name));
        this.optionsHelperDataService.setData({
            scope: this.primaryMode(),
            parent: this.parent(),
            activeObjects: this.editorialSidebarService.nodes(),
            selectedObjects: this.editorialSidebarService.nodes(),
            allObjects: this.editorialSidebarService.nodes(),
            customOptions: {
                useDefaultOptions: false,
                addOptions: visibleOptions,
            },
        });
        const options$ = new BehaviorSubject(
            await this.optionsHelperDataService.getAvailableOptions(Target.Actionbar),
        );
        // no explicit objects: the enabled state resolves the selection (or, for selection-less
        // options, the `parent` from the options data) on its own
        void this.uiService.updateOptionEnabledState(options$);
        this.options.set(options$.value);
        return options;
    }

    /** the offered options that the custom option with the given id lists on its menu page */
    private customMenuEntries(parent: EditorialSidebarOption | undefined): OptionItem[] {
        if (!parent) {
            return [];
        }
        return this.editorialSidebarService
            .getCustomOptions()
            .filter((custom) => custom.parent === parent)
            .map((custom) => this.options()?.find((option) => option.name === custom.label))
            .filter((option) => !!option);
    }

    ngOnDestroy(): void {
        this.destroyed.next();
        this.destroyed.complete();
        this.setCoveredContentInert(false);
        this.editorialSidebarService.unregisterSidebar(this);
    }

    /** Elements this sidebar made `inert` while covering them in fullscreen mode. */
    private inertElements: HTMLElement[] = [];

    /**
     * In fullscreen mode, makes everything around the sidebar inside its `mat-sidenav-container`
     * `inert` (covered page content, resize handle) so focus stays in the sidebar. Elements that
     * were already `inert` are left untouched.
     */
    private setCoveredContentInert(inert: boolean): void {
        this.inertElements.forEach((element) => element.removeAttribute('inert'));
        this.inertElements = [];
        if (!inert) {
            return;
        }
        const host = this.elementRef.nativeElement;
        const container = host.closest('mat-sidenav-container');
        if (!container) {
            return;
        }
        for (let ancestor = host.parentElement; ancestor; ancestor = ancestor.parentElement) {
            const siblings = Array.from(ancestor.children).filter(
                (element): element is HTMLElement =>
                    element instanceof HTMLElement &&
                    !element.contains(host) &&
                    !element.hasAttribute('inert'),
            );
            siblings.forEach((element) => element.setAttribute('inert', ''));
            this.inertElements.push(...siblings);
            if (ancestor === container) {
                break;
            }
        }
    }

    private async openDialog(): Promise<CardDialogRef<unknown>> {
        return await this.dialogs.openGenericDialog({
            title: this.title(),
            contentTemplate: this.dialogContent,
            contentPadding: 0,
            minWidth: 350,
        });
    }

    /**
     * checks if a default option should be triggered for the current state, and if so, does it
     */
    private enableDefaultOption(changes: SimpleChanges, options: OptionItem[]) {
        let optionId = null;
        let trap = false;
    }

    /**
     * Runs an option and, if it opened a sub-view, moves the focus to that view's back control
     * (first control in the view) — the activated row is gone,
     * so the focus would fall back to `<body>`.
     */
    activateOption(option: OptionItem, event: MouseEvent): void {
        option.callback(this.editorialSidebarService.nodes());
        if (!this.enabledOption()) {
            return;
        }
        // a click from a key press carries no coordinates; only that origin paints the focus ring
        const origin = event.detail === 0 ? 'keyboard' : 'program';
        // the button does not exist before the sub-view has rendered
        afterNextRender(() => this.backButton()?.focus(origin), { injector: this.injector });
    }

    /**
     * Leave the open option and return to the option list. A contributed option may refuse
     * (see `CustomSidebarOption.canDeactivate`).
     */
    async goBack(): Promise<void> {
        const canDeactivate = this.customOption()?.canDeactivate;
        if (canDeactivate && !(await canDeactivate())) {
            return;
        }
        const backTo = this.enabledOption()?.backTo;
        if (backTo) {
            this.editorialSidebarService.showOption(backTo);
            return;
        }
        this.enabledOption.set(null);
    }

    close() {
        this.editorialSidebarService.close();
    }

    /**
     * Escape closes the sidebar through the service, like the close button. Stopping the event keeps
     * the surrounding mat-sidenav from closing itself, which would bypass the service (the sidebar
     * would still count as open) and drop the focus instead of returning it to the trigger.
     *
     * An open popup of the focused element (the panel of a select, the options of an autocomplete)
     * gets the Escape instead: its overlay listens on the document body, which the event only
     * reaches after this host, so the sidebar lets the event pass on to close the popup.
     */
    onEscape(event: KeyboardEvent): void {
        if (
            event.defaultPrevented ||
            hasModifierKey(event) ||
            !this.editorialSidebarService.sidebarOpened() ||
            (event.target as Element | null)?.closest?.('[aria-haspopup][aria-expanded="true"]')
        ) {
            return;
        }
        event.preventDefault();
        event.stopPropagation();
        this.close();
    }
}
