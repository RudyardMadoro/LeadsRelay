import { inject } from '@angular/core';
import { CanActivateFn, Router } from '@angular/router';
import { SessionService } from '../authentication/session.service';
import { allowed, landing } from '../permissions/navigation';

export const authenticated: CanActivateFn = (_, state) =>
  !!inject(SessionService).me() || inject(Router).createUrlTree(['/login'], {queryParams: {next: state.url}});

export const workspaceGuard: CanActivateFn = (_, state) => {
  const session = inject(SessionService), router = inject(Router);
  if (!session.me()) return router.createUrlTree(['/login'], {queryParams: {next: state.url}});
  if (!session.membership()) return router.createUrlTree(['/workspaces'], {queryParams: {next: state.url}});
  const current = session.membership();
  if (current?.lifecycle && current.lifecycle !== 'ACTIVE') {
    if (current.lifecycle === 'ONBOARDING' && current.owner && /^\/integrations\/(messenger|instagram|facebook)([?#]|$)/.test(state.url)) return true;
    return router.parseUrl(landing(current));
  }
  return true;
};

export const permissionGuard: CanActivateFn = route => {
  const member=inject(SessionService).membership();
  if (member?.lifecycle && member.lifecycle!=='ACTIVE' && !['instagram','messenger','facebook'].includes(route.data['access']))
    return inject(Router).parseUrl(landing(member));
  return allowed(member, route.data['access']) || inject(Router).parseUrl('/denied');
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
