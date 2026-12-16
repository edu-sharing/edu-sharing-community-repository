import { Router, UrlTree } from '@angular/router';
import { UIConstants } from 'ngx-edu-sharing-ui';

/** sections of "edit scope" (user management page, scope editor) */
export type ScopeEditorSection = 'general' | 'members' | 'metadata' | 'content';

/** query params of the user management page while it shows the editor of one scope only */
export const SCOPE_EDITOR_PARAMS = {
    scopeId: 'scope',
    section: 'scopeSection',
    /** internal url to go back to when the editor is closed, e.g. the editorial page */
    returnUrl: 'scopeReturn',
} as const;

/**
 * Url of the editor of a scope ("Redaktion bearbeiten"). The user management page then shows only
 * this editor, without its tabs.
 */
export function scopeEditorUrl(
    router: Router,
    scopeId: string,
    section: ScopeEditorSection | null = null,
    returnUrl: string | null = null,
): UrlTree {
    return router.createUrlTree([UIConstants.ROUTER_PREFIX + 'permissions'], {
        queryParams: {
            [SCOPE_EDITOR_PARAMS.scopeId]: scopeId,
            [SCOPE_EDITOR_PARAMS.section]: section,
            [SCOPE_EDITOR_PARAMS.returnUrl]: returnUrl,
        },
    });
}
