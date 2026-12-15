import { LiveAnnouncer } from '@angular/cdk/a11y';
import { trigger } from '@angular/animations';
import {
    AfterViewInit,
    Component,
    ElementRef,
    HostBinding,
    HostListener,
    NgZone,
    OnDestroy,
    OnInit,
    TemplateRef,
    ViewChild,
    inject,
} from '@angular/core';
import { ActivatedRoute, Params, Router } from '@angular/router';
import { TranslateService } from '@ngx-translate/core';
import {
    About,
    AboutService,
    AuthenticationService,
    CurrentUserInfo,
    User,
    UserService,
} from 'ngx-edu-sharing-api';
import {
    AppContainerService,
    ElementType,
    OPEN_URL_MODE,
    OptionGroup,
    OptionItem,
    Target,
    UIAnimation,
    UIConstants,
} from 'ngx-edu-sharing-ui';
import * as rxjs from 'rxjs';
import { ReplaySubject, Subject } from 'rxjs';
import { delay, filter, map, switchMap, take, takeUntil, tap } from 'rxjs/operators';
import {
    ConfigurationService,
    FrameEventsService,
    RestConnectorService,
    RestConstants,
    RestIamService,
    TemporaryStorageService,
    UIService,
} from '../../../core-module/core.module';
import { UIHelper } from '../../../core-ui-module/ui-helper';
import { Closable } from '../../../features/dialogs/card-dialog/card-dialog-config';
import { CardDialogRef } from '../../../features/dialogs/card-dialog/card-dialog-ref';
import { DialogsService } from '../../../features/dialogs/dialogs.service';
import { BridgeService } from '../../../services/bridge.service';
import { LicenseAgreementService } from '../../../services/license-agreement.service';
import { NodeHelperService } from '../../../services/node-helper.service';
import { RocketChatService } from '../../rocketchat/rocket-chat.service';
import { MainMenuEntriesService } from '../main-menu-entries.service';
import { MainNavConfig, MainNavService } from '../main-nav.service';
import { SearchFieldService } from '../search-field/search-field.service';
import { TopBarComponent } from '../top-bar/top-bar.component';
import { getSessionExpiryWarningLeadTime } from './session-expiry-warning';
import { ImprintPrivacyService } from '../../../shared/components/imprint-privacy-footer/imprint-privacy-service';
import { OptionsHelperService } from '../../../services/options-helper.service';

/**
 * The main nav (top bar + menus)
 */
@Component({
    selector: 'es-main-nav',
    templateUrl: 'main-nav.component.html',
    styleUrls: ['main-nav.component.scss'],
    providers: [MainMenuEntriesService, OptionsHelperService],
    animations: [
        trigger('overlay', UIAnimation.openOverlay()),
        trigger('overlayBottom', UIAnimation.openOverlayBottom()),
        trigger('cardAnimation', UIAnimation.cardAnimation()),
        trigger('fade', UIAnimation.fade()),
    ],
    standalone: false,
})
export class MainNavComponent implements OnInit, AfterViewInit, OnDestroy {
    private appContainer = inject(AppContainerService);
    iam = inject(RestIamService);
    connector = inject(RestConnectorService);
    eventsService = inject(FrameEventsService);
    private bridge = inject(BridgeService);
    private configService = inject(ConfigurationService);
    private aboutService = inject(AboutService);
    private optionsHelperService = inject(OptionsHelperService);
    private uiService = inject(UIService);
    private mainNavService = inject(MainNavService);
    private storage = inject(TemporaryStorageService);
    private router = inject(Router);
    private route = inject(ActivatedRoute);
    private nodeHelper = inject(NodeHelperService);
    private authentication = inject(AuthenticationService);
    private user = inject(UserService);
    private ngZone = inject(NgZone);
    private rocketChat = inject(RocketChatService);
    private dialogs = inject(DialogsService);
    private licenseAgreement = inject(LicenseAgreementService);
    private searchField = inject(SearchFieldService);
    private imprintPrivacy = inject(ImprintPrivacyService);
    private translate = inject(TranslateService);
    private announcer = inject(LiveAnnouncer);

