import { HttpClient } from '@angular/common/http';
import { inject, Injectable } from '@angular/core';
import {
    AboutService,
    AuthenticationService,
    CreateQaEntryDto,
    FeaturesHelperService,
    HOME_REPOSITORY,
    MdsService,
    Node,
    NodeService,
    NodeServiceUnwrapped,
    QaEntryResponseDto,
    QuestionAnswerV1Service,
    SuggestionResponseDto,
    SuggestionsV1Service,
} from 'ngx-edu-sharing-api';
import { B_API_CONFIG, BApiConfigurationParams } from 'ngx-edu-sharing-b-api';
import { firstValueFrom } from 'rxjs';
import { RestConstants } from '../../core-module/rest/rest-constants';
import {
    CompendiumCapabilities,
    CompendiumLanguage,
    CompendiumLevel,
    EditableQaEntry,
    PipelineCompendiumOnlyRequest,
    PipelineCompendiumOnlyResponse,
    QaGroup,
    QaPair,
    QaRequest,
    QaResponse,
} from './collection-compendium.types';

/** path of the generator below the B-API root, as the repository's B-API proxy forwards it */
const GENERATOR_PATH = '/api/v1/proxy/compendious-text-generator/api/v1';
/** target length of a generated compendium in characters */
const COMPENDIUM_LENGTH = 6000;
/**
 * maximum length of a generated answer in characters; the generator's own default, which leaves
 * room for complete sentences
 */
const MAX_ANSWER_LENGTH = 400;
/** B-API root when the application configures none */
const DEFAULT_B_API_ROOT = '/edu-sharing/rest/bapi';
/** what a suggestion created by this feature names as its origin */
const SUGGESTION_DESCRIPTION = 'collection-compendium';
/** id under which the repository reports the mongo plugin, which stores suggestions and pairs */
const MONGO_PLUGIN_ID = 'mongo-plugin';

/**
 * The text the generator bases the compendium on: the title of the collection followed by its
 * subjects, e.g. "Fractions (Mathematics)".
 */
export function buildCompendiumSourceText(collection: Node): string {
    const title = collection.title || collection.name;
    const subjects = (
        collection.properties?.[
            RestConstants.CCM_PROP_TAXONID + RestConstants.DISPLAYNAME_SUFFIX
        ] ?? []
    ).filter((subject) => !!subject);
    return subjects.length ? `${title} (${subjects.join(', ')})` : title;
}

/** The language the generator writes in, following the language of the user interface. */
export function getCompendiumLanguage(uiLanguage: string | undefined): CompendiumLanguage {
    return uiLanguage?.toLowerCase().startsWith('de') ? 'de' : 'en';
}

/**
 * A level name reduced to what tells levels apart: the generator may echo a caption with other
 * whitespace, case or unicode composition than it was sent.
 */
function normalizeLevelName(name: string): string {
    return name.normalize('NFC').trim().replace(/\s+/g, ' ').toLocaleLowerCase();
}

/**
 * The level a generated pair names: by its exact caption, else by the caption normalized, else by
 * its vocabulary id, in case the generator answers with the id.
 */
function findLevel(
    levels: CompendiumLevel[],
    name: string | null | undefined,
): CompendiumLevel | undefined {
    if (!name) {
        return undefined;
    }
    const normalized = normalizeLevelName(name);
    return (
        levels.find((level) => level.caption === name) ??
        levels.find((level) => normalizeLevelName(level.caption) === normalized) ??
        levels.find((level) => level.id === name)
    );
}

/**
 * Turns generated pairs into entries to store. The generator answers with the caption of a level,
 * the entries keep its vocabulary id. Without levels the entries carry none; a pair whose caption
 * matches none of the given levels is dropped, since it could not be listed under any of them.
 */
