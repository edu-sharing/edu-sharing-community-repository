import {
    ChangeDetectorRef,
    Component,
    EventEmitter,
    HostBinding,
    inject,
    Input,
    OnChanges,
    OnDestroy,
    OnInit,
    Output,
    SimpleChanges,
    TemplateRef,
    ChangeDetectionStrategy,
} from '@angular/core';
import { Node, SearchService } from 'ngx-edu-sharing-api';
import { Subject } from 'rxjs';
import { first } from 'rxjs/operators';
import { RestConstants } from '../../../../core-module/core.module';
import { Toast } from '../../../../services/toast';
import { MdsEditorInstanceService } from '../mds-editor-instance.service';
import { DUPLICATE_NODE_NAME_ERROR, isDuplicateNodeNameError } from '../../../../util/rest-errors';
import {
    BulkBehavior,
    EditorMode,
    EditorType,
    MdsWidget,
    UserPresentableError,
    Values,
} from '../../types/types';
import { valuesDictIsEquivalent } from './values-dict-is-equivalent';
import { MdsEditorInstanceServiceAbstract, MdsExtendedValues } from 'ngx-edu-sharing-ui';

/**
 * Wrapper component to select between the legacy `<es-mds>` component and the Angular-native
 * `<es-mds-editor>`.
 *
 * Input properties have to be stable after initialization.
 *
 * In case <es-mds-editor> is selected, do some data preprocessing.
 */
@Component({
    selector: 'es-mds-editor-wrapper',
    templateUrl: './mds-editor-wrapper.component.html',
    styleUrls: ['./mds-editor-wrapper.component.scss'],
    providers: [
        MdsEditorInstanceService,
        { provide: MdsEditorInstanceServiceAbstract, useExisting: MdsEditorInstanceService },
    ],
    changeDetection: ChangeDetectionStrategy.Eager,
    standalone: false,
})
export class MdsEditorWrapperComponent implements OnInit, OnChanges, OnDestroy {
    mdsEditorInstance = inject(MdsEditorInstanceService);
    private changeDetectorRef = inject(ChangeDetectorRef);
    private toast = inject(Toast);
    private search = inject(SearchService);

    // tslint:disable: no-output-on-prefix  // Keep API compatibility.

    @Input() addWidget = false;
    @Input() allowReplacing = true;
    @Input() bulkBehaviour = BulkBehavior.Default;
    /**
     * edit exactly these widgets of the mds (in this order) instead of an mds group, e.g. a field
     * list configured outside of the mds. Takes precedence over `groupId`
     */
    @Input() widgetIds: string[];
    /** bulk mode (keep / replace per widget) even for a single node */
    @Input() forceBulk = false;
    /** bulk mode: offer "append" next to "replace" for multi value widgets */
    @Input() bulkAppend = false;
    /** all widgets optional, e.g. values that only complement an existing node */
    @Input() ignoreRequired = false;
    /**
     * content of the host under every widget (context: the widget id as `$implicit`), e.g. the
     * original value of a field the host replaces
     */
    @Input() set widgetFooter(template: TemplateRef<{ $implicit: string }> | null) {
        this.mdsEditorInstance.widgetFooter = template ?? null;
    }
    @Input() create: string;
    @Input() currentValues: MdsExtendedValues;
    /**
     * interactively called when any values are changed (evenn if user did not use SAVE event, use done for that)
     */
    @Output() currentValuesChange = new EventEmitter<Values>();
    @Output() currentValuesExtendedChange = new EventEmitter<MdsExtendedValues>();
    @Input() customTitle: string;
    @Input() embedded = false;
    @Input() extended = false;
    @Input() groupId: string;
    @Input() invalidate: boolean;
    @Input() labelNegative = 'CANCEL';
    @Input() labelPositive = 'SAVE';
    @Input() toastOnSave = 'WORKSPACE.EDITOR.UPDATED';
    @Input() mode: 'search' | 'default' = 'default';
    @Input() nodes: Node[];
    /**
     * only if param nodes is used: Shall the metadata for all nodes be re-fetched from the api
     * when false, the given node properties are already considered valid/recent
     */
    @Input() nodeRefetch = true;
    @Input() graphqlIds: string[];
    @Input() parentNode: Node;
    @Input() priority = 1;
    @Input() repository = RestConstants.HOME_REPOSITORY;
    @Input() editorMode: EditorMode;
    @HostBinding('class')
    get editorModeClass(): string {
        return this.editorMode ? `mds-editor-mode-${this.editorMode}` : '';
    }
    @Input() setId: string;
    /**
     * Filters that should be applied in addition to the MDS's own values when fetching remote
     * values to be suggested to the user.
     *
     * Currently applied only if `editorMode === 'search'`.
     */
    @Input() set externalFilters(values: Values) {
        this.mdsEditorInstance.externalFilters = values;
    }

