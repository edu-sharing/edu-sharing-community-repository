import { Clipboard } from '@angular/cdk/clipboard';
import { PlatformLocation } from '@angular/common';
import {
    AfterViewInit,
    Component,
    ComponentRef,
    DestroyRef,
    ElementRef,
    EventEmitter,
    inject,
    Injector,
    Input,
    input,
    InputSignal,
    OnChanges,
    OnDestroy,
    Output,
    signal,
    SimpleChanges,
    TemplateRef,
    ViewChild,
    ViewContainerRef,
    ViewEncapsulation,
    WritableSignal,
    ChangeDetectionStrategy,
} from '@angular/core';
import { takeUntilDestroyed } from '@angular/core/rxjs-interop';
import { TranslateService } from '@ngx-translate/core';
import { ConfigService, MdsWidget, Node, SearchService } from 'ngx-edu-sharing-api';
import { CreateChatCompletionResponse, NodeConfig } from 'ngx-edu-sharing-b-api';
import { UIService, Values } from 'ngx-edu-sharing-ui';
import { firstValueFrom, Subject } from 'rxjs';
import { debounceTime } from 'rxjs/operators';
import { Closable } from '../../../dialogs/card-dialog/card-dialog-config';
import { CardDialogRef } from '../../../dialogs/card-dialog/card-dialog-ref';
import { DialogsService } from '../../../dialogs/dialogs.service';
import { SharedModule } from '../../../../shared/shared.module';
import { Toast, ToastType } from '../../../../services/toast';
import { AiHelperService } from '../../shared/services/ai-helper.service';
import { GlobalWidgetConfigService } from '../../shared/services/global-widget-config.service';
import { TopicPageEventsService } from '../../shared/services/topic-page-events.service';
import { TopicPageGlobalService } from '../../shared/services/topic-page-global.service';
import { TopicPageHelperService } from '../../shared/services/topic-page-helper.service';
import { BapiConfigObject } from '../../shared/types/bapi-config-object';
import { ConfigurationOption } from '../../shared/types/configuration-option';
import {
    DEFAULT_BG_COLOR,
    WIDGET_TYPE,
    WIDGET_TYPE_OPTIONS,
    WIDGETS,
} from '../../shared/types/custom-definitions';
import { PromptToTextMapping } from '../../shared/types/prompt-to-text-mapping';
import { SwimlaneBackgroundShape } from '../../shared/types/swimlane-background-shape';
import { BaseWidgetConfig } from '../../shared/types/widget-config/base-widget-config';
import { WidgetConfig } from '../../shared/types/widget-config/widget-config';
import {
    containsAiTags,
    retrieveBapiConfigObject,
    retrieveResultString,
} from '../../shared/utils/ai-util';
import { getNodeOrDefaultNodeId } from '../../shared/utils/node-util';
import {
    convertNodeRefIntoNodeId,
    retrieveAiConfigFromNode,
    retrievePromptFromAiConfig,
    retrieveWidgetConfigFromNode,
} from '../../shared/utils/template-util';
import {
    ConfigureWidgetEmbeddingDialogComponent,
    WidgetEmbeddingOption,
} from './configure-widget-embedding-dialog/configure-widget-embedding-dialog.component';
import { GenericWidgetGlobalService } from './generic-widget-global.service';
import {
    GenerateWithAiChangeEvent,
    TextChangeEvent,
    WidgetHeaderComponent,
} from './generic-widget-header/generic-widget-header.component';

export interface WidgetComponentInterface {
    // inputs
    contextNodeId: string;
    editMode: InputSignal<boolean>;
    embedConfigurationOption?: ConfigurationOption;
    gridIndex: number;
    pageVariantNode?: Node;
    swimlaneIndex: number;

    // outputs
    configChanged: EventEmitter<void>;
    embedWidgetClicked: EventEmitter<void>;

    // properties
    initialized: WritableSignal<boolean>;
    updateInProgress: WritableSignal<boolean>;

    // methods
    preLoadAction?(): Promise<void>;
    retrieveWidgetConfig?(): WidgetConfig;
    setWidgetValues?(widgetConfig: WidgetConfig, aiConfig?: BapiConfigObject): Promise<void> | void;
    retrieveCustomAiKeyValuePairs?(): { [key: string]: string };
    postLoadAction?(): Promise<void>;
}

@Component({
    selector: 'es-generic-widget',
    encapsulation: ViewEncapsulation.Emulated,
    imports: [SharedModule, WidgetHeaderComponent, ConfigureWidgetEmbeddingDialogComponent],
    providers: [SearchService],
    templateUrl: './generic-widget.component.html',
    changeDetection: ChangeDetectionStrategy.Eager,
    styleUrls: ['./generic-widget.component.scss'],
})
export class GenericWidgetComponent implements AfterViewInit, OnChanges, OnDestroy {
    private aiHelperService = inject(AiHelperService);
    private clipboard = inject(Clipboard);
    private configService = inject(ConfigService);
    private dialogs = inject(DialogsService);
    private injector = inject(Injector);
    private genericWidgetGlobalService = inject(GenericWidgetGlobalService);
    private globalWidgetConfigService = inject(GlobalWidgetConfigService);
    private platformLocation = inject(PlatformLocation);
    private toast = inject(Toast);
    private topicPageEventsService = inject(TopicPageEventsService);
    private topicPageGlobalService = inject(TopicPageGlobalService);
    private topicPageHelperService = inject(TopicPageHelperService);
    private translate = inject(TranslateService);
    private uiService = inject(UIService);

