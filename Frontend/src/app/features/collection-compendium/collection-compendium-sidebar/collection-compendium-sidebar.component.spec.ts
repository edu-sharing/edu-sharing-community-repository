import { TestBed } from '@angular/core/testing';
import { of } from 'rxjs';
import { MatSlideToggleChange } from '@angular/material/slide-toggle';
import { provideTranslateService } from '@ngx-translate/core';
import { Node, SuggestionResponseDto } from 'ngx-edu-sharing-api';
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

    /** creates the sidebar for a collection that stores the given text, suggestion and switch */
    async function create(
        text: string,
        suggestion: SuggestionResponseDto | null,
        speaking = false,
    ) {
        compendium.getCollection.and.resolveTo(COLLECTION);
        compendium.getText.and.resolveTo(text);
        compendium.isSpeaking.and.returnValue(speaking);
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
            'isSpeaking',
            'setSpeaking',
            'getPendingSuggestion',
            'getLevels',
            'getQaEntries',
            'generateText',
            'setSuggestionStatus',
            'saveText',
            'deleteAllQaEntries',
        ]);
        compendium.saveText.and.resolveTo();
        compendium.setSpeaking.and.resolveTo(COLLECTION);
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
                { provide: Toast, useValue: jasmine.createSpyObj('toast', ['toast', 'error']) },
            ],
        });
        // the logic of the switch is tested, the template would only need more providers
        TestBed.overrideComponent(CollectionCompendiumSidebarComponent, {
            set: { template: '' },
        });
    });

    it('does not speak unless the collection says so', async () => {
        await create('# Stored', null);
        expect(component.speaking()).toBeFalse();
        expect(component.canSaveText()).toBeFalse();
    });

    it('stores the switch and generates a first text as a suggestion', async () => {
        await create('', null);
        const change = switchTo(true);
        await component.toggleSpeaking(change);
        expect(compendium.setSpeaking).toHaveBeenCalledOnceWith(COLLECTION, true);
        expect(compendium.generateText).toHaveBeenCalledOnceWith(
            COLLECTION,
            jasmine.any(String),
            false,
        );
        expect(component.suggestion()).toBe(SUGGESTION);
        expect(component.speaking()).toBeTrue();
        expect(change.source.checked).toBeTrue();
        // the pairs and the chatbot wait for the text to be accepted
        expect(component.qaAvailable()).toBeFalse();
        expect(component.chatbotAvailable()).toBeFalse();
    });

    it('stays on when the generation fails', async () => {
        await create('', null);
        compendium.generateText.and.rejectWith(new Error('unavailable'));
        const change = switchTo(true);
        await component.toggleSpeaking(change);
        expect(component.speaking()).toBeTrue();
        expect(component.showsText()).toBeFalse();
        expect(change.source.checked).toBeTrue();
    });

    it('turns back off when the switch cannot be stored', async () => {
        await create('', null);
        compendium.setSpeaking.and.rejectWith(new Error('forbidden'));
        const change = switchTo(true);
        await component.toggleSpeaking(change);
        expect(component.speaking()).toBeFalse();
        expect(compendium.generateText).not.toHaveBeenCalled();
        expect(change.source.checked).toBeFalse();
    });

    it('keeps a stored text when switched on', async () => {
        await create('# Stored', null);
        await component.toggleSpeaking(switchTo(true));
        expect(compendium.setSpeaking).toHaveBeenCalledOnceWith(COLLECTION, true);
        expect(compendium.generateText).not.toHaveBeenCalled();
        expect(component.speaking()).toBeTrue();
    });

    it('keeps text, suggestion and pairs when switched off', async () => {
        compendium.getQaEntries.and.resolveTo([{ id: 'qa-1', question: 'Q', answer: 'A' }] as any);
        await create('# Stored', SUGGESTION, true);
        const change = switchTo(false);
        await component.toggleSpeaking(change);
        expect(compendium.setSpeaking).toHaveBeenCalledOnceWith(COLLECTION, false);
        expect(dialogs.openGenericDialog).not.toHaveBeenCalled();
        expect(compendium.saveText).not.toHaveBeenCalled();
        expect(compendium.setSuggestionStatus).not.toHaveBeenCalled();
        expect(compendium.deleteAllQaEntries).not.toHaveBeenCalled();
        expect(component.speaking()).toBeFalse();
        expect(component.suggestion()).toBe(SUGGESTION);
        expect(component.qaEntries().length).toBe(1);
        // the text stays readable, the pairs and the chatbot are not offered
        expect(component.qaAvailable()).toBeFalse();
        expect(component.chatbotAvailable()).toBeFalse();
        expect(component.qaLocked()).toBeTrue();
        expect(change.source.checked).toBeFalse();
    });

    it('speaks with a stored text and offers the pairs and the chatbot', async () => {
        await create('# Stored', null, true);
        expect(component.speaking()).toBeTrue();
        expect(component.qaAvailable()).toBeTrue();
        expect(component.chatbotAvailable()).toBeTrue();
        expect(component.qaLocked()).toBeFalse();
    });

    it('offers no pairs without the permission to manage them', async () => {
        compendium.getCapabilities.and.resolveTo({ ai: true, qa: false });
        await create('# Stored', null, true);
        expect(component.qaAvailable()).toBeFalse();
        // the chatbot only needs the text
        expect(component.chatbotAvailable()).toBeTrue();
    });

    it('leaves the chatbot tab when the collection stops speaking', async () => {
        await create('# Stored', null, true);
        component.tab.set(1);
        await component.toggleSpeaking(switchTo(false));
        TestBed.flushEffects();
        expect(component.tab()).toBe(0);
    });

    it('shows the text and opens the editor on demand', async () => {
        await create('# Stored', null, true);
        expect(component.textMode()).toBe('preview');
        component.startEditing();
        component.text.set('# Changed');
        expect(component.textMode()).toBe('edit');
        component.cancelEditing();
        expect(component.text()).toBe('# Stored');
        expect(component.textMode()).toBe('preview');
    });

    it('returns to the preview once the text is saved', async () => {
        await create('# Stored', null, true);
        component.startEditing();
        component.text.set('# Changed');
        await component.saveText();
        expect(compendium.saveText).toHaveBeenCalledOnceWith(COLLECTION, '# Changed');
        expect(component.savedText()).toBe('# Changed');
        expect(component.textMode()).toBe('preview');
    });

    it('removes the text when it is saved empty', async () => {
        await create('# Stored', null, true);
        component.startEditing();
        component.text.set('');
        expect(component.canSaveText()).toBeTrue();
        await component.saveText();
        expect(compendium.saveText).toHaveBeenCalledOnceWith(COLLECTION, '');
        expect(component.showsText()).toBeFalse();
    });

    it('drops the changes to a suggestion and shows it again', async () => {
        await create('', SUGGESTION, true);
        component.startEditing();
        component.text.set('# Changed');
        component.cancelEditing();
        expect(component.text()).toBe('# Generated');
    });

    describe('switched off while the text is edited', () => {
        beforeEach(async () => {
            await create('# Stored', null, true);
            component.startEditing();
            component.text.set('# Changed');
        });

        it('stays on when the changes are kept', async () => {
            const change = switchTo(false);
            await component.toggleSpeaking(change);
            expect(dialogs.openGenericDialog).toHaveBeenCalledTimes(1);
            expect(compendium.setSpeaking).not.toHaveBeenCalled();
            expect(component.speaking()).toBeTrue();
            expect(component.text()).toBe('# Changed');
            expect(change.source.checked).toBeTrue();
        });

        it('drops the changes once confirmed', async () => {
            dialogAnswer = 'EDITORIAL.COMPENDIUM.TURN_OFF';
            const change = switchTo(false);
            await component.toggleSpeaking(change);
            expect(compendium.setSpeaking).toHaveBeenCalledOnceWith(COLLECTION, false);
            expect(compendium.saveText).not.toHaveBeenCalled();
            expect(component.text()).toBe('# Stored');
            expect(component.textMode()).toBe('preview');
            expect(change.source.checked).toBeFalse();
        });
    });
});
