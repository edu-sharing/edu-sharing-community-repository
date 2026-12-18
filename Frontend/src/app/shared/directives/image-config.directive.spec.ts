import { Component, signal } from '@angular/core';
import { ComponentFixture, TestBed } from '@angular/core/testing';
import { of } from 'rxjs';
import { ConfigurationService } from '../../core-module/core.module';
import { ImageConfigDirective } from './image-config.directive';

@Component({
    template: `<img [src]="src()" esImageConfig alt="" />`,
    standalone: false,
})
class HostComponent {
    readonly src = signal('assets/images/logo.svg');
}

describe('ImageConfigDirective', () => {
    let images: { src: string; replace: string }[];

    function create(): ComponentFixture<HostComponent> {
        TestBed.configureTestingModule({
            declarations: [HostComponent, ImageConfigDirective],
            providers: [{ provide: ConfigurationService, useValue: { get: () => of(images) } }],
        });
        const fixture = TestBed.createComponent(HostComponent);
        fixture.detectChanges();
        return fixture;
    }

    async function srcAfterMutation(fixture: ComponentFixture<HostComponent>): Promise<string> {
        // MutationObserver callbacks run as native microtasks, outside of the zone's queue
        await new Promise((resolve) => setTimeout(resolve));
        return fixture.nativeElement.querySelector('img').getAttribute('src');
    }

    beforeEach(() => {
        images = [
            { src: 'assets/images/logo.svg', replace: 'https://partner.example.org/logo.png' },
        ];
    });

    it('replaces a configured image', async () => {
        const fixture = create();
        expect(await srcAfterMutation(fixture)).toBe('https://partner.example.org/logo.png');
    });

    it('uses the entry of the light variant for the dark variant', async () => {
        const fixture = create();
        fixture.componentInstance.src.set('assets/images/logo_darkmode.svg');
        fixture.detectChanges();
        expect(await srcAfterMutation(fixture)).toBe('https://partner.example.org/logo.png');
    });

    it('prefers an own entry of the dark variant', async () => {
        images.push({
            src: 'assets/images/logo_darkmode.svg',
            replace: 'https://partner.example.org/logo-dark.png',
        });
        const fixture = create();
        fixture.componentInstance.src.set('assets/images/logo_darkmode.svg');
        fixture.detectChanges();
        expect(await srcAfterMutation(fixture)).toBe('https://partner.example.org/logo-dark.png');
    });

    it('keeps the replacement after switching back and forth', async () => {
        const fixture = create();
        for (const src of [
            'assets/images/logo_darkmode.svg',
            'assets/images/logo.svg',
            'assets/images/logo_darkmode.svg',
        ]) {
            fixture.componentInstance.src.set(src);
            fixture.detectChanges();
            expect(await srcAfterMutation(fixture)).toBe('https://partner.example.org/logo.png');
        }
    });

    it('leaves images without entry unchanged', async () => {
        const fixture = create();
        fixture.componentInstance.src.set('assets/images/other.svg');
        fixture.detectChanges();
        expect(await srcAfterMutation(fixture)).toBe('assets/images/other.svg');
    });
});
