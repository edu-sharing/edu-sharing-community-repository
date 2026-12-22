import { SelectionModel } from '@angular/cdk/collections';
import { ApplicationRef, Injector, signal } from '@angular/core';
import { TestBed } from '@angular/core/testing';
import { Node, ProposalNode } from 'ngx-edu-sharing-api';
import { OptionItem, Scope } from 'ngx-edu-sharing-ui';
import { RestConstants } from '../../../core-module/rest/rest-constants';
import { CollectionContentComponent } from './collection-content.component';

const OPTIONS = ['OPTIONS.CUT', 'OPTIONS.COPY', 'OPTIONS.INVITE', 'OPTIONS.ADD_SHORTCUT'];

function collection(id: string): Node {
    return { ref: { id }, aspects: [RestConstants.CCM_ASPECT_COLLECTION] } as unknown as Node;
}

function material(id: string): Node {
    return { ref: { id }, aspects: [RestConstants.CCM_ASPECT_IO_REFERENCE] } as unknown as Node;
}

/**
 * Runs the filter of the selection bar's options on the given selection, with the delete right
 * on every node, and returns the names of the options that remain. The regular delete options
 * are left out: each of them only covers one kind of node.
 */
function optionsFor(nodes: Node[]): string[] {
    const options = OPTIONS.map((name) => new OptionItem(name, 'icon', (): void => undefined));
    const host = {
        nodeHelper: {
            isNodeCollection: (node: Node) =>
                node.aspects.includes(RestConstants.CCM_ASPECT_COLLECTION),
            getNodesRight: () => true,
        },
    };
    (CollectionContentComponent.prototype as any).removeOptionsUnsupportedForSelection.call(
        host,
        options,
        nodes,
    );
    return options.map((option) => option.name);
}

describe('CollectionContentComponent selection options', () => {
    it('keeps every option for a single collection', () => {
        expect(optionsFor([collection('a')])).toEqual(OPTIONS);
    });

    it('offers cut and copy for several collections, without invite and shortcut', () => {
        const names = optionsFor([collection('a'), collection('b')]);
        expect(names).toContain('OPTIONS.CUT');
        expect(names).toContain('OPTIONS.COPY');
        expect(names).not.toContain('OPTIONS.INVITE');
        expect(names).not.toContain('OPTIONS.ADD_SHORTCUT');
        expect(names).not.toContain('OPTIONS.DELETE');
    });

    it('offers cut, copy and invite for several materials, without shortcut', () => {
        const names = optionsFor([material('a'), material('b')]);
        expect(names).toContain('OPTIONS.CUT');
        expect(names).toContain('OPTIONS.COPY');
        expect(names).toContain('OPTIONS.INVITE');
        expect(names).not.toContain('OPTIONS.ADD_SHORTCUT');
    });

    it('offers cut, copy and a combined delete for collections and materials together', () => {
        const names = optionsFor([collection('a'), material('b')]);
        expect(names).toContain('OPTIONS.CUT');
        expect(names).toContain('OPTIONS.COPY');
        expect(names).not.toContain('OPTIONS.INVITE');
        expect(names).not.toContain('OPTIONS.ADD_SHORTCUT');
        expect(names).toContain('OPTIONS.DELETE');
    });
});

