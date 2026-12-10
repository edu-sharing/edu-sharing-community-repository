/**
 * Upper hue bound (degrees, exclusive) of each named hue range, used by `ColorHelper.getColorName`
 */
const HUE_NAMES: [number, string][] = [
    [15, 'RED'],
    [40, 'ORANGE'],
    [65, 'YELLOW'],
    [165, 'GREEN'],
    [195, 'TURQUOISE'],
    [255, 'BLUE'],
    [285, 'VIOLET'],
    [310, 'PURPLE'],
    [345, 'PINK'],
    [360, 'RED'],
];
/** lightness (percent) below which a color is black */
const BLACK_MAX_LIGHTNESS = 12;
/** lightness (percent) above which a color is white */
const WHITE_MIN_LIGHTNESS = 92;
/** saturation (percent) below which a color is gray */
const GRAY_MAX_SATURATION = 12;
/** lightness (percent) below which a hue is named "dark …" */
const DARK_MAX_LIGHTNESS = 35;
/** lightness (percent) above which a hue is named "light …" */
const LIGHT_MIN_LIGHTNESS = 55;

/**
 * Readable name of a color: `name` is translated via `COLOR_NAME.<name>`, a `shade` via
 * `COLOR_NAME.<shade>`, which takes the translated name as `color` parameter
 */
export interface ColorName {
    name: string;
    shade: 'DARK' | 'LIGHT' | null;
}

export class ColorHelper {
    /**
     * Returns a readable name for a css color, derived from its hue, saturation and lightness,
     * e.g. `{ name: 'GREEN', shade: 'DARK' }` or `{ name: 'PETROL', shade: null }`.
     *
     * Black, white, gray and the own names of dark orange, dark muted yellow and dark turquoise
     * (`BROWN`, `OLIVE`, `PETROL`) never get a shade.
     *
     * Returns `null` if the color can not be parsed (only `#rrggbb` and `rgb()` are supported).
     */
    public static getColorName(color: string): ColorName | null {
        const rgb = color ? ColorHelper.cssColorToRgb(color) : null;
        if (!rgb || rgb.some((v) => isNaN(v))) {
            return null;
        }
        const [h, s, l] = ColorHelper.rgbToHsl(rgb);
        const hue = h * 360;
        const saturation = s * 100;
        const lightness = l * 100;
        const plain = (name: string): ColorName => ({ name, shade: null });
        if (lightness < BLACK_MAX_LIGHTNESS) {
            return plain('BLACK');
        }
        if (lightness > WHITE_MIN_LIGHTNESS) {
            return plain('WHITE');
        }
        if (saturation < GRAY_MAX_SATURATION) {
            return plain('GRAY');
        }
        const name = HUE_NAMES.find(([max]) => hue < max)?.[1] ?? 'RED';
        if (name === 'ORANGE' && lightness < 40) {
            return plain('BROWN');
        }
        if (name === 'YELLOW' && lightness < 50 && saturation < 60) {
            return plain('OLIVE');
        }
        if (name === 'TURQUOISE' && lightness < DARK_MAX_LIGHTNESS) {
            return plain('PETROL');
        }
        if (lightness < DARK_MAX_LIGHTNESS) {
            return { name, shade: 'DARK' };
        }
        if (lightness > LIGHT_MIN_LIGHTNESS) {
            return { name, shade: 'LIGHT' };
        }
        return plain(name);
    }

