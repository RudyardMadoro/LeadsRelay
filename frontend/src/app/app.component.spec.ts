import { provideHttpClient } from '@angular/common/http';
import { provideHttpClientTesting } from '@angular/common/http/testing';
import { TestBed } from '@angular/core/testing';
import { provideRouter, Router } from '@angular/router';
import { RouterTestingHarness } from '@angular/router/testing';
import { AppComponent } from './app.component';
import { routes } from './app.routes';
import { BrandComponent } from './shared/components/ui';
import { navigation } from './core/permissions/navigation';

describe('LeadsRelay application', () => {
  it('shows the public homepage at the root and still protects private deep links', async () => {
    TestBed.configureTestingModule({providers: [provideRouter(routes), provideHttpClient(), provideHttpClientTesting()]});
    const harness = await RouterTestingHarness.create('/');
    expect(TestBed.inject(Router).url).toBe('/');
    expect(harness.routeNativeElement?.querySelector('h1')?.textContent).toContain('Easy handovers.');
    await harness.navigateByUrl('/inbox');
    expect(TestBed.inject(Router).url).toContain('/login?next=');
    expect(harness.routeNativeElement?.querySelector('h1')?.textContent).toContain('Sign in');
  });

  it('returns to the public homepage from both sign-in header links', async () => {
    TestBed.configureTestingModule({providers: [provideRouter(routes), provideHttpClient(), provideHttpClientTesting()]});
    const harness = await RouterTestingHarness.create();
    for (const selector of ['a[aria-label="LeadsRelay home"]', 'a.home-link']) {
      await harness.navigateByUrl('/login?next=%2Finbox');
      const link = harness.routeNativeElement!.querySelector<HTMLAnchorElement>(selector)!;
      expect(link.getAttribute('href')).toBe('/');
      link.click();
      await harness.fixture.whenStable();
      harness.detectChanges();
      expect(TestBed.inject(Router).url).toBe('/');
      expect(harness.routeNativeElement?.querySelector('h1')?.textContent).toContain('Easy handovers.');
    }
  });

  it('renders one router outlet and the product brand', () => {
    TestBed.configureTestingModule({providers: [provideRouter([])]});
    const fixture = TestBed.createComponent(AppComponent);
    fixture.detectChanges();
    expect(fixture.nativeElement.querySelectorAll('router-outlet').length).toBe(1);
    expect(TestBed.createComponent(BrandComponent).nativeElement.textContent).toContain('LeadsRelay');
  });

  it('offers the previous sales workflows through authorised links', () => {
    const menu = navigation({workspaceId:'one',workspaceName:'Sales',status:'ACTIVE',role:'SALES_REPRESENTATIVE',
      permissions:['VIEW_SALES_DATA'],managedTeamCount:0}).flatMap(group => group.items.map(item => item.path));
    for (const path of ['leads','assignments','follow-ups','inbox','pipeline']) expect(menu).toContain(path);
    for (const path of ['users','audit','integrations/facebook']) expect(menu).not.toContain(path);
  });
});
