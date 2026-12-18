import {
    Component,
    ElementRef,
    EventEmitter,
    HostListener,
    Input,
    Output,
    ViewChild,
    inject,
    ChangeDetectionStrategy,
    OnDestroy,
} from '@angular/core';
import { DomSanitizer, SafeStyle } from '@angular/platform-browser';
import { ConfigService, ConfigTutorial } from 'ngx-edu-sharing-api';
import { AppContainerService, UIAnimation } from 'ngx-edu-sharing-ui';
import { trigger } from '@angular/animations';

interface Box {
    left: number;
    top: number;
    width: number;
    height: number;
}

interface Dimensions {
    size: number;
    x: number;
    y: number;
    /** distance from the center to the edges of the highlighted area */
    halfWidth: number;
    halfHeight: number;
}

@Component({
    selector: 'es-tutorial',
    templateUrl: 'tutorial.component.html',
    styleUrls: ['tutorial.component.scss'],
    animations: [trigger('fade', UIAnimation.fade())],
    changeDetection: ChangeDetectionStrategy.Eager,
    standalone: false,
})
export class TutorialComponent implements OnDestroy {
    private sanitizer = inject(DomSanitizer);
    private appContainer = inject(AppContainerService);
    private configService = inject(ConfigService);

    private static activeTutorial: ElementRef = null;
    /** the instance showing `activeTutorial`, which may move it to another element */
    private static activeOwner: TutorialComponent = null;
    private static PADDING_TOLERANCE = 50;
    /** space between a rectangular highlight and the element */
    private static RECT_PADDING = 12;
    /** least distance of a rectangular highlight to the edges of the window */
    private static RECT_EDGE_GAP = 4;
    /** marks the highlighted element, so floating controls above the darkened area can keep it */
    static readonly TARGET_CLASS = 'es-tutorial-target';

    @ViewChild('tutoral') tutorial: ElementRef;

    @Input() rgbColor = [0, 0, 0];
    @Input() showSkip = true;
    @Input() heading: string;
    @Input() description: string;
    /**
     * guided mode: only the highlighted area is usable, a fixed button in the corner closes the
     * tutorial and its text is centred in the largest free space beside the highlight
     */
    @Input() interactive = false;
    @Input() showNext = true;
    @Input() nextLabel = 'NEXT';
    @Input() skipLabel = 'SKIP';
    /** a second button beside "next" that ends the tutorial like skip */
    @Input() secondaryLabel: string = null;
    /** remember a finished tutorial by its heading in this browser and never show it again */
    @Input() showOnlyOnce = true;
    /** a circle around the element's center, or a rectangle following its edges */
    @Input() shape: 'circle' | 'rect' = 'circle';
    config: ConfigTutorial;
    @Input() set element(element: ElementRef) {
        void this.setElement(element);
    }
    @Output() next = new EventEmitter<void>();
    @Output() skip = new EventEmitter<void>();

    background: SafeStyle;
    /** the rectangular highlight, darkening everything around it by its shadow */
    spotlight: { left: number; top: number; width: number; height: number; shadow: string } = null;
    /** in guided mode, transparent areas around the highlight catching clicks and scrolling */
    clickShields: Box[] = [];
    show = false;
    pos: {
        left?: string;
        top?: string;
        width?: string;
    } = {};

    private interval: any;
    private requestedElement: ElementRef = null;
    private markedTarget: HTMLElement = null;

    @HostListener('document:keydown', ['$event'])
    handleKeyboardEvent(event: KeyboardEvent) {
        if (event.key === 'Escape' && this.show) {
            if (this.interactive) {
                this.doSkip();
            } else {
                this.doNext();
            }
            event.preventDefault();
            event.stopPropagation();
        }
    }

    wasTutorialShown(heading: string) {
        const item = localStorage.getItem('TUTORIAL.' + heading);
        return item;
    }

    setTutorialShown(heading: string) {
        localStorage.setItem('TUTORIAL.' + heading, 'true');
    }

    finish() {
        if (this.showOnlyOnce) {
            this.setTutorialShown(this.heading);
        }
        this.release();
    }

    ngOnDestroy(): void {
        this.release();
    }

    onBackgroundClick() {
        if (!this.interactive) {
            this.doNext();
        }
    }

    doSkip() {
        this.finish();
        this.skip.emit();
    }

    doNext() {
        this.finish();
        this.next.emit();
    }

