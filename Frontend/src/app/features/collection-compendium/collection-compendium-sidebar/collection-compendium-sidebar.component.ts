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
import { EduSharingUiCommonModule } from 'ngx-edu-sharing-ui';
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

/** the buttons of the dialog that confirms dropping unsaved changes when switching off */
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
 * Whether the collection speaks is a property of its own, which the switch on top sets. Switching
 * on generates a first text if there is none; switching off keeps the text and the pairs: the text
 * stays visible but can no longer be changed, the pairs are not offered.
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
    /**
     * The collection with all its properties, null until loaded. Stored changes only update this
     * copy: nothing else shows the text or the switch, and announcing the collection as changed
     * would make collection lists show its counts as updating until they reload.
     */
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
    /** whether the switch is being stored */
    protected readonly switching = signal(false);
    /** whether the editor is open for a text written by hand, before there is any text */
    protected readonly writing = signal(false);
    protected readonly canSaveText = computed(
        () =>
            // an empty text is saved as well, it removes the stored one
            this.speaking() &&
            !this.generatingText() &&
            !this.savingText() &&
            (this.text() !== this.savedText() || !!this.suggestion()),
    );

    /** whether the collection speaks; only then can the text and the pairs be changed */
    protected readonly speaking = signal(false);
    /** whether the editor and the status of the text are shown */
    protected readonly showsText = computed(
        () => !!this.text() || !!this.savedText() || !!this.suggestion() || this.writing(),
    );
    /**
     * The pairs are derived from the stored text, so they are offered once there is one, and only
     * while the collection speaks.
     */
    protected readonly qaAvailable = computed(
        () => this.capabilities().qa && this.speaking() && !!this.savedText(),
    );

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
    /** whether the pairs can be changed: the collection speaks and no change is under way */
    protected readonly qaLocked = computed(
        () => this.qaBusy() || !!this.editedEntry() || !this.speaking(),
    );
    /** whether there is anything the collection would say if it spoke */
    protected readonly hasContent = computed(
        () =>
            !!this.savedText() ||
            !!this.suggestion() ||
            this.qaEntries().some((entry) => !!entry.id),
    );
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
     * Stores whether the collection speaks. Switching on generates a first text if the collection
     * has none; the switch stays on if that fails. Switching off keeps the text, a pending
     * suggestion and the pairs, and only asks before unsaved changes in the editor are dropped.
     */
    protected async toggleSpeaking(change: MatSlideToggleChange): Promise<void> {
        const collection = this.loadedCollection();
        if (collection && (change.checked || (await this.confirmDropChanges()))) {
            this.switching.set(true);
            try {
                const updated = await this.compendiumService.setSpeaking(
                    collection,
                    change.checked,
                );
                this.loadedCollection.set(updated);
                this.speaking.set(change.checked);
            } catch (e) {
                this.toast.error(e);
            } finally {
                this.switching.set(false);
            }
            if (!this.speaking()) {
                this.stopEditing();
                const entry = this.editedEntry();
                if (entry) {
                    this.cancelEdit(entry);
                }
            } else if (!this.savedText() && !this.suggestion()) {
                await this.generateText();
            }
        }
        // the switch shows whether the collection speaks, whatever the action came to
        change.source.checked = this.speaking();
    }

    /** Asks whether unsaved changes in the editor may be dropped, if there are any. */
    private async confirmDropChanges(): Promise<boolean> {
        if (this.textMode() !== 'edit' || this.text() === this.shownText()) {
            return true;
        }
        const dialog = await this.dialogs.openGenericDialog({
            title: 'EDITORIAL.COMPENDIUM.TURN_OFF_TITLE',
            message: 'EDITORIAL.COMPENDIUM.TURN_OFF_MESSAGE',
            buttons: TURN_OFF_OR_CANCEL,
            closable: Closable.Casual,
        });
        return (await firstValueFrom(dialog.afterClosed())) === TURN_OFF;
    }

    /** the text the preview shows: the pending suggestion or the stored text */
    private shownText(): string {
        return (this.suggestion()?.value as string) ?? this.savedText();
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
        this.stopEditing();
        this.focusAfterRender(this.editButtonId);
    }

    /** Closes the editor without its changes. */
    private stopEditing(): void {
        this.writing.set(false);
        this.text.set(this.shownText());
        this.textMode.set('preview');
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
        if (!collection || !this.capabilities().ai || !this.speaking()) {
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
        if (!collection || !this.savedText() || !this.capabilities().ai || !this.speaking()) {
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
            this.speaking.set(this.compendiumService.isSpeaking(loaded));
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
