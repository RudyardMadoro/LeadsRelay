import { TestBed } from '@angular/core/testing';
import { AppComponent } from './app.component';

describe('AppComponent', () => {
  it('renders the product name', async () => {
    const fixture = TestBed.createComponent(AppComponent);
    fixture.detectChanges();
    expect(fixture.nativeElement.textContent).toContain('LeadsRelay');
  });

  it('defines the complete sales pipeline and terminal outcomes', () => {
    const component = TestBed.createComponent(AppComponent).componentInstance;
    expect(component.stageIds).toEqual(['NEW', 'CONTACTED', 'QUALIFIED', 'PROPOSAL_SENT', 'WON', 'LOST']);
    expect(component.tabs).toContain('Assignments');
    expect(component.tabs).toContain('Follow-up');
    expect(component.tabs).toContain('Inbox');
    expect(component.terminal('WON')).toBeTrue();
    expect(component.terminal('QUALIFIED')).toBeFalse();
  });

  it('renders meaningful timeline descriptions', () => {
    const component = TestBed.createComponent(AppComponent).componentInstance;
    expect(component.eventText({eventType: 'LEAD_REOPENED', details: {newStage: 'PROPOSAL_SENT', reason: 'Client returned'}}))
      .toBe('Reopened to Proposal Sent: Client returned');
  });
});

