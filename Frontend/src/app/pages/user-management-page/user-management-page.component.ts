import { Component, OnDestroy, OnInit, inject, ChangeDetectionStrategy } from '@angular/core';
import { TranslationsService, UIService } from 'ngx-edu-sharing-ui';
import {
    HOME_REPOSITORY,
    OrganizationV1Service,
    RestConstants,
    ScopeDefinition,
    ScopesService,
} from 'ngx-edu-sharing-api';
import {
    ConfigurationService,
    LoginResult,
    Organization,
    OrganizationOrganizations,
    RestConnectorService,
    RestHelper,
    RestOrganizationService,
} from '../../core-module/core.module';
import { ActivatedRoute, Router } from '@angular/router';
import {
    SCOPE_EDITOR_PARAMS,
    ScopeEditorSection,
} from '../../features/scopes/scope-editor-navigation';
import { Toast } from '../../services/toast';
import { MainNavService } from '../../main/navigation/main-nav.service';
import { LoadingScreenService } from '../../main/loading-screen/loading-screen.service';
import { Subject } from 'rxjs';
import { SearchFieldService } from '../../main/navigation/search-field/search-field.service';
import { UIHelper } from '../../core-ui-module/ui-helper';
import { PlatformLocation } from '@angular/common';

type UserManagementTab = 'ORG' | 'SCOPES' | 'GROUP' | 'USER' | 'DELETE';

@Component({
    selector: 'es-user-management-page',
    templateUrl: 'user-management-page.component.html',
    styleUrls: ['user-management-page.component.scss'],
    animations: [],
    changeDetection: ChangeDetectionStrategy.Eager,
    standalone: false,
})
export class UserManagementPageComponent implements OnInit, OnDestroy {
    readonly GROUP_TYPE_SCOPE = RestConstants.GROUP_TYPE_SCOPE;
    private toast = inject(Toast);
    private router = inject(Router);
    private route = inject(ActivatedRoute);
    private platformLocation = inject(PlatformLocation);
    private config = inject(ConfigurationService);
    private translations = inject(TranslationsService);
    private organization = inject(RestOrganizationService);
    private loadingScreen = inject(LoadingScreenService);
    private mainNav = inject(MainNavService);
    private connector = inject(RestConnectorService);
    private searchField = inject(SearchFieldService);
    private ui = inject(UIService);
    private organizationApi = inject(OrganizationV1Service);
    readonly scopesService = inject(ScopesService);

    public tab: number = 0;
    public searchQuery: string;
    selected: Organization;
    /** organization just converted to a scope: the scope tab opens its configuration */
    convertedScope: ScopeDefinition | null = null;
    public isAdmin = false;
    /** whether `isAdmin` is known (the organizations are loaded) */
    adminResolved = false;
    /**
     * "edit scope" opened directly (e.g. from the editorial page): the page shows only the editor of
     * this scope, without its tabs
     */
    scopeEditor: {
        scopeId: string;
        section: ScopeEditorSection | null;
        returnUrl: string | null;
    } | null = null;
    public disabled = false;
    public isLoading = true;
    /**
     * ids of the currently rendered tabs, in template order. Tabs are shown conditionally, so the
     * index of a tab depends on the state — always resolve it via the id
     */
    get visibleTabs(): UserManagementTab[] {
        const showScopes = !this.selected && this.isAdmin && this.scopesService.enabled();
        const showMembers = !!this.selected || this.isAdmin;
        return [
            'ORG',
            ...(showScopes ? (['SCOPES'] as const) : []),
            ...(showMembers ? (['GROUP', 'USER'] as const) : []),
            ...(!this.selected && this.isAdmin ? (['DELETE'] as const) : []),
        ];
    }
    get currentTab(): UserManagementTab {
        return this.visibleTabs[this.tab] ?? 'ORG';
    }
    private destroyed = new Subject<void>();

