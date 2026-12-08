import { DropPosition } from '../entries-model';

/**
 * Where a drop on a tree row goes: the upper third of the row places the dragged nodes before
 * it, the lower third after it, the middle inside it.
 */
export function resolveDropPosition(
    rowRect: Pick<DOMRect, 'top' | 'height'>,
    pointerY: number,
): DropPosition {
    const offset = pointerY - rowRect.top;
    const third = rowRect.height / 3;
    if (offset < third) {
        return 'before';
    }
    if (offset > 2 * third) {
        return 'after';
    }
    return 'inside';
}
