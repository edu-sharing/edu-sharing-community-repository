import { Injectable, inject } from '@angular/core';
import { Node, NodeService } from 'ngx-edu-sharing-api';
import { LocalEventsService } from 'ngx-edu-sharing-ui';
import * as rxjs from 'rxjs';
import {
    ConfigurationService,
    RestConstants,
    RestConnectorService,
    RestHelper,
    RestNodeService,
} from '../core-module/core.module';
import { Toast } from './toast';
import { VirtualNode } from 'ngx-edu-sharing-ui';
import {
    FileData,
    LinkData,
} from '../features/dialogs/dialog-modules/add-material-dialog/add-material-dialog-data';
import { DialogsService } from '../features/dialogs/dialogs.service';
import { DialogType } from '../features/management-dialogs/management-dialogs.component';
import { BulkBehavior } from '../features/mds/types/types';
import { firstValueFrom, merge } from 'rxjs';
import { filter, map, toArray } from 'rxjs/operators';
import { MdsEditorDialogResult } from '../features/dialogs/dialog-modules/mds-editor-dialog/mds-editor-dialog-data';
import { FileUploadProgressDialogData } from '../features/dialogs/dialog-modules/file-upload-progress-dialog/file-upload-progress-dialog-data';
import { DroppedFolder } from '../shared/directives/file-drop';

/**
 * Provides high-level methods to allow uploading and saving new material.
 */
@Injectable({
    providedIn: 'root',
})
export class UploadDialogService {
    private config = inject(ConfigurationService);
    private connector = inject(RestConnectorService);
    private dialogs = inject(DialogsService);
    private localEvents = inject(LocalEventsService);
    private nodeService = inject(RestNodeService);
    private nodeApi = inject(NodeService);
    private toast = inject(Toast);

    /**
     * Opens an upload dialog that allows the user to either upload new files or provide a web link.
     *
     * After the user confirms their choice, files will be uploaded (if any) and the required nodes
     * will be added to the repository.
     *
     * A dialog for editing metadata will be shown to the user. If the user cancels this dialog,
     * already created nodes will be removed from the repository.
     *
     * @returns the created nodes or null if the process was cancelled by the user
     */
    async openUploadDialog({
        parent,
        chooseParent,
        multiple = true,
    }: {
        parent: Node;
        chooseParent: boolean;
        multiple?: boolean;
    }): Promise<Node[] | null> {
        const dialogRef = await this.dialogs.openAddMaterialDialog({
            chooseParent,
            parent,
            multiple,
            childobject: false,
            showLti: true,
        });
        const result = await firstValueFrom(dialogRef.afterClosed());
        if (result) {
            switch (result.kind) {
                case 'file':
                    if (result.folders?.length) {
                        const uploaded = await this.uploadFolderAndCreateNodes({
                            parent: result.parent,
                            folder: { name: '', files: result.files, folders: result.folders },
                        });
                        return uploaded?.topLevel ?? null;
                    }
                    return this.uploadFilesAndCreateNodes(result);
                case 'link':
                    return this.createLinkNode(result);
            }
        } else {
            return null;
        }
    }

    /**
     * Creates a new node for a web link in the repository.
     */
    async createLinkNode(data: LinkData, showMetadataAfterUpload = true): Promise<Node[] | null> {
        const urlData = this._createUrlLink(data);
        this.toast.showProgressSpinner();
        const { node } = await this.nodeService
            .createNode(
                data.parent?.ref.id,
                RestConstants.CCM_TYPE_IO,
                urlData.aspects,
                urlData.properties,
                true,
                RestConstants.COMMENT_MAIN_FILE_UPLOAD,
            )
            .toPromise();
        this.toast.closeProgressSpinner();
        if (showMetadataAfterUpload) {
            return this._showMetadataAfterUpload([node]);
        } else {
            return [node];
        }
    }

