import { TranslateService } from '@ngx-translate/core';
import { applicationConfig, type Meta, type StoryObj } from '@storybook/angular';
import { NodeStatistics, Statistics } from '../../../../core-module/rest/data-object';
import {
    loadStorybookTranslations,
    translateProvider,
} from '../../../../features/mds/mds-editor/storybook-utils';
import { StatisticsGroupedChartComponent } from './statistics-grouped-chart.component';

/**
 * Test bed for chart.js upgrades: the admin statistics bar chart (tab "grouped").
 * chart.js is imported as ES module (tree-shaken, only in the admin chunk), not as a global script.
 */

/** pseudo random but stable counts, so screenshots stay comparable */
function count(day: number, salt: number, max: number) {
    return Math.round(((Math.sin(day * 12.9898 + salt * 78.233) + 1) / 2) * max);
}

function days(amount: number): string[] {
    const start = new Date(2026, 10, 1);
    return Array.from({ length: amount }, (_, i) => {
        const date = new Date(start);
        date.setDate(start.getDate() + i);
        return date.toISOString().substring(0, 10);
    });
}

function nodeData(amount: number): NodeStatistics[] {
    return days(amount).map(
        (date, i) =>
            ({
                date,
                counts: {
                    VIEW_MATERIAL: count(i, 1, 120),
                    VIEW_MATERIAL_EMBEDDED: count(i, 2, 40),
                    VIEW_COLLECTION: count(i, 3, 60),
                    OPEN_EXTERNAL_LINK: count(i, 4, 20),
                    DOWNLOAD_MATERIAL: count(i, 5, 50),
                    VIEW_MATERIAL_PLAY_MEDIA: count(i, 6, 30),
                    VIEW_MATERIAL_GDPR_CONFIRMED: count(i, 7, 10),
                },
            } as NodeStatistics),
    );
}

function userData(amount: number): Statistics[] {
    return days(amount).map(
        (date, i) =>
            ({
                date,
                counts: { LOGIN_USER_SESSION: count(i, 8, 150) },
            } as Statistics),
    );
}

const meta: Meta<StatisticsGroupedChartComponent> = {
    title: 'Admin/Statistics/Grouped Chart',
    component: StatisticsGroupedChartComponent,
    decorators: [
        applicationConfig({
            providers: [{ provide: TranslateService, useClass: translateProvider }],
        }),
    ],
    // the chart reads its labels via translate.instant(), so load the translations before rendering
    loaders: [async () => ({ translations: await loadStorybookTranslations() })],
    tags: ['autodocs'],
};
export default meta;
type Story = StoryObj<StatisticsGroupedChartComponent>;

export const NodesAndUsers: Story = {
    args: {
        nodeData: nodeData(14),
        userData: userData(14),
    },
};

export const NodesOnly: Story = {
    args: {
        nodeData: nodeData(14),
        userData: null,
    },
};

export const SingleDay: Story = {
    args: {
        nodeData: nodeData(1),
        userData: userData(1),
    },
};

export const Month: Story = {
    args: {
        nodeData: nodeData(31),
        userData: userData(31),
    },
};

export const Empty: Story = {
    args: {
        nodeData: [],
        userData: null,
    },
};