    @ViewChild('widgetContainer', { read: ViewContainerRef, static: true })
    widgetContainer!: ViewContainerRef;
    @ViewChild('widgetContainer') widgetContainerElement!: ElementRef<HTMLElement>;

    // INPUTS
    // if configOverwrite is set, it replaces the fetched config, allowing to directly control
    // the widget, which will be important when embedding the widget.
    @Input() configOverwrite: string;
    @Input() contextNodeId: string;
    editMode: InputSignal<boolean> = input<boolean>(false);
    @Input() gridIndex: number = -1;
    @Input() nodeId: string = '';
    @Input() pageVariantNode?: Node;
    @Input() propagatedNodeId: string;
    searchInput: InputSignal<string> = input<string>(null);
    searchFilters: InputSignal<Values> = input<Values>(null);
    @Input() swimlaneColor: string = DEFAULT_BG_COLOR;
    @Input() swimlaneIndex: number = -1;
    @Input() swimlaneShape: SwimlaneBackgroundShape = SwimlaneBackgroundShape.None;
    @Input() widgetType: WIDGET_TYPE | string = WIDGETS.CONTENT_TEASER;

    // Additional inputs that might be specific to certain widgets
    @Input() customUrl?: (node: Node) => string;
    @Input() customUrlTarget?: '_self' | '_blank';
    @Input() defaultNodeId: string = '';
    @Input() displayLimit?: number;
    @Input() height?: string;
    @Input() hideDescription: boolean = false;
    @Input() searchText: string = '';
    @Input() selectDimensions: Map<string, MdsWidget> = new Map<string, MdsWidget>();
    @Input() sidebarEmbedding: boolean = false;

    // OUTPUTS
    @Output() itemClickedEvent: EventEmitter<Node> = new EventEmitter<Node>();
    @Output() searchHitsChanged: EventEmitter<boolean> = new EventEmitter<boolean>();
    @Output() totalSearchResultCountChanged: EventEmitter<number> = new EventEmitter<number>();
    @Output() visibleNodesChanged: EventEmitter<Node[]> = new EventEmitter<Node[]>();

    @ViewChild('configureWidgetEmbeddingTemplate')
    configureWidgetEmbeddingTemplateRef: TemplateRef<undefined>;
    configureWidgetEmbeddingDialogRef: CardDialogRef;

    // VARIABLES
    aiSupported: WritableSignal<boolean> = signal(false);
    description: string;
    descriptionMapping: PromptToTextMapping;
    descriptionAiGenerated: WritableSignal<boolean> = signal(false);
    descriptionLoading: WritableSignal<boolean> = signal(false);
    private destroyRef: DestroyRef = inject(DestroyRef);
    embedConfigurationOption: ConfigurationOption = new ConfigurationOption();
    headline: string;
    headlineMapping: PromptToTextMapping;
    headlineAiGenerated: WritableSignal<boolean> = signal(false);
    headlineLoading: WritableSignal<boolean> = signal(false);
    // the AI config whose texts the widget shows; results of another config are dropped
    private appliedAiConfig: BapiConfigObject = null;
    // settles once the AI texts of the current config are applied; saves outside the editor wait
    // for it, as there a headline or description only holds its prompt after the result arrived
    private aiTextsApplied: Promise<void> = Promise.resolve();
    initialized: WritableSignal<boolean> = signal(false);
    private readonly persistConfigTrigger$: Subject<void> = new Subject<void>();
    // the save currently running and whether another one was requested meanwhile
    private persistRun: Promise<void> | null = null;
    private persistRequested: boolean = false;
    rendering2Supported: WritableSignal<boolean> = signal(false);
    // whether embedding widgets as web components is enabled in the repository backend config
    private webComponentsEnabled: boolean = false;
    private searchResults: Map<string, number> = new Map<string, number>();
    updateInProgress: WritableSignal<boolean> = signal(false);
    private updateSearchResultCount$: Subject<void> = new Subject<void>();
    private viewInitialized: boolean = false;
    private widgetComponentRef: ComponentRef<any> | null = null;
    widgetInstance: WidgetComponentInterface | null = null;
    private widgetNode: Node;
    // the own config node was deleted, so saving creates a new one
    private configNodeUnavailable: boolean = false;