    // FIXME: This component contains a lot of business logic, that does not need to be exposed to
    // the rest of the application, but should live in a service. Refactoring into an internal
    // main-nav service would be a good solution.

    private static readonly ID_ATTRIBUTE_NAME = 'data-banner-id';

    @ViewChild(TopBarComponent) topBar: TopBarComponent;
    @ViewChild('userMenuMobile') userMenuMobile: TemplateRef<unknown>;
    @ViewChild('tabNav') tabNav: ElementRef;

    private shouldAlwaysHide = this.storage.get(TemporaryStorageService.OPTION_HIDE_MAINNAV, false);
    /**
     * Whether the query param `mainnav=false` was set on the initial request.
     *
     * We save the value here, so we don't loose it on route changes.
     */
    private hiddenByQueryParam: boolean;

    @HostBinding('class.main-nav-visible') visible = !this.shouldAlwaysHide;
    autoLogoutTimeout$ = new Subject<string>();
    config: any = {};
    nodeStoreIsOpen = false;
    nodeStoreDialogRef: CardDialogRef<void, void> | null = null;
    canEditProfile: boolean;
    userMenuOptions: OptionItem[];
    tutorialElement: ElementRef;
    globalProgress = false;
    showEditProfile: boolean;
    showProfile: boolean;
    showUser = false;
    mainMenuStyle: 'sidebar' | 'dropdown' = 'sidebar';
    currentUser: User;
    canOpen: boolean;
    mainNavConfig: MainNavConfig;
    searchFieldEnabled: boolean;

    private readonly initDone$ = new ReplaySubject<void>();
    private readonly destroyed$ = new Subject<void>();
    private editUrl: string;
    private lastScroll = -1;
    private elementsTopY = 0;
    private elementsBottomY = 0;
    private fixScrollElements = false;
    private about: About;
    private queryParams: Params;

    ngOnInit(): void {
        this.init();
        this.registerMainNavConfig();
        this.registerSearchField();
        this.registerCurrentUser();
        this.registerAutoLogoutDialog();
        this.registerSessionExpiryWarning();
        this.registerAutoLogoutTimeout();
        this.registerHandleScroll();
        this.showLicenseAgreement();
    }

    ngAfterViewInit() {
        void this.refreshBanner();
    }

    ngOnDestroy(): void {
        this.mainNavService.registerMainNav(null);
        this.destroyed$.next();
        this.destroyed$.complete();
    }

    @HostListener('window:resize')
    onResize() {
        void this.updateUserOptions();
    }

    private init(): void {
        this.mainNavService.registerMainNav(this);
        this.setMenuStyle();

        this.connector.setRoute(this.route, this.router).subscribe(() => {
            this.aboutService.getAbout().subscribe((about) => {
                this.about = about;
                this.initDone$.next();
                this.initDone$.complete();
            });
        });
    }
    private registerMainNavConfig() {
        const mainNavConfig$ = this.mainNavService.observeMainNavConfig().pipe(
            // Update `this.mainNavConfig` as soon as possible
            tap((config) => (this.mainNavConfig = config)),
        );
        rxjs.combineLatest([
            mainNavConfig$,
            this.user.observeCurrentUserInfo(),
            this.route.queryParams,
            this.initDone$,
        ])
            .pipe(takeUntil(this.destroyed$), delay(0))
            .subscribe(([mainNavConfig, userInfo, queryParams]) => {
                this.updateConfig(mainNavConfig, userInfo, queryParams);
                // this.changeDetectorRef.detectChanges();
            });
    }

    private registerSearchField() {
        this.searchField
            .observeEnabled()
            .pipe(takeUntil(this.destroyed$))
            .subscribe((searchFieldEnabled) => (this.searchFieldEnabled = searchFieldEnabled));
    }

