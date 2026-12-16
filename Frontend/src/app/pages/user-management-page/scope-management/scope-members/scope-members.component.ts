import { Component, computed, effect, inject, input, signal } from '@angular/core';
import { toSignal } from '@angular/core/rxjs-interop';
import { Clipboard } from '@angular/cdk/clipboard';
import { FormsModule } from '@angular/forms';
import { MatButtonModule } from '@angular/material/button';
import { MatButtonToggleModule } from '@angular/material/button-toggle';
import { MatChipInputEvent, MatChipsModule } from '@angular/material/chips';
import { COMMA, ENTER, SEMICOLON, SPACE } from '@angular/cdk/keycodes';
import { MatFormFieldModule } from '@angular/material/form-field';
import { MatInputModule } from '@angular/material/input';
import { MatTooltipModule } from '@angular/material/tooltip';
import { TranslatePipe } from '@ngx-translate/core';
import {
    AuthenticationService,
    Authority,
    HOME_REPOSITORY,
    IamV1Service,
    RestConstants,
    ScopeInviteResult,
    ScopesService,
    UserSimple,
} from 'ngx-edu-sharing-api';
import {
    AuthorityNamePipe,
    EduSharingUiCommonModule,
    EduSharingUiModule,
    InfoMessageComponent,
} from 'ngx-edu-sharing-ui';
import { firstValueFrom, of } from 'rxjs';
import { map } from 'rxjs/operators';
import { Toast } from '../../../../services/toast';
import { SharedModule } from '../../../../shared/shared.module';
import { AuthoritySearchMode } from '../../../../shared/components/authority-search-input/authority-search-input.component';
import { DialogsService } from '../../../../features/dialogs/dialogs.service';
import { Closable } from '../../../../features/dialogs/card-dialog/card-dialog-config';

/** a member of the scope group, with its role */
export type ScopeMember = {
    user: UserSimple;
    /** member of the admin group (org admin of the scope) */
    admin: boolean;
};

/** at most this many members are listed (no paging yet) */
const MAX_MEMBERS = 1000;

/**
 * Members of a scope ("Mitglieder & Einladen" in the scope editor). A scope group is an
 * organization: members are the users of the group, admins the users of its admin group
 * (`ORG_ADMINISTRATORS`). Org admins of the scope invite people by mail (a signed link: they log
 * in or register and join, see the join page), add existing users directly, remove members and
 * switch their role between member and admin.
 */
@Component({
    selector: 'es-scope-members',
    templateUrl: './scope-members.component.html',
    styleUrls: ['./scope-members.component.scss'],
    imports: [
        EduSharingUiCommonModule,
        EduSharingUiModule,
        FormsModule,
        InfoMessageComponent,
        SharedModule,
        MatButtonModule,
        MatButtonToggleModule,
        MatChipsModule,
        MatFormFieldModule,
        MatInputModule,
        MatTooltipModule,
        TranslatePipe,
    ],
})
export class ScopeMembersComponent {
    private iam = inject(IamV1Service);
    private toast = inject(Toast);
    private dialogs = inject(DialogsService);
    private authorityName = inject(AuthorityNamePipe);
    private authentication = inject(AuthenticationService);
    protected readonly AuthoritySearchMode = AuthoritySearchMode;
    private scopesService = inject(ScopesService);
    private clipboard = inject(Clipboard);

    /** authority name of the scope group */
    readonly scopeId = input.required<string>();

    readonly members = signal<ScopeMember[] | null>(null);
    /** admin group of the scope (null: not found, members can't be promoted) */
    readonly adminGroup = signal<string | null>(null);
    readonly loading = signal(false);
    readonly saving = signal(false);
    readonly filter = signal('');
    readonly filteredMembers = computed(() => {
        const filter = this.filter().trim().toLowerCase();
        const members = this.members() ?? [];
        if (!filter) {
            return members;
        }
        return members.filter((m) =>
            [m.user.authorityName, this.authorityName.transform(m.user), m.user.profile?.email]
                .filter(Boolean)
                .some((value) => value.toLowerCase().includes(filter)),
        );
    });
    private readonly login = toSignal(this.authentication.observeLoginInfo());
    /**
     * an org admin can't remove or demote the own account (no lock out); a global admin keeps the
     * access anyway and may change it
     */
    isLocked(member: ScopeMember): boolean {
        const login = this.login();
        return !login?.isAdmin && member.user.authorityName === login?.authorityName;
    }

