import { inject, Injectable } from '@angular/core';
import { WorkspaceApi } from '../../core/workspace/workspace-api';

export interface AvailableAccount {
  accountId: string;
  username: string | null;
  name: string;
  accountType?: string | null;
  pageId: string;
  pageName: string;
  pictureUrl?: string;
}

export interface InstagramAccount extends AvailableAccount {
  id: string;
  environment: string;
  verificationState: string;
  enabled: boolean;
  webhookSubscribed: boolean;
  permissions: string[];
  webhookFields: string[];
  testReady: boolean;
  productionReady: boolean;
  apiVersion: string;
  appId: string;
  connectedBy: string;
  connectedAt?: string;
  verifiedAt?: string;
  tokenExpiresAt?: string;
  lastReceiptAt?: string;
  lastSuccessAt?: string;
  lastOutboundAt?: string;
  latestError?: string;
  lastFailureAt?: string;
  eventCount: number;
  processedCount: number;
  duplicateCount: number;
  retryCount: number;
  quarantineCount: number;
  outboundCount: number;
  failedOutboundCount: number;
  uncertainCount: number;
  unsupportedCount: number;
  mediaFailureCount: number;
}

@Injectable({providedIn: 'root'})
export class InstagramApi {
  private readonly api = inject(WorkspaceApi);
  private readonly base = 'integrations/instagram/';

  accounts() {
    return this.api.get<InstagramAccount[]>(this.base + 'accounts');
  }

  authorize() {
    return this.api.post<{url: string}>(this.base + 'authorize', {});
  }

  available() {
    return this.api.get<AvailableAccount[]>(this.base + 'available');
  }

  connect(accountIds: string[], environment: string) {
    return this.api.post<InstagramAccount[]>(this.base + 'accounts', {accountIds, environment});
  }

  change(id: string, action: 'verify' | 'disconnect') {
    return this.api.post<InstagramAccount>(this.base + 'accounts/' + encodeURIComponent(id) + '/' + action, {});
  }
}
