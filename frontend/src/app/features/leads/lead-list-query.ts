import { EMPTY, expand, map, reduce } from 'rxjs';
import { LeadApi, LeadFilters } from './lead-api.service';
import { Lead, localDate } from './lead.models';

export const blankFilters = {
  pipelineId: '', stageId: '', customFieldId: '', customValue: '', search: '', status: '', serviceId: '', intakeSource: '', campaign: '', assignedToMe: '',
  pageId: '', formId: '', submittedFrom: '', submittedTo: '',
  createdFrom: '', createdTo: '', representative: '', sort: ''
};
export type ListCriteria = typeof blankFilters;
export const pageSize = 25;

export function needsLocalProjection(f: ListCriteria) {
  return !!(f.createdFrom || f.createdTo || f.representative || f.sort);
}

export function requestFilters(f: ListCriteria): LeadFilters {
  return {
    pipelineId:f.pipelineId,stageId:f.stageId,customFieldId:f.customFieldId,customValue:f.customValue,
    search: f.search, status: f.status, serviceId: f.serviceId, intakeSource: f.intakeSource,
    campaign: f.campaign, assignedToMe: f.assignedToMe === 'true',
    pageId: f.pageId, formId: f.formId, submittedFrom: f.submittedFrom, submittedTo: f.submittedTo
  };
}

// Normal queries are paginated by the server. Sorting and creation dates require the complete
// visible set. Only /leads supports Facebook submissions or "assigned to me" as additional criteria.
export function fullProjection(api: LeadApi, f: ListCriteria) {
  const filters = requestFilters(f);
  if (filters['assignedToMe'] || f.pageId || f.formId || f.submittedFrom || f.submittedTo) {
    const fetchPage = (page: number) => api.leads({...filters, page, size: 100});
    return fetchPage(0).pipe(
      expand(page => page.items.length && (page.page+1)*page.size < page.total ? fetchPage(page.page+1) : EMPTY),
      reduce((leads, page) => {
        leads.push(...page.items);
        return leads;
      }, [] as Lead[])
    );
  }
  return api.pipeline({pipelineId:f.pipelineId, stageId:f.stageId,customFieldId:f.customFieldId,customValue:f.customValue,
    search: f.search, serviceId: f.serviceId, intakeSource: f.intakeSource, campaign: f.campaign})
    .pipe(map(result => result.stages.filter(stage => !f.status || stage.id === f.status).flatMap(stage => stage.items)));
}

export function project(leads: Lead[], f: ListCriteria, page: number, timeZone?: string) {
  const representative = f.representative.trim().toLocaleLowerCase();
  const filtered = leads.filter(lead => {
    const date = localDate(new Date(lead.createdAt), timeZone);
    if ((f.createdFrom && date < f.createdFrom) || (f.createdTo && date > f.createdTo)) return false;
    return !representative || [lead.primaryOwner, ...lead.collaborators].some(rep =>
      rep?.displayName.toLocaleLowerCase().includes(representative));
  });
  filtered.sort((a,b) => {
    if (f.sort === 'title') return a.title.localeCompare(b.title);
    if (f.sort === 'updated') return Date.parse(b.updatedAt) - Date.parse(a.updatedAt);
    const diff = Date.parse(b.createdAt) - Date.parse(a.createdAt) || b.id.localeCompare(a.id);
    return f.sort === 'oldest' ? -diff : diff;
  });
  return {items: filtered.slice(page*pageSize, (page+1)*pageSize), page, size: pageSize, total: filtered.length};
}
