import {
    ChangeDetectionStrategy,
    Component,
    computed,
    ElementRef,
    HostBinding,
    Injector,
    Input,
    OnChanges,
    OnDestroy,
    OnInit,
    signal,
    SimpleChanges,
    ViewChild,
    inject,
} from '@angular/core';
import { TranslateService } from '@ngx-translate/core';
import { MatRipple } from '@angular/material/core';
import { filter, first, map, takeUntil } from 'rxjs/operators';
import { MdsValue, MdsWidget, Node, RestConstants, Suggestion } from 'ngx-edu-sharing-api';
import { UIConstants } from '../../util/ui-constants';
import { UIService } from '../../services/ui.service';
import { ViewInstanceService } from '../view-instance.service';
import { RestHelper } from '../../util/rest-helper';
import { BehaviorSubject, of, Subject } from 'rxjs';
import { MdsViewerService } from '../mds-viewer.service';
import { Values } from '../../services/search-helper.service';
import { NodeHelperService } from '../../services/node-helper.service';
import {
    MdsEditorInstanceServiceAbstract,
    MdsExtendedValue,
} from '../mds-editor-instance-service.abstract';
import { animate, group, state, style, transition, trigger } from '@angular/animations';
import { UIAnimation } from '../../util/ui-animation';
import { VCard } from '../../util/VCard';
import { VCardNamePipe } from '../../pipes/vcard-name.pipe';
import { SafeHtmlPipe } from '../../pipes/safe-html.pipe';
import {
    CONTENT_LANGUAGE_PROPERTY,
    getContentLanguage,
} from '../../pipes/node-content-language.pipe';

export interface VCardEntry {
    name: string;
    /** icon name (esIcon) representing the vcard type: person or organization */
    icon: string;
    /** main link (url or mailto:), depending on the widget's link definition */
    link: string | null;
    /** persistent identifier link (ORCID/GND/ROR/Wikidata) */
    persistentId: string | null;
}

export enum MdsType {
    Io = 'io',
    IoBulk = 'io_bulk',
    Map = 'map',
    MapRef = 'map_ref',
    IoChildObject = 'io_childobject',
    Collection = 'collection',
    ToolDefinition = 'tool_definition',
    ToolInstance = 'tool_instance',
    SavedSearch = 'saved_search',
}

export interface MdsValueList {
    values: Suggestion[];
}
export abstract class MdsViewerWidget {
    definition: MdsWidget;
    focusTrigger: Subject<void>;
    readonly meetsDynamicCondition = new BehaviorSubject<boolean>(true);
    abstract getInitalValuesAsync(): Promise<InitialValues>;
    abstract getInitialDisplayValues(): BehaviorSubject<MdsValueList>;
}
export enum MdsWidgetType {
    Text = 'text',
    Number = 'number',
    Email = 'email',
    Date = 'date',
    Month = 'month',
    Color = 'color',
    Textarea = 'textarea',
    TinyMCE = 'tinyMCE',
    VCard = 'vcard',
    Checkbox = 'checkbox',
    RadioHorizontal = 'radioHorizontal',
    RadioVertical = 'radioVertical',
    CheckboxHorizontal = 'checkboxHorizontal',
    CheckboxVertical = 'checkboxVertical',
    MultiValueBadges = 'multivalueBadges',
    MultiValueFixedBadges = 'multivalueFixedBadges',
    MultiValueSuggestBadges = 'multivalueSuggestBadges',
    MultiValueAuthorityBadges = 'multivalueAuthorityBadges',
    MultiValueButtons = 'multivalueButtons',
    Nodefilter = 'nodefilter',
    CollectionTree = 'collectionTree',
    Singleoption = 'singleoption',
    Slider = 'slider',
    Range = 'range',
    Duration = 'duration',
    SingleValueTree = 'singlevalueTree',
    SingleValueSuggestBadges = 'singlevalueSuggestBadges',
    MultiValueTree = 'multivalueTree',
    DefaultValue = 'defaultvalue',
    FacetList = 'facetList',
    Toggle = 'toggle',
}

