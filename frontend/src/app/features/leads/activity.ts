import { LeadEvent, LeadOwner, stageTitle } from './lead.models';

export function eventText(event: Pick<LeadEvent, 'eventType' | 'details'>, people: LeadOwner[] = []) {
  const d = event.details;
  const name = (id?: string) => people.find(person => person.membershipId === id)?.displayName;
  const target = name(d.newOwnerMembershipId);
  const previous = name(d.previousOwnerMembershipId);
  const person = name(d.membershipId);
  const reason = d.reason ? ': ' + d.reason : '';
  switch (event.eventType) {
    case 'FACEBOOK_FORM_SUBMITTED':
      return (d.summary || ('Facebook Instant Form submission' + (d.formName ? ' · ' + d.formName : ''))) +
        (d.campaign && d.campaign !== 'Unknown' ? ' · ' + d.campaign : '');
    case 'LEAD_CREATED': return d.stage ? 'Created lead in ' + stageTitle(d.stage) : 'Lead created';
    case 'STAGE_CHANGED':
      return 'Moved' + (d.previousStage ? ' from ' + stageTitle(d.previousStage) : '') +
        ' to ' + stageTitle(d.newStage || d.status);
    case 'LEAD_WON': return 'Marked lead Won';
    case 'LEAD_LOST': return 'Marked lead Lost' + reason;
    case 'LEAD_REOPENED': return 'Reopened to ' + stageTitle(d.newStage) + reason;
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