describe('CollectionContentComponent created collections', () => {
    /** a collection created below `parentId` */
    function created(id: string, parentId: string): Node {
        return { ...collection(id), collection: {}, parent: { id: parentId } } as unknown as Node;
    }

    /** Runs the selection on a page that shows `shownId` and returns the spy on the list. */
    function selectOn(shownId: string, nodes: Node[]): jasmine.Spy {
        const addVirtualNodes = jasmine.createSpy('addVirtualNodes');
        const prototype = CollectionContentComponent.prototype as any;
        const host = {
            collection: collection(shownId),
            isRootLevel: false,
            createdCollections: nodes,
            createdCollectionsUntil: Date.now() + 5000,
            listCollections: { addVirtualNodes },
            elementRef: { nativeElement: document.createElement('div') },
            injector: TestBed.inject(Injector),
            isChildOfShownCollection: prototype.isChildOfShownCollection,
        };
        prototype.selectCreatedCollections.call(host);
        return addVirtualNodes;
    }

    it('shows the created collections selected', () => {
        const addVirtualNodes = selectOn('parent', [created('created', 'parent')]);
        expect(addVirtualNodes).toHaveBeenCalledTimes(1);
        const [nodes, options] = addVirtualNodes.calls.mostRecent().args;
        expect(nodes.map((node: Node) => node.ref.id)).toEqual(['created']);
        expect(options).toEqual({ select: true });
    });

    it('does not list a created collection inside itself once it is opened', () => {
        const addVirtualNodes = selectOn('created', [created('created', 'parent')]);
        expect(addVirtualNodes).not.toHaveBeenCalled();
    });
});

describe('CollectionContentComponent proposals', () => {
    function proposal(id: string): ProposalNode {
        return {
            ref: { id },
            type: 'ccm:io',
            aspects: [],
            proposal: { ref: { id: 'proposal-' + id } },
        } as unknown as ProposalNode;
    }

    /** a list as the page sees it, backed by a real selection model */
    function list<T>(): { getSelection: () => SelectionModel<T> } {
        const selection = new SelectionModel<T>(true);
        return { getSelection: () => selection };
    }

    /**
     * The page with its lists of sub-collections, materials and proposals in the tile view, and a
     * sidebar that records what it is asked to show.
     */
    function createHost() {
        const host = Object.create(CollectionContentComponent.prototype);
        Object.assign(host, {
            listCollections: list<Node>(),
            listReferences: list<Node>(),
            listTree: undefined,
            proposals: { listProposals: list<ProposalNode>() },
            viewState: { viewType: () => 'grid' },
            elementRef: { nativeElement: document.createElement('div') },
            nodeHelper: {
                isNodeCollection: (node: Node) =>
                    !!node.aspects?.includes(RestConstants.CCM_ASPECT_COLLECTION),
            },
            editorialSidebarService: {
                scope: signal(null),
                nodes: signal<Node[]>(null),
                showEntryList: jasmine.createSpy('showEntryList'),
                close: jasmine.createSpy('close'),
            },
        });
        return host;
    }

    const selected = (host: any, name: string): string[] => {
        const target = name === 'proposals' ? host.proposals.listProposals : host[name];
        return target.getSelection().selected.map((node: Node) => node.ref.id);
    };

    it('recognizes a proposal by the proposal it carries or by its type', () => {
        const host = createHost();
        expect(host.isProposal(proposal('p'))).toBeTrue();
        expect(
            host.isProposal({ type: RestConstants.CCM_TYPE_COLLECTION_PROPOSAL } as Node),
        ).toBeTrue();
        expect(host.isProposal(material('m'))).toBeFalse();
    });

    it('selects a clicked proposal alone and shows its actions & options', () => {
        const host = createHost();
        host.listCollections.getSelection().select(collection('c'));
        const p = proposal('p');
        host.selectClickedNode({ element: p });
        expect(selected(host, 'proposals')).toEqual(['p']);
        expect(selected(host, 'listCollections')).toEqual([]);
        expect(host.editorialSidebarService.showEntryList).toHaveBeenCalledWith([p]);
    });

    it('keeps the selection when the only selected proposal is clicked again', () => {
        const host = createHost();
        const p = proposal('p');
        host.selectClickedNode({ element: p });
        host.editorialSidebarService.showEntryList.calls.reset();
        host.selectClickedNode({ element: p });
        expect(selected(host, 'proposals')).toEqual(['p']);
        expect(host.editorialSidebarService.showEntryList).not.toHaveBeenCalled();
    });

    it('drops the selected proposals when a material is clicked', () => {
        const host = createHost();
        host.selectClickedNode({ element: proposal('p') });
        host.selectClickedNode({ element: material('m') });
        expect(selected(host, 'listReferences')).toEqual(['m']);
        expect(selected(host, 'proposals')).toEqual([]);
    });

    it('drops the selected content when proposals are selected', () => {
        const host = createHost();
        host.listCollections.getSelection().select(collection('c'));
        host.listReferences.getSelection().select(material('m'));
        const p = proposal('p');
        host.onProposalsSelectionChange([p]);
        expect(selected(host, 'listCollections')).toEqual([]);
        expect(selected(host, 'listReferences')).toEqual([]);
        expect(host.editorialSidebarService.showEntryList).toHaveBeenCalledWith([p]);
    });

    it('closes the sidebar when the proposals it describes are deselected', () => {
        const host = createHost();
        host.editorialSidebarService.nodes.set([proposal('p')]);
        host.onProposalsSelectionChange([]);
        expect(host.editorialSidebarService.close).toHaveBeenCalled();
    });

    it('keeps the sidebar of other nodes when no proposal is selected', () => {
        const host = createHost();
        host.editorialSidebarService.nodes.set([collection('c')]);
        host.onProposalsSelectionChange([]);
        expect(host.editorialSidebarService.close).not.toHaveBeenCalled();
    });

    it('drops the selected proposals once content is selected, but not without', () => {
        const host = createHost();
        host.proposals.listProposals.getSelection().select(proposal('p'));
        host.clearProposalsWhenContentSelected();
        expect(selected(host, 'proposals')).toEqual(['p']);
        host.listReferences.getSelection().select(material('m'));
        host.clearProposalsWhenContentSelected();
        expect(selected(host, 'proposals')).toEqual([]);
    });
});

