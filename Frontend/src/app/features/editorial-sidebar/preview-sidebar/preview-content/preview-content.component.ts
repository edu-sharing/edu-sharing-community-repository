import {
    AfterViewInit,
    Component,
    computed,
    effect,
    ElementRef,
    EventEmitter,
    inject,
    Input,
    input,
    OnChanges,
    OnDestroy,
    Output,
    signal,
    SimpleChanges,
    untracked,
    ViewChild,
    ChangeDetectionStrategy,
} from '@angular/core';
import { NetworkService, Node } from 'ngx-edu-sharing-api';
import {
    ActionbarComponent,
    CustomOptions,
    NodeHelperService,
    OptionItem,
    OptionItemToggle,
    OptionsHelperDataService,
    RenderHelperService,
} from 'ngx-edu-sharing-ui';
import { firstValueFrom, Subject } from 'rxjs';
import { Params, Router } from '@angular/router';
import { ModuleInfoService } from 'ngx-rendering-service-lib';
import { PreviewSidebarTemplateService } from '../preview-sidebar-template.service';
import { MdsEditorWrapperComponent } from '../../../mds/mds-editor/mds-editor-wrapper/mds-editor-wrapper.component';
import { EditorMode } from '../../../mds/types/types';
import { DialogsService } from '../../../dialogs/dialogs.service';
import { EditorialSidebarService } from '../../editorial-sidebar.service';
import { CardDialogRef } from '../../../dialogs/card-dialog/card-dialog-ref';

/**
 * The inner part of the preview sidebar.
 *
 * Will be used as dialog body on small screens by `PreviewSidebarComponent`.
 */
@Component({
    selector: 'es-preview-content',
    templateUrl: './preview-content.component.html',
    styleUrls: ['./preview-content.component.scss'],
    // For nested components such as the render wrapper, which reuses an ancestor's instance; the
    // preview's own actionbar keeps a separate one (`optionsHelper`).
    providers: [OptionsHelperDataService],
    changeDetection: ChangeDetectionStrategy.Eager,
    standalone: false,
})
export class PreviewContentComponent implements AfterViewInit, OnDestroy, OnChanges {
    private elementRef = inject<ElementRef<HTMLElement>>(ElementRef);
    private nodeHelper = inject(NodeHelperService);
    private dialogs = inject(DialogsService);
    /**
     * Options channel of the preview's actionbar, kept out of DI so nested components cannot
     * reuse it.
     */
    optionsHelper = new OptionsHelperDataService();
    moduleInfoService = inject(ModuleInfoService);
    previewSidebarTemplateService = inject(PreviewSidebarTemplateService);
    editorialSidebarService = inject(EditorialSidebarService);
    networkService = inject(NetworkService);
    private renderHelperService = inject(RenderHelperService);
    router = inject(Router);

    /**
     all modules in this list will be automatically rendered without confirmation
     */
    readonly AutoRenderModules = [
        'default',
        'image',
        'video',
        'audio',
        'document',
        'pdf',
        'url',
        'sodix',
    ];

    /**
     * always render the node, do not wait for click
     */
    @Input() autoRender = false;

    /**
     * whether this content is displayed inside the fullscreen modal rather than the sidebar
     */
    @Input() modal = false;

    /**
     * whether the sticky footer bar (navigation / save) is shown.
     * Hide it e.g. when the content is embedded in an external fullscreen view.
     */
    @Input() showStickyBar = true;

    /**
     * whether the link to the full view of the node is offered in the sticky bar
     */
    @Input() showAllDetails = true;

    @Input() customOptions: CustomOptions;
    /** Editor mode for the embedded mds-editor-wrapper. */
    @Input() editorMode: EditorMode = 'viewer';
    /** Group id for the embedded mds-editor-wrapper. */
    @Input() groupId: string = 'preview_sidebar';
    /**
     * the user navigates away via the "all details" link, so a surrounding dialog (fullscreen or
     * the mobile variant of the sidebar) should close instead of staying open behind the page
     */
    @Output() allDetailsClick = new EventEmitter<void>();
    @ViewChild(ActionbarComponent) actionbar: ActionbarComponent;
    @ViewChild(MdsEditorWrapperComponent) mdsRef: MdsEditorWrapperComponent;

    private readonly destroyed = new Subject<void>();
    readonly node = input<Node>();
    renderNode = signal<Node>(null);
    /** the editor a host offers instead of the metadata (toggle "edit"), see `PreviewEditor` */
    readonly editor = computed(() => this.editorialSidebarService.previewEditor());
    /** the user switched to the editor (not stored, starts with the metadata) */
    readonly editingEnabled = signal(false);
    readonly editing = computed(() => !!this.editor() && this.editingEnabled());
    /** stable inputs of the editor (a new object per change detection would reload it) */
    readonly editorInputs = computed(() => ({
        ...this.editor()?.inputs,
        nodes: this.node() ? [this.node()] : [],
        done: this.leaveEditor,
    }));
    /** back to the metadata (stable reference: part of the editor inputs) */
    private readonly leaveEditor = () => this.editingEnabled.set(false);
    mdsVisible = signal<boolean>(true);

