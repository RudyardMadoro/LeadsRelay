import {CommonModule} from '@angular/common';
import {Component, Input, OnChanges} from '@angular/core';
import {FacebookView, SubmissionDetail, displayLabel, displayValue} from './facebook-api';

@Component({selector:'app-facebook-answers', standalone:true, imports:[CommonModule],styleUrl:'./facebook.component.css',
  template:`
    <h4>Original answers</h4>
    <p *ngIf="!entries(detail.answers).length">No retained answers are available to this view.</p>
    <dl><ng-container *ngFor="let item of entries(detail.answers)"><dt>{{detail.questionLabels?.[item[0]]||label(item[0])}}</dt><dd>{{value(item[1])}}</dd></ng-container></dl>
    <ng-container *ngIf="detail.disclaimerResponses?.length">
      <h4>Submitted form disclaimers</h4>
      <dl><ng-container *ngFor="let item of detail.disclaimerResponses"><dt>{{item.key}}</dt><dd>{{item.checked?'Checked on form':'Unchecked on form'}}</dd></ng-container></dl>
    </ng-container>
    <h4>Mapped fields</h4><dl><ng-container *ngFor="let item of entries(detail.mappedValues)"><dt>{{detail.mappedLabels?.[item[0]]||label(item[0])}}</dt><dd>{{value(item[1])}}</dd></ng-container></dl>
    <h4>Attribution</h4>
    <dl>
      <dt>Intake channel</dt><dd>Facebook Lead Ads Instant Form</dd>
      <dt>Facebook Page</dt><dd>{{detail.pageName||'Unknown'}} · {{detail.pageId||'Unknown'}}</dd>
      <dt>Instant Form</dt><dd>{{detail.formName||'Unknown'}} · {{detail.formId||'Unknown'}}</dd>
      <dt>Submission ID</dt><dd>{{detail.externalLeadId}}</dd>
      <dt>Campaign</dt><dd>{{detail.campaignName||detail.attribution?.['campaignName']||'Unknown'}} · {{detail.campaignId||detail.attribution?.['campaignId']||'Unknown'}}</dd>
      <ng-container *ngFor="let key of attributionFields"><dt>{{label(key)}}</dt><dd>{{value(detail.attribution?.[key])}}</dd></ng-container>
      <dt>Submitted</dt><dd>{{(detail.submittedAt|date:'medium')||'Unknown'}}</dd>
      <dt>Received</dt><dd>{{(detail.receivedAt|date:'medium')||'Unknown'}}</dd>
      <dt>Processed</dt><dd>{{(detail.processedAt|date:'medium')||'Pending'}}</dd>
    </dl>`})
export class FacebookAnswersComponent {
  @Input({required:true}) detail!: SubmissionDetail;
  label = displayLabel;
  value = displayValue;
  attributionFields = ['adSetName','adSetId','adGroupId','adName','adId','platform','placement','isOrganic'];
  entries(obj?: Record<string,unknown>) { return Object.entries(obj ?? {}); }
}

@Component({selector:'app-facebook-source', standalone:true, imports:[CommonModule,FacebookAnswersComponent],styleUrl:'./facebook.component.css',
  template:`<section *ngIf="rows.length||error||busy" aria-label="Facebook form submissions">
    <h3>Facebook form submissions</h3>
    <p *ngIf="busy" role="status">Loading submissions…</p>
    <p *ngIf="error" class="feedback error" role="alert">{{error}} <button (click)="ngOnChanges()">Retry</button></p>
    <details *ngFor="let item of rows; let first=first" [open]="first">
      <summary>{{item.formName||'Instant Form'}} · {{(item.submittedAt||item.receivedAt)|date:'medium'}}</summary>
      <app-facebook-answers [detail]="item"></app-facebook-answers>
    </details></section>`})
export class FacebookSourceComponent extends FacebookView implements OnChanges {
  @Input({required:true}) leadId = '';
  rows: SubmissionDetail[] = [];
  ngOnChanges() {
    this.clearRequests(); this.rows = [];
    if (this.leadId) this.request<SubmissionDetail[]>('sources','GET','leads/'+encodeURIComponent(this.leadId)+'/facebook-submissions',null,rows=>this.rows=rows);
  }
}
