import { inject, Injectable } from '@angular/core';
import {
    DEFAULT,
    HOME_REPOSITORY,
    MdsService,
    MdsWidget,
    Node,
    PROPERTY_FILTER_ALL,
} from 'ngx-edu-sharing-api';
import { SearchHelperService, Values } from 'ngx-edu-sharing-ui';
import { firstValueFrom, from, Observable } from 'rxjs';
import {
    CollectionTreeService,
    getReadableParents,
} from '../../features/mds/mds-editor/widgets/mds-editor-widget-tree/collection-tree/collection-tree.service';
import { CollectionScope, CollectionScopesService } from '../../services/collection-scopes.service';

/** Most hits requested at once; the hits are filtered by category afterwards, so no paging. */
export const COLLECTION_SEARCH_MAX_HITS = 500;

export interface CollectionSearchRequest {
    /** Category (tab) whose top-level collections the hits have to belong to. */
    scope?: string;
    /** Collection whose descendants are searched; takes the place of the category. */
    parentId?: string;
    /** Whether collections below the searched level are hits as well; defaults to `true`. */
    includeSubLevels?: boolean;
    /** Metadata filters the hits have to match, keyed by property. */
    filters?: Values;
    sortProperties?: string[];
    sortAscending?: boolean[];
}

export interface CollectionSearchResult {
    hits: Node[];
    /** The collection each hit is placed in, by id of the hit; missing for top-level hits. */
    parents: Map<string, Node>;
    /**
     * The collections that lead from the searched level to the hits without being hits
     * themselves, so the hits can be shown below them.
     */
    ancestors: Node[];
    /**
     * The id of the collection a hit or an ancestor is placed in within the result, by id;
     * missing for the ones directly on the searched level.
     */
    parentIds: Map<string, string>;
    /** Whether more collections match than were requested. */
    truncated: boolean;
}

/**
 * Searches collections by name for the collections page.
 *
 * The search query knows no categories, but each category is defined by its top-level
 * collections. A hit belongs to a category when the top-most collection above it is one of them.
 */
@Injectable()
export class CollectionSearchService {
    private readonly treeService = inject(CollectionTreeService);
    private readonly collectionScopesService = inject(CollectionScopesService);
    private readonly mdsService = inject(MdsService);
    private readonly searchHelper = inject(SearchHelperService);
    /** Ids of the top-level collections per category, loaded once until `reset`. */
    private readonly topLevelIds = new Map<string, Promise<Set<string>>>();
    /** The widgets of the default metadata set, which tell how filter values become criteria. */
    private widgets: Promise<MdsWidget[]> | null = null;

    /** Forgets the loaded top-level collections, e.g. after a collection was created. */
    reset(): void {
        this.topLevelIds.clear();
    }

    /** Searches by `term`, which may be empty when `request.filters` narrow the search instead. */
    search(term: string, request: CollectionSearchRequest): Observable<CollectionSearchResult> {
        return from(this.load(term, request));
    }

    private async load(
        term: string,
        request: CollectionSearchRequest,
    ): Promise<CollectionSearchResult> {
        const criteria = Object.keys(request.filters ?? {}).length
            ? this.searchHelper.convertCritieria(request.filters, await this.getWidgets(), true)
            : [];
        const page = await firstValueFrom(
            this.treeService.searchCollectionsPage(term, {
                criteria,
                rootId: request.parentId ?? null,
                mdsId: DEFAULT,
                maxItems: COLLECTION_SEARCH_MAX_HITS,
                propertyFilter: [PROPERTY_FILTER_ALL],
                sortProperties: request.sortProperties,
                sortAscending: request.sortAscending,
            }),
        );
        // each hit with the readable collections above it, top-most first
        const chains = new Map(
            page.nodes.map((node) => [node.ref.id, [...getReadableParents(node), node]]),
        );
        const getParentId = (id: string) => chains.get(id)?.at(-2)?.ref.id ?? null;
        // A metadata set that cannot limit the search to a subtree is searched without the limit,
        // so the hits are checked against the collections above them as well.
        const hits = page.nodes.filter(
            (node) =>
                !request.parentId ||
                chains
                    .get(node.ref.id)
                    .slice(0, -1)
                    .some((parent) => parent.ref.id === request.parentId),
        );
        const parents = new Map<string, Node>();
        for (const hit of hits) {
            const parent = chains.get(hit.ref.id).at(-2);
            if (parent) {
                parents.set(hit.ref.id, parent);
            }
        }
        let filtered = hits;
        // TODO: The search query has no notion of categories, so they are derived here from the
        // top-level collections of the category. Move this into the backend (a scope parameter
        // on the collections search) to get exact paging and totals and to drop the extra requests.
        if (!request.parentId && request.scope) {
            const topLevel = await this.getTopLevelIds(request.scope);
            // a collection above that is not readable ends the chain without a top
            filtered = hits.filter((hit) => topLevel.has(chains.get(hit.ref.id)[0].ref.id));
        }
        if (request.includeSubLevels === false) {
            const topLevel =
                !request.parentId && request.scope
                    ? await this.getTopLevelIds(request.scope)
                    : null;
            filtered = filtered.filter((hit) =>
                request.parentId
                    ? getParentId(hit.ref.id) === request.parentId
                    : !topLevel || topLevel.has(hit.ref.id),
            );
        }
        const hitIds = new Set(filtered.map((hit) => hit.ref.id));
        const ancestors = new Map<string, Node>();
        const parentIds = new Map<string, string>();
        for (const hit of filtered) {
            const chain = chains.get(hit.ref.id);
            // the collections from the searched level down to the hit
            const start = chain.findIndex((node) => node.ref.id === request.parentId) + 1;
            for (let index = chain.length - 1; index > start; index--) {
                const parent = chain[index - 1];
                parentIds.set(chain[index].ref.id, parent.ref.id);
                if (!hitIds.has(parent.ref.id)) {
                    ancestors.set(parent.ref.id, parent);
                }
            }
        }
        return {
            hits: filtered,
            parents,
            ancestors: [...ancestors.values()],
            parentIds,
            truncated: page.total > page.nodes.length,
        };
    }

    private getWidgets(): Promise<MdsWidget[]> {
        if (!this.widgets) {
            this.widgets = firstValueFrom(
                this.mdsService.getMetadataSet({ repository: HOME_REPOSITORY }),
            ).then((mds) => mds.widgets);
            // a failed request must not be remembered
            this.widgets.catch((): void => {
                this.widgets = null;
            });
        }
        return this.widgets;
    }

    private getTopLevelIds(scope: string): Promise<Set<string>> {
        let ids = this.topLevelIds.get(scope);
        if (!ids) {
            ids = this.collectionScopesService.loadTopLevelIds(scope as CollectionScope);
            this.topLevelIds.set(scope, ids);
            // a failed request must not be remembered
            ids.catch(() => this.topLevelIds.delete(scope));
        }
        return ids;
    }
}