    @Output() extendedChange = new EventEmitter();
    @Output() cancelMds = new EventEmitter();
    /**
     * user saved all data or nodes
     */
    @Output() done = new EventEmitter<Node[] | Values>();
    @Output() mdsLoaded = new EventEmitter();
    @Output() openContributor = new EventEmitter();
    /**
     * @DEPRECATED old mds only
     */
    @Output() openLicense = new EventEmitter();
    @Output() openTemplate = new EventEmitter();

    // Internal state.
    isLoading = true;
    editorType: EditorType;

    private destroyed$ = new Subject<void>();
    private values: Values;

    getInstanceService() {
        return this.mdsEditorInstance;
    }
    ngOnChanges(changes: SimpleChanges) {
        if (changes.nodes && !changes.nodes.firstChange) {
            this.ngOnInit();
        }
    }

    ngOnInit(): void {
        // For compatibility reasons, we wait for `loadMds()` to be called before initializing when
        // `nodes` is undefined.
        //
        // TODO: Make sure that inputs are ready when this component is initialized and remove calls
        // to `loadMds()`.
        if (this.graphqlIds || this.nodes || this.currentValues) {
            void this.init();
        }
        this.mdsEditorInstance.values.subscribe((values) => {
            this.values = values;
            this.currentValuesChange.emit(values);
        });
        this.mdsEditorInstance.extendedValues.subscribe((values) => {
            this.currentValuesExtendedChange.emit(values);
        });

        if (!this.embedded) {
            throw new Error(
                'Non-embedded use of mds-editor-wrapper has been deprecated in favor of mds-editor-dialog. ' +
                    'Please migrate.',
            );
        }
    }

    ngOnDestroy(): void {
        this.destroyed$.next();
        this.destroyed$.complete();
    }

    /** @deprecated compatibility to legacy `mds` component */
    handleKeyboardEvent(event: KeyboardEvent): boolean {
        switch (this.editorType) {
            case 'angular':
                // Tell the outer component that we handle all keyboard events. This prevents the
                // dialog to be closed from outside on Escape without confirmation.
                return true;
            default:
                console.warn('handleKeyboardEvent() was called before init finished');
                return null;
        }
    }

    async getValues(node: Node = null): Promise<{ [property: string]: string[] }> {
        switch (this.editorType) {
            case 'angular':
                return this.mdsEditorInstance.getValues(node);
            default:
                console.warn('getValues() was called before init finished');
                return null;
        }
    }

    /**
     * @deprecated compatibility to legacy `mds` component
     *
     * Use `getValues()`
     */
    async saveValues(): Promise<{ [property: string]: string[] }> {
        switch (this.editorType) {
            case 'angular':
                const values = await this.mdsEditorInstance.getValues();
                this.done.emit(values);
                return values;
            default:
                console.warn('saveValues() was called before init finished');
                return null;
        }
    }

    /** @deprecated compatibility to legacy `mds` component */
    get currentWidgets(): MdsWidget[] {
        switch (this.editorType) {
            case 'angular':
                return this.mdsEditorInstance.widgets.value.map((widget) => widget.definition);
            default:
                console.warn('get currentWidgets() was called before init finished');
                return null;
        }
    }

    /**
     * @deprecated compatibility to legacy `mds` component
     *
     * Use `reInit()` and make sure inputs are prepared before calling.
     * Does not work properly for the angular based variant!
     */
    loadMds(onlyLegacy = false): void {
        // In case of `SearchComponent`, `currentValues` is not ready when `loadMds` is called. So
        // we wait tick before initializing.
        setTimeout(() => {
            // Re-inits the MDS if needed, otherwise pretends to do so.
            if (
                this.editorType === 'angular' &&
                this.groupId === this.mdsEditorInstance.groupId &&
                this.setId === this.mdsEditorInstance.mdsId &&
                this.repository === this.mdsEditorInstance.repository &&
                valuesDictIsEquivalent(this.currentValues, this.values)
            ) {
                // Don't need to re-init
                this.loadMdsAfterInit(onlyLegacy);
            } else {
                void this.init().then(() => {
                    this.loadMdsAfterInit(onlyLegacy);
                });
            }
        });
    }