describe('CollectionContentComponent range selection of sub-collections and materials', () => {
    const shown = ['a', 'b', 'c', 'd', 'e'].map((id) => collection(id));
    const materials = ['m1', 'm2', 'm3'].map((id) => material(id));

    /**
     * The tile view with the shown sub-collections and materials, and a sidebar that records what
     * it shows.
     */
    function createHost() {
        const host = Object.create(CollectionContentComponent.prototype);
        const selection = new SelectionModel<Node>(true);
        const referencesSelection = new SelectionModel<Node>(true);
        Object.assign(host, {
            interactionType: 0,
            listCollections: { getSelection: () => selection },
            listReferences: { getSelection: () => referencesSelection },
            listTree: undefined,
            proposals: undefined,
            selectionAnchor: null,
            dataSourceCollections: { getData: () => shown },
            dataSourceReferences: { getData: () => materials },
            viewState: { viewType: () => 'grid' },
            elementRef: { nativeElement: document.createElement('div') },
            nodeHelper: {
                isNodeCollection: (node: Node) =>
                    !!node.aspects?.includes(RestConstants.CCM_ASPECT_COLLECTION),
            },
            editorialSidebarService: {
                scope: signal(null),
                showEntryList: jasmine.createSpy('showEntryList'),
            },
        });
        return host;
    }

    beforeEach(() => jasmine.clock().install());
    afterEach(() => jasmine.clock().uninstall());

    // a click on a sub-collection is held for a possible double click
    const click = (host: any, id: string, keys: { shiftKey?: boolean; ctrlKey?: boolean } = {}) => {
        host.onCollectionClick({ element: shown.find((node) => node.ref.id === id), ...keys });
        jasmine.clock().tick(150);
    };
    const clickMaterial = (
        host: any,
        id: string,
        keys: { shiftKey?: boolean; ctrlKey?: boolean } = {},
    ) => host.clickElementEvent({ element: materials.find((node) => node.ref.id === id), ...keys });
    const selected = (host: any): string[] =>
        host.listCollections.getSelection().selected.map((node: Node) => node.ref.id);
    const selectedMaterials = (host: any): string[] =>
        host.listReferences.getSelection().selected.map((node: Node) => node.ref.id);

    it('selects the range from the clicked anchor, in the order the tiles are shown', () => {
        const host = createHost();
        click(host, 'a');
        click(host, 'd', { shiftKey: true });
        expect(selected(host)).toEqual(['a', 'b', 'c', 'd']);
    });

    it('moves only the end of the range on further shift clicks', () => {
        const host = createHost();
        click(host, 'a');
        click(host, 'd', { shiftKey: true });
        click(host, 'c', { shiftKey: true });
        expect(selected(host)).toEqual(['a', 'b', 'c']);
    });

    it('ends the range with a regular click, which becomes the new anchor', () => {
        const host = createHost();
        click(host, 'a');
        click(host, 'd', { shiftKey: true });
        click(host, 'e');
        expect(selected(host)).toEqual(['e']);
        click(host, 'c', { shiftKey: true });
        expect(selected(host)).toEqual(['c', 'd', 'e']);
    });

    it('selects like a regular click while there is no anchor', () => {
        const host = createHost();
        click(host, 'c', { shiftKey: true });
        expect(selected(host)).toEqual(['c']);
    });

    it('adds the range to the selection together with the control key', () => {
        const host = createHost();
        click(host, 'e');
        click(host, 'a', { ctrlKey: true });
        click(host, 'b', { ctrlKey: true, shiftKey: true });
        expect(selected(host).sort()).toEqual(['a', 'b', 'e']);
    });

    it('reaches from an anchor among the sub-collections into the materials', () => {
        const host = createHost();
        click(host, 'd');
        clickMaterial(host, 'm2', { shiftKey: true });
        expect(selected(host)).toEqual(['d', 'e']);
        expect(selectedMaterials(host)).toEqual(['m1', 'm2']);
    });

    it('reaches from an anchor among the materials back into the sub-collections', () => {
        const host = createHost();
        clickMaterial(host, 'm1');
        click(host, 'e', { shiftKey: true });
        expect(selected(host)).toEqual(['e']);
        expect(selectedMaterials(host)).toEqual(['m1']);
    });

    it('adds a material to the selection with the control key', () => {
        const host = createHost();
        click(host, 'a');
        clickMaterial(host, 'm3', { ctrlKey: true });
        expect(selected(host)).toEqual(['a']);
        expect(selectedMaterials(host)).toEqual(['m3']);
    });

    it('enters a double clicked sub-collection without selecting it', () => {
        const host = createHost();
        host.nodeHelper.navigateToNode = jasmine.createSpy('navigateToNode');
        const event = { element: shown[1] };
        host.onCollectionClick(event);
        host.onCollectionClick(event);
        host.openCollection(event);
        jasmine.clock().tick(150);
        expect(selected(host)).toEqual([]);
        expect(host.editorialSidebarService.showEntryList).not.toHaveBeenCalled();
        expect(host.nodeHelper.navigateToNode).toHaveBeenCalledWith(event);
    });
});

