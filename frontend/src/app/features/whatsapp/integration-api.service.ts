import { inject, Injectable } from '@angular/core';
import { WorkspaceApi } from '../../core/workspace/workspace-api';

export interface ConnectionRequest {
  wabaId: string;
  phoneNumberId: string;
  environment: string;
  accessToken: string;
  productionApproved: boolean;
}

export interface Connection {
  id: string;
  name: string;
  environment: string;
  verificationState: string;
  businessDisplayNumber?: string;
  testReady: boolean;
  productionReady: boolean;
  webhookSubscribed: boolean;
  latestError?: string;
  apiVersion?: string;
}

export interface Health extends Connection {
  channel: string;
  enabled: boolean;
  assetId: string;
  wabaId?: string;
  lastReceiptAt?: string;
  lastInboundAt?: string;
  lastSuccessAt?: string;
  verifiedAt?: string;
  retryCount: number;
  quarantineCount: number;
}

export interface Failure {
  replayable?: boolean;
  id: string;
  connectionId?: string;
  provider?: string;
  assetId: string;
  state: 'QUARANTINED' | 'RETRY_SCHEDULED';
  failureReason?: string;
  attemptCount: number;
  nextAttemptAt?: string;
  createdAt: string;
}

export interface Candidate {
  contact: string;
  contactId: string;
  leadId?: string;
  title?: string;
  service?: string;
  stage?: string;
  owner: string;
  lastActivity: string;
}

export interface Review {
  id: string;
  channel?: string;
  reviewType: string;
  state: 'PENDING' | 'RESOLVED';
  reason: string;
  version: number;
  contactId: string;
  contact: string;
  message: string;
  occurredAt: string;
  candidates: Candidate[];
  selectedLeadId?: string;
  resolutionAction?: string;
  resolutionReason?: string;
  resolvedAt?: string;
  resolvedBy?: string;
}

export type Resolution = {
  version: number;
  reason: string;
} & (
  {action: 'LINK_EXISTING'; leadId: string} |
  {action: 'CREATE_NEW'; contactId: string; serviceId?: string; title?: string}
);

@Injectable({providedIn: 'root'})
export class IntegrationApi {
  private readonly api = inject(WorkspaceApi);

  health() {
    return this.api.get<Health[]>('integrations/health');
  }

  connect(body: ConnectionRequest) {
    return this.api.post<Connection>('integrations/whatsapp', body);
  }

  reconnect(id: string, accessToken: string, productionApproved: boolean) {
    return this.api.post<Connection>(`integrations/whatsapp/${encodeURIComponent(id)}/reconnect`, {accessToken, productionApproved});
  }

  failures() {
    return this.api.get<Failure[]>('integrations/failures');
  }

  replay(id: string, reason: string) {
    return this.api.post<void>(`integrations/failures/${encodeURIComponent(id)}/replay`, {reason});
  }

  reviews() {
    return this.api.get<Review[]>('integrations/reviews');
  }

  resolve(id: string, resolution: Resolution) {
    return this.api.post<Pick<Review, 'id' | 'state' | 'selectedLeadId' | 'resolutionAction' | 'resolutionReason'>>(
      `integrations/reviews/${encodeURIComponent(id)}/resolve`, resolution);
  }
}
