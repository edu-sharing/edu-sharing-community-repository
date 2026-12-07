/**
 * Request and response shapes of the B-API service `compendious-text-generator`, reached through
 * the repository's B-API proxy. The service is not part of the generated b-api client, so the
 * shapes used here are declared locally (see `/rest/bapi/v3/api-docs/compendious-text-generator`).
 */

export type CompendiumLanguage = 'de' | 'en';

/** request of `POST api/v1/pipeline-compendium-only` */
export interface PipelineCompendiumOnlyRequest {
    /** the text the compendium is based on */
    text: string;
    config?: {
        linker?: {
            MODE?: 'extract' | 'generate';
            MAX_ENTITIES?: number;
            ALLOWED_ENTITY_TYPES?: string | string[];
            EDUCATIONAL_MODE?: boolean;
            LANGUAGE?: CompendiumLanguage;
        };
        compendium?: {
            /** target length in characters (1000 - 20000) */
            length?: number;
            enable_citations?: boolean;
            educational_mode?: boolean;
            language?: CompendiumLanguage;
        };
    };
}

/** response of `POST api/v1/pipeline-compendium-only` */
export interface PipelineCompendiumOnlyResponse {
    original_text: string;
    linker_output: unknown;
    compendium_output: { markdown?: string; [key: string]: unknown };
    pipeline_statistics: unknown;
}

/** request of `POST api/v1/qa` */
export interface QaRequest {
    /** the text the pairs are derived from, compendium markdown is supported */
    text: string;
    /** number of pairs in total (1 - 200) */
    num_pairs?: number;
    /** maximum length of an answer in characters (50 - 1000) */
    max_answer_length?: number;
    /** human-readable name of the property the level values belong to */
    level_property?: string | null;
    /** captions of the levels the pairs are distributed across */
    level_values?: string[] | null;
}

export interface QaPair {
    question: string;
    answer: string;
    level_property?: string | null;
    /** the caption of the level the pair was generated for, one of `QaRequest.level_values` */
    level_value?: string | null;
}

/** response of `POST api/v1/qa` */
export interface QaResponse {
    original_text: string;
    qa: QaPair[];
}

/**
 * A question/answer pair as the editor holds it: a stored one carries its `id` (and, once
 * reviewed, `lastReviewed`), one the user just added has neither yet.
 */
export interface EditableQaEntry {
    id?: string;
    question: string;
    answer: string;
    educationalLevel?: string;
    usedText?: string;
    lastReviewed?: string;
}

/** an educational level pairs can be generated for: its vocabulary id and its display caption */
export interface CompendiumLevel {
    id: string;
    caption: string;
}

/** a group of pairs in the list: the pairs of one level, or (`level` null) those without one */
export interface QaGroup {
    level: CompendiumLevel | null;
    entries: EditableQaEntry[];
}

/**
 * What the current user can do with the compendium on this repository. The text itself only needs
 * write access to the collection; everything else depends on optional services.
 */
export interface CompendiumCapabilities {
    /** texts and pairs can be generated: the B-API is connected and suggestions can be stored */
    ai: boolean;
    /** question/answer pairs can be listed and edited: the mongo plugin stores them */
    qa: boolean;
}
