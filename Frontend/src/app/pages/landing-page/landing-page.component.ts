import {
    Component,
    computed,
    OnDestroy,
    OnInit,
    signal,
    inject,
    ChangeDetectionStrategy,
} from '@angular/core';
import { Router } from '@angular/router';
import { AuthenticationService, ConfigService, DashboardSwimlaneEntry } from 'ngx-edu-sharing-api';
import {
    DefaultGroups,
    ElementType,
    HideMode,
    OptionItem,
    UIConstants,
    UIService,
} from 'ngx-edu-sharing-ui';
import { firstValueFrom, Observable, Subject } from 'rxjs';
import { distinctUntilChanged, filter, startWith, takeUntil } from 'rxjs/operators';
import { RestConstants } from '../../core-module/rest/rest-constants';
import { DashboardSwimlanesService } from '../../features/dashboard-swimlane/dashboard-swimlanes.service';
import { MainNavService } from '../../main/navigation/main-nav.service';
import {
    SearchEvent,
    SearchFieldService,
} from '../../main/navigation/search-field/search-field.service';

@Component({
    selector: 'es-landing-page',
    templateUrl: 'landing-page.component.html',
    styleUrls: ['landing-page.component.scss'],
    changeDetection: ChangeDetectionStrategy.Eager,
    standalone: false,
})
export class LandingPageComponent implements OnInit, OnDestroy {
    private authenticationService = inject(AuthenticationService);
    private configService = inject(ConfigService);
    private mainNav = inject(MainNavService);
    private router = inject(Router);
    private searchFieldService = inject(SearchFieldService);
    private ui = inject(UIService);
    private dashboardSwimlanes = inject(DashboardSwimlanesService);

    private readonly destroyed$ = new Subject<void>();
    readonly i18nPrefix: string = 'LANDING_PAGE.';
    landingPageScope: string = 'landing';
    searchEvent$: Observable<SearchEvent>;

    /**
     * displayed swimlanes (in order)
     * are be retrieved from the backend client.config
     */
    swimlanes = signal<DashboardSwimlaneEntry[]>([]);
    /** the configured swimlanes this installation can render: built in or registered by an extension */
    readonly availableSwimlanes = computed(() =>
        this.swimlanes().filter((swimlane) => this.dashboardSwimlanes.isAvailable(swimlane.id)),
    );

    constructor() {
        const createAssignment = new OptionItem('EDITORIAL.OPTIONS.CREATE_ASSIGNMENT', 'task', () =>
            this.router.navigate([UIConstants.ROUTER_PREFIX, 'editorial', 'assignment'], {
                queryParams: {
                    mainComponent: 'manageAssignment',
                },
                queryParamsHandling: 'replace',
            }),
        );
        createAssignment.group = DefaultGroups.Create;
        createAssignment.elementType = [ElementType.NoneOrUnknown];
        createAssignment.toolpermissions = [
            RestConstants.TOOLPERMISSION_CREATE_ELEMENTS_ASSIGNMENTS,
        ];

        createAssignment.toolpermissionsMode = HideMode.Hide;
        this.mainNav.setMainNavConfig({
            showUser: true,
            showScope: true,
            currentScope: this.landingPageScope,
            title: 'SIDEBAR.LANDING',
            show: true,
            create: {
                allowed: true,
                allowBinary: true,
            },
            customCreateOptions: {
                useDefaultOptions: true,
                addOptions: [createAssignment],
            },
            showNavigation: true,
        });
        // enable the search field and observe the search event
        this.searchFieldService.enable(
            {
                enableFiltersAndSuggestions: false,
                showFiltersButton: false,
                placeholder: this.i18nPrefix + 'SEARCH_PLACEHOLDER',
            },
            this.destroyed$,
        );
        this.searchFieldService
            .observeCurrentInstance()
            .pipe(
                takeUntil(this.destroyed$),
                filter((i) => !!i),
            )
            .subscribe((instance) => {
                this.searchEvent$ = instance.onSearchTriggered();
                this.searchEvent$
                    .pipe(
                        startWith({
                            searchString: this.searchFieldService
                                .getCurrentInstance()
                                ?.getSearchString(),
                            cleared: false,
                        }),
                        distinctUntilChanged(),
                    )
                    .subscribe((event) => {
                        if (!event.searchString) {
                            return;
                        }
                        const params = {
                            q: event.searchString,
                        };
                        void this.router.navigate([UIConstants.ROUTER_PREFIX + 'search'], {
                            queryParams: params,
                        });
                    });
            });
    }

    async ngOnInit(): Promise<void> {
        // reset the search field to an empty string, so the page navigation is not triggered again
        this.searchFieldService.getCurrentInstance().setSearchString('');
        const login = await firstValueFrom(this.authenticationService.observeLoginInfo());
        if (login.statusCode !== RestConstants.STATUS_CODE_OK) {
            this.ui.goToLogin();
            return;
        }
        this.swimlanes.set(
            await this.configService.get<DashboardSwimlaneEntry[]>(
                'frontpage.dashboard.swimlanes',
                [
                    {
                        id: 'collections',
                        defaultExpanded: true,
                    },
                    {
                        id: 'recent-activities',
                        defaultExpanded: true,
                    },
                    {
                        id: 'assignments',
                        defaultExpanded: true,
                    },
                    {
                        id: 'featured-media',
                        defaultExpanded: true,
                    },
                    {
                        id: 'shares',
                        defaultExpanded: true,
                    },
                ],
            ),
        );
        const unavailable = this.swimlanes().filter(
            (swimlane) => !this.dashboardSwimlanes.isAvailable(swimlane.id),
        );
        if (unavailable.length) {
            console.warn(
                'dashboard swimlanes skipped, no such swimlane registered:',
                unavailable.map((swimlane) => swimlane.id),
            );
        }
    }

    /**
     * On destruction, complete the subjects.
     */
    ngOnDestroy(): void {
        this.destroyed$.next();
        this.destroyed$.complete();
    }
}