describe('CollectionContentComponent sidebar following the selection', () => {
    function createHost(selection: Node[], shownInSidebar: Node[] = null) {
        const host = Object.create(CollectionContentComponent.prototype);
        Object.assign(host, {
            interactionType: 0,
            addInProgress: false,
            selection,
            sidebarSelectionSize: 0,
            translation: {
                instant: (key: string, params: { count: number }) => `${key}:${params.count}`,
            },
            liveAnnouncer: { announce: jasmine.createSpy('announce') },
            editorialSidebarService: {
                scope: signal(null),
                nodes: signal<Node[]>(shownInSidebar),
                sidebarOpened: signal(false),
                moveFocusOnOpen: signal(true),
                handleSelection: jasmine.createSpy('handleSelection'),
                close: jasmine.createSpy('close'),
            },
        });
        return host;
    }

    it('opens the sidebar for several selected nodes and hands them over', () => {
        const host = createHost([collection('a'), material('b')]);
        host.syncSidebarWithSelection();
        expect(host.editorialSidebarService.sidebarOpened()).toBeTrue();
        expect(host.editorialSidebarService.moveFocusOnOpen()).toBeFalse();
        const [change] = host.editorialSidebarService.handleSelection.calls.mostRecent().args;
        expect(change.source.selected.map((node: Node) => node.ref.id)).toEqual(['a', 'b']);
    });

    it('moves the focus into the sidebar for the first selected node only', () => {
        const host = createHost([collection('a')]);
        host.syncSidebarWithSelection();
        expect(host.editorialSidebarService.moveFocusOnOpen()).toBeTrue();
        host.selection = [collection('a'), material('b')];
        host.syncSidebarWithSelection();
        expect(host.editorialSidebarService.moveFocusOnOpen()).toBeFalse();
        host.selection = [material('b')];
        host.syncSidebarWithSelection();
        expect(host.editorialSidebarService.moveFocusOnOpen()).toBeFalse();
    });

    it('announces each change of the number of selected nodes', () => {
        const host = createHost([collection('a')]);
        const announced = () =>
            host.liveAnnouncer.announce.calls.allArgs().map(([message]: string[]) => message);
        host.syncSidebarWithSelection();
        host.selection = [collection('a'), material('b')];
        host.syncSidebarWithSelection();
        host.selection = [collection('a'), material('c')];
        host.syncSidebarWithSelection();
        host.selection = [];
        host.syncSidebarWithSelection();
        expect(announced()).toEqual([
            'COLLECTIONS.N_SELECTED:1',
            'COLLECTIONS.N_SELECTED:2',
            'COLLECTIONS.SELECTION_CLEARED:0',
        ]);
    });

    it('closes the sidebar once nothing is selected', () => {
        const host = createHost([], [material('b')]);
        host.syncSidebarWithSelection();
        expect(host.editorialSidebarService.close).toHaveBeenCalled();
    });

    it('keeps the sidebar of the selected proposals', () => {
        const proposal = { ref: { id: 'p' }, proposal: { ref: { id: 'x' } } } as unknown as Node;
        const host = createHost([], [proposal]);
        host.syncSidebarWithSelection();
        expect(host.editorialSidebarService.close).not.toHaveBeenCalled();
    });

    it('leaves the sidebar alone while nodes added from it are reloaded', () => {
        const host = createHost([material('b')]);
        host.addInProgress = true;
        host.syncSidebarWithSelection();
        expect(host.editorialSidebarService.handleSelection).not.toHaveBeenCalled();
        expect(host.editorialSidebarService.sidebarOpened()).toBeFalse();
    });
});

