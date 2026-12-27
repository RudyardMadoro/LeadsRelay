export type InboxView = 'TEAM' | 'MINE' | 'UNASSIGNED';

interface Conversation {
  id: string;
  customer: string;
  channel: string;
  connectionId?: string;
  avatarUrl?: string;
  receivingNumber: string;
  leadId?: string;
  linkState: string;
  linkReason?: string;
  leadTitle?: string;
  owner?: string;
}

export interface ConversationSummary extends Conversation {
  latestCustomerAt?: string;
  latestActivityAt?: string;
  preview?: string;
  status?: string;
  stage?: string;
  unread: boolean;
  unreadCount?: number;
}

export interface InboxPage {
  messengerPages?: {id: string; name: string}[];
  page: number;
  size: number;
  total: number;
  items: ConversationSummary[];
}

export interface Thread extends Conversation {
  sender: string;
  marketingChannel?: string;
  campaign?: string;
  firstTouch?: Referral;
  messages: Message[];
  page: number;
  size: number;
  total: number;
}

export interface Attachment {
  mediaState?: string;
  attachmentId?: string;
  filename?: string;
  mediaType?: string;
}

export interface Message extends Attachment {
  id: string;
  direction: 'INBOUND' | 'OUTBOUND';
  contentType: string;
  body: string;
  attachmentUnavailable: boolean;
  occurredAt: string;
  receivedAt: string;
  deliveryState?: string;
  replyToProviderMessageId?: string;
  referral?: Referral;
  attachments?: Attachment[];
  external?: boolean;
  sentBy?: string;
  correlationId?: string;
  failureReason?: string;
  reviewRequired?: boolean;
  templateName?: string;
  templateLanguage?: string;
}

export interface Referral {
  channel?: string;
  source_type?: string;
  source_id?: string;
  source_url?: string;
  headline?: string;
  body?: string;
  ctwa_clid?: string;
  campaign?: string;
  marketing_channel?: string;
  source?: string;
  type?: string;
  ref?: string;
  ad_id?: string;
  campaign_id?: string;
  adset_id?: string;
  page_id?: string;
  timestamp?: string | number;
}

export interface ReplyTemplate {
  templateVersion?: string;
  name: string;
  language: string;
  category: string;
  status: string;
  eligible: boolean;
  reason?: string;
  preview: string;
  parameterOrder?: string[];
  parameters: {key: string; component: string; label: string}[];
}

export interface ReplyEligibility {
  sendingNumber: string;
  windowOpen: boolean;
  windowExpiresAt?: string;
  freeFormAllowed: boolean;
  templateAllowed: boolean;
  attachmentAllowed?: boolean;
  attachmentTypes?: string[];
  maxAttachmentBytes?: number;
  optedOut: boolean;
  consentRecorded?: boolean;
  canRecordConsent?: boolean;
  canReconsent?: boolean;
  waitingForResponse?: boolean;
  templateRequired?: boolean;
  dispatchPaused: boolean;
  reasons: string[];
  templates: ReplyTemplate[];
}

export interface ReplyRequest {
  templateVersion?: string;
  requestId: string;
  kind: 'FREE_FORM' | 'TEMPLATE';
  text: string | null;
  templateName: string | null;
  language: string | null;
  parameters: Record<string, string>;
}

export interface ReplyResponse {
  state: string;
  correlationId: string;
  failureReason?: string;
  reviewRequired?: boolean;
}

export interface Preference {
  preference: string;
  scope: string;
  reason: string;
}

export function describeReferral(value: Referral) {
  return [value.channel === 'FACEBOOK_MESSENGER' ? 'Messenger' : value.channel, value.source_type,
    value.marketing_channel, value.source, value.type, value.campaign, value.headline, value.body,
    value.ref && 'Reference ' + value.ref, value.ad_id && 'Ad ' + value.ad_id,
    value.adset_id && 'Ad set ' + value.adset_id, value.campaign_id && 'Campaign ' + value.campaign_id,
    value.page_id && 'Page ' + value.page_id, value.source_id, value.source_url, value.ctwa_clid].filter(Boolean).join(' · ');
}