    private updateConfig(
        mainNavConfig: MainNavConfig,
        userInfo: CurrentUserInfo,
        queryParams: Params,
    ): void {
        this.mainNavService.setVisible(this.getIsVisible(mainNavConfig, queryParams));
        this.visible = this.mainNavService.isVisible;
        this.canOpen = mainNavConfig.canOpen;
        if (!userInfo.loginInfo.isValidLogin) {
            this.canOpen = userInfo.loginInfo.isGuest;
            this.checkConfig();
            return;
        }
        this.queryParams = queryParams;
        if (queryParams.noNavigation === 'true') {
            this.canOpen = false;
        }
        if (queryParams.connector) {
            void this.topBar.createMenu?.showCreateConnector({
                connector: this.topBar.createMenu?.connectorList?.filter(
                    (c) => c.id === queryParams.connector,
                )[0],
            });
        }
        if (queryParams.nodeStore === 'true') {
            void this.openNodeStore();
        } else {
            this.closeNodeStore();
        }
        this.showUser = mainNavConfig.currentScope !== 'login' && mainNavConfig.showUser;
        this.checkConfig();
        this.canEditProfile = userInfo.user.editProfile;
    }

    private async openNodeStore(): Promise<void> {
        if (this.nodeStoreIsOpen) {
            return;
        }
        this.nodeStoreIsOpen = true;
        this.nodeStoreDialogRef = await this.dialogs.openNodeStoreDialog();
        this.nodeStoreDialogRef.afterClosed().subscribe(() => {
            this.nodeStoreIsOpen = false;
            this.nodeStoreDialogRef = null;
            // Remove the query parameter only if it wasn't already removed by navigation (and the
            // dialog closed because of that).
            this.route.queryParams
                .pipe(
                    take(1),
                    filter(({ nodeStore }) => nodeStore === 'true'),
                )
                .subscribe(() => this.setNodeStore(false));
        });
    }

    private closeNodeStore(): void {
        if (this.nodeStoreDialogRef) {
            this.nodeStoreDialogRef.close();
        }
    }

    private getIsVisible(mainNavConfig: MainNavConfig, queryParams: Params): boolean {
        this.hiddenByQueryParam ??= queryParams.mainnav === 'false';
        if (this.shouldAlwaysHide || !this.mainNavConfig.show) {
            return false;
        } else if (
            this.hiddenByQueryParam &&
            ['login', 'search', 'collections'].includes(mainNavConfig.currentScope)
        ) {
            return false;
        } else {
            return true;
        }
    }

    private registerHandleScroll(): void {
        this.appContainer.registerScrollEvents(
            (event) => this.handleScroll(event),
            this.destroyed$,
            { events: ['scroll', 'touchmove'] }, // Not needed?
        );
    }

    private async handleScroll(event: Event) {
        if (this.storage.get(TemporaryStorageService.OPTION_DISABLE_SCROLL_LAYOUT, false)) {
            return;
        }
        if (event != null) {
            window.requestAnimationFrame(() => this.handleScrollHide());
        }
    }

    setNodeStore(value: boolean) {
        UIHelper.changeQueryParameter(this.router, this.route, 'nodeStore', value || null);
    }

    openProfileDialog() {
        this.showProfile = true;
    }

    openProfile() {
        void this.router.navigate([UIConstants.ROUTER_PREFIX + 'profiles', RestConstants.ME]);
    }

    async refreshBanner(): Promise<void> {
        await new Promise((resolve) => resolve(void 0));
        await this.handleScroll(null);
    }

    showHelp(url: string) {
        UIHelper.openUrl(url, this.bridge, OPEN_URL_MODE.BlankSystemBrowser);
    }

