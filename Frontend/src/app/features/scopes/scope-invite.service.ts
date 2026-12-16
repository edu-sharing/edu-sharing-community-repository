import { Injectable, inject } from '@angular/core';
import { Router } from '@angular/router';
import { AuthenticationService } from 'ngx-edu-sharing-api';
import { UIConstants } from 'ngx-edu-sharing-ui';
import { filter } from 'rxjs/operators';

/** route of the join page (link of the invitation mail, see ScopeInviteService in the backend) */
export const JOIN_ROUTE = 'join';
export const JOIN_TOKEN_PARAM = 'token';

/**
 * Keeps the token of an opened invitation link until the user is logged in: registration (mail
 * activation) and single sign-on leave the page without a way back, so the token is stored in the
 * browser and redeemed on the join page after the next valid login.
 */
@Injectable({ providedIn: 'root' })
export class ScopeInviteService {
    private static readonly STORAGE_KEY = 'ES_PENDING_SCOPE_INVITE';
    /** a pending invitation is dropped after this time (the token expires on its own as well) */
    private static readonly MAX_AGE_MS = 30 * 24 * 60 * 60 * 1000;

    private authentication = inject(AuthenticationService);
    private router = inject(Router);

    /** goes to the join page as soon as a user with a pending invitation is logged in */
    setup(): void {
        this.authentication
            .observeLoginInfo()
            .pipe(filter((login) => !!login?.isValidLogin && !login.isGuest))
            .subscribe(() => {
                const token = this.getPending();
                if (token && !this.router.url.includes(UIConstants.ROUTER_PREFIX + JOIN_ROUTE)) {
                    void this.router.navigate([UIConstants.ROUTER_PREFIX + JOIN_ROUTE], {
                        queryParams: { [JOIN_TOKEN_PARAM]: token },
                    });
                }
            });
    }

    setPending(token: string): void {
        try {
            localStorage.setItem(
                ScopeInviteService.STORAGE_KEY,
                JSON.stringify({ token, stored: Date.now() }),
            );
        } catch (e) {
            // storage not available (private mode): only the link of this page works
        }
    }

    getPending(): string | null {
        try {
            const value = JSON.parse(
                localStorage.getItem(ScopeInviteService.STORAGE_KEY) ?? 'null',
            );
            if (!value?.token || Date.now() - value.stored > ScopeInviteService.MAX_AGE_MS) {
                return null;
            }
            return value.token;
        } catch (e) {
            return null;
        }
    }

    clearPending(): void {
        try {
            localStorage.removeItem(ScopeInviteService.STORAGE_KEY);
        } catch (e) {
            // storage not available
        }
    }
}
