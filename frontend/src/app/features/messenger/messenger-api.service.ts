import { inject, Injectable } from '@angular/core';
import { WorkspaceApi } from '../../core/workspace/workspace-api';

export interface AvailablePage {
  pageId: string;
  name: string;
  pictureUrl: string | null;
}

export interface MessengerPage extends AvailablePage {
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
}

@Injectable({providedIn: 'root'})
export class MessengerApi {
  private readonly api = inject(WorkspaceApi);
  private readonly base = 'integrations/messenger/';

  pages() {
    return this.api.get<MessengerPage[]>(this.base + 'pages');
  }

  authorize() {
    return this.api.post<{url: string}>(this.base + 'authorize', {});
  }

  available() {
    return this.api.get<AvailablePage[]>(this.base + 'available');
  }

  connect(pageIds: string[], environment: string) {
    return this.api.post<MessengerPage[]>(this.base + 'pages', {pageIds, environment});
  }

  change(id: string, action: 'verify' | 'disconnect') {
    return this.api.post<MessengerPage>(this.base + 'pages/' + encodeURIComponent(id) + '/' + action, {});
  }
}
