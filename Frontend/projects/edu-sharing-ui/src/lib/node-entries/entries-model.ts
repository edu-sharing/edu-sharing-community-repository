import { Sort } from '@angular/material/sort';

import { SelectionModel } from '@angular/cdk/collections';
import { CustomOptions, OptionItem, Scope, Target } from '../types/option-item';
import { ListItem, ListItemSort } from '../types/list-item';
import { CanDrop, DragData, DropAction } from '../types/drag-drop';
import { Node } from 'ngx-edu-sharing-api';
import { ActionbarComponent } from '../actionbar/actionbar.component';
import { Observable } from 'rxjs';
import { NodeEntriesDataType } from './data-type';

export type NodeRoot =
    | 'MY_FILES'
    | 'COLLECTION_HOME'
    | 'SHARED_FILES'
    | 'WORKFLOW_RECEIVE'
    | 'RECYCLE'
    | 'ALL_FILES';

export enum NodeEntriesDisplayType {
    Table,
    Grid,
    SmallGrid,
    Tree,
}

export enum InteractionType {
    // create router link
    DefaultActionLink,
    // emit an event
    Emitter,
    None,
}

export type ListOptions = { [key in Target]?: OptionItem[] };
export type ListOptionsConfig = {
    /**
     * The actionbar(s) that receive the computed options. Pass an array to drive several
     * actionbars from the same options (e.g. a toggles-only bar plus an actions-only sticky
     * selection bar); they all stay in sync with the selection via the options helper.
     */
    actionbar?: ActionbarComponent | ActionbarComponent[];
    parent?: Node;
    customOptions?: CustomOptions;
    /** Scope for the options; defaults to the list's own `scope`. */
    scope?: Scope;
};

export interface ListSortConfig extends Sort {
    columns: ListItemSort[];
    allowed?: boolean;
    /**
     * Offers no choice of the sort criterion: the order is set elsewhere and only the toggle for
     * arranging the entries by hand is shown.
     */
    hideSortSelection?: boolean;
    /**
     * Offers no toggle for arranging the entries by hand: the host switches the mode through
     * `customSortingInProgress` itself.
     */
    hideCustomSortToggle?: boolean;
    customSortingInProgress?: boolean;
}

export type DropTarget = Node | NodeRoot;

/** where dropped nodes go relative to the target: as its sibling before or after it, or inside it */
export type DropPosition = 'before' | 'after' | 'inside';

export interface DropSource<T extends NodeEntriesDataType> {
    element: T[];
    // sourceList: ListEventInterface<T>;
    mode: DropAction;
    /** only reported with `ListDragGropConfig.dropPositions` */
    position?: DropPosition;
}

export interface ListDragGropConfig<T extends NodeEntriesDataType> {
    dragAllowed: boolean;
    dropAllowed?: (dragData: DragData<T>) => CanDrop;
    dropped?: (target: Node, source: DropSource<NodeEntriesDataType>) => void;
    /** whether a drop reports `DropSource.position` (tree only for now) */
    dropPositions?: boolean;
    /** whether entries are dragged by a handle only, leaving the row free for its content */
    dragHandle?: boolean;
}

export type CtrlClickBehavior = 'multiselect' | 'emit';

export enum ClickSource {
    Preview,
    Icon,
    Metadata,
    Comments,
    Overlay,
    Dropdown, // keep: used in extensions
}