    /** mail addresses to invite, one chip each */
    readonly inviteEmails = signal<string[]>([]);
    readonly inviteSeparators = [ENTER, COMMA, SEMICOLON, SPACE];
    readonly invalidEmails = computed(() =>
        this.inviteEmails().filter((email) => !ScopeMembersComponent.isMail(email)),
    );
    /** links of the last invitation (for copying them by hand) */
    readonly inviteResult = signal<ScopeInviteResult | null>(null);

    constructor() {
        effect(() => void this.load(this.scopeId()));
    }

    isMember(user: Pick<Authority, 'authorityName'>): boolean {
        return !!this.members()?.some((m) => m.user.authorityName === user.authorityName);
    }

    async load(scopeId = this.scopeId()) {
        this.loading.set(true);
        try {
            const [members, adminGroup] = await Promise.all([
                this.getUsers(scopeId),
                this.getAdminGroup(scopeId),
            ]);
            const admins = adminGroup ? await this.getUsers(adminGroup) : [];
            const adminNames = new Set(admins.map((a) => a.authorityName));
            // admins are members via the admin group: list them, too
            const all = [...members];
            for (const admin of admins) {
                if (!all.some((m) => m.authorityName === admin.authorityName)) {
                    all.push(admin);
                }
            }
            this.adminGroup.set(adminGroup);
            this.members.set(
                all
                    .map((user) => ({ user, admin: adminNames.has(user.authorityName) }))
                    .sort(
                        (a, b) =>
                            Number(b.admin) - Number(a.admin) ||
                            this.authorityName
                                .transform(a.user)
                                .localeCompare(this.authorityName.transform(b.user)),
                    ),
            );
        } catch (e) {
            this.members.set([]);
            this.toast.error(e);
        } finally {
            this.loading.set(false);
        }
    }

    /** adds an existing user (es-authority-search-input) to the scope group */
    async invite(user: Authority) {
        if (!user?.authorityName || this.isMember(user)) {
            if (user && this.isMember(user)) {
                this.toast.toast('SCOPES.ADMIN.MEMBERS.ALREADY_MEMBER_TOAST', {
                    name: this.authorityName.transform(user),
                });
            }
            return;
        }
        await this.run(
            () =>
                firstValueFrom(
                    this.iam.addMembership({
                        repository: HOME_REPOSITORY,
                        group: this.scopeId(),
                        member: user.authorityName,
                    }),
                ),
            'SCOPES.ADMIN.MEMBERS.INVITED',
            { name: this.authorityName.transform(user) },
        );
    }

    static isMail(value: string): boolean {
        return /^[^@\s]+@[^@\s]+\.[^@\s]+$/.test(value);
    }

    /** adds the typed address(es) as chips; a pasted list is split */
    addInviteEmails(value: string) {
        const emails = (value ?? '')
            .split(/[\s,;]+/)
            .map((e) => e.trim().toLowerCase())
            .filter(Boolean);
        if (emails.length) {
            this.inviteEmails.update((list) => [...new Set([...list, ...emails])]);
        }
    }

    onInviteToken(event: MatChipInputEvent) {
        this.addInviteEmails(event.value);
        event.chipInput.clear();
    }

    onInvitePaste(event: ClipboardEvent, input: HTMLInputElement) {
        const text = event.clipboardData?.getData('text') ?? '';
        if (/[\s,;]/.test(text.trim())) {
            event.preventDefault();
            this.addInviteEmails(input.value + text);
            input.value = '';
        }
    }

    removeInviteEmail(email: string) {
        this.inviteEmails.update((list) => list.filter((e) => e !== email));
    }

