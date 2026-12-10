import {
    Component,
    ElementRef,
    EventEmitter,
    Injector,
    Input,
    OnChanges,
    OnDestroy,
    OnInit,
    Output,
    SimpleChanges,
    afterNextRender,
    inject,
} from '@angular/core';
import { RenderingModule } from '../../rendering.module';
import { RenderModule } from '../RenderModule';
import { Node } from 'ngx-edu-sharing-api';
import { MatIconModule } from '@angular/material/icon';
import { MatButtonModule } from '@angular/material/button';
import { MatProgressSpinnerModule } from '@angular/material/progress-spinner';
import { DomSanitizer, SafeResourceUrl } from '@angular/platform-browser';
import { RenderData } from '../../dto/RenderData';
import { UrlEmbeddings } from '../../dto/FrontendModuleConfig';
import { AccessibilityService, EduSharingUiModule, InfoMessageComponent } from 'ngx-edu-sharing-ui';
import { TrackingService } from '../../../tracking.service';
import { GdprService } from '../../../gdpr.service';
import { GdprConfig } from '../../dto/GdprConfig';
import { TranslateService } from '@ngx-translate/core';
import { firstValueFrom, Subscription } from 'rxjs';
import { GlobalStateService } from 'ngx-rendering-service-api';

@Component({
    selector: 'rs-module-url',
    imports: [
        RenderingModule,
        MatButtonModule,
        MatIconModule,
        MatProgressSpinnerModule,
        EduSharingUiModule,
        InfoMessageComponent,
    ],
    templateUrl: './url.component.html',
    styleUrl: './url.component.scss',
})
export class UrlComponent implements RenderModule, OnInit, OnChanges, OnDestroy {
    private sanitizer = inject(DomSanitizer);
    private trackingService = inject(TrackingService);
    private gdprService = inject(GdprService);
    private translate = inject(TranslateService);
    private accessibilityService = inject(AccessibilityService);
    private globalStateService = inject(GlobalStateService);
    private elementRef = inject<ElementRef<HTMLElement>>(ElementRef);
    private injector = inject(Injector);

    @Input() data: RenderData | undefined;
    @Input() node: Node | undefined;
    @Input() isWebComponent: boolean = false;
    // Emitted when the user asks for a fresh link (e.g. an expired Sodix playout URL).
    @Output() reload = new EventEmitter<void>();
    // True while a refresh is in flight; disables the reload control to prevent repeat triggers.
    @Input() reloading = false;
    gdpr: GdprConfig | null = null;
    embedding?: UrlEmbeddings;
    externalId?: string;
    sanitizedUrl: SafeResourceUrl | null = null;
    url: string = '';
    previewUrl: string = '';
    gdprInfoText: string = '';
    isContrastMode: boolean = false;
    private hasBeenClicked: boolean = false;
    private contrastModeSubscription?: Subscription;
    // True while a fresh link is being fetched for the Sodix "to original page" button: shows a
    // spinner, disables the button, and marks that the fetched link should be opened once it lands.
    loading = false;
    // True when a directly embedded external image/audio/video failed to load (e.g. the provider
    // removed the file and answers with 404). The template then falls back to the link view with
    // a notice instead of leaving a broken or collapsed media element.
    mediaUnavailable = false;
    // True for a free Sodix medium whose mimetype is not played out: it links straight to the node's
    // own page (ccm:wwwurl), as the legacy rendering service did - no fetch and no Sodix player, which
    // can only show "Failed to resolve webviewer type" for such a medium (e.g. a web page, text/html).
    sodixNodeLink = false;
    static readonly LTI_QUERY = '&editMode=false&launchPresentation=iframe';

    async ngOnInit() {
        this.setupContent();
        this.contrastModeSubscription = this.accessibilityService
            .observe('contrastMode')
            .subscribe((value) => {
                this.isContrastMode = value;
            });
        if (this.node) {
            this.gdpr = await this.gdprService.getGdprConfig(this.node);
            await this.getGdprText();
        }
    }

    ngOnChanges(changes: SimpleChanges): void {
        // A fresh link (e.g. after fetchLinks()) arrives as a new `data` input; recompute the
        // embedding/url so the iframe/link updates. The first change is handled by ngOnInit.
        if (changes['data'] && !changes['data'].firstChange) {
            this.setupContent();
            // A fetch triggered by the "to original page" button just resolved: stop the spinner and
            // open the freshly-fetched link in a new tab.
            if (this.loading) {
                this.loading = false;
                if (this.url) {
                    window.open(this.url, '_blank');
                    this.onLinkClick();
                }
            }
        }
    }

    ngOnDestroy(): void {
        this.contrastModeSubscription?.unsubscribe();
    }

    /** Ask the host RenderComponent to fetch fresh links for the current job. */
    onReload(): void {
        this.reload.emit();
    }

    /**
     * "To original page": fetch a FRESH link on every click (the backend re-fetches from Sodix),
     * show a spinner while it loads, and open the result in a new tab once it arrives (see
     * ngOnChanges). Guarded so a click is ignored while a fetch is already running.
     */
    onFetchAndOpen(): void {
        if (this.loading) {
            return;
        }
        this.loading = true;
        this.reload.emit();
    }