export function toQaEntries(pairs: QaPair[], levels: CompendiumLevel[]): CreateQaEntryDto[] {
    return pairs.flatMap((pair) => {
        if (!levels.length) {
            return [{ question: pair.question, answer: pair.answer }];
        }
        const level = findLevel(levels, pair.level_value);
        if (!level) {
            console.warn('generated qa pair has an unknown level, it is skipped', pair, levels);
            return [];
        }
        return [{ question: pair.question, answer: pair.answer, educationalLevel: level.id }];
    });
}

/**
 * Groups pairs by their level, in the order of the given levels; levels without pairs are left
 * out. Pairs without a level or with one not among the given levels form a last group.
 */
export function groupQaEntries(entries: EditableQaEntry[], levels: CompendiumLevel[]): QaGroup[] {
    const groups: QaGroup[] = levels
        .map((level) => ({
            level,
            entries: entries.filter((entry) => entry.educationalLevel === level.id),
        }))
        .filter((group) => group.entries.length);
    const known = new Set(levels.map((level) => level.id));
    const withoutLevel = entries.filter(
        (entry) => !entry.educationalLevel || !known.has(entry.educationalLevel),
    );
    if (withoutLevel.length) {
        groups.push({ level: null, entries: withoutLevel });
    }
    return groups;
}

/**
 * Reads, generates and stores the compendial text of a collection and the question/answer pairs
 * derived from it.
 *
 * The text lives in `ccm:ai_compendium` of the aspect `ccm:ai_data`, a content property the
 * repository reads and writes through its own endpoint, so it is not part of the node's properties. A generated text is first
 * kept as a pending AI suggestion for that property and only written to the collection once a user
 * saved it.
 * Generation runs through the B-API service `compendious-text-generator`; suggestions and pairs
 * are stored by the repository's mongo plugin.
 */
@Injectable({ providedIn: 'root' })
export class CollectionCompendiumService {
    private readonly http = inject(HttpClient);
    private readonly bApiRoot =
        inject<BApiConfigurationParams>(B_API_CONFIG, { optional: true })?.rootUrl ??
        DEFAULT_B_API_ROOT;
    private readonly nodeService = inject(NodeService);
    private readonly nodeApi = inject(NodeServiceUnwrapped);
    private readonly mdsService = inject(MdsService);
    private readonly suggestionsService = inject(SuggestionsV1Service);
    private readonly qaService = inject(QuestionAnswerV1Service);
    private readonly about = inject(AboutService);
    private readonly auth = inject(AuthenticationService);
    private readonly features = inject(FeaturesHelperService);

    /**
     * Which parts of the compendium the current user can use. Generation needs the B-API and,
     * since a generated text is kept as a suggestion, the suggestion store of the mongo plugin;
     * the pairs need the mongo plugin and the permission to manage them.
     */
    async getCapabilities(): Promise<CompendiumCapabilities> {
        const [aiSupport, mongo, readSuggestions, writeSuggestions, manageQa] = await Promise.all([
            this.features.hasUserAISupport(),
            this.about.hasPlugin(MONGO_PLUGIN_ID),
            this.auth.hasToolpermission(RestConstants.TOOLPERMISSION_SUGGESTION_READ),
            this.auth.hasToolpermission(RestConstants.TOOLPERMISSION_SUGGESTION_WRITE),
            this.auth.hasToolpermission(RestConstants.TOOLPERMISSION_MANAGE_QA),
        ]);
        return {
            ai: aiSupport && !!mongo && readSuggestions && writeSuggestions,
            qa: !!mongo && manageQa,
        };
    }

    /** the collection with all its properties, which a node handed to the sidebar may lack */
    getCollection(id: string): Promise<Node> {
        return firstValueFrom(this.nodeService.getNode(id));
    }

    /** the stored text, empty if the collection has none */
    async getText(collection: Node): Promise<string> {
        const text = await firstValueFrom(
            this.nodeApi.getContentProperty({
                repository: HOME_REPOSITORY,
                node: collection.ref.id,
                property: RestConstants.CCM_PROP_AI_COMPENDIUM,
            }),
        );
        return text ?? '';
    }

