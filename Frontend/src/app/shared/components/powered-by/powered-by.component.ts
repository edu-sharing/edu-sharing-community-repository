/**
 * Created by Torsten on 13.01.2017.
 */

import {
    ChangeDetectionStrategy,
    Component,
    computed,
    HostBinding,
    inject,
    input,
} from '@angular/core';
import { ThemeService } from '../../../services/theme.service';

@Component({
    selector: 'es-powered-by',
    templateUrl: 'powered-by.component.html',
    styleUrls: ['powered-by.component.scss'],
    changeDetection: ChangeDetectionStrategy.Eager,
    standalone: false,
})
export class PoweredByComponent {
    private readonly themeService = inject(ThemeService);

    /**
     * The mode do display
     * Either 'white' or 'color'
     * @type {string}
     */
    readonly mode = input<'white' | 'color'>('white');
    /** The colored logo has dark lettering, so dark mode uses a variant with light lettering. */
    protected readonly logo = computed(() => {
        const suffix = this.mode() === 'color' && this.themeService.isDarkMode() ? '_darkmode' : '';
        return `assets/images/edu-powered-by-${this.mode()}${suffix}.svg`;
    });
    @HostBinding('attr.role') readonly role = 'contentinfo';

    constructor() {
        /*
    this.config.getAll().subscribe(()=>{
      this.config = ConfigurationHelper.getBanner(this.config);
      this.onUpdate.emit(this.banner);
    });
    */
    }
}