    startTutorial() {
        this.user
            .observeCurrentUserInfo()
            .pipe(
                filter(({ user }) => user != null),
                filter(
                    ({ user, loginInfo }) =>
                        loginInfo.statusCode === RestConstants.STATUS_CODE_OK &&
                        user?.editProfile &&
                        this.configService.instant('editProfile', false),
                ),
                take(1),
                switchMap(() => this.uiService.waitForComponent(this, 'topBar')),
                switchMap(() => this.uiService.waitForComponent(this.topBar, 'userRef')),
            )
            .subscribe((userRef) => (this.tutorialElement = userRef));
    }

    setFixMobileElements(fix: boolean) {
        this.fixScrollElements = fix;
        this.handleScrollHide();
    }

    isSafe() {
        return (
            this.connector.getCurrentLogin() &&
            this.connector.getCurrentLogin().currentScope === RestConstants.SAFE_SCOPE
        );
    }

    showLicenses() {
        void this.dialogs.openThirdPartyLicensesDialog();
    }

    showChat() {
        return this.rocketChat._data;
    }

    getChatCount() {
        return this.rocketChat.unread;
    }

    openChat() {
        this.rocketChat.opened = true;
        this.rocketChat.unread = 0;
    }

    isCreateAllowed() {
        // @TODO: May Check for more constrains
        return (
            this.mainNavConfig.create?.allowed === true &&
            !this.connector.getCurrentLogin()?.isGuest &&
            this.queryParams?.reurlCreate !== 'false'
        );
    }

    logout() {
        this.globalProgress = true;
        this.uiService.handleLogout().subscribe(() => this.finishLogout());
    }

    private login(reurl = false) {
        this.uiService.goToLogin('', reurl ? window.location.href : '');
    }

    private checkConfig() {
        this.configService.getAll().subscribe((data: any) => {
            this.config = data;
            this.editUrl = data.editProfileUrl;
            this.showEditProfile = data.editProfile;
            void this.updateUserOptions();
        });
    }

    private setMenuStyle() {
        this.configService.get('mainnav.mainMenuStyle').subscribe({
            next: (mainMenuStyle?: string) => {
                switch (mainMenuStyle) {
                    case 'sidebar':
                    case 'dropdown':
                        this.mainMenuStyle = mainMenuStyle;
                        break;
                    case undefined:
                    case null:
                        break;
                    default:
                        console.error(
                            `Unsupported value for config mainMenuStyle: ${mainMenuStyle}`,
                        );
                }
            },
        });
    }

    private finishLogout() {
        if (this.config.logout && this.config.logout.next) {
            window.location.href = this.config.logout.next;
        } else {
            this.login(false);
        }
        this.globalProgress = false;
    }

    private showLicenseAgreement() {
        this.licenseAgreement.waitForAgreementCleared().subscribe(() => {
            this.startTutorial();
        });
    }

