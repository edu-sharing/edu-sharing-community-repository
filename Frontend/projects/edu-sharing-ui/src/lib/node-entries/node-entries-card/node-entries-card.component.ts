import {
    ApplicationRef,
    Component,
    Input,
    OnChanges,
    OnInit,
    SimpleChanges,
    ViewChild,
    inject,
    ChangeDetectionStrategy,
} from '@angular/core';
import { MatMenuTrigger } from '@angular/material/menu';
import { ClickSource, InteractionType } from '../entries-model';
import { NodeEntriesTemplatesService } from '../node-entries-templates.service';
import { UIService } from '../../services/ui.service';
import { CustomFieldSpecialType, NodeEntriesGlobalService } from '../node-entries-global.service';
import { Target } from '../../types/option-item';
import { NodeEntriesService } from '../../services/node-entries.service';
import { NodeHelperService } from '../../services/node-helper.service';
import {
    AuthenticationService,
    ConfigService,
    Node,
    RestConstants,
    ScopesService,
} from 'ngx-edu-sharing-api';
import { ColorHelper, PreferredColor } from '../../util/color-helper';
import { take } from 'rxjs/operators';
import { DropdownComponent } from '../../dropdown/dropdown.component';
import { Toast } from '../../services/abstract/toast.service';
import { BehaviorSubject } from 'rxjs';

@Component({
    selector: 'es-node-entries-card',
    templateUrl: 'node-entries-card.component.html',
    styleUrls: ['node-entries-card.component.scss'],
    changeDetection: ChangeDetectionStrategy.Eager,
    standalone: false,
})
export class NodeEntriesCardComponent<T extends Node> implements OnChanges, OnInit {
    entriesService = inject<NodeEntriesService<T>>(NodeEntriesService);
    nodeHelper = inject(NodeHelperService);
    applicationRef = inject(ApplicationRef);
    configService = inject(ConfigService);
    authenticationService = inject(AuthenticationService);
    templatesService = inject(NodeEntriesTemplatesService, { optional: true });
    nodeEntriesGlobalService = inject(NodeEntriesGlobalService, { optional: true });
    private toast = inject(Toast, { optional: true });
    private scopesService = inject(ScopesService);

    readonly InteractionType = InteractionType;
    readonly Target = Target;
    readonly ClickSource = ClickSource;
    readonly CustomFieldSpecialType = CustomFieldSpecialType;
    @Input() dropdown: DropdownComponent;

    @ViewChild('menuTrigger') menuTrigger: MatMenuTrigger;

    @Input() node: T;
    dropdownLeft: number;
    dropdownTop: number;
    showRatings = new BehaviorSubject(false);
    isCollection: boolean;

    ngOnChanges(changes: SimpleChanges): void {
        this.isCollection = this.nodeHelper.isNodeCollection(changes.node?.currentValue);
    }

    getTextColor() {
        return ColorHelper.getPreferredColor(this.node.collection.color) === PreferredColor.Black
            ? '#000'
            : '#fff';
    }
    hasDropdownOptions() {
        return this.entriesService.options?.[Target.List]?.some(
            (o) => o.isEnabled && !o.showAlways,
        );
    }
    optionsOnCard() {
        const options = this.entriesService.options?.[Target.List];
        const always = options?.filter((o) => o.showAlways);
        if (always?.some((o) => o.showCallback([this.node]))) {
            return always;
        }
        // we do NOT show any additional actions
        return [];
        // return options.filter((o) => o.showAsAction && o.showCallback(this.node)).slice(0, 3);
    }

    openContextmenu(event: MouseEvent | Event, node: T) {
        event.stopPropagation();
        event.preventDefault();
        if (!this.dropdown) {
            // Call `preventDefault()` even when there is no menu, so we can use `cdkDrag` with a
            // start delay without being interrupted by the standard long-tap action.
            return;
        }
        if (event instanceof MouseEvent) {
            ({ clientX: this.dropdownLeft, clientY: this.dropdownTop } = event);
        } else {
            ({ x: this.dropdownLeft, y: this.dropdownTop } = (
                event.target as HTMLElement
            ).getBoundingClientRect());
        }
        if (UIService.isMobileWidth()) {
            this.entriesService.openDropdown(this.dropdown, node, () =>
                this.dropdown.triggerBottomSheet(),
            );
        } else {
            this.entriesService.openDropdown(this.dropdown, node, () =>
                this.menuTrigger.openMenu(),
            );
        }
    }

    /**
     * Clicks on the metadata values, which sit above the title button's stretched click area so
     * their tooltips stay reachable. Clicks on the button itself are handled by the button.
     */
    onBodyClick(event: MouseEvent, kind: 'click' | 'dblclick') {
        const target = event.target as HTMLElement;
        if (target.closest('.card-body-action')) {
            return;
        }
        if (kind === 'click') {
            this.entriesService.onClicked({
                event,
                element: this.node,
                source: ClickSource.Metadata,
            });
        } else {
            this.entriesService.dblClickItem.emit({
                element: this.node,
                source: ClickSource.Metadata,
            });
        }
    }
    getVisibleColumns() {
        return this.entriesService.columns?.filter((c) => c.visible);
    }

    async openMenu(node: T) {
        if (UIService.isMobileWidth()) {
            this.entriesService.openDropdown(this.dropdown, node, () =>
                this.dropdown.triggerBottomSheet(),
            );
        } else {
            this.entriesService.openDropdown(this.dropdown, node);
        }
    }

    async ngOnInit() {
        await this.configService.observeConfig().pipe(take(1)).toPromise();
        this.showRatings.next(
            this.configService.instant('rating.mode', 'none') !== 'none' &&
                (await this.authenticationService.hasToolpermission(
                    RestConstants.TOOLPERMISSION_RATE_READ,
                )),
        );
    }

    /** recommended in the active scope (flag of the scope block, the inventory itself is internal) */
    isRecommended(): boolean {
        return !!this.scopesService.getNodeScope(this.node as Node)?.recommended;
    }

    getTemplate(name: CustomFieldSpecialType) {
        return this.nodeEntriesGlobalService?.getCustomFieldTemplate(
            {
                type: 'NODE',
                name,
            },
            this.node as Node,
        );
    }

    protected readonly UIService = UIService;
}