    public static cssColorToRgb(color: string): number[] {
        color = color.trim();
        if (color.startsWith('rgb')) {
            let result = /rgb.?\(\s*([\d]*)\s*,\s*([\d]*)\s*,\s*([\d*]*)\s*/i.exec(color);
            return result ? [parseInt(result[1]), parseInt(result[2]), parseInt(result[3])] : null;
        }
        let result = /^#?([a-f\d]{2})([a-f\d]{2})([a-f\d]{2})$/i.exec(color);
        return result
            ? [parseInt(result[1], 16), parseInt(result[2], 16), parseInt(result[3], 16)]
            : null;
    }

    /**
     * returns the estimated color brightness for a css color based on a pereceived brightness factor
     * Value between [0,1] and -1 if the css string was not readable
     * @param {string} color
     * @returns {number}
     */
    public static getColorBrightness(color: string) {
        const rgb = ColorHelper.cssColorToRgb(color);
        if (rgb) {
            // return (rgb[0]*0.2126 + rgb[1]*0.7152 + rgb[2]*0.0722) / 255;
            const a = rgb.map((v) => {
                v /= 255;
                return v <= 0.03928 ? v / 12.92 : Math.pow((v + 0.055) / 1.055, 2.4);
            });
            return a[0] * 0.2126 + a[1] * 0.7152 + a[2] * 0.0722;
        }
        return -1;
    }

    private static getRatio(l1: number, l2: number) {
        // calculate the color contrast ratio
        return l1 > l2 ? (l2 + 0.05) / (l1 + 0.05) : (l1 + 0.05) / (l2 + 0.05);
    }
    /**
     * returns 0 (black) or 1 (white)
     * @param color
     */
    public static getPreferredColor(color: string): PreferredColor {
        if (!color) {
            return PreferredColor.Black;
        }
        const brightness = ColorHelper.getColorBrightness(color);
        const ratioBlack = ColorHelper.getRatio(0, brightness);
        const ratioWhite = ColorHelper.getRatio(1, brightness);
        return ratioBlack > ratioWhite ? PreferredColor.Black : PreferredColor.White;
    }

    public static rgbToHex(rgb: number[]): string {
        return (
            '#' +
            ColorHelper.componentToHex(rgb[0]) +
            ColorHelper.componentToHex(rgb[1]) +
            ColorHelper.componentToHex(rgb[2])
        );
    }
    public static componentToHex(c: number) {
        var hex = Math.max(0, Math.min(Math.round(c), 255)).toString(16);
        return hex.length == 1 ? '0' + hex : hex;
    }
    public static rgbToHsl(rgb: number[]) {
        const r = rgb[0] / 255;
        const g = rgb[1] / 255;
        const b = rgb[2] / 255;
        const max = Math.max(r, g, b);
        const min = Math.min(r, g, b);
        // tslint:disable-next-line:one-variable-per-declaration prefer-const
        let h,
            s,
            l = (max + min) / 2;
        if (max === min) {
            h = s = 0;
        } else {
            const d = max - min;
            s = l > 0.5 ? d / (2 - max - min) : d / (max + min);

            switch (max) {
                case r:
                    h = (g - b) / d + (g < b ? 6 : 0);
                    break;
                case g:
                    h = (b - r) / d + 2;
                    break;
                case b:
                    h = (r - g) / d + 4;
                    break;
            }
            h /= 6;
        }
        return [h, s, l];
    }
    private static hue2rgb(p: number, q: number, t: number) {
        if (t < 0) t += 1;
        if (t > 1) t -= 1;
        if (t < 1 / 6) return p + (q - p) * 6 * t;
        if (t < 1 / 2) return q;
        if (t < 2 / 3) return p + (q - p) * (2 / 3 - t) * 6;
        return p;
    }
    public static hslToRgb(hsl: number[]) {
        const h = hsl[0];
        const s = hsl[1];
        const l = hsl[2];
        // tslint:disable-next-line:one-variable-per-declaration
        let r, g, b;
        if (s === 0) {
            r = g = b = l;
        } else {
            const q = l < 0.5 ? l * (1 + s) : l + s - l * s;
            const p = 2 * l - q;

            r = ColorHelper.hue2rgb(p, q, h + 1 / 3);
            g = ColorHelper.hue2rgb(p, q, h);
            b = ColorHelper.hue2rgb(p, q, h - 1 / 3);
        }

        return [r * 255, g * 255, b * 255];
    }

    /**
     * Generates color variants by varying saturation and lightness separately,
     * returns a single array sorted by perceived brightness (dark → light)
     *
     * @param hex Base hex color (#rrggbb)
     * @param satSteps Number of saturation steps
     * @param lightSteps Number of lightness steps
     * @param deltaSat Max saturation delta from base (0-1)
     * @param deltaLight Max lightness delta from base (0-1)
     */
    public static generateHslVariants(
        hex: string,
        satSteps: number,
        deltaSat: number = 0.9,
        deltaLight: number = 0.9,
    ): string[] {
        const rgb = ColorHelper.cssColorToRgb(hex);
        if (!rgb) {
            return [];
        }
        const [h, s, l] = ColorHelper.rgbToHsl(rgb);

        const result: string[] = [];

        for (let si = 0; si <= satSteps; si++) {
            const sat = Math.pow((deltaSat * 2 - 1) * (si / satSteps) + (1 - deltaSat), 0.5);
            const lum = Math.pow((deltaLight * 2 - 1) * (si / satSteps) + (1 - deltaLight), 0.5);
            const newRgb = ColorHelper.hslToRgb([h, sat, lum]);
            result.push(ColorHelper.rgbToHex(newRgb));
        }
        result.splice(result.length / 2, 0, hex);
        return result;
    }
}
export enum PreferredColor {
    Black,
    White,
}
