import { Injectable, signal, Type } from '@angular/core';

/** ids of the swimlanes `DashboardSwimlaneComponent` renders by itself */
export const BUILT_IN_SWIMLANE_IDS: readonly string[] = [
    'featured-media',
    'collections',
    'recent-activities',
    'shares',
    'assignments',
];

/**
 * Swimlanes of the landing page beyond the built-in ones. An extension registers a component under
 * an id, and the client.config places that id among the other swimlanes.
 */
@Injectable({ providedIn: 'root' })
export class DashboardSwimlanesService {
    private readonly components = signal<ReadonlyMap<string, Type<unknown>>>(new Map());

    /**
     * Render `component` as the content of the swimlane `id`. Title (`DASHBOARD_SWIMLANE.<id>.TITLE`)
     * and the expand toggle stay the ones of every swimlane.
     */
    register(id: string, component: Type<unknown>): void {
        this.components.update((components) => new Map(components).set(id, component));
    }

    /** the component registered for `id`, if any (tracked when read in a reactive context) */
    getComponent(id: string): Type<unknown> | null {
        return this.components().get(id) ?? null;
    }

    /** whether a swimlane with this id can be rendered, i.e. it is built in or registered */
    isAvailable(id: string): boolean {
        return BUILT_IN_SWIMLANE_IDS.includes(id) || this.components().has(id);
    }
}
