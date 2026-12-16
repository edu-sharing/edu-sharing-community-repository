import { Component, OnInit, computed, inject, signal } from '@angular/core';
import { toSignal } from '@angular/core/rxjs-interop';
import { ActivatedRoute, Router } from '@angular/router';
import { TranslatePipe } from '@ngx-translate/core';
import { MatButtonModule } from '@angular/material/button';
import { firstValueFrom } from 'rxjs';
import { filter } from 'rxjs/operators';
import { AuthenticationService, ScopeJoinResult, ScopesService } from 'ngx-edu-sharing-api';
import { EduSharingUiCommonModule, UIConstants, UIService } from 'ngx-edu-sharing-ui';
import { MainNavService } from '../../main/navigation/main-nav.service';
import { ConfigurationService } from '../../core-module/core.module';
import { JOIN_TOKEN_PARAM, ScopeInviteService } from '../../features/scopes/scope-invite.service';

type JoinState = 'loading' | 'login' | 'joined' | 'invalid';

/**
 * Target of the invitation link of a scope (`join?token=…`). Without a login it offers to log in or
 * to register and keeps the token (ScopeInviteService); with a login it redeems the token, activates
 * the scope and opens its editorial page.
 */
@Component({
    selector: 'es-join-page',
    templateUrl: 'join-page.component.html',
    styleUrls: ['join-page.component.scss'],
    imports: [EduSharingUiCommonModule, MatButtonModule, TranslatePipe],
})
export class JoinPageComponent implements OnInit {
    private route = inject(ActivatedRoute);
    private router = inject(Router);
    private authentication = inject(AuthenticationService);
    private scopesService = inject(ScopesService);
    private scopeInvite = inject(ScopeInviteService);
    private ui = inject(UIService);
    private mainNav = inject(MainNavService);
    private configuration = inject(ConfigurationService);

    /** client config `register` (like the login page: local registration unless configured) */
    private readonly registerConfig = toSignal(this.configuration.get('register', { local: true }));
    /** registration is offered locally or by an external registration url */
    readonly canRegister = computed(() => {
        const register = this.registerConfig();
        return !!(register?.local || register?.registerUrl);
    });

    readonly state = signal<JoinState>('loading');
    readonly result = signal<ScopeJoinResult | null>(null);
    private token: string | null = null;

    ngOnInit(): void {
        this.mainNav.setMainNavConfig({ title: 'SCOPES.JOIN.TITLE', currentScope: 'join' });
        this.token =
            this.route.snapshot.queryParamMap.get(JOIN_TOKEN_PARAM) ??
            this.scopeInvite.getPending();
        if (!this.token) {
            this.state.set('invalid');
            return;
        }
        // kept until it is redeemed: registration and single sign-on leave this page
        this.scopeInvite.setPending(this.token);
        void this.start();
    }

    private async start() {
        const login = await firstValueFrom(
            this.authentication.observeLoginInfo().pipe(filter((l) => !!l)),
        );
        if (!login.isValidLogin || login.isGuest) {
            this.state.set('login');
            return;
        }
        try {
            const result = await firstValueFrom(this.scopesService.join(this.token));
            this.scopeInvite.clearPending();
            this.result.set(result);
            this.state.set('joined');
            try {
                // the domain may bind another scope: then the switch is refused, the join is done
                await this.scopesService.setActiveScope(result.scopeId);
            } catch (e) {
                console.warn('could not activate the joined scope', e);
            }
        } catch (e) {
            this.scopeInvite.clearPending();
            this.state.set('invalid');
        }
    }

    login() {
        this.ui.goToLogin(null, window.location.href);
    }

    register() {
        const register = this.registerConfig();
        if (register?.local) {
            void this.router.navigate([UIConstants.ROUTER_PREFIX + 'register']);
        } else if (register?.registerUrl) {
            // external registration: the token stays pending until the next valid login
            window.location.href = register.registerUrl;
        }
    }

    openScope() {
        void this.router.navigate([UIConstants.ROUTER_PREFIX + 'editorial', 'scope']);
    }
}
