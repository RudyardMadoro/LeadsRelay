import { provideHttpClient } from '@angular/common/http';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import { TestBed } from '@angular/core/testing';
import { provideRouter } from '@angular/router';
import { SessionService } from '../../core/authentication/session.service';
import { dateRange } from './acquisition';
import { DashboardComponent } from './dashboard.component';

describe('Sales dashboard', () => {
  const base = '/api/workspaces/west/';
  let http: HttpTestingController;
  beforeEach(() => {
    TestBed.configureTestingModule({providers: [
      provideHttpClient(), provideHttpClientTesting(), provideRouter([]),
      {provide: SessionService, useValue: {workspaceId: () => 'west'}}
    ]});
    http = TestBed.inject(HttpTestingController);
  });
  afterEach(() => http.verify());

  it('uses inclusive calendar days across month and year boundaries', () => {
    const today = new Date(2026, 0, 3, 23, 30);
    expect(dateRange('7', today)).toEqual({start: '2025-12-28', end: '2026-01-03'});
    expect(dateRange('month', today)).toEqual({start: '2026-01-01', end: '2026-01-03'});
    expect(dateRange('1', today)).toEqual({start: '2026-01-03', end: '2026-01-03'});
  });

  it('keeps scoped counts separate from chart dates, paged queue rows and personal tasks', () => {
    const dashboard = TestBed.createComponent(DashboardComponent).componentInstance;
    const owner = {displayName: 'Sam', membershipId: 'one'};
    const lead = {id: 'a', status: 'NEW', createdAt: '2026-01-02T12:00:00', intakeSource: 'MANUAL', primaryOwner: owner};
    expect(dashboard.metrics()[0].amount).toBeNull();
    http.expectOne(base + 'pipeline').flush({stages: [
      {id: 'NEW', count: 1, items: [lead]},
      {id: 'WON', count: 1, items: [{...lead, id: 'b', status: 'WON', createdAt: '2025-12-31T12:00:00'}]}
    ]});
    http.expectOne(base + 'queues/unassigned?size=1').flush({total: 7, items: [lead]});
    http.expectOne(base + 'inbox?size=4').flush({total: 0, items: []});
    http.expectOne(base + 'tasks/mine').flush([
      {id: 'late', status: 'OPEN', taskType: 'CALL', overdue: true},
      {id: 'future', status: 'OPEN', taskType: 'FOLLOW_UP', overdue: false},
      {id: 'other', status: 'OPEN', taskType: 'MEETING', overdue: false},
      {id: 'done', status: 'COMPLETED', taskType: 'FOLLOW_UP', overdue: false}
    ]);
    dashboard.setBoundary('start', '2026-01-02');
    dashboard.setBoundary('end', '2026-01-02');
    expect(dashboard.trend()?.count).toBe(1);
    expect(dashboard.trend()?.sources[0].name).toBe('Manual');
    expect(dashboard.metrics().map(m => m.amount)).toEqual([2, 1, 7, 1]);
    expect(dashboard.owners()).toEqual([{name: 'Sam', open: 1, won: 1, lost: 0}]);
    expect(dashboard.tasks.data()?.map(group => group.items.map(t => t.id))).toEqual([['late'], ['future']]);
    dashboard.setBoundary('end', '2026-01-01');
    expect(dashboard.trend()).toBeNull();
  });
});
