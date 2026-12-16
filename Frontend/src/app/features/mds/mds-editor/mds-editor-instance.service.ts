import {
    ElementRef,
    EventEmitter,
    inject,
    Injectable,
    Injector,
    NgZone,
    OnDestroy,
    TemplateRef,
    Type,
    ViewContainerRef,
} from '@angular/core';
import {
    AboutService,
    AuthenticationService,
    ConfigService,
    DEFAULT,
    FacetsDict,
    FeaturesHelperService,
    HOME_REPOSITORY,
    LoginInfo,
    MdsService,
    MdsViewRelation,
    NetworkService,
    Node,
    NodeSuggestionResponseDto,
    Suggestion,
    SuggestionResponseDto,
    SuggestionStatus,
    SuggestionsV1Service,
} from 'ngx-edu-sharing-api';
import {
    BehaviorSubject,
    combineLatest,
    EMPTY,
    firstValueFrom,
    from,
    Observable,
    of,
    ReplaySubject,
    Subject,
    zip,
} from 'rxjs';
import {
    debounceTime,
    distinctUntilChanged,
    filter,
    first,
    map,
    shareReplay,
    skip,
    startWith,
    switchMap,
    take,
    takeUntil,
    tap,
} from 'rxjs/operators';
import {
    ConfigurationHelper,
    ConfigurationService,
    RestConnectorService,
    RestConstants,
    RestMdsService,
} from '../../../core-module/core.module';
import {
    BulkBehavior,
    BulkMode,
    EditorBulkMode,
    EditorMode,
    EditorType,
    GeneralWidget,
    InputStatus,
    MdsDefinition,
    MdsGroup,
    MdsView,
    MdsWidget,
    MdsWidgetCondition,
    MdsWidgetValue,
    NativeWidget,
    NativeWidgetType,
    RequiredMode,
    UserPresentableError,
    Values,
} from '../types/types';
import { MdsEditorCommonService } from './mds-editor-common.service';
import {
    MdsEditorViewComponent,
    NativeWidgetComponent,
} from './mds-editor-view/mds-editor-view.component';
import { nativeWidgetEmptyCheckers } from './util/native-widget-completion';
import { parseAttributes } from './util/parse-attributes';
import { MdsEditorWidgetVersionComponent } from './widgets/mds-editor-widget-version/mds-editor-widget-version.component';
import { Helper } from '../../../core-module/rest/helper';
import { MdsEditorWidgetCore } from './mds-editor-widget-core.directive';
import { MdsWidgetTree } from './widgets/mds-editor-widget-tree/tree';
import {
    COLLECTION_TREE_PRIMARY_PROPERTY,
    getCollectionTreeSearchProperty,
    readCollectionTreeValues,
} from './widgets/mds-editor-widget-tree/collection-tree/collection-tree-config';
import { MdsEditorWidgetBase } from './widgets/mds-editor-widget-base';
import { MdsEditorWidgetErrorComponent } from './widgets/mds-editor-widget-error/mds-editor-widget-error.component';
import {
    InitialValues,
    MdsEditorInstanceServiceAbstract,
    MdsExtendedValue,
    MdsExtendedValueData,
    MdsExtendedValues,
    MdsValueList,
    MdsViewerWidget,
    MdsWidgetType,
    replaceElementWithDiv,
    SearchHelperService,
    UIService,
} from 'ngx-edu-sharing-ui';
import { mapExtendedValues } from './mds-editor-wrapper/extended-values-mapper';

export interface CompletionStatusField {
    /** Undefined for native widgets (e.g. `author`) that contribute to completion. */
    widget?: Widget;
    isCompleted: boolean;
}
interface NativeWidgetCompletion {
    /** `mandatory` / `mandatoryForPublish` if the native widget is required, else null/undefined. */
    isRequired: MdsWidget['isRequired'] | null;
    isEmpty: boolean;
}
export interface CompletionStatusEntry {
    completed: number;
    total: number;
    fields?: CompletionStatusField[];
}
export interface MdsState {
    widgets: { [key in string]: any };
}

export type Widget = InstanceType<typeof MdsEditorInstanceService.Widget>;
export type WidgetLocation = { id: string; ref: ElementRef<any> };
export type CompletionStatus = { [key in RequiredMode]: CompletionStatusEntry };

export class UnauthoritzedException implements Error {
    message: string;
    name: string;
}

/**
 * Manages state for an MDS editor instance.
 *
 * Do _not_ use in legacy `<mds>` component.
 */
