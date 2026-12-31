import { Membership } from '../authentication/session.service';

export interface Page {
  path: string;
  name: string;
  group: string;
  icon: string;
  access: string;
}

export const pages: Page[] = [
  {group:'Overview', path:'dashboard', name:'Dashboard', icon:'dashboard', access:'VIEW_SALES_DATA'},
  {group:'Analytics & Reports', path:'analytics', name:'Analytics overview', icon:'chart-pie', access:'analytics'},
  {group:'Analytics & Reports', path:'reports', name:'Sales reports', icon:'chart-bar', access:'analytics'},
  {group:'Analytics & Reports', path:'commissions', name:'Commissions', icon:'receipt', access:'earnings'},
  {group:'Administration', path:'report-settings', name:'Reporting & plans', icon:'adjustments', access:'reportSettings'},
  {group:'Sales', path:'leads', name:'Leads', icon:'briefcase', access:'VIEW_SALES_DATA'},
  {group:'Sales', path:'contacts', name:'Contacts', icon:'users', access:'VIEW_SALES_DATA'},
  {group:'Sales', path:'pipeline', name:'Sales pipeline', icon:'layout-kanban', access:'VIEW_SALES_DATA'},
  {group:'Sales', path:'unassigned', name:'Unassigned leads', icon:'user-off', access:'VIEW_SALES_DATA'},
  {group:'Sales', path:'assignments', name:'Assignments', icon:'arrows-right-left', access:'VIEW_SALES_DATA'},
  {group:'Communication', path:'inbox', name:'Shared inbox', icon:'inbox', access:'VIEW_SALES_DATA'},
  {group:'Productivity', path:'tasks', name:'My tasks', icon:'list-check', access:'VIEW_SALES_DATA'},
  {group:'Productivity', path:'follow-ups', name:'Follow-ups', icon:'calendar-event', access:'VIEW_SALES_DATA'},
  {group:'Productivity', path:'reminders', name:'Reminders', icon:'bell', access:'VIEW_SALES_DATA'},
  {group:'Integrations', path:'integrations/whatsapp', name:'WhatsApp Business', icon:'brand-whatsapp', access:'whatsapp'},
  {group:'Integrations', path:'integrations/facebook', name:'Facebook Lead Ads', icon:'brand-facebook', access:'facebook'},
  {group:'Integrations', path:'integrations/messenger', name:'Facebook Messenger', icon:'brand-messenger', access:'messenger'},
  {group:'Integrations', path:'integrations/instagram', name:'Instagram', icon:'brand-instagram', access:'instagram'},
  {group:'Integrations', path:'integrations/webhooks', name:'Webhook activity', icon:'activity', access:'MANAGE_SALES'},
  {group:'Integrations', path:'integrations/reviews', name:'Review queue', icon:'clipboard-list', access:'MANAGE_SALES'},
  {group:'Administration', path:'billing', name:'Billing & Subscription', icon:'receipt', access:'billing'},
  {group:'Administration', path:'settings', name:'Workspace settings', icon:'adjustments', access:'VIEW_SETTINGS'},
  {group:'Administration', path:'users', name:'Users and roles', icon:'user-check', access:'MANAGE_USERS'},
  {group:'Administration', path:'teams', name:'Teams', icon:'affiliate', access:'MANAGE_TEAMS'},
  {group:'Administration', path:'invitations', name:'Invitations', icon:'mail', access:'MANAGE_INVITATIONS'},
  {group:'Administration', path:'services', name:'Services', icon:'stack', access:'services'},
  {group:'Administration', path:'audit', name:'Audit logs', icon:'history', access:'VIEW_AUDIT'}
];

export function canReviewFacebook(member: Membership) {
  return ['WORKSPACE_ADMIN','SALES_MANAGER'].includes(member.role)
    && member.permissions.includes('MANAGE_SALES') && member.permissions.includes('VIEW_SALES_DATA');
}

export function allowed(member: Membership | undefined, access: string): boolean {
  if (!member || member.status !== 'ACTIVE') return false;
  if (member.lifecycle && member.lifecycle!=='ACTIVE') {
    return member.lifecycle==='ONBOARDING' && !!member.owner && member.role==='WORKSPACE_ADMIN'
      && ['messenger','facebook','instagram','billing'].includes(access);
  }
  switch (access) {
    case 'analytics': return member.permissions.some(p => ['VIEW_REPORTS','REPORT_OWN','REPORT_TEAM','REPORT_WORKSPACE'].includes(p));
    case 'earnings': return !!member.commissionsEnabled && (member.permissions.some(p => ['COMMISSION_TEAM','COMMISSION_ALL'].includes(p))
      || !!member.showOwnCommission && member.permissions.includes('COMMISSION_OWN'));
    case 'reportSettings': return member.permissions.some(p => ['MANAGE_REPORTS','COMMISSION_CONFIGURE'].includes(p));
    case 'services': return member.permissions.includes('VIEW_SALES_DATA') || member.permissions.includes('MANAGE_SALES');
    case 'whatsapp': return member.role === 'WORKSPACE_ADMIN' || member.permissions.includes('MANAGE_SALES');
    case 'facebook': return member.role === 'WORKSPACE_ADMIN' || canReviewFacebook(member);
    case 'instagram': case 'messenger': return member.role === 'WORKSPACE_ADMIN';
    case 'billing': return member.role==='WORKSPACE_ADMIN';
    case 'profile': return true;
    default: return member.permissions.includes(access);
  }
}

export function billingAllows(member: Membership | undefined, feature?: string): boolean {
  const billing = member?.billing;
  if (!billing) return true;
  return !billing.held && !['EXPIRED', 'CANCELLED', 'SUSPENDED'].includes(billing.status)
    && (!billing.graceEnd || Date.parse(billing.graceEnd)>Date.now())
    && (!feature || billing.features[feature] !== 0);
}

export function navigation(member: Membership | undefined) {
  const groups = new Map<string, Page[]>();
  for (const page of pages) {
    if (!allowed(member, page.access) || (!billingAllows(member) && page.access !== 'billing')) continue;
    if (!groups.has(page.group)) groups.set(page.group, []);
    groups.get(page.group)!.push(page);
  }
  return Array.from(groups, ([name, items]) => ({name, items}));
}

export function landing(member: Membership | undefined) {
  if (!member) return '/workspaces';
  if (member.lifecycle === 'ONBOARDING' && member.owner) return '/onboarding';
  if (member.lifecycle && member.lifecycle !== 'ACTIVE') return '/status';
  if (!billingAllows(member)) return allowed(member, 'billing') ? '/billing' : '/restricted';
  if (allowed(member, 'VIEW_SALES_DATA')) return '/dashboard';
  if (allowed(member, 'analytics')) return '/analytics';
  if (allowed(member, 'MANAGE_USERS')) return '/users';
  return '/profile';
}