    allDetailsLink: string;
    allDetailsParams: Params;

    constructor() {
        void this.renderHelperService.prepareRootUrl();
        // offer the sidebar's fullscreen toggle once a node is actually being rendered
        effect(() => this.editorialSidebarService.showFullscreenToggle.set(!!this.renderNode()));
        // the host changed the shown node in place (e.g. saved in the editor): read the metadata again
        effect(() => {
            if (this.editorialSidebarService.nodesUpdated()) {
                untracked(() => {
                    void this.mdsRef?.reInit();
                });
            }
        });
        effect(() => {
            const node = this.node();
            this.renderNode.set(null);
            this.mdsVisible.set(false);
            setTimeout(() => this.mdsVisible.set(true));
            this.allDetailsParams = this.nodeHelper.getNodeLink('queryParams', node) as Params;
            this.allDetailsLink = this.nodeHelper.getNodeLink('routerLink', node) as string;
            queueMicrotask(() => void this.mdsRef?.reInit());
            if (this.actionbar) {
                void this.updateOptions();
            }
            if (node) {
                // This needs to be configurable per module in rendering service.
                // The logic belongs in the render component itself (toggleable via Input)
                // Ticket: RENDER-138
                void this.renderHelperService.hasRenderingService2().then(async (has) => {
                    if (has) {
                        let module = 'default';
                        // the rs2 backend check for modules is relatively expensive
                        // so we always do the auto render since we have full screen mode anyway
                        /*
                        if (await firstValueFrom(this.networkService.isFromHomeRepository(node))) {
                            // in this stage, we don't know external rs2 url so we can only resolve it for the local rs2
                            module = (await this.moduleInfoService.getModuleInfo(node)).module;
                            console.info('rs module', module);
                        }*/
                        if (this.autoRender || true) {
                            void this.onShowContentClick();
                        }
                    } else {
                        console.info('rs2 not present');
                    }
                });
            }
        });
    }

    ngOnChanges(changes: SimpleChanges): void {
        if (changes.customOptions) {
            void this.updateOptions();
        }
    }

    ngAfterViewInit(): void {
        if (this.node()) {
            void this.updateOptions();
        }
    }

    ngOnDestroy(): void {
        this.optionsHelper.ngOnDestroy();
        this.editorialSidebarService.showFullscreenToggle.set(false);
        this.destroyed.next();
        this.destroyed.complete();
    }

    /**
     * Keeps the preview height at 3/2 of the available content width.
     */
    onContentResize({ width }: { width: number; height: number }): void {
        // 3:2 aspect
        this.elementRef.nativeElement.style.setProperty('--previewHeight', `${(width * 2) / 3}px`);
    }

    async onShowContentClick(): Promise<void> {
        if (await this.renderHelperService.hasRenderingService2()) {
            this.renderNode.set(this.node());
            /*let dialogRefPromise: Promise<CardDialogRef>;

            dialogRefPromise = this.openMediaDialog();
            const dialogRef = await dialogRefPromise;
            dialogRef.afterClosed().subscribe(() => {
                dialogRefPromise = null;
                if (!this.destroyed.isStopped) {
                    //this.closed.emit();
                }
            });
            this.destroyed.subscribe(() => {
                void dialogRefPromise?.then((dialogRef) => dialogRef.close());
            });*/
        } else {
            await this.router.navigate([this.allDetailsLink], {
                queryParams: this.allDetailsParams,
            });
        }
    }

    private async openMediaDialog(): Promise<CardDialogRef> {
        return await this.dialogs.openPreviewMediaDialog({ node: this.node() });
    }

    async onSaveMds(): Promise<void> {
        await this.mdsRef?.onSave();
    }

    /**
     * Updates the actions bar's options to match the current node.
     *
     * Should be called when `this.node` changes but not until `actionbar` is available.
     */
    private async updateOptions() {
        await this.optionsHelper.initComponents(this.actionbar);
        this.optionsHelper.setData({
            scope: this.editorialSidebarService.scope(),
            activeObjects: [this.node()],
            customOptions: {
                ...this.customOptions,
                // no "show": the preview already is that, the full view is
                // reachable via the details link; version management is an option of the
                // sidebar itself
                removeOptions: [
                    ...(this.customOptions?.removeOptions ?? []),
                    'OPTIONS.SHOW',
                    'OPTIONS.VERSION_MANAGEMENT',
                ],
                // the QR code option (options helper) is scoped to render/collections; lift that
                // for the preview — only the given fields are merged into the existing option
                addOptions: [
                    ...(this.customOptions?.addOptions ?? []),
                    { name: 'OPTIONS.QR_CODE', scopes: null } as Partial<OptionItem> as OptionItem,
                ],
            },
            postPrepareOptions: (options) => {
                // no toggles in sidebar
                options.splice(
                    0,
                    options.length,
                    ...options.filter((o) => !(o as OptionItemToggle).isToggle),
                );
            },
        });
        void this.optionsHelper.refreshComponents();
    }
}
