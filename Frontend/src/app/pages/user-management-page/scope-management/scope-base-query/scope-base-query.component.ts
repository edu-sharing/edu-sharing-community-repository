import { Component, computed, inject, input, signal } from '@angular/core';
import { Router } from '@angular/router';
import { TranslatePipe } from '@ngx-translate/core';
import { MatButtonModule } from '@angular/material/button';
import { firstValueFrom } from 'rxjs';
import { ScopeQuery, ScopesService } from 'ngx-edu-sharing-api';
import { EduSharingUiCommonModule, InfoMessageComponent } from 'ngx-edu-sharing-ui';
import { Toast } from '../../../../services/toast';
import { RestConstants } from '../../../../core-module/rest/rest-constants';
import { navigateToBaseQuerySearch } from '../../../../features/scopes/scope-base-query-navigation';

/**
 * Content management of a scope ("Inhalteverwaltung" in the scope editor): the base query
 * (candidate queries). Queries are edited on the search page (MVP), which returns to `returnUrl`.
 *
 * The base query is part of the definition of the active scope (the search page saves it there),
 * so another scope has to be activated first.
 */
@Component({
    selector: 'es-scope-base-query',
    templateUrl: 'scope-base-query.component.html',
    styleUrls: ['scope-base-query.component.scss'],
    imports: [TranslatePipe, MatButtonModule, EduSharingUiCommonModule, InfoMessageComponent],
})
export class ScopeBaseQueryComponent {
    private scopesService = inject(ScopesService);
    private router = inject(Router);
    private toast = inject(Toast);

    /** authority name of the scope group */
    readonly scopeId = input.required<string>();
    /** where the search page returns to after editing a query */
    readonly returnUrl = input.required<string>();

    /** the active scope, if it is the edited one */
    readonly scope = computed(() => {
        const scope = this.scopesService.activeScope();
        return scope?.scopeId === this.scopeId() ? scope : null;
    });
    readonly queries = computed<ScopeQuery[]>(
        () => this.scope()?.definition?.baseQuery?.queries ?? [],
    );
    readonly saving = signal(false);

    describe(query: ScopeQuery): string[] {
        return Object.entries(query.criteria ?? {}).map(([key, values]) =>
            key === RestConstants.PRIMARY_SEARCH_CRITERIA
                ? '"' + values.join(', ') + '"'
                : key + ': ' + values.join(', '),
        );
    }

    async activate() {
        this.saving.set(true);
        try {
            await this.scopesService.setActiveScope(this.scopeId());
        } catch (e) {
            this.toast.error(e);
        } finally {
            this.saving.set(false);
        }
    }

    edit(index: number | 'new') {
        void navigateToBaseQuerySearch(
            this.router,
            this.scopeId(),
            index,
            index === 'new' ? null : this.queries()[index],
            this.returnUrl(),
        );
    }

    async remove(index: number) {
        const scope = this.scope();
        if (!scope) {
            return;
        }
        this.saving.set(true);
        try {
            await firstValueFrom(
                this.scopesService.setBaseQuery(scope.scopeId, {
                    ...scope.definition.baseQuery,
                    queries: this.queries().filter((_, i) => i !== index),
                }),
            );
            this.toast.toast('EDITORIAL.SCOPE.BASE_QUERY.REMOVED');
        } catch (e) {
            this.toast.error(e);
        } finally {
            this.saving.set(false);
        }
    }
}
