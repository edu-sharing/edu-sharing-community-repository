import {
    Component,
    computed,
    effect,
    ElementRef,
    inject,
    input,
    OnDestroy,
    viewChild,
} from '@angular/core';
import { TranslateService } from '@ngx-translate/core';
import {
    BarController,
    BarElement,
    CategoryScale,
    Chart,
    ChartData,
    Legend,
    LinearScale,
    PointElement,
    Title,
    Tooltip,
} from 'chart.js';
import { NodeStatistics, Statistics } from '../../../../core-module/rest/data-object';

// chart.js is tree-shaken: only register what the bar chart needs
Chart.register(
    BarController,
    BarElement,
    CategoryScale,
    PointElement,
    Tooltip,
    Legend,
    LinearScale,
    Title,
);

/** node actions shown as bars, in display order, with their (fixed) bar color */
const NODE_DATASETS: { action: string; color: string }[] = [
    { action: 'VIEW_MATERIAL', color: 'rgb(30,52,192)' },
    { action: 'VIEW_MATERIAL_EMBEDDED', color: 'rgb(117,48,192)' },
    { action: 'VIEW_COLLECTION', color: 'rgb(55,166,154)' },
    { action: 'OPEN_EXTERNAL_LINK', color: 'rgb(197,96,73)' },
    { action: 'DOWNLOAD_MATERIAL', color: 'rgb(40,146,192)' },
    { action: 'VIEW_MATERIAL_PLAY_MEDIA', color: 'rgb(192,173,40)' },
    { action: 'VIEW_MATERIAL_GDPR_CONFIRMED', color: 'rgb(120,192,80)' },
];
/** node actions that define the y-axis maximum (OPEN_EXTERNAL_LINK historically not included) */
const NODE_MAX_ACTIONS = [
    'VIEW_MATERIAL',
    'VIEW_MATERIAL_EMBEDDED',
    'DOWNLOAD_MATERIAL',
    'VIEW_COLLECTION',
    'VIEW_MATERIAL_PLAY_MEDIA',
    'VIEW_MATERIAL_GDPR_CONFIRMED',
];
const USER_DATASET = { action: 'LOGIN_USER_SESSION', color: 'rgb(22,192,73)' };

/**
 * Grouped (daily / monthly / yearly) bar chart of the admin statistics: one bar per node action
 * and, if user data is given, the user logins.
 */
@Component({
    selector: 'es-statistics-grouped-chart',
    template: '<canvas #canvas></canvas>',
    styles: [
        `
            :host {
                display: block;
            }
            canvas {
                max-width: 100%;
                padding: 0 20px;
            }
        `,
    ],
})
export class StatisticsGroupedChartComponent implements OnDestroy {
    private translate = inject(TranslateService);

    /** node statistics per date (labels of the x-axis) */
    readonly nodeData = input<NodeStatistics[] | null>(null);
    /** optional user statistics (logins) per date, same dates as nodeData */
    readonly userData = input<Statistics[] | null>(null);

    private readonly canvas = viewChild.required<ElementRef<HTMLCanvasElement>>('canvas');
    private chart: Chart<'bar'> | null = null;

    private readonly max = computed(() => {
        const nodeMax = (this.nodeData() ?? []).map((stat) =>
            Math.max(...NODE_MAX_ACTIONS.map((action) => stat.counts?.[action] || 0)),
        );
        const userMax = (this.userData() ?? []).map(
            (stat) => stat.counts?.[USER_DATASET.action] || 0,
        );
        return Math.max(0, ...nodeMax, ...userMax);
    });

    private readonly chartData = computed<ChartData<'bar'>>(() => {
        const nodeData = this.nodeData();
        const userData = this.userData();
        if (!nodeData) {
            return { labels: [], datasets: [] };
        }
        const datasets = NODE_DATASETS.map(({ action, color }) => ({
            label: this.translate.instant('ADMIN.STATISTICS.ACTIONS.' + action),
            backgroundColor: color,
            data: nodeData.map((stat) => stat.counts?.[action] || 0),
        }));
        if (userData) {
            datasets.push({
                label: this.translate.instant('ADMIN.STATISTICS.ACTIONS.' + USER_DATASET.action),
                backgroundColor: USER_DATASET.color,
                data: userData.map((stat) => stat.counts?.[USER_DATASET.action] || 0),
            });
        }
        return { labels: nodeData.map((stat) => stat.date), datasets };
    });

    constructor() {
        effect(() => this.render(this.chartData(), this.max()));
    }

    ngOnDestroy(): void {
        this.chart?.destroy();
    }

    private render(data: ChartData<'bar'>, max: number) {
        this.chart?.destroy();
        this.chart = new Chart(this.canvas().nativeElement, {
            type: 'bar',
            data,
            options: {
                responsive: true,
                aspectRatio: 3,
                plugins: {
                    legend: {
                        display: true,
                    },
                    tooltip: {},
                },
                scales: {
                    y: {
                        type: 'linear',
                        max,
                    },
                },
            },
        });
    }
}