    private async updateUserOptions() {
        const mainGroup = new OptionGroup('main', 15);
        this.userMenuOptions = [];
        if (
            this.connector.getCurrentLogin()?.statusCode === RestConstants.STATUS_CODE_OK &&
            this.about.plugins?.filter((s) => s.id === RestConstants.PLUGIN_KAFKA_NOTIFICATION)
                .length > 0
        ) {
            /*
            this.userMenuOptions.push(
                new OptionItem('NOTIFICATION.MENU', 'notifications', async () => {
                    await this.dialogs.openNotificationDialog();
                }),
            );
             */
        }
        if (
            !this.connector.getCurrentLogin()?.isGuest &&
            !this.connector.getCurrentLogin()?.currentScope
        ) {
            const manageProfile = new OptionItem('EDIT_ACCOUNT', 'manage_accounts', () =>
                this.openProfile(),
            );
            manageProfile.customShowCallback = async () => !UIService.isMobileWidth();
            manageProfile.group = mainGroup;
            manageProfile.priority = 10;
            this.userMenuOptions.push(manageProfile);
            const manageProfileMobile = new OptionItem('EDIT_ACCOUNT', 'manage_accounts', () =>
                this.openProfile(),
            );
            manageProfileMobile.customTemplate = this.userMenuMobile;
            manageProfileMobile.customShowCallback = async () => UIService.isMobileWidth();
            manageProfileMobile.group = mainGroup;
            manageProfileMobile.priority = 10;
            this.userMenuOptions.push(manageProfileMobile);
            if (
                this.connector.hasToolPermissionInstant(RestConstants.TOOLPERMISSION_SIGNUP_GROUP)
            ) {
                const signup = new OptionItem('SIGNUP_GROUP.TITLE', 'group_add', () => {
                    void this.dialogs.openJoinGroupDialog();
                });
                signup.group = mainGroup;
                signup.priority = 20;
                this.userMenuOptions.push(signup);
            }
        }
        if (this.connector.getCurrentLogin()?.isGuest) {
            if (this.config.loginOptions) {
                for (const login of this.config.loginOptions) {
                    const loginOption = new OptionItem(
                        login.name,
                        '',
                        () => (window.location.href = login.url),
                    );
                    loginOption.priority = 10;
                    loginOption.group = mainGroup;
                    this.userMenuOptions.push(loginOption);
                }
            } else {
                const loginOption = new OptionItem('SIDEBAR.LOGIN', 'person', () =>
                    this.login(true),
                );
                loginOption.priority = 10;
                loginOption.group = mainGroup;
                this.userMenuOptions.push(loginOption);
            }
        }
        /*if (
            this._currentScope === 'workspace' ||
            this._currentScope === 'search' ||
            this._currentScope === 'stream' ||
            this._currentScope === 'collections'
        ) {*/
        const boomarkOption = new OptionItem('SEARCH.NODE_STORE.TITLE', 'bookmark_border', () =>
            this.setNodeStore(true),
        );
        boomarkOption.group = mainGroup;
        boomarkOption.priority = 30;
        this.userMenuOptions.push(boomarkOption);
        // }
        const accessibilityOptions = new OptionItem(
            'OPTIONS.ACCESSIBILITY',
            'accessibility',
            () => {
                void this.dialogs.openAccessibilityDialog();
            },
        );
        accessibilityOptions.group = mainGroup;
        accessibilityOptions.priority = 40;
        this.userMenuOptions.push(accessibilityOptions);
        for (const option of this.getConfigMenuHelpOptions()) {
            this.userMenuOptions.push(option);
        }
        const infoGroup = new OptionGroup('info', 20);
        if (this.imprintPrivacy.imprintUrl()) {
            const option = new OptionItem('IMPRINT', 'info', () =>
                this.imprintPrivacy.openImprint(),
            );
            option.group = infoGroup;
            option.mediaQueryType = UIConstants.MEDIA_QUERY_MAX_WIDTH;
            option.mediaQueryValue = UIConstants.MOBILE_TAB_SWITCH_WIDTH;
            this.userMenuOptions.push(option);
        }
        if (this.imprintPrivacy.privacyInformationUrl()) {
            const option = new OptionItem('PRIVACY_INFORMATION', 'verified_user', () =>
                this.imprintPrivacy.openPrivacy(),
            );
            option.group = infoGroup;
            option.mediaQueryType = UIConstants.MEDIA_QUERY_MAX_WIDTH;
            option.mediaQueryValue = UIConstants.MOBILE_TAB_SWITCH_WIDTH;
            this.userMenuOptions.push(option);
        }
        const option = new OptionItem('LICENSE_INFORMATION', 'lightbulb_outline', () =>
            this.showLicenses(),
        );
        option.group = infoGroup;
        if (this.mainMenuStyle === 'sidebar') {
            option.mediaQueryType = UIConstants.MEDIA_QUERY_MAX_WIDTH;
            option.mediaQueryValue = UIConstants.MOBILE_TAB_SWITCH_WIDTH;
        }
        this.userMenuOptions.push(option);

        if (!this.connector.getCurrentLogin()?.isGuest) {
            const logoutGroup = new OptionGroup('logout', 40);
            const logout = new OptionItem('LOGOUT', 'logout', () => this.logout());
            logout.group = logoutGroup;
            this.userMenuOptions.push(logout);
        }
        this.applyUserMenuOverrides(this.userMenuOptions);
        this.userMenuOptions = this.optionsHelperService.applyExternalOptions(
            this.userMenuOptions,
            this.mainNavConfig.customUserMenuOptions,
        );
        this.userMenuOptions.forEach((o) => {
            o.elementType = [ElementType.NoneOrUnknown];
        });
        this.userMenuOptions = await this.optionsHelperService.filterOptions(
            this.userMenuOptions,
            Target.Actionbar,
        );
    }