export interface InitialValues {
    /** Values that are initially present in all nodes. */
    readonly jointValues: string[];
    /**
     * extended values as (may) provided via currentValues
     * Might be null (and will be null in node context)
     */
    readonly extendedValues?: MdsExtendedValue;
    /**
     * Values that are initially present in some but not all nodes.
     *
     * Can be null but will never be set to an empty array.
     */
    readonly individualValues?: string[];
}
export enum ValueType {
    String,
    MultiValue,
    Range,
}

@Component({
    selector: 'es-mds-widget',
    templateUrl: 'mds-widget.component.html',
    styleUrls: ['mds-widget.component.scss'],
    changeDetection: ChangeDetectionStrategy.Default,
    standalone: false,
    animations: [
        trigger('showHideExtended', [
            state(
                'hidden',
                style({
                    height: '0px',
                    margin: '0px',
                    opacity: '0',
                    visibility: 'hidden',
                    overflow: 'hidden', // Needed for transition only
                }),
            ),
            transition('hidden => shown', [
                group([
                    // Animate hight, margin, and opacity to original values
                    animate(UIAnimation.ANIMATION_TIME_FAST),
                    // Keep `overflow: hidden` until the widget is fully expanded
                    animate(UIAnimation.ANIMATION_TIME_FAST, style({ overflow: 'hidden' })),
                ]),
            ]),
            transition('shown => hidden', [
                // Set `overflow: hidden` at the beginning of the animation
                style({ overflow: 'hidden' }),
                // Animate to 'hidden' style
                animate('.2s'),
            ]),
        ]),
    ],
})
export class MdsWidgetComponent implements OnInit, OnDestroy, OnChanges {
    mdsEditorInstance = inject(MdsEditorInstanceServiceAbstract, { optional: true });
    translate = inject(TranslateService);
    private ui = inject(UIService);
    private viewInstance = inject(ViewInstanceService);
    private mdsViewerService = inject(MdsViewerService);
    private injector = inject(Injector);
    private nodeHelper = inject(NodeHelperService);

    readonly ROUTER_PREFIX = UIConstants.ROUTER_PREFIX;
    readonly focusTrigger = new Subject<void>();
    readonly destroyed$ = new Subject<void>();
    private static readonly inlineEditing: MdsWidgetType[] = [
        MdsWidgetType.Text,
        MdsWidgetType.Number,
        MdsWidgetType.Date,
        MdsWidgetType.Email,
        MdsWidgetType.Textarea,
        MdsWidgetType.Singleoption,
        MdsWidgetType.SingleValueTree,
        MdsWidgetType.SingleValueSuggestBadges,
        MdsWidgetType.MultiValueBadges,
        MdsWidgetType.MultiValueFixedBadges,
        MdsWidgetType.MultiValueSuggestBadges,
        MdsWidgetType.MultiValueTree,
        MdsWidgetType.MultiValueButtons,
    ];

    readonly valueType = ValueType.String;
    private isHidden = false;

    @HostBinding('@showHideExtended') get showHideExtendedState(): string {
        return this.isHidden ? 'hidden' : 'shown';
    }

    @Input() widget: MdsViewerWidget;
    @Input() showCaption = true;
    /**
     * allow inline editing
     */
    @Input() inlineEditing: 'auto' | 'always' = 'auto';
    @Input() definition: MdsWidget;
    // use any instead of MdsEditorViewComponent cause of external type
    @Input() view: any;

    @ViewChild('editWrapper') editWrapper: ElementRef;
    @ViewChild(MatRipple) matRipple: MatRipple;
    /** tags kept for html widgets (tinyMCE): the defaults plus the headings of its toolbar */
    readonly HTML_ALLOWED_TAGS = [...SafeHtmlPipe.DEFAULT_ALLOWED_TAGS, 'h1', 'h2', 'h3', 'h4'];
    basicType = signal<string>(null);
    rawValue: { path: MdsValue[]; id: string }[];