describe('CollectionContentComponent selection across views', () => {
    const shown = [collection('a'), collection('b')];
    const materials = [material('m1'), material('m2')];
    const copy = (node: Node) => ({ ...node } as Node);
    const treeNodes = [{ ref: { id: '-root-' } } as Node, ...shown, ...materials].map(copy);

    /**
     * A view of the shown sub-collections and materials, whose lists report every change of their
     * selection like the rendered lists do.
     */
    function createHost(viewType: 'grid' | 'list' | 'tree') {
        const host = Object.create(CollectionContentComponent.prototype);
        const lists = {
            collections: new SelectionModel<Node>(true),
            references: new SelectionModel<Node>(true),
            tree: new SelectionModel<Node>(true),
        };
        Object.values(lists).forEach((list) =>
            list.changed.subscribe(() => host.syncSidebarWithSelection()),
        );
        Object.assign(host, {
            interactionType: 0,
            addInProgress: false,
            restoringSelection: false,
            selection: [],
            shownViewType: viewType,
            listCollections: { getSelection: () => lists.collections },
            listReferences: { getSelection: () => lists.references },
            listTree: { getSelection: () => lists.tree },
            dataSourceCollections: { getData: () => shown },
            dataSourceReferences: { getData: () => materials },
            dataSourceTree: { getData: () => treeNodes },
            viewState: { viewType: () => viewType },
            elementRef: { nativeElement: document.createElement('div') },
            updateSelection: jasmine.createSpy('updateSelection'),
            sidebarSelectionSize: 0,
            translation: { instant: (key: string) => key },
            liveAnnouncer: { announce: jasmine.createSpy('announce') },
            editorialSidebarService: {
                scope: signal(null),
                nodes: signal<Node[]>(null),
                sidebarOpened: signal(false),
                handleSelection: jasmine.createSpy('handleSelection'),
                close: jasmine.createSpy('close'),
            },
        });
        return { host, lists };
    }

    const ids = (list: SelectionModel<Node>) => list.selected.map((node) => node.ref.id);

    it('keeps the selection when switching between tiles and list', () => {
        const { host, lists } = createHost('list');
        lists.collections.select(shown[0]);
        lists.references.select(materials[1]);
        host.selection = [shown[0], materials[1]];
        host.editorialSidebarService.close.calls.reset();
        host.onViewTypeChange('grid');
        expect(ids(lists.collections)).toEqual(['a']);
        expect(ids(lists.references)).toEqual(['m2']);
        expect(host.editorialSidebarService.close).not.toHaveBeenCalled();
    });

    it('selects the same nodes in the tree by their ids', () => {
        const { host, lists } = createHost('tree');
        host.restoreSelection(['b', 'm1', '-root-', 'unknown']);
        expect(ids(lists.tree)).toEqual(['b', 'm1']);
        expect(host.updateSelection).toHaveBeenCalled();
    });

    it('splits the selection of the tree into sub-collections and materials', () => {
        const { host, lists } = createHost('grid');
        host.restoreSelection(['a', 'm2']);
        expect(ids(lists.collections)).toEqual(['a']);
        expect(ids(lists.references)).toEqual(['m2']);
        expect(ids(lists.tree)).toEqual([]);
    });

    it('leaves the sidebar as it is while the selection is carried over', () => {
        const { host } = createHost('tree');
        host.restoreSelection(['a', 'm1']);
        expect(host.editorialSidebarService.handleSelection).not.toHaveBeenCalled();
        expect(host.editorialSidebarService.sidebarOpened()).toBeFalse();
        expect(host.restoringSelection).toBeFalse();
    });
});

