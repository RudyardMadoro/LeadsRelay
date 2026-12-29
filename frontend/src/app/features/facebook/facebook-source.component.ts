import { WorkspaceDatePipe } from '../../shared/utilities/workspace-date.pipe';
import {CommonModule} from '@angular/common';
import {Component, Input, OnChanges} from '@angular/core';
import {FacebookView, SubmissionDetail, displayLabel, displayValue} from './facebook-api';

@Component({selector:'app-facebook-answers', standalone:true, imports:[WorkspaceDatePipe,CommonModule],styleUrl:'./facebook.component.css',
  templateUrl: './facebook-answers.component.html'})
export class FacebookAnswersComponent {
  @Input({required:true}) detail!: SubmissionDetail;
  label = displayLabel;
  value = displayValue;
  attributionFields = ['adSetName','adSetId','adGroupId','adName','adId','platform','placement','isOrganic'];
  entries(obj?: Record<string,unknown>) { return Object.entries(obj ?? {}); }
}

@Component({selector:'app-facebook-source', standalone:true, imports:[WorkspaceDatePipe,CommonModule,FacebookAnswersComponent],styleUrl:'./facebook.component.css',
  templateUrl: './facebook-source.component.html'})
export class FacebookSourceComponent extends FacebookView implements OnChanges {
  @Input({required:true}) leadId = '';
  rows: SubmissionDetail[] = [];
  ngOnChanges() {
    this.clearRequests(); this.rows = [];
    if (this.leadId) this.request<SubmissionDetail[]>('sources','GET','leads/'+encodeURIComponent(this.leadId)+'/facebook-submissions',null,rows=>this.rows=rows);
  }
}

