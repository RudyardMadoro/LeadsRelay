import { inject } from '@angular/core';
import { SessionService } from './core/authentication/session.service';
import { CanMatchFn, Route, Routes } from '@angular/router';
import { authenticated, onboardingGuard, platformGuard, guestGuard, permissionGuard, workspaceGuard } from './core/guards/access';
import { pages } from './core/permissions/navigation';
import { AuthLayoutComponent } from './layout/auth-layout/auth-layout.component';
import type { SettingsComponent } from './features/settings/settings.component';
import type { FacebookPageComponent } from './features/facebook/facebook-page.component';

const wizard = () => import('./features/onboarding/wizard.component').then(m => m.WizardComponent);
const platform = () => import('./features/platform/platform.component').then(m => m.PlatformComponent);
const reports = () => import('./features/reports/reports.component').then(m => m.ReportsComponent);
const auth = () => import('./features/authentication/auth.component').then(m => m.AuthComponent);
const assignments = () => import('./features/assignments/assignments.component').then(m => m.AssignmentsComponent);
const tasks = () => import('./features/tasks/tasks.component').then(m => m.TasksComponent);

function feature(path: string, loadComponent: Route['loadComponent'], name?: string): Route {
  const item = pages.find(page => page.path === path || (path.startsWith('leads/') && page.path === 'leads'));
  if (!item && path !== 'profile') throw new Error('Missing permissions for ' + path);
  const data = item ?? {name:'My profile', group:'Account', access:'profile'};
  const title = name ?? data.name;
  const canMatch = ['integrations/whatsapp','integrations/messenger','integrations/instagram'].includes(path)
    ? [() => !!inject(SessionService).me()] : undefined;
  return {path, canMatch, loadComponent, title: title + ' · LeadsRelay', data:{...data, name:title}, canActivate:[permissionGuard]};
}

// Empty-path shell routes would otherwise consume "/" without activating a child.
const hasPath:CanMatchFn=(_route,segments)=>segments.length>0;

export const routes: Routes = [
  {
    path:'', canMatch:[hasPath], component: AuthLayoutComponent, children: [
      {path:'login', title:'Sign in · LeadsRelay', loadComponent:auth, canActivate:[guestGuard]},
      {path:'workspaces', title:'Choose workspace · LeadsRelay', loadComponent:auth, canActivate:[authenticated]},
      {path:'denied', title:'Access denied · LeadsRelay', loadComponent:auth, canActivate:[authenticated]}
    ]
  },
  {
    path:'', canMatch:[hasPath], canActivate:[workspaceGuard],
    loadComponent: () => import('./layout/admin-layout/admin-layout.component').then(m => m.AdminLayoutComponent),
    children:[
      feature('billing', () => import('./features/billing/billing.component').then(m => m.BillingComponent)),
      {path:'restricted',loadComponent:()=>import('./features/billing/billing.component').then(m=>m.RestrictedComponent),
        data:{group:'Account',name:'Subscription access',access:'profile'},canActivate:[permissionGuard]},
      feature('profile', () => import('./features/authentication/profile.component').then(m => m.ProfileComponent)),
      feature('dashboard', () => import('./features/dashboard/dashboard.component').then(m => m.DashboardComponent)),
      {path:'sales-snapshot', pathMatch:'full', redirectTo:'dashboard'},
      feature('analytics', reports),
      feature('reports', reports),
      feature('commissions', reports),
      feature('report-settings', () => import('./features/reports/settings.component').then(m => m.ReportSettingsComponent)),
      feature('leads', () => import('./features/leads/leads.component').then(m => m.LeadsComponent)),
      feature('leads/new', () => import('./features/leads/create-lead.component').then(m => m.CreateLeadComponent), 'Add lead'),
      feature('leads/:id', () => import('./features/leads/lead-detail.component').then(m => m.LeadDetailComponent), 'Lead details'),
      feature('contacts', () => import('./features/contacts/contacts.component').then(m => m.ContactsComponent)),
      feature('pipeline', () => import('./features/pipeline/pipeline.component').then(m => m.PipelineComponent)),
      feature('unassigned', assignments),
      feature('assignments', assignments),
      feature('tasks', tasks),
      feature('follow-ups', tasks),
      feature('reminders', () => import('./features/reminders/reminders.component').then(m => m.RemindersComponent)),
      {
        ...feature('settings', () => import('./features/settings/settings.component').then(m => m.SettingsComponent)),
        canDeactivate: [(component: SettingsComponent) => component.canLeave()]
      },
      feature('users', () => import('./features/administration/users.component').then(m => m.UsersComponent)),
      feature('teams', () => import('./features/administration/teams.component').then(m => m.TeamsComponent)),
      feature('invitations', () => import('./features/administration/invitations.component').then(m => m.InvitationsComponent)),
      feature('services', () => import('./features/administration/services.component').then(m => m.ServicesComponent)),
      feature('audit', () => import('./features/administration/audit.component').then(m => m.AuditComponent)),
      {...feature('inbox', undefined), loadChildren: () => import('./features/inbox/inbox.routes').then(m => m.inboxRoutes)},
      feature('integrations/whatsapp', () => import('./features/whatsapp/whatsapp.component').then(m => m.WhatsAppComponent)),
      feature('integrations/messenger', () => import('./features/messenger/messenger.component').then(m => m.MessengerComponent)),
      feature('integrations/instagram', () => import('./features/instagram/instagram.component').then(m => m.InstagramComponent)),
      feature('integrations/webhooks', () => import('./features/whatsapp/webhooks.component').then(m => m.WebhooksComponent)),
      feature('integrations/reviews', () => import('./features/whatsapp/reviews.component').then(m => m.ReviewsComponent)),
      {
        ...feature('integrations/facebook', () => import('./features/facebook/facebook-page.component').then(m => m.FacebookPageComponent)),
        canDeactivate: [(component: FacebookPageComponent) => component.canLeave()]
      }
    ]
  },
  ...['register','verify','resend','join'].map(path => ({path,loadComponent:wizard,title:'Get started · LeadsRelay'})),
  {path:'onboarding',canActivate:[authenticated,onboardingGuard],loadComponent:wizard,title:'Workspace setup · LeadsRelay'},
  {path:'status',canActivate:[authenticated],loadComponent:wizard,title:'Workspace status · LeadsRelay'},
  {path:'platform/authenticate',canActivate:[platformGuard],loadComponent:platform},
  {path:'platform',pathMatch:'full',redirectTo:'platform/overview'},
  {path:'platform/:section',canActivate:[platformGuard],loadComponent:platform,runGuardsAndResolvers:'always',title:'Platform · LeadsRelay'},
  {path:'', loadChildren:()=>import('./features/marketing/marketing.routes').then(m=>m.marketingRoutes)}
];
