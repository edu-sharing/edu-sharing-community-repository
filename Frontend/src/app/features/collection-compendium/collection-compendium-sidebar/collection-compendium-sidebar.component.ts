import { TextFieldModule } from '@angular/cdk/text-field';
import { NgTemplateOutlet } from '@angular/common';
import {
    afterNextRender,
    Component,
    computed,
    CUSTOM_ELEMENTS_SCHEMA,
    effect,
    inject,
    Injector,
    input,
    signal,
} from '@angular/core';
import { FormsModule } from '@angular/forms';
import { MatButtonModule } from '@angular/material/button';
import { MatFormFieldModule } from '@angular/material/form-field';
import { MatInputModule } from '@angular/material/input';
import { MatSelectModule } from '@angular/material/select';
import { MatSlideToggleChange, MatSlideToggleModule } from '@angular/material/slide-toggle';
import { MatTabsModule } from '@angular/material/tabs';
import '@github/markdown-toolbar-element';
import { TranslatePipe, TranslateService } from '@ngx-translate/core';
import { Node, SuggestionResponseDto } from 'ngx-edu-sharing-api';
import { firstValueFrom } from 'rxjs';
import { EduSharingUiCommonModule, LocalEventsService } from 'ngx-edu-sharing-ui';
import { RestConstants } from '../../../core-module/rest/rest-constants';
import { Toast } from '../../../services/toast';
import { DialogsService } from '../../dialogs/dialogs.service';
import { Closable } from '../../dialogs/card-dialog/card-dialog-config';
import {
    DELETE_OR_CANCEL,
    GenericDialogButton,
} from '../../dialogs/dialog-modules/generic-dialog/generic-dialog-data';
import { SidebarStickyFooterComponent } from '../../editorial-sidebar/sidebar-sticky-footer/sidebar-sticky-footer.component';
import { MarkdownPipe } from '../../topic-page/shared/pipes/markdown.pipe';
import {
    CollectionCompendiumService,
    getCompendiumLanguage,
    groupQaEntries,
} from '../collection-compendium.service';
import {
    CompendiumCapabilities,
    CompendiumLevel,
    EditableQaEntry,
    QaGroup,
} from '../collection-compendium.types';

/** counter that keeps the ids of the elements of several sidebars apart */
let nextTextareaId = 0;

/** tab of the text, the tab of the question/answer pairs follows it */
const TAB_TEXT = 0;
const TAB_QA = 1;

/** the buttons of the dialog that confirms switching the speaking collection off */
const TURN_OFF = 'EDITORIAL.COMPENDIUM.TURN_OFF';
const TURN_OFF_OR_CANCEL: GenericDialogButton<typeof TURN_OFF | 'CANCEL'>[] = [
    { label: 'CANCEL', config: { color: 'standard' } },
    { label: TURN_OFF, config: { color: 'danger' } },
];

/** what the sidebar offers until the capabilities of the repository are known */
const NO_CAPABILITIES: CompendiumCapabilities = { ai: false, qa: false };

/**
 * Sidebar page of the speaking collection: the compendial text of a collection, a text summarising
 * its topic, which can be generated, reviewed and edited, and the question/answer pairs derived
 * from it, grouped by educational level.
 *
 * A collection speaks while it has a compendial text, saved or suggested; the switch on top
 * starts the generation of a first text and offers no state of its own.
 */
@Component({
    selector: 'es-collection-compendium-sidebar',
    templateUrl: 'collection-compendium-sidebar.component.html',
    styleUrls: ['collection-compendium-sidebar.component.scss'],
    imports: [
        EduSharingUiCommonModule,
        FormsModule,
        MarkdownPipe,
        MatButtonModule,
        MatFormFieldModule,
        MatInputModule,
        MatSelectModule,
        MatSlideToggleModule,
        MatTabsModule,
        NgTemplateOutlet,
        SidebarStickyFooterComponent,
        TextFieldModule,
        TranslatePipe,
    ],
    // the markdown toolbar and its entries are custom elements
    schemas: [CUSTOM_ELEMENTS_SCHEMA],
})
export class CollectionCompendiumSidebarComponent {
    private readonly compendiumService = inject(CollectionCompendiumService);
    private readonly dialogs = inject(DialogsService);
    private readonly localEvents = inject(LocalEventsService);
    private readonly toast = inject(Toast);
    private readonly translate = inject(TranslateService);
    private readonly injector = inject(Injector);