    constructor() {
        // the label is streamed rather than resolved once: it is written into an option object
        // the widget already holds, and the translations may still be loading when it is built
        this.translate
            .stream('TOPIC_PAGE.WIDGET.EMBEDDING.LABEL')
            .pipe(takeUntilDestroyed(this.destroyRef))
            .subscribe((label: string): void => {
                this.embedConfigurationOption.text = label;
            });

        this.updateSearchResultCount$
            .pipe(debounceTime(1000), takeUntilDestroyed(this.destroyRef))
            .subscribe((): void => {
                const hasHits: boolean = [...this.searchResults.values()].some(
                    (count) => count > 0,
                );
                this.searchHitsChanged.emit(hasHits);
            });

        // listen to changes in the selected variables and update potentially AI-generated properties
        this.topicPageHelperService
            .getSelectedVariables$()
            .pipe(takeUntilDestroyed(this.destroyRef))
            .subscribe((): void => {
                if (!this.widgetNode) {
                    return;
                }
                const widgetConfig: WidgetConfig = retrieveWidgetConfigFromNode(this.widgetNode);
                const aiConfig: BapiConfigObject = retrieveAiConfigFromNode(this.widgetNode);
                // only update if an AI config does exist
                if (aiConfig && Object.keys(aiConfig).length) {
                    void this.updateCommonProperties(widgetConfig, aiConfig);
                }
            });
        // undo/redo rewrote the config of this widget's node, which leaves the nodeId unchanged
        this.topicPageEventsService.widgetNodeRestored
            .pipe(takeUntilDestroyed(this.destroyRef))
            .subscribe((nodeId: string): void => {
                if (
                    this.viewInitialized &&
                    this.nodeId &&
                    convertNodeRefIntoNodeId(this.nodeId) === nodeId
                ) {
                    void this.readWidgetConfig(true);
                }
            });
        // listen to changes in the persist config trigger
        this.persistConfigTrigger$
            .pipe(debounceTime(200), takeUntilDestroyed(this.destroyRef))
            .subscribe((): void => void this.persistConfig());
    }

    /**
     * Handles the initial loading of the widget component.
     */
    async ngAfterViewInit() {
        if (this.viewInitialized) {
            return;
        }
        this.viewInitialized = true;

        this.aiSupported.set(await this.aiHelperService.hasAISupport());
        this.rendering2Supported.set(await this.aiHelperService.hasRendering2Support());
        this.webComponentsEnabled = await this.hasWebComponentsSupport();

        // define a common embed configuration option to be used in every widget
        this.updateCommonConfigurationOptions();

        // initial load
        await this.loadWidgetComponent();
    }

    /**
     * Handles changes made via input to the widget component.
     */
    async ngOnChanges(changes: SimpleChanges): Promise<void> {
        // allow later changes if certain inputs were changed
        if (
            this.viewInitialized &&
            (changes.displayLimit ||
                changes.editMode ||
                changes.gridIndex ||
                changes.searchInput ||
                changes.searchFilters ||
                changes.swimlaneColor ||
                changes.swimlaneIndex ||
                changes.swimlaneShape ||
                changes.widgetType)
        ) {
            // process incoming changes
            await this.processChanges(changes);
        }
        // nodeId was updated (read widget configuration again)
        if (
            this.viewInitialized &&
            (changes.configOverwrite ||
                (!changes.nodeId?.firstChange &&
                    changes.nodeId?.currentValue !== changes.nodeId?.previousValue))
        ) {
            // update common configuration options as
            this.updateCommonConfigurationOptions();
            // process incoming changes
            await this.processChanges(changes);
            // read widget configuration (again) and set widget values
            await this.readWidgetConfig();
        }
        // special case for customUrl: if defined, set it globally for the widgets
        if (this.customUrl) {
            this.topicPageGlobalService.setCustomUrlFunction(this.customUrl);
        }
        // if a custom URL target is input, register it in the topic page global service
        if (this.customUrlTarget) {
            this.topicPageGlobalService.setCustomUrlTarget(this.customUrlTarget);
        }
    }

    /**
     * Handles the destruction of the widget component.
     */
    ngOnDestroy(): void {
        if (this.widgetComponentRef) {
            this.widgetComponentRef.destroy();
        }
    }

    /**
     * Persists the currently defined config. Saves run one after another; requests arriving while
     * one runs are merged into a single follow-up save of the then current state.
     */
    persistConfig(): Promise<void> {
        this.persistRequested = true;
        if (!this.persistRun) {
            this.persistRun = this.runRequestedPersists();
        }
        return this.persistRun;
    }

    /**
     * Saves the config until no further save was requested in the meantime.
     */
    private async runRequestedPersists(): Promise<void> {
        this.updateInProgress.set(true);
        this.widgetInstance.updateInProgress.set(true);
        try {
            while (this.persistRequested) {
                this.persistRequested = false;
                await this.writeConfig();
            }
        } finally {
            this.persistRun = null;
            this.updateInProgress.set(false);
            this.widgetInstance.updateInProgress.set(false);
        }
    }

    /**
     * Writes the current config to the widget node and applies the stored state, unless a newer
     * local change is about to be saved.
     */
    private async writeConfig(): Promise<void> {
        // outside the editor an AI text is empty until its result arrives, so it has to be awaited
        if (!this.editMode()) {
            await this.aiTextsApplied;
        }
        // retrieve the individual widget config
        let baseConfig: BaseWidgetConfig = this.retrieveBaseWidgetConfig();
        let specificWidgetConfig: WidgetConfig = this.widgetInstance.retrieveWidgetConfig
            ? this.widgetInstance.retrieveWidgetConfig()
            : {};
        let widgetConfig: WidgetConfig = { ...baseConfig, ...specificWidgetConfig };
        // retrieve an AI config object if either the description or the headline contains AI tags;
        // in the editor a text still being generated already holds its prompt
        const aiDescription: string =
            this.descriptionAiGenerated() || this.descriptionLoading() ? this.description : '';
        const aiHeadline: string =
            this.headlineAiGenerated() || this.headlineLoading() ? this.headline : '';
        let keyValue;
        if (this.widgetInstance.retrieveCustomAiKeyValuePairs) {
            keyValue = this.widgetInstance.retrieveCustomAiKeyValuePairs();
        }
        let aiConfig: BapiConfigObject = retrieveBapiConfigObject(
            aiDescription,
            aiHeadline,
            keyValue,
        );
        // persist config by creating new or updating existing node
        this.widgetNode = await this.topicPageHelperService.persistConfig(
            this.configNodeUnavailable ? '' : this.nodeId,
            this.gridIndex,
            this.swimlaneIndex,
            this.pageVariantNode,
            widgetConfig,
            aiConfig,
            this.contextNodeId,
            false,
            false,
        );
        // this is the case for updated nodes
        // as those do already exist, the properties need to be synchronized
        if (this.widgetNode && !this.persistRequested) {
            // retrieve both the widget and the AI config from the node and update the values in the widget
            widgetConfig = retrieveWidgetConfigFromNode(this.widgetNode);
            aiConfig = retrieveAiConfigFromNode(this.widgetNode);
            if (this.widgetInstance.setWidgetValues) {
                const result: void | Promise<void> = this.widgetInstance.setWidgetValues(
                    widgetConfig,
                    aiConfig,
                );
                if (result instanceof Promise) {
                    await result;
                }
            }
            // unchanged prompts keep their generated texts instead of being generated again; the
            // generation is not awaited, so it does not hold back the next save
            if (!this.isAppliedAiConfig(aiConfig)) {
                void this.updateCommonProperties(widgetConfig, aiConfig);
            }
        }
    }

