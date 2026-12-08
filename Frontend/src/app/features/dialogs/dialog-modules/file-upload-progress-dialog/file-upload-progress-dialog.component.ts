import { Component, Inject, OnInit, TemplateRef, ViewChild } from '@angular/core';
import { TranslateService } from '@ngx-translate/core';
import { FormatSizePipe } from 'ngx-edu-sharing-ui';
import {
    DialogButton,
    RestConstants,
    RestHelper,
    RestNodeService,
} from '../../../../core-module/core.module';
import { UploadProgress } from '../../../../core-module/rest/services/rest-connector.service';
import { CARD_DIALOG_DATA } from '../../card-dialog/card-dialog-config';
import { CardDialogRef } from '../../card-dialog/card-dialog-ref';
import {
    FileUploadProgressDialogData,
    FileUploadProgressDialogResult,
} from './file-upload-progress-dialog-data';
import { map, switchMap } from 'rxjs/operators';
import { DialogsService } from '../../dialogs.service';
import { from, of, Subscription } from 'rxjs';
import { ApiErrorResponse, Node, NodeService } from 'ngx-edu-sharing-api';

/**
 * A dialog that handles uploading a given list of files and shows a progress bar per file to the
 * user.
 */
@Component({
    selector: 'es-file-upload-progress-dialog',
    templateUrl: './file-upload-progress-dialog.component.html',
    styleUrls: ['./file-upload-progress-dialog.component.scss'],
    standalone: false,
})
export class FileUploadProgressDialogComponent implements OnInit {
    progress: {
        name: string;
        progress: UploadProgress;
        error?: { key: string; variables?: any };
    }[] = [];
    private resultList: Node[] = [];
    private error = false;
    private existingNodes: Node[];
    /** Set once the user cancelled the dialog, no further files will be processed. */
    private canceled = false;
    /** The currently running content upload (cancelled when the user cancels the dialog). */
    private currentUpload: Subscription = null;
    /**
     * A node that was newly created for the current file but whose content is not uploaded yet.
     * It is deleted when the user cancels the dialog. Never set for existing nodes that are being
     * overwritten.
     */
    private pendingNode: Node = null;
    processed = 0;
    keep = true;
    @ViewChild('existingFiles') existingFilesRef: TemplateRef<undefined>;

    constructor(
        @Inject(CARD_DIALOG_DATA) public data: FileUploadProgressDialogData,
        private dialogRef: CardDialogRef<
            FileUploadProgressDialogData,
            FileUploadProgressDialogResult
        >,
        private nodeService: RestNodeService,
        private nodeApi: NodeService,
        private dialogs: DialogsService,
        private translate: TranslateService,
    ) {}

    ngOnInit(): void {
        this.dialogRef.patchConfig({
            buttons: [
                new DialogButton('CANCEL', { color: 'standard' }, () => this._done('CANCELED')),
            ],
        });
        for (const file of this.data.files) {
            this.progress.push({ name: file.name, progress: { progress: 0 } });
        }
        // check for existing child nodes with the same file name
        this._existingNodes()
            .pipe(
                switchMap((existingNodes: Node[]) => {
                    // open the dialog only if this dialog is still open...
                    if (this.dialogRef.getLifecycleState() !== 'open') return of(false);
                    // if some files are already present as nodes then inform the user and ask whether
                    // to keep or overwrite the files
                    this.existingNodes = existingNodes;
                    if (existingNodes.length > 0) {
                        return from(this._openExistingDialog(existingNodes));
                    }
                    // if there are no existing nodes of the same name just proceed and upload
                    return of(true);
                }),
            )
            .subscribe((doUpload) => {
                if (doUpload) {
                    this._updateSubtitle();
                    this._upload(0);
                } else {
                    this._done('FINISHED');
                }
            });
    }

    private async _openExistingDialog(existingNodes: Node[]) {
        const multiple = existingNodes.length > 1;
        let fileName, message, messageParameters;
        if (multiple) {
            fileName = null;
            message = 'WORKSPACE.UPLOAD_EXISTS.MULTIPLE';
            messageParameters = null;
        } else {
            fileName = existingNodes[0].name;
            message = 'WORKSPACE.UPLOAD_EXISTS.SINGLE';
            messageParameters = { fileName: fileName };
        }
        const dialogRef = await this.dialogs.openGenericDialog({
            title: 'WORKSPACE.UPLOAD_EXISTS.TITLE',
            message,
            messageParameters,
            contentTemplate: this.existingFilesRef,
            context: { $implicit: multiple },
            buttons: [
                { label: 'CANCEL', config: { color: 'standard' } },
                { label: 'WORKSPACE.UPLOAD_EXISTS.UPLOAD', config: { color: 'primary' } },
            ],
        });
        const result = await dialogRef.afterClosed().toPromise();
        return result !== 'CANCEL';
    }

