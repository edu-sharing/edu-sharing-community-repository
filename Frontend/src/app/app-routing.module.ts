import { inject, NgModule } from '@angular/core';
import { Router, RouterModule, Routes } from '@angular/router';
import { UIConstants } from './core-module/core.module';
import { extensionRoutes } from './extension/extension-routes';
import { DialogsNavigationGuard } from './features/dialogs/dialogs-navigation.guard';
import { StartupComponent } from './main/startup.component';
import { getTopicPageQueryParams } from './features/topic-page/shared/utils/collection-topic-page-util';
import { SERVICE_UNAVAILABLE_ROUTE } from './util/service-unavailable';

const routes: Routes = [
    // Overrides and additional routes
    ...extensionRoutes,

    // Entrypoint
    { path: '', component: StartupComponent },

    // App share
    {
        path: UIConstants.ROUTER_PREFIX + 'app/share',
        loadChildren: () =>
            import('./pages/app-share-page/app-share-page.module').then(
                (m) => m.AppSharePageModule,
            ),
    },

    // Render
    {
        path: UIConstants.ROUTER_PREFIX + 'render',
        loadChildren: () =>
            import('./pages/render-main-page/render-main-page-routing.module').then(
                (m) => m.RenderMainPageRoutingModule,
            ),
    },

    // Render short url
    {
        path: 'v',
        loadChildren: () =>
            import('./pages/render-main-page/render-main-page-routing.module').then(
                (m) => m.RenderMainPageRoutingModule,
            ),
    },

    // Apply to LMS
    {
        path: UIConstants.ROUTER_PREFIX + 'apply-to-lms',
        loadChildren: () =>
            import('./pages/apply-to-lms-page/apply-to-lms-page.module').then(
                (m) => m.ApplyToLmsPageModule,
            ),
    },

    // Search
    {
        path: UIConstants.ROUTER_PREFIX + 'search',
        loadChildren: () =>
            import('./pages/search-page/search-page.module').then((m) => m.SearchPageModule),
    },

    // Workspace
    {
        path: UIConstants.ROUTER_PREFIX + 'workspace',
        loadChildren: () =>
            import('./pages/workspace-page/workspace-page.module').then(
                (m) => m.WorkspacePageModule,
            ),
    },

    // Collections
    {
        path: UIConstants.ROUTER_PREFIX + 'collections',
        loadChildren: () =>
            import('./pages/collections-page/collections-page.module').then(
                (m) => m.CollectionsPageModule,
            ),
    },

    // Topic pages are a view of the collections page; links to their former route keep working
    {
        path: UIConstants.ROUTER_PREFIX + 'topic-pages',
        redirectTo: ({ queryParams }) => {
            const { collectionId, ...topicParams } = queryParams;
            return inject(Router).createUrlTree([UIConstants.ROUTER_PREFIX + 'collections'], {
                queryParams: { ...topicParams, ...getTopicPageQueryParams(collectionId) },
            });
        },
    },

    // Login
    {
        path: UIConstants.ROUTER_PREFIX + 'login',
        loadChildren: () =>
            import('./pages/login-page/login-page.module').then((m) => m.LoginPageModule),
    },
    // pdf test
    {
        path: UIConstants.ROUTER_PREFIX + 'pdf',
        loadChildren: () => import('./pages/pdf-page/pdf-page.module').then((m) => m.PdfPageModule),
    },
    // landing page test
    {
        path: UIConstants.ROUTER_PREFIX + 'landing',
        loadChildren: () =>
            import('./pages/landing-page/landing-page.module').then((m) => m.LandingPageModule),
    },
    // editorial page
    {
        path: UIConstants.ROUTER_PREFIX + 'editorial',
        loadChildren: () =>
            import('./pages/editorial-page/editorial-page.module').then(
                (m) => m.EditorialPageModule,
            ),
    },

    // Pdf metadata download
    {
        path: UIConstants.ROUTER_PREFIX + 'pdf-metadata',
        loadChildren: () =>
            import('./pages/pdf-metadata-page/pdf-metadata-page.module').then(
                (m) => m.PdfMetadataPageModule,
            ),
    },

    // Register
    {
        path: UIConstants.ROUTER_PREFIX + 'register',
        loadChildren: () =>
            import('./pages/register-page/register-page.module').then((m) => m.RegisterPageModule),
    },

    // Upload
    {
        path: UIConstants.ROUTER_PREFIX + 'upload',
        loadChildren: () =>
            import('./pages/upload-page/upload-page.module').then((m) => m.UploadPageModule),
    },

    // Admin
    {
        path: UIConstants.ROUTER_PREFIX + 'admin',
        loadChildren: () =>
            import('./pages/admin-page/admin-page.module').then((m) => m.AdminPageModule),
    },

    // User management
    {
        path: UIConstants.ROUTER_PREFIX + 'permissions',
        loadChildren: () =>
            import('./pages/user-management-page/user-management-page.module').then(
                (m) => m.UserManagementPageModule,
            ),
    },

    // OER
    {
        path: UIConstants.ROUTER_PREFIX + 'oer',
        loadChildren: () => import('./pages/oer-page/oer-page.module').then((m) => m.OerPageModule),
    },

    // Stream
    {
        path: UIConstants.ROUTER_PREFIX + 'stream',
        loadChildren: () =>
            import('./pages/stream-page/stream-page.module').then((m) => m.StreamPageModule),
    },

    // Profile
    {
        path: UIConstants.ROUTER_PREFIX + 'profiles',
        loadChildren: () =>
            import('./pages/profile-page/profile-page.module').then((m) => m.ProfilePageModule),
    },

    // Link share
    {
        path: UIConstants.ROUTER_PREFIX + 'sharing',
        loadChildren: () =>
            import('./pages/sharing-page/sharing-page.module').then((m) => m.SharingPageModule),
    },

    // Embed
    {
        path: UIConstants.ROUTER_PREFIX + 'embed',
        loadChildren: () =>
            import('./pages/embed-page/embed-page.module').then((m) => m.EmbedPageModule),
    },

    // LTI
    {
        path: UIConstants.ROUTER_PREFIX + 'lti',
        loadChildren: () => import('./pages/lti-page/lti-page.module').then((m) => m.LtiPageModule),
    },

    {
        path: UIConstants.ROUTER_PREFIX + 'oauth2consent',
        loadChildren: () =>
            import('./pages/oauth2consent-page/oauth2consent-page.module').then(
                (m) => m.Oauth2consentPageModule,
            ),
    },

    // invitation link of a scope (mail of "edit scope" > members)
    {
        path: UIConstants.ROUTER_PREFIX + 'join',
        loadComponent: () =>
            import('./pages/join-page/join-page.component').then((m) => m.JoinPageComponent),
    },

    // simple loading spinner (i.e. for connector redirects)
    {
        path: UIConstants.ROUTER_PREFIX + 'loading',
        loadComponent: () =>
            import('./pages/loading-page/loading-page.component').then(
                (m) => m.LoadingPageComponent,
            ),
    },
    // backend unreachable - must work without the backend, see AppComponent
    {
        path: SERVICE_UNAVAILABLE_ROUTE,
        loadComponent: () =>
            import('./pages/service-unavailable-page/service-unavailable-page.component').then(
                (m) => m.ServiceUnavailablePageComponent,
            ),
    },
    // Error page / 404
    {
        path: '',
        loadChildren: () =>
            import('./pages/error-page/error-page.module').then((m) => m.ErrorPageModule),
    },
];

@NgModule({
    imports: [
        RouterModule.forRoot(
            [
                // Add a `canDeactivate` guard to all routes, that closes any open dialogs before
                // allowing navigation.
                {
                    path: '',
                    canDeactivate: [DialogsNavigationGuard],
                    children: routes,
                    runGuardsAndResolvers: 'paramsOrQueryParamsChange',
                },
            ],
            {
                // scrollPositionRestoration: 'enabled' emulated via
                // ScrollPositionRestorationService. This prevents the browser history from getting
                // messed up when navigation attempts are cancelled by guards.
                canceledNavigationResolution: 'computed',
            },
        ),
    ],
    exports: [RouterModule],
})
export class AppRoutingModule {}