    private loadMdsAfterInit(onlyLegacy: boolean): void {
        switch (this.editorType) {
            case 'angular':
                if (onlyLegacy) {
                    return;
                }
                this.mdsEditorInstance.mdsDefinition$
                    .pipe(first((definition) => definition !== null))
                    .subscribe((definition) => this.mdsLoaded.emit(definition));
        }
    }

    async onSave(): Promise<Node[] | Values | 'no-changes' | 'validation-error'> {
        this.isLoading = true;
        try {
            if (!this.mdsEditorInstance.getCanSave()) {
                // no changes, behave like close
                if (this.mdsEditorInstance.getIsValid()) {
                    this.done.emit(this.nodes);
                    return 'no-changes';
                } else {
                    console.warn(
                        "The following widgets are required but don't have a value: ",
                        this.mdsEditorInstance
                            .getCompletitonStatus()
                            .mandatory.fields.filter((f) => !f.isCompleted)
                            .map((f) => f.widget?.definition.id ?? 'author'),
                    );
                    this.mdsEditorInstance.showMissingRequiredWidgets();
                }
                return 'validation-error';
            }
            const updatedNodes = await this.mdsEditorInstance.save();
            if (this.toastOnSave) {
                this.toast.toast(this.toastOnSave);
            }
            this.done.emit(updatedNodes);
            return updatedNodes;
        } catch (error) {
            if (isDuplicateNodeNameError(error)) {
                // a name conflict is a user error: keep the editor open and let the user fix the name
                error?.preventDefault?.();
                this.toast.error(null, DUPLICATE_NODE_NAME_ERROR);
                this.mdsEditorInstance.focusWidget(RestConstants.CM_NAME);
                return 'validation-error';
            }
            if (
                error?.error?.error?.endsWith(
                    RestConstants.CONTENT_FILE_EXTENSION_VERIFICATION_EXCEPTION,
                )
            ) {
                this.handleError(
                    new UserPresentableError('MDS.ERROR_FILE_EXTENSION_VERIFICATION_EXCEPTION'),
                );
            } else {
                this.handleError(error);
            }
            return 'validation-error';
        } finally {
            this.isLoading = false;
        }
    }

    async reInit(): Promise<void> {
        return this.init();
    }

    private async init(): Promise<void> {
        if (this.mdsEditorInstance.mdsInflatedValue) {
            this.mdsEditorInstance.mdsInflated.next(false);
        }
        this.isLoading = true;
        try {
            this.mdsEditorInstance.customWidgetIds = this.widgetIds?.length ? this.widgetIds : null;
            this.mdsEditorInstance.ignoreRequired = this.ignoreRequired;
            const groupId = this.mdsEditorInstance.customWidgetIds
                ? MdsEditorInstanceService.CUSTOM_GROUP_ID
                : this.groupId;
            const config = {
                groupId,
                refetch: this.nodeRefetch,
                bulkBehavior: this.bulkBehaviour,
                editorMode: this.editorMode ?? 'nodes',
                forceBulk: this.forceBulk,
                allowAppend: this.bulkAppend,
            };
            /*if (this.graphqlIds) {
                this.editorType = await this.mdsEditorInstance.initWithGraphqlData(
                    this.graphqlIds,
                    config,
                );
            } else */ if (this.nodes) {
                this.editorType = await this.mdsEditorInstance.initWithNodes(this.nodes, config);
            } else {
                try {
                    this.editorType = await this.mdsEditorInstance.initWithoutNodes(
                        groupId,
                        this.setId,
                        this.repository,
                        this.editorMode ?? 'search',
                        this.currentValues,
                    );
                } catch (e) {
                    return;
                }
            }
            if (!this.editorType) {
                console.info(
                    `mds ${this.setId} at ${this.repository} did not specify any rendering type (group ${this.groupId})`,
                );
                this.editorType = 'angular';
            }
            this.mdsLoaded.emit(this.mdsEditorInstance.mdsDefinition$.value);
        } catch (error) {
            this.handleError(error);
        } finally {
            this.isLoading = false;
            // hosts that are not checked on every change would keep showing the loading state
            this.changeDetectorRef.markForCheck();
        }
    }

    private handleError(error: any): void {
        console.error(error);
        if (error instanceof UserPresentableError) {
            this.toast.error(null, error.message);
        } else {
            this.toast.error(error);
        }
        this.cancelMds.emit();
    }
}