    /**
     * Whether the given AI config matches the one whose texts are currently applied.
     */
    private isAppliedAiConfig(aiConfig: BapiConfigObject): boolean {
        return JSON.stringify(aiConfig ?? {}) === JSON.stringify(this.appliedAiConfig ?? {});
    }

    /**
     * Updates the common properties of the widget (description, headline + mappings).
     * Plain texts are applied right away, AI texts once generated; a failure is only logged.
     */
    updateCommonProperties(widgetConfig: WidgetConfig, aiConfig: BapiConfigObject): Promise<void> {
        this.aiTextsApplied = this.applyCommonProperties(widgetConfig, aiConfig).catch(
            (error: unknown): void => {
                console.error(
                    this.translate.instant('TOPIC_PAGE.WIDGET.GENERIC_WIDGET.ERROR_LOADING_WIDGET'),
                    error,
                );
            },
        );
        return this.aiTextsApplied;
    }

    /**
     * Applies the plain headline and description and generates those stored as prompts in parallel.
     */
    private async applyCommonProperties(
        widgetConfig: WidgetConfig,
        aiConfig: BapiConfigObject,
    ): Promise<void> {
        this.appliedAiConfig = aiConfig;
        // reset the mappings
        this.headlineMapping = null;
        this.descriptionMapping = null;
        const generateWithAi: boolean =
            !!aiConfig && Object.keys(aiConfig).length > 0 && this.aiSupported();
        const headlineFromAi: boolean = generateWithAi && !!aiConfig.headline;
        const descriptionFromAi: boolean = generateWithAi && !!aiConfig.description;
        // outside of the editor the raw prompt is never rendered, so it stays empty until the result
        // arrives; the config holds the whole state, so a text missing from it is empty
        if (headlineFromAi) {
            this.headline = this.editMode() ? retrievePromptFromAiConfig(aiConfig, 'headline') : '';
        } else {
            this.headline = widgetConfig.headline ?? '';
        }
        if (descriptionFromAi) {
            this.description = this.editMode()
                ? retrievePromptFromAiConfig(aiConfig, 'description')
                : '';
        } else {
            this.description = widgetConfig.description ?? '';
        }
        this.headlineAiGenerated.set(false);
        this.descriptionAiGenerated.set(false);
        this.headlineLoading.set(headlineFromAi);
        this.descriptionLoading.set(descriptionFromAi);
        if (!generateWithAi) {
            return;
        }
        if (this.widgetType === WIDGETS.MEDIA_RENDERING) {
            this.widgetComponentRef.setInput('headline', this.headline);
        }
        await Promise.all([
            headlineFromAi ? this.generateCommonText('headline', aiConfig) : null,
            descriptionFromAi ? this.generateCommonText('description', aiConfig) : null,
        ]);
        if (aiConfig !== this.appliedAiConfig) {
            return;
        }
        if (this.widgetType === WIDGETS.MEDIA_RENDERING) {
            this.widgetComponentRef.setInput('headline', this.headline);
        }
        this.updateInProgress.set(false);
        this.widgetInstance.updateInProgress.set(false);
    }

    /**
     * Generates the headline or description from its stored prompt and applies the result,
     * unless a newer config was applied in the meantime.
     */
    private async generateCommonText(
        key: 'headline' | 'description',
        aiConfig: BapiConfigObject,
    ): Promise<void> {
        const config: NodeConfig = {
            type: 'node',
            nodeId: convertNodeRefIntoNodeId(this.nodeId || this.propagatedNodeId),
            configName: key,
        };
        try {
            const promptResponse: CreateChatCompletionResponse =
                await this.aiHelperService.generateFromPrompt(
                    config,
                    this.topicPageHelperService.getSelectedVariables() || {},
                    this.contextNodeId,
                );
            if (aiConfig !== this.appliedAiConfig) {
                return;
            }
            const responseText: string = retrieveResultString(promptResponse);
            const prompt: string = retrievePromptFromAiConfig(aiConfig, key);
            // outside of the editor a prompt without a result stays empty so that its raw text is
            // never rendered
            const text: string = !responseText && !this.editMode() ? '' : prompt;
            if (key === 'headline') {
                this.headline = text;
                if (prompt && responseText) {
                    this.headlineMapping = new PromptToTextMapping(prompt, responseText);
                    this.headlineAiGenerated.set(true);
                }
            } else {
                this.description = text;
                if (responseText) {
                    this.descriptionMapping = new PromptToTextMapping(prompt, responseText);
                    this.descriptionAiGenerated.set(true);
                }
            }
        } finally {
            if (aiConfig === this.appliedAiConfig) {
                if (key === 'headline') {
                    this.headlineLoading.set(false);
                } else {
                    this.descriptionLoading.set(false);
                }
            }
        }
    }

