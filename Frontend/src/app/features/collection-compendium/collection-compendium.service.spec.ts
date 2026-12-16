import { provideHttpClient } from '@angular/common/http';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import { TestBed } from '@angular/core/testing';
import {
    AboutService,
    AuthenticationService,
    FeaturesHelperService,
    MdsService,
    Node,
    NodeService,
    NodeServiceUnwrapped,
    QuestionAnswerV1Service,
    SuggestionsV1Service,
} from 'ngx-edu-sharing-api';
import { B_API_CONFIG } from 'ngx-edu-sharing-b-api';
import { of } from 'rxjs';
import { RestConstants } from '../../core-module/rest/rest-constants';
import {
    buildCompendiumSourceText,
    CollectionCompendiumService,
    getCompendiumLanguage,
    groupQaEntries,
    toQaEntries,
} from './collection-compendium.service';
import { CompendiumCapabilities, EditableQaEntry } from './collection-compendium.types';

function collection(title: string, subjects?: string[]): Node {
    return {
        title,
        name: 'name-' + title,
        properties: subjects ? { 'ccm:taxonid_DISPLAYNAME': subjects } : {},
    } as unknown as Node;
}

describe('buildCompendiumSourceText', () => {
    it('appends the subjects to the title', () => {
        expect(buildCompendiumSourceText(collection('Fractions', ['Mathematics', 'Physics']))).toBe(
            'Fractions (Mathematics, Physics)',
        );
    });

    it('uses the title alone without subjects', () => {
        expect(buildCompendiumSourceText(collection('Fractions'))).toBe('Fractions');
        expect(buildCompendiumSourceText(collection('Fractions', ['']))).toBe('Fractions');
    });

    it('falls back to the name without a title', () => {
        expect(buildCompendiumSourceText(collection(''))).toBe('name-');
    });
});

describe('getCompendiumLanguage', () => {
    it('writes German for every German variant of the interface', () => {
        expect(getCompendiumLanguage('de')).toBe('de');
        expect(getCompendiumLanguage('de-informal')).toBe('de');
        expect(getCompendiumLanguage('DE_de')).toBe('de');
    });

    it('writes English otherwise', () => {
        expect(getCompendiumLanguage('en')).toBe('en');
        expect(getCompendiumLanguage('fr')).toBe('en');
        expect(getCompendiumLanguage(undefined)).toBe('en');
    });
});

describe('toQaEntries', () => {
    const levels = [
        {
            id: 'http://w3id.org/openeduhub/vocabs/educationalContext/grundschule',
            caption: 'Primary',
        },
        {
            id: 'http://w3id.org/openeduhub/vocabs/educationalContext/sekundarstufe_1',
            caption: 'Lower secondary',
        },
    ];

    it('maps the caption of a level back to its id', () => {
        expect(
            toQaEntries(
                [
                    { question: 'Q1', answer: 'A1', level_value: 'Primary' },
                    { question: 'Q2', answer: 'A2', level_value: 'Lower secondary' },
                ],
                levels,
            ),
        ).toEqual([
            { question: 'Q1', answer: 'A1', educationalLevel: levels[0].id },
            { question: 'Q2', answer: 'A2', educationalLevel: levels[1].id },
        ]);
    });

    it('matches a caption that differs in whitespace or case', () => {
        expect(
            toQaEntries(
                [{ question: 'Q', answer: 'A', level_value: '  lower   SECONDARY ' }],
                levels,
            ),
        ).toEqual([{ question: 'Q', answer: 'A', educationalLevel: levels[1].id }]);
    });

    it('matches a level given by its id', () => {
        expect(
            toQaEntries([{ question: 'Q', answer: 'A', level_value: levels[0].id }], levels),
        ).toEqual([{ question: 'Q', answer: 'A', educationalLevel: levels[0].id }]);
    });

    it('drops a pair whose level is unknown', () => {
        spyOn(console, 'warn');
        expect(
            toQaEntries([{ question: 'Q', answer: 'A', level_value: 'University' }], levels),
        ).toEqual([]);
    });

    it('keeps every pair without a level when none were requested', () => {
        expect(toQaEntries([{ question: 'Q', answer: 'A', level_value: 'Primary' }], [])).toEqual([
            { question: 'Q', answer: 'A' },
        ]);
    });
});

describe('groupQaEntries', () => {
    const levels = [
        { id: 'primary', caption: 'Primary' },
        { id: 'lower', caption: 'Lower secondary' },
        { id: 'upper', caption: 'Upper secondary' },
    ];
    const entry = (question: string, educationalLevel?: string): EditableQaEntry => ({
        question,
        answer: 'A',
        educationalLevel,
    });

    it('groups the pairs in the order of the levels, whatever order they come in', () => {
        const entries = [entry('Q1', 'upper'), entry('Q2', 'primary'), entry('Q3', 'upper')];
        expect(groupQaEntries(entries, levels)).toEqual([
            { level: levels[0], entries: [entries[1]] },
            { level: levels[2], entries: [entries[0], entries[2]] },
        ]);
    });

    it('puts pairs without a level or with an unknown one into a last group', () => {
        const entries = [entry('Q1'), entry('Q2', 'university'), entry('Q3', 'lower')];
        expect(groupQaEntries(entries, levels)).toEqual([
            { level: levels[1], entries: [entries[2]] },
            { level: null, entries: [entries[0], entries[1]] },
        ]);
    });

    it('returns no groups without pairs', () => {
        expect(groupQaEntries([], levels)).toEqual([]);
    });

    it('lists every pair in the last group without levels', () => {
        const entries = [entry('Q1', 'primary'), entry('Q2')];
        expect(groupQaEntries(entries, [])).toEqual([{ level: null, entries }]);
    });
});