    private applyUserMenuOverrides(options: OptionItem[]): void {
        this.configService
            .get('userMenuOverrides')
            .subscribe((overrides) =>
                this.nodeHelper.applyCustomNodeOptions(overrides, null, null, options),
            );
    }

    private getConfigMenuHelpOptions() {
        if (!this.config.helpMenuOptions) {
            // console.warn('config does not contain helpMenuOptions, will not display any options');
            return [];
        }
        const versionParts = this.about.version.repository.split('.');
        const version = versionParts[0] + '.' + versionParts[1];
        const group = new OptionGroup('help', 30);
        return this.config.helpMenuOptions.map(
            (entry: { key: string; icon: string; url: string }) => {
                const option = new OptionItem(entry.key, entry.icon, () =>
                    window.open(entry.url.replace(':version', version)),
                );
                option.group = group;
                return option;
            },
        );
    }

    /**
     * Method to dynamically hide objects when scrolling on mobile
     * Add css class mobile-move-top or mobile-move-bottom for specific items
     */
    private handleScrollHide() {
        if (this.tabNav == null || this.tabNav.nativeElement == null) {
            return;
        }
        const scrollContainer = this.appContainer.getScrollContainer();
        const scrollContainerOffset = this.appContainer.hasScrollContainer()
            ? scrollContainer.getBoundingClientRect().top
            : 0;
        const scrollY = this.appContainer.hasScrollContainer()
            ? scrollContainer.scrollTop
            : // Take the scroll position inside a viewport that was zoomed in using pinch-to-zoom into
              // account. This allows us to scroll bottom elements out of view, but is not really needed
              // for top elements. Using for both as long as no problems come up.
              (window as any).visualViewport?.pageTop ?? window.scrollY;
        if (this.lastScroll === -1) {
            this.lastScroll = scrollY;
            return;
        }
        const elementsTop: any = document.getElementsByClassName('mobile-move-top');
        const elementsBottom: any = document.getElementsByClassName('mobile-move-bottom');
        let top = -1;
        let bottom = -1;
        for (let i = 0; i < elementsTop.length; i++) {
            const rect = elementsTop.item(i).getBoundingClientRect();
            if (bottom === -1 || bottom < rect.bottom - scrollContainerOffset) {
                bottom = rect.bottom - scrollContainerOffset;
            }
        }
        for (let i = 0; i < elementsBottom.length; i++) {
            const rect = elementsBottom.item(i).getBoundingClientRect();
            if (top === -1 || top > rect.top - scrollContainerOffset) {
                top = rect.top - scrollContainerOffset;
            }
        }
        let diffTop = scrollY - this.lastScroll;
        let diffBottom = scrollY - this.lastScroll;
        if (diffTop < 0) {
            diffTop *= 2;
        }
        if (diffBottom < 0) {
            diffBottom *= 2;
        }

        // Don't move top elements any further up when they already lie above the screen.
        if (diffTop > 0 && bottom < 0) {
            diffTop = 0;
        }
        // Don't move bottom elements any further down when they already lie below the screen.
        if (diffBottom > 0 && top > scrollContainer.clientHeight) {
            diffBottom = 0;
        }
        // Don't move bottom elements any further up when the page is zoomed in on mobile.
        if (diffBottom < 0 && (window as any).visualViewport?.scale > 1) {
            diffBottom = 0;
        }
        this.elementsTopY += diffTop;
        this.elementsTopY = Math.max(0, this.elementsTopY);
        this.elementsBottomY += diffBottom;
        this.elementsBottomY = Math.max(0, this.elementsBottomY);
        // For ios elastic scroll
        if (scrollContainer.scrollTop < 0 || this.fixScrollElements || !UIService.isMobileWidth()) {
            this.elementsTopY = 0;
            this.elementsBottomY = 0;
        }
        for (let i = 0; i < elementsTop.length; i++) {
            elementsTop.item(i).style.position = 'relative';
            elementsTop.item(i).style.top = -this.elementsTopY + 'px';
        }
        for (let i = 0; i < elementsBottom.length; i++) {
            elementsBottom.item(i).style.position = 'relative';
            elementsBottom.item(i).style.top = this.elementsBottomY + 'px';
        }
        this.lastScroll = scrollY;
    }

