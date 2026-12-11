import { CdkDragMove, CdkDragStart } from '@angular/cdk/drag-drop';
import { FlatTreeControl } from '@angular/cdk/tree';
import {
    AfterViewInit,
    ChangeDetectionStrategy,
    ChangeDetectorRef,
    Component,
    ElementRef,
    HostBinding,
    OnDestroy,
    signal,
    ViewChild,
    WritableSignal,
    inject,
} from '@angular/core';
import { MatMenuTrigger } from '@angular/material/menu';
import { Node, RestConstants } from 'ngx-edu-sharing-api';
import { combineLatest, fromEvent, Subject } from 'rxjs';
import { debounceTime, startWith, take, takeUntil } from 'rxjs/operators';
import { DropdownComponent } from '../../dropdown/dropdown.component';
import { NodeEntriesService } from '../../services/node-entries.service';
import { NodeHelperService } from '../../services/node-helper.service';
import { ACTIVE_DROP_TARGET_ACCEPT_CLASS } from '../../directives/drag-nodes/nodes-drop-target.directive';
import { NodesDragDropService } from '../../services/nodes-drag-drop.service';
import { UIService } from '../../services/ui.service';
import { TranslationsService } from '../../translations/translations.service';
import { CanDrop, DragData } from '../../types/drag-drop';
import { Target } from '../../types/option-item';
import {
    ClickSource,
    DropPosition,
    InteractionType,
    NodeEntriesDisplayType,
} from '../entries-model';
import { resolveDropPosition } from './drop-position';
import { DynamicDataSource } from './dynamic-data-source';
import { DynamicFlatNode } from './dynamic-flat-node';
import { TreeNodeService } from './tree-node.service';
import { NodeEntriesTemplatesService } from '../node-entries-templates.service';
import { NodeEntriesDataType } from '../data-type';

