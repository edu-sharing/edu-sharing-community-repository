import { SelectionModel } from '@angular/cdk/collections';
import { EventEmitter, inject, Injectable, signal } from '@angular/core';
import { BehaviorSubject } from 'rxjs';
import { Node, RestConstants } from 'ngx-edu-sharing-api';
import {
    ClickSource,
    CtrlClickBehavior,
    FetchEvent,
    GridConfig,
    InteractionType,
    ListDragGropConfig,
    ListEventInterface,
    ListOptions,
    ListSortConfig,
    NodeClickEvent,
    NodeEntriesDisplayType,
    TableConfig,
    TreeConfig,
} from '../node-entries/entries-model';
import { NodeDataSource } from '../node-entries/node-data-source';
import {
    NodeEntriesGlobalService,
    PaginationStrategy,
} from '../node-entries/node-entries-global.service';

import { OptionItem, Scope } from '../types/option-item';
import { ListItem, ListItemSort } from '../types/list-item';
import { UIService } from './ui.service';
import { NodeDataSourceRemote } from '../node-entries/node-data-source-remote';
import { delay, map } from 'rxjs/operators';
import { DropdownComponent } from '../dropdown/dropdown.component';
import { Toast } from './abstract/toast.service';
import { NodeEntriesDataType } from '../node-entries/data-type';

/**
 Custom selection model which adds the click source of the selection.
 USED IN EXTENSIONS!
 */
export class CustomSelectionModel<T> extends SelectionModel<T> {
    private _clickSource: ClickSource;
    /**
     * used in extensions
     */
    readonly changedClickSource = this.changed.pipe(
        delay(0),
        map((c) => {
            return { ...c, clickSource: this._clickSource };
        }),
    );
    deselect(...values: T[]) {
        this._clickSource = null;
        return super.deselect(...values);
    }

    toggle(value: T) {
        this._clickSource = null;
        return super.toggle(value);
    }

    clear() {
        this._clickSource = null;
        return super.clear();
    }

    select(...values: T[]) {
        this._clickSource = null;
        return super.select(...values);
    }

    /**
     * used in extensions
     * @param value
     */
    set clickSource(value: ClickSource) {
        this._clickSource = value;
    }
}

@Injectable()
export class NodeEntriesService<T extends NodeEntriesDataType> {
    private uiService = inject(UIService);
    private toast = inject(Toast);
    private entriesGlobal = inject(NodeEntriesGlobalService);

    list: ListEventInterface<T>;
    readonly dataSource$ = new BehaviorSubject<NodeDataSource<T> | null>(null);
    readonly paginationStrategy$ = new BehaviorSubject<PaginationStrategy | null>(null);
    /**
     * scope the current list is in, e.g. workspace
     * This is used for additional config injection based on the scope
     */
    scope: Scope;
    globalOptionsPosition: 'before' | 'after';
    get dataSource(): NodeDataSource<T> {
        return this.dataSource$.value;
    }
    set dataSource(value: NodeDataSource<T>) {
        this.dataSource$.next(value);
    }
    get paginationStrategy(): PaginationStrategy {
        return (
            this.paginationStrategy$.value || this.entriesGlobal.getPaginationStrategy(this.scope)
        );
    }
    set paginationStrategy(paginationStrategy: PaginationStrategy) {
        this.paginationStrategy$.next(paginationStrategy);
    }
    /**
     * Subject that reflects the current columns configuration.
     *
     * Updated when loading configuration and through user interaction.
     */
    columnsSubject = new BehaviorSubject<{ columns: ListItem[]; fromUser: boolean }>(null);
    get columns(): ListItem[] {
        return this.columnsSubject.value?.columns;
    }
    set columns(columns: ListItem[]) {
        this.columnsSubject.next({ columns, fromUser: true });
    }
    configureColumns: boolean;
    displayType: NodeEntriesDisplayType;
    selection = new CustomSelectionModel<T>(true, []);
    /** whether the host wants to offer "select all results" when the list is only partly loaded */
    readonly allowSelectAllResults = signal(false);
    /**
     * the user chose to select all results (not only the loaded page). Reset on every selection or
     * data change, since the selection itself still only holds the loaded entries
     */
    readonly allResultsSelected = signal(false);
    elementInteractionType: InteractionType;
    /** See `NodeEntriesWrapperComponent.primaryActionLabel`. */
    primaryActionLabel: string | null = null;
    options$ = new BehaviorSubject<ListOptions>(null);
    get options() {
        return this.options$.value;
    }
    set options(options: ListOptions) {
        this.options$.next(options);
    }
    checkbox: boolean;
    /** See `NodeEntriesWrapperComponent.keyboardSelection`. */
    keyboardSelection = false;
    globalOptionsSubject = new BehaviorSubject<OptionItem[]>([]);
    set globalOptions(globalOptions: OptionItem[]) {
        this.globalOptionsSubject.next(globalOptions);
    }
    sortSubject = new BehaviorSubject<ListSortConfig>(void 0);
    get sort(): ListSortConfig {
        return this.sortSubject.value;
    }
    set sort(value: ListSortConfig) {
        this.sortSubject.next(value);
    }
    sortChange: EventEmitter<ListSortConfig>;
    dragDrop: ListDragGropConfig<T>;
    clickItem: EventEmitter<NodeClickEvent<T>>;
    dblClickItem: EventEmitter<NodeClickEvent<T>>;
    fetchData: EventEmitter<FetchEvent>;
    readonly gridConfig$ = new BehaviorSubject<GridConfig | null>(null);
    readonly tableConfig$ = new BehaviorSubject<TableConfig>(null);
    readonly treeConfig$ = new BehaviorSubject<TreeConfig>(null);
    get gridConfig() {
        return this.gridConfig$.value;
    }
    set gridConfig(value: GridConfig) {
        this.gridConfig$.next(value);
    }
    get tableConfig() {
        return this.tableConfig$.value;
    }
    set tableConfig(value: TableConfig) {
        this.tableConfig$.next(value);
    }
    get treeConfig() {
        return this.treeConfig$.value;
    }
    set treeConfig(value: TreeConfig) {
        this.treeConfig$.next(value);
    }
    get primaryInstance(): boolean {
        return this.entriesGlobal.getPrimaryInstance() === this;
    }
    set primaryInstance(value: boolean) {
        if (value) {
            this.entriesGlobal.setPrimaryInstance(this);
        }
    }
    singleClickHint: 'dynamic' | 'static';
    ctrlClickBehavior: CtrlClickBehavior = 'multiselect';
    disableInfiniteScroll: boolean;
    infiniteScrollWindow = true;
    showIconColumn = new BehaviorSubject(true);
    showActions = new BehaviorSubject(true);