    readonly collection = input.required<Node>();

    protected readonly PAIR_COUNTS = [2, 5, 10, 15, 20];
    /** id of the text field, which the markdown toolbar refers to */
    protected readonly textareaId = `collection-compendium-text-${nextTextareaId}`;
    /** id of the button that opens the editor, which takes the focus back once it closes */
    protected readonly editButtonId = `collection-compendium-edit-${nextTextareaId}`;
    /** id of the hint that explains the state of the switch */
    protected readonly speakingHintId = `collection-compendium-speaking-hint-${nextTextareaId}`;
    /** ids of the switch and its label, the switch names its button after its own id */
    protected readonly speakingLabelId = `collection-compendium-speaking-label-${nextTextareaId}`;
    protected readonly speakingToggleId = `collection-compendium-speaking-${nextTextareaId++}`;

    protected readonly tab = signal(TAB_TEXT);
    protected readonly loading = signal(true);
    /** whether generation and the question/answer pairs are available */
    protected readonly capabilities = signal<CompendiumCapabilities>(NO_CAPABILITIES);
    /** the collection with all its properties, null until loaded */
    private readonly loadedCollection = signal<Node | null>(null);

    /** the text as it is stored on the collection */
    protected readonly savedText = signal('');
    /** the text in the editor */
    protected readonly text = signal('');
    /** a generated text that was neither saved nor discarded yet */
    protected readonly suggestion = signal<SuggestionResponseDto | null>(null);
    /** the text is read in the preview and changed in the editor, which is opened on demand */
    protected readonly textMode = signal<'edit' | 'preview'>('preview');
    protected readonly generatingText = signal(false);
    protected readonly savingText = signal(false);
    /** whether the editor shows the pending suggestion rather than a stored or typed text */
    protected readonly showsSuggestion = computed(() => {
        const suggestion = this.suggestion();
        return !!suggestion && this.text() === (suggestion.value as string);
    });
    /** whether the text and the pairs are being deleted, as the switch was turned off */
    protected readonly turningOff = signal(false);
    /** whether the editor is open for a text written by hand, before there is any text */
    protected readonly writing = signal(false);
    protected readonly canSaveText = computed(
        () =>
            // the text is removed by switching the speaking collection off
            !!this.text().trim() &&
            !this.generatingText() &&
            !this.savingText() &&
            (this.text() !== this.savedText() || !!this.suggestion()),
    );

    /** whether the collection speaks: it has a text, or one is suggested or being generated */
    protected readonly speaking = computed(
        () => !!this.savedText() || !!this.suggestion() || this.generatingText(),
    );
    /** whether the editor and the status of the text are shown */
    protected readonly showsText = computed(
        () => !!this.text() || !!this.savedText() || !!this.suggestion() || this.writing(),
    );
    /** the pairs are derived from the stored text, so they are only offered once there is one */
    protected readonly qaAvailable = computed(() => this.capabilities().qa && !!this.savedText());

    protected readonly levels = signal<CompendiumLevel[]>([]);
    /** the name of the property the levels belong to, as the metadata set calls it */
    protected readonly levelLabel = signal('');
    /** ids of the levels the next generation distributes the pairs across */
    protected readonly selectedLevelIds = signal<string[]>([]);
    protected readonly pairsPerLevel = signal(5);
    protected readonly qaEntries = signal<EditableQaEntry[]>([]);
    protected readonly qaBusy = signal(false);
    /** the pair whose question and answer are being edited */
    protected readonly editedEntry = signal<EditableQaEntry | null>(null);
    /** the pairs grouped by level, in the order of the vocabulary; pairs without one come last */
    protected readonly qaGroups = computed(() => groupQaEntries(this.qaEntries(), this.levels()));