@Component({
    selector: 'es-node-entries-tree',
    templateUrl: './node-entries-tree.component.html',
    styleUrls: ['./node-entries-tree.component.scss'],
    changeDetection: ChangeDetectionStrategy.OnPush,
    standalone: false,
})
export class NodeEntriesTreeComponent<T extends NodeEntriesDataType>
    implements AfterViewInit, OnDestroy
{
    private changeDetectorRef = inject(ChangeDetectorRef);
    protected readonly ClickSource = ClickSource;
    protected readonly InteractionType = InteractionType;
    entriesService = inject<NodeEntriesService<T>>(NodeEntriesService);
    nodeHelper = inject(NodeHelperService);
    private elementRef = inject(ElementRef);
    private nodesDragDropService = inject(NodesDragDropService);
    private translations = inject(TranslationsService);
    private treeNodeService = inject(TreeNodeService);
    templatesService = inject(NodeEntriesTemplatesService, { optional: true });

    readonly NodeEntriesDisplayType = NodeEntriesDisplayType;
    readonly Target = Target;
    readonly UIService = UIService;

    @HostBinding('class.is-loading') protected isLoading = false;

    @ViewChild(DropdownComponent) dropdown: DropdownComponent;
    @ViewChild('menuTrigger') menuTrigger: MatMenuTrigger;

    dropdownLeft: number;
    dropdownTop: number;

    isDragging = false;
    /** the row a drag currently hovers and where the dragged nodes would go */
    readonly dropIndicator: WritableSignal<{ targetId: string; position: DropPosition } | null> =
        signal(null, {
            equal: (a, b) => a?.targetId === b?.targetId && a?.position === b?.position,
        });

    private destroyed = new Subject<void>();

    // tree-related variables
    dataSource: DynamicDataSource;
    treeControl: FlatTreeControl<DynamicFlatNode>;
    getLevel = (node: DynamicFlatNode) => node.level;
    hasChild = (_: number, _nodeData: DynamicFlatNode) => _nodeData.expandable;
    isExpandable = (node: DynamicFlatNode) => node.expandable;
    isLoadMoreNode = (index: number, node: DynamicFlatNode): boolean => {
        return (
            node.item.parent &&
            this.treeNodeService.getParentIdToLastLoadedNodeId().get(node.item.parent.id) ===
                node.item.ref.id
        );
    };
    selectionMode: WritableSignal<'source' | 'target'> = signal('source');
    treeInitialized: WritableSignal<boolean> = signal(false);
    indentOffset: WritableSignal<number> = signal(0);
    // 28px (toggle, checkbox, icon) + 8px (gap)
    protected readonly treeNodeIndent: number = 36;

    constructor() {
        // listening to the selection changed subject
        this.entriesService.selection.changed
            .pipe(takeUntil(this.destroyed), debounceTime(0))
            .subscribe(() => this.changeDetectorRef.detectChanges());
        // initialize the tree once data is available and loading is done
        combineLatest([
            this.entriesService.dataSource.isLoadingSubject.pipe(startWith(false)),
            this.entriesService.dataSource.connect().pipe(startWith([] as NodeEntriesDataType[])),
        ])
            .pipe(takeUntil(this.destroyed))
            .subscribe(async ([isLoading, data]) => {
                this.isLoading = isLoading !== false;
                if (!isLoading && data?.length && !this.treeInitialized()) {
                    await this.initializeTree();
                } else if (
                    !isLoading &&
                    this.treeInitialized() &&
                    this.entriesService.treeConfig?.draftData
                ) {
                    await this.applyData();
                }
            });
        // listening to tree-node service node changes
        this.treeNodeService.nodesChanged
            .pipe(takeUntil(this.destroyed))
            .subscribe((nodes: Node[]) => {
                void this.updateTree(nodes);
            });
        // retrieve the selection mode
        this.selectionMode.set(this.treeNodeService.getSelectionMode());
        // define the indent offset (checkbox does replace first indent)
        if (this.entriesService.checkbox) {
            this.indentOffset.set(-1);
        }
        // set apply selection callback
        this.treeNodeService.setApplySelectionCallback((nodes: Node[]) => {
            this.entriesService.selection.select(...(nodes as T[]));
            this.changeDetectorRef.detectChanges();
        });
    }

    onContextMenu(event: MouseEvent | Event, node: T): void {
        event.stopPropagation();
        event.preventDefault();
        if (!this.dropdown || this.entriesService.treeConfig?.hasNoOptions?.(node as Node)) {
            return;
        }
        if (event instanceof MouseEvent) {
            ({ clientX: this.dropdownLeft, clientY: this.dropdownTop } = event);
        } else {
            ({ x: this.dropdownLeft, y: this.dropdownTop } = (
                event.target as HTMLElement
            ).getBoundingClientRect());
        }
        if (UIService.isMobileWidth()) {
            this.entriesService.openDropdown(this.dropdown, node, () =>
                this.dropdown.triggerBottomSheet(),
            );
        } else {
            this.entriesService.openDropdown(this.dropdown, node, () =>
                this.menuTrigger.openMenu(),
            );
        }
    }

    async openMenu(node: T): Promise<void> {
        if (UIService.isMobileWidth()) {
            this.entriesService.openDropdown(this.dropdown, node, () =>
                this.dropdown.triggerBottomSheet(),
            );
        } else {
            this.entriesService.openDropdown(this.dropdown, node);
        }
    }

    /** Whether the options menu may be opened for the node. */
    hasOptionsFor(node: Partial<Node>): boolean {
        return !this.entriesService.treeConfig?.hasNoOptions?.(node as Node);
    }

    hasDropdownOptions(): boolean {
        return this.entriesService.options?.[Target.List]?.some(
            (o) => o.isEnabled && !o.showAlways,
        );
    }

    async ngAfterViewInit(): Promise<void> {
        combineLatest([
            this.entriesService.dataSource$.pipe(startWith(void 0 as void)),
            this.entriesService.options$.pipe(startWith(void 0 as void)),
            this.entriesService.dataSource.isLoadingSubject.pipe(startWith(void 0 as void)),
            this.entriesService.selection.changed.pipe(startWith(void 0 as void)),
            this.translations.waitForInit().pipe(startWith(void 0 as void)),
        ])
            .pipe(takeUntil(this.destroyed))
            .subscribe(() => {
                this.changeDetectorRef.detectChanges();
            });
    }

    ngOnDestroy(): void {
        this.treeNodeService.setApplySelectionCallback(null);
        this.destroyed.next();
        this.destroyed.complete();
    }

    /**
     * Returns an array of indices for a given number of children.
     *
     * @param count
     */
    childrenIndices(count: number): number[] {
        return Array.from({ length: count || 0 }, (_, index) => index);
    }

    /**
     * Handle the click event on a node by toggling its selection and expanding its children.
     *
     * @param flatNode
     * @param event
     */
    /**
     * Enter and Space on a node with `keyboardSelection` (see
     * `NodeEntriesService.onEntryKeydown`); the tree's own activation is skipped for them.
     */
    onNodeKeydown(event: KeyboardEvent, flatNode: DynamicFlatNode): void {
        if (
            event.target !== event.currentTarget ||
            flatNode.level === 0 ||
            this.entriesService.elementInteractionType !== InteractionType.Emitter
        ) {
            return;
        }
        this.entriesService.onEntryKeydown(event, flatNode.item as T, ClickSource.Metadata);
        // a handled key must not reach the tree's key manager as well
        if (event.defaultPrevented) {
            event.stopPropagation();
        }
    }

    async updateSelectedNodes(flatNode: DynamicFlatNode, event?: MouseEvent): Promise<void> {
        if (
            flatNode.level === 0 ||
            (this.selectionMode() === 'target' && !this.isValidInsertTarget(flatNode)) ||
            (this.selectionMode() === 'source' && !this.isValidSource(flatNode))
        ) {
            return;
        }
        const node: T = flatNode.item as T;
        const handleParentSelection = (): void => {
            if (!this.entriesService.treeConfig?.selectParents) {
                return;
            }

            const parents: T[] = [];
            let parent = this.getParentNode(flatNode);

            while (parent && parent.level > 0) {
                parents.push(parent.item as T);
                parent = this.getParentNode(parent);
            }

            if (parents.length) {
                this.entriesService.selection.select(...parents);
            }
        };
        const handleChildrenDeselection = (): void => {
            if (!this.entriesService.treeConfig?.selectParents) {
                return;
            }

            const dataMap = this.treeNodeService.getDataMap();
            const queue: string[] = [flatNode.item.ref.id];
            const visited = new Set<string>();
            const childrenToDeselect: T[] = [];

            while (queue.length) {
                const parentId = queue.shift()!;
                if (visited.has(parentId)) {
                    continue;
                }
                visited.add(parentId);

                const children: Partial<Node>[] = dataMap.get(parentId) ?? [];
                for (const child of children) {
                    childrenToDeselect.push(child as T);
                    const childId = child.ref?.id;
                    if (childId && !visited.has(childId)) {
                        queue.push(childId);
                    }
                }
            }

            if (childrenToDeselect.length) {
                this.entriesService.selection.deselect(...childrenToDeselect);
            }
        };
        // either multiple selection is allowed or a key press on cmd / strg is detected (and allowed)
        const multipleSelectionAllowed: boolean =
            this.entriesService.treeConfig?.multipleSelection || false;
        // 'emit' ctrlClickBehavior disables ctrl/cmd multi-selection (single-select pickers)
        const ctrlOrMetaKeyPressed: boolean =
            this.entriesService.ctrlClickBehavior !== 'emit' &&
            !!event &&
            (event.ctrlKey || event.metaKey);
        if (multipleSelectionAllowed || ctrlOrMetaKeyPressed) {
            // multi-select: add or remove the node from the selection
            if (this.entriesService.selection.isSelected(node)) {
                this.entriesService.selection.deselect(node);
                handleChildrenDeselection();
            } else {
                this.entriesService.selection.select(node);
                handleParentSelection();
            }
            return;
        } else {
            // only one node can be selected at a time, so deselect all other nodes before selecting the new one
            const nodeAlreadySelected = this.entriesService.selection.isSelected(node);
            // if multiple nodes are selected, the node should be selected again
            const multipleNodesSelected = this.entriesService.selection.selected.length > 1;
            this.entriesService.selection.clear();
            if (!nodeAlreadySelected || multipleNodesSelected) {
                this.entriesService.selection.select(node);
                handleParentSelection();
            }
        }
    }

    /**
     * Loads further children of a node parent.
     *
     * @param node
     */
    async loadFurtherChildren(node: DynamicFlatNode): Promise<void> {
        const parentId: string = node.item.parent?.id;
        if (parentId) {
            node.isLoading.set(true);
            try {
                await this.treeNodeService.getFurtherChildren(parentId);
                setTimeout(async () => {
                    await this.triggerNodeUpdate(parentId);
                }, 100);
            } catch (error) {
                console.error(error);
            } finally {
                node.isLoading.set(false);
            }
        }
    }

    canDrop = (dragData: DragData<T>): CanDrop => {
        const dropAllowed = this.entriesService.dragDrop?.dropAllowed;
        if (!dropAllowed) {
            return { accept: false };
        }
        if (this.isInsideDraggedNodes(dragData.target, dragData.draggedNodes)) {
            // a node cannot become part of its own subtree
            return { accept: false, denyExplicit: true };
        }
        return dropAllowed(this.nodesDragDropService.convertDragData(this.elementRef, dragData));
    };

    async drop(dragData: DragData<Node>): Promise<void> {
        const indicator = this.dropIndicator();
        this.entriesService.dragDrop?.dropped?.(dragData.target, {
            element: dragData.draggedNodes,
            mode: dragData.action,
            ...(indicator?.targetId === dragData.target.ref.id
                ? { position: indicator.position }
                : {}),
        });
    }

    /** Whether rows are dragged by a handle, which is shown only while dragging is allowed. */
    hasDragHandle(): boolean {
        return !!(
            this.entriesService.dragDrop?.dragAllowed && this.entriesService.dragDrop?.dragHandle
        );
    }

    /**
     * Whether a row with children, or the handle of any row, can be dragged; roots only in trees
     * with drop positions, which can reorder them.
     */
    canDrag(flatNode: DynamicFlatNode): boolean {
        const dragDrop = this.entriesService.dragDrop;
        return !!dragDrop?.dragAllowed && (flatNode.level > 0 || !!dragDrop.dropPositions);
    }

    /** `drop-before`, `drop-after` or `drop-inside` while a drag hovers the row, else none. */
    dropClassOf(flatNode: DynamicFlatNode): string | null {
        const indicator = this.dropIndicator();
        return indicator?.targetId === flatNode.item.ref.id ? `drop-${indicator.position}` : null;
    }

    private updateDropIndicator(event: CdkDragMove): void {
        if (!this.isDragging) {
            return;
        }
        // the nodes are dropped on the row that accepts them as hovered drop target; the pointer
        // position is rounded to whole pixels, so it only decides where on that row
        const row: HTMLElement | null = this.elementRef.nativeElement.querySelector(
            `[data-node-id].${ACTIVE_DROP_TARGET_ACCEPT_CLASS}`,
        );
        if (!row) {
            this.dropIndicator.set(null);
            return;
        }
        const position = resolveDropPosition(row.getBoundingClientRect(), event.pointerPosition.y);
        this.dropIndicator.set({ targetId: row.dataset.nodeId, position });
    }

    /**
     * Whether the target is one of the dragged nodes or lies below one of them in the tree.
     */
    private isInsideDraggedNodes(target: T, draggedNodes: Node[]): boolean {
        const draggedIds = new Set(draggedNodes.map((node) => node.ref.id));
        const visited = new Set<string>();
        let current: Partial<Node> = target as Partial<Node>;
        while (current?.ref?.id && !visited.has(current.ref.id)) {
            if (draggedIds.has(current.ref.id)) {
                return true;
            }
            visited.add(current.ref.id);
            const parentId = current.parent?.id;
            current = parentId
                ? this.treeNodeService.getCurrentData().find((d) => d.item.ref.id === parentId)
                      ?.item
                : null;
        }
        return false;
    }

    getDragData(node: T): T[] {
        const selection = this.entriesService.selection;
        if (selection.isSelected(node)) {
            return selection.selected;
        } else {
            return [node];
        }
    }

    onDragStarted(node: T, event: CdkDragStart): void {
        // move events run change detection for each pointer move, so only trees that show drop
        // positions listen to them; scrolling, e.g. auto-scroll at an edge, moves rows under the
        // pointer as well, so the indicator follows both, like the drop target
        if (this.entriesService.dragDrop?.dropPositions) {
            combineLatest([
                event.source.moved,
                fromEvent(document, 'scroll', { capture: true }).pipe(startWith(null)),
            ])
                .pipe(takeUntil(event.source.ended), takeUntil(this.destroyed))
                .subscribe(([moved]) => this.updateDropIndicator(moved));
            // the nodes are dropped only after the drag has ended, so the indicator lasts until then
            event.source.dropped
                .pipe(take(1), takeUntil(this.destroyed))
                .subscribe(() => this.dropIndicator.set(null));
        }
        if (
            this.entriesService.dragDrop?.selectOnDrag !== false &&
            !this.entriesService.selection.isSelected(node)
        ) {
            this.entriesService.selection.clear();
            this.entriesService.selection.select(node);
        }
        this.isDragging = true;
    }

    onDragEnded() {
        this.isDragging = false;
    }

    /**
     * Util function to check if a node allows inserting new children.
     *
     * @param flatNode
     */
    isValidInsertTarget(flatNode: DynamicFlatNode): boolean {
        // custom validation callback defined?
        if (this.treeNodeService.getCustomIsValidTargetCallback()) {
            return this.treeNodeService.getCustomIsValidTargetCallback()(flatNode.item as Node);
        }
        if (flatNode.item?.mediatype) {
            return flatNode.item.mediatype === 'collection' || flatNode.item.mediatype === 'folder';
        }
        return false;
    }

    /**
     * Util function to check if a node is a valid source.
     *
     * @param flatNode
     */
    isValidSource(flatNode: DynamicFlatNode): boolean {
        // custom validation callback defined?
        if (this.treeNodeService.getCustomIsValidSourceCallback()) {
            return this.treeNodeService.getCustomIsValidSourceCallback()(flatNode.item as Node);
        }
        return (
            flatNode.item?.mediatype === 'collection' ||
            flatNode.item?.type === RestConstants.CCM_TYPE_IO
        );
    }

    // HELPER FUNCTIONS
    /**
     * Helper function to initialize the tree.
     */
    private async initializeTree(): Promise<void> {
        this.treeControl = new FlatTreeControl<DynamicFlatNode>(this.getLevel, this.isExpandable);
        this.dataSource = new DynamicDataSource(this.treeControl, this.treeNodeService);
        // Base "already initialized" on the rendered data (currentData), not dataMap: a global
        // nodesChanged can populate dataMap (via refreshTree) before the tree is built, leaving
        // currentData empty — that would otherwise skip init and render a blank tree permanently.
        const alreadyInitialized = this.treeNodeService.getCurrentData().length > 0;
        if (!alreadyInitialized) {
            // discard any dataMap entries populated prematurely, then build from the data source
            this.treeNodeService.resetData();
            const nodes: Node[] = this.entriesService.dataSource.getData() as Node[];
            await this.treeNodeService.initializeTreeData(nodes);
        }
        this.dataSource.data = this.treeNodeService.getCurrentData();
        if (!alreadyInitialized) {
            if (this.entriesService.treeConfig?.expandAll) {
                this.expandAllNodes();
            } else {
                // find a first level element that can be expanded and expand it
                const firstLevelElement = this.dataSource.data.find(
                    (d) => d.level === 0 && d.expandable,
                );
                if (firstLevelElement) {
                    this.treeControl.expand(firstLevelElement);
                    await this.updateTree([firstLevelElement.item as Node]);
                }
            }
        } else {
            // restore the previously existing expanded states
            for (const nodeId of this.treeNodeService.getExpandedNodes()) {
                const element = this.dataSource.data
                    .slice()
                    .reverse()
                    .find((d) => d.item.ref.id === nodeId);
                if (element) {
                    this.treeControl.expansionModel.select(element);
                }
            }
        }
        this.treeInitialized.set(true);
        // may run while the view is still being created, so the check is only scheduled
        this.changeDetectorRef.markForCheck();
    }

    /**
     * Takes the draft tree from the data source again. A row that keeps its level and whether it
     * has children keeps its flat node, so it is neither rendered again nor collapsed.
     */
    private async applyData(): Promise<void> {
        const previous = new Map(this.dataSource.data.map((node) => [node.item.ref.id, node]));
        this.treeNodeService.resetData();
        await this.treeNodeService.initializeTreeData(
            this.entriesService.dataSource.getData() as Node[],
        );
        const dataMap = this.treeNodeService.getDataMap();
        const rendered: DynamicFlatNode[] = [];
        const add = (node: Partial<Node>, level: number) => {
            const expandable = this.treeNodeService.isExpandable(node);
            const kept = previous.get(node.ref.id);
            // the tree picks the template of a row, with or without toggle, only when creating it
            const flatNode =
                kept?.level === level && kept.expandable === expandable
                    ? kept
                    : new DynamicFlatNode(node, level, expandable);
            flatNode.item = node;
            rendered.push(flatNode);
            if (expandable && this.treeControl.isExpanded(flatNode)) {
                dataMap.get(node.ref.id)?.forEach((child) => add(child, level + 1));
            }
        };
        this.treeNodeService.getCurrentData().forEach((root) => add(root.item, 0));
        this.treeNodeService.setCurrentData(rendered);
        this.dataSource.data = rendered;
        this.changeDetectorRef.detectChanges();
    }

    /**
     * Renders every node of the initial data that has children in the data as expanded. The
     * children are put into the rendered list directly, which is what a restored expansion does as
     * well, so the expansion model is filled before the tree listens to it.
     */
    private expandAllNodes(): void {
        const dataMap = this.treeNodeService.getDataMap();
        const rendered: DynamicFlatNode[] = [];
        const expanded: DynamicFlatNode[] = [];
        const visited = new Set<string>();
        const add = (flatNode: DynamicFlatNode) => {
            rendered.push(flatNode);
            const id = flatNode.item.ref.id;
            const children = dataMap.get(id) ?? [];
            if (!children.length || visited.has(id)) {
                return;
            }
            visited.add(id);
            flatNode.expandable = true;
            expanded.push(flatNode);
            this.treeNodeService.expandNode(flatNode.item);
            children.forEach((child) =>
                add(
                    new DynamicFlatNode(
                        child,
                        flatNode.level + 1,
                        this.treeNodeService.isExpandable(child),
                    ),
                ),
            );
        };
        this.dataSource.data.forEach(add);
        this.treeNodeService.setCurrentData(rendered);
        this.dataSource.data = rendered;
        this.treeControl.expansionModel.select(...expanded);
    }

    /**
     * Helper function to update given nodes of the tree.
     */
    private async updateTree(nodes: Node[]): Promise<void> {
        for (const node of nodes) {
            await this.triggerNodeUpdate(
                [RestConstants.CM_TYPE_FOLDER, RestConstants.CCM_TYPE_MAP].includes(node.type)
                    ? node.ref.id
                    : node.parent?.id ?? node.ref.id,
            );
        }
        this.changeDetectorRef.detectChanges();
    }

    /**
     * Helper function as a workaround to trigger node updates by toggling the node expansion twice.
     *
     * @param nodeId
     */
    private async triggerNodeUpdate(nodeId: string): Promise<void> {
        const treeElement = this.treeNodeService
            .getCurrentData()
            .find((d) => d.item.ref.id === nodeId);
        if (treeElement) {
            const isExpanded = this.treeControl.isExpanded(treeElement);
            await this.dataSource.toggleNode(treeElement, !isExpanded);
            await this.dataSource.toggleNode(treeElement, isExpanded);
        }
    }

    /**
     * Helper function to get the parent node of a given node in the tree.
     *
     * @param node
     */
    private getParentNode(node: DynamicFlatNode): DynamicFlatNode | null {
        const parentId = node.item.parent?.id;
        if (!parentId) {
            return null;
        }
        const treeElement: DynamicFlatNode = this.treeNodeService
            .getCurrentData()
            .find((d) => d.item.ref.id === parentId);
        if (!treeElement) {
            return null;
        }
        return treeElement;
    }
}