    onClicked({ event, ...data }: NodeClickEvent<T> & { event: MouseEvent | KeyboardEvent }) {
        // 'emit' disables keyboard-modified multi-selection (ctrl/cmd + shift range) entirely
        if ((event.ctrlKey || event.metaKey) && this.ctrlClickBehavior === 'multiselect') {
            this.selection.toggle(data.element);
        } else if (event.shiftKey && this.ctrlClickBehavior === 'multiselect') {
            this.expandSelectionTo(data.element);
        } else {
            this.clickItem.emit({
                ...data,
                ctrlKey: event.ctrlKey || event.metaKey,
                shiftKey: event.shiftKey,
            });
        }
    }

    /**
     * Enter and Space on a focused entry while `keyboardSelection` is on: Enter opens the entry
     * like a double click, Space toggles it in the selection like a click with the control key.
     * With `ctrlClickBehavior` `emit`, Shift + Space is reported like a click with the shift key,
     * so the host can select the range from its anchor. For these keys the default action (a
     * button click, page scrolling) is prevented, all other keys keep their behavior.
     *
     * Returns nothing on purpose: a template event handler returning `false` would prevent the
     * default action of every other key, e.g. Tab.
     */
    onEntryKeydown(event: KeyboardEvent, element: T, source: ClickSource): void {
        if (!this.keyboardSelection || event.ctrlKey || event.metaKey || event.altKey) {
            return;
        }
        if (event.key === 'Enter') {
            event.preventDefault();
            this.dblClickItem.emit({ element, source });
        } else if (event.key === ' ') {
            event.preventDefault();
            if (this.ctrlClickBehavior === 'multiselect') {
                this.selection.toggle(element);
            } else {
                this.clickItem.emit({
                    element,
                    source,
                    ctrlKey: !event.shiftKey,
                    shiftKey: event.shiftKey,
                });
            }
        }
    }

    /**
     * `primaryActionLabel` for the entry, or `null` (title only) for collections and folders and
     * outside `InteractionType.Emitter`, where activating an entry does not run the host's action.
     */
    getPrimaryActionLabel(entry: T): string | null {
        const mediatype = (entry as Node)?.mediatype;
        if (
            !this.primaryActionLabel ||
            this.elementInteractionType !== InteractionType.Emitter ||
            !mediatype ||
            ['collection', 'folder'].includes(mediatype)
        ) {
            return null;
        }
        return this.primaryActionLabel;
    }