    /**
     * Embeds the widget depending on the selected widget embedding mode.
     */
    async embedWidget(option: WidgetEmbeddingOption): Promise<void> {
        const mode: 'nodeId' | 'configOverwrite' = option.mode;
        const type: 'default' | 'advanced' = option.type;
        // prepare embedding code output
        let embeddingCode: string = '';
        // for standard embedding in LCMS, we only need to copy the web-component tag
        if (type === 'advanced') {
            const baseUrl: string =
                window.location.origin + this.platformLocation.getBaseHrefFromDOM();
            const webComponentBaseHref: string = baseUrl + 'web-components/app/';
            // set API URL for embedding
            embeddingCode +=
                '<script>\n' +
                '    window.__env = {\n' +
                '        EDU_SHARING_API_URL: "' +
                baseUrl +
                'rest"\n' +
                '    };\n' +
                '</script>\n';
            // web-component specific files
            embeddingCode += '<script src="' + webComponentBaseHref + 'polyfills.js"></script>\n';
            embeddingCode +=
                '<script type="module" src="' + webComponentBaseHref + 'main.js"></script>\n';
            embeddingCode +=
                '<link rel="stylesheet" type="text/css" href="' +
                webComponentBaseHref +
                'styles.css" />\n';
        }
        // build es-generic-widget tag dynamically
        embeddingCode += '<edu-sharing-generic-widget';

        // add required attributes
        if (this.contextNodeId) {
            embeddingCode += ` context-node-id="${this.contextNodeId}"`;
        }

        if (this.widgetType) {
            embeddingCode += ` widget-type="${this.widgetType}"`;
        }

        if (mode === 'nodeId') {
            if (this.nodeId) {
                embeddingCode += ` node-id="${this.nodeId}"`;
            } else if (this.propagatedNodeId) {
                embeddingCode += ` propagated-node-id="${this.propagatedNodeId}"`;
            }
        } else {
            // retrieve config overwrite from the widget
            let baseConfig: BaseWidgetConfig = this.retrieveBaseWidgetConfig();
            let specificWidgetConfig: WidgetConfig = this.widgetInstance.retrieveWidgetConfig
                ? this.widgetInstance.retrieveWidgetConfig()
                : {};
            const widgetConfig: WidgetConfig = { ...baseConfig, ...specificWidgetConfig };
            // special actions for potentially AI-generated properties (i.e., headline, description, prompt)
            // those cannot be generated via the configOverwrite, as they are node-dependent
            if (Object.keys(widgetConfig).length) {
                const commonAiProperties: (keyof WidgetConfig)[] = ['headline', 'description'];
                commonAiProperties.forEach((property) => {
                    if (widgetConfig[property]) {
                        if (
                            property === 'headline' &&
                            this.headlineMapping?.text &&
                            this.headlineAiGenerated()
                        ) {
                            widgetConfig[property] = this.headlineMapping.text;
                        }
                        if (
                            property === 'description' &&
                            this.descriptionMapping?.text &&
                            this.descriptionAiGenerated()
                        ) {
                            widgetConfig[property] = this.descriptionMapping.text;
                        }
                    }
                });

                // special case for AI text widget (execute prompt and store result in texts)
                if (
                    'prompt' in widgetConfig &&
                    widgetConfig.prompt &&
                    containsAiTags(widgetConfig.prompt) &&
                    this.aiSupported()
                ) {
                    // as the generation takes place in the widget, we duplicate the function here
                    const defaultConfigId: string = getNodeOrDefaultNodeId(
                        this.defaultNodeId,
                        this.globalWidgetConfigService.defaultAiTextWidgetConfigId,
                    );
                    const config: NodeConfig = {
                        type: 'node',
                        nodeId: convertNodeRefIntoNodeId(this.nodeId || this.propagatedNodeId),
                        configName: 'prompt',
                    };
                    const selectedVariables =
                        this.topicPageHelperService.getSelectedVariables() || {};
                    const promptResponse = await this.aiHelperService.generateFromPrompt(
                        this.nodeId || this.propagatedNodeId ? config : defaultConfigId,
                        selectedVariables,
                        this.contextNodeId,
                    );
                    const resultString: string = retrieveResultString(promptResponse);
                    if (resultString) {
                        // delete the prompt and store a variable for texts instead
                        delete widgetConfig.prompt;
                        if (!widgetConfig.texts) {
                            widgetConfig.texts = [];
                        }
                        // create a new output object
                        const currentUser: string = await this.aiHelperService.getCurrentUser();
                        widgetConfig.texts = [
                            {
                                textValue: {
                                    text: resultString,
                                    updatedAt: Date.now(),
                                    updatedBy: currentUser,
                                },
                            },
                        ];
                    }
                }
                embeddingCode += ` config-overwrite="${JSON.stringify(widgetConfig).replace(
                    /"/g,
                    '&quot;',
                )}"`;
            }
        }

        // add additional widget-specific attributes based on widget type
        if (this.widgetType === WIDGETS.CONTENT_TEASER && this.searchText) {
            embeddingCode += ` search-text="${this.searchText}"`;
        }

        // close the tag
        embeddingCode += `></edu-sharing-generic-widget>`;
        this.clipboard.copy(embeddingCode);
        // inform user about code being copied successfully
        this.toast.show({
            message: 'TOPIC_PAGE.WIDGET.EMBEDDING.CODE_COPIED',
            type: 'info',
            subtype: ToastType.InfoSimple,
        });
    }