    constructor() {
        effect(() => {
            const collection = this.collection();
            void this.load(collection);
        });
        effect(() => {
            if (!this.qaAvailable() && this.tab() === TAB_QA) {
                this.tab.set(TAB_TEXT);
            }
        });
    }

    /**
     * Switching on generates a first text if the collection has none. Switching off discards a
     * suggested text that was never saved; a saved text and the pairs are deleted once the user
     * confirmed it.
     */
    protected async toggleSpeaking(change: MatSlideToggleChange): Promise<void> {
        if (change.checked) {
            if (!this.savedText() && !this.suggestion()) {
                await this.generateText();
            }
        } else if (this.savedText()) {
            if (await this.confirmTurnOff()) {
                await this.turnOff();
            }
        } else if (this.suggestion()) {
            await this.discardSuggestion();
        }
        // the switch shows whether the collection speaks, whatever the action came to
        change.source.checked = this.speaking();
    }

    private async confirmTurnOff(): Promise<boolean> {
        // only the pairs the user may manage are deleted along with the text
        const pairs = this.capabilities().qa ? this.qaEntries().filter((e) => e.id).length : 0;
        const dialog = await this.dialogs.openGenericDialog({
            title: 'EDITORIAL.COMPENDIUM.TURN_OFF_TITLE',
            message: pairs
                ? 'EDITORIAL.COMPENDIUM.TURN_OFF_MESSAGE'
                : 'EDITORIAL.COMPENDIUM.TURN_OFF_MESSAGE_TEXT_ONLY',
            messageParameters: { count: String(pairs) },
            buttons: TURN_OFF_OR_CANCEL,
            closable: Closable.Casual,
        });
        return (await firstValueFrom(dialog.afterClosed())) === TURN_OFF;
    }

    /** Deletes the text, a pending suggestion and the pairs of the collection. */
    private async turnOff(): Promise<void> {
        const collection = this.loadedCollection();
        if (!collection) {
            return;
        }
        this.turningOff.set(true);
        try {
            const suggestion = this.suggestion();
            if (suggestion) {
                await this.compendiumService.setSuggestionStatus(
                    collection,
                    suggestion,
                    'DECLINED',
                );
                this.suggestion.set(null);
            }
            if (this.capabilities().qa && this.qaEntries().some((entry) => entry.id)) {
                await this.compendiumService.deleteAllQaEntries(collection);
                this.qaEntries.set([]);
            }
            const updated = await this.compendiumService.saveText(collection, '');
            this.loadedCollection.set(updated);
            this.savedText.set('');
            this.text.set('');
            this.writing.set(false);
            this.localEvents.nodesChanged.emit([updated]);
            this.toast.toast('EDITORIAL.COMPENDIUM.TURNED_OFF');
        } catch (e) {
            this.toast.error(e);
        } finally {
            this.turningOff.set(false);
        }
    }

    /** Opens the editor for a text written by hand, which takes the place of the button. */
    protected startWriting(): void {
        this.writing.set(true);
        this.startEditing();
    }

    /** Opens the editor in place of the preview. */
    protected startEditing(): void {
        this.textMode.set('edit');
        this.focusAfterRender(this.textareaId);
    }

    /**
     * Closes the editor and drops its changes: the preview shows the pending suggestion or the
     * stored text again.
     */
    protected cancelEditing(): void {
        this.writing.set(false);
        this.text.set((this.suggestion()?.value as string) ?? this.savedText());
        this.textMode.set('preview');
        this.focusAfterRender(this.editButtonId);
    }

    /** Moves the focus to an element that is only rendered with the next change detection. */
    private focusAfterRender(id: string): void {
        afterNextRender(() => document.getElementById(id)?.focus(), {
            injector: this.injector,
        });
    }

    protected isUnreviewed(entry: EditableQaEntry): boolean {
        return !entry.id || !entry.lastReviewed;
    }

    protected hasUnreviewed(group: QaGroup): boolean {
        return group.entries.some((entry) => this.isUnreviewed(entry));
    }

