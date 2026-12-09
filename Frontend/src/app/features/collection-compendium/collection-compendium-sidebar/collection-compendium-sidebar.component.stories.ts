import { applicationConfig, type Meta, type StoryObj } from '@storybook/angular';
import { Node, SuggestionResponseDto } from 'ngx-edu-sharing-api';
import { of } from 'rxjs';
import { RestConstants } from '../../../core-module/rest/rest-constants';
import { DialogsService } from '../../dialogs/dialogs.service';
import { DummyNode, mdsStorybookProviders } from '../../mds/mds-editor/storybook-utils';
import { CollectionCompendiumService } from '../collection-compendium.service';
import {
    CompendiumCapabilities,
    CompendiumLevel,
    EditableQaEntry,
} from '../collection-compendium.types';
import { CollectionCompendiumSidebarComponent } from './collection-compendium-sidebar.component';

const LEVELS: CompendiumLevel[] = [
    { id: 'grundschule', caption: 'Primarstufe' },
    { id: 'sekundarstufe_1', caption: 'Sekundarstufe I' },
    { id: 'sekundarstufe_2', caption: 'Sekundarstufe II' },
];

const TEXT = `# Vulkane

Ein **Vulkan** ist eine Stelle der Erdoberfläche, an der Magma aus dem Erdinneren austritt.

## Entstehung

Vulkane entstehen vor allem an den Grenzen der Erdplatten:

- an mittelozeanischen Rücken, wo Platten auseinanderdriften
- an Subduktionszonen, wo eine Platte unter eine andere taucht

Bekannte Beispiele sind der *Ätna* auf Sizilien und der *Vesuv* bei Neapel.`;

const GENERATED_TEXT = `# Vulkane

Vulkane sind Öffnungen in der Erdkruste, durch die Magma, Gase und Asche an die Oberfläche
gelangen. Sie prägen Landschaften und beeinflussen das Klima der Erde.`;

const QA_ENTRIES: EditableQaEntry[] = [
    {
        id: 'qa-1',
        question: 'Was tritt bei einem Vulkanausbruch aus?',
        answer: 'Magma, das an der Oberfläche Lava genannt wird, dazu Gase und Asche.',
        educationalLevel: 'grundschule',
        lastReviewed: '2026-12-01T10:00:00Z',
    },
    {
        id: 'qa-2',
        question: 'Wo entstehen die meisten Vulkane?',
        answer: 'An den Grenzen der Erdplatten, vor allem an Subduktionszonen.',
        educationalLevel: 'sekundarstufe_1',
        lastReviewed: '2026-12-01T10:00:00Z',
    },
    {
        id: 'qa-3',
        question: 'Was passiert an einer Subduktionszone?',
        answer: 'Eine ozeanische Platte taucht unter eine andere Platte ab und schmilzt dabei teilweise auf.',
        educationalLevel: 'sekundarstufe_1',
    },
    {
        id: 'qa-4',
        question: 'Welche Auswirkungen kann ein großer Ausbruch auf das Klima haben?',
        answer: 'Ausgestoßene Schwefelgase bilden Aerosole, die Sonnenlicht zurückwerfen und die Erde für einige Jahre abkühlen können.',
        educationalLevel: 'sekundarstufe_2',
    },
    {
        id: 'qa-5',
        question: 'Nenne einen Vulkan in Europa.',
        answer: 'Zum Beispiel den Ätna auf Sizilien.',
    },
];

/** what the mocked repository holds and offers for the collection of a story */
interface CompendiumState {
    capabilities: CompendiumCapabilities;
    /** whether the collection speaks */
    speaking: boolean;
    text: string;
    suggestion: string | null;
    qaEntries: EditableQaEntry[];
    /** whether the collection never finishes loading */
    loading?: boolean;
}

const delay = (ms = 600) => new Promise((resolve) => setTimeout(resolve, ms));

/**
 * Stands in for the repository, the mongo plugin and the generator: it keeps the text, the
 * suggestion and the pairs in memory, so the sidebar can be used as it would be on a server.
 */
