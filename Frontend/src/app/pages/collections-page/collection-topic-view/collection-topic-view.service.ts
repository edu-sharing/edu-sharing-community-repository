import {
    computed,
    DestroyRef,
    effect,
    inject,
    Injectable,
    signal,
    Type,
    untracked,
} from '@angular/core';
import { ActivatedRoute, Params, Router } from '@angular/router';
import { Node, ParentEntries } from 'ngx-edu-sharing-api';
import { SpinnerComponent } from 'ngx-edu-sharing-ui';
import { ParentList, RestConstants, RestHelper } from '../../../core-module/core.module';
import { CollectionDetailsService } from '../../../features/collection-info/collection-details.service';
import { EditorialSidebarService } from '../../../features/editorial-sidebar/editorial-sidebar.service';
import { TOPIC_PAGE_SIDEBAR_OPTION } from '../../../features/topic-page/editor/topic-page-sidebar/topic-page-sidebar.service';
import { OPEN_PAGE_TEMPLATE_QUERY_PARAM } from '../../../features/topic-page/shared/types/custom-definitions';
import {
    hasTopicPage,
    OPEN_MENU_QUERY_PARAM,
    TOPIC_PAGE_VIEW_TYPE,
    VIEW_TYPE_QUERY_PARAM,
} from '../../../features/topic-page/shared/utils/collection-topic-page-util';
import { ViewToggleItem } from '../../../shared/components/view-toggle-group/view-toggle-group.component';
import { CollectionViewStateService, CollectionViewType } from '../collection-view-state.service';

// query params only the topic view reads; they are dropped when another view is selected, while
// the search term in `q` is shared by all views
const TOPIC_STATE_QUERY_PARAMS = [
    'variantId',
    OPEN_MENU_QUERY_PARAM,
    OPEN_PAGE_TEMPLATE_QUERY_PARAM,
    'filters',
];
// sidebar option of the other views that switches to the topic view and opens the page's menu
const TOPIC_VIEW_SIDEBAR_OPTION = 'TOPIC_VIEW';

/**
 * The topic view of the collections page: whether the open collection offers it, when it is shown
 * and how the URL keeps it. Only the topic view is kept in the URL, so a copied link opens it,
 * while every other view falls back to the default.
 */
@Injectable()
export class CollectionTopicViewService {
    private readonly route = inject(ActivatedRoute);
    private readonly router = inject(Router);
    private readonly details = inject(CollectionDetailsService);
    private readonly viewState = inject(CollectionViewStateService);
    private readonly editorialSidebar = inject(EditorialSidebarService);

    /** Query params the topic view applies itself, without the page loading anything. */
    readonly queryParamKeys: readonly string[] = [
        VIEW_TYPE_QUERY_PARAM,
        ...TOPIC_STATE_QUERY_PARAMS,
    ];

    /** whether a topic page is configured for the open collection */
    private readonly configured = signal(false);
    private readonly writable = computed(() => {
        const collection = this.details.collection();
        return (
            !!collection &&
            RestHelper.hasAccessPermission(collection, RestConstants.PERMISSION_WRITE)
        );
    });
    /** viewers only get a configured topic page, writers can also set one up */
    readonly available = computed(() => this.configured() || this.writable());
    /** whether the topic view is the selected view type */
    readonly selected = computed(() => this.viewState.viewType() === 'topicPage');
    /** the entry of the topic view in the page's view toggle */
    readonly toggleItem = computed(
        (): ViewToggleItem<CollectionViewType> => ({
            id: 'topicPage',
            icon: 'menu_book',
            label: this.available()
                ? 'EDITORIAL.OPTIONS.NODES_SELECTOR.COLLECTIONS.DISPLAY_TYPE.TOPIC'
                : 'EDITORIAL.OPTIONS.NODES_SELECTOR.COLLECTIONS.DISPLAY_TYPE.TOPIC_UNAVAILABLE',
            disabled: !this.available(),
        }),
    );
    /** whether the open collection may still switch to the topic view as its default view */
    readonly defaultViewPending = signal(false);
    /** the topic view, loaded the first time it is selected */
    readonly component = signal<Type<unknown> | null>(null);
    /** ancestors of the open collection, the collection first, as the topic view reads them */
    readonly parents = signal<ParentEntries | null>(null);
    private params: Params | null = null;
    /** whether the topic page's menu is to be opened once the page offers it */
    private readonly menuRequested = signal(false);
    /** the collection whose default view was applied last */
    private defaultViewAppliedFor: string | null = null;

    constructor() {
        effect(() => {
            if (this.selected()) {
                void import('./collection-topic-view.component').then((m) =>
                    this.component.set(m.CollectionTopicViewComponent),
                );
            }
        });
        // editors find the topic page's menu in the sidebar of every view: selecting it there
        // switches to the topic view, whose page registers the menu once it has loaded
        effect(() => {
            const collection = this.details.collection();
            if (!this.selected() && this.writable() && collection?.ref.id !== RestConstants.ROOT) {
                this.editorialSidebar.registerCustomOption({
                    id: TOPIC_VIEW_SIDEBAR_OPTION,
                    label: 'TOPIC_PAGE.SIDEBAR.TITLE',
                    icon: 'edu-page_variant',
                    // shown only until the topic view takes over
                    component: SpinnerComponent,
                    customShowCallback: async (nodes) => !nodes?.length,
                });
            } else {
                this.editorialSidebar.unregisterCustomOption(TOPIC_VIEW_SIDEBAR_OPTION);
            }
        });
        effect(() => {
            this.editorialSidebar.sidebarAvailable();
            const shown = this.editorialSidebar.editorialSidebar?.enabledOption()?.option;
            if (shown === TOPIC_VIEW_SIDEBAR_OPTION) {
                this.menuRequested.set(true);
                untracked(() => this.select('topicPage'));
            }
        });
        effect(() => {
            if (!this.menuRequested()) {
                return;
            }
            const offered = this.editorialSidebar
                .getCustomOptions()
                .some((option) => option.id === TOPIC_PAGE_SIDEBAR_OPTION);
            if (!this.selected() || offered) {
                this.menuRequested.set(false);
            }
            if (this.selected() && offered) {
                untracked(() =>
                    this.editorialSidebar.showOption({
                        option: TOPIC_PAGE_SIDEBAR_OPTION,
                        trap: false,
                    }),
                );
            }
        });
        inject(DestroyRef).onDestroy(() =>
            this.editorialSidebar.unregisterCustomOption(TOPIC_VIEW_SIDEBAR_OPTION),
        );
    }