    protected async generateText(): Promise<void> {
        const collection = this.loadedCollection();
        if (!collection || !this.capabilities().ai) {
            return;
        }
        this.generatingText.set(true);
        try {
            const suggestion = await this.compendiumService.generateText(
                collection,
                getCompendiumLanguage(this.translate.getCurrentLang()),
                // a second generation asks for a new text rather than the cached one
                !!this.savedText() || !!this.suggestion(),
            );
            this.suggestion.set(suggestion);
            this.text.set(suggestion.value as string);
            this.textMode.set('preview');
        } catch (e) {
            this.toast.error(e);
        } finally {
            this.generatingText.set(false);
        }
    }

    protected async saveText(): Promise<void> {
        const collection = this.loadedCollection();
        if (!collection || !this.canSaveText()) {
            return;
        }
        this.savingText.set(true);
        try {
            const updated = await this.compendiumService.saveText(collection, this.text());
            const suggestion = this.suggestion();
            if (suggestion) {
                // a saved suggestion counts as accepted, even if the user edited it before
                await this.compendiumService.setSuggestionStatus(
                    collection,
                    suggestion,
                    'ACCEPTED',
                );
                this.suggestion.set(null);
            }
            this.loadedCollection.set(updated);
            this.savedText.set(this.text());
            this.writing.set(false);
            this.textMode.set('preview');
            this.focusAfterRender(this.editButtonId);
            this.localEvents.nodesChanged.emit([updated]);
            this.toast.toast('EDITORIAL.COMPENDIUM.TEXT_SAVED');
        } catch (e) {
            this.toast.error(e);
        } finally {
            this.savingText.set(false);
        }
    }

    /** Declines the pending suggestion and returns to the stored text. */
    protected async discardSuggestion(): Promise<void> {
        const collection = this.loadedCollection();
        const suggestion = this.suggestion();
        if (!collection || !suggestion) {
            return;
        }
        try {
            await this.compendiumService.setSuggestionStatus(collection, suggestion, 'DECLINED');
            this.suggestion.set(null);
            this.text.set(this.savedText());
        } catch (e) {
            this.toast.error(e);
        }
    }

    protected async generateQa(): Promise<void> {
        const collection = this.loadedCollection();
        if (!collection || !this.savedText() || !this.capabilities().ai) {
            return;
        }
        const selected = this.levels().filter((level) =>
            this.selectedLevelIds().includes(level.id),
        );
        this.qaBusy.set(true);
        try {
            await this.compendiumService.generateQaEntries(
                collection,
                this.savedText(),
                selected,
                this.levelLabel(),
                this.pairsPerLevel(),
            );
            await this.loadQa(collection);
            this.toast.toast('EDITORIAL.COMPENDIUM.QA_GENERATED');
        } catch (e) {
            this.toast.error(e);
        } finally {
            this.qaBusy.set(false);
        }
    }

    protected addEntry(level: CompendiumLevel | null): void {
        const entry: EditableQaEntry = {
            question: '',
            answer: '',
            educationalLevel: level?.id,
        };
        this.qaEntries.update((entries) => [...entries, entry]);
        this.editedEntry.set(entry);
    }

    /** Adds a pair for the first level selected for generation, or without a level. */
    protected addEntryForSelection(): void {
        const selected = this.selectedLevelIds();
        this.addEntry(this.levels().find((level) => selected.includes(level.id)) ?? null);
    }

    /** Stores the edited pair and marks it as reviewed. */
    protected async confirmEntry(entry: EditableQaEntry): Promise<void> {
        if (!entry.question.trim() || !entry.answer.trim()) {
            return;
        }
        await this.saveReviewed([entry]);
        this.editedEntry.set(null);
    }

    /** Marks all unreviewed pairs of the group as reviewed. */
    protected async confirmGroup(group: QaGroup): Promise<void> {
        await this.saveReviewed(group.entries.filter((entry) => this.isUnreviewed(entry)));
    }

    protected async deleteEntry(entry: EditableQaEntry): Promise<void> {
        if (!entry.id) {
            // a pair that was only added in the editor is just dropped
            this.qaEntries.update((entries) => entries.filter((e) => e !== entry));
            this.editedEntry.set(null);
            return;
        }
        await this.runQa(() => this.compendiumService.deleteQaEntries([entry.id as string]));
    }