    /** whether the collection speaks; a collection that never set it does not */
    isSpeaking(collection: Node): boolean {
        return collection.properties?.[RestConstants.CCM_PROP_COLLECTION_SPEAKING]?.[0] === 'true';
    }

    /**
     * Stores whether the collection speaks. The text and the pairs are kept either way. The
     * property is part of no metadata set group, so the metadata set must not filter the request.
     */
    setSpeaking(collection: Node, speaking: boolean): Promise<Node> {
        return firstValueFrom(
            this.nodeService.editNodeMetadata(
                collection.ref.id,
                { [RestConstants.CCM_PROP_COLLECTION_SPEAKING]: [String(speaking)] },
                { obeyMds: false },
            ),
        );
    }

    /** Stores the text on the collection, an empty text removes it. */
    async saveText(collection: Node, text: string): Promise<void> {
        await firstValueFrom(
            this.nodeApi.setContentProperty({
                repository: HOME_REPOSITORY,
                node: collection.ref.id,
                property: RestConstants.CCM_PROP_AI_COMPENDIUM,
                body: text,
            }),
        );
    }

    /** the most recent generated text that was neither saved nor discarded yet */
    async getPendingSuggestion(collection: Node): Promise<SuggestionResponseDto | null> {
        const response = await firstValueFrom(
            this.suggestionsService.getSuggestionsByNodeId({
                repository: HOME_REPOSITORY,
                node: collection.ref.id,
                status: ['PENDING'],
            }),
        );
        const pending = response.suggestions?.[RestConstants.CCM_PROP_AI_COMPENDIUM];
        if (!pending?.length) {
            return null;
        }
        return [...pending].sort((a, b) => b.created.localeCompare(a.created))[0];
    }

    /**
     * Generates a text for the collection and keeps it as a pending suggestion.
     *
     * @param regenerate whether the generator should bypass the result it cached for this input
     */
    async generateText(
        collection: Node,
        language: CompendiumLanguage,
        regenerate: boolean,
    ): Promise<SuggestionResponseDto> {
        const request: PipelineCompendiumOnlyRequest = {
            text: buildCompendiumSourceText(collection),
            config: {
                linker: {
                    MODE: 'generate',
                    MAX_ENTITIES: 10,
                    ALLOWED_ENTITY_TYPES: 'auto',
                    EDUCATIONAL_MODE: false,
                    LANGUAGE: language,
                },
                compendium: {
                    length: COMPENDIUM_LENGTH,
                    enable_citations: true,
                    educational_mode: true,
                    language,
                },
            },
        };
        const response = await firstValueFrom(
            this.http.post<PipelineCompendiumOnlyResponse>(
                this.getGeneratorUrl('pipeline-compendium-only'),
                request,
                { params: { 'clear-cache': regenerate, 'ignore-caching': regenerate } },
            ),
        );
        const markdown = response.compendium_output?.markdown;
        if (!markdown) {
            throw new Error('the compendium generator returned no text');
        }
        const [suggestion] = await firstValueFrom(
            this.suggestionsService.createSuggestions({
                repository: HOME_REPOSITORY,
                node: collection.ref.id,
                type: 'AI',
                version: '1.0',
                body: [
                    {
                        propertyId: RestConstants.CCM_PROP_AI_COMPENDIUM,
                        value: markdown,
                        confidence: 1,
                        description: SUGGESTION_DESCRIPTION,
                    },
                ],
            }),
        );
        return suggestion;
    }

    async setSuggestionStatus(
        collection: Node,
        suggestion: SuggestionResponseDto,
        status: 'ACCEPTED' | 'DECLINED',
    ): Promise<void> {
        await firstValueFrom(
            this.suggestionsService.updateStatus({
                repository: HOME_REPOSITORY,
                node: collection.ref.id,
                id: [suggestion.id],
                status,
            }),
        );
    }

