import { inject } from '@angular/core';
import { CanActivateFn, Router } from '@angular/router';
import { SessionService } from '../authentication/session.service';
import { allowed, billingAllows, landing } from '../permissions/navigation';

export const authenticated: CanActivateFn = (_, state) =>
  !!inject(SessionService).me() || inject(Router).createUrlTree(['/login'], {queryParams: {next: state.url}});

export const workspaceGuard: CanActivateFn = (_, state) => {
  const session = inject(SessionService), router = inject(Router);
  if (!session.me()) return router.createUrlTree(['/login'], {queryParams: {next: state.url}});
  if (!session.membership()) return router.createUrlTree(['/workspaces'], {queryParams: {next: state.url}});
  const current = session.membership();
  if (current?.lifecycle && current.lifecycle !== 'ACTIVE') {
    if (current.lifecycle === 'ONBOARDING' && current.owner && (state.url.startsWith('/billing') || /^\/integrations\/(messenger|instagram|facebook)([?#]|$)/.test(state.url))) return true;
    return router.parseUrl(landing(current));
  }
  return true;
};

export const permissionGuard: CanActivateFn = route => {
  const member=inject(SessionService).membership();
  if (member?.lifecycle && member.lifecycle!=='ACTIVE' && !['instagram','messenger','facebook','billing'].includes(route.data['access']))
    return inject(Router).parseUrl(landing(member));
  if(!allowed(member,route.data['access'])) return inject(Router).parseUrl('/denied');
  const key=route.routeConfig?.path || '';
  const billing=member?.billing;
  if(!billing || ['profile','billing','restricted'].includes(key)) return true;
  const feature:Record<string,string>={
    'leads/new':'MANUAL_LEAD_CAPTURE',leads:'LEAD_MANAGEMENT',contacts:'CONTACT_MANAGEMENT',inbox:'SHARED_INBOX',
    reminders:'REMINDERS',tasks:'NOTES_AND_TASKS','follow-ups':'NOTES_AND_TASKS',audit:'AUDIT_LOG_ACCESS',
    commissions:'COMMISSION_REPORTING',analytics:'BASIC_REPORTING',reports:'BASIC_REPORTING'
  };
  const blocked = !billingAllows(member);
  if (!billingAllows(member, feature[key]))
    return inject(Router).createUrlTree([member?.role==='WORKSPACE_ADMIN'?'/billing':'/restricted'],
      {queryParams:blocked?{}:{feature:feature[key]}});
  return true;
};

export const homeGuard: CanActivateFn = () => {
  const session = inject(SessionService);
  if (session.me()?.platform?.entitled && !session.memberships().length) return inject(Router).parseUrl('/platform');
  return inject(Router).parseUrl(session.me() ? landing(session.membership()) : '/login');
};
export const guestGuard: CanActivateFn = () => !inject(SessionService).me() || inject(Router).parseUrl('/');

export const onboardingGuard: CanActivateFn = () => {
  const member = inject(SessionService).membership();
  return member?.owner && member.lifecycle === 'ONBOARDING' || inject(Router).parseUrl('/');
};

export const platformGuard: CanActivateFn = (route, state) => {
  const session = inject(SessionService), router = inject(Router);
  if (!session.me()) return router.createUrlTree(['/login'], {queryParams:{next:state.url}});
  if (!session.me()?.platform?.entitled) return router.parseUrl('/denied');
  if (route.routeConfig?.path === 'platform/authenticate' || session.me()?.platform?.unlocked) return true;
  return router.parseUrl('/platform/authenticate');
};