    /**
     * Applies the view type of new query params, before the page loads anything for them. A
     * collection opened from the topic view chooses its view itself, unless its templates are
     * asked for.
     */
    applyParams(params: Params): void {
        const openedFromTopicView =
            params.id !== this.params?.id &&
            this.params?.[VIEW_TYPE_QUERY_PARAM] === TOPIC_PAGE_VIEW_TYPE &&
            !params[OPEN_PAGE_TEMPLATE_QUERY_PARAM];
        this.params = params;
        if (params[VIEW_TYPE_QUERY_PARAM] === TOPIC_PAGE_VIEW_TYPE && !openedFromTopicView) {
            this.viewState.viewType.set('topicPage');
        } else if (this.selected()) {
            this.viewState.viewType.set('grid');
        }
    }

    /** Forgets the collection before while the next one loads. */
    reset(collection: Node): void {
        this.configured.set(false);
        this.parents.set(null);
        // a collection set to open as a topic page shows no other view until its view is resolved
        this.defaultViewPending.set(
            collection.collection?.viewtype === TOPIC_PAGE_VIEW_TYPE &&
                collection.ref.id !== this.defaultViewAppliedFor &&
                !this.selected(),
        );
    }

    /** Gives up waiting for the default view, e.g. when the ancestors cannot be loaded. */
    stopWaitingForDefaultView(): void {
        this.defaultViewPending.set(false);
    }

    /**
     * Once the collection and its ancestors are known, applies its default view, falls back from a
     * topic view it does not offer and keeps the URL in line with the view. The topic view opens
     * with the ancestors afterwards, so it reads this collection's state from the URL.
     */
    async resolveCollectionViewType(
        collection: Node,
        parentList: ParentList | null,
    ): Promise<void> {
        // the topic page works with the ancestors as the node API returns them, the collection first
        const parents = parentList
            ? ({
                  nodes: [...parentList.nodes],
                  pagination: parentList.pagination,
                  scope: parentList.scope,
              } as unknown as ParentEntries)
            : null;
        const isRoot = collection.ref.id === RestConstants.ROOT;
        this.configured.set(!isRoot && hasTopicPage(collection, parents?.nodes ?? []));
        const openedByDefault = this.applyCollectionDefaultView(collection);
        this.defaultViewPending.set(false);
        if (this.selected() && (isRoot || !this.available())) {
            this.viewState.viewType.set('grid');
        }
        const selected = this.selected();
        if (
            openedByDefault ||
            selected !== (this.params?.[VIEW_TYPE_QUERY_PARAM] === TOPIC_PAGE_VIEW_TYPE)
        ) {
            await this.setTopicViewParam(selected, true, openedByDefault);
        }
        this.parents.set(parents);
    }

    /** Applies a view type the user selected and keeps the URL in line with it. */
    select(viewType: CollectionViewType): void {
        const leavesTopicView = this.selected() && viewType !== 'topicPage';
        this.viewState.viewType.set(viewType);
        if (viewType === 'topicPage') {
            void this.setTopicViewParam(true, false);
        } else if (leavesTopicView) {
            void this.setTopicViewParam(false, false);
        }
    }

    /**
     * Opens the topic view of a collection that is set to open as a topic page, the first time
     * the collection is shown after another one. Returns whether it opened the topic view.
     */
    private applyCollectionDefaultView(collection: Node): boolean {
        const id = collection.ref.id;
        if (id === RestConstants.ROOT) {
            this.defaultViewAppliedFor = null;
            return false;
        }
        if (id === this.defaultViewAppliedFor) {
            return false;
        }
        this.defaultViewAppliedFor = id;
        if (
            collection.collection?.viewtype === TOPIC_PAGE_VIEW_TYPE &&
            this.available() &&
            !this.selected()
        ) {
            this.viewState.viewType.set('topicPage');
            return true;
        }
        return false;
    }

    /**
     * @param resetTopicState drops the topic view's state, e.g. one of a collection before
     * @param topicParams further state the topic view opens with
     */
    private async setTopicViewParam(
        topicView: boolean,
        replaceUrl: boolean,
        resetTopicState = false,
    ): Promise<void> {
        const queryParams: Params = {
            [VIEW_TYPE_QUERY_PARAM]: topicView ? TOPIC_PAGE_VIEW_TYPE : null,
        };
        if (!topicView || resetTopicState) {
            TOPIC_STATE_QUERY_PARAMS.forEach((key) => (queryParams[key] = null));
        }
        await this.router.navigate([], {
            relativeTo: this.route,
            queryParams,
            queryParamsHandling: 'merge',
            replaceUrl,
        });
    }
}