    private showTimeout() {
        return (
            !this.bridge.isRunningCordova() &&
            (this.isSafe() ||
                this.configService.instant('sessionExpiredDialog', {
                    show: true,
                }).show)
        );
    }

    private getTimeoutString(timeUntilLogout: number): string {
        const time = Math.ceil(timeUntilLogout / 1000);
        const min = Math.floor(time / 60);
        const sec = time % 60;
        if (time >= 0) {
            return this.formatTimeout(min, 2) + ':' + this.formatTimeout(sec, 2);
        } else {
            return '';
        }
    }

    private registerCurrentUser(): void {
        this.user
            .observeCurrentUserInfo()
            .pipe(takeUntil(this.destroyed$))
            .subscribe(async ({ user, loginInfo }) => {
                this.currentUser = user?.person;
            });
    }

    private registerAutoLogoutTimeout(): void {
        this.authentication
            .observeTimeUntilAutoLogout(1000)
            .pipe(
                takeUntil(this.destroyed$),
                tap((timeUntilLogout) =>
                    this.eventsService.broadcastEvent(
                        FrameEventsService.EVENT_SESSION_TIMEOUT,
                        timeUntilLogout / 1000,
                    ),
                ),
                map((timeUntilLogout) => this.getTimeoutString(timeUntilLogout)),
                tap((t) => this.autoLogoutTimeout$.next(t)),
            )
            .subscribe(() => {});
    }

    private registerAutoLogoutDialog(): void {
        if (this.showTimeout()) {
            this.authentication
                .observeAutoLogout()
                .pipe(takeUntil(this.destroyed$))
                .subscribe(() => void this.showAutoLogoutDialog());
        }
    }

    /** Warns before the automatic logout and offers to extend the session (WCAG 2.2.1). */
    private registerSessionExpiryWarning(): void {
        if (!this.showTimeout()) {
            return;
        }
        rxjs.combineLatest([
            this.authentication.observeAutoLogoutTime(),
            this.authentication.observeLoginInfo(),
        ])
            .pipe(
                takeUntil(this.destroyed$),
                // Every API request moves the logout time.
                switchMap(([logoutTime, loginInfo]) => {
                    const leadTime = getSessionExpiryWarningLeadTime(
                        loginInfo.sessionTimeout * 1000,
                    );
                    if (!logoutTime || leadTime === null) {
                        return rxjs.EMPTY;
                    }
                    const delayMs = Math.max(0, logoutTime.getTime() - leadTime - Date.now());
                    return rxjs.timer(delayMs).pipe(map(() => logoutTime));
                }),
                filter((logoutTime) => logoutTime.getTime() > Date.now()),
            )
            .subscribe((logoutTime) => void this.showSessionExpiryWarning(logoutTime));
    }