    /** Error handler of the directly embedded external media elements. */
    onMediaError(): void {
        this.mediaUnavailable = true;
    }

    private setupContent(): void {
        // A (re)computed link gets a fresh chance to load.
        this.mediaUnavailable = false;
        this.sodixNodeLink = false;
        if (this.data?.module === 'SODIX') {
            this.processSodix();
        } else if (this.data?.module === 'OMEGA') {
            this.processOmega();
        } else {
            this.embedding = this.data?.frontendModuleConfig?.urlModuleConfig?.embedding;
            this.url = this.node?.properties?.['ccm:wwwurl']?.[0] || '';
        }
        this.previewUrl = this.node?.preview?.url ?? '';
        this.externalId = this.data?.frontendModuleConfig?.urlModuleConfig?.externalId;
        if (this.embedding === UrlEmbeddings.VIMEO) {
            this.sanitizedUrl = this.getVimeoUri();
        } else if (this.embedding === UrlEmbeddings.PREZI) {
            this.sanitizedUrl = this.getPreziUrl();
        } else if (this.embedding === UrlEmbeddings.LEARNINGAPPS) {
            this.sanitizedUrl = this.getLearningAppsUrl();
        } else if (this.embedding === UrlEmbeddings.LTI13TOOL) {
            this.sanitizedUrl = this.getLtiUrl();
        } else if (this.embedding === UrlEmbeddings.SIMPLECONNECTOR) {
            this.sanitizedUrl = this.getConnectorRenderUrl();
        } else if (this.embedding === UrlEmbeddings.SODIX) {
            this.sanitizedUrl = this.getSodixUrl();
        } else if (this.embedding === UrlEmbeddings.YOUTUBE) {
            this.sanitizedUrl = this.getYoutubeUrl();
        } else if (this.embedding === UrlEmbeddings.SERLO) {
            this.sanitizedUrl = this.getSerloUrl();
        }
    }

    consentToGdprWarning() {
        if (this.isGdprGeneric()) {
            if (this.url) {
                window.open(this.url, '_blank');
            } else if (this.data?.module === 'SODIX') {
                // A deferred Sodix link is not known yet: fetch it and open it once it arrives,
                // instead of opening an empty window.
                this.onFetchAndOpen();
            }
        }
        this.gdpr = null;
        if (this.node?.ref.id && this.node?.ref.repo) {
            this.trackingService.trackGdprConsent(this.node.ref.id, this.node.ref.repo);
        }
        this.focusContentAfterConsent();
    }

    /** Moves focus to the content replacing the consent overlay, so it does not fall back to body. */
    private focusContentAfterConsent() {
        afterNextRender(
            () => {
                const target = this.elementRef.nativeElement.querySelector<HTMLElement>(
                    'iframe, video, a[href], button:not([disabled])',
                );
                target?.focus();
            },
            { injector: this.injector },
        );
    }

    getYoutubeUrl(): SafeResourceUrl {
        const id = (this.externalId ?? '').split('?')[0];
        const youtubeUrl = new URL(`https://www.youtube-nocookie.com/embed/${id}`);
        youtubeUrl.searchParams.set('modestbranding', '1');
        return this.sanitizer.bypassSecurityTrustResourceUrl(youtubeUrl.toString());
    }

    getVimeoUri(): SafeResourceUrl {
        const vimeoUrl = new URL(`https://player.vimeo.com/video/${this.externalId ?? ''}`);
        const externalId = this.externalId ?? '';
        const [videoId, queryString] = externalId.split('?', 2);
        vimeoUrl.pathname = `/video/${videoId}`;

        if (queryString) {
            const params = new URLSearchParams(queryString);
            const h = params.get('h');
            if (h !== null) {
                vimeoUrl.searchParams.set('h', h);
            }
        }

        return this.sanitizer.bypassSecurityTrustResourceUrl(vimeoUrl.toString());
    }

    getPreziUrl(): SafeResourceUrl {
        const preziUrl =
            this.url.slice(-1) === '/' ? this.url.substring(0, this.url.length - 1) : this.url;
        return this.sanitizer.bypassSecurityTrustResourceUrl(preziUrl);
    }

    getLearningAppsUrl(): SafeResourceUrl {
        const learningAppsUrl = this.url.replace(
            'https://learningapps.org/',
            'https://learningapps.org/view',
        );
        return this.sanitizer.bypassSecurityTrustResourceUrl(learningAppsUrl);
    }

    getLtiUrl(): SafeResourceUrl | null {
        // the backend-provided lti resource link (correct repo base + short-lived jwt for
        // single-use node ids) is delivered as the virtual node property `virtual:ltiurl`
        const url = this.node?.properties?.['virtual:ltiurl']?.[0];
        return url
            ? this.sanitizer.bypassSecurityTrustResourceUrl(url + UrlComponent.LTI_QUERY)
            : null;
    }

