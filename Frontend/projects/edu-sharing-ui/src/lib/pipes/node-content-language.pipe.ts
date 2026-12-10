import { Pipe, PipeTransform } from '@angular/core';
import { Node } from 'ngx-edu-sharing-api';

/** LOM property holding the language(s) of a node's content */
export const CONTENT_LANGUAGE_PROPERTY = 'cclom:general_language';

/** non-standard abbreviations used by some import sources */
const LANGUAGE_ALIASES: Record<string, string> = {
    d: 'de',
    engl: 'en',
    frz: 'fr',
};
/** suffix marking a subtitled variant, e.g. `de(u)` (the language itself stays the same) */
const SUBTITLE_SUFFIX = /\s*\(u\)$/;
/** two-letter language code with an optional two-letter region (after normalization) */
const VALID_LANGUAGE_TAG = /^[a-z]{2}(-[a-z]{2})?$/;

/**
 * Derives a BCP 47 language tag for a node's content from its LOM language values
 * (`cclom:general_language`), to be used as `lang` attribute on title or description.
 *
 * Invalid entries (e.g. `unknown`, `audiodesc`) are dropped first. Returns the tag only when
 * exactly one distinct language remains, otherwise `null` (no or ambiguous language).
 */
export function getContentLanguage(values: string[] | null | undefined): string | null {
    if (!Array.isArray(values)) {
        return null;
    }
    const languages = new Set<string>();
    for (const value of values) {
        if (typeof value !== 'string') {
            continue;
        }
        let tag = value.trim().toLowerCase().replace(SUBTITLE_SUFFIX, '').replace(/_/g, '-');
        tag = LANGUAGE_ALIASES[tag] ?? tag;
        if (!VALID_LANGUAGE_TAG.test(tag)) {
            continue;
        }
        const [language, region] = tag.split('-');
        languages.add(region ? `${language}-${region.toUpperCase()}` : language);
    }
    return languages.size === 1 ? [...languages][0] : null;
}

/**
 * Content language of a node as BCP 47 tag, or `null` if none or more than one is set.
 *
 * Usage: `<h1 [attr.lang]="node | nodeContentLanguage">`
 */
@Pipe({
    name: 'nodeContentLanguage',
    standalone: false,
})
export class NodeContentLanguagePipe implements PipeTransform {
    transform(node: Node | null | undefined): string | null {
        return getContentLanguage(node?.properties?.[CONTENT_LANGUAGE_PROPERTY]);
    }
}