    /**
     * Opens a dialog to select between different widget embedding modes.
     */
    async openEmbedWidgetDialog(): Promise<void> {
        this.configureWidgetEmbeddingDialogRef = await this.dialogs.openGenericDialog({
            title: 'TOPIC_PAGE.CONFIG_WIDGET_EMBEDDING.HEADING',
            minWidth: '700px',
            maxWidth: '100%',
            contentTemplate: this.configureWidgetEmbeddingTemplateRef,
            closable: Closable.Casual,
            buttons: [{ label: 'CANCEL', config: { color: 'standard' } }],
        });
    }

    /**
     * Retrieves the base widget config.
     */
    private retrieveBaseWidgetConfig(): BaseWidgetConfig {
        return {
            description: this.description,
            headline: this.headline,
        };
    }

    /**
     * Retrieves an update of the generate with AI flag.
     */
    async onGenerateWithAiChanged(event: GenerateWithAiChangeEvent): Promise<void> {
        if (event.isHeadline) {
            this.headlineAiGenerated.set(event.aiGenerated);
        } else {
            this.descriptionAiGenerated.set(event.aiGenerated);
        }
        this.persistConfigTrigger$.next();
    }

    /**
     * Reacts to es-generic-widget-header (textChange) event by updating the widget config.
     */
    async onHeaderTextChange(event: TextChangeEvent): Promise<void> {
        if (this.widgetInstance) {
            if (event.isHeadline) {
                this.headline = event.text;
                if (this.widgetType === WIDGETS.MEDIA_RENDERING) {
                    this.widgetComponentRef.setInput('headline', this.headline);
                }
            } else {
                this.description = event.text;
            }
            this.persistConfigTrigger$.next();
        }
    }

    /**
     * Reacts to es-editable-text (searchResultsUpdated) event by setting the search results
     * and updating the search input count.
     */
    onSearchResultsUpdated(event: { count: number; type: string }): void {
        this.searchResults.set(event.type, event.count);
        this.updateSearchResultCount$.next();
    }

    /**
     * Handles the update of the generic widget search results.
     */
    updateSearchResults(count: number, type: string): void {
        this.searchResults.set(type, count);
        this.updateSearchResultCount$.next();
    }

    // HELPERS
    /**
     * Helper function to update the common configuration options.
     */
    private updateCommonConfigurationOptions(): void {
        // the embedding option produces a web component tag, so it is only offered
        // when web components are enabled in the repository config
        this.embedConfigurationOption.isVisible = this.webComponentsEnabled;
        this.embedConfigurationOption.icon = 'code';
    }

    /**
     * Helper function to check whether web components are enabled in the repository backend config.
     */
    private async hasWebComponentsSupport(): Promise<boolean> {
        try {
            const config = await firstValueFrom(this.configService.observeBackendConfig());
            return config?.repository?.webComponents?.enabled ?? false;
        } catch (error) {
            console.error(error);
            return false;
        }
    }

    /**
     * Helper function to dynamically load the widget component.
     */
    private async loadWidgetComponent(): Promise<void> {
        if (!this.widgetContainer) {
            console.error(
                this.translate.instant('TOPIC_PAGE.WIDGET.GENERIC_WIDGET.NO_WIDGET_CONTAINER'),
            );
            return;
        }

        // clear existing component
        this.clearExistingComponent();

        try {
            const componentClass = await this.getComponentClass();
            // inject the component into the widget container
            this.widgetComponentRef = this.uiService.injectAngularComponent(
                this.widgetContainer,
                componentClass,
                this.widgetContainerElement.nativeElement,
                {},
                { replace: false },
                this.injector,
            );
            this.widgetInstance = this.widgetComponentRef.instance as WidgetComponentInterface;

            // set input properties
            this.setWidgetInputs();

            // set up output event handlers
            this.setupWidgetOutputs();
        } catch (error) {
            console.error(
                this.translate.instant('TOPIC_PAGE.WIDGET.GENERIC_WIDGET.ERROR_LOADING_WIDGET'),
                error,
            );
            console.error(
                this.translate.instant('TOPIC_PAGE.WIDGET.GENERIC_WIDGET.WIDGET_TYPE'),
                this.widgetType,
            );
            console.error(
                this.translate.instant('TOPIC_PAGE.WIDGET.GENERIC_WIDGET.STACK_TRACE'),
                error.stack,
            );
        } finally {
            // mark as initialized
            this.initialized.set(true);
        }
        // config reading and the pre-/post-load actions may hit the AI backend, which can fail
        // (e.g. unauthorized); the widget is still rendered with whatever content is available
        try {
            // potential pre-processing action
            if (this.widgetInstance.preLoadAction) {
                await this.widgetInstance.preLoadAction();
            }
            // read widget configuration and set widget values
            await this.readWidgetConfig();
            // potential post-processing action
            if (this.widgetInstance.postLoadAction) {
                await this.widgetInstance.postLoadAction();
            }
        } catch (error) {
            console.error(
                this.translate.instant('TOPIC_PAGE.WIDGET.GENERIC_WIDGET.ERROR_LOADING_WIDGET'),
                error,
            );
            this.updateInProgress.set(false);
            this.widgetInstance.updateInProgress.set(false);
            this.widgetInstance.initialized.set(true);
        }
        // make sure to update the i18n labels and visibility of the configuration options
        this.updateCommonConfigurationOptions();
    }