    /**
     * The educational levels pairs can be generated for, from the vocabulary of
     * `ccm:educationalcontext` in the metadata set of the collection.
     */
    async getLevels(collection: Node): Promise<{ label: string; levels: CompendiumLevel[] }> {
        const mds = await firstValueFrom(
            this.mdsService.getMetadataSet({
                metadataSet: collection.metadataset || undefined,
            }),
        );
        const widget = mds.widgets.find((w) => w.id === RestConstants.CCM_PROP_EDUCATIONALCONTEXT);
        return {
            label: widget?.caption ?? '',
            levels: (widget?.values ?? []).map((value) => ({
                id: value.id,
                caption: value.caption ?? value.id,
            })),
        };
    }

    getQaEntries(collection: Node): Promise<QaEntryResponseDto[]> {
        return firstValueFrom(this.qaService.getQaEntries({ nodeId: collection.ref.id }));
    }

    /**
     * Generates pairs from the text and stores them, not yet reviewed.
     *
     * @param levels the levels the pairs are distributed across; without any, they carry no level
     * @param levelLabel the name of the property the levels belong to, given to the generator
     * @param pairsPerLevel how many pairs to generate per level (in total, without levels)
     */
    async generateQaEntries(
        collection: Node,
        text: string,
        levels: CompendiumLevel[],
        levelLabel: string,
        pairsPerLevel: number,
    ): Promise<void> {
        const request: QaRequest = {
            text,
            num_pairs: pairsPerLevel * Math.max(levels.length, 1),
            max_answer_length: MAX_ANSWER_LENGTH,
            level_property: levels.length ? levelLabel : null,
            level_values: levels.length ? levels.map((level) => level.caption) : null,
        };
        const response = await firstValueFrom(
            this.http.post<QaResponse>(this.getGeneratorUrl('qa'), request),
        );
        const entries = toQaEntries(response.qa ?? [], levels);
        if (entries.length) {
            await firstValueFrom(
                this.qaService.createQaEntries({ nodeId: collection.ref.id, body: entries }),
            );
        }
    }

    /** Stores new entries and changes to existing ones, and marks all of them as reviewed. */
    async saveReviewedQaEntries(collection: Node, entries: EditableQaEntry[]): Promise<void> {
        const reviewed = entries
            .filter((entry) => !!entry.id)
            .map((entry) => ({ ...entry, id: entry.id as string }));
        const created = entries.filter((entry) => !entry.id);
        if (created.length) {
            // new entries are created unreviewed, so they join the review below
            const stored = await firstValueFrom(
                this.qaService.createQaEntries({
                    nodeId: collection.ref.id,
                    body: created.map((entry) => ({
                        question: entry.question,
                        answer: entry.answer,
                        educationalLevel: entry.educationalLevel,
                    })),
                }),
            );
            reviewed.push(
                ...stored.map((entry) => ({
                    id: entry.id as string,
                    question: entry.question ?? '',
                    answer: entry.answer ?? '',
                    educationalLevel: entry.educationalLevel,
                    usedText: entry.usedText,
                })),
            );
        }
        if (reviewed.length) {
            await firstValueFrom(
                this.qaService.updateQaEntries({
                    nodeId: collection.ref.id,
                    body: reviewed.map((entry) => ({
                        id: entry.id,
                        question: entry.question,
                        answer: entry.answer,
                        educationalLevel: entry.educationalLevel,
                        usedText: entry.usedText,
                        reviewed: true,
                    })),
                }),
            );
        }
    }

    async deleteQaEntries(ids: string[]): Promise<void> {
        await firstValueFrom(this.qaService.deleteQaNodes({ id: ids }));
    }

    async deleteAllQaEntries(collection: Node): Promise<void> {
        await firstValueFrom(this.qaService.deleteAllQaNodes({ nodeId: collection.ref.id }));
    }

    private getGeneratorUrl(endpoint: 'pipeline-compendium-only' | 'qa'): string {
        return `${this.bApiRoot}${GENERATOR_PATH}/${endpoint}`;
    }
}