export type NodeClickEvent<T extends NodeEntriesDataType> = {
    element: T;
    source: ClickSource;
    attribute?: ListItem; // only when source === Metadata
    ctrlKey?: boolean;
    /** whether the shift key was held, reported by lists that leave range selections to the host */
    shiftKey?: boolean;
};
export type FetchEvent = {
    offset: number;
    amount?: number;
    /**
     * is a reset of the current data required?
     * this should be true if this was a pagination request
     */
    reset?: boolean;
};
export type GridLayout = 'grid' | 'scroll';
export type GridConfig = {
    /**
     * max amount of rows that should be visible, unset for no limit
     */
    maxRows?: number;
    /**
     * layout, defaults to 'grid'
     * 'scroll' may only be used when maxRows is not set
     */
    layout?: GridLayout;
};
export type TableConfig = {
    /* avg. column width for table layouts. */
    dataColumnWidth?: number;
    /**
     * how the columns should be shown (in table mode)
     * limit: limits the max amount based on the avgColumnWidth
     * scroll: horizontal scrolling
     */
    dataColumnLayout: 'scroll' | 'limit';
    /** whether to render the table header row; defaults to true when omitted */
    headers?: boolean;
    /**
     * whether the header of the checkbox column holds a checkbox selecting or deselecting all
     * entries; defaults to true when omitted
     */
    selectAll?: boolean;
};
export type TreeConfig = {
    /**
     * i18n key for the accessible name of the tree, naming the content it holds
     * (falls back to a generic label)
     */
    label?: string;
    /**
     * whether multiple selection is allowed
     */
    multipleSelection?: boolean;
    /**
     * whether starting to drag a node selects it; defaults to true. A host that reacts to the
     * selection (e.g. by opening a sidebar) sets this to false so a drag leaves the selection alone.
     */
    selectOnDrag?: boolean;
    /**
     * whether to display the file name instead of the title
     */
    showFileName?: boolean;
    /**
     * whether the parents should be selected as well when selecting a node
     */
    selectParents?: boolean;
    /**
     * whether the tree acts as source (pick nodes) or target (pick destination folder)
     */
    selectionMode?: 'source' | 'target';
    /**
     * whether a click on a node is reported through `clickItem` (and the host decides about the
     * selection) even without checkboxes. Without checkboxes the tree otherwise picks the node
     * itself according to `selectionMode`.
     */
    emitClicks?: boolean;
    /**
     * callback to validate which nodes are valid drag sources
     */
    isValidSourceCallback?: (node: Node) => boolean;
    /** whether to show file nodes in the tree (default: true) */
    showFiles?: boolean;
    /** whether to include resolved inherited access when loading children */
    includeResolveInheritedAccess?: boolean;
    /** node attribute used to determine the initial selection state */
    initialSelectionAttribute?: string;
    /** nodes for which neither the options button nor the context menu is offered */
    hasNoOptions?: (node: Node) => boolean;
    /**
     * whether every node whose children are part of the given data starts expanded, so a tree
     * that was built from a complete set of paths shows all of them
     */
    expandAll?: boolean;
    /** nodes that are shown in a subdued colour, e.g. because they only lead to other nodes */
    isMuted?: (node: Node) => boolean;
    /**
     * whether the data source holds a draft of the complete tree that does not exist on the
     * server yet; the tree then follows each emission of the data source
     */
    draftData?: boolean;
};

/** context of the `treeNodeContent` template of a tree: the node of the row and its level */
export type TreeNodeContentContext = {
    $implicit: Node;
    level: number;
};

export interface ListEventInterface<T extends NodeEntriesDataType> {
    updateNodes(nodes: void | T[]): void;

    onDisplayTypeChange(): Observable<NodeEntriesDisplayType>;

    getDisplayType(): NodeEntriesDisplayType;

    /** Whether the entries show a checkbox to select them. */
    hasCheckboxes?(): boolean;

    /** Emits whenever the checkboxes are shown or hidden. */
    onCheckboxChange?(): Observable<boolean>;

    setDisplayType(displayType: NodeEntriesDisplayType): void;

    showReorderColumnsDialog(): void;

    addVirtualNodes(virtual: T[], options?: { select: boolean }): void;

    setOptions(options: ListOptions): void;

    /**
     * activate option (dropdown) generation
     */
    initOptionsGenerator(config: ListOptionsConfig): void | Promise<void>;

    selectAll(): void;

    getSelection(): SelectionModel<T>;

    /**
     * triggered when nodes/objects are deleted and should not be shown in the list anymore
     */
    deleteNodes(objects: T[]): void;
}
