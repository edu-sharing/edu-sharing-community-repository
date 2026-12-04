import { NgModule } from '@angular/core';
import { MonacoEditorModule } from 'ngx-monaco-editor-v2';
import { MdsModule } from '../../features/mds/mds.module';
import { SharedModule } from '../../shared/shared.module';
import { TimeframeRangeToggleComponent } from '../../shared/components/timeframe-range-toggle/timeframe-range-toggle.component';
import { AdminPageRoutingModule } from './admin-page-routing.module';
import { AdminPageComponent } from './admin-page.component';
import { AutocompleteComponent } from './autocomplete/autocomplete.component';
import { AdminConfigComponent } from './config/config.component';
import { AdminFrontpageComponent } from './frontpage/frontpage.component';
import { LtiAdminComponent } from './lti-admin/lti-admin.component';
import { LtitoolAdminComponent } from './ltitool-admin/ltitool-admin.component';
import { LuceneTemplateMemoryComponent } from './lucene-template-memory/lucene-template-memory.component';
import { MdsQueryDebuggerComponent } from './mds-query-debugger/mds-query-debugger.component';
import { AdminMediacenterComponent } from './mediacenter/mediacenter.component';
import { AdminExportPropertiesComponent } from './export-properties/export-properties.component';
import { AdminNodeBrowserComponent } from './node-browser/node-browser.component';
import { AdminContributorsComponent } from './contributors/contributors.component';
import { AdminPluginsComponent } from './plugins/plugins.component';
import { AdminStatisticsComponent } from './statistics/statistics.component';
import { StatisticsGroupedChartComponent } from './statistics/grouped-chart/statistics-grouped-chart.component';
import { CodeEditorComponent } from './code-editor/code-editor';
import { AdminContextComponent } from './context/context.component';
import { AdminMessagesComponent } from './messages/messages.component';

@NgModule({
    declarations: [
        AdminConfigComponent,
        AdminFrontpageComponent,
        AdminMediacenterComponent,
        AdminExportPropertiesComponent,
        AdminNodeBrowserComponent,
        AdminContributorsComponent,
        AdminPageComponent,
        AdminPluginsComponent,
        AdminContextComponent,
        AdminStatisticsComponent,
        AutocompleteComponent,
        CodeEditorComponent,
        LtiAdminComponent,
        LtitoolAdminComponent,
        LuceneTemplateMemoryComponent,
        MdsQueryDebuggerComponent,
    ],
    imports: [
        SharedModule,
        AdminPageRoutingModule,
        AdminMessagesComponent,
        TimeframeRangeToggleComponent,
        StatisticsGroupedChartComponent,
        MdsModule,
        MonacoEditorModule.forRoot({
            baseUrl: window.location.origin + '/edu-sharing/assets/monaco/min/vs',
        }),
    ],
    exports: [CodeEditorComponent],
})
export class AdminPageModule {}