    /**
     * Uploads new files and creates respective new nodes in the repository.
     */
    async uploadFilesAndCreateNodes(
        data: FileUploadProgressDialogData,
        showMetadataAfterUpload = true,
    ): Promise<Node[] | null> {
        const dialogRef = await this.dialogs.openFileUploadProgressDialog(data);
        // the dialog closes without a result when nothing was uploaded
        const result = await firstValueFrom(dialogRef.afterClosed());
        if (result?.status === 'FINISHED' && result.nodes) {
            if (showMetadataAfterUpload) {
                return this._onFilesUploaded(result.nodes);
            } else {
                return result.nodes;
            }
        } else if (result?.status === 'CANCELED' && result.nodes) {
            try {
                await Promise.all(
                    result.nodes.map((n) =>
                        this.nodeApi.deleteNode(n.ref.id, { recycle: false }).toPromise(),
                    ),
                );
            } catch (e) {
                console.warn(e);
            }
            return null;
        } else {
            return null;
        }
    }

    /**
     * Recreates a dropped folder tree as folders (`ccm:map`) below `parent`, uploads all contained
     * files into their respective folder and then continues with the regular metadata flow for all
     * uploaded files at once.
     *
     * If the user cancels, the created folders are removed again.
     *
     * @returns the created top-level nodes (folders and files directly inside `parent`) and all
     * uploaded file nodes, or null if the process was cancelled
     */
    async uploadFolderAndCreateNodes(
        {
            parent,
            folder,
            duplicateBehaviour,
        }: {
            parent: Node;
            folder: DroppedFolder;
            duplicateBehaviour?: FileUploadProgressDialogData['duplicateBehaviour'];
        },
        showMetadataAfterUpload = true,
    ): Promise<{ topLevel: Node[]; nodes: Node[] } | null> {
        if (
            folder.folders.length &&
            !(await firstValueFrom(
                this.connector.hasToolPermission(
                    RestConstants.TOOLPERMISSION_CREATE_ELEMENTS_FOLDERS,
                ),
            ))
        ) {
            this.toast.toolpermissionError(RestConstants.TOOLPERMISSION_CREATE_ELEMENTS_FOLDERS);
            return null;
        }
        const files: File[] = [];
        const parents: Node[] = [];
        const paths: string[] = [];
        const createdFolders: Node[] = [];
        const createFolders = async (source: DroppedFolder, target: Node, path: string) => {
            for (const file of source.files) {
                files.push(file);
                parents.push(target);
                paths.push(path);
            }
            for (const child of source.folders) {
                const node = await this._createFolder(target, child.name);
                if (target === parent) {
                    createdFolders.push(node);
                }
                // use the actual (possibly renamed) folder name
                await createFolders(child, node, (path ? path + '/' : '') + node.name);
            }
        };
        this.toast.showProgressSpinner();
        try {
            await createFolders(folder, parent, '');
        } catch (e) {
            console.warn(e);
            this.toast.closeProgressSpinner();
            await this._deleteNodes(createdFolders);
            return null;
        }
        this.toast.closeProgressSpinner();
        let nodes: Node[] = [];
        if (files.length) {
            nodes = await this.uploadFilesAndCreateNodes(
                { parent, files, parents, paths, duplicateBehaviour },
                showMetadataAfterUpload,
            );
            if (!Array.isArray(nodes)) {
                await this._deleteNodes(createdFolders);
                return null;
            }
        }
        return {
            topLevel: [
                ...createdFolders,
                ...nodes.filter((node) => node.parent?.id === parent.ref.id),
            ],
            nodes,
        };
    }

    private _createFolder(parent: Node, name: string): Promise<Node> {
        return firstValueFrom(
            this.nodeApi.createChild({
                repository: RestConstants.HOME_REPOSITORY,
                node: parent.ref.id,
                type: RestConstants.CCM_TYPE_MAP,
                renameIfExists: true,
                body: RestHelper.createNameProperty(name),
            }),
        );
    }

    /**
     * Shows the post-upload dialogs (license, `upload.postDialog`) for nodes created elsewhere.
     * @returns the edited nodes, or no array when the user cancelled and new nodes were removed
     */
    async editCreatedNodes(nodes: Node[], kind: 'file' | 'link'): Promise<Node[] | null> {
        return kind === 'file'
            ? this._onFilesUploaded(nodes)
            : this._showMetadataAfterUpload(nodes);
    }

    private async _onFilesUploaded(nodes: Node[]): Promise<Node[] | null> {
        const shouldShowLicenseDialog = await this.config
            .get('licenseDialogOnUpload', false)
            .toPromise();
        if (shouldShowLicenseDialog) {
            const dialogRef = await this.dialogs.openLicenseDialog({ kind: 'nodes', nodes });
            nodes = await dialogRef.afterClosed().toPromise();
        }
        if (nodes) {
            return this._showMetadataAfterUpload(nodes);
        } else {
            return null;
        }
    }

