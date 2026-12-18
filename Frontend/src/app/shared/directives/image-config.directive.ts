/**
 * Created by Torsten on 13.01.2017.
 */

import { DestroyRef, Directive, ElementRef, inject } from '@angular/core';
import { ConfigurationService } from '../../core-module/core.module';

interface ImageReplacement {
    src: string;
    replace: string;
}

/** Marker in the file name of the dark mode variant of an image, e.g. `logo_darkmode.svg`. */
const DARK_MODE_MARKER = '_darkmode';

/**
 * Replaces the source of an image with the one configured in the client config `images`
 * (`{ src, replace }`, e.g. a partner logo).
 *
 * The replacement is applied again whenever the `src` of the element changes (e.g. a binding that
 * switches between the light and the dark variant). The dark variant of an image (`x_darkmode.svg`)
 * falls back to the entry of the light variant (`x.svg`) if it has no entry of its own.
 */
@Directive({
    selector: '[esImageConfig]',
    standalone: false,
})
export class ImageConfigDirective {
    private readonly config = inject(ConfigurationService);
    private readonly element: HTMLImageElement = inject(ElementRef).nativeElement;

    private images: ImageReplacement[] | null = null;

    constructor() {
        // React to every change of the src attribute, including the first one set by a binding.
        const observer = new MutationObserver(() => this.replace());
        observer.observe(this.element, { attributes: true, attributeFilter: ['src'] });
        inject(DestroyRef).onDestroy(() => observer.disconnect());

        this.config.get('images', []).subscribe((images: ImageReplacement[]) => {
            this.images = images ?? [];
            this.replace();
        });
    }

    private replace(): void {
        const src = this.element.getAttribute('src');
        if (!this.images?.length || !src) {
            return;
        }
        const replacement = this.findReplacement(src);
        if (replacement && replacement !== src) {
            this.element.src = replacement;
        }
    }

    private findReplacement(src: string): string | null {
        // src may be relative or absolute, so the configured src is matched against its end
        const direct = this.images.find((img) => src.endsWith(img.src));
        if (direct) {
            return direct.replace;
        }
        if (src.includes(DARK_MODE_MARKER)) {
            const lightSrc = src.replace(DARK_MODE_MARKER, '');
            return this.images.find((img) => lightSrc.endsWith(img.src))?.replace ?? null;
        }
        return null;
    }
}