    protected async deleteAllEntries(): Promise<void> {
        const collection = this.loadedCollection();
        if (!collection) {
            return;
        }
        const dialog = await this.dialogs.openGenericDialog({
            title: 'EDITORIAL.COMPENDIUM.QA_DELETE_ALL_TITLE',
            message: 'EDITORIAL.COMPENDIUM.QA_DELETE_ALL_MESSAGE',
            messageParameters: {
                count: String(this.qaEntries().filter((entry) => entry.id).length),
            },
            buttons: DELETE_OR_CANCEL,
            closable: Closable.Casual,
        });
        dialog.afterClosed().subscribe((response) => {
            if (response === 'YES_DELETE') {
                void this.runQa(() => this.compendiumService.deleteAllQaEntries(collection));
            }
        });
    }

    protected cancelEdit(entry: EditableQaEntry): void {
        this.editedEntry.set(null);
        if (!entry.id) {
            this.qaEntries.update((entries) => entries.filter((e) => e !== entry));
        } else {
            // drop the unsaved changes by reloading the stored state
            void this.runQa(async () => undefined);
        }
    }

    private async saveReviewed(entries: EditableQaEntry[]): Promise<void> {
        const collection = this.loadedCollection();
        if (!collection || !entries.length) {
            return;
        }
        await this.runQa(() => this.compendiumService.saveReviewedQaEntries(collection, entries));
    }

    /** Runs a change of the pairs and reloads them afterwards, whatever its outcome. */
    private async runQa(change: () => Promise<void>): Promise<void> {
        const collection = this.loadedCollection();
        if (!collection) {
            return;
        }
        this.qaBusy.set(true);
        try {
            await change();
        } catch (e) {
            this.toast.error(e);
        }
        try {
            await this.loadQa(collection);
        } catch (e) {
            this.toast.error(e);
        } finally {
            this.qaBusy.set(false);
        }
    }

    private async load(collection: Node): Promise<void> {
        this.loading.set(true);
        this.editedEntry.set(null);
        this.writing.set(false);
        try {
            const loaded = await this.compendiumService.getCollection(collection.ref.id);
            if (loaded.ref.id !== this.collection().ref.id) {
                // another collection was handed in meanwhile, its own load takes over
                return;
            }
            const capabilities = await this.compendiumService.getCapabilities();
            const [suggestion, levels] = await Promise.all([
                capabilities.ai ? this.compendiumService.getPendingSuggestion(loaded) : null,
                capabilities.qa
                    ? this.compendiumService.getLevels(loaded)
                    : { label: '', levels: [] },
                capabilities.qa ? this.loadQa(loaded) : this.qaEntries.set([]),
            ]);
            this.capabilities.set(capabilities);
            const saved = this.compendiumService.getText(loaded);
            this.loadedCollection.set(loaded);
            this.savedText.set(saved);
            this.suggestion.set(suggestion);
            this.text.set(suggestion ? (suggestion.value as string) : saved);
            this.textMode.set('preview');
            this.levels.set(levels.levels);
            this.levelLabel.set(levels.label);
            // the levels the collection itself is assigned to are the likely target groups
            const assigned = loaded.properties?.[RestConstants.CCM_PROP_EDUCATIONALCONTEXT] ?? [];
            this.selectedLevelIds.set(
                levels.levels.map((level) => level.id).filter((id) => assigned.includes(id)),
            );
        } catch (e) {
            this.toast.error(e);
        } finally {
            this.loading.set(false);
        }
    }

    private async loadQa(collection: Node): Promise<void> {
        const entries = await this.compendiumService.getQaEntries(collection);
        this.qaEntries.set(
            entries.map((entry) => ({
                id: entry.id,
                question: entry.question,
                answer: entry.answer,
                educationalLevel: entry.educationalLevel,
                usedText: entry.usedText,
                lastReviewed: entry.lastReviewed,
            })),
        );
    }
}