    constructor() {
        const loadingTask = this.loadingScreen.addLoadingTask({ until: this.destroyed });
        this.translations.waitForInit().subscribe(() => {
            this.connector.isLoggedIn().subscribe(
                (data: LoginResult) => {
                    if (data.isValidLogin && !data.isGuest && !data.currentScope) {
                        this.organization
                            .getOrganizations()
                            .subscribe((data: OrganizationOrganizations) => {
                                this.isAdmin = data.canCreate;
                                this.adminResolved = true;
                                const hasAccess =
                                    this.isAdmin ||
                                    data.organizations.filter((o) => o.administrationAccess)
                                        .length > 0;
                                if (!hasAccess) {
                                    this.toast.error(null, 'TOAST.API_FORBIDDEN');
                                    void UIHelper.goToDefaultLocation(
                                        this.router,
                                        this.platformLocation,
                                        this.config,
                                    );
                                    return;
                                }
                            });
                    } else {
                        this.goToLogin();
                    }
                    this.isLoading = false;
                    loadingTask.done();
                },
                (error: any) => this.goToLogin(),
            );
            this.config.get('hideMainMenu').subscribe((data: string[]) => {
                if (data && data.indexOf('permissions') != -1) {
                    //this.router.navigate([UIConstants.ROUTER_PREFIX+"workspace"]);
                    this.disabled = true;
                }
            });
        });
    }

    ngOnInit(): void {
        this.route.queryParamMap.subscribe((params) => {
            const scopeId = params.get(SCOPE_EDITOR_PARAMS.scopeId);
            this.scopeEditor = scopeId
                ? {
                      scopeId,
                      section: params.get(SCOPE_EDITOR_PARAMS.section) as ScopeEditorSection,
                      returnUrl: params.get(SCOPE_EDITOR_PARAMS.returnUrl),
                  }
                : null;
            this.updateSearchField();
        });
        this.registerMainNav();
    }

    /** leaves "edit scope": back where it was opened, else to the list of scopes */
    closeScopeEditor() {
        const returnUrl = this.scopeEditor?.returnUrl;
        // only internal targets
        if (returnUrl?.startsWith('/')) {
            void this.router.navigateByUrl(returnUrl);
            return;
        }
        void this.router.navigate([], { queryParams: {} }).then(() => {
            if (this.isAdmin) {
                this.setTab(this.visibleTabs.indexOf('SCOPES'));
            }
        });
    }

    ngOnDestroy(): void {
        this.destroyed.next();
        this.destroyed.complete();
    }

    private registerMainNav(): void {
        this.mainNav.setMainNavConfig({
            title: 'PERMISSIONS.TITLE',
            currentScope: 'permissions',
        });
        this.updateSearchField();
    }

    private updateSearchField(): void {
        if (this.scopeEditor) {
            this.searchField.disable();
        } else if (this.currentTab !== 'DELETE') {
            const searchFieldInstance = this.searchField.enable(
                {
                    placeholder:
                        this.currentTab === 'SCOPES'
                            ? 'SCOPES.ADMIN.SEARCH'
                            : 'PERMISSIONS.SEARCH_' + this.currentTab,
                },
                this.destroyed,
            );
            searchFieldInstance.setSearchString(this.searchQuery);
            searchFieldInstance
                .onSearchTriggered()
                .subscribe(({ searchString }) => this.doSearch(searchString));
        } else {
            this.searchField.disable();
        }
    }

    private doSearch(searchString: string) {
        this.searchQuery = searchString;
    }

    setTab(tab: number) {
        if (tab != 0 && !this.selected && !this.isAdmin) {
            this.toast.error(null, 'PERMISSIONS.SELECT_ORGANIZATION');
            this.tab = 0;
        } else if (tab === this.tab) {
            return;
        } else {
            if (tab === 0) {
                this.selected = null;
            }
            // the scope tab only opens the converted scope once
            this.convertedScope = null;
            this.searchQuery = null;
            this.tab = tab;
        }
        this.updateSearchField();
    }

    /** an organization was converted to a scope: configure it in the scope tab */
    openConvertedScope(scope: ScopeDefinition) {
        this.selected = null;
        this.searchQuery = null;
        this.convertedScope = scope;
        this.tab = this.visibleTabs.indexOf('SCOPES');
        this.updateSearchField();
    }

    /**
     * a scope group is an organization: select it and switch to its members, so members and org
     * admins are managed with the regular organization tabs
     */
    manageScopeMembers(scopeId: string) {
        this.organizationApi
            .getOrganization({ repository: HOME_REPOSITORY, organization: scopeId })
            .subscribe({
                next: (org) => {
                    // the core-module dto is structurally compatible with the api model
                    this.selected = org as unknown as Organization;
                    this.searchQuery = null;
                    this.tab = this.visibleTabs.indexOf('USER');
                    this.updateSearchField();
                },
                error: (e) => this.toast.error(e),
            });
    }

    private goToLogin() {
        this.ui.goToLogin();
    }
}
