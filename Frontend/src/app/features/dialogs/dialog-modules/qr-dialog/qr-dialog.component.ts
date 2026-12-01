import { Clipboard } from '@angular/cdk/clipboard';
import { Component, OnInit, inject, ChangeDetectionStrategy } from '@angular/core';
import { Node } from 'ngx-edu-sharing-api';
import { NodeHelperService } from '../../../../services/node-helper.service';
import { Toast, ToastType } from '../../../../services/toast';
import { CARD_DIALOG_DATA } from '../../card-dialog/card-dialog-config';

export interface QrDialogData {
    /** Node whose link the QR code encodes, offering its short link for copying. */
    node?: Node;
    /** Link the QR code encodes and offers for copying when no node is given. */
    url?: string;
    showShortlink?: boolean;
}

@Component({
    selector: 'es-qr-dialog',
    templateUrl: './qr-dialog.component.html',
    styleUrls: ['./qr-dialog.component.scss'],
    changeDetection: ChangeDetectionStrategy.Eager,
    standalone: false,
})
export class QrDialogComponent implements OnInit {
    data = inject<QrDialogData>(CARD_DIALOG_DATA);
    private nodeHelper = inject(NodeHelperService);
    private clipboard = inject(Clipboard);
    private toast = inject(Toast);

    url: string;
    // link offered for copying below the QR code
    copyUrl: string;
    copyLabel: string;

    ngOnInit(): void {
        if (!this.data.node) {
            this.url = this.copyUrl = this.data.url;
            this.copyLabel = 'QR_CODE_LINK_LABEL';
            return;
        }
        this.url = this.nodeHelper.getNodeUrl(this.data.node);
        if (this.data.showShortlink ?? true) {
            this.copyUrl = this.nodeHelper.getNodeUrl(this.data.node, null, true);
            this.copyLabel = 'QR_CODE_SHORTLINK_LABEL';
        }
    }

    copyLink(): void {
        if (this.clipboard.copy(this.copyUrl)) {
            this.toast.show({
                message: 'WORKSPACE.SHARE_LINK.COPIED_CLIPBOARD',
                type: 'info',
                subtype: ToastType.InfoSimple,
            });
        } else {
            this.toast.error(null, 'WORKSPACE.SHARE_LINK.COPIED_CLIPBOARD_ERROR');
        }
    }
}