    isEmpty = computed(() => {
        if (this.basicType() === 'license') {
            return false;
        }
        return this.value()?.every((v) => !v) || this.value()?.length === 0 || !this.value();
    });
    license$ = new BehaviorSubject<{ name: string; icon: string }>(null);

    /**
     * Structured vcard values with resolved links, mirroring the backend
     * MetadataTemplateRenderer: a main link (url/email) plus a persistent-id
     * link (ORCID/GND/ROR/Wikidata).
     */
    vcardEntries = computed<VCardEntry[]>(() => {
        if (this.basicType() !== 'vcard') {
            return [];
        }
        const linkType = this.getDefinition().link;
        return (this.value() ?? []).filter(Boolean).map((v) => {
            const vcard = new VCard(v);
            let link: string | null = null;
            if (linkType === 'email') {
                link = vcard.email ? 'mailto:' + vcard.email : null;
            } else if (!linkType) {
                link = vcard.url || null;
                if (link && !link.includes('://')) {
                    link = 'http://' + link;
                }
            }
            return {
                name: new VCardNamePipe().transform(v),
                icon: vcard.getType() === VCard.TYPE_ORG ? 'domain' : 'person',
                link,
                persistentId: vcard.orcid || vcard.gnduri || vcard.ror || vcard.wikidata || null,
            };
        });
    });

    get headingLevel() {
        return this.viewInstance.headingLevel;
    }

    value = signal<string[]>(undefined);
    private temporaryValue: string[] = undefined;
    /**
     * `lang` of the displayed value: the node's content language, only for title and
     * description (other values like keywords or vocabularies follow the page language).
     * Re-evaluated whenever the displayed value is set, as the node values are not a signal.
     */
    readonly contentLang = computed(() => {
        this.value();
        if (
            ![RestConstants.LOM_PROP_TITLE, 'cclom:general_description'].includes(
                this.getDefinition()?.id,
            )
        ) {
            return null;
        }
        return getContentLanguage(this.getNodeValues()?.[CONTENT_LANGUAGE_PROPERTY]);
    });

    ngOnDestroy(): void {
        this.destroyed$.next();
        this.destroyed$.complete();
    }
    async ngOnChanges(changes: SimpleChanges) {
        this.value.set(await this.getNodeValue());
    }

    async ngOnInit() {
        this.widget.focusTrigger?.pipe(takeUntil(this.destroyed$)).subscribe(async () => {
            await this.focus();
            this.startEdit();
        });
        this.widget.meetsDynamicCondition
            .pipe(takeUntil(this.destroyed$))
            .subscribe((meets) => (this.isHidden = !meets));
        this.value.set(await this.getNodeValue());
        this.widget
            .getInitialDisplayValues()
            .pipe(filter((v: MdsValueList) => !!v?.values))
            .subscribe(async (value: MdsValueList) => {
                this.value.set(value.values.map((v) => v.displayString));
            });
        this.basicType.set(
            MdsViewerService.getBasicType(
                this.getDefinition(),
                this.viewInstance.treeDisplay === 'flat',
            ),
        );
        this.rawValue = await this.getRawValue().toPromise();
    }

    getDefinition(): MdsWidget {
        return this.widget?.definition || this.definition;
    }

    supportsInlineEditing() {
        return MdsWidgetComponent.inlineEditing.includes(
            this.widget?.definition.type as MdsWidgetType,
        );
    }
    private getNodeValues() {
        if (this.mdsEditorInstance) {
            return (
                (this.mdsEditorInstance.values$.value as Values) ||
                this.mdsEditorInstance.nodes$.value.map((n: Node) => n.properties)?.[0]
            );
        } else {
            return this.mdsViewerService.values$.value;
        }
    }
    private async getNodeValue() {
        if (this.temporaryValue !== undefined) {
            return this.getValue(this.temporaryValue);
        }
        const id = this.getDefinition().id;
        const values = this.getNodeValues();
        if (
            MdsViewerService.getBasicType(
                this.getDefinition(),
                this.viewInstance.treeDisplay === 'flat',
            ) === 'license'
        ) {
            this.license$.next({
                icon: await this.nodeHelper.getLicenseIcon({
                    properties: this.getNodeValues(),
                } as Node),
                name: this.nodeHelper.getLicenseName({ properties: this.getNodeValues() } as Node),
            });
        }
        if (this.getDefinition().type === 'range') {
            if (values) {
                return [values[id + '_from']?.[0], values[id + '_to']?.[0]];
            }
            return null;
        } else if (values?.[id]) {
            // support on the fly changes+updates of the values
            return this.getValue(values[id]);
        } else if ((await this.widget.getInitalValuesAsync())?.jointValues) {
            return (await this.widget.getInitalValuesAsync()).jointValues;
        } else {
            return null;
        }
    }

