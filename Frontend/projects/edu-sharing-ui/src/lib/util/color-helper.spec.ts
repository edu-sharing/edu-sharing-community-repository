import { ColorHelper } from './color-helper';

describe('ColorHelper.getColorName', () => {
    /** name and shade as one id, e.g. `DARK_GREEN`, to keep the expectations short */
    const id = (color: string) => {
        const result = ColorHelper.getColorName(color);
        return result ? (result.shade ? result.shade + '_' : '') + result.name : null;
    };
    const names = (colors: string[]) => colors.map(id);

    it('gives every color of the default collection palette a distinct name', () => {
        const palette = [
            '#975B5D',
            '#692426',
            '#E6B247',
            '#A89B39',
            '#699761',
            '#32662A',
            '#60998F',
            '#29685C',
            '#759CB7',
            '#537997',
            '#976097',
            '#692869',
        ];
        expect(names(palette)).toEqual([
            'RED',
            'DARK_RED',
            'LIGHT_YELLOW',
            'OLIVE',
            'GREEN',
            'DARK_GREEN',
            'TURQUOISE',
            'PETROL',
            'LIGHT_BLUE',
            'BLUE',
            'PURPLE',
            'DARK_PURPLE',
        ]);
        expect(new Set(names(palette)).size).toBe(palette.length);
    });

    it('names dark turquoise petrol and keeps green below 165 degrees', () => {
        expect(names(['#007850', '#28808A', '#008204'])).toEqual([
            'DARK_GREEN',
            'PETROL',
            'DARK_GREEN',
        ]);
    });

    it('calls only muted dark yellow olive', () => {
        // saturated dark yellow stays yellow
        expect(id('#e6be0b')).toBe('YELLOW');
        expect(id('#c0cd00')).toBe('YELLOW');
        expect(id('#A89B39')).toBe('OLIVE');
    });

    it('names dark orange brown', () => {
        expect(id('#a15b00')).toBe('BROWN');
        expect(id('#f99000')).toBe('ORANGE');
    });

    it('starts pink at 310 degrees', () => {
        expect(id('#d916a5')).toBe('PINK');
        expect(id('#976097')).toBe('PURPLE');
    });

    it('names red on both ends of the hue circle', () => {
        expect(id('#d91f16')).toBe('RED');
        expect(id('#d9163a')).toBe('RED');
    });

    it('returns black, white and gray without prefix', () => {
        expect(id('#0a0a0a')).toBe('BLACK');
        expect(id('#ffffff')).toBe('WHITE');
        expect(id('#737c83')).toBe('GRAY');
    });

    it('supports rgb() notation', () => {
        expect(id('rgb(0, 130, 4)')).toBe('DARK_GREEN');
    });

    it('returns null for unreadable colors', () => {
        expect(id('')).toBeNull();
        expect(id(null)).toBeNull();
        expect(id('blue')).toBeNull();
        expect(id('#abc')).toBeNull();
    });
});