class CollectionCompendiumServiceMock implements Partial<CollectionCompendiumService> {
    private text: string;
    private speaking: boolean;
    private suggestion: SuggestionResponseDto | null;
    private qaEntries: EditableQaEntry[];
    private nextId = 1;

    constructor(private readonly state: CompendiumState) {
        this.text = state.text;
        this.speaking = state.speaking;
        this.suggestion = state.suggestion ? this.createSuggestion(state.suggestion) : null;
        this.qaEntries = state.qaEntries.map((entry) => ({ ...entry }));
    }

    async getCapabilities(): Promise<CompendiumCapabilities> {
        return this.state.capabilities;
    }

    async getCollection(id: string): Promise<Node> {
        if (this.state.loading) {
            return new Promise(() => undefined);
        }
        return this.collection(id);
    }

    getText(collection: Node): string {
        return (
            collection.properties?.[RestConstants.CCM_PROP_COLLECTION_COMPENDIUM_TEXT]?.[0] ?? ''
        );
    }

    isSpeaking(collection: Node): boolean {
        return collection.properties?.[RestConstants.CCM_PROP_COLLECTION_SPEAKING]?.[0] === 'true';
    }

    async setSpeaking(collection: Node, speaking: boolean): Promise<Node> {
        await delay(300);
        this.speaking = speaking;
        return this.collection(collection.ref.id);
    }

    async saveText(collection: Node, text: string): Promise<Node> {
        // an empty text removes the stored one, as on the server
        await delay();
        this.text = text;
        return this.collection(collection.ref.id);
    }

    async getPendingSuggestion(): Promise<SuggestionResponseDto | null> {
        return this.suggestion;
    }

    async generateText(): Promise<SuggestionResponseDto> {
        await delay(1500);
        this.suggestion = this.createSuggestion(GENERATED_TEXT);
        return this.suggestion;
    }

    async setSuggestionStatus(): Promise<void> {
        await delay(300);
        this.suggestion = null;
    }

    async getLevels(): Promise<{ label: string; levels: CompendiumLevel[] }> {
        return { label: 'Bildungsstufe', levels: LEVELS };
    }

    async getQaEntries(): Promise<any[]> {
        return this.qaEntries.map((entry) => ({ ...entry }));
    }

    async generateQaEntries(
        collection: Node,
        text: string,
        levels: CompendiumLevel[],
        levelLabel: string,
        pairsPerLevel: number,
    ): Promise<void> {
        await delay(1500);
        const targets = levels.length ? levels : [null];
        for (const level of targets) {
            for (let i = 1; i <= pairsPerLevel; i++) {
                this.qaEntries.push({
                    id: `generated-${this.nextId++}`,
                    question: `Generierte Frage ${i}${level ? ` (${level.caption})` : ''}?`,
                    answer: 'Eine generierte Antwort, die noch geprüft werden muss.',
                    educationalLevel: level?.id,
                });
            }
        }
    }

    async saveReviewedQaEntries(collection: Node, entries: EditableQaEntry[]): Promise<void> {
        await delay();
        const reviewed = new Date().toISOString();
        for (const entry of entries) {
            const stored = this.qaEntries.find((e) => e.id && e.id === entry.id);
            if (stored) {
                Object.assign(stored, entry, { lastReviewed: reviewed });
            } else {
                this.qaEntries.push({
                    ...entry,
                    id: `added-${this.nextId++}`,
                    lastReviewed: reviewed,
                });
            }
        }
    }

    async deleteQaEntries(ids: string[]): Promise<void> {
        await delay();
        this.qaEntries = this.qaEntries.filter((entry) => !ids.includes(entry.id as string));
    }

    async deleteAllQaEntries(): Promise<void> {
        await delay();
        this.qaEntries = [];
    }

    private collection(id: string): Node {
        return {
            ...DummyNode,
            ref: { ...DummyNode.ref, id },
            title: 'Vulkane',
            name: 'Vulkane',
            type: RestConstants.CCM_TYPE_MAP,
            aspects: [RestConstants.CCM_ASPECT_COLLECTION],
            properties: {
                [RestConstants.CCM_PROP_COLLECTION_COMPENDIUM_TEXT]: this.text ? [this.text] : [],
                [RestConstants.CCM_PROP_COLLECTION_SPEAKING]: [String(this.speaking)],
                [RestConstants.CCM_PROP_EDUCATIONALCONTEXT]: ['sekundarstufe_1'],
                [RestConstants.CCM_PROP_TAXONID + RestConstants.DISPLAYNAME_SUFFIX]: ['Geographie'],
            },
        } as Node;
    }

