import { ComponentFixture, TestBed } from '@angular/core/testing';
import { TranslateModule, TranslateService } from '@ngx-translate/core';
import { provideHttpClient } from '@angular/common/http';
import { provideHttpClientTesting } from '@angular/common/http/testing';
import { DomSanitizer } from '@angular/platform-browser';
import { Node } from 'ngx-edu-sharing-api';
import { UrlEmbeddings } from '../../dto/FrontendModuleConfig';
import { GdprConfig } from '../../dto/GdprConfig';
import { RenderData } from '../../dto/RenderData';

import { UrlComponent } from './url.component';

describe('UrlComponent', () => {
    let component: UrlComponent;
    let fixture: ComponentFixture<UrlComponent>;

    beforeEach(async () => {
        await TestBed.configureTestingModule({
            imports: [UrlComponent, TranslateModule.forRoot()],
            // The link and consent views use icon and config services that issue http requests.
            providers: [provideHttpClient(), provideHttpClientTesting()],
        }).compileComponents();

        fixture = TestBed.createComponent(UrlComponent);
        component = fixture.componentInstance;
        fixture.detectChanges();
    });

    it('should create', () => {
        expect(component).toBeTruthy();
    });

    it('builds the serlo embedding url from the external id', () => {
        const sanitizer = TestBed.inject(DomSanitizer);
        const spy = spyOn(sanitizer, 'bypassSecurityTrustResourceUrl').and.callThrough();
        component.externalId = '12345';

        component.getSerloUrl();

        expect(spy).toHaveBeenCalledWith('https://de.serlo.org/12345?contentOnly&hideBreadcrumbs');
    });

    it('builds the lti url from the virtual:ltiurl property with iframe launch params', () => {
        const sanitizer = TestBed.inject(DomSanitizer);
        const spy = spyOn(sanitizer, 'bypassSecurityTrustResourceUrl').and.callThrough();
        component.node = {
            ref: { id: 'abc' },
            properties: {
                'virtual:ltiurl': [
                    'https://repo/edu-sharing/rest/ltiplatform/v13/generateLoginInitiationFormResourceLink?nodeId=abc',
                ],
            },
        } as unknown as Node;

        component.getLtiUrl();

        expect(spy).toHaveBeenCalledWith(
            'https://repo/edu-sharing/rest/ltiplatform/v13/generateLoginInitiationFormResourceLink?nodeId=abc&editMode=false&launchPresentation=iframe',
        );
    });

    it('returns null for lti when virtual:ltiurl is missing', () => {
        component.node = { ref: { id: 'abc' }, properties: {} } as unknown as Node;

        expect(component.getLtiUrl()).toBeNull();
    });

    it('uses the virtual:connectorrenderurl property unchanged for simple connectors', () => {
        const sanitizer = TestBed.inject(DomSanitizer);
        const spy = spyOn(sanitizer, 'bypassSecurityTrustResourceUrl').and.callThrough();
        component.node = {
            ref: { id: 'abc' },
            properties: {
                'virtual:connectorrenderurl': ['https://connector.tld/render?nodeId=abc'],
            },
        } as unknown as Node;

        component.getConnectorRenderUrl();

        expect(spy).toHaveBeenCalledWith('https://connector.tld/render?nodeId=abc');
    });

    it('returns null for a simple connector when virtual:connectorrenderurl is missing', () => {
        component.node = { ref: { id: 'abc' }, properties: {} } as unknown as Node;

        expect(component.getConnectorRenderUrl()).toBeNull();
    });

    it('moves focus to the link button after consenting to the gdpr notice', async () => {
        spyOn(window, 'open').and.returnValue(null);
        component.embedding = UrlEmbeddings.LINK;
        component.url = 'https://example.org';
        component.gdpr = {
            name: 'EXTERNAL_SOURCES',
            ref: 'https://example.org/privacy',
        } as GdprConfig;
        fixture.detectChanges();
        const consentButton = fixture.nativeElement.querySelector(
            '.external-embed-content button',
        ) as HTMLButtonElement;
        consentButton.focus();

        consentButton.click();
        fixture.detectChanges();
        await fixture.whenStable();

        const link = fixture.nativeElement.querySelector('.link-wrapper a');
        expect(link).toBeTruthy();
        expect(document.activeElement).toBe(link);
    });

    describe('Sodix', () => {
        const pageUrl = 'https://becherklasse.staedelmuseum.de/';

        function sodixNode(mimetype: string, editorialState = 'deactivated'): Node {
            return {
                ref: { id: 'n1', repo: 'local' },
                mimetype,
                properties: {
                    'ccm:wwwurl': [pageUrl],
                    'ccm:editorial_state': [editorialState],
                },
            } as unknown as Node;
        }

        function render(data: RenderData, node: Node) {
            component.data = data;
            component.node = node;
            component['setupContent']();
            fixture.detectChanges();
        }

        // SODIX-0001056287: the Sodix player can only show "Failed to resolve webviewer type" for it.
        it('links a deferred free medium straight to its own page, as the legacy service did', () => {
            render({ module: 'SODIX', deferred: true }, sodixNode('text/html'));

            expect(component.sodixNodeLink).toBeTrue();
            expect(component.url).toBe(pageUrl);
            const link = fixture.nativeElement.querySelector(
                '.link-wrapper a',
            ) as HTMLAnchorElement;
            expect(link.getAttribute('href')).toBe(pageUrl);
        });

        it('links a fetched medium that is not played out to its own page', () => {
            render(
                {
                    module: 'SODIX',
                    items: [
                        {
                            link: 'https://playout.sodix.de/show/x',
                            progress: 100,
                            height: 0,
                            width: 0,
                            status: 'FINISHED',
                            additionalData: { playoutMimetypes: '^video/' },
                        },
                    ],
                },
                sodixNode('text/html'),
            );

            expect(component.sodixNodeLink).toBeTrue();
            expect(component.url).toBe(pageUrl);
        });

        it('keeps fetching the link of a deferred paid medium', () => {
            render({ module: 'SODIX', deferred: true }, sodixNode('video/mp4', 'restricted_mz'));

            expect(component.sodixNodeLink).toBeFalse();
            expect(component.url).toBe('');
            expect(fixture.nativeElement.querySelector('.link-wrapper button')).toBeTruthy();
        });

        it('opens the own page from the consent notice of a deferred free medium', () => {
            const open = spyOn(window, 'open').and.returnValue(null);
            render({ module: 'SODIX', deferred: true }, sodixNode('text/html'));

            component.consentToGdprWarning();

            expect(open).toHaveBeenCalledWith(pageUrl, '_blank');
        });

        it('fetches a link not known yet instead of opening an empty window on consent', () => {
            const open = spyOn(window, 'open').and.returnValue(null);
            const reload = spyOn(component.reload, 'emit');
            render({ module: 'SODIX', deferred: true }, sodixNode('video/mp4', 'restricted_mz'));

            component.consentToGdprWarning();

            expect(open).not.toHaveBeenCalled();
            expect(reload).toHaveBeenCalled();
            expect(component.loading).toBeTrue();
        });

        describe('player size', () => {
            function renderPlayer(mimetype = 'video/mp4') {
                const node = sodixNode(mimetype, 'activated');
                (node as unknown as { mediatype: string }).mediatype = mimetype.startsWith('audio/')
                    ? 'file-audio'
                    : 'file-video';
                render(
                    {
                        module: 'SODIX',
                        items: [
                            {
                                link: 'https://playout.sodix.de/show/x',
                                progress: 100,
                                height: 0,
                                width: 0,
                                status: 'FINISHED',
                                additionalData: { playoutMimetypes: '^(audio|video)/' },
                            },
                        ],
                    },
                    node,
                );
                return fixture.nativeElement.querySelector(
                    '.sodixFrame iframe',
                ) as HTMLIFrameElement;
            }

            beforeEach(() => {
                (fixture.nativeElement as HTMLElement).style.width = '400px';
                (fixture.nativeElement as HTMLElement).style.display = 'block';
            });

            // A host without component_height (Moodle course page) left the player 0px high.
            it('shows the player in 16:9 when the host sets no container height', () => {
                const iframe = renderPlayer();

                expect(component.embedding).toBe(UrlEmbeddings.SODIX);
                expect(iframe.getBoundingClientRect().width).toBe(400);
                expect(iframe.getBoundingClientRect().height).toBeCloseTo(225, 0);
            });

            it('fills the container height the host sets, below it the link', () => {
                (fixture.nativeElement as HTMLElement).style.setProperty(
                    '--containerHeight',
                    '500px',
                );
                const iframe = renderPlayer();
                const link = fixture.nativeElement.querySelector(
                    '.sodix-origin-link',
                ) as HTMLElement;
                const frame = fixture.nativeElement.querySelector('.sodixFrame') as HTMLElement;

                expect(frame.getBoundingClientRect().height).toBe(500);
                expect(iframe.getBoundingClientRect().height).toBeGreaterThan(225);
                expect(link.getBoundingClientRect().bottom).toBeLessThanOrEqual(
                    frame.getBoundingClientRect().bottom + 0.5,
                );
            });

            it('keeps the audio player at its fixed height', () => {
                const iframe = renderPlayer('audio/mpeg');

                expect(iframe.getBoundingClientRect().height).toBe(30);
            });
        });
    });

    describe('gdpr notice', () => {
        // The notice follows the language once it is loaded, instead of keeping the raw key.
        it('translates the notice once the language is loaded', () => {
            component.embedding = UrlEmbeddings.YOUTUBE;
            component.gdpr = {
                name: 'EXTERNAL_SOURCES',
                ref: 'https://example.org/privacy',
            } as GdprConfig;
            fixture.detectChanges();

            const translate = TestBed.inject(TranslateService);
            translate.setTranslation('de', {
                RENDERING: {
                    GDPR: {
                        EXTERNAL_SOURCE: 'einer externen Quelle',
                        EXTERNAL_CONTENT_INFO: 'Inhalte von {{EXTERNAL_RESOURCE}} laden.',
                    },
                },
            });
            translate.use('de');
            fixture.detectChanges();

            expect(
                fixture.nativeElement.querySelector('.external-embed-content').textContent,
            ).toContain('Inhalte von einer externen Quelle laden.');
        });

        it('names a configured external resource as it is', () => {
            component.embedding = UrlEmbeddings.YOUTUBE;
            component.gdpr = { name: 'YouTube', ref: 'https://example.org/privacy' } as GdprConfig;
            fixture.detectChanges();

            const translate = TestBed.inject(TranslateService);
            translate.setTranslation('de', {
                RENDERING: {
                    GDPR: { EXTERNAL_CONTENT_INFO: 'Inhalte von {{EXTERNAL_RESOURCE}} laden.' },
                },
            });
            translate.use('de');
            fixture.detectChanges();

            expect(
                fixture.nativeElement.querySelector('.external-embed-content').textContent,
            ).toContain('Inhalte von YouTube laden.');
        });
    });
});
