import { TestBed } from '@angular/core/testing';
import { HttpClient } from '@angular/common/http';
import { TranslateService } from '@ngx-translate/core';
import { of } from 'rxjs';
import { AuthenticationService } from 'ngx-edu-sharing-api';
import { Toast } from '../../services/toast';
import { Oauth2consentPageComponent } from './oauth2consent-page.component';

describe('Oauth2consentPageComponent', () => {
    let toast: jasmine.SpyObj<Toast>;
    let component: Oauth2consentPageComponent;
    let submitted: HTMLFormElement[];

    beforeEach(() => {
        toast = jasmine.createSpyObj('Toast', ['show']);
        TestBed.configureTestingModule({
            providers: [
                {
                    provide: AuthenticationService,
                    useValue: {
                        getOauthConsent: () =>
                            of({
                                clientId: 'client',
                                state: 'st',
                                scopes: ['mcp:read', 'mcp:write'],
                            }),
                    },
                },
                { provide: TranslateService, useValue: { instant: (k: string) => k } },
                { provide: HttpClient, useValue: {} },
                { provide: Toast, useValue: toast },
            ],
        });
        component = TestBed.runInInjectionContext(() => new Oauth2consentPageComponent());
        submitted = [];
        spyOn(HTMLFormElement.prototype, 'submit').and.callFake(function (this: HTMLFormElement) {
            submitted.push(this);
        });
    });

    afterEach(() => submitted.forEach((f) => f.remove()));

    const postedScopes = (form: HTMLFormElement) =>
        Array.from(form.querySelectorAll<HTMLInputElement>('input[name="scope"]')).map(
            (i) => i.value,
        );

    it('posts only the ticked scopes', () => {
        component.scopes[0].checked = true;
        component.scopes[1].checked = false;
        component.validateAndSubmit();
        expect(submitted.length).toBe(1);
        expect(postedScopes(submitted[0])).toEqual(['mcp:read']);
    });

    it('does not post when no scope is ticked', () => {
        component.validateAndSubmit();
        expect(submitted.length).toBe(0);
        expect(toast.show).toHaveBeenCalled();
    });
});