    /**
     * Helper function to read the widget configuration from the node inputs.
     *
     * @param uncached bypasses the short-lived node cache, for a node that was just rewritten
     */
    private async readWidgetConfig(uncached: boolean = false): Promise<void> {
        let widgetConfig: WidgetConfig = {};
        let aiConfig: BapiConfigObject = {};

        if (this.nodeId || this.propagatedNodeId) {
            // an unavailable config node leaves the widget unconfigured
            this.widgetNode = await this.topicPageHelperService.getNodeIfAvailable(
                this.nodeId || this.propagatedNodeId,
                uncached,
            );
            if (this.widgetNode) {
                widgetConfig = retrieveWidgetConfigFromNode(this.widgetNode);
                aiConfig = retrieveAiConfigFromNode(this.widgetNode);
            }
        }
        this.configNodeUnavailable = !!this.nodeId && !this.widgetNode;

        // check if configOverwrite should override the retrieved config
        if (this.configOverwrite) {
            try {
                const parsedConfigOverwrite = JSON.parse(
                    this.configOverwrite,
                ) as Partial<WidgetConfig>;

                // Check if at least one valid value exists in configOverwrite
                const hasValidValues = Object.values(parsedConfigOverwrite).some(
                    (value) => value !== undefined && value !== null,
                );

                if (hasValidValues) {
                    // Merge the configs, with configOverwrite taking precedence
                    widgetConfig = { ...widgetConfig, ...parsedConfigOverwrite };
                }
            } catch (error) {
                console.warn(
                    this.translate.instant(
                        'TOPIC_PAGE.WIDGET.GENERIC_WIDGET.PARSE_OVERWRITE_ERROR',
                    ),
                    error,
                );
            }
        }

        // if at least a widget config or an AI config is defined, set the values in the widget
        try {
            if (
                (widgetConfig && Object.keys(widgetConfig)?.length) ||
                (aiConfig && Object.keys(aiConfig)?.length)
            ) {
                if (this.widgetInstance.setWidgetValues) {
                    const result: void | Promise<void> = this.widgetInstance.setWidgetValues(
                        widgetConfig,
                        aiConfig,
                    );
                    if (result instanceof Promise) {
                        await result;
                    }
                }
                // AI texts are filled in later, they do not hold back the widget content
                void this.updateCommonProperties(widgetConfig, aiConfig);
            }
        } finally {
            // the widget always has to leave its loading state, even if applying the config failed
            this.widgetInstance.initialized.set(true);
        }
    }

    /**
     * Helper function to clear the existing widget component and reset references.
     */
    private clearExistingComponent(): void {
        this.widgetContainer.clear();
        if (this.widgetComponentRef) {
            this.widgetComponentRef.destroy();
            this.widgetComponentRef = null;
            this.widgetInstance = null;
        }
    }

    /**
     * Helper function to dynamically import and return the appropriate component class based on widget type.
     */
    private async getComponentClass(): Promise<any> {
        let componentClass: any;
        componentClass = await this.genericWidgetGlobalService.getCustomWidgetComponent(
            this.widgetType,
        );
        if (componentClass != null) {
            return componentClass;
        }
        switch (this.widgetType) {
            case WIDGETS.AI_TEXT_WIDGET:
                if (this.aiSupported()) {
                    const aiTextWidgetModule = await import(
                        '../ai-text-widget/ai-text-widget.component'
                    );
                    componentClass = aiTextWidgetModule.AiTextWidgetComponent;
                }
                break;
            case WIDGETS.COLLECTION_CHIPS:
                const collectionChipsModule = await import(
                    '../collection-chips/collection-chips.component'
                );
                componentClass = collectionChipsModule.CollectionChipsComponent;
                break;
            case WIDGETS.CONTENT_TEASER:
                const contentTeaserModule = await import(
                    '../content-teaser/content-teaser.component'
                );
                componentClass = contentTeaserModule.ContentTeaserComponent;
                break;
            case WIDGETS.IFRAME_WIDGET:
                const iframeWidgetModule = await import('../iframe-widget/iframe-widget.component');
                componentClass = iframeWidgetModule.IframeWidgetComponent;
                break;

            case WIDGETS.MEDIA_RENDERING:
                if (this.rendering2Supported()) {
                    const mediaRenderingModule = await import(
                        '../media-rendering/media-rendering.component'
                    );
                    componentClass = mediaRenderingModule.MediaRenderingComponent;
                }
                break;
            case WIDGETS.TEXT_WIDGET:
                const textWidgetModule = await import('../text-widget/text-widget.component');
                componentClass = textWidgetModule.TextWidgetComponent;
                break;
            case WIDGETS.TOPICS_COLUMN_BROWSER:
                const topicsColumnBrowserModule = await import(
                    '../topics-column-browser/topics-column-browser.component'
                );
                componentClass = topicsColumnBrowserModule.TopicsColumnBrowserComponent;
                break;
            default:
                componentClass = null;
        }

        if (!componentClass) {
            console.error(this.widgetType + ' not found');
            throw new Error(
                this.translate.instant(
                    'TOPIC_PAGE.WIDGET.GENERIC_WIDGET.WIDGET_NOT_FOUND_IN_MODULE_OR_UNKNOWN',
                    { type: this.widgetType },
                ),
            );
        }

        return componentClass;
    }