@Injectable()
export class MdsEditorInstanceService
    extends MdsEditorInstanceServiceAbstract
    implements OnDestroy
{
    private mdsEditorCommonService = inject(MdsEditorCommonService);
    private mdsService = inject(MdsService);
    private aboutService = inject(AboutService);
    private injector = inject(Injector);
    private containerRef = inject(ViewContainerRef, { optional: true });
    private ngZone = inject(NgZone);
    private restMdsService = inject(RestMdsService);
    private configService = inject(ConfigurationService);
    private uiService = inject(UIService);
    private authenticationService = inject(AuthenticationService);
    private featuresHelperService = inject(FeaturesHelperService);
    searchHelperService = inject(SearchHelperService);
    private suggestionsService = inject(SuggestionsV1Service);
    private restConnector = inject(RestConnectorService);
    private config = inject(ConfigService);
    private networkService = inject(NetworkService);

    /** id of the group built from `customWidgetIds` instead of an mds group */
    static readonly CUSTOM_GROUP_ID = '_custom_widgets';
    /** widgets of the custom group (set before init, see MdsEditorWrapperComponent.widgetIds) */
    customWidgetIds: string[] | null = null;
    /** all widgets optional (set before init, see MdsEditorWrapperComponent.ignoreRequired) */
    ignoreRequired = false;
    /**
     * rendered by the host under every widget, with the widget id as `$implicit` (see
     * MdsEditorWrapperComponent.widgetFooter)
     */
    widgetFooter: TemplateRef<{ $implicit: string }> | null = null;

    static Widget = class implements GeneralWidget, MdsViewerWidget {
        readonly addValue = new EventEmitter<MdsWidgetValue>();
        readonly status = new BehaviorSubject<InputStatus>(null);
        readonly focusTrigger = new Subject<void>();
        readonly meetsDynamicCondition = new BehaviorSubject<boolean>(true);
        readonly setValueExternal = new Subject<string[]>();
        /** Whether a `collectionTree` widget matches material of sub-collections of its picks. */
        readonly includeSubcollections = new BehaviorSubject<boolean>(true);
        private hasUnsavedDefault: boolean; // fixed after `ready`
        private initialValues: InitialValues;
        private initialDisplayValues = new BehaviorSubject<MdsValueList>(null);
        private readonly value$ = new BehaviorSubject<string[]>(null);
        private readonly extendedValue$ = new BehaviorSubject<MdsExtendedValue>({});
        private isDirty = false;
        private suggestionsChanged = false;
        /**
         * Values that are shown as indeterminate to the user and will not be overwritten when
         * saving.
         */
        private indeterminateValues?: string[];
        /**
         * Whether the widget has unsaved changes.
         *
         * Also emits every time the widget value changes.
         */
        private hasChanged = new BehaviorSubject(false);
        private readonly bulkMode = new BehaviorSubject<BulkMode>(null); // only when `isBulk`
        private showMissingRequiredFunction: (shouldScrollIntoView: boolean) => boolean;
        private readonly ready = new Subject<void>();
        readonly initialValuesSubject = new BehaviorSubject<InitialValues>(null);
        protected readonly suggestionValuesSubject = new BehaviorSubject<SuggestionResponseDto[]>(
            null,
        );

        /**
         * An observable of the values that are common between all nodes if the property was to be
         * saved now.
         */
        private readonly jointProperty = combineLatest([this.ready, this.hasChanged]).pipe(
            map(() => this.getJointProperty()),
            shareReplay(1),
        );
        private _internalError: string;

        constructor(
            private mdsEditorInstanceService: MdsEditorInstanceService,
            private _definition: MdsWidget,
            public readonly viewId: string,
            public readonly repositoryId: string,
            public readonly relation: MdsViewRelation = null,
            public readonly variables: { [key: string]: string } = null,
        ) {
            // deep copy to prevent persistence from inline overrides
            // the tree element is recursive and might not be serializable, remove it (will be rebuild later)
            delete (this._definition as MdsWidgetTree).tree;
            this._definition = Helper.deepCopy(this._definition);
            void this.replaceVariables();
            combineLatest([this.value$, this.bulkMode, this.ready])
                .pipe(
                    map(([value, bulkMode]) => {
                        switch (bulkMode) {
                            case 'no-change':
                                return false;
                            case 'replace':
                            case 'append':
                            case null:
                                return (
                                    !!this.initialValues.individualValues ||
                                    !arrayIsEqual(
                                        mapExtendedValues(value),
                                        this.initialValues.jointValues,
                                    )
                                );
                        }
                    }),
                )
                .subscribe(this.hasChanged);
        }

        get definition() {
            return this._definition;
        }

        /**
         * Checks a dynamic property condition of another widget against the property of this
         * widget.
         *
         * @param condition must satisfy `condition.type === 'PROPERTY'` and `condition.dynamic ===
         * true`
         */
        checkPropertyCondition(condition: MdsWidgetCondition): Observable<boolean> {
            const pattern = condition.pattern ? new RegExp(`^(?:${condition.pattern})$`) : null;
            return this.jointProperty.pipe(
                map((jointProperty) => {
                    jointProperty = this.getJointProperty();
                    if (pattern) {
                        return (
                            jointProperty &&
                            jointProperty.some((property) => pattern.test(property))
                        );
                    } else {
                        return jointProperty?.[0]?.length >= 1;
                    }
                }),
                map((result) => {
                    return result !== condition.negate;
                }),
            );
        }

        private getJointProperty(): string[] {
            const changedValues = this.mdsEditorInstanceService.getNewPropertyValue(
                this,
                this.initialValues.jointValues,
            );
            return this.mapParentValues(changedValues ?? this.initialValues.jointValues);
        }
        isMultivalue(): boolean {
            return [
                'vcard',
                'checkboxHorizontal',
                'checkboxVertical',
                'multivalueTree',
                'multivalueBadges',
                'multivalueFixedBadges',
                'multivalueSuggestBadges',
                'multivalueGroup',
                'multioption',
                'multivalueCombined',
            ].includes(this.definition?.type);
        }
        /**
         * replace variables from client.config inside parameters of the widget
         */
        private async replaceVariables() {
            if (this.variables != null) {
                for (const field of ['caption', 'placeholder', 'icon', 'defaultvalue']) {
                    (this.definition as any)[field] = this.replaceVariableString(
                        (this.definition as any)[field],
                    );
                }
            }
        }

        private replaceVariableString(
            str: string,
            variables: { [key: string]: string } = this.variables,
        ) {
            if (!str || !str.match('\\${.+}')) {
                return str;
            }
            for (const key in variables) {
                if ('${' + key + '}' === str) {
                    return variables[key];
                }
            }
            console.warn(
                'mds declared variable ' +
                    str +
                    ', but it was not found in the config variables. List of known variables below',
            );
            console.warn(variables);
            return str;
        }

        initWithNodes(nodes: Node[]): void {
            const nodeValues = nodes.map((node) => this.readNodeValue(node, this.definition));
            if (nodeValues.every((nodeValue) => nodeValue === undefined)) {
                const defaultValue =
                    this.getDefaultValue() !== null ? [this.getDefaultValue()] : [];
                this.initialValues = { jointValues: defaultValue };
                this.hasUnsavedDefault = defaultValue.length > 0;
            } else {
                this.initialValues = this.calculateInitialValues(nodeValues as string[][]);
            }
            // Set initial values, so the initial completion status is calculated correctly.
            this.value$.next([...this.initialValues.jointValues]);
            if (
                (this.mdsEditorInstanceService.editorBulkMode?.isBulk ||
                    this.mdsEditorInstanceService.getIsBulk(nodes)) &&
                this.bulkMode.value !== 'replace' &&
                this.bulkMode.value !== 'append'
            ) {
                this.bulkMode.next('no-change');
            }
            this.initialValuesSubject.next(this.initialValues);
            if (nodes?.length === 1) {
                this.updateSuggestions();
                this.mdsEditorInstanceService.suggestionMetadata$
                    .pipe(takeUntil(this.mdsEditorInstanceService.destroyed$))
                    .subscribe(() => this.updateSuggestions());
            }
            this.ready.next();
            this.ready.complete();
        }
        private updateSuggestions() {
            this.suggestionValuesSubject.next(
                this.mdsEditorInstanceService.suggestionMetadata$.value?.[0].suggestions[
                    this.definition.id
                ],
            );
        }
        initWithValues(values?: MdsExtendedValues): void {
            if (this.relation === 'suggestions') {
                this.initialValues = { jointValues: [] };
            } else {
                let value = values?.[this.definition.id];
                if (this.definition.type === MdsWidgetType.CollectionTree) {
                    const stored = readCollectionTreeValues(
                        this.definition.id,
                        values,
                        this.primaryCollectionHasOwnWidget(),
                    );
                    value = stored.value;
                    this.includeSubcollections.next(stored.includeSubcollections);
                }
                this.initialValues = {
                    jointValues:
                        (mapExtendedValues(value) as string[]) ||
                        (this.getDefaultValue() !== null ? [this.getDefaultValue()] : []),
                    extendedValues: !Array.isArray(value) ? (value as MdsExtendedValue) : null,
                };
            }
            // Set initial values, so the initial completion status is calculated correctly.
            this.value$.next([...this.initialValues.jointValues]);
            this.extendedValue$.next(this.initialValues.extendedValues || {});
            this.initialValuesSubject.next(this.initialValues);
            this.ready.next();
            this.ready.complete();
        }

        /**
         *  @deprecated
         *  prefer to subscribe the initialValuesSubject instead, because the initial values might
         *  or use await getInitalValuesAsync
         *  not be ready when the widget gets loaded
         * */
        getInitialValues(): InitialValues {
            return this.initialValues;
        }
        getShowAiSuggestions() {
            return combineLatest([
                this.mdsEditorInstanceService.showAiSuggestions,
                this.suggestionValuesSubject.pipe(distinctUntilChanged()),
            ]).pipe(debounceTime(0));
        }

        /**
         * @Deprecated
         * Use getShowAiSuggestions
         */
        getSuggestions() {
            return this.suggestionValuesSubject;
        }
        setSuggestions(value: SuggestionResponseDto[]) {
            return this.suggestionValuesSubject.next(value);
        }

        getBasicType(flat: boolean = true): string {
            switch (this.definition.id) {
                case 'license':
                    return 'license';
            }
            switch (this.definition.type) {
                case 'text':
                case 'email':
                case 'month':
                case 'color':
                case 'textarea':
                case 'singleoption':
                    return 'text';
                case 'number':
                    return 'number';
                case 'date':
                    return 'date';
                case 'vcard':
                    return 'vcard';
                case 'multivalueFixedBadges':
                case 'multivalueSuggestBadges':
                case 'singlevalueSuggestBadges':
                case 'multivalueBadges':
                case 'singlevalueTree':
                case 'multivalueTree':
                    return flat ? 'array' : 'tree';
                case 'collectionTree':
                    return 'array';
                case 'slider':
                    return 'slider';
                case 'duration':
                    return 'duration';
                case 'range':
                    return 'range';
            }
            return 'unknown';
        }

        getInitalValuesAsync(): Promise<InitialValues> {
            return this.initialValuesSubject
                .pipe(
                    startWith(this.initialValuesSubject.value),
                    filter((v) => !!v),
                    take(1),
                )
                .toPromise();
        }

        getHasUnsavedDefault(): boolean {
            return this.hasUnsavedDefault;
        }

        getValue(): string[] {
            return mapExtendedValues(this.value$.value);
        }

        getExtendedValue(): MdsExtendedValue {
            return this.extendedValue$.value ?? {};
        }

        getIndeterminateValues(): string[] {
            return this.indeterminateValues;
        }

        getHasChanged(): boolean {
            return this.hasChanged.value;
        }

        getSuggestionsChanged(): boolean {
            return this.suggestionsChanged;
        }

        getStatus(): InputStatus {
            return this.status.value;
        }

        getBulkMode(): BulkMode {
            return this.bulkMode.value;
        }

        getIsDirty(): boolean {
            return this.isDirty;
        }

        setSuggestionState(
            suggestion: BehaviorSubject<SuggestionResponseDto>,
            status: SuggestionStatus,
        ) {
            suggestion.value.status = status;
            this.mdsEditorInstanceService.updateSuggestionState(
                this.definition.id,
                suggestion.value,
            );
            this.markSuggestionChanged();
            suggestion.next(suggestion.value);
        }

        markSuggestionChanged() {
            this.suggestionsChanged = true;
        }

        async getSuggestedValues(searchString?: string): Promise<MdsWidgetValue[]> {
            if (this.definition.values) {
                return this.getLocalSuggestedValues(searchString);
            } else {
                return this.getRemoteSuggestedValues(searchString);
            }
        }

        /** Whether a `collectionTree` widget offers to leave out sub-collections of its picks. */
        canLeaveOutSubcollections(): boolean {
            return (
                this.definition.type === MdsWidgetType.CollectionTree &&
                this.mdsEditorInstanceService?.editorMode === 'search' &&
                this.definition.id !== COLLECTION_TREE_PRIMARY_PROPERTY &&
                !this.primaryCollectionHasOwnWidget()
            );
        }

        /** Whether another widget of the form holds the primary collection property itself. */
        private primaryCollectionHasOwnWidget(): boolean {
            return !!this.mdsEditorInstanceService?.widgets.value?.some(
                (widget) =>
                    widget !== this && widget.definition.id === COLLECTION_TREE_PRIMARY_PROPERTY,
            );
        }

        /** Switches whether sub-collections match, which moves the value to another property. */
        setIncludeSubcollections(include: boolean): void {
            this.includeSubcollections.next(include);
            this.setValue(this.value$.value);
        }

        setValue(value: string[], dirty: boolean = true): void {
            // this.mdsEditorInstanceService.valueChanged.emit({
            //     property: this.definition.id,
            //     newValue: value,
            // });
            this.isDirty = dirty;
            this.value$.next(value);
            this.mdsEditorInstanceService.updateHasChanges();
        }

        _new_getValue(): string[] {
            return this.mdsEditorInstanceService._new_valuesSubject.value?.[this.definition.id];
        }

        _new_observeValue(): Observable<string[]> {
            return this.mdsEditorInstanceService._new_valuesSubject.pipe(
                map((values) => values?.[this.definition.id]),
            );
        }

        _new_setValue(value: string[]): void {
            this.mdsEditorInstanceService._new_patchValues({
                [this.definition.id]: value,
            });
        }

        _new_setCustomValues(values: Values): void {
            this.mdsEditorInstanceService._new_patchValues(values);
        }

        setIndeterminateValues(indeterminateValues?: string[]): void {
            this.indeterminateValues = indeterminateValues;
        }

        setStatus(value: InputStatus): void {
            this.status.next(value);
        }

        setBulkMode(value: BulkMode): void {
            this.bulkMode.next(value);
            this.mdsEditorInstanceService.updateHasChanges();
        }

        setInitialDisplayValues(value: MdsValueList) {
            this.initialDisplayValues.next(value);
        }

        getInitialDisplayValues(): BehaviorSubject<MdsValueList> {
            return this.initialDisplayValues;
        }

        observeValue(): Observable<string[] | MdsExtendedValue> {
            return this.value$.asObservable();
        }

        patchExtendedValue(key: string, data: MdsExtendedValueData) {
            this.extendedValue$.value[key] = data;
            this.extendedValue$.next(this.extendedValue$.value);
            this.mdsEditorInstanceService.patchExtendedValue(
                this.definition.id,
                this.extendedValue$.value,
            );
        }

        observeHasChanged(): Observable<boolean> {
            return this.hasChanged.asObservable();
        }

        observeBulkMode(): Observable<BulkMode> {
            return this.bulkMode.asObservable();
        }

        observeIsDisabled(): Observable<boolean> {
            return this.bulkMode.pipe(map((bulkMode) => bulkMode === 'no-change'));
        }

        /**
         * Register function to reveal a missing required field.
         *
         * @param f reveals the required hint if the field is required and has no value; returns
         * whether the field was missing and scrolled into view
         */
        registerShowMissingRequired(f: (shouldScrollIntoView: boolean) => boolean) {
            // might be called twice since the form control gets initiated more than once
            // see @MdsEditorWidgetTextComponent
            /*if (this.showMissingRequiredFunction) {
                // throw new Error('onShowMissingRequired was called more than once');
            }*/
            this.showMissingRequiredFunction = f;
        }

        /**
         * @returns whether the the widget was scrolled into view
         */
        showMissingRequired(shouldScrollIntoView: boolean): boolean {
            if (this.showMissingRequiredFunction && this.meetsDynamicCondition.value) {
                return this.showMissingRequiredFunction(shouldScrollIntoView);
            } else {
                return false;
            }
        }

        private calculateInitialValues(nodeValues: string[][]): InitialValues {
            const allValues = nodeValues.reduce((acc, values = []) => {
                return [...acc, ...values.filter((value) => !acc.includes(value))];
            }, [] as string[]);
            const jointValues: string[] = allValues.filter((value) =>
                nodeValues.every((values = []) => values.includes(value)),
            );
            let individualValues: string[] = null;
            if (allValues.length !== jointValues.length) {
                individualValues = allValues.filter((value) =>
                    nodeValues.some((values = []) => !values.includes(value)),
                );
            }
            return { jointValues, individualValues };
        }

        private getLocalSuggestedValues(searchString?: string): MdsWidgetValue[] {
            if (searchString) {
                const filterString = searchString.toLowerCase();
                return this.definition.values.filter(
                    (value) =>
                        value.caption.toLowerCase().indexOf(filterString) !== -1 ||
                        value.id.toLowerCase().indexOf(filterString) !== -1,
                );
            } else {
                return this.definition.values;
            }
        }

        private async getRemoteSuggestedValues(searchString?: string): Promise<MdsWidgetValue[]> {
            if (!searchString || searchString.length < 2) {
                return [];
            }
            let criteria: any[] = [];
            if (this.mdsEditorInstanceService.editorMode === 'search') {
                const values = {
                    ...(await this.mdsEditorInstanceService.getValues()),
                    ...(this.mdsEditorInstanceService.externalFilters ?? {}),
                };
                delete values[this.definition.id];
                criteria = this.mdsEditorInstanceService.searchHelperService.convertCritieria(
                    values,
                    this.mdsEditorInstanceService.widgets.value.map((w) => w.definition),
                );
            }
            return this.mdsEditorInstanceService.restMdsService
                .getValues(
                    {
                        valueParameters: {
                            query: RestConstants.DEFAULT_QUERY_NAME,
                            property: this.definition.id,
                            pattern: searchString,
                        },
                        criteria,
                        /*
                        criterias: RestSearchService.convertCritierias(
                            Helper.arrayJoin(this._currentValues, this.getValues()),
                            this.mds.widgets,
                        ),*/
                    },
                    this.mdsEditorInstanceService.mdsId,
                    this.repositoryId,
                )
                .pipe(
                    map(({ values }) => {
                        return values.map((v) => {
                            return {
                                id: v.key,
                                caption: v.displayString ?? v.key,
                            };
                        });
                    }),
                )
                .toPromise();
        }

        public async getValuesForKeys(keys: string[]) {
            if (
                await firstValueFrom(
                    this.mdsEditorInstanceService.networkService.isHomeRepository(
                        this.repositoryId ?? RestConstants.HOME_REPOSITORY,
                    ),
                )
            ) {
                return await firstValueFrom(
                    this.mdsEditorInstanceService.restMdsService.getValuesForKeys(
                        keys,
                        this.mdsEditorInstanceService.mdsId,
                        RestConstants.DEFAULT_QUERY_NAME,
                        this.definition.id,
                        RestConstants.HOME_REPOSITORY,
                    ),
                );
            }
            return null;
        }

        private readNodeValue(node: Node, definition: MdsWidget): string[] {
            if ((node as Node).properties) {
                if (definition.type === MdsWidgetType.Range) {
                    const from: string[] = (node as Node).properties[`${definition.id}_from`];
                    const to: string[] = (node as Node).properties[`${definition.id}_to`];
                    if (from !== undefined && to !== undefined) {
                        return [from?.[0], to?.[0]];
                    } else {
                        return undefined;
                    }
                } else {
                    return (node as Node).properties[definition.id];
                }
            } else {
                return node.properties[definition.id];
            }
        }

        /**
         * For tree widgets:
         * in case of a tree with structure "a -> b -> c", and value "c" is checked
         * this method will also attach the values a and b to the list
         * @private
         */
        public mapParentValues(values: string[]) {
            if (!this.definition.values || !values) {
                return values;
            }
            const result = new Set<string>();
            values.forEach((id) => {
                let v = this.definition.values.find((v) => v.id === id);
                result.add(id);
                while (v?.parent) {
                    result.add(v.parent);
                    v = this.definition.values.find((v) => v.id === v.parent);
                }
            });
            return Array.from(result);
        }

        private getDefaultValue(): string | null {
            if (this.definition.type === 'checkbox') {
                return this.definition.defaultvalue ?? 'false';
            }
            return this.definition.defaultvalue ?? null;
        }

        private setInternalError(internalError: string) {
            this._internalError = internalError;
        }

        public getInternalError(): string {
            return this._internalError;
        }
    };

    // Fixed after initialization
    repository: string;
    groupId: string;
    /** Complete MDS definition. */
    mdsDefinition$ = new BehaviorSubject<MdsDefinition>(null);
    /**
     * behaviour subject representing the current available suggestions for the node
     * Currently NOT supported in bulk!
     */
    suggestionMetadata$ = new BehaviorSubject<NodeSuggestionResponseDto[]>(null);
    hasAi = new BehaviorSubject<boolean>(false);
    /**
     * is the ai suggestion toggle set to true?
     */
    readonly showAiSuggestions = new BehaviorSubject<boolean>(false);

    /**
     * are ai suggestions currently generated
     */
    readonly aiLoading = new BehaviorSubject(false);

    /** MDS Views of the relevant group (in order). */
    views: MdsView[];
    /** Whether the editor is in bulk mode to edit multiple nodes at once. */
    editorBulkMode: EditorBulkMode;
    isEmbedded: boolean;
    // Not used any more?
    // valueChanged = new EventEmitter<{ property: string; newValue: string[] }>();

    /**
     * Fires when (a different) MDS definition was loaded and widgets and views were updated
     * accordingly.
     */
    mdsInitDone = new ReplaySubject<void>(1);
    /** Fires when all widgets have been injected.
     *
     * First value emitted is `true` when all widgets are ready.
     *
     * Will set to `false` during re-initialization.
     */
    mdsInflated = new ReplaySubject<boolean>(1);
    mdsInflatedValue: boolean;
    suggestionsSubject = new BehaviorSubject<FacetsDict>(null);
    /** Views that have at least one widget, that is not hidden due to dynamic conditions. */
    activeViews = new ReplaySubject<MdsView[]>(1);
    /** Updated widget values, not considering nodes. */
    readonly values: Observable<{ [id: string]: string[] }>;
    readonly extendedValues: Observable<MdsExtendedValues>;
    private readonly extendedValues$ = new BehaviorSubject<MdsExtendedValues>(null); // only in property/without nodes mode

    /**
     * suggestions that are modified (will be saved in the save routine)
     * @private
     */
    private suggestions: NodeSuggestionResponseDto[] = [];
    /**
     * Active widgets.
     *
     * Widgets are not added or removed after initialization, but hold mutable state.
     */
    widgets: BehaviorSubject<Widget[]> = new BehaviorSubject(null);
    /**
     * Active, "native" widgets (which are not defined via mds properties directly).
     *
     * E.g. `preview`, `version`, `author`.
     *
     * Will be appended on init depending if they exist in the currently rendered group.
     */
    nativeWidgets = new BehaviorSubject<NativeWidget[]>([]);
    /**
     * Whether all native widgets currently report a valid status. Native widgets (e.g. `author`)
     * may declare themselves as required and emit `INVALID` to block saving.
     */
    private nativeWidgetsValid$ = this.nativeWidgets.pipe(
        switchMap((widgets) =>
            widgets.length
                ? combineLatest(widgets.map((widget) => widget.status))
                : of<InputStatus[]>([]),
        ),
        map((statuses) => statuses.every((status) => status !== 'INVALID')),
        startWith(true),
        distinctUntilChanged(),
        shareReplay(1),
    );
    /** Synchronous mirror of {@link nativeWidgetsValid$} for `getIsValid()`. */
    private nativeWidgetsValidValue = true;
    /** Input to `MdsEditorWrapper`. */
    externalFilters: Values;

    // Mutable state
    private readonly completionStatus$ = new BehaviorSubject<CompletionStatus>(null);
    /** Whether the value would be updated on save due to changes by the user. */
    private hasUserChanges$ = new BehaviorSubject(false);
    /**
     * Whether the value would be updated on save without the user having touched the widget due to
     * defaults.
     */
    private hasProgrammaticChanges$ = new BehaviorSubject(false);
    private hasSuggestionChanges$ = new BehaviorSubject(false);
    private isValid$ = new BehaviorSubject(true);
    private canSave$ = new BehaviorSubject(false);
    private lastScrolledIntoViewIndex: number = null;
    private isDestroyed = false;
    private destroyed$ = new Subject<void>();

    private readonly initMdsTrigger = new Subject<{
        groupId: string;
        mdsId: string;
        repository?: string;
        nodes?: Node[];
        values?: MdsExtendedValues;
    }>();

    /**
     * Values changed by user input or through application of default values or value constraints.
     *
     * Does not trigger when values are set from outside.
     *
     * Methods and functions with the `_new_` prefix are introducing a new system of tracking
     * values, which is currently **not** broadly **supported**.
     */
    readonly _new_valuesChange = new EventEmitter<Values>();
    private readonly _new_inputValuesSubject = new BehaviorSubject<Values>(null);
    private readonly _new_valuesSubject = new BehaviorSubject<Values>(null);
    /**
     * - `new`: the mds has not yet been initialized
     * - `initializing`: the mds is currently initializing or re-initializing
     * - `failed`: initialization has failed
     * - `complete`: initialization is complete
     */
    private readonly _new_initializingStateSubject = new BehaviorSubject<
        'new' | 'initializing' | 'failed' | 'complete'
    >('new');
    private loginInfo: LoginInfo;
    suggestionsSupported: boolean;
    private state$ = new BehaviorSubject<MdsState>({ widgets: {} });
    widgetLocations = [] as WidgetLocation[];

    constructor() {
        super();
        this.registerInitMds();
        this.registerLoginInfo();
        this.register_new_valuesChange();
        this.register_new_inputValuesSubject();
        this.mdsInflated.subscribe((mdsInflated) => (this.mdsInflatedValue = mdsInflated));
        // TODO: register all dynamic properties via observable pipes as done here. This way, new
        // properties can easily be derived from existing ones without having to get all the points
        // right where we have to call the respective `updateX` methods.
        combineLatest([
            this.hasUserChanges$,
            this.hasProgrammaticChanges$,
            this.hasSuggestionChanges$,
            this.isValid$,
            this.nativeWidgetsValid$,
        ])
            .pipe(
                map(
                    ([
                        hasUserChanges,
                        hasProgrammaticChanges,
                        hasSuggestionChanges,
                        isValid,
                        nativeWidgetsValid,
                    ]) =>
                        (this.editorMode === 'nodes'
                            ? hasUserChanges || hasProgrammaticChanges || hasSuggestionChanges
                            : true) &&
                        isValid &&
                        nativeWidgetsValid,
                ),
            )
            .subscribe(this.canSave$);
        this.nativeWidgetsValid$.subscribe((valid) => (this.nativeWidgetsValidValue = valid));
        // Updated list of widgets that meet dynamic conditions and should be considered when saving
        // values and counting completion status.
        const activeWidgets = combineLatest([this.widgets, this.nativeWidgets]).pipe(
            switchMap(([widgets, nativeWidgets]) => {
                const sources = [
                    ...(widgets?.map((widget) =>
                        widget.meetsDynamicCondition.pipe(
                            map((meetsCondition) => ({ widget, meetsCondition })),
                        ),
                    ) ?? []),
                    ...(nativeWidgets?.map((widget) => of({ widget, meetsCondition: true })) ?? []),
                ];
                // combineLatest([]) never emits in RxJS; use of([]) to handle the no-widgets case
                return (sources.length > 0 ? combineLatest(sources) : of([])).pipe(
                    map((entry) =>
                        entry
                            .filter(({ meetsCondition }) => meetsCondition)
                            .map(({ widget }) => widget),
                    ),
                );
            }),
        );
        activeWidgets
            .pipe(
                switchMap((widgets) => {
                    const filteredWidgets: Widget[] = widgets
                        // Filter out native widgets since we cannot tell whether they set a value
                        // for now.
                        .filter(
                            (widget): widget is Widget =>
                                'definition' in widget &&
                                !Object.values(NativeWidgetType).includes(
                                    widget.definition.id as NativeWidgetType,
                                ),
                        )
                        // Filter out widgets that are not shown to the user.
                        .filter(
                            (widget) =>
                                widget.definition.type !== MdsWidgetType.DefaultValue &&
                                widget.definition.interactionType !== 'None',
                        )
                        // only require widgets that meet conditions and are currently displayed
                        .filter((widget) =>
                            this.meetsCondition(
                                widget.definition,
                                this.nodes$.value,
                                this.values$.value,
                                true,
                            ),
                        );
                    // Native widgets (e.g. author) may declare themselves required and contribute
                    // to the completion status from one of two mutually exclusive sources:
                    //  1. RENDERED (editor dialog): the registered component reports a live
                    //     `isEmpty`; whether it counts is decided from its `isRequired`.
                    //  2. UNRENDERED (e.g. the publish dialog, which only calls `initWithNodes`
                    //     and never instantiates the components): derive emptiness from the editor
                    //     values via `nativeWidgetEmptyCheckers`, using `definition.isRequired`
                    //     parsed onto the model widget.
                    const nativeWidgets = widgets.filter(
                        (widget): widget is NativeWidget =>
                            !(widget instanceof MdsEditorInstanceService.Widget),
                    );
                    // Only consider the unrendered path when no native components are registered;
                    // when they are (editor dialog) the component path is authoritative and the
                    // model widgets must not be counted again.
                    const unrenderedNativeWidgets: Widget[] = nativeWidgets.length
                        ? []
                        : widgets.filter(
                              (widget): widget is Widget =>
                                  widget instanceof MdsEditorInstanceService.Widget &&
                                  typeof nativeWidgetEmptyCheckers[
                                      widget.definition.id as NativeWidgetType
                                  ] === 'function' &&
                                  this.meetsCondition(
                                      widget.definition,
                                      this.nodes$.value,
                                      this.values$.value,
                                      true,
                                  ),
                          );
                    const regularWidgets$ = filteredWidgets.length
                        ? combineLatest(
                              filteredWidgets.map((widget) =>
                                  widget.observeHasChanged().pipe(map(() => widget)),
                              ),
                          )
                        : of([] as Widget[]);
                    const nativeWidgets$ = nativeWidgets.length
                        ? combineLatest(
                              nativeWidgets.map((nativeWidget) =>
                                  (nativeWidget.component.isEmpty ?? of(false)).pipe(
                                      map((isEmpty) => ({
                                          isRequired: nativeWidget.component.isRequired ?? null,
                                          isEmpty,
                                      })),
                                  ),
                              ),
                          )
                        : of([] as NativeWidgetCompletion[]);
                    // Re-evaluate when either value source changes. `initWithNodes` only populates
                    // `nodes$` (not `values$`); a node's `properties` are themselves a `Values`
                    // map, so we feed whichever is available into the `isEmpty(values)` helper.
                    const unrenderedNativeWidgets$ = unrenderedNativeWidgets.length
                        ? combineLatest([this.nodes$, this.values$]).pipe(
                              map(([nodes, values]) => {
                                  const effectiveValues =
                                      nodes?.[0]?.properties ?? (values as Values) ?? {};
                                  return unrenderedNativeWidgets.map((widget) => ({
                                      isRequired: widget.definition.isRequired ?? null,
                                      isEmpty:
                                          nativeWidgetEmptyCheckers[
                                              widget.definition.id as NativeWidgetType
                                          ]?.(effectiveValues) ?? false,
                                  }));
                              }),
                          )
                        : of([] as NativeWidgetCompletion[]);
                    return combineLatest([
                        regularWidgets$,
                        nativeWidgets$,
                        unrenderedNativeWidgets$,
                    ]).pipe(
                        map(([ws, natives, unrendered]) =>
                            this.calculateCompletionStatus(ws, [...natives, ...unrendered]),
                        ),
                    );
                }),
            )
            .subscribe((c) => {
                this.completionStatus$.next(c);
                if (this.editorBulkMode?.isBulk) {
                    // disable required fields validation in bulk since they might be filled with individual values
                    this.isValid$.next(
                        c.mandatory.fields.every(
                            (f) =>
                                f.isCompleted ||
                                (f.widget?.getBulkMode() !== 'replace' &&
                                    f.widget?.getBulkMode() !== 'append'),
                        ),
                    );
                } else {
                    this.isValid$.next(c.mandatory.total === c.mandatory.completed);
                }
            });
        activeWidgets
            .pipe(
                map((widgets) =>
                    this.views?.filter((view) =>
                        widgets.some((widget) => widget.viewId === view.id),
                    ),
                ),
            )
            .subscribe(this.activeViews);
        this.values = activeWidgets.pipe(
            // Don't spam the observable with changes while UI is constructing.
            switchMap((widgets) =>
                this.mdsInflated.pipe(
                    first((isInflated) => isInflated),
                    map(() => widgets),
                ),
            ),
            switchMap((widgets) => {
                // FIXME: The mappings below are a bit hacky. We take take the raw `value`
                // observable for regular widgets and the `hasChanges` observable for native widgets
                // and extract the actual values later in the pipe.
                //
                // TODO: Provide observables for the mapped values by the widgets themselves, so
                // they can be trivially combined here.
                const regularWidgetObservables = widgets
                    .filter(
                        (widget): widget is Widget =>
                            widget instanceof MdsEditorInstanceService.Widget,
                    )
                    .filter((widget) => widget.meetsDynamicCondition.value)
                    .map((widget) => widget.observeValue().pipe(map((value) => widget)));
                const nativeWidgetObservables = widgets
                    .filter(
                        (widget): widget is NativeWidget =>
                            !(widget instanceof MdsEditorInstanceService.Widget),
                    )
                    .map((nativeWidget) =>
                        nativeWidget.component.hasChanges.pipe(
                            switchMap((hasChanges) =>
                                nativeWidget.component.getValues
                                    ? from(nativeWidget.component.getValues({}, null))
                                    : of({}),
                            ),
                        ),
                    );
                // combineLatest([]) never emits in RxJS; use of([]) to handle the no-widgets case
                const regularValues = (
                    regularWidgetObservables.length > 0
                        ? combineLatest(regularWidgetObservables)
                        : of([] as Widget[])
                ).pipe(map((regularWidgets) => this.mapWidgetValues(regularWidgets)));
                return combineLatest([regularValues, ...nativeWidgetObservables]).pipe(
                    takeUntil(this.mdsInflated.pipe(filter((isInflated) => !isInflated))),
                );
            }),
            map((values) =>
                values.reduce((acc, v) => ({ ...acc, ...v }), {} as { [id: string]: string[] }),
            ),
            shareReplay(1),
        );
        this.extendedValues = combineLatest([this.values, this.extendedValues$]).pipe(
            // wait 1 tick so that the extended value is already present
            debounceTime(0),
            map(([v, extended]) => {
                if (!extended) {
                    return null;
                }
                const result = {} as MdsExtendedValues;
                Object.entries(v).forEach(([key, value]) => {
                    result[key] = {};
                    (value || []).forEach((v) => {
                        (result[key] as MdsExtendedValue)[v] = (
                            extended[key] as MdsExtendedValue
                        )?.[v] || { enabled: true };
                    });
                });
                return result;
            }),
        );
    }

    ngOnDestroy() {
        this.isDestroyed = true;
        this.destroyed$.next();
        this.destroyed$.complete();
    }

    /**
     * Initializes the service, fetching data from the backend.
     *
     * @throws UserPresentableError
     */
    // TODO: provide high-level functions (also `initWithValues`) that resolve when the mds is
    // inflated.
    async initWithNodes(
        nodes: Node[],
        {
            groupId = null,
            refetch = true,
            bulkBehavior = BulkBehavior.Default,
            editorMode = 'nodes',
            forceBulk = false,
            allowAppend = false,
        }: {
            groupId?: string;
            refetch?: boolean;
            bulkBehavior?: BulkBehavior;
            editorMode?: EditorMode;
            /** bulk mode even for a single node */
            forceBulk?: boolean;
            /** offer "append" for multi value widgets in bulk mode */
            allowAppend?: boolean;
        } = {},
    ): Promise<EditorType> {
        this.editorMode = editorMode;
        if (refetch) {
            this.nodes$.next(await this.mdsEditorCommonService.fetchNodesMetadata(nodes));
        } else {
            this.nodes$.next(nodes);
        }
        this.suggestionsSupported = (await this.aboutService.getAbout().toPromise())?.plugins?.some(
            (p) => p.id === 'mongo-plugin',
        );
        if (this.suggestionsSupported && this.editorMode === 'nodes') {
            try {
                this.suggestionMetadata$.next(
                    await this.mdsEditorCommonService.fetchNodesSuggestions(nodes),
                );
            } catch (e) {
                console.warn('Could not fetch suggestion data', e);
            }
        }
        if (forceBulk || this.getIsBulk(this.nodes$.value)) {
            this.editorBulkMode =
                bulkBehavior === BulkBehavior.Default
                    ? { isBulk: true, bulkBehavior, allowAppend }
                    : { isBulk: true, bulkBehavior };
        } else {
            this.editorBulkMode = { isBulk: false };
        }
        if (!groupId) {
            groupId = this.mdsEditorCommonService.getGroupId(this.nodes$.value);
        }
        const mdsId = await this.mdsEditorCommonService.getMdsId(this.nodes$.value);
        const wasInitialized = await this.initMds(
            groupId,
            mdsId,
            this.nodes$.value?.[0]?.ref?.repo || HOME_REPOSITORY,
            this.nodes$.value,
        );
        if (!wasInitialized) {
            return null;
        }
        await this.updateHasAi();
        for (const widget of this.widgets.value) {
            widget.initWithNodes(this.nodes$.value);
            await this.fetchDisplayValues(widget);
        }
        // keep this for debugging purposes
        /*console.table(this.widgets.value.map( ({definition}) => [
            definition.id, definition.type, definition.interactionType, definition.caption
        ]));*/
        setTimeout(() => this.widgets.next(this.widgets.value.slice()), 5000);
        // to lower case because of remote repos wrong mapping
        return this.getGroup(
            this.mdsDefinition$.value,
            groupId,
        ).rendering?.toLowerCase() as EditorType;
    }

    public static mapGraphqlField(id: string, modify: (a: string[]) => string[]) {
        let path = id.split('.').filter((key) => !isFinite(Number(key)));
        path = modify(path);
        const count = path.length;
        return path.join('{') + '}'.repeat(count - 1);
    }
    /**
     * Initializes the service, fetching data from the backend.
     *
     * @throws UserPresentableError
     */
    /**
     * TODO DISABLED: causes cyclic deps to Widgets for Storybook
     * @param graphqlIds
     * @param groupId
     * @param refetch
     * @param bulkBehavior
     * @param editorMode
     */
    /*async initWithGraphqlData(
        graphqlIds: string[],
        {
            groupId = null,
            refetch = true,
            bulkBehavior = BulkBehavior.Default,
            editorMode = 'nodes',
        }: {
            groupId?: string;
            refetch?: boolean;
            bulkBehavior?: BulkBehavior;
            editorMode?: EditorMode;
        } = {},
    ): Promise<EditorType> {
        this.editorMode = editorMode;
        if (refetch) {
            // this.nodes$.next(await this.mdsEditorCommonService.fetchNodesMetadata(nodes));
        } else {
            // this.nodes$.next(nodes);
        }
        if (this.getIsBulk(graphqlIds)) {
            this.editorBulkMode = { isBulk: true, bulkBehavior };
        } else {
            this.editorBulkMode = { isBulk: false };
        }
        const query = this.metadatasGQL.fetch({
            ids: graphqlIds,
        });
        const metadataSets = await query.toPromise();
        if (!groupId) {
            metadataSets.data.metadatas;
            groupId = this.mdsEditorCommonService.getGroupIdGraphql(metadataSets.data.metadatas);
        }
        const mdsId = await this.mdsEditorCommonService.getMdsId(metadataSets.data.metadatas);
        const mdsDefinition = await this.mdsService
            .getMetadataSet({ metadataSet: mdsId, repository: this.repository })
            .toPromise();
        const widgets = this.getWidgetsForGroup(groupId, mdsDefinition);
        const graphqlRequests = new Set(
            widgets
                .map((w) => {
                    let id: string[];
                    if (Object.values(NativeWidgetType).includes(w.id as NativeWidgetType)) {
                        id = NativeWidgets[w.id as NativeWidgetType]?.graphqlIds;
                    } else {
                        const componentClass: MdsEditorWidgetComponent =
                            WidgetComponents[w.type as MdsWidgetType];
                        try {
                            id = componentClass.mapGraphqlId(w);
                        } catch (e) {
                            console.warn('Can not map to graphql', componentClass);
                        }
                        console.log(id, w.id, componentClass);
                    }
                    if (!id) {
                        console.error(
                            w.id +
                                ' does not have a id for graphql, data will be missing! Please specify the graphql id in the widget definition',
                            w,
                        );
                        id = [];
                    }
                    return id;
                })
                .reduce((acc, arr) => [...acc, ...arr])
                .filter((id) => !!id),
        );
        const combined = Array.from(graphqlRequests)
            .map((id) => MdsEditorInstanceService.mapGraphqlField(id, (a) => a))
            .join('\n');
        const combinedSuggestions = Array.from(
            new Set(
                widgets
                    .map((w) => {
                        if (!Object.values(NativeWidgetType).includes(w.id as NativeWidgetType)) {
                            const componentClass: MdsEditorWidgetComponent =
                                WidgetComponents[w.type as MdsWidgetType];
                            // only keep ".value" values and filter id values
                            try {
                                return componentClass.mapGraphqlSuggestionId(w);
                            } catch (e) {
                                console.warn(
                                    'Can not map to graphql suggestion id',
                                    componentClass,
                                );
                            }
                        }
                        return [];
                    })
                    .reduce((acc, arr) => [...acc, ...arr])
                    .filter((id) => !!id),
            ),
        ).join('\n');
        const metaQueryQgl =
            `query($ids: [ID!]) {
             metadatas(
                    input: {
                        ids: $ids
                    }
                  ) {
                  id,
                ` +
            combined +
            `
                    generated {
                        id,
                        nodeId,
                        type,
                         ` +
            combinedSuggestions +
            `
                    }
                }
            }`;
        console.log(metaQueryQgl, combinedSuggestions);
        const metaQuery = this.apollo.query<Query>({
            query: gql(metaQueryQgl),
            variables: {
                ids: graphqlIds,
            },
        });
        // request from graphql
        const metadata = await metaQuery.toPromise();
        this.graphqlMetadata$.next(metadata.data.metadatas);
        console.log('graphql meta done', this.graphqlMetadata$.value);
        setTimeout(() => this.widgets.next(this.widgets.value.slice()), 5000);
        await this.initMds(groupId, mdsId, undefined, null, null, this.graphqlMetadata$.value);
        for (const widget of this.widgets.value) {
            widget.initWithNodes(this.graphqlMetadata$.value);
            if (
                widget.definition.type === MdsWidgetType.MultiValueFixedBadges &&
                !widget.definition.values &&
                widget.getInitialValues().jointValues
            ) {
                const mdsValueList = await widget.getValuesForKeys(
                    widget.getInitialValues().jointValues,
                );
                if (mdsValueList) {
                    widget.setInitialDisplayValues(mdsValueList);
                }
            }
        }
        // to lower case because of remote repos wrong mapping
        return this.getGroup(
            this.mdsDefinition$.value,
            groupId,
        ).rendering?.toLowerCase() as EditorType;
    }*/
    async initWithoutNodes(
        groupId: string,
        mdsId: string = null,
        repository: string = '-home-',
        editorMode: EditorMode = 'search',
        initialValues: MdsExtendedValues = {},
    ): Promise<EditorType> {
        this.editorMode = editorMode;
        this.editorBulkMode = { isBulk: false };
        this.values$.next(initialValues);
        this.extendedValues$.next(initialValues);
        if (mdsId === null) {
            try {
                const sets = ConfigurationHelper.filterValidMds(
                    repository,
                    await this.mdsService.getAvailableMetadataSets().toPromise(),
                    this.config,
                );
                mdsId = sets[0]?.id;
            } catch (e) {
                if (e?.status !== RestConstants.HTTP_UNAUTHORIZED) {
                    console.warn('Error while resolving primary mds', e);
                } else {
                    throw new UnauthoritzedException();
                }
            }
            if (!mdsId) {
                mdsId = RestConstants.DEFAULT;
            }
        }
        const hasInitialized = await this.initMds(groupId, mdsId, repository, null, initialValues);
        if (!hasInitialized) {
            throw new Error('Could not initalize mds');
        }

        for (const widget of this.widgets.value) {
            widget.initWithValues(initialValues);
            await this.fetchDisplayValues(widget);
        }
        for (const widget of this.nativeWidgets.value) {
            if (widget instanceof MdsEditorWidgetCore) {
                (widget as MdsEditorWidgetCore).widget.initWithValues(initialValues);
            }
        }

        // to lower case because of remote repos wrong mapping
        return this.getGroup(
            this.mdsDefinition$.value,
            groupId,
        ).rendering?.toLowerCase() as EditorType;
    }
    async fetchDisplayValues(widget: Widget, additionalKeys: string[] = []) {
        if (
            widget.definition.type === MdsWidgetType.MultiValueFixedBadges &&
            !widget.definition.values &&
            widget.getInitialValues().jointValues
        ) {
            let mdsValueList = (await widget.getValuesForKeys(
                widget.getInitialValues().jointValues,
            )) || { values: [] };
            if (widget.getInitialValues().individualValues) {
                mdsValueList.values = mdsValueList.values.concat(
                    (await widget.getValuesForKeys(widget.getInitialValues().individualValues))
                        ?.values,
                );
            }
            if (additionalKeys?.length) {
                mdsValueList.values = mdsValueList.values.concat(
                    (await widget.getValuesForKeys(additionalKeys)).values,
                );
            }
            if (mdsValueList) {
                widget.setInitialDisplayValues(mdsValueList);
                return;
            }
        }
        widget.setInitialDisplayValues({
            values: (additionalKeys?.length
                ? additionalKeys
                : (await widget.getInitalValuesAsync()).jointValues
            )?.map((v) => {
                return {
                    key: v,
                    displayString:
                        widget.definition.values?.find((value) => value.id === v)?.caption || v,
                    replacementString: null,
                } as Suggestion;
            }),
        });
    }
    async clearValues(): Promise<void> {
        // At the moment, widget components don't support changing or resetting the value from
        // outside the component. Therefore, we have to reload and redraw everything here.
        //
        // TODO: Handle values in a way that allows dynamic updates.
        await this.initMds(
            this.groupId,
            this.mdsId,
            this.repository,
            this.nodes$.value,
            this.values$.value,
        );
        for (const widget of this.widgets.value) {
            widget.initWithValues();
        }
    }

    getWidgetsByTagName(tagName: string, viewId: string): Widget[] {
        tagName = tagName.toLowerCase();
        return this.widgets.value.filter(
            (widget) => widget.definition.id.toLowerCase() === tagName && widget.viewId === viewId,
        );
    }

    getPrimaryWidget(propertyName: string): Widget {
        return this.widgets.value?.find(
            (widget) => widget.definition.id === propertyName && widget.relation === null,
        );
    }
    getAllWidgetsByName(propertyName: string): Widget[] {
        return this.widgets.value?.filter((widget) => widget.definition.id === propertyName);
    }

    getHasUserChanges(): boolean {
        return this.hasUserChanges$.value;
    }

    observeHasUserChanges(): Observable<boolean> {
        return this.hasUserChanges$.asObservable();
    }

    getCanSave(): boolean {
        return this.canSave$.value;
    }

    observeCanSave(): Observable<boolean> {
        return this.canSave$.asObservable();
    }

    observeCompletionStatus(): Observable<CompletionStatus> {
        return this.completionStatus$.asObservable();
    }

    /**
     * display an error for all widgets which are required but not filled out
     */
    markMissingRequiredWidgets() {
        for (let w of this.widgets.value) {
            w.showMissingRequired(false);
        }
    }

    /**
     * Shows the required hints of all missing widgets and scrolls widgets into view, rotating
     * through all widgets when called multiple times.
     */
    showMissingRequiredWidgets(shouldScrollIntoView = true): void {
        // native widgets (e.g. author) handle their own required hint display
        for (const { component } of this.nativeWidgets.value) {
            component.showMissingRequired?.();
        }
        if (this.lastScrolledIntoViewIndex === null) {
            // No widget was scrolled into view yet. We need to touch all widgets so they will
            // display the required hint and tell them to scroll into view until we found a missing
            // one.
            let hasBeenScrolledIntoView = false;
            for (const [index, widget] of this.widgets.value.entries()) {
                const hasJustBeenScrolledIntoView = widget.showMissingRequired(
                    shouldScrollIntoView && !hasBeenScrolledIntoView,
                );
                if (hasJustBeenScrolledIntoView) {
                    hasBeenScrolledIntoView = true;
                    this.lastScrolledIntoViewIndex = index;
                }
            }
        } else if (shouldScrollIntoView) {
            // We already touched all widgets and scrolled one into view. Just iterate the widgets
            // starting from the one that was last scrolled into view until we find the next missing
            // one.
            for (let i = 0; i < this.widgets.value.length; i++) {
                const index = (i + this.lastScrolledIntoViewIndex + 1) % this.widgets.value.length;
                const hasJustBeenScrolledIntoView =
                    this.widgets.value[index].showMissingRequired(true);
                if (hasJustBeenScrolledIntoView) {
                    this.lastScrolledIntoViewIndex = index;
                    break;
                }
            }
        }
    }
    /*
    async saveGraphql() {
        const newValues = await this.getGraphqlValues();
        let updatedNodes: Node[];
        const versionWidget: MdsEditorWidgetVersionComponent = this.nativeWidgets.value.find(
            (w) => w.component instanceof MdsEditorWidgetVersionComponent,
        )?.component as MdsEditorWidgetVersionComponent;
        for (const widget of this.nativeWidgets.value) {
            if (widget.component.onSaveNode) {
                await widget.component.onSaveNode(this.nodes$.value);
            }
        }
        if (versionWidget) {
            if (versionWidget.file) {
                updatedNodes = await this.mdsEditorCommonService.saveGraphqlMetadata(newValues);
                await this.mdsEditorCommonService.saveNodeContent(
                    this.nodes$.value[0],
                    versionWidget.file,
                    versionWidget.comment,
                );
                return updatedNodes;
            }
        }
        return await this.mdsEditorCommonService.saveGraphqlMetadata(
            newValues,
            versionWidget?.comment || RestConstants.COMMENT_METADATA_UPDATE,
        );
    }
    */
    async save(): Promise<Node[] | Values> {
        let newValues: {
            id?: string;
            node?: Node;
            values: Values;
        }[];
        if (!this.nodes$.value) {
            return this.getValues();
        } else {
            newValues = await this.getNodeValuePairs();
        }
        let updatedNodes: Node[];
        const versionWidget: MdsEditorWidgetVersionComponent = this.nativeWidgets.value.find(
            (w) => w.component instanceof MdsEditorWidgetVersionComponent,
        )?.component as MdsEditorWidgetVersionComponent;
        for (const widget of this.nativeWidgets.value) {
            if (widget.component.onSaveNode) {
                await widget.component.onSaveNode(this.nodes$.value);
            }
        }
        if (versionWidget) {
            if (versionWidget.file) {
                updatedNodes = await this.mdsEditorCommonService.saveNodesMetadata(newValues);
                await this.mdsEditorCommonService.saveNodeContent(
                    this.nodes$.value[0],
                    versionWidget.file,
                    versionWidget.comment,
                );
                return updatedNodes;
            }
        }
        updatedNodes = await this.mdsEditorCommonService.saveNodesMetadata(
            newValues,
            versionWidget?.comment || RestConstants.COMMENT_METADATA_UPDATE,
        );
        if (this.suggestions.length > 0) {
            await this.saveSuggestions();
        }
        return updatedNodes;
    }

    getIsValid() {
        return this.isValid$.value && this.nativeWidgetsValidValue;
    }
    getCompletitonStatus() {
        return this.completionStatus$.value;
    }

    async getValues(node?: Node, validate = true): Promise<Values> {
        // same behaviour as old mds, do not return values until it is valid
        if (validate && !this.getIsValid()) {
            this.showMissingRequiredWidgets(true);
            return null;
        }

        let values = this.mapWidgetValues(this.widgets.value, node) as Values;
        // Native widgets don't necessarily match their ID and relevant property or even affect
        // multiple properties. Therefore, we allow them to set arbitrary properties by implementing
        // `getValues()`.
        for (const widget of this.nativeWidgets.value) {
            values = widget.component.getValues
                ? await widget.component.getValues(values as Values, node)
                : values;
        }

        return values;
    }
    private mapWidgetValues(widgets: Widget[], node?: Node): { [id: string]: string[] } {
        return widgets
            ?.filter((widget) => widget.relation === null)
            .reduce((acc, widget) => {
                const property = widget.definition.id;
                let newValue = this.getNewPropertyValue(widget, node?.properties[property]);
                // filter null values in search
                if (
                    this.editorMode === 'search' &&
                    newValue?.length === 1 &&
                    newValue[0] === null
                ) {
                    return acc;
                } else if (newValue) {
                    newValue = newValue.map((v) => {
                        widget.definition.inputPreprocessor?.forEach((processor) => {
                            if (processor === 'trim') {
                                v = v?.trim();
                            } else if (processor === 'uppercase') {
                                v = v?.toUpperCase();
                            } else if (processor === 'lowercase') {
                                v = v?.toLowerCase();
                            } else {
                                console.warn('unknown preprocessor ' + processor);
                            }
                        });
                        return v;
                    });
                    if (widget.definition.type === MdsWidgetType.Range) {
                        acc[`${property}_from`] = [newValue[0]];
                        acc[`${property}_to`] = [newValue[1]];
                    } else {
                        const key =
                            widget.definition.type === MdsWidgetType.CollectionTree
                                ? getCollectionTreeSearchProperty(
                                      property,
                                      widget.includeSubcollections.value,
                                  )
                                : property;
                        if (acc[key]) {
                            console.error(
                                'Encountered more than one widget setting the same property',
                                key,
                            );
                        }
                        acc[key] = newValue;
                    }
                }
                return acc;
            }, {} as { [key: string]: string[] });
    }

    /**
     * set the value for a given widget id. This might be useful if the value was changed externally
     * and the widget should represent a new state
     * The value change of the MdsEditorInstanceService will also reflect this change and will trigger
     * Please note that currently not all widget types support this behaviour
     */
    setValueForWidget(widgetId: string, value: string[]) {
        const widget = this.widgets.value.filter((w) => w.definition.id === widgetId)?.[0];
        if (widget.setValueExternal.observers.length === 0) {
            throw new Error(
                `The widget type ${widget.definition.type} has not implemented external value changes`,
            );
        }
        widget.setValueExternal.next(value);
    }
    getRegisteredWidgets(): Observable<GeneralWidget[]> {
        return zip(this.widgets, this.nativeWidgets).pipe(
            map((x) => (x[0] as GeneralWidget[]).concat(x[1])),
        );
    }

    registerNativeWidget(component: NativeWidgetComponent, viewId: string): void {
        this.nativeWidgets.next([
            ...this.nativeWidgets.value,
            { component, viewId, status: component.status ?? of('VALID') },
        ]);
        component.hasChanges.subscribe(() => {
            if (this.isDestroyed) {
                console.warn(
                    'Native widget is pushing state after having been destroyed:',
                    component,
                );
                component.hasChanges.complete();
                return;
            }
            this.updateHasChanges();
        });
    }

    /**
     * @returns `true` if the MDS was initialized and `false` if initialization was canceled due to
     * a new call to `initMds`.
     */
    private async initMds(
        groupId: string,
        mdsId: string,
        repository?: string,
        nodes?: Node[],
        values?: MdsExtendedValues,
    ): Promise<boolean> {
        // Use a trigger to be able to cancel the init process when `initMds` is called a second
        // time before the first call could complete.
        this.initMdsTrigger.next({
            groupId,
            mdsId,
            repository,
            nodes,
            values,
        });
        return new Promise((resolve) => {
            this._new_initializingStateSubject
                .pipe(
                    // _new_initializingSubject will be set to `initializing` as reaction to the
                    // trigger.
                    skip(1),
                    // If it becomes `complete` next, the initialization went through. If it is set
                    // to `initializing` again, `initMds` was called again, before the run
                    // completed.
                    first(),
                )
                .subscribe((state) => resolve(state === 'complete'));
        });
    }

    private registerInitMds(): void {
        this.initMdsTrigger
            .pipe(
                tap(() => this._new_initializingStateSubject.next('initializing')),
                switchMap((args) =>
                    this.doInitMds(
                        args.groupId,
                        args.mdsId,
                        args.repository,
                        args.nodes,
                        args.values,
                    ),
                ),
            )
            .subscribe({
                next: ({ mdsId, repository, groupId, mdsDefinition, views, widgets }) => {
                    if (this.mdsDefinition$.value !== mdsDefinition) {
                        this.mdsDefinition$.next(mdsDefinition);
                    }
                    this.mdsId = mdsId;
                    this.repository = repository;
                    this.groupId = groupId;
                    this.views = views;
                    this.widgets.next(widgets);
                    this.mdsInitDone.next();
                    this._new_initializingStateSubject.next('complete');
                },
                error: (error) => {
                    if (error.status != RestConstants.HTTP_UNAUTHORIZED) {
                        console.warn('Failed to initialize MDS:', error);
                    }
                    this._new_initializingStateSubject.next('failed');
                },
            });
    }

    private async doInitMds(
        groupId: string,
        mdsId: string,
        repository?: string,
        nodes?: Node[],
        values?: MdsExtendedValues,
    ) {
        let mdsDefinition = this.mdsDefinition$.value;
        if (
            this.mdsId !== mdsId ||
            this.repository !== repository ||
            this.groupId !== groupId ||
            !this.mdsDefinition$.value
        ) {
            mdsDefinition = await this.mdsService
                .getMetadataSet({ metadataSet: mdsId || DEFAULT, repository })
                .toPromise();
        }
        if (groupId === MdsEditorInstanceService.CUSTOM_GROUP_ID) {
            mdsDefinition = this.withCustomGroup(mdsDefinition, this.customWidgetIds ?? []);
        }
        if (this.ignoreRequired) {
            // a copy: the cached definition of the mds service stays untouched
            mdsDefinition = {
                ...mdsDefinition,
                widgets: mdsDefinition.widgets.map((widget) => ({
                    ...widget,
                    isRequired: RequiredMode.Optional,
                })),
            };
        }
        const group = this.getGroup(mdsDefinition, groupId);
        if (!group) {
            throw new Error(`no such group "${groupId}"`);
        }
        const views = this.getViews(mdsDefinition, group);
        const widgets = await this.generateWidgets(mdsDefinition, views);
        return { mdsId, repository, groupId, mdsDefinition, views, widgets };
    }

    /**
     * a copy of the definition with a group of exactly the given widgets (the cached definition of
     * the mds service stays untouched)
     */
    private withCustomGroup(mdsDefinition: MdsDefinition, widgetIds: string[]): MdsDefinition {
        const viewId = MdsEditorInstanceService.CUSTOM_GROUP_ID;
        return {
            ...mdsDefinition,
            groups: [
                ...mdsDefinition.groups.filter((g) => g.id !== viewId),
                { id: viewId, rendering: 'angular', views: [viewId] },
            ],
            views: [
                ...mdsDefinition.views.filter((v) => v.id !== viewId),
                { id: viewId, html: widgetIds.map((id) => `<${id}>`).join('\n') },
            ],
        };
    }

    private getIsBulk(nodes: Node[] | any[]): boolean {
        return nodes?.length > 1;
    }

    updateHasChanges(): void {
        if (this.widgets.value === null) {
            return;
        }
        const someWidgetsHaveUserChanges = this.widgets.value.some(
            (widget) =>
                widget.getHasChanged() && widget.getIsDirty() && widget.getStatus() !== 'DISABLED',
        );
        const someWidgetsHaveProgrammaticChanges = this.widgets.value.some(
            (widget) =>
                // Explicit default values, defined in MDS.
                (widget.getHasUnsavedDefault() ||
                    // Implicit default values, that have been set by the form without user
                    // interaction based on the widget type, e.g. `false` on a checkbox.
                    (widget.getHasChanged() && !widget.getIsDirty())) &&
                widget.getStatus() !== 'DISABLED',
        );
        const someNativeWidgetsHaveChanges = this.nativeWidgets.value.some(
            (w) => w.component.hasChanges.value,
        );
        this.hasUserChanges$.next(someWidgetsHaveUserChanges || someNativeWidgetsHaveChanges);
        this.hasProgrammaticChanges$.next(someWidgetsHaveProgrammaticChanges);
        this.hasSuggestionChanges$.next(
            this.widgets.value.some((widget) => widget.getSuggestionsChanged()),
        );
    }

    private getGroup(mdsDefinition: MdsDefinition, groupId: string): MdsGroup {
        return mdsDefinition.groups.find((g) => g.id === groupId);
    }

    private getViews(mdsDefinition: MdsDefinition, group: MdsGroup): MdsView[] {
        return group.views.map((viewId) => mdsDefinition.views.find((v) => v.id === viewId));
    }

    createWidget(
        widgetDefinition: MdsWidget,
        viewId: string,
        repository = RestConstants.HOME_REPOSITORY,
    ) {
        return new MdsEditorInstanceService.Widget(this, widgetDefinition, viewId, repository);
    }
    private getWidgetsForGroup(groupId: string, mdsDefinition = this.mdsDefinition$.value) {
        const group = this.getGroup(mdsDefinition, groupId);
        if (!group) {
            throw new Error(`no such group "${groupId}"`);
        }
        const views = this.getViews(mdsDefinition, group);
        return this.getAllAvailableWidgets(mdsDefinition, views, false);
    }
    private getAllAvailableWidgets(
        mdsDefinition: MdsDefinition,
        views: MdsView[],
        filterByConditions = true,
    ) {
        const availableWidgets = mdsDefinition.widgets
            .filter((widget) => views.some((view) => view.html.indexOf(widget.id) !== -1))
            .filter((widget) =>
                filterByConditions
                    ? this.meetsCondition(widget, this.nodes$.value, this.values$.value, false)
                    : true,
            );
        // add all native widgets so they get parsed properly if they have inline attributes
        for (const key of Object.keys(NativeWidgetType)) {
            if (!availableWidgets.find((w) => w.id === (NativeWidgetType as any)[key])) {
                availableWidgets.push({
                    id: (NativeWidgetType as any)[key],
                });
            }
        }
        return availableWidgets;
    }
    private async generateWidgets(
        mdsDefinition: MdsDefinition,
        views: MdsView[],
    ): Promise<Widget[]> {
        const result: Widget[] = [];
        const availableWidgets = this.getAllAvailableWidgets(mdsDefinition, views);
        const variables = await this.config.observeVariables().pipe(first()).toPromise();
        availableWidgets.forEach((w1, idx1) => {
            if (
                availableWidgets.some(
                    (w2, idx2) =>
                        idx1 !== idx2 &&
                        w1.id === w2.id &&
                        Helper.arrayEquals(w1.template, w2.template),
                )
            ) {
                console.warn(
                    `Duplicate widget declarations detected. Please carefully check your mds configuration for the widget id ${w1.id}`,
                    w1,
                    availableWidgets,
                );
            }
        });
        for (const view of views) {
            for (let widgetDefinition of this.getWidgetsForView(availableWidgets, view)) {
                widgetDefinition = parseAttributes(view.html, widgetDefinition);
                const widget = new MdsEditorInstanceService.Widget(
                    this,
                    widgetDefinition,
                    view.id,
                    this.repository,
                    view.rel,
                    variables,
                );
                result.push(widget);
            }
        }
        this.registerPropertyConditionObervers(result);
        return result;
    }

    private registerPropertyConditionObervers(widgets: Widget[]): void {
        for (const widget of widgets) {
            const condition = widget.definition.condition;
            if (condition?.dynamic && condition.type === 'PROPERTY') {
                const dependedOnWidget = widgets.find((w) => w.definition.id === condition.value);
                if (dependedOnWidget) {
                    const isShown = dependedOnWidget.checkPropertyCondition(condition);
                    isShown.subscribe(widget.meetsDynamicCondition);
                } else {
                    console.warn(
                        `Widget has a property condition on ${condition.value} ` +
                            `but could find no matching widget.`,
                        widget,
                    );
                }
            }
        }
    }

    private getWidgetsForView(availableWidgets: MdsWidget[], view: MdsView): MdsWidget[] {
        return (
            availableWidgets
                .filter((widget) => new RegExp(`<${widget.id}[> ]`).test(view.html))
                .filter(
                    // We want either...
                    (widget) =>
                        // ...the overriding widget (naming this view's ID as `template`), or...
                        widget.template?.includes(view.id) ||
                        // ...the default widget when there is no overriding widget.
                        (!widget.template?.length &&
                            availableWidgets
                                .filter((w) => w.id === widget.id)
                                .every((w) => !w.template?.includes(view.id))),
                )
                // Sort widgets by order of appearance, so the list can be used to rotate through
                // widgets in a meaningful way.
                .sort((a, b) => view.html.indexOf(a.id) - view.html.indexOf(b.id))
        );
    }

    private meetsCondition(
        widget: MdsWidget,
        nodes: Node[] = this.nodes$.value,
        values: MdsExtendedValues = this.values$.value,
        obeyDynamic = false,
    ): boolean {
        if (!widget.condition) {
            return true;
        } else if (widget.condition.type === 'PROPERTY') {
            if (widget.condition.dynamic) {
                if (!obeyDynamic) {
                    return true;
                }
                const condition = widget.condition;
                const pattern = condition.pattern ? new RegExp(`^(?:${condition.pattern})$`) : null;
                return nodes
                    ? nodes.some((n) =>
                          // An unset property must be tested as an empty string: `test(undefined)`
                          // would check the literal "undefined" and never match a real pattern.
                          pattern.test(n.properties[condition.value]?.join(', ') ?? ''),
                      ) !== condition.negate
                    : values
                    ? widget.condition.negate === !values[widget.condition.value]
                    : true;
            }
            if (nodes) {
                return nodes.every(
                    (node) => widget.condition.negate === !node.properties[widget.condition.value],
                );
            } else if (values) {
                return widget.condition.negate === !values[widget.condition.value];
            } else {
                throw new Error(`Condition check was called without data provided: ${widget.id}`);
            }
        } else if (widget.condition.type === 'TOOLPERMISSION') {
            const result =
                widget.condition.negate ===
                !this.loginInfo?.toolPermissions?.includes(widget.condition.value);
            if (!result) {
                // tslint:disable-next-line:no-console
                console.info(
                    'hide widget ' +
                        widget.id +
                        ' because toolpermission ' +
                        widget.condition.value +
                        ' condition not matched',
                );
            }
            return result;
        }
        throw new Error(`Unsupported condition type: ${widget.condition.type}`);
    }

    private async getNodeValuePairs(): Promise<{ node: Node; values: Values }[]> {
        return Promise.all(
            this.nodes$.value.map(async (node) => ({
                node,
                values: await this.getValues(node),
            })),
        );
    }

    private async saveSuggestions(): Promise<void> {
        const suggestionsObject = this.suggestions.filter(
            (s) => s.nodeId === this.nodes$.value[0].ref.id,
        )?.[0].suggestions;
        const suggestions: SuggestionResponseDto[] = Object.keys(suggestionsObject)
            .map((key) => suggestionsObject[key])
            .reduce((a, b) => a.concat(b));

        const accepted = suggestions.filter((s) => s.status === 'ACCEPTED').map((s) => s.id);
        const declined = suggestions.filter((s) => s.status === 'DECLINED').map((s) => s.id);
        try {
            if (accepted.length) {
                await this.suggestionsService
                    .updateStatus({
                        repository: HOME_REPOSITORY,
                        node: this.nodes$.value[0].ref.id,
                        id: accepted,
                        status: 'ACCEPTED',
                    })
                    .toPromise();
            }
            if (declined.length) {
                await this.suggestionsService
                    .updateStatus({
                        repository: HOME_REPOSITORY,
                        node: this.nodes$.value[0].ref.id,
                        id: declined,
                        status: 'DECLINED',
                    })
                    .toPromise();
            }
        } catch (e) {}
        return null;
    }

    private getNewPropertyValue(widget: Widget, oldPropertyValue?: string[]): string[] {
        if (
            this.editorMode === 'nodes' &&
            !widget.getHasChanged() &&
            !widget.getHasUnsavedDefault()
        ) {
            return null;
        } else if (!widget.meetsDynamicCondition.value) {
            return null;
        } else if (!this.editorBulkMode.isBulk) {
            return widget.getValue();
        } else {
            switch (widget.getBulkMode()) {
                case 'no-change':
                    return null;
                case 'append':
                    return removeDuplicates([...(oldPropertyValue ?? []), ...widget.getValue()]);
                case 'replace':
                    return removeDuplicates([
                        ...(oldPropertyValue ?? []).filter((value) =>
                            widget.getIndeterminateValues()?.includes(value),
                        ),
                        ...widget
                            .getValue()
                            .filter((value) => !widget.getIndeterminateValues()?.includes(value)),
                    ]);
            }
        }
    }

    private calculateCompletionStatus(
        widgets: Widget[],
        nativeWidgets: NativeWidgetCompletion[] = [],
    ): CompletionStatus {
        return Object.values(RequiredMode)
            .filter((requiredMode) => requiredMode !== RequiredMode.Ignore)
            .reduce((acc, requiredMode) => {
                acc[requiredMode] = this.getCompletionStatusEntry(
                    widgets,
                    requiredMode,
                    nativeWidgets,
                );
                return acc;
            }, {} as CompletionStatus);
    }

    private getCompletionStatusEntry(
        widgets: Widget[],
        requiredMode: RequiredMode,
        nativeWidgets: NativeWidgetCompletion[] = [],
    ): CompletionStatusEntry {
        const total = widgets.filter(
            (widget) =>
                widget.definition.isRequired === requiredMode &&
                this.meetsCondition(widget.definition, this.nodes$.value, this.values$.value, true),
        );
        const widgetCompletion: CompletionStatusField[] = total.map((widget) => {
            return {
                widget,
                isCompleted: !!widget.getValue()?.[0],
            };
        });
        // native widgets (e.g. author) declare their required mode via `isRequired`, whose string
        // values match `RequiredMode`. A non-empty native widget counts as completed.
        const nativeCompletion: CompletionStatusField[] = nativeWidgets
            .filter((nativeWidget) => nativeWidget.isRequired === requiredMode)
            .map((nativeWidget) => ({ isCompleted: !nativeWidget.isEmpty }));
        const fields = [...widgetCompletion, ...nativeCompletion];
        return {
            total: fields.length,
            completed: fields.filter((field) => field.isCompleted).length,
            fields,
        };
    }

    /**
     * update currently used nodes with new data
     * (e.g when some metadata has changed outside of the current context)
     */
    updateNodes(nodes: Node[]) {
        this.nodes$.next(
            this.nodes$.value.map((n1) => {
                return (
                    nodes.find((n2) => n1.ref.id === n2.ref.id && n1.ref.repo === n2.ref.repo) || n1
                );
            }),
        );
        // update current values to propagate to @MdsWidgetComponent
        if (this.nodes$.value.length === 1) {
            this.values$.next(this.nodes$.value[0].properties);
        }
    }

    resetWidgets() {
        this.nativeWidgets.next([]);
    }

    /**
     * Returns a list of properties for which the MDS editor requires facet values.
     *
     * The observable continues to emit updates as long as the mds editor is alive.
     *
     * Emits `null` while the mds editor is (re-)initializing.
     */
    getNeededFacets(): Observable<string[]> {
        return this._new_initializingStateSubject.pipe(
            map((state) => {
                if (state === 'complete') {
                    return this.getNeededFacetsInstant();
                } else {
                    return null;
                }
            }),
            distinctUntilChanged(),
        );
    }

    // TODO: The facet subscriptions could be registered by the widgets themselves, but since the
    // widget components might not be initialized in time, we would need a layer of widget-specific
    // services that handle these things.
    private getNeededFacetsInstant(): string[] {
        const facets = this.widgets.value
            .filter((widget) => this.needsFacets(widget))
            .map((widget) => widget.definition.id);
        return removeDuplicates(facets);
    }

    /** Wether the given widget needs facet values for its property to be passed to `mds-editor`. */
    private needsFacets(widget: Widget): boolean {
        return (
            widget.relation === 'suggestions' ||
            [
                'facetList',
                // Add any widget types that need facet values to this list.
            ].includes(widget.definition.type)
        );
    }

    /**
     * Set all widget values from outside.
     *
     * Methods and functions with the `_new_` prefix are introducing a new system of tracking
     * values, which is currently **not** broadly **supported**.
     */
    _new_setValues(values: Values): void {
        this._new_inputValuesSubject.next(values);
        // for (const widget of this.widgets.value) {
        //     console.log('widget', widget, values?.[widget.definition.id]);
        //     widget.setValue(values?.[widget.definition.id] ?? null);
        // }
    }

    private register_new_inputValuesSubject(): void {
        this._new_inputValuesSubject.subscribe((values) => this._new_valuesSubject.next(values));
    }

    private register_new_valuesChange(): void {
        this._new_initializingStateSubject
            .pipe(
                // Don't emit values while initializing. Wait for all widgets to propagate any
                // default values and value changes due to constraints and then emit a single time.
                switchMap((state) => (state === 'complete' ? this._new_valuesSubject : EMPTY)),
                // Skip the initial `null` value.
                filter((values) => values !== null),
                // Don't emit values set from outside.
                filter((values) => values !== this._new_inputValuesSubject.value),
            )
            .subscribe((values) => this._new_valuesChange.emit(values));
    }

    private _new_patchValues(values: Values): void {
        this._new_valuesSubject.next({
            ...(this._new_valuesSubject.value ?? {}),
            ...values,
        });
    }
    focusWidget(id: string): void {
        this.widgets.value.filter((w) => w.definition.id === id)?.[0]?.focusTrigger?.next();
    }
    focusFirstWidget(): void {
        for (const widget of this.widgets.value) {
            if (widget.focusTrigger.observers.length > 0) {
                widget.focusTrigger.next();
                break;
            }
        }
    }

    /**
     * save content. Only works in inline mode
     */
    async saveContent(file: File, comment: string) {
        if (this.editorMode !== 'inline' || this.nodes$.value?.length !== 1) {
            throw new UserPresentableError('MDS.ERROR_NOT_SUPPORTED_IN_MODE');
        }
        const node = await this.mdsEditorCommonService.saveNodeContent(
            this.nodes$.value[0],
            file,
            comment,
        );
        this.nodes$.next([node]);
        return node;
    }
    async saveWidgetValue(widget: Widget) {
        const nodes = this.nodes$.value;
        if (nodes?.length !== 1) {
            throw new Error('saveWidgetValue can not be called without exactly one node present!');
        }
        await this.mdsEditorCommonService.saveNodeProperty(
            nodes[0],
            widget.definition.id,
            widget.getValue(),
        );
        if (widget.getValue()?.length) {
            nodes[0].properties[widget.definition.id] = widget.getValue();
        } else {
            delete nodes[0].properties[widget.definition.id];
        }
        this.nodes$.next(nodes);
    }

    /**
     *
     * update the state of a suggestion
     * this method does currently NOT work in bulk!
     */
    updateSuggestionState(widgetId: string, modified: SuggestionResponseDto) {
        if (this.editorBulkMode?.isBulk) {
            throw new Error('Not supported in bulk');
        }
        const nodeId = this.nodes$.value[0].ref.id;
        //  this method does currently
        const suggestionData = this.suggestions.some((s) => s.nodeId === nodeId);
        if (!suggestionData) {
            this.suggestions.push({
                nodeId: nodeId,
                suggestions: {},
            });
        }
        let suggestionWidget = this.suggestions.filter((s) => s.nodeId === nodeId)?.[0].suggestions[
            widgetId
        ];
        if (!suggestionWidget) {
            this.suggestions.filter((s) => s.nodeId === nodeId)[0].suggestions[widgetId] = [];
        }
        suggestionWidget = this.suggestions.filter((s) => s.nodeId === nodeId)?.[0].suggestions[
            widgetId
        ];
        let suggestion = suggestionWidget.find((s) => s.id === modified.id);
        if (!suggestion) {
            const suggestionCopy = Helper.deepCopy(modified);
            suggestionWidget.push(suggestionCopy);
        }
        return suggestionWidget;
    }

    /**
     * observe the current mds state
     * this state is supposed to be saved & restored by the widgets
     * in case a navigation occurs
     */
    observeState(): BehaviorSubject<MdsState> {
        return this.state$;
    }
    resetState(state: MdsState) {
        this.state$.next(state);
    }

    observeWidgetState(widget: string): Observable<any> {
        return this.state$.pipe(map((s) => s.widgets[widget], distinctUntilChanged()));
    }

    /**
     * let this widget store state data that can be restored vai observeWidgetState
     * after a navigation was done
     * currently used for the search page
     */
    putWidgetState(widget: string, data: any) {
        this.state$.value.widgets[widget] = Helper.deepCopy(data);
        this.state$.next(this.state$.value);
    }

    /**
     * replace: Replace the given element
     * append: Append it at the given elment, but do not delete the element
     */
    public injectWidget(
        widget: Widget,
        element: Element,
        widgetComponent: Type<Object>,
        mode: 'append' | 'replace' | 'child' = 'replace',
        view?: MdsEditorViewComponent,
        container?: ElementRef<HTMLDivElement>,
    ): {
        htmlElement: HTMLElement;
        instance: MdsEditorWidgetBase;
    } {
        return this.ngZone.runOutsideAngular<any>(() => {
            element = replaceElementWithDiv(element, mode);
            const htmlRef = container?.nativeElement.querySelector(
                widget.definition.id.replace(':', '\\:'),
            );
            if (widgetComponent === undefined) {
                return this.uiService.injectAngularComponent(
                    this.containerRef,
                    MdsEditorWidgetErrorComponent,
                    element,
                    {
                        widgetName: widget.definition.caption,
                        reason: `Widget for type ${widget.definition.type} is not implemented`,
                    },
                    { replace: false },
                    view?.injector,
                ).instance;
            } else if (widgetComponent === null) {
                return null;
            }
            return {
                htmlElement: element,
                instance: this.uiService.injectAngularComponent(
                    this.containerRef,
                    widgetComponent,
                    element,
                    {
                        widget,
                        view,
                    },
                    { replace: false },
                    view?.injector,
                ).instance,
            };
        });
    }

    private registerLoginInfo() {
        this.authenticationService
            .observeLoginInfo()
            .pipe(takeUntil(this.destroyed$))
            .subscribe((info) => (this.loginInfo = info));
    }

    private async updateHasAi(): Promise<void> {
        const aiSupport = await this.featuresHelperService.hasUserAISupport();
        this.hasAi.next(
            aiSupport &&
                this.suggestionsSupported &&
                this.editorMode === 'nodes' &&
                this.groupId === 'io',
        );
    }

    patchExtendedValue(id: string, value: MdsExtendedValue) {
        if (this.extendedValues$.value) {
            this.extendedValues$.value[id] = value;
            this.extendedValues$.next(this.extendedValues$.value);
        }
    }

    /**
     * register a custom (DOM) location for a given widget id
     * Please note that this method currently only supports regular widget (not native widgets)
     * Also note that the location must be registered BEFORE inflating, afterwards, the widget won't be moved
     * This is useful if you want to extract a specific widget/input field to a different page location
     */
    registerWidgetLocation(details: WidgetLocation) {
        const current = this.widgetLocations.find((w) => w.id === details.id);
        if (current) {
            current.ref = details.ref;
        } else {
            this.widgetLocations.push(details);
        }
    }
}

function arraysAreEqual<T>(arrays: T[][]) {
    if (arrays.length === 0) {
        return true;
    } else {
        return arrays.slice(1).every((array) => arrayIsEqual(arrays[0], array));
    }
}

function arrayIsEqual<T>(lhs: readonly T[], rhs: readonly T[]): boolean {
    if (!lhs && !rhs) {
        return true;
    } else if (!lhs || !rhs) {
        return false;
    } else if (lhs.length !== rhs.length) {
        return false;
    } else {
        return lhs.every((value, index) => rhs[index] === value);
    }
}

function removeDuplicates<T>(array: T[]): T[] {
    return array.filter((value, index) => array.indexOf(value) === index);
}
