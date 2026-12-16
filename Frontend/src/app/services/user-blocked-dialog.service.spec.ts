import { Injectable } from '@angular/core';
import { TestBed } from '@angular/core/testing';
import { AuthenticationService, LoginInfo, RestConstants } from 'ngx-edu-sharing-api';
import { ActivatedRoute, Router } from '@angular/router';
import { TranslateService } from '@ngx-translate/core';
import { TranslationsService } from 'ngx-edu-sharing-ui';
import { of, Subject } from 'rxjs';
import { ErrorPageComponent } from '../pages/error-page/error-page.component';
import { CardDialogRef } from '../features/dialogs/card-dialog/card-dialog-ref';
import { DialogsService } from '../features/dialogs/dialogs.service';
import { UserBlockedDialogService, UserBlockedSource } from './user-blocked-dialog.service';

describe('UserBlockedDialogService', () => {
    let loginInfo: Subject<LoginInfo>;
    let afterClosed: Subject<unknown>;
    let dialogs: jasmine.SpyObj<DialogsService>;

    function configure(providers: unknown[] = []) {
        loginInfo = new Subject<LoginInfo>();
        afterClosed = new Subject<unknown>();
        dialogs = jasmine.createSpyObj('DialogsService', ['openGenericDialog']);
        dialogs.openGenericDialog.and.resolveTo({
            afterClosed: () => afterClosed,
        } as unknown as CardDialogRef<never, never>);
        TestBed.configureTestingModule({
            providers: [
                { provide: DialogsService, useValue: dialogs },
                {
                    provide: AuthenticationService,
                    useValue: { observeLoginInfo: () => loginInfo },
                },
                ...(providers as never[]),
            ],
        });
    }

    const flush = () => new Promise((resolve) => setTimeout(resolve));

    it('opens the generic blocked dialog instead of a toast for PERSON_BLOCKED', async () => {
        // Arrange
        configure();
        const service = TestBed.inject(UserBlockedDialogService);
        service.setup();

        // Act
        loginInfo.next({ statusCode: RestConstants.STATUS_CODE_PERSON_BLOCKED } as LoginInfo);
        await flush();

        // Assert
        expect(dialogs.openGenericDialog).toHaveBeenCalledTimes(1);
        const config = dialogs.openGenericDialog.calls.mostRecent().args[0];
        expect(config.title).toBe('LOGIN.PERSON_BLOCKED_TITLE');
        expect(config.message).toBe('LOGIN.PERSON_BLOCKED');
    });

    it('does not open the dialog for other login states', async () => {
        // Arrange
        configure();
        TestBed.inject(UserBlockedDialogService).setup();

        // Act
        loginInfo.next({ statusCode: RestConstants.STATUS_CODE_OK } as LoginInfo);
        loginInfo.next({ statusCode: 'GUEST' } as unknown as LoginInfo);
        await flush();

        // Assert
        expect(dialogs.openGenericDialog).not.toHaveBeenCalled();
    });

    it('shows the dialog only once while it is open', async () => {
        // Arrange
        configure();
        const service = TestBed.inject(UserBlockedDialogService);
        service.setup();

        // Act
        loginInfo.next({ statusCode: RestConstants.STATUS_CODE_PERSON_BLOCKED } as LoginInfo);
        const second = await service.open('sso');
        await flush();
        afterClosed.next(undefined);
        const third = await service.open('sso');

        // Assert
        expect(second).toBeFalse();
        expect(third).toBeTrue();
        expect(dialogs.openGenericDialog).toHaveBeenCalledTimes(2);
    });

    it('lets an extension replace the dialog', async () => {
        // Arrange
        const opened: UserBlockedSource[] = [];
        @Injectable()
        class CustomUserBlockedDialogService extends UserBlockedDialogService {
            protected override openDialog(source: UserBlockedSource) {
                opened.push(source);
                return Promise.resolve({
                    afterClosed: () => afterClosed,
                } as unknown as CardDialogRef<unknown, unknown>);
            }
        }
        configure([
            { provide: UserBlockedDialogService, useClass: CustomUserBlockedDialogService },
        ]);
        TestBed.inject(UserBlockedDialogService).setup();

        // Act
        loginInfo.next({ statusCode: RestConstants.STATUS_CODE_PERSON_BLOCKED } as LoginInfo);
        await flush();

        // Assert
        expect(opened).toEqual(['login']);
        expect(dialogs.openGenericDialog).not.toHaveBeenCalled();
    });
});

describe('ErrorPageComponent USER_BLOCKED', () => {
    it('opens the blocked dialog for a rejected single sign-on login', () => {
        // Arrange
        const userBlockedDialog = jasmine.createSpyObj('UserBlockedDialogService', ['open']);
        userBlockedDialog.open.and.resolveTo(true);
        TestBed.configureTestingModule({
            providers: [
                { provide: UserBlockedDialogService, useValue: userBlockedDialog },
                {
                    provide: ActivatedRoute,
                    useValue: { params: of({ message: 'USER_BLOCKED' }), data: of({}) },
                },
                { provide: Router, useValue: {} },
                { provide: TranslateService, useValue: { instant: (key: string) => key + '!' } },
                { provide: TranslationsService, useValue: { waitForInit: () => of(null) } },
            ],
        });

        // Act
        TestBed.runInInjectionContext(() => new ErrorPageComponent());

        // Assert
        expect(userBlockedDialog.open).toHaveBeenCalledOnceWith('sso');
    });
});
