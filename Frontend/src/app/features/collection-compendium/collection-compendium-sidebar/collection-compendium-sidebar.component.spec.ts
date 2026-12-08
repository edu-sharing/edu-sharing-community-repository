import { TestBed } from '@angular/core/testing';
import { of } from 'rxjs';
import { MatSlideToggleChange } from '@angular/material/slide-toggle';
import { provideTranslateService } from '@ngx-translate/core';
import { Node, SuggestionResponseDto } from 'ngx-edu-sharing-api';
import { LocalEventsService } from 'ngx-edu-sharing-ui';
import { Toast } from '../../../services/toast';
import { DialogsService } from '../../dialogs/dialogs.service';
import { CollectionCompendiumService } from '../collection-compendium.service';
import { CollectionCompendiumSidebarComponent } from './collection-compendium-sidebar.component';

const COLLECTION = { ref: { id: 'collection-id' }, properties: {} } as unknown as Node;
const SUGGESTION = {
    id: 'suggestion-id',
    value: '# Generated',
} as unknown as SuggestionResponseDto;

describe('CollectionCompendiumSidebarComponent', () => {
    let compendium: jasmine.SpyObj<CollectionCompendiumService>;
    let component: any;
    let dialogs: { openGenericDialog: jasmine.Spy };
    /** the button the next dialog is closed with */
    let dialogAnswer: string;

    /** creates the sidebar for a collection that stores the given text and suggestion */
    async function create(text: string, suggestion: SuggestionResponseDto | null) {
        compendium.getCollection.and.resolveTo(COLLECTION);
        compendium.getText.and.returnValue(text);
        compendium.getPendingSuggestion.and.resolveTo(suggestion);
        const fixture = TestBed.createComponent(CollectionCompendiumSidebarComponent);
        fixture.componentRef.setInput('collection', COLLECTION);
        fixture.detectChanges();
        await fixture.whenStable();
        component = fixture.componentInstance;
    }

    /** a change of the switch as the slide toggle reports it */
    function switchTo(checked: boolean): MatSlideToggleChange {
        return { checked, source: { checked } } as MatSlideToggleChange;
    }

    beforeEach(() => {
        compendium = jasmine.createSpyObj<CollectionCompendiumService>('compendium', [
            'getCapabilities',
            'getCollection',
            'getText',
            'getPendingSuggestion',
            'getLevels',
            'getQaEntries',
            'generateText',
            'setSuggestionStatus',
            'saveText',
            'deleteAllQaEntries',
        ]);
        compendium.saveText.and.resolveTo(COLLECTION);
        compendium.deleteAllQaEntries.and.resolveTo();
        dialogAnswer = 'CANCEL';
        dialogs = {
            openGenericDialog: jasmine
                .createSpy('openGenericDialog')
                .and.callFake(async () => ({ afterClosed: () => of(dialogAnswer) })),
        };
        compendium.getCapabilities.and.resolveTo({ ai: true, qa: true });
        compendium.getLevels.and.resolveTo({ label: '', levels: [] });
        compendium.getQaEntries.and.resolveTo([]);
        compendium.generateText.and.resolveTo(SUGGESTION);
        compendium.setSuggestionStatus.and.resolveTo();
        TestBed.configureTestingModule({
            imports: [CollectionCompendiumSidebarComponent],
            providers: [
                provideTranslateService(),
                { provide: CollectionCompendiumService, useValue: compendium },
                { provide: DialogsService, useValue: dialogs },
                { provide: LocalEventsService, useValue: { nodesChanged: { emit: () => {} } } },
                { provide: Toast, useValue: jasmine.createSpyObj('toast', ['toast', 'error']) },
            ],
        });
        // the logic of the switch is tested, the template would only need more providers
        TestBed.overrideComponent(CollectionCompendiumSidebarComponent, {
            set: { template: '' },
        });
    });

    it('does not speak without a text', async () => {
        await create('', null);
        expect(component.speaking()).toBeFalse();
        expect(component.qaAvailable()).toBeFalse();
    });

    it('generates a first text as a suggestion when switched on', async () => {
        await create('', null);
        const change = switchTo(true);
        await component.toggleSpeaking(change);
        expect(compendium.generateText).toHaveBeenCalledOnceWith(
            COLLECTION,
            jasmine.any(String),
            false,
        );
        expect(component.suggestion()).toBe(SUGGESTION);
        expect(component.speaking()).toBeTrue();
        expect(change.source.checked).toBeTrue();
        // the pairs wait for the text to be accepted
        expect(component.qaAvailable()).toBeFalse();
    });

    it('turns back off when the generation fails', async () => {
        await create('', null);
        compendium.generateText.and.rejectWith(new Error('unavailable'));
        const change = switchTo(true);
        await component.toggleSpeaking(change);
        expect(component.speaking()).toBeFalse();
        expect(change.source.checked).toBeFalse();
    });

    it('discards a first suggestion when switched off', async () => {
        await create('', SUGGESTION);
        expect(component.speaking()).toBeTrue();
        const change = switchTo(false);
        await component.toggleSpeaking(change);
        expect(compendium.setSuggestionStatus).toHaveBeenCalledOnceWith(
            COLLECTION,
            SUGGESTION,
            'DECLINED',
        );
        expect(component.speaking()).toBeFalse();
        expect(change.source.checked).toBeFalse();
    });

    it('speaks with a stored text and offers the pairs', async () => {
        await create('# Stored', null);
        expect(component.speaking()).toBeTrue();
        expect(component.qaAvailable()).toBeTrue();
    });

    it('keeps a stored text when switched on', async () => {
        await create('# Stored', null);
        await component.toggleSpeaking(switchTo(true));
        expect(compendium.generateText).not.toHaveBeenCalled();
    });

    it('offers no pairs without the permission to manage them', async () => {
        compendium.getCapabilities.and.resolveTo({ ai: true, qa: false });
        await create('# Stored', null);
        expect(component.qaAvailable()).toBeFalse();
    });

    it('stays off while a text is written by hand', async () => {
        await create('', null);
        component.startWriting();
        component.text.set('# Own text');
        expect(component.showsText()).toBeTrue();
        expect(component.speaking()).toBeFalse();
        component.cancelEditing();
        expect(component.showsText()).toBeFalse();
    });

    it('shows the text and opens the editor on demand', async () => {
        await create('# Stored', null);
        expect(component.textMode()).toBe('preview');
        component.startEditing();
        component.text.set('# Changed');
        expect(component.textMode()).toBe('edit');
        component.cancelEditing();
        expect(component.text()).toBe('# Stored');
        expect(component.textMode()).toBe('preview');
    });

    it('returns to the preview once the text is saved', async () => {
        await create('# Stored', null);
        component.startEditing();
        component.text.set('# Changed');
        await component.saveText();
        expect(compendium.saveText).toHaveBeenCalledOnceWith(COLLECTION, '# Changed');
        expect(component.savedText()).toBe('# Changed');
        expect(component.textMode()).toBe('preview');
    });

    it('drops the changes to a suggestion and shows it again', async () => {
        await create('', SUGGESTION);
        component.startEditing();
        component.text.set('# Changed');
        component.cancelEditing();
        expect(component.text()).toBe('# Generated');
    });

    describe('switched off with a stored text', () => {
        beforeEach(async () => {
            compendium.getQaEntries.and.resolveTo([
                { id: 'qa-1', question: 'Q', answer: 'A' },
            ] as any);
            await create('# Stored', null);
        });

        it('asks before deleting and keeps everything when cancelled', async () => {
            const change = switchTo(false);
            await component.toggleSpeaking(change);
            expect(dialogs.openGenericDialog).toHaveBeenCalledTimes(1);
            expect(dialogs.openGenericDialog.calls.mostRecent().args[0].messageParameters).toEqual({
                count: '1',
            });
            expect(compendium.saveText).not.toHaveBeenCalled();
            expect(compendium.deleteAllQaEntries).not.toHaveBeenCalled();
            expect(component.speaking()).toBeTrue();
            expect(change.source.checked).toBeTrue();
        });

        it('deletes the text and the pairs once confirmed', async () => {
            dialogAnswer = 'EDITORIAL.COMPENDIUM.TURN_OFF';
            const change = switchTo(false);
            await component.toggleSpeaking(change);
            expect(compendium.deleteAllQaEntries).toHaveBeenCalledOnceWith(COLLECTION);
            expect(compendium.saveText).toHaveBeenCalledOnceWith(COLLECTION, '');
            expect(component.speaking()).toBeFalse();
            expect(component.qaEntries()).toEqual([]);
            expect(change.source.checked).toBeFalse();
        });
    });
});