    private createSuggestion(value: string): SuggestionResponseDto {
        return {
            id: `suggestion-${this.nextId++}`,
            propertyId: RestConstants.CCM_PROP_COLLECTION_COMPENDIUM_TEXT,
            value,
            created: new Date().toISOString(),
            status: 'PENDING',
            type: 'AI',
        } as unknown as SuggestionResponseDto;
    }
}

/** confirms every dialog with its last button, so the confirmed paths can be tried out */
class DialogsServiceMock {
    async openGenericDialog(config: { buttons: { label: string }[] }) {
        return { afterClosed: () => of(config.buttons[config.buttons.length - 1].label) };
    }
}

const ALL: CompendiumCapabilities = { ai: true, qa: true };

function withState(state: CompendiumState) {
    return [
        applicationConfig({
            providers: [
                {
                    provide: CollectionCompendiumService,
                    useFactory: () => new CollectionCompendiumServiceMock(state),
                },
                { provide: DialogsService, useClass: DialogsServiceMock },
            ],
        }),
    ];
}

const meta: Meta<CollectionCompendiumSidebarComponent> = {
    title: 'Collections/Compendium Sidebar',
    component: CollectionCompendiumSidebarComponent,
    decorators: [applicationConfig({ providers: mdsStorybookProviders })],
    render: (args) => ({
        props: args,
        // the sidebar is shown in a narrow column of the editorial sidebar
        template: `<div style="width: 420px; height: 800px; display: flex; flex-direction: column">
            <es-collection-compendium-sidebar [collection]="collection"></es-collection-compendium-sidebar>
        </div>`,
    }),
    args: {
        collection: DummyNode as any,
    },
    tags: ['autodocs'],
};

export default meta;
type Story = StoryObj<CollectionCompendiumSidebarComponent>;

/** The collection speaks with a stored text; the pairs span the levels, some unreviewed. */
export const Complete: Story = {
    decorators: withState({
        capabilities: ALL,
        speaking: true,
        text: TEXT,
        suggestion: null,
        qaEntries: QA_ENTRIES,
    }),
};

/**
 * The collection does not speak yet: switching on generates a first text, which still has to be
 * accepted, or lets the text be written by hand.
 */
export const NotSpeaking: Story = {
    decorators: withState({
        capabilities: ALL,
        speaking: false,
        text: '',
        suggestion: null,
        qaEntries: [],
    }),
};

/** The collection was switched off: its text and pairs are kept, readable but not changeable. */
export const SwitchedOff: Story = {
    decorators: withState({
        capabilities: ALL,
        speaking: false,
        text: TEXT,
        suggestion: null,
        qaEntries: QA_ENTRIES,
    }),
};

/** A generated first text waits to be accepted, so the pairs are not offered yet. */
export const FirstSuggestion: Story = {
    decorators: withState({
        capabilities: ALL,
        speaking: true,
        text: '',
        suggestion: GENERATED_TEXT,
        qaEntries: [],
    }),
};

/** A generated text would replace the stored one and waits to be saved or discarded. */
export const PendingSuggestion: Story = {
    decorators: withState({
        capabilities: ALL,
        speaking: true,
        text: TEXT,
        suggestion: GENERATED_TEXT,
        qaEntries: [],
    }),
};

/** Without the permission to manage pairs only the text can be maintained. */
export const WithoutPairs: Story = {
    decorators: withState({
        capabilities: { ai: true, qa: false },
        speaking: true,
        text: TEXT,
        suggestion: null,
        qaEntries: [],
    }),
};

export const Loading: Story = {
    decorators: withState({
        capabilities: ALL,
        speaking: false,
        text: '',
        suggestion: null,
        qaEntries: [],
        loading: true,
    }),
};