    getValue(data: string[]) {
        let value = data;
        if (!value || value.every((v) => !v)) {
            return null;
        }

        if (this.getDefinition().values) {
            const mapping = this.widget.definition.values
                .filter((v: any) => data.filter((d) => d === v.id).length > 0)
                .map((v: any) => v.caption);
            if (mapping) {
                return mapping;
            }
        }

        return data;
    }

    /**
     * Resolves the widget's link definition to a real anchor href/target so the
     * value can be rendered as an `<a>`. Rendering a native anchor (instead of a
     * div with a JS click handler) keeps the text selectable with the mouse and
     * supports middle-click / "open in new tab" / copy-link.
     */
    linkHref(): { href: string; target: string | null } | null {
        const link = this.getDefinition().link;
        // vcard values render their own per-entry anchors (see template) — do not
        // wrap the whole block in an anchor, that would nest <a> elements.
        if (!link || this.basicType() === 'vcard') {
            return null;
        }
        const value = this.mdsViewerService.getFormattedValue(
            this.value(),
            this.getDefinition(),
            'text',
        )[0];
        if (!value) {
            return null;
        }
        if (link === '_BLANK') {
            return { href: value, target: '_blank' };
        } else if (link === '_SELF') {
            return { href: value, target: null };
        } else if (link === 'email') {
            return { href: 'mailto:' + value, target: null };
        }
        console.warn('Unsupported link type ' + link);
        return null;
    }

    /**
     * Single-choice widgets (e.g. `singleoption`) are rendered as plain text by default. If they
     * are `isSearchable`, they are rendered like the flat `array` entries instead, so that the
     * value links to a search for it.
     */
    isSearchableOption(): boolean {
        return (
            !!this.widget?.definition.isSearchable &&
            [
                MdsWidgetType.Singleoption,
                MdsWidgetType.RadioVertical,
                MdsWidgetType.RadioHorizontal,
            ].includes(this.widget.definition.type as MdsWidgetType)
        );
    }

    /**
     * Entries for the flat (`array`) rendering: the displayed caption plus the raw value id.
     *
     * The id is required to build a search link for `isSearchable` widgets and is only
     * available via `rawValue`, i.e. when an editor instance with nodes exists. It is left
     * empty otherwise (pure viewer without nodes, or values coming from
     * `getInitialDisplayValues`), in which case the entry renders as plain text.
     *
     * Further fields (`icon`, `url`, `description`) are taken from the matching valuespace key.
     */
    arrayEntries(): MdsValue[] {
        const values = this.value() ?? [];
        // only trust rawValue when it lines up with the displayed values
        const raw = this.rawValue?.length === values.length ? this.rawValue : null;
        return values.map((caption, i) => {
            const id = raw?.[i]?.id ?? '';
            // keep the raw id (not the key's id): an id enables the search link, which
            // requires an editor instance
            const entry: MdsValue = { ...this.findValuespaceKey(id, caption), id, caption };
            return entry;
        });
    }

    /**
     * Looks up the valuespace key for a displayed value, by id if known, otherwise by caption
     * (values from `getInitialDisplayValues` only carry the caption).
     */
    private findValuespaceKey(id: string, caption: string): MdsValue | undefined {
        const values = this.getDefinition()?.values;
        return (
            (id ? values?.find((v) => v.id === id) : undefined) ??
            values?.find((v) => v.caption === caption)
        );
    }