describe('CollectionContentComponent focus after a click', () => {
    let root: HTMLElement;

    function createHost(viewType = 'grid') {
        root = document.createElement('div');
        root.innerHTML = `
            <div class="references-wrapper">
                <div class="card">
                    <img class="preview" />
                    <button class="title" data-node-id="b">b</button>
                    <button class="menu">⋮</button>
                </div>
            </div>`;
        document.body.appendChild(root);
        const host = Object.create(CollectionContentComponent.prototype);
        Object.assign(host, {
            elementRef: { nativeElement: root },
            viewState: { viewType: () => viewType },
        });
        return host;
    }

    afterEach(() => root.remove());

    it('focuses the clicked entry when the click left the focus on the page', () => {
        const host = createHost();
        (document.activeElement as HTMLElement)?.blur();
        host.focusClickedEntry(material('b'));
        expect(document.activeElement).toBe(root.querySelector('[data-node-id="b"]'));
    });

    it('leaves the focus on a control of the entry that took it', () => {
        const host = createHost();
        const menu = root.querySelector<HTMLElement>('.menu');
        menu.focus();
        host.focusClickedEntry(material('b'));
        expect(document.activeElement).toBe(menu);
    });

    it('leaves the focus to the tree in the tree view', () => {
        const host = createHost('tree');
        (document.activeElement as HTMLElement)?.blur();
        host.focusClickedEntry(material('b'));
        expect(document.activeElement).toBe(document.body);
    });
});