    getConnectorRenderUrl(): SafeResourceUrl | null {
        // the backend-provided render url for simple connector nodes is delivered as the virtual
        // node property `virtual:connectorrenderurl` and goes into the iframe as-is
        const url = this.node?.properties?.['virtual:connectorrenderurl']?.[0];
        return url ? this.sanitizer.bypassSecurityTrustResourceUrl(url) : null;
    }

    getSodixUrl(): SafeResourceUrl {
        return this.sanitizer.bypassSecurityTrustResourceUrl(this.data?.items?.[0].link || '');
    }

    getSerloUrl(): SafeResourceUrl {
        const serloUrl = `https://de.serlo.org/${
            this.externalId ?? ''
        }?contentOnly&hideBreadcrumbs`;
        return this.sanitizer.bypassSecurityTrustResourceUrl(serloUrl);
    }

    onLinkClick() {
        if (this.node?.ref.id && this.node?.ref.repo && !this.hasBeenClicked) {
            this.trackingService.trackClicked(this.node.ref.id, this.node.ref.repo);
        }
        this.hasBeenClicked = true;
    }

    isGdprGeneric(): boolean {
        return this.embedding === UrlEmbeddings.LINK;
    }

    async getGdprText() {
        if (this.gdpr !== null) {
            if (this.isGdprGeneric()) {
                this.gdprInfoText = await firstValueFrom(
                    this.translate.get('RENDERING.GDPR.EXTERNAL_SITE_INFO'),
                );
            } else {
                const name =
                    this.gdpr.name === 'EXTERNAL_SOURCES'
                        ? await firstValueFrom(this.translate.get('RENDERING.GDPR.EXTERNAL_SOURCE'))
                        : this.gdpr.name;
                const template = await firstValueFrom(
                    this.translate.get('RENDERING.GDPR.EXTERNAL_CONTENT_INFO'),
                );
                this.gdprInfoText = template.replace('{{EXTERNAL_RESOURCE}}', name);
            }
        }
    }

    private processSodix(): void {
        const jobData = this.data?.items?.[0];
        const isPaidMedia =
            (this.node?.properties?.['ccm:editorial_state']?.[0] || '').toLowerCase() ===
            'restricted_mz';
        const additionalData = jobData?.additionalData;
        const downloadUrl = additionalData?.['downloadUrl'] ?? undefined;
        this.globalStateService.setDownloadUrl(downloadUrl);
        const playoutMimetypes = additionalData?.['playoutMimetypes'] ?? '';
        // The service defers a free medium only when its mimetype is not played out (paid media are
        // always deferred); once links were fetched, the repository's pattern tells.
        const notPlayedOut =
            this.data?.deferred === true ||
            (playoutMimetypes !== '' &&
                !new RegExp(playoutMimetypes).test(this.node?.mimetype || ''));
        const nodeUrl = this.node?.properties?.['ccm:wwwurl']?.[0] ?? '';
        if (!isPaidMedia && notPlayedOut && /^https?:\/\//i.test(nodeUrl)) {
            this.url = nodeUrl;
            this.embedding = UrlEmbeddings.LINK;
            this.sodixNodeLink = true;
            return;
        }
        const checkIfIframeAllowed = (): boolean => {
            if (isPaidMedia || notPlayedOut) {
                return false;
            }
            const allowExternalFrameSrc =
                additionalData?.['allowExternalFrameSrc']?.toLowerCase() === 'true';
            if (!allowExternalFrameSrc) {
                return new RegExp('playout\\.sodix\\.de').test(jobData?.link || '');
            }
            return true;
        };
        // In both cases the playout link is also offered as "to original page" link (iframe case:
        // shown below the player, like the legacy rendering service did).
        this.url = jobData?.link || '';
        if (!checkIfIframeAllowed()) {
            this.embedding = UrlEmbeddings.LINK;
            return;
        }

        this.embedding = UrlEmbeddings.SODIX;
    }

    private processOmega(): void {
        const jobData = this.data?.items?.[0];
        const additionalData = jobData?.additionalData;
        const downloadUrl = additionalData?.['downloadUrl'] ?? undefined;
        this.globalStateService.setDownloadUrl(downloadUrl);
        this.url = jobData.link;
        // mimetype of the node can sometimes be wrong (wrong import data vs playout data)
        // if we detect that the url is a html file, we always offer link
        if (
            this.url?.toLowerCase()?.endsWith('.htm') ||
            this.url?.toLowerCase()?.endsWith('.html')
        ) {
            this.embedding = UrlEmbeddings.LINK;
        } else {
            const mimetype = this.node?.mimetype || '';
            if (mimetype.startsWith('image')) {
                this.embedding = UrlEmbeddings.IMAGE;
            } else if (mimetype.startsWith('video')) {
                this.embedding = UrlEmbeddings.VIDEO;
            } else if (mimetype.startsWith('audio')) {
                this.embedding = UrlEmbeddings.AUDIO;
            } else {
                this.embedding = UrlEmbeddings.LINK;
            }
        }
    }

    protected readonly UrlEmbeddings = UrlEmbeddings;
}