    /**
     * A valuespace `icon` attribute is either an image (absolute url or a file path relative to
     * `assets/images/`, i.e. containing a `/` or a file extension) or an icon glyph name
     * (e.g. `biotech`), mirroring the backend MetadataTemplateRenderer.
     */
    isIconImage(icon: string | undefined): boolean {
        return !!icon && (/^https?:\/\//.test(icon) || /[/.]/.test(icon));
    }

    /**
     * Resolves a valuespace `icon` image like the backend MetadataTemplateRenderer:
     * absolute urls are used as is, everything else is relative to `assets/images/`.
     */
    getIconUrl(icon: string | undefined): string | undefined {
        if (!icon) {
            return undefined;
        }
        return /^https?:\/\//.test(icon) ? icon : 'assets/images/' + icon;
    }

    formatValue(): string[] {
        return this.mdsViewerService.getFormattedValue(
            this.value(),
            this.widget.definition,
            MdsViewerService.getBasicType(
                this.widget.definition,
                this.viewInstance.treeDisplay === 'flat',
            ),
        );
    }

    // instance: MdsEditorWidgetBase
    async finishEdit(instance: any, store = false) {
        if (store) {
            await this.mdsEditorInstance.saveWidgetValue(instance.widget);
        }
        this.temporaryValue = instance.widget.getValue();
        this.value.set(await this.getNodeValue());
        this.editWrapper.nativeElement.children[0].innerHTML = null;
        await this.mdsEditorInstance.fetchDisplayValues(this.widget, this.value());
    }

    isEditable() {
        if (!this.mdsEditorInstance) {
            return false;
        }
        if (this.inlineEditing === 'always') {
            return this.supportsInlineEditing();
        }
        const nodes = this.mdsEditorInstance.nodes$.value;
        return (
            this.mdsEditorInstance.editorMode === 'inline' &&
            this.widget.definition.interactionType === 'Input' &&
            nodes?.length === 1 &&
            RestHelper.hasAccessPermission(nodes[0], RestConstants.ACCESS_WRITE) &&
            this.supportsInlineEditing()
        );
    }

    async focus() {
        // this.matRipple.launch({});
        await this.ui.scrollSmoothElementToChild(this.editWrapper.nativeElement);
        this.matRipple.launch({});
        //const result = await this.view.injectEditField(this, this.editWrapper.nativeElement.children[0]);
        //await this.ui.scrollSmoothElementToChild(result.htmlElement);
    }

    /**
     * return the path for a given value in a tree
     */
    private getPath(v: string) {
        if (!this.getDefinition().values) {
            return [
                {
                    id: v,
                    caption: v,
                },
            ];
        }
        const path: MdsValue[] = [];
        let pointer: string = v;
        for (let i = 0; i < 100; i++) {
            const mapped = this.getDefinition().values.find((w) => w.id === pointer);
            if (mapped) {
                path.push(mapped);
                pointer = mapped.parent;
            } else {
                break;
            }
        }
        return path.reverse();
    }

    /**
     * fetch the raw node value
     * Note: Will not work in a bulk state!
     */
    private getRawValue() {
        return (
            this.mdsEditorInstance?.nodes$.pipe(
                first(),
                map((v: Node[]) =>
                    (v?.[0]?.properties[this.widget.definition.id] as string[])?.map((id) => {
                        return {
                            id,
                            path: this.getPath(id),
                        };
                    }),
                ),
            ) || of(null)
        );
    }

    getSearchParams(key: MdsValue) {
        const params: any = {};
        const mds: { [key: string]: string[] } = {};
        mds[this.widget.definition.id] = [key.id];
        params.mds = this.mdsEditorInstance.mdsId;
        params.sidenav = true;
        params.repo = this.mdsEditorInstance.nodes$.value?.[0].ref.repo;
        params.filters = JSON.stringify(mds);
        return params;
    }

    startEdit(event?: MouseEvent) {
        event?.stopPropagation();
        void this.view.injectEditField(this, this.editWrapper.nativeElement.children[0]);
    }
}