    private _done(status: 'CANCELED' | 'FINISHED') {
        // first check whether the dialog has already been closed
        if (this.dialogRef.getLifecycleState() !== 'open') return;
        if (status === 'CANCELED') {
            this._cancelCurrentUpload();
        }
        if (this.resultList.length > 0) {
            // Close with nodes uploaded until now. Could also delete these nodes.
            this.dialogRef.close({
                status,
                nodes: this.resultList,
            });
        } else {
            this.dialogRef.close(null);
        }
    }

    /**
     * Returns all child nodes of the parent which match the file name of a
     * file to be uploaded.
     * @private
     */
    private _existingNodes() {
        // get all children to compare against them
        return this.nodeService
            .getChildren(this._getParent(), [RestConstants.FILTER_FILES], {
                propertyFilter: [],
            })
            .pipe(
                map((children) => {
                    let existing = [];
                    const fileNames = Array.from(this.data.files).map((file) => file.name);
                    const childNodes = children.nodes;
                    for (let i = 0; i < childNodes.length; i++) {
                        const childNode = childNodes[i];
                        const childFileName = childNode.name;
                        if (fileNames.some((fName) => fName == childFileName)) {
                            existing.push(childNode);
                        }
                    }
                    return existing;
                }),
            );
    }

    private _getParent(): string {
        return this.data.parent ? this.data.parent.ref.id : RestConstants.INBOX;
    }

    /**
     * Aborts the running upload and stops processing further files. A node created for the file
     * currently being uploaded is deleted, an existing node that is being overwritten is kept.
     */
    private _cancelCurrentUpload() {
        this.canceled = true;
        this.currentUpload?.unsubscribe();
        this.currentUpload = null;
        if (this.pendingNode) {
            this._deleteNode(this.pendingNode);
            this.pendingNode = null;
        }
    }

    private _deleteNode(node: Node) {
        this.nodeApi.deleteNode(node.ref.id, { recycle: false }).subscribe({
            error: (e) => console.warn('could not delete canceled upload node', e),
        });
    }

    private _changeContent(number: number, node: Node, file: File, versionComment: string) {
        const start = new Date().getTime();
        return this.nodeApi.changeContent(
            node.ref.repo,
            node.ref.id,
            'auto',
            versionComment,
            { file },
            ({ loaded, total }) => {
                const elapsed = (new Date().getTime() - start) / 1000;
                this.progress[number].progress = {
                    start,
                    loaded,
                    total,
                    elapsed,
                    progress: total ? Math.round((loaded / total) * 100) : 0,
                    remaining: loaded ? ((total - loaded) * elapsed) / loaded : 0,
                };
            },
        );
    }