    onCheckboxChanged(node: T, checked: boolean) {
        if (this.uiService.shiftKeyPressed) {
            this.expandSelectionTo(node);
        }

        if (checked !== this.selection.isSelected(node)) {
            this.selection.toggle(node);
        }
    }

    toggleSelectAll() {
        if (this.isAllSelected()) {
            this.selection.clear();
        } else {
            this.selectAll();
        }
    }

    /**
     * all loaded entries are selected, but more results exist (paginated lists only, with an
     * infinite scroll the user can just load the rest)
     */
    canSelectAllResults(): boolean {
        const dataSource = this.dataSource;
        return (
            this.allowSelectAllResults() &&
            !!dataSource &&
            this.paginationStrategy !== 'infinite-scroll' &&
            dataSource.getTotal() > dataSource.getData().length &&
            this.selection.hasValue() &&
            this.isAllSelected()
        );
    }

    selectAllResults() {
        if (this.canSelectAllResults()) {
            this.allResultsSelected.set(true);
        }
    }

    resetAllResultsSelected() {
        if (this.allResultsSelected()) {
            this.allResultsSelected.set(false);
        }
    }

    loadMore(source: 'button' | 'scroll'): boolean {
        if (this.paginationStrategy !== 'infinite-scroll') {
            return false;
        }
        if (source === 'scroll' && this.disableInfiniteScroll) {
            return false;
        }
        // TODO: focus next item when triggered via button.
        if (this.dataSource instanceof NodeDataSourceRemote) {
            return (this.dataSource as NodeDataSourceRemote).loadMore();
        } else {
            if (this.dataSource.hasMore()) {
                this.fetchData.emit({
                    offset: this.dataSource.getData().length,
                    reset: false,
                });
                return true;
            } else {
                return false;
            }
        }
    }

    private selectAll() {
        this.selection.select(...this.dataSource.getData());
    }

    private isAllSelected(): boolean {
        return this.dataSource.getData().every((node) => this.selection.isSelected(node));
    }

    private expandSelectionTo(node: T) {
        const nodeIndex = this.dataSource.getData().indexOf(node);
        const selectionIndexes = this.selection.selected
            .map((node) => this.dataSource.getData().indexOf(node))
            .filter((index) => index >= 0);
        if (Math.min(...selectionIndexes) < nodeIndex) {
            for (let i = Math.min(...selectionIndexes) + 1; i <= nodeIndex; i++) {
                this.selection.select(this.dataSource.getData()[i]);
            }
        } else if (Math.max(...selectionIndexes) > nodeIndex) {
            for (let i = nodeIndex; i < Math.max(...selectionIndexes); i++) {
                this.selection.select(this.dataSource.getData()[i]);
            }
        }
    }

    openDropdown(dropdown: DropdownComponent, node: T, onDone: () => void = null) {
        if (!this.selection.selected.includes(node)) {
            this.selection.clear();
            this.selection.select(node);
        }
        // Wait for the menu to reflect changed options.
        setTimeout(() => {
            dropdown.callbackObjects = this.selection.selected as unknown as Node[];
            dropdown.ngOnChanges();
            if (dropdown.canShowDropdown()) {
                if (onDone) {
                    onDone();
                }
            } else {
                this.toast.toast('NO_AVAILABLE_OPTIONS');
            }
        });
    }

    getSortColumns() {
        return this.sort?.columns?.filter((c) => {
            const result = this.columns
                ?.concat(
                    new ListItemSort('NODE', 'score'),
                    new ListItemSort('NODE', RestConstants.CCM_PROP_COLLECTION_ORDERED_POSITION),
                    new ListItemSort('NODE', RestConstants.CM_PROP_TITLE),
                    new ListItemSort('NODE', RestConstants.CM_NAME),
                    new ListItemSort('NODE', RestConstants.CM_PROP_C_CREATED),
                    new ListItemSort('NODE', RestConstants.CM_MODIFIED_DATE),
                    new ListItemSort('NODE', RestConstants.CCM_PROP_REPLICATIONMODIFIED),
                    new ListItemSort('NODE', RestConstants.CCM_PROP_REPLICATIONSOURCETIMESTAMP),
                )
                .some((c2) => c.type === c2.type && c2.name === c.name);
            if (!result && !this.configureColumns) {
                return this.sort?.columns;
                /*
                    const warning =
                        'Sort field ' +
                        c.name +
                        ' was specified but is not present as a column. ' +
                        'It will be ignored. Please also configure this field in the <lists> section';
                    if (!displayedWarnings.includes(warning)) {
                        console.warn(warning);
                        displayedWarnings.push(warning);
                    }*/
            }
            return result;
        });
    }
}