    /**
     * Helper function to set the initial inputs of the widget component.
     */
    private setWidgetInputs(): void {
        if (!this.widgetInstance || !this.widgetComponentRef) {
            return;
        }
        // find matching widget type
        const widgetType: string = this.supportedWidgetTypes.includes(this.widgetType)
            ? this.widgetType
            : this.genericWidgetGlobalService.getCustomWidgetMatchingWidgetType(this.widgetType);
        if (!widgetType) {
            return;
        }
        // set common properties
        this.widgetComponentRef.setInput('contextNodeId', this.contextNodeId);
        this.widgetComponentRef.setInput('editMode', this.editMode());
        this.widgetComponentRef.setInput('embedConfigurationOption', this.embedConfigurationOption);
        this.widgetComponentRef.setInput('gridIndex', this.gridIndex);
        this.widgetComponentRef.setInput('pageVariantNode', this.pageVariantNode);
        this.widgetComponentRef.setInput('swimlaneIndex', this.swimlaneIndex);

        // set widget-specific properties
        switch (widgetType) {
            case WIDGETS.AI_TEXT_WIDGET:
                this.widgetComponentRef.setInput('nodeId', this.nodeId);
                this.widgetComponentRef.setInput('propagatedNodeId', this.propagatedNodeId);
                this.widgetComponentRef.setInput('searchInput', this.searchInput());
                this.widgetComponentRef.setInput('selectDimensions', this.selectDimensions);
                break;

            case WIDGETS.COLLECTION_CHIPS:
                this.widgetComponentRef.setInput('displayLimit', this.displayLimit);
                this.widgetComponentRef.setInput('searchInput', this.searchInput());
                break;

            case WIDGETS.CONTENT_TEASER:
                this.widgetComponentRef.setInput('defaultNodeId', this.defaultNodeId);
                this.widgetComponentRef.setInput('nodeId', this.nodeId);
                this.widgetComponentRef.setInput('propagatedNodeId', this.propagatedNodeId);
                this.widgetComponentRef.setInput('searchInput', this.searchInput());
                this.widgetComponentRef.setInput('searchFilters', this.searchFilters());
                this.widgetComponentRef.setInput('searchText', this.searchText);
                this.widgetComponentRef.setInput('swimlaneColor', this.swimlaneColor);
                this.widgetComponentRef.setInput('swimlaneShape', this.swimlaneShape);
                break;

            case WIDGETS.MEDIA_RENDERING:
                this.widgetComponentRef.setInput('headline', this.headline);
                this.widgetComponentRef.setInput('nodeId', this.nodeId);
                this.widgetComponentRef.setInput('searchInput', this.searchInput());
                break;

            case WIDGETS.TOPICS_COLUMN_BROWSER:
                this.widgetComponentRef.setInput('height', this.height);
                this.widgetComponentRef.setInput('sidebarEmbedding', this.sidebarEmbedding);
                break;

            // default break for unknown widget types and widget types without additional inputs
            // e.g., iframe-widget and text-widget
            default:
                break;
        }
    }

    /**
     * Helper function to set up output event handlers for the widget component.
     */
    private setupWidgetOutputs(): void {
        if (!this.widgetComponentRef) return;

        const instance = this.widgetComponentRef.instance;

        // set up common outputs
        instance.configChanged?.subscribe(() => this.persistConfig());
        instance.embedWidgetClicked?.subscribe(() => this.openEmbedWidgetDialog());

        // set up widget-specific outputs
        instance.itemClickedEvent?.subscribe((node: Node) => this.itemClickedEvent.emit(node));
        instance.internalSearchResultCountChanged?.subscribe((count: number) => {
            this.updateSearchResults(count, 'internal');
        });
        instance.visibleNodesChanged?.subscribe((nodes: Node[] = []) => {
            this.updateSearchResults(nodes.length, 'nodes');
            this.visibleNodesChanged.emit(nodes);
        });
        instance.totalSearchResultCountChanged?.subscribe((count: number) => {
            this.totalSearchResultCountChanged.emit(count);
        });
    }

    /**
     * Helper function to process changes made to the widget component.
     */
    private async processChanges(changes: SimpleChanges): Promise<void> {
        if (this.widgetInstance && this.widgetComponentRef) {
            // update inputs
            Object.keys(changes).forEach((key) => {
                if (key in this.widgetComponentRef!.instance) {
                    this.widgetComponentRef.setInput(key, changes[key].currentValue);
                }
            });
        }
    }

    protected readonly WIDGETS = WIDGETS;
    private readonly supportedWidgetTypes: string[] = WIDGET_TYPE_OPTIONS.map(
        (option) => option.value,
    );
}
