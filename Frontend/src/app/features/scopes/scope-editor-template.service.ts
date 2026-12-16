import { Injectable, TemplateRef, signal } from '@angular/core';

/** context of the template slots of "edit scope" */
export interface ScopeEditorTemplateContext {
    /** authority name of the scope group */
    scopeId: string;
    displayName: string;
    /** global admin (may change the configuration) */
    isAdmin: boolean;
}

/**
 * Template slots of "edit scope" (scope editor of the user management page) that an extension fills,
 * e.g. from `es-custom-global-extensions`:
 *
 * ```ts
 * inject(ScopeEditorTemplateService).general.set(this.bookingTemplate);
 * ```
 *
 * `$implicit` and the named fields of the template context are a `ScopeEditorTemplateContext`.
 */
@Injectable({ providedIn: 'root' })
export class ScopeEditorTemplateService {
    /**
     * additional content of the section "general" of an existing scope, e.g. a link to the service
     * where the access of the scope is booked
     */
    readonly general = signal<TemplateRef<ScopeEditorTemplateContext> | null>(null);
}
