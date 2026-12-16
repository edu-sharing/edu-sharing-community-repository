import { Injectable, inject } from '@angular/core';
import { AuthenticationService, RestConstants } from 'ngx-edu-sharing-api';
import { filter } from 'rxjs/operators';
import { Closable } from '../features/dialogs/card-dialog/card-dialog-config';
import { CardDialogRef } from '../features/dialogs/card-dialog/card-dialog-ref';
import { DialogsService } from '../features/dialogs/dialogs.service';
import { OK } from '../features/dialogs/dialog-modules/generic-dialog/generic-dialog-data';

/**
 * Where the blocked state was detected.
 *
 * - `login`: the backend answered a login / session check with the status `PERSON_BLOCKED`
 * - `sso`: a single sign-on login was rejected with `USER_BLOCKED` (error page)
 */
export type UserBlockedSource = 'login' | 'sso';

/**
 * Shows a modal dialog when the account of the user is blocked (person status not active).
 *
 * The default dialog tells the user to contact the operator of the system. Extensions replace it
 * by providing a subclass in `extensionProviders` and overriding `openDialog`, e.g. to link to a
 * booking service when a demo access expired:
 *
 * ```ts
 * { provide: UserBlockedDialogService, useClass: MyUserBlockedDialogService }
 * ```
 */
@Injectable({ providedIn: 'root' })
export class UserBlockedDialogService {
    protected authentication = inject(AuthenticationService);
    protected dialogs = inject(DialogsService);

    /** Set while a dialog is (being) opened, so several triggers show it only once. */
    private isOpen = false;

    /** Opens the dialog whenever the login state reports a blocked person. */
    setup(): void {
        this.authentication
            .observeLoginInfo()
            .pipe(filter((login) => login?.statusCode === RestConstants.STATUS_CODE_PERSON_BLOCKED))
            .subscribe(() => void this.open('login'));
    }

    /**
     * Opens the dialog, unless it is already open.
     *
     * @returns whether a new dialog was opened
     */
    async open(source: UserBlockedSource): Promise<boolean> {
        if (this.isOpen) {
            return false;
        }
        this.isOpen = true;
        try {
            const dialogRef = await this.openDialog(source);
            dialogRef.afterClosed().subscribe(() => (this.isOpen = false));
        } catch (e) {
            this.isOpen = false;
            throw e;
        }
        return true;
    }

    /** Override in extensions to show a different dialog. */
    protected openDialog(source: UserBlockedSource): Promise<CardDialogRef<unknown, unknown>> {
        return this.dialogs.openGenericDialog({
            title: 'LOGIN.PERSON_BLOCKED_TITLE',
            message: 'LOGIN.PERSON_BLOCKED',
            avatar: { kind: 'icon', icon: 'block' },
            closable: Closable.Standard,
            buttons: OK,
        });
    }
}