    /** sends an invitation link to each address: the receivers log in or register and join */
    async sendInvites() {
        const emails = this.inviteEmails();
        if (!emails.length || this.invalidEmails().length) {
            return;
        }
        this.saving.set(true);
        try {
            const result = await firstValueFrom(this.scopesService.invite(this.scopeId(), emails));
            this.inviteResult.set(result);
            this.inviteEmails.set([]);
            this.toast.toast('SCOPES.ADMIN.MEMBERS.INVITE_SENT', {
                count: String(result.invitations?.length ?? 0),
            });
        } catch (e) {
            this.toast.error(e);
        } finally {
            this.saving.set(false);
        }
    }

    copyLink(link: string) {
        this.clipboard.copy(link);
        this.toast.toast('SCOPES.ADMIN.MEMBERS.LINK_COPIED');
    }

    async setAdmin(member: ScopeMember, admin: boolean) {
        const group = this.adminGroup();
        if (!group) {
            return;
        }
        const params = {
            repository: HOME_REPOSITORY,
            group,
            member: member.user.authorityName,
        };
        await this.run(
            () =>
                firstValueFrom(
                    admin ? this.iam.addMembership(params) : this.iam.deleteMembership(params),
                ),
            admin ? 'SCOPES.ADMIN.MEMBERS.PROMOTED' : 'SCOPES.ADMIN.MEMBERS.DEMOTED',
            { name: this.authorityName.transform(member.user) },
        );
    }

    async remove(member: ScopeMember) {
        const name = this.authorityName.transform(member.user);
        const dialogRef = await this.dialogs.openGenericDialog({
            title: 'SCOPES.ADMIN.MEMBERS.REMOVE_TITLE',
            message: 'SCOPES.ADMIN.MEMBERS.REMOVE_MESSAGE',
            messageParameters: { name },
            closable: Closable.Standard,
            buttons: [
                { label: 'CANCEL', config: { color: 'standard' } },
                { label: 'SCOPES.ADMIN.MEMBERS.REMOVE', config: { color: 'danger' } },
            ],
        });
        if ((await firstValueFrom(dialogRef.afterClosed())) !== 'SCOPES.ADMIN.MEMBERS.REMOVE') {
            return;
        }
        const user = member.user.authorityName;
        await this.run(
            async () => {
                // admins are members via the admin group as well
                const adminGroup = this.adminGroup();
                if (member.admin && adminGroup) {
                    await firstValueFrom(
                        this.iam.deleteMembership({
                            repository: HOME_REPOSITORY,
                            group: adminGroup,
                            member: user,
                        }),
                    );
                }
                try {
                    await firstValueFrom(
                        this.iam.deleteMembership({
                            repository: HOME_REPOSITORY,
                            group: this.scopeId(),
                            member: user,
                        }),
                    );
                } catch (e) {
                    // only an admin: not a direct member of the scope group
                    if (!member.admin) {
                        throw e;
                    }
                }
            },
            'SCOPES.ADMIN.MEMBERS.REMOVED',
            { name },
        );
    }

    /** runs a change, reports it and reloads the members */
    private async run(
        change: () => Promise<unknown>,
        message: string,
        parameters: Record<string, string>,
    ) {
        this.saving.set(true);
        try {
            await change();
            this.toast.toast(message, parameters);
            await this.load();
        } catch (e) {
            this.toast.error(e);
            // reset controls that already show the new state (e.g. the role toggle)
            await this.load();
        } finally {
            this.saving.set(false);
        }
    }

    private async getUsers(group: string): Promise<UserSimple[]> {
        const result = await firstValueFrom(
            this.iam.getMembership({
                repository: HOME_REPOSITORY,
                group,
                authorityType: RestConstants.AUTHORITY_TYPE_USER,
                maxItems: MAX_MEMBERS,
            }),
        );
        // the members endpoint answers user objects (with profile)
        return (result.authorities ?? []) as unknown as UserSimple[];
    }

    private async getAdminGroup(scopeId: string): Promise<string | null> {
        try {
            // answers a GroupEntry ({ group }), not the generated AuthorityEntries
            const result = (await firstValueFrom(
                this.iam.getSubgroupByType({
                    repository: HOME_REPOSITORY,
                    group: scopeId,
                    type: RestConstants.GROUP_TYPE_ADMINISTRATORS,
                }),
            )) as unknown as { group?: Authority };
            return result?.group?.authorityName ?? null;
        } catch (e) {
            return null;
        }
    }
}