describe('CollectionContentComponent arrow keys', () => {
    let root: HTMLElement;

    /** Three entries in a row, or with `grid` six entries in two rows of three. */
    function createHost(entry: 'button' | 'mat-cell' = 'button', viewType = 'grid', grid = false) {
        root = document.createElement('div');
        const entries = (grid ? ['a', 'b', 'c', 'd', 'e', 'f'] : ['a', 'b', 'c'])
            .map((id) => `<${entry} tabindex="0" data-node-id="${id}">${id}</${entry}>`)
            .join('');
        const layout = grid
            ? 'display: grid; grid-template-columns: repeat(3, 60px); gap: 10px'
            : entry === 'mat-cell'
            ? 'display: flex; flex-direction: column'
            : '';
        root.innerHTML = `<div class="references-wrapper" style="${layout}">${entries}</div>`;
        document.body.appendChild(root);
        const host = Object.create(CollectionContentComponent.prototype);
        Object.assign(host, {
            interactionType: 0,
            elementRef: { nativeElement: root },
            viewState: { viewType: () => viewType },
        });
        host.onTreeKeydown = jasmine.createSpy('onTreeKeydown');
        return host;
    }

    function press(host: any, key: string, id = 'b') {
        const target = root.querySelector<HTMLElement>(`[data-node-id="${id}"]`);
        target.focus();
        const event = new KeyboardEvent('keydown', { key, cancelable: true });
        Object.defineProperty(event, 'target', { value: target });
        host.onEntriesKeydown(event);
        return event;
    }

    const focusedId = () => (document.activeElement as HTMLElement).dataset.nodeId;

    afterEach(() => root.remove());

    it('moves the focus to the previous or next tile with left and right', () => {
        const host = createHost();
        press(host, 'ArrowRight');
        expect(focusedId()).toBe('c');
        press(host, 'ArrowLeft');
        expect(focusedId()).toBe('a');
        press(host, 'ArrowLeft', 'a');
        expect(focusedId()).toBe('a');
    });

    it('moves the focus to the tile above or below with up and down', () => {
        const host = createHost('button', 'grid', true);
        press(host, 'ArrowDown', 'b');
        expect(focusedId()).toBe('e');
        press(host, 'ArrowDown', 'e');
        expect(focusedId()).toBe('e');
        press(host, 'ArrowUp', 'f');
        expect(focusedId()).toBe('c');
        press(host, 'ArrowUp', 'c');
        expect(focusedId()).toBe('c');
    });

    it('moves the focus to the previous or next table row with up and down', () => {
        const host = createHost('mat-cell');
        press(host, 'ArrowDown');
        expect(focusedId()).toBe('c');
        press(host, 'ArrowUp', 'c');
        expect(focusedId()).toBe('b');
    });

    it('leaves left and right to the rows of a table', () => {
        const host = createHost('mat-cell');
        const event = press(host, 'ArrowRight');
        expect(event.defaultPrevented).toBeFalse();
        expect(focusedId()).toBe('b');
    });

    it('leaves left and right to the tree, which expands and collapses its nodes', () => {
        const host = createHost('button', 'tree');
        press(host, 'ArrowRight');
        expect(host.onTreeKeydown).not.toHaveBeenCalled();
        press(host, 'ArrowDown');
        expect(host.onTreeKeydown).toHaveBeenCalled();
    });
});

