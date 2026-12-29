import { LeadEvent, LeadOwner, stageTitle } from './lead.models';

export function eventText(event: Pick<LeadEvent, 'eventType' | 'details'>, people: LeadOwner[] = []) {
  const d = event.details;
  const instagram = d.channel === 'INSTAGRAM' || d.scope === 'INSTAGRAM_ALL';
  const channel = instagram ? 'Instagram' : d.channel === 'FACEBOOK_MESSENGER' || d.scope === 'MESSENGER_ALL' ? 'Messenger' : 'WhatsApp';
  const name = (id?: string) => people.find(person => person.membershipId === id)?.displayName;
  const target = name(d.newOwnerMembershipId);
  const previous = name(d.previousOwnerMembershipId);
  const person = name(d.membershipId);
  const reason = d.reason ? ': ' + d.reason : '';
  switch (event.eventType) {
    case 'ROUTING_DECISION': return (d.summary || 'Routing evaluated') + reason;
    case 'LEAD_FIELDS_UPDATED': return 'Updated lead fields';
    case 'FACEBOOK_FORM_SUBMITTED':
      return (d.summary || ('Facebook Instant Form submission' + (d.formName ? ' · ' + d.formName : ''))) +
        (d.campaign && d.campaign !== 'Unknown' ? ' · ' + d.campaign : '');
    case 'LEAD_CREATED': return instagram ? 'Instagram lead created' : d.stageName || d.stage ? 'Created lead in ' + (d.stageName || stageTitle(d.stage)) : 'Lead created';
    case 'CONVERSATION_INITIATED': return 'Started a WhatsApp conversation';
    case 'CONVERSATION_LINKED': return (instagram ? 'Linked Instagram conversation to this lead' : 'Linked conversation to this lead') + reason;
    case 'OUTBOUND_MESSAGE_QUEUED':
      return d.kind === 'TEMPLATE' ? 'Queued WhatsApp template' + (d.templateName ? ' · ' + d.templateName : '') : 'Queued ' + channel + ' message';
    case 'OUTBOUND_MESSAGE_STATUS': return channel + ' message · ' + stageTitle(d.state || d.status);
    case 'CUSTOMER_MESSAGE_RECEIVED': return instagram ? 'Instagram enquiry received' : 'Received a message from the customer';
    case 'MESSAGING_PREFERENCE_CHANGED':
      return (d.preference === 'OPT_OUT' ? 'Recorded opt-out' : 'Recorded consent') +
        (d.scope === 'WHATSAPP_MARKETING' ? ' for WhatsApp marketing' :
          d.scope === 'WHATSAPP_UTILITY' ? ' for WhatsApp utility messages' : ' for ' + channel + ' messages');
    case 'STAGE_CHANGED':
      return 'Moved' + (d.previousStage ? ' from ' + (d.previousStageName || stageTitle(d.previousStage)) : '') +
        ' to ' + (d.newStageName || stageTitle(d.newStage || d.status)) + reason;
    case 'LEAD_WON': return 'Marked lead ' + (d.newStageName || 'Won');
    case 'LEAD_LOST': return 'Marked lead ' + (d.newStageName || 'Lost') + reason;
    case 'LEAD_REOPENED': return 'Reopened to ' + (d.newStageName || stageTitle(d.newStage)) + reason;
    case 'OWNER_ASSIGNED': return 'Assigned owner' + (target ? ' · ' + target : '') + reason;
    case 'OWNER_TRANSFERRED':
      return 'Transferred ownership' + (previous ? ' from ' + previous : '') + (target ? ' to ' + target : '') +
        (d.retainedPreviousOwner ? ' (former owner retained as collaborator)' : '') + reason;
    case 'OWNER_UNASSIGNED': return 'Unassigned owner' + (previous ? ' · ' + previous : '') + reason;
    case 'COLLABORATOR_ADDED': return 'Added collaborator' + (person ? ' · ' + person : '');
    case 'COLLABORATOR_REMOVED': return 'Removed collaborator' + (person ? ' · ' + person : '') + reason;
    case 'TASK_CREATED': return 'Created task' + (d.title ? ' · ' + d.title : '');
    default: return stageTitle(event.eventType) + reason;
  }
}