describe('CollectionCompendiumService', () => {
    const B_API_ROOT = '/bapi';
    const GENERATOR = `${B_API_ROOT}/api/v1/proxy/compendious-text-generator/api/v1`;
    const collection = {
        ref: { id: 'collection-id' },
        title: 'Fractions',
        name: 'fractions',
        properties: {},
    } as unknown as Node;

    let service: CollectionCompendiumService;
    let http: HttpTestingController;
    let features: jasmine.SpyObj<FeaturesHelperService>;
    let about: jasmine.SpyObj<AboutService>;
    let auth: jasmine.SpyObj<AuthenticationService>;
    let suggestions: jasmine.SpyObj<SuggestionsV1Service>;
    let qa: jasmine.SpyObj<QuestionAnswerV1Service>;

    beforeEach(() => {
        features = jasmine.createSpyObj('FeaturesHelperService', ['hasUserAISupport']);
        about = jasmine.createSpyObj('AboutService', ['hasPlugin']);
        auth = jasmine.createSpyObj('AuthenticationService', ['hasToolpermission']);
        suggestions = jasmine.createSpyObj('SuggestionsV1Service', ['createSuggestions']);
        qa = jasmine.createSpyObj('QuestionAnswerV1Service', ['createQaEntries']);
        TestBed.configureTestingModule({
            providers: [
                provideHttpClient(),
                provideHttpClientTesting(),
                { provide: B_API_CONFIG, useValue: { rootUrl: B_API_ROOT } },
                { provide: FeaturesHelperService, useValue: features },
                { provide: AboutService, useValue: about },
                { provide: AuthenticationService, useValue: auth },
                { provide: SuggestionsV1Service, useValue: suggestions },
                { provide: QuestionAnswerV1Service, useValue: qa },
                { provide: NodeService, useValue: {} },
                { provide: NodeServiceUnwrapped, useValue: {} },
                { provide: MdsService, useValue: {} },
            ],
        });
        service = TestBed.inject(CollectionCompendiumService);
        http = TestBed.inject(HttpTestingController);
    });

    afterEach(() => http.verify());

    describe('getCapabilities', () => {
        type Setup = {
            bApi: boolean;
            mongo: boolean;
            readSuggestions: boolean;
            writeSuggestions: boolean;
            manageQa: boolean;
        };
        const ALL: Setup = {
            bApi: true,
            mongo: true,
            readSuggestions: true,
            writeSuggestions: true,
            manageQa: true,
        };

        function capabilitiesFor(setup: Setup): Promise<CompendiumCapabilities> {
            features.hasUserAISupport.and.resolveTo(setup.bApi);
            about.hasPlugin.and.callFake(
                async (id: string) => setup.mongo && id === 'mongo-plugin',
            );
            const permissions: Record<string, boolean> = {
                [RestConstants.TOOLPERMISSION_SUGGESTION_READ]: setup.readSuggestions,
                [RestConstants.TOOLPERMISSION_SUGGESTION_WRITE]: setup.writeSuggestions,
                [RestConstants.TOOLPERMISSION_MANAGE_QA]: setup.manageQa,
            };
            auth.hasToolpermission.and.callFake(async (p: string) => !!permissions[p]);
            return service.getCapabilities();
        }

        it('offers everything with the B-API, the mongo plugin and all permissions', async () => {
            expect(await capabilitiesFor(ALL)).toEqual({ ai: true, qa: true });
        });

        it('offers the pairs but no generation without the B-API', async () => {
            expect(await capabilitiesFor({ ...ALL, bApi: false })).toEqual({
                ai: false,
                qa: true,
            });
        });

        it('offers neither without the mongo plugin, which stores suggestions and pairs', async () => {
            expect(await capabilitiesFor({ ...ALL, mongo: false })).toEqual({
                ai: false,
                qa: false,
            });
        });

        it('offers no generation without both suggestion permissions', async () => {
            expect(await capabilitiesFor({ ...ALL, readSuggestions: false })).toEqual({
                ai: false,
                qa: true,
            });
            expect(await capabilitiesFor({ ...ALL, writeSuggestions: false })).toEqual({
                ai: false,
                qa: true,
            });
        });

        it('offers no pairs without the permission to manage them', async () => {
            expect(await capabilitiesFor({ ...ALL, manageQa: false })).toEqual({
                ai: true,
                qa: false,
            });
        });
    });

    describe('getText', () => {
        let getContentProperty: jasmine.Spy;

        beforeEach(() => {
            getContentProperty = jasmine.createSpy('getContentProperty');
            (TestBed.inject(NodeServiceUnwrapped) as any).getContentProperty = getContentProperty;
        });

        it('reads the text of the collection', async () => {
            getContentProperty.and.returnValue(of('# Vulkane'));
            expect(await service.getText(collection)).toBe('# Vulkane');
            expect(getContentProperty).toHaveBeenCalledWith({
                repository: '-home-',
                node: 'collection-id',
                property: 'ccm:ai_compendium',
            });
        });

        it('reads an empty text when the collection has none', async () => {
            getContentProperty.and.returnValue(of(null));
            expect(await service.getText(collection)).toBe('');
        });
    });

    describe('saveText', () => {
        let setContentProperty: jasmine.Spy;

        beforeEach(() => {
            setContentProperty = jasmine
                .createSpy('setContentProperty')
                .and.returnValue(of(undefined));
            (TestBed.inject(NodeServiceUnwrapped) as any).setContentProperty = setContentProperty;
        });

        it('stores the text on the collection', async () => {
            await service.saveText(collection, '# Vulkane');
            expect(setContentProperty).toHaveBeenCalledWith({
                repository: '-home-',
                node: 'collection-id',
                property: 'ccm:ai_compendium',
                body: '# Vulkane',
            });
        });

        it('sends an empty text, which removes the stored one', async () => {
            await service.saveText(collection, '');
            expect(setContentProperty.calls.mostRecent().args[0].body).toBe('');
        });
    });

    describe('generateText', () => {
        const suggestion = { id: 'suggestion-id', value: '# Fractions' };

        beforeEach(() => {
            suggestions.createSuggestions.and.returnValue(of([suggestion]) as any);
        });

        for (const regenerate of [false, true]) {
            it(`asks the generator ${
                regenerate ? 'to bypass' : 'for'
            } its cache and keeps the text as a suggestion`, async () => {
                const result = service.generateText(collection, 'de', regenerate);
                const request = http.expectOne(
                    (r) => r.url === `${GENERATOR}/pipeline-compendium-only`,
                );
                expect(request.request.method).toBe('POST');
                expect(request.request.params.get('clear-cache')).toBe(String(regenerate));
                expect(request.request.params.get('ignore-caching')).toBe(String(regenerate));
                expect(request.request.body.text).toBe('Fractions');
                expect(request.request.body.config.compendium.language).toBe('de');
                request.flush({ compendium_output: { markdown: '# Fractions' } });

                expect(await result).toEqual(suggestion as any);
                expect(suggestions.createSuggestions).toHaveBeenCalledWith(
                    jasmine.objectContaining({
                        node: 'collection-id',
                        type: 'AI',
                        body: [
                            jasmine.objectContaining({
                                propertyId: RestConstants.CCM_PROP_AI_COMPENDIUM,
                                value: '# Fractions',
                            }),
                        ],
                    }),
                );
            });
        }

        it('fails without a generated text and stores no suggestion', async () => {
            const result = service.generateText(collection, 'en', false);
            http.expectOne(
                `${GENERATOR}/pipeline-compendium-only?clear-cache=false&ignore-caching=false`,
            ).flush({
                compendium_output: {},
            });
            await expectAsync(result).toBeRejected();
            expect(suggestions.createSuggestions).not.toHaveBeenCalled();
        });
    });

    describe('generateQaEntries', () => {
        const levels = [
            { id: 'primary', caption: 'Primary' },
            { id: 'lower', caption: 'Lower secondary' },
        ];

        beforeEach(() => {
            qa.createQaEntries.and.returnValue(of([]) as any);
        });

        it('asks for the pairs of every level with answers of up to 400 characters', async () => {
            const result = service.generateQaEntries(collection, 'Text', levels, 'Level', 5);
            const request = http.expectOne(`${GENERATOR}/qa`);
            expect(request.request.method).toBe('POST');
            expect(request.request.body).toEqual({
                text: 'Text',
                num_pairs: 10,
                max_answer_length: 400,
                level_property: 'Level',
                level_values: ['Primary', 'Lower secondary'],
            });
            request.flush({
                qa: [
                    { question: 'Q1', answer: 'A1', level_value: 'Primary' },
                    { question: 'Q2', answer: 'A2', level_value: 'lower secondary' },
                ],
            });
            await result;
            expect(qa.createQaEntries).toHaveBeenCalledWith({
                nodeId: 'collection-id',
                body: [
                    { question: 'Q1', answer: 'A1', educationalLevel: 'primary' },
                    { question: 'Q2', answer: 'A2', educationalLevel: 'lower' },
                ],
            });
        });

        it('asks for pairs without levels when none are selected', async () => {
            const result = service.generateQaEntries(collection, 'Text', [], 'Level', 5);
            const request = http.expectOne(`${GENERATOR}/qa`);
            expect(request.request.body).toEqual({
                text: 'Text',
                num_pairs: 5,
                max_answer_length: 400,
                level_property: null,
                level_values: null,
            });
            request.flush({ qa: [] });
            await result;
            expect(qa.createQaEntries).not.toHaveBeenCalled();
        });
    });
});