describe('CollectionContentComponent shift keys in the tree', () => {
    let root: HTMLElement;

    /** The open collection as top row, then the rows a, b and c below it. */
    function createHost() {
        root = document.createElement('div');
        root.innerHTML = [
            '<mat-tree-node tabindex="0" aria-level="1" data-node-id="root">root</mat-tree-node>',
            ...['a', 'b', 'c'].map(
                (id) =>
                    `<mat-tree-node tabindex="0" aria-level="2" data-node-id="${id}">${id}</mat-tree-node>`,
            ),
        ].join('');
        document.body.appendChild(root);
        const selection = new SelectionModel<Node>(true);
        const host = Object.create(CollectionContentComponent.prototype);
        Object.assign(host, {
            elementRef: { nativeElement: root },
            listTree: { getSelection: () => selection },
            selectionAnchor: null,
        });
        host.shownTreeNodes = () => [material('a'), material('b'), material('c')];
        return { host, selection };
    }

    /** A shift key on the row `from`, after the tree moved the focus to the row `to`. */
    function press(host: any, key: string, from: string, to: string) {
        const row = (id: string) => root.querySelector<HTMLElement>(`[data-node-id="${id}"]`);
        row(to).focus();
        const event = new KeyboardEvent('keydown', { key, shiftKey: true });
        Object.defineProperty(event, 'target', { value: row(from) });
        host.onTreeKeydown(event);
    }

    const focusedId = () => (document.activeElement as HTMLElement).dataset.nodeId;

    afterEach(() => root.remove());

    it('ends a range reaching up to the open collection at the first row below it', () => {
        const { host, selection } = createHost();
        press(host, 'Home', 'c', 'root');
        expect(focusedId()).toBe('a');
        expect(selection.selected.map((node) => node.ref.id).sort()).toEqual(['a', 'b', 'c']);
    });

    it('keeps the focus on the first row when shift and up lead onto the open collection', () => {
        const { host, selection } = createHost();
        press(host, 'ArrowUp', 'a', 'root');
        expect(focusedId()).toBe('a');
        expect(selection.selected).toEqual([]);
    });
});

describe('CollectionContentComponent preselect', () => {
    function createHost(pending: string, listed: Node[]) {
        const selection = new SelectionModel<Node>(true);
        const host = Object.create(CollectionContentComponent.prototype);
        Object.assign(host, {
            interactionType: 0,
            isRootLevel: true,
            pendingPreselect: pending,
            injector: TestBed.inject(Injector),
            elementRef: { nativeElement: document.createElement('div') },
            viewState: { viewType: () => 'grid' },
            dataSourceCollections: { getData: () => listed },
            dataSourceReferences: { getData: (): Node[] => [] },
            nodeHelper: { getOriginalId: (node: Node) => node.ref.id },
            listCollections: { getSelection: () => selection },
            listReferences: { getSelection: () => new SelectionModel<Node>(true) },
            preselectApplied: { emit: jasmine.createSpy('applied') },
            preselectMissing: { emit: jasmine.createSpy('missing') },
            editorialSidebarService: {
                scope: signal(null),
                sidebarOpened: signal(false),
                showEntryList: jasmine.createSpy('showEntryList'),
            },
        });
        return { host, selection };
    }

    it('selects a listed node like a click and opens the sidebar', () => {
        const node = collection('a');
        const { host, selection } = createHost('a', [collection('b'), node]);
        expect(host.applyPendingPreselect()).toBeTrue();
        TestBed.inject(ApplicationRef).tick();
        expect(selection.selected).toEqual([node]);
        expect(host.editorialSidebarService.scope()).toBe(Scope.CollectionsReferences);
        expect(host.editorialSidebarService.showEntryList).toHaveBeenCalledWith([node]);
        expect(host.editorialSidebarService.sidebarOpened()).toBeTrue();
        expect(host.preselectApplied.emit).toHaveBeenCalledWith('a');
    });

    it('reports a node that is not listed and selects nothing', () => {
        const { host, selection } = createHost('x', [collection('a')]);
        expect(host.applyPendingPreselect()).toBeTrue();
        TestBed.inject(ApplicationRef).tick();
        expect(host.preselectMissing.emit).toHaveBeenCalledWith('x');
        expect(selection.selected).toEqual([]);
        expect(host.editorialSidebarService.sidebarOpened()).toBeFalse();
    });

    it('does nothing without a pending preselect', () => {
        const { host } = createHost(null, [collection('a')]);
        expect(host.applyPendingPreselect()).toBeFalse();
    });
});