    private async setElement(element: ElementRef) {
        this.requestedElement = element;
        this.config = await this.configService.get<ConfigTutorial>('tutorial', { enabled: true });
        if (!this.config?.enabled || element !== this.requestedElement) {
            return;
        }
        if (!element) {
            // hides a tutorial on display, which may show again once an element is set
            this.release();
            return;
        }
        if (!element.nativeElement) {
            console.warn(
                'Provided tutorial element does not have a native element. ' +
                    'Maybe you need to use esElementRef to get the right template variable. ' +
                    'See https://angular.io/guide/template-reference-variables#how-angular-assigns-values-to-template-variables.',
                element,
            );
            return;
        }
        if (TutorialComponent.activeTutorial && TutorialComponent.activeOwner !== this) {
            setTimeout(() => {
                if (element === this.requestedElement) {
                    void this.setElement(element);
                }
            }, 500);
            return;
        }
        clearInterval(this.interval);
        TutorialComponent.activeTutorial = element;
        TutorialComponent.activeOwner = this;
        this.registerElement(element);
    }

    private registerElement(element: ElementRef): void {
        // FIXME: `setInterval` is quite heavy on Angular's change detection. Avoid if possible.
        this.interval = setInterval(() => {
            if (this.showOnlyOnce && this.wasTutorialShown(this.heading)) {
                this.finish();
                return;
            }
            if (!element || !element.nativeElement) {
                return;
            }
            if (!this.show) {
                this.open();
            }
            this.markTarget(element.nativeElement);
            const dimensions = this.getDimensions(element);
            this.setBackground(dimensions);
            this.setClickShields(dimensions);
            setTimeout(() => {
                this.setPos(dimensions);
            });
        }, 1000 / 30);
    }

    /** moves `TARGET_CLASS` to `element`, the highlighted one; null removes it */
    private markTarget(element: HTMLElement | null): void {
        if (element !== this.markedTarget) {
            this.markedTarget?.classList.remove(TutorialComponent.TARGET_CLASS);
            element?.classList.add(TutorialComponent.TARGET_CLASS);
            this.markedTarget = element;
        }
    }

    private release(): void {
        clearInterval(this.interval);
        this.markTarget(null);
        this.show = false;
        if (TutorialComponent.activeOwner === this) {
            TutorialComponent.activeTutorial = null;
            TutorialComponent.activeOwner = null;
        }
    }

    private open(): void {
        this.show = true;
        setTimeout(() => {
            this.tutorial.nativeElement.focus();
        });
    }

    private getDimensions(element: ElementRef): Dimensions {
        const appContainer = this.appContainer.getScrollContainer();
        const appContainerOffset = this.appContainer.hasScrollContainer()
            ? appContainer.getBoundingClientRect()
            : { left: 0, top: 0 };
        const rect =
            this.shape === 'rect'
                ? this.getVisibleRect(element.nativeElement)
                : element.nativeElement.getBoundingClientRect();
        const size =
            Math.min(
                Math.max(appContainer.clientWidth, appContainer.clientHeight) / 4,
                Math.max(rect.width, rect.height),
            ) / 2;
        const x = rect.left + rect.width / 2 - appContainerOffset.left;
        const y = rect.top + rect.height / 2 - appContainerOffset.top;
        if (this.shape === 'rect') {
            // the padding stays inside the window, so an element at its edge keeps rounded corners
            const padding = TutorialComponent.RECT_PADDING;
            const gap = TutorialComponent.RECT_EDGE_GAP;
            const left = Math.min(rect.left, Math.max(rect.left - padding, gap));
            const right = Math.max(
                rect.right,
                Math.min(rect.right + padding, window.innerWidth - gap),
            );
            const top = Math.min(rect.top, Math.max(rect.top - padding, gap));
            const bottom = Math.max(
                rect.bottom,
                Math.min(rect.bottom + padding, window.innerHeight - gap),
            );
            return {
                size,
                x: (left + right) / 2 - appContainerOffset.left,
                y: (top + bottom) / 2 - appContainerOffset.top,
                halfWidth: (right - left) / 2,
                halfHeight: (bottom - top) / 2,
            };
        }
        return { size, x, y, halfWidth: size, halfHeight: size };
    }

    /** the part of the element that its scrolling ancestors leave visible */
    private getVisibleRect(element: HTMLElement): DOMRect {
        let { left, top, right, bottom } = element.getBoundingClientRect();
        for (let parent = element.parentElement; parent; parent = parent.parentElement) {
            const style = getComputedStyle(parent);
            const bounds = parent.getBoundingClientRect();
            if (style.overflowX !== 'visible') {
                left = Math.max(left, bounds.left);
                right = Math.min(right, bounds.right);
            }
            if (style.overflowY !== 'visible') {
                top = Math.max(top, bounds.top);
                bottom = Math.min(bottom, bounds.bottom);
            }
        }
        return new DOMRect(left, top, Math.max(0, right - left), Math.max(0, bottom - top));
    }