    private _upload(number: number) {
        if (this.canceled) {
            return;
        }
        if (number >= this.data.files.length) {
            if (this.error) {
                this.dialogRef.patchConfig({
                    buttons: DialogButton.getNextCancel(
                        () => this._done('CANCELED'),
                        () => this._done('FINISHED'),
                    ),
                });
            } else {
                this._done('FINISHED');
            }
            return;
        }
        const file = this.data.files[number];
        if (!file.type && !file.size) {
            setTimeout(() => {
                this.progress[number].progress.progress = -1;
                this.progress[number].error = { key: 'FORMAT' };
                this.error = true;
                this._upload(number + 1);
            }, 50);
            return;
        }
        const nextUpload = (node: Node) => () => {
            this.currentUpload = null;
            this.pendingNode = null;
            this.resultList.push(node);
            this.progress[number].progress.progress = 100;
            this.processed++;
            this._updateSubtitle();
            this._upload(number + 1);
        };
        // `node` is only given for nodes created by this dialog, they will be deleted on error
        const nextError = (node: Node) => (error: any) => {
            this.currentUpload = null;
            this.pendingNode = null;
            this.error = true;
            this.progress[number].error = this._mapError(error, node);
            this.progress[number].progress.progress = -1;
            this._upload(number + 1);
        };
        // check whether the file is already existing and if so
        // if the user also chose to overwrite the old one only create a new version
        const existingNode = this.existingNodes.find((node) => node.name == file.name);
        if (existingNode && !this.keep) {
            // the existing node is not ours: on cancel or error only abort, never delete it
            this.currentUpload = this._changeContent(
                number,
                existingNode,
                file,
                RestConstants.COMMENT_CONTENT_UPDATE,
            ).subscribe({ next: nextUpload(existingNode), error: nextError(null) });
        } else {
            // The creation request is not cancelled: the backend might create the node anyway, so
            // we wait for the response and delete the node if the user cancelled in the meantime.
            this.nodeApi
                .createChild({
                    repository: RestConstants.HOME_REPOSITORY,
                    node: this._getParent(),
                    type: RestConstants.CCM_TYPE_IO,
                    renameIfExists: this.keep,
                    body: RestHelper.createNameProperty(file.name),
                })
                .subscribe({
                    next: (node: Node) => {
                        if (this.canceled) {
                            this._deleteNode(node);
                            return;
                        }
                        this.pendingNode = node;
                        this.currentUpload = this._changeContent(
                            number,
                            node,
                            file,
                            RestConstants.COMMENT_MAIN_FILE_UPLOAD,
                        ).subscribe({ next: nextUpload(node), error: nextError(node) });
                    },
                    error: (error) => {
                        if (!this.canceled) {
                            nextError(null)(error);
                        }
                    },
                });
        }
    }

    private _updateSubtitle(): void {
        this.translate
            .get('WORKSPACE.UPLOAD_SUBTITLE', {
                progress: this.processed,
                total: this.progress.length,
            })
            .subscribe((subtitle) => this.dialogRef.patchConfig({ subtitle }));
    }

    /**
     * Returns the parsed json body of a rest error.
     * Supports the `HttpErrorResponse` of the angular http client (body in `error`) as well as the
     * legacy xhr based upload errors (body as string in `response`).
     */
    private _getErrorBody(error: any): { error?: string; message?: string; details?: any } | null {
        for (const body of [error?.error, error?.response]) {
            if (body && typeof body === 'object') {
                return body;
            }
            if (typeof body === 'string') {
                try {
                    return JSON.parse(body);
                } catch (e) {}
            }
        }
        return null;
    }

    private _mapError(error: any, node: Node = null) {
        // delete the now orphan node since it's empty
        if (node) {
            this.nodeService.deleteNode(node.ref.id, false).subscribe(() => {});
        }
        const body = this._getErrorBody(error);
        const matches = (needle: string) =>
            [body?.error, body?.message].some(
                (value) => typeof value === 'string' && value.includes(needle),
            );
        let i18nName: string;
        let variables: any;
        if (matches(RestConstants.CONTENT_VIRUS_SCAN_FAILED_EXCEPTION)) {
            i18nName = 'VIRUS_SCAN_FAILED';
        } else if (matches(RestConstants.CONTENT_VIRUS_EXCEPTION)) {
            i18nName = 'VIRUS';
        } else if (matches(RestConstants.CONTENT_MIMETYPE_VERIFICATION_EXCEPTION)) {
            i18nName = 'MIMETYPE_VERIFICATION';
        } else if (matches(RestConstants.CONTENT_NODE_FILE_SIZE_EXCEEDED_EXCEPTION)) {
            i18nName = 'FILE_SIZE_EXCEEDED';
            if (body?.details) {
                const formatSize = new FormatSizePipe(this.translate);
                variables = {
                    actualSize: formatSize.transform(body.details.actualSize),
                    maxSize: formatSize.transform(body.details.maxSize),
                };
            }
        } else if (matches(RestConstants.CONTENT_FILE_EXTENSION_VERIFICATION_EXCEPTION)) {
            i18nName = 'FILETYPE_VERIFICATION';
        } else if (matches(RestConstants.CONTENT_QUOTA_EXCEPTION)) {
            i18nName = 'QUOTA';
        } else {
            i18nName = 'UNKNOWN';
        }
        if (i18nName !== 'UNKNOWN') {
            // the error is shown in the dialog, the global error handler must not show a toast as well
            (error as ApiErrorResponse)?.preventDefault?.();
        }
        return { key: i18nName, variables };
    }
}