    private async showSessionExpiryWarning(logoutTime: Date): Promise<void> {
        const time = logoutTime.toLocaleTimeString(this.translate.currentLang, {
            hour: '2-digit',
            minute: '2-digit',
            second: '2-digit',
        });
        const dialogRef = await this.dialogs.openGenericDialog({
            title: 'WORKSPACE.SESSION_EXPIRY_WARNING',
            message: 'WORKSPACE.SESSION_EXPIRY_WARNING_INFO',
            messageParameters: { time },
            buttons: [{ label: 'WORKSPACE.SESSION_EXTEND', config: { color: 'primary' } }],
            closable: Closable.Standard,
        });
        this.focusPrimaryDialogButton(dialogRef);
        // The dialog itself only announces its title and the focused button.
        void this.announcer.announce(
            this.translate.instant('WORKSPACE.SESSION_EXPIRY_WARNING_INFO', { time }),
            'assertive',
        );
        // Obsolete once the logout time moved or the user was logged out.
        this.authentication
            .observeAutoLogoutTime()
            .pipe(
                filter((time) => time?.getTime() !== logoutTime.getTime()),
                take(1),
                takeUntil(dialogRef.afterClosed()),
            )
            .subscribe(() => dialogRef.close());
        const result = await rxjs.firstValueFrom(dialogRef.afterClosed());
        if (result === 'WORKSPACE.SESSION_EXTEND') {
            // validateSession resets the backend's inactivity timer.
            this.authentication.forceLoginInfoRefresh();
            const loginInfo = await rxjs.firstValueFrom(this.authentication.observeLoginInfo());
            // The backend may have ended the session already (e.g. clock offset).
            if (loginInfo.statusCode !== RestConstants.STATUS_CODE_OK) {
                void this.showAutoLogoutDialog();
            }
        }
    }

    private async showAutoLogoutDialog(): Promise<void> {
        const next = window.location.href;
        this.topBar?.mainMenuSidebar?.hide();
        // close all other dialogs which might display data
        this.dialogs.openDialogs.forEach((dialog) => dialog.close());
        // remove the whole app from the DOM so no data remains visible behind the dialog
        // (the dialog itself lives in the .cdk-overlay-container which is a sibling of es-app)
        document.querySelector('es-app')?.remove();
        const dialogRef = await this.dialogs.openGenericDialog({
            title: 'WORKSPACE.AUTOLOGOUT',
            message: 'WORKSPACE.AUTOLOGOUT_INFO',
            messageParameters: {
                minutes: Math.round(this.connector.logoutTimeout / 60).toString(),
            },
            buttons: [{ label: 'WORKSPACE.RELOGIN', config: { color: 'primary' } }],
            closable: Closable.Disabled,
        });
        this.focusPrimaryDialogButton(dialogRef);
        await dialogRef.afterClosed().toPromise();
        // hard reload: the app DOM is gone and all in-memory data must be cleared as well
        this.uiService.goToLogin(this.isSafe() ? RestConstants.SAFE_SCOPE : null, next, {
            hardReload: true,
        });
    }

    /**
     * Focuses the primary button of a generic dialog. Its buttons render after the initial focus,
     * which otherwise stays on the dialog container.
     */
    private focusPrimaryDialogButton(dialogRef: CardDialogRef<unknown, unknown>): void {
        dialogRef
            .observeConfig()
            .pipe(
                filter((config) => !!config.buttons?.length),
                take(1),
                delay(0),
                takeUntil(dialogRef.afterClosed()),
            )
            .subscribe(() => {
                const containers = document.querySelectorAll<HTMLElement>(
                    'es-card-dialog-container',
                );
                const container = containers[containers.length - 1];
                if (container?.contains(document.activeElement)) {
                    container
                        .querySelector<HTMLElement>('es-card-actions button:last-of-type')
                        ?.focus();
                }
            });
    }

    private formatTimeout(num: number, size: number) {
        let s = num + '';
        while (s.length < size) {
            s = '0' + s;
        }
        return s;
    }
}