    private async _showMetadataAfterUpload(nodes: Node[]): Promise<Node[] | null> {
        const dialogType = await this.config
            .get('upload.postDialog', DialogType.SimpleEdit)
            .toPromise();
        if (dialogType === DialogType.SimpleEdit) {
            return this._openSimpleEditor(nodes);
        } else if (dialogType === DialogType.Mds) {
            return this._openMdsEditor(nodes);
        } else if (dialogType === DialogType.None) {
            await this._afterMetadataEditDone(nodes, nodes);
            return nodes;
        } else {
            console.error('Invalid configuration for upload.postDialog: ' + dialogType);
            return null;
        }
    }

    private async _openSimpleEditor(nodes: Node[]): Promise<Node[] | null> {
        const dialogRef = await this.dialogs.openSimpleEditDialog({ nodes, fromUpload: true });
        const updatedNodes = await dialogRef.afterClosed().toPromise();
        await this._afterMetadataEditDone(nodes, updatedNodes);
        return updatedNodes;
    }

    private async _openMdsEditor(nodes: Node[]): Promise<Node[] | null> {
        const dialogRef = await this.dialogs.openMdsEditorDialogForNodes({
            nodes,
            bulkBehavior: BulkBehavior.Replace,
        });
        let updatedNodes = await dialogRef.afterClosed().toPromise();
        updatedNodes = (await this._afterMetadataEditDone(nodes, updatedNodes)) as Node[];
        return updatedNodes;
    }

    private async _afterMetadataEditDone(
        originalNodes: Node[],
        updatedNodes: MdsEditorDialogResult,
    ) {
        // save was triggered but no changes were made - ignoring it
        if (updatedNodes === 'NO-CHANGES') {
            return originalNodes.map((n) => {
                (n as VirtualNode).virtual = true;
                return n;
            });
        }
        if (!updatedNodes || updatedNodes === 'CANCEL') {
            // only delete these original nodes which are actually new
            // to check whether a node is new check that it only has one version:
            const nodesWithOneVersion = await merge(
                ...originalNodes.map((node) =>
                    this.nodeApi.getVersions(node.ref.repo, node.ref.id),
                ),
            )
                .pipe(
                    filter((versions) => versions.versions.length === 1),
                    map((versions) => versions.versions[0].node.id),
                    toArray(),
                )
                .toPromise();
            const nodesToDelete = originalNodes.filter((node) => {
                return nodesWithOneVersion.includes(node.ref.id);
            });
            await this._deleteNodes(nodesToDelete);
            this.localEvents.nodesDeleted.emit(nodesToDelete);
        }
        if (updatedNodes) {
            this.localEvents.nodesChanged.emit(updatedNodes as Node[]);
        }
        return updatedNodes;
    }

    private async _deleteNodes(nodes: Node[]): Promise<void> {
        if (!nodes.length) {
            return;
        }
        this.toast.showProgressSpinner();
        await rxjs
            .forkJoin(nodes.map((n) => this.nodeService.deleteNode(n.ref.id, false)))
            .toPromise();
        this.toast.closeProgressSpinner();
    }

    private _createUrlLink(data: LinkData): {
        properties: Node['properties'];
        aspects: string[];
        url: string;
    } {
        const properties: Node['properties'] = {};
        const aspects: string[] = [];
        const url = this._addHttpIfRequired(data.link);
        properties[RestConstants.CCM_PROP_IO_WWWURL] = [url];
        if (data.lti) {
            aspects.push(RestConstants.CCM_ASPECT_TOOL_INSTANCE_LINK);
            properties[RestConstants.CCM_PROP_TOOL_INSTANCE_KEY] = [data.lti.consumerKey];
            properties[RestConstants.CCM_PROP_TOOL_INSTANCE_SECRET] = [data.lti.sharedSecret];
        }
        properties[RestConstants.CCM_PROP_LINKTYPE] = [RestConstants.LINKTYPE_USER_GENERATED];
        return { properties, aspects, url };
    }

    private _addHttpIfRequired(link: string): string {
        if (!link.includes('://')) {
            return 'http://' + link;
        }
        return link;
    }
}
