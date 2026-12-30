import type { ConsentRecord } from '../inbox/start/start-conversation-api.service';

export interface LeadPage<T> {
  items: T[];
  page: number;
  size: number;
  total: number;
}

export interface LeadOwner {
  membershipId: string;
  role: string;
  displayName: string;
}

export interface LeadServiceItem {
  id: string;
  name: string;
  active: boolean;
}

export interface ContactInput {
  displayName: string;
  city?: string;
  region?: string;
  country?: string;
  instagramUsername?: string | null;
  companyName: string | null;
  email: string | null;
  phone: string | null;
}

export interface LeadContact extends ContactInput {
  id: string;
}

export interface DuplicateContact extends LeadContact {
  matchReasons: string[];
}

export interface RelatedLead {
  id: string;
  title: string;
  serviceName: string;
  createdAt: string;
}

export interface CreateLead {
  pipelineId?: string;
  customValues?: Record<string,unknown>;
  ownerMembershipId?: string;
  consent?: ConsentRecord;
  contactId: string | null;
  contact: ContactInput | null;
  serviceId: string;
  title: string;
  summary: string;
  marketingChannel: string;
  campaign: string;
}

export interface Lead {
  sale?:{deal:string|null;currency:string;reference:string;notes:string;credited:string;original:string;closer:string;recorded_by:string};
  pipelineId?: string;
  stageId?: string;
  stageName?: string;
  restricted?: boolean;
  missingFields?: string[];
  reviewRequired?: boolean;
  id: string;
  title: string;
  summary: string | null;
  status: string;
  service: LeadServiceItem;
  contact: LeadContact;
  intakeSource: string;
  intakeChannel: string | null;
  campaign: string | null;
  marketingChannel: string | null;
  createdAt: string;
  updatedAt: string;
  primaryOwner: LeadOwner | null;
  collaborators: LeadOwner[];
  qualificationSummary: string;
  outcome: string;
  lossReason: string;
  closedAt: string | null;
  version: number;
  estimatedBudget?: number | null;
  customFields?: {id: string; label: string; type: string; value: unknown}[];
}

export interface LeadStage {
  stageId?: string;
  pipelineId?: string;
  name?: string;
  colour?: string;
  id: string;
  count: number;
  items: Lead[];
}

export interface LeadEvent {
  id: string;
  eventType: string;
  actorLabel: string;
  occurredAt: string;
  details: {
    previousStageName?: string; newStageName?: string;
    stageName?: string; stage?: string; status?: string; previousStage?: string; newStage?: string;
    summary?: string; reason?: string; campaign?: string;
    formName?: string; conversationId?: string; title?: string;
    channel?: string; kind?: string; state?: string; preference?: string; scope?: string; templateName?: string;
    previousOwnerMembershipId?: string; newOwnerMembershipId?: string;
    membershipId?: string; retainedPreviousOwner?: boolean;
  };
}

export type WorkflowChange =
  | {action: 'stage'; stage: string; qualificationSummary: string}
  | {action: 'won'; qualificationSummary: string; sale?: {deal:number|null;currency:string;closer:string|null;shares:{member:string;percent:number}[];reason:string;reference:string;notes:string}}
  | {action: 'lost' | 'reopen'; reason: string; qualificationSummary?: string};

export const stageIds = ['NEW', 'CONTACTED', 'QUALIFIED', 'PROPOSAL_SENT', 'WON', 'LOST'];

// Mirrors LeadWorkflow for presenting valid choices. Every change is checked again by the server.
export const nextStages: Record<string, string[]> = {
  NEW: ['CONTACTED'],
  CONTACTED: ['NEW', 'QUALIFIED'],
  QUALIFIED: ['CONTACTED', 'PROPOSAL_SENT'],
  PROPOSAL_SENT: ['QUALIFIED']
};

export function terminal(status: string) {
  return status === 'WON' || status === 'LOST';
}

export function stageTitle(stage = '') {
  return stage.toLowerCase().replaceAll('_', ' ').replace(/\b\w/g, c => c.toUpperCase());
}

export const channels = [
  {id: 'MANUAL', name: 'Manual', icon: 'edit'},
  {id: 'META', name: 'Meta', icon: 'world'},
  {id: 'WHATSAPP', name: 'WhatsApp', icon: 'brand-whatsapp'},
  {id: 'FACEBOOK_MESSENGER', name: 'Facebook Messenger', icon: 'brand-messenger'},
  {id: 'INSTAGRAM', name: 'Instagram', icon: 'brand-instagram'},
  {id: 'FACEBOOK_LEAD_ADS', name: 'Facebook Lead Ads', icon: 'brand-facebook'}
];

export function channel(lead: Lead) {
  const id = lead.intakeChannel || lead.intakeSource;
  return channels.find(c => c.id === id) ?? {id, name: stageTitle(id) || 'Unknown', icon: 'world'};
}

export function localDate(date: Date, timeZone?: string) {
  if (timeZone) return new Intl.DateTimeFormat('sv-SE',{timeZone}).format(date);
  return [date.getFullYear(), String(date.getMonth()+1).padStart(2,'0'), String(date.getDate()).padStart(2,'0')].join('-');
}