    private setClickShields({ x, y, halfWidth, halfHeight }: Dimensions): void {
        if (!this.interactive) {
            this.clickShields = [];
            return;
        }
        const width = window.innerWidth;
        const height = window.innerHeight;
        const left = Math.max(0, x - halfWidth);
        const right = Math.min(width, x + halfWidth);
        const top = Math.max(0, y - halfHeight);
        const bottom = Math.min(height, y + halfHeight);
        this.clickShields = [
            { left: 0, top: 0, width, height: top },
            { left: 0, top: bottom, width, height: Math.max(0, height - bottom) },
            { left: 0, top, width: left, height: bottom - top },
            { left: right, top, width: Math.max(0, width - right), height: bottom - top },
        ];
    }

    private setBackground({ size, x, y, halfWidth, halfHeight }: Dimensions): void {
        if (this.shape === 'rect') {
            this.background = null;
            this.spotlight = {
                left: x - halfWidth,
                top: y - halfHeight,
                width: halfWidth * 2,
                height: halfHeight * 2,
                shadow: 'rgba(' + this.rgbColor.join(',') + ',0.9) 0 0 0 200vmax',
            };
            return;
        }
        this.spotlight = null;
        this.background = this.sanitizer.bypassSecurityTrustStyle(
            'radial-gradient(circle at ' +
                x +
                'px ' +
                y +
                'px, transparent 0,' +
                'transparent ' +
                size +
                'px,' +
                'rgba(' +
                this.rgbColor[0] +
                ',' +
                this.rgbColor[1] +
                ',' +
                this.rgbColor[2] +
                ',0.9) ' +
                (size + TutorialComponent.PADDING_TOLERANCE / 2) +
                'px,' +
                'rgba(' +
                this.rgbColor[0] +
                ',' +
                this.rgbColor[1] +
                ',' +
                this.rgbColor[2] +
                ',0.9) 70%)',
        );
    }

    /** centres the text in the largest free space beside the highlight that can hold it */
    private setCenteredPos({ x, y, halfWidth, halfHeight }: Dimensions): void {
        const box = this.tutorial.nativeElement.getBoundingClientRect();
        const width = window.innerWidth;
        const height = window.innerHeight;
        const regions: Box[] = [
            { left: x + halfWidth, top: 0, width: width - x - halfWidth, height },
            { left: 0, top: 0, width: x - halfWidth, height },
            { left: 0, top: y + halfHeight, width, height: height - y - halfHeight },
            { left: 0, top: 0, width, height: y - halfHeight },
        ];
        const fitting = regions.filter((r) => r.width >= box.width && r.height >= box.height);
        const region = (fitting.length ? fitting : regions).reduce((a, b) =>
            b.width * b.height > a.width * a.height ? b : a,
        );
        const left = region.left + (region.width - box.width) / 2;
        const top = region.top + (region.height - box.height) / 2;
        this.pos = {
            left: Math.max(0, Math.min(width - box.width, left)) + 'px',
            top: Math.max(0, Math.min(height - box.height, top)) + 'px',
        };
    }

    private setPos(dimensions: Dimensions): void {
        if (!this.tutorial || !this.tutorial.nativeElement) {
            return;
        }
        if (this.interactive) {
            this.setCenteredPos(dimensions);
            return;
        }
        const { x, y, halfWidth, halfHeight } = dimensions;
        const pos = this.tutorial.nativeElement.getBoundingClientRect();
        this.pos = {};
        const space: number[] = [];
        space.push((window.innerWidth - x - halfWidth) * window.innerHeight);
        space.push((window.innerHeight - y - halfHeight) * window.innerWidth);
        space.push((x - halfWidth) * window.innerHeight);
        space.push((y - halfHeight) * window.innerWidth);

        let maxIndex = space.indexOf(Math.max(...space));
        // we prefer a centered region if we are on a big screen
        if (space[1] * 2 > space[0] && y < window.innerHeight / 3) maxIndex = 1;
        let diffX = 0;
        let diffY = 0;
        if (maxIndex === 0) {
            diffX = x + halfWidth;
        }
        if (maxIndex === 1) {
            diffY = y + halfHeight;
        }
        if (maxIndex === 2) {
            diffX = 1;
        }
        if (maxIndex === 3) {
            diffY = 1;
        }
        if (diffX > 0) {
            this.pos.left = Math.min(window.innerWidth - pos.width, diffX) + 'px';
            this.pos.top = Math.max(0, window.innerHeight / 2 - pos.height / 2) + 'px';
            this.pos.width = window.innerWidth - y - halfWidth + 'px';
        }
        if (diffY > 0) {
            this.pos.top = Math.min(window.innerHeight - pos.height, diffY) + 'px';
            this.pos.left = Math.max(0, window.innerWidth / 2 - pos.width / 2) + 'px';
        }
    }
}
