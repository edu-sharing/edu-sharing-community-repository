import { RestConstants } from '../../../core-module/core.module';
import { ToolpermissionManagerComponent } from './toolpermission-manager.component';

describe('ToolpermissionManagerComponent', () => {
    const offered = (): string[] =>
        ToolpermissionManagerComponent.GROUPS.flatMap((group: any) => group.permissions ?? []);

    it('F-002 AC-31 offers the mcp tool permissions', () => {
        expect(RestConstants.TOOLPERMISSION_MCP).toBe('TOOLPERMISSION_MCP');
        expect(RestConstants.TOOLPERMISSION_MCP_WRITE).toBe('TOOLPERMISSION_MCP_WRITE');
        expect(offered()).toContain(RestConstants.TOOLPERMISSION_MCP);
        expect(offered()).toContain(RestConstants.TOOLPERMISSION_MCP_WRITE);
    });
});
